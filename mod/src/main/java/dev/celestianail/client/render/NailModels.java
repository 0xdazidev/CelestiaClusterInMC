package dev.celestianail.client.render;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 天钉两版和碎片的网格/贴图。资源重载时清空，下次用到时重新读。
 * <p>
 * 两套模型（2026-11-22）：精细（原模型）和方块风格（tools/blender/voxelize_mc.py 体素化出来的 *_blocky，半格一块、每格 16 像素），
 * 按设置里的"天钉模型"（NailConfig.NAIL_STYLE，只影响自己的画面）选，改了设置下一帧就换。两套的原点、尺寸、碎片位置都一样。
 */
public final class NailModels implements ResourceManagerReloadListener {
    public static final NailModels INSTANCE = new NailModels("");
    private static final NailModels DISTANT = new NailModels("lod/");
    private final String modelDirectory;

    public record CrackLayer(ResourceLocation texture, ObjMesh mesh) { }

    /** 一个带颜色贴图、可选发光贴图的网格；cracks = 天钉异象的 6 级裂纹贴图（只有破损版有，和这个网格的 UV 对应）。 */
    public record Part(String name, ObjMesh mesh, ResourceLocation texture, ResourceLocation glow, Vector3f home, List<CrackLayer> cracks) {
        public void render(PoseStack poseStack, MultiBufferSource buffers, int packedLight) {
            mesh.render(poseStack.last(), buffers.getBuffer(RenderType.entityCutoutNoCull(texture)),
                    packedLight, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            if (glow != null) {
                mesh.render(poseStack.last(), buffers.getBuffer(RenderType.eyes(glow)),
                        LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            }
        }

        /** 只画一层晶体发光（叠加，用来让升空时的晶体更亮）。 */
        public void renderGlow(PoseStack poseStack, MultiBufferSource buffers, float strength) {
            if (glow == null || strength <= 0) return;
            // 偏蓝的增亮（发光层本身已是系统蓝，叠加时压低绿色，避免亮成青色）
            mesh.render(poseStack.last(), buffers.getBuffer(RenderType.eyes(glow)),
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0.2f * strength, 0.45f * strength, strength, 1f);
        }

        /** 7.3 打击模式阶段 4：暖白金色过曝升华叠加层（逐渐亮成白金）。 */
        public void renderGoldOverexpose(PoseStack poseStack, MultiBufferSource buffers, float strength) {
            if (strength <= 0.001f) return;
            float s = Math.min(1f, strength);
            mesh.render(poseStack.last(), buffers.getBuffer(RenderType.eyes(texture)),
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, s, 0.92f * s, 0.68f * s, 1f);
            if (glow != null) {
                mesh.render(poseStack.last(), buffers.getBuffer(RenderType.eyes(glow)),
                        LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, s, 0.94f * s, 0.72f * s, 1f);
            }
        }

        public void renderSolid(PoseStack poseStack, float r, float g, float b, float a) {
            mesh.renderSolid(poseStack.last(), r, g, b, a);
        }

        public void renderRim(PoseStack poseStack,
                              float cr, float cg, float cb, float ca,
                              float rr, float rg, float rb, float ra,
                              float rimPower, boolean sharpStep, float stepThreshold) {
            mesh.renderRim(poseStack.last(), cr, cg, cb, ca, rr, rg, rb, ra, rimPower, sharpStep, stepThreshold);
        }
    }

    /** 一整套：完整版、7.3 专属完整版、破损版、碎片。 */
    private record Set(Part complete, Part nail73, Part broken, List<Part> fragments) { }

    private Set detailed, blocky;
    private boolean failed, blockyFailed;

    private NailModels(String modelDirectory) {
        this.modelDirectory = modelDirectory;
    }

    /** 用投影矩阵补偿望远镜和视野缩放，按天钉在屏幕上的大小选网格。 */
    static NailModels atDistance(double distance) {
        float zoom = Math.abs(com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrix().m11());
        return distance > 100 * Math.max(1f, zoom) ? DISTANT : INSTANCE;
    }

    public static NailModels distant() {
        return DISTANT;
    }

    @Override
    public void onResourceManagerReload(ResourceManager manager) {
        if (this == INSTANCE) DISTANT.onResourceManagerReload(manager);
        detailed = blocky = null;
        failed = blockyFailed = false;
        try {
            detailed = load(manager, "");
        } catch (Exception ex) {
            failed = true;
            detailed = null;
            CelestiaNailMod.LOG.error("Failed to preload Celestia Nail models", ex);
        }
    }

    public Part complete() { return set().complete(); }
    public Part nail73() { return set().nail73(); }
    public Part broken() { return set().broken(); }
    public List<Part> fragments() { return set().fragments(); }
    public boolean ready() { ensure(); return !failed; }

    /** 现在用哪一套：设置里选了方块风格、而且读得出来，就用方块风格；否则精细版。 */
    private Set set() {
        ensure();
        if (NailConfig.nailStyle() == NailConfig.NailStyle.BLOCKY) {
            if (blocky == null && !blockyFailed) {
                try {
                    blocky = load(Minecraft.getInstance().getResourceManager(), "_blocky");
                } catch (Exception ex) {
                    blockyFailed = true;
                    CelestiaNailMod.LOG.error("Failed to load the blocky Celestia Nail models, using the detailed ones", ex);
                }
            }
            if (blocky != null) return blocky;
        }
        return detailed;
    }

    private void ensure() {
        if (detailed != null || failed) return;
        try {
            detailed = load(Minecraft.getInstance().getResourceManager(), "");
        } catch (Exception ex) {
            failed = true;
            detailed = null;
            CelestiaNailMod.LOG.error("Failed to load Celestia Nail models", ex);
        }
    }

    private Set load(ResourceManager rm, String suffix) throws java.io.IOException {
        if (rm == null) rm = Minecraft.getInstance().getResourceManager();
        Part complete = part(rm, "celestia_nail_complete", suffix, true, null, false);
        Part nail73 = part(rm, "celestia_nail_73", suffix, true, null, false);
        Part broken = part(rm, "celestia_nail_broken", suffix, true, null, true);
        List<Part> list = new ArrayList<>();
        try (Reader r = rm.getResourceOrThrow(CelestiaNailMod.id("fragments.json")).openAsReader()) {
            JsonObject frags = JsonParser.parseReader(r).getAsJsonObject().getAsJsonObject("fragments");
            for (Map.Entry<String, com.google.gson.JsonElement> e : frags.entrySet()) {
                JsonObject o = e.getValue().getAsJsonObject();
                var h = o.getAsJsonArray("home");
                list.add(part(rm, e.getKey(), suffix, o.get("glow").getAsBoolean(),
                        new Vector3f(h.get(0).getAsFloat(), h.get(1).getAsFloat(), h.get(2).getAsFloat()), false));
            }
        }
        CelestiaNailMod.LOG.info("Celestia Nail models{} loaded: complete {} tris, broken {} tris, {} fragments",
                suffix, complete.mesh().triangleCount(), broken.mesh().triangleCount(), list.size());
        CelestiaNailMod.LOG.info("Celestia Nail crack meshes{}: {} of {} triangles across {} layers",
                suffix, broken.cracks().stream().mapToInt(c -> c.mesh().triangleCount()).sum(),
                broken.mesh().triangleCount() * broken.cracks().size(), broken.cracks().size());
        return new Set(complete, nail73, broken, List.copyOf(list));
    }

    private Part part(ResourceManager rm, String name, String suffix, boolean glow, Vector3f home, boolean cracks) throws java.io.IOException {
        ResourceLocation original = CelestiaNailMod.id("models/entity/" + name + suffix + ".obj");
        String n = name + suffix;
        ResourceLocation geometry = original;
        if (!modelDirectory.isEmpty()) {
            ResourceLocation lod = CelestiaNailMod.id("models/entity/" + modelDirectory + n + ".obj");
            String pack = rm.getResourceOrThrow(original).sourcePackId();
            if (rm.getResource(lod).filter(resource -> resource.sourcePackId().equals(pack)).isPresent()) geometry = lod;
        }
        ObjMesh mesh = ObjMesh.load(rm, geometry);
        List<CrackLayer> crackLayers = new ArrayList<>();
        if (cracks) {
            for (int i = 0; i < dev.celestianail.entity.NailAnomaly.CRACK_STAGES; i++) {
                ResourceLocation texture = CelestiaNailMod.id("textures/entity/" + n + "_crack_" + i + ".png");
                ObjMesh layerMesh = mesh;
                try (InputStream stream = rm.getResourceOrThrow(texture).open(); NativeImage image = NativeImage.read(stream)) {
                    layerMesh = mesh.withVisibleFaces(image);
                } catch (IOException ex) {
                    CelestiaNailMod.LOG.warn("Could not read Celestia Nail crack mask {}, using the full mesh", texture, ex);
                }
                crackLayers.add(new CrackLayer(texture, layerMesh));
            }
        }
        return new Part(n, mesh,
                CelestiaNailMod.id("textures/entity/" + n + ".png"),
                glow ? CelestiaNailMod.id("textures/entity/" + n + "_glow.png") : null,
                home, List.copyOf(crackLayers));
    }
}

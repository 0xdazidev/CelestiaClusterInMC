package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailScale;
import dev.celestianail.client.ClientStrike73;
import dev.celestianail.client.Strike73Cinematic;
import dev.celestianail.strike.Strike73Timeline;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.util.Random;

/**
 * 7.3 新打击模式客户端世界渲染器：
 * 手部日冕与冲天光矛 → 破云虹彩云环 + 暗金云涡 + 3D 旋转星轨环（AFTER_WEATHER 绘制，不被原版云挡住）→
 * 极速下坠气动压缩罩与宽幅矩形七彩眩光 → 坑内短暂现身 7.3 天钉 + 高反差锯齿碎岩 + 虹彩焰幕 + 48 根垂直白金光柱林 → 过曝消散。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class Strike73Renderer {
    private static final double SC = NailScale.S;
    private static final double IMPOSTOR_DISTANCE = 300.0;

    private static final ResourceLocation CORONA = CelestiaNailMod.id("textures/fx/s73_corona.png");
    private static final ResourceLocation SPEAR = CelestiaNailMod.id("textures/fx/s73_spear.png");
    private static final ResourceLocation FLARE_H = CelestiaNailMod.id("textures/fx/s73_flare_h.png");
    private static final ResourceLocation CLOUD_VORTEX = CelestiaNailMod.id("textures/fx/s73_cloud_vortex.png");
    private static final ResourceLocation RAINBOW_RING = CelestiaNailMod.id("textures/fx/s73_rainbow_ring.png");
    private static final ResourceLocation TRIQUETRA = CelestiaNailMod.id("textures/fx/s73_triquetra.png");
    private static final ResourceLocation CRACKS = CelestiaNailMod.id("textures/fx/s73_cracks.png");
    private static final ResourceLocation PILLAR = CelestiaNailMod.id("textures/fx/s73_pillar.png");
    private static final ResourceLocation PILLAR_CORE = CelestiaNailMod.id("textures/fx/s73_pillar_core.png");
    private static final ResourceLocation BLAST_BLADE = CelestiaNailMod.id("textures/fx/s73_blast_blade.png");
    private static final ResourceLocation STAR = CelestiaNailMod.id("textures/fx/cross_star.png");

    private static final Matrix4f SHADER_MV = new Matrix4f();
    private static final Matrix4f SHADER_PROJ = new Matrix4f();
    private static boolean shaderMatricesReady;

    private Strike73Renderer() { }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (ClientStrike73.active().isEmpty()) {
            shaderMatricesReady = false;
            return;
        }
        var stage = event.getStage();
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        float pt = event.getPartialTick();
        boolean irisOn = ModList.get().isLoaded("oculus") && net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse();

        if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            PoseStack ps = event.getPoseStack();
            // 1) 下坠钉身。触地后由冲击帧接手，沿原轨迹穿入地下。
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double pT = s.portalSeconds(pt);
                if (pT >= Strike73Timeline.FALL_START_T && pT < Strike73Timeline.IMPACT_PORTAL_T) {
                    Vec3 tip = s.target().add(0, Strike73Timeline.altitude(pT), 0);
                    renderNail73(ps, cp, s.id(), tip);
                }
            }

            // 2) 普通混合：撞击后翻滚尘烟 + 55 块五边形锯齿高反差飞溅岩块
            StrikeFxRenderer.beginAdditive();
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double pT = s.portalSeconds(pt);
                if (pT >= Strike73Timeline.IMPACT_PORTAL_T) {
                    double after = pT - Strike73Timeline.IMPACT_PORTAL_T;
                    renderDustCloud(ps, cam, cp, s, after);
                    if (pT >= Strike73Timeline.IMPACT_FRAMES_END && after < 1.9) renderDebrisChunks(ps, cam, cp, s, pT - Strike73Timeline.IMPACT_FRAMES_END);
                }
            }

            // 3) 加色混合：手部光矛、下坠气动鞘与眩光、撞击裂纹/焰幕/纤细垂直光柱林
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double t = s.seconds(pt);
                double pT = s.portalSeconds(pt);
                if (s.hasCaster() && t >= 0 && t < 1.15) renderHandLaunch(ps, cam, cp, s, t);
                if (pT >= Strike73Timeline.IMPACT_PORTAL_T) renderAftermathFx(ps, cam, cp, s, pT);
            }
            StrikeFxRenderer.endAdditive();
            return;
        }

        if (stage == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            if (irisOn) {
                SHADER_MV.set(RenderSystem.getModelViewMatrix());
                SHADER_PROJ.set(RenderSystem.getProjectionMatrix());
                shaderMatricesReady = true;
            } else {
                // 云层和天气之后用单位 PoseStack 画高空云涡与星轨环（不被原版 Y=260 云层遮挡）
                renderSkyStage(new PoseStack(), cam, cp, pt);
            }
            return;
        }

        if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL && irisOn && shaderMatricesReady) {
            shaderMatricesReady = false;
            var mv = RenderSystem.getModelViewStack();
            mv.pushPose();
            RenderSystem.backupProjectionMatrix();
            try {
                mv.setIdentity();
                mv.mulPoseMatrix(SHADER_MV);
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setProjectionMatrix(SHADER_PROJ, VertexSorting.DISTANCE_TO_ORIGIN);
                Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
                renderSkyStage(new PoseStack(), cam, cp, pt);
            } finally {
                mv.popPose();
                RenderSystem.applyModelViewMatrix();
                RenderSystem.restoreProjectionMatrix();
            }
        }
    }

    private static void renderSkyStage(PoseStack ps, Camera cam, Vec3 cp, float pt) {
        StrikeFxRenderer.beginAdditive();
        RenderSystem.defaultBlendFunc();
        var level = Minecraft.getInstance().level;
        float daylight = level != null && level.dimensionType().hasSkyLight()
                ? (float) Strike73Timeline.smooth((level.getSkyDarken(pt) - 0.20) / 0.60) : 0f;
        if (daylight > 0.01f) {
            double darken = 0.0;
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double distance = cp.distanceTo(s.target());
                double reach = 1.0 - Strike73Timeline.smooth((distance - 400.0) / 1200.0);
                darken = Math.max(darken, cloudAlpha(s.portalSeconds(pt)) * reach);
            }
            if (darken > 0.01) {
                // DH 的远景使用单独的深度缓冲。主缓冲的天空染色在地平线以上渐入，保留远处地形。
                float pitchScale = RenderSystem.getProjectionMatrix().m11() / Math.max(0.05f, cam.getUpVector().y());
                float skyBottom = (0.035f - cam.getLookVector().y()) * pitchScale;
                float skyFull = (0.25f - cam.getLookVector().y()) * pitchScale;
                RenderSystem.depthFunc(GL11.GL_LEQUAL);
                drawScreenWash(1f, 0.014f, 0.013f, 0.021f, (float) darken * daylight * 0.99f, skyBottom, skyFull);
                RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            }
        }
        for (ClientStrike73.Strike s : ClientStrike73.active()) {
            double pT = s.portalSeconds(pt);
            if (pT >= 0.05 && pT <= 5.70) renderCloudVortex(ps, cp, s, pT);
        }
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        for (ClientStrike73.Strike s : ClientStrike73.active()) {
            double pT = s.portalSeconds(pt);
            if (pT >= 0 && pT <= 4.30) renderPortal(ps, cam, cp, s, pT);
            if (pT >= Strike73Timeline.FALL_START_T && pT < Strike73Timeline.IMPACT_PORTAL_T) renderFallFx(ps, cam, cp, s, pT);
            if (pT >= Strike73Timeline.IMPACT_FRAMES_END) renderPillars(ps, cp, s, pT - Strike73Timeline.IMPACT_FRAMES_END);
        }
        StrikeFxRenderer.endAdditive();
        renderImpactFrames3D(ps, cam, cp, pt);
    }

    private static void renderNail73(PoseStack ps, Vec3 cp, int id, Vec3 tip) {
        Vec3 d = tip.subtract(cp);
        NailModels models = NailModels.atDistance(d.add(0, 18.0 * SC, 0).length());
        if (!models.ready()) return;
        double k = StrikeFxRenderer.nailK(d);
        float[] fog = StrikeFxRenderer.pushHaze(d.add(0, 18.0 * SC, 0), k);
        MultiBufferSource.BufferSource buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        ps.pushPose();
        ps.translate(d.x * k, d.y * k, d.z * k);
        ps.scale((float) k, (float) k, (float) k);
        ps.mulPose(Axis.YP.rotationDegrees((float) (id * 47 % 360)));
        CelestiaNailRenderer.toModelSpace(ps);
        models.nail73().render(ps, buffers, LightTexture.FULL_BRIGHT);
        ps.popPose();
        buffers.endBatch();
        StrikeFxRenderer.popHaze(fog);
    }

    /** 实时 3D 冲击帧：用真实世界 3D 天钉网格与 3D 冲击几何，天然适配任意角度与距离。 */
    private static void renderImpactFrames3D(PoseStack ps, Camera cam, Vec3 cp, float pt) {
        ClientStrike73.Strike best = null;
        double bestWeight = 0.0;
        double bestPT = 0.0;
        Vec3 camLook = new Vec3(cam.getLookVector());
        for (ClientStrike73.Strike s : ClientStrike73.active()) {
            double pT = s.portalSeconds(pt);
            if (pT < Strike73Timeline.IMPACT_PORTAL_T || pT >= Strike73Timeline.IMPACT_FRAMES_END) continue;
            double dist = cp.distanceTo(s.target());
            Vec3 toTarget = s.target().add(0, 12.0, 0).subtract(cp).normalize();
            double facing = camLook.dot(toTarget);
            double distFade = Strike73Cinematic.isActive() ? 1.0 : 1.0 - Strike73Timeline.smooth((dist - 35.0) / 225.0);
            double faceFade = Strike73Cinematic.isActive() ? 1.0 : Strike73Timeline.smooth((facing + 0.15) / 0.55);
            double w = distFade * faceFade;
            if (w > bestWeight) {
                bestWeight = w;
                best = s;
                bestPT = pT;
            }
        }
        if (best == null || bestWeight <= 0.04) return;

        double span = Strike73Timeline.IMPACT_FRAMES_END - Strike73Timeline.IMPACT_PORTAL_T;
        double dt = bestPT - Strike73Timeline.IMPACT_PORTAL_T;
        double u = dt / span;
        boolean inverse = (u >= 0.30 && u < 0.41) || u >= 0.79;
        float phaseFade = (float) (1.0 - 0.45 * Strike73Timeline.smooth((u - 0.90) / 0.10));
        float alpha = (float) bestWeight * phaseFade;

        // 撞击的明暗切换跟随实时几何，远处看到的全屏底色更淡。
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        float bgAlpha = (inverse ? 0.94f : 0.96f) * alpha;
        drawScreenWash(0f, inverse ? 1f : 0.012f, inverse ? 0.988f : 0.009f,
                inverse ? 0.94f : 0.018f, bgAlpha, -1f, -1f);
        RenderSystem.enableDepthTest();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);

        Vec3 c = best.target();
        float red = inverse ? 0.038f : 1f;
        float green = inverse ? 0.028f : 0.977f;
        float blue = inverse ? 0.025f : 0.866f;
        if (bestPT < Strike73Timeline.PENETRATION_END) {
            Vec3 tip = c.add(0, -Strike73Timeline.penetrationDepth(bestPT), 0);
            Vec3 dNail = tip.subtract(cp);
            NailModels models = NailModels.atDistance(dNail.add(0, 18.0 * SC, 0).length());
            if (models.ready()) {
                RenderSystem.depthMask(true);
                pushNail3D(ps, dNail, StrikeFxRenderer.nailK(dNail), (float) (best.id() * 47 % 360));
                if (u < 0.41) {
                    models.nail73().renderSolid(ps, red, green, blue, alpha);
                } else {
                    models.nail73().renderRim(ps, 0.035f, 0.024f, 0.027f, alpha,
                            red, green, blue, alpha, 1.7f, true, 0.53f);
                }
                ps.popPose();
                RenderSystem.depthMask(false);
            }
        }

        double reach = (14.0 + 52.0 * Math.pow(u, 0.73)) * SC;
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        flatRing3D(ps, cp, c.add(0, 0.65, 0), reach - 1.6 * SC, reach,
                red, green, blue, alpha * 0.90f);
        if (u >= 0.19 && u < 0.30) {
            dome(ps, cp, c, reach, alpha * 0.52f, red, green, blue);
        }
        if (u >= 0.30) {
            renderBlastBlades3D(ps, cam, cp, c.add(0, 3.1, 0), u, red, green, blue, alpha);
        }
        if (!inverse) {
            billboardRect(ps, cam, cp, c.add(0, 2.2, 0), FLARE_H, reach * 1.4, 1.8 * SC,
                    0f, 1f, 0.98f, 0.85f, alpha * 0.92f);
        }

        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static void drawScreenWash(float depth, float r, float g, float b, float alpha, float fadeStart, float fadeEnd) {
        if (fadeStart >= 1f) return;
        Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        try {
            modelView.setIdentity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(new Matrix4f(), VertexSorting.DISTANCE_TO_ORIGIN);
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            BufferBuilder buffer = Tesselator.getInstance().getBuilder();
            buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            float bottom = Math.max(-1f, fadeStart);
            float full = Math.max(-1f, Math.min(1f, fadeEnd));
            if (bottom < full) {
                float bottomAlpha = alpha * (bottom - fadeStart) / (fadeEnd - fadeStart);
                float topAlpha = alpha * (full - fadeStart) / (fadeEnd - fadeStart);
                screenWashBand(buffer, depth, r, g, b, bottom, full, bottomAlpha, topAlpha);
            }
            if (full < 1f) screenWashBand(buffer, depth, r, g, b, full, 1f, alpha, alpha);
            BufferUploader.drawWithShader(buffer.end());
        } finally {
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection, sorting);
        }
    }

    private static void screenWashBand(BufferBuilder buffer, float depth, float r, float g, float b,
                                       float bottom, float top, float bottomAlpha, float topAlpha) {
        buffer.vertex(-1f, bottom, depth).color(r, g, b, bottomAlpha).endVertex();
        buffer.vertex(1f, bottom, depth).color(r, g, b, bottomAlpha).endVertex();
        buffer.vertex(1f, top, depth).color(r, g, b, topAlpha).endVertex();
        buffer.vertex(-1f, top, depth).color(r, g, b, topAlpha).endVertex();
    }

    private static void pushNail3D(PoseStack ps, Vec3 d, double k, float rotY) {
        ps.pushPose();
        ps.translate(d.x * k, d.y * k, d.z * k);
        ps.scale((float) k, (float) k, (float) k);
        ps.mulPose(Axis.YP.rotationDegrees(rotY));
        CelestiaNailRenderer.toModelSpace(ps);
    }

    private static void flatRing3D(PoseStack ps, Vec3 cp, Vec3 center, double rIn, double rOut, float cr, float cg, float cb, float a) {
        if (a <= 0.004f) return;
        Vec3 rel = center.subtract(cp);
        double k = impostor(rel);
        float cx = (float) (rel.x * k), cy = (float) (rel.y * k), cz = (float) (rel.z * k);
        float ri = (float) (rIn * k), ro = (float) (rOut * k);
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        final int N = 48;
        for (int i = 0; i < N; i++) {
            double a0 = 2 * Math.PI * i / N, a1 = 2 * Math.PI * (i + 1) / N;
            float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
            bb.vertex(m, cx + ri * c0, cy, cz + ri * s0).color(cr, cg, cb, a).endVertex();
            bb.vertex(m, cx + ro * c0, cy, cz + ro * s0).color(cr, cg, cb, 0f).endVertex();
            bb.vertex(m, cx + ro * c1, cy, cz + ro * s1).color(cr, cg, cb, 0f).endVertex();
            bb.vertex(m, cx + ri * c1, cy, cz + ri * s1).color(cr, cg, cb, a).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
    }

    private static void renderBlastBlades3D(PoseStack ps, Camera cam, Vec3 cp, Vec3 base,
                                            double progress, float r, float g, float b, float alpha) {
        // 从爆心贴地展开，末梢向上弯。保留弧面的世界位置和真实透视。
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        RenderSystem.setShaderTexture(0, BLAST_BLADE);
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        Matrix4f transform = ps.last().pose();
        Vec3 up = new Vec3(cam.getUpVector());
        double growth = Strike73Timeline.smooth((progress - 0.30) / 0.52);
        for (int ray = 0; ray < 5; ray++) {
            double angle = ray * (2.0 * Math.PI / 5.0) + 0.28;
            Vec3 dir = new Vec3(Math.cos(angle), 0, Math.sin(angle));
            double reach = (24.0 + 18.0 * growth + 3.0 * ray) * SC;
            double height = (7.0 + (ray % 3) * 4.0 + 5.0 * growth) * SC;
            Vec3 previous = base.subtract(cp);
            float previousWidth = (float) (7.2 * SC);
            for (int part = 1; part <= 10; part++) {
                float u = part / 10f;
                Vec3 point = base.add(dir.scale(reach * u)).add(0, height * u * u, 0).subtract(cp);
                float width = (float) ((7.2 - 4.3 * u) * SC);
                Vec3 low = previous.subtract(up.scale(previousWidth));
                Vec3 high = previous.add(up.scale(previousWidth));
                Vec3 nextLow = point.subtract(up.scale(width));
                Vec3 nextHigh = point.add(up.scale(width));
                buffer.vertex(transform, (float) low.x, (float) low.y, (float) low.z).uv(0f, u - 0.1f).color(r, g, b, alpha).endVertex();
                buffer.vertex(transform, (float) high.x, (float) high.y, (float) high.z).uv(1f, u - 0.1f).color(r, g, b, alpha).endVertex();
                buffer.vertex(transform, (float) nextHigh.x, (float) nextHigh.y, (float) nextHigh.z).uv(1f, u).color(r, g, b, alpha).endVertex();
                buffer.vertex(transform, (float) nextLow.x, (float) nextLow.y, (float) nextLow.z).uv(0f, u).color(r, g, b, alpha).endVertex();
                previous = point;
                previousWidth = width;
            }
        }
        BufferUploader.drawWithShader(buffer.end());
    }

    /** 阶段 0：手部日冕放射环 + 白金光矛冲向高空云洞。 */
    private static void renderHandLaunch(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double t) {
        Vec3 hand = s.castPos();
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        double handFade = t < 0.06 ? t / 0.06 : Math.exp(-(t - 0.06) / 0.44);
        if (handFade > 0.01) {
            double cSize = (1.6 + 2.8 * Strike73Timeline.smooth(t / 0.35)) * handFade;
            StrikeFxRenderer.billboard(ps, cam, cp, hand, CORONA, cSize, (float) (t * 0.9), 1f, 0.94f, 0.72f, (float) (0.95 * handFade));
            billboardRect(ps, cam, cp, hand, FLARE_H, cSize * 3.0, cSize * 0.30, 0f, 1f, 0.95f, 0.85f, (float) (0.52 * handFade));
            StrikeFxRenderer.softDisc(ps, cam, hand.subtract(cp).scale(impostor(hand.subtract(cp))), 0.49 * handFade, 1f, 0.96f, 0.84f, (float) (0.68 * handFade));
        }

        double prog = Strike73Timeline.clamp01((t - 0.10) / (Strike73Timeline.LAUNCH_SECONDS - 0.10));
        double headFrac = Math.pow(prog, 0.72);
        double tailFrac = Math.pow(Strike73Timeline.clamp01((t - 0.14) / (Strike73Timeline.LAUNCH_SECONDS - 0.14)), 1.35);
        if (t > Strike73Timeline.LAUNCH_SECONDS) {
            tailFrac = Math.min(1.0, 0.90 + 0.10 * ((t - Strike73Timeline.LAUNCH_SECONDS) / 0.30));
        }
        double spearAlpha = t <= Strike73Timeline.LAUNCH_SECONDS ? 1.0 : Math.max(0.0, 1.0 - (t - Strike73Timeline.LAUNCH_SECONDS) / 0.30);
        if (headFrac > tailFrac + 0.005 && spearAlpha > 0.01) {
            Vec3 from = hand.lerp(portal, tailFrac);
            Vec3 to = hand.lerp(portal, headFrac);
            double wHead = 0.7 + 2.0 * headFrac;
            double wTail = 2.8 + 3.8 * headFrac;
            StrikeFxRenderer.beam(ps, cp, to, from, wHead, wTail, SPEAR, 1f, 0.96f, 0.85f, (float) (0.95 * spearAlpha));
            StrikeFxRenderer.billboard(ps, cam, cp, to, STAR, (3.2 + 7.5 * headFrac) * spearAlpha, 0f, 1f, 0.98f, 0.90f, (float) spearAlpha);
            for (int i = 0; i < 6; i++) {
                double f = tailFrac + (headFrac - tailFrac) * ((i + 0.5) / 6.0);
                Vec3 sp = hand.lerp(portal, f);
                billboardRect(ps, cam, cp, sp, FLARE_H, (4.5 + 8.0 * f) * spearAlpha, (0.55 + 0.9 * f) * spearAlpha, 0f, 1f, 0.92f, 0.72f, (float) (0.65 * spearAlpha));
            }
        }
    }

    private static double cloudAlpha(double pT) {
        double in = Strike73Timeline.smooth((pT - 0.05) / 0.45);
        double out = 1.0 - Strike73Timeline.smooth((pT - 4.70) / 1.00);
        return in * out;
    }

    /** 阶段 1a：暗金乌云涡盘（普通混合）。 */
    private static void renderCloudVortex(PoseStack ps, Vec3 cp, ClientStrike73.Strike s, double pT) {
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        float a = (float) cloudAlpha(pT);
        if (a <= 0.01f) return;
        double rad = (324.0 + 18.0 * Strike73Timeline.smooth(pT / 3.0)) * SC;
        rotatedHorizontalQuad(ps, cp, portal, CLOUD_VORTEX, rad, (float) (pT * 0.047), 1f, 1f, 1f, a);
    }

    /** 阶段 1b：破云虹彩激波云环 + 凯尔特三角法阵（外圆 + 三环相扣三角结）+ 斜向白紫十字闪 + 膨胀太阳光球。 */
    private static void renderPortal(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double pT) {
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        if (pT < 0.75) {
            double u = pT / 0.75;
            double rRing = (22.0 + 224.0 * Math.pow(u, 0.65)) * SC;
            float aRing = (float) (Math.pow(1.0 - u, 1.9) * 0.62);
            rotatedHorizontalQuad(ps, cp, portal.add(0, -3.0, 0), RAINBOW_RING, rRing, (float) (pT * 0.6), 1f, 1f, 1f, aRing);
            if (pT < 0.45) {
                float sa = (float) (1.0 - pT / 0.45);
                StrikeFxRenderer.billboard(ps, cam, cp, portal, STAR, (72.0 + 98.0 * (pT / 0.45)) * SC, 0f, 1f, 0.92f, 0.68f, sa);
            }
        }

        double ringIn = Strike73Timeline.smooth((pT - 0.18) / 0.35);
        double ringOut = 1.0 - Strike73Timeline.smooth((pT - 3.15) / 0.40);
        float ringA = (float) (ringIn * ringOut);
        if (ringA > 0.01f) {
            double charge = Strike73Timeline.smooth(pT / Strike73Timeline.FALL_START_T);
            double open = 0.65 + 0.35 * ringIn;
            double shrink = 1.0 - 0.20 * Strike73Timeline.smooth((pT - 2.65) / 0.45);
            double rad = 44.0 * SC * open * shrink;
            double spin = pT * (0.24 + 0.36 * charge);

            rotatedHorizontalQuad(ps, cp, portal.add(0, -2.0, 0), TRIQUETRA, rad,
                    (float) spin, 1f, 0.98f, 0.91f, ringA);

            // 成阵瞬间斜向白紫十字星芒（portalT 0.22..0.88，还原 ring_crop_1272.jpg）
            if (pT >= 0.22 && pT <= 0.88) {
                double cu = (pT - 0.22) / 0.66;
                float crossA = (float) (Math.sin(Math.PI * cu) * ringA);
                billboardRect(ps, cam, cp, portal, FLARE_H, 52.0 * SC, 3.6 * SC, 0.42f, 1f, 0.96f, 0.98f, crossA * 0.92f);
                billboardRect(ps, cam, cp, portal, FLARE_H, 42.0 * SC, 3.2 * SC, 0.42f + 1.57f, 0.78f, 0.68f, 1f, crossA * 0.82f);
            }

            // 持续膨胀的中心太阳光球（从针尖亮点随 charge 平滑膨胀至炽白）
            double coreU = Strike73Timeline.smooth((pT - 0.50) / (Strike73Timeline.FALL_START_T - 0.50));
            double coreRad = (3.5 + 13.5 * coreU) * SC * (1.0 + 0.08 * Math.sin(pT * 14.0));
            Vec3 rel = portal.subtract(cp);
            double k = impostor(rel);
            StrikeFxRenderer.softDisc(ps, cam, rel.scale(k), coreRad * k, 1f, 0.96f, 0.82f, ringA * (0.65f + 0.35f * (float) coreU));
            billboardRect(ps, cam, cp, portal, FLARE_H, (30.0 + 45.0 * coreU) * SC, (2.5 + 3.5 * coreU) * SC, 0f,
                    1f, 0.90f, 0.94f, ringA * (0.30f + 0.42f * (float) coreU));
        }
    }

    /** 阶段 2：极速下坠 —— 双层 3D 梭形气动压缩鞘、粗壮炽白金尾迹、尖端宽幅矩形七彩水平眩光、地面暖金反光（无冰蓝十字星）。 */
    private static void renderFallFx(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double pT) {
        double u = Strike73Timeline.clamp01((pT - Strike73Timeline.FALL_START_T) / Strike73Timeline.FALL_DURATION);
        Vec3 tip = s.target().add(0, Strike73Timeline.altitude(pT), 0);
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);

        StrikeFxRenderer.beam(ps, cp, tip.add(0, 18.0 * SC, 0), portal, 5.5 * SC, 3.0 * SC, SPEAR, 1f, 0.95f, 0.78f, 0.94f);
        StrikeFxRenderer.beam(ps, cp, tip.add(0, 22.0 * SC, 0), portal, 8.0 * SC, 3.6 * SC, PILLAR, 1f, 0.88f, 0.56f, 0.44f);

        renderAeroSheath(ps, cp, tip.add(0, 4.0 * SC, 0), 9.5 * SC, (46.0 + 18.0 * u) * SC, 0.80f, 1f, 0.96f, 0.84f);
        renderAeroSheath(ps, cp, tip.add(0, 1.0 * SC, 0), 15.0 * SC, (60.0 + 22.0 * u) * SC, 0.36f, 1f, 0.86f, 0.62f);

        // 宽幅矩形七彩水平眩光（full_15.30.jpg）
        billboardRect(ps, cam, cp, tip.add(0, 2.0 * SC, 0), FLARE_H, (90.0 + 68.0 * u) * SC, (5.0 + 4.0 * u) * SC, 0f, 1f, 0.96f, 0.92f, 0.82f);
        Vec3 relTip = tip.subtract(cp);
        double kt = impostor(relTip);
        StrikeFxRenderer.softDisc(ps, cam, relTip.scale(kt), 9.0 * SC * kt, 1f, 0.96f, 0.82f, 0.76f);

        double g = u * u;
        StrikeFxRenderer.flat(ps, cp, s.target().add(0, 0.35, 0), (16.0 + 36.0 * g) * SC, StrikeFxRenderer.GLOW, 1f, 0.88f, 0.58f, (float) (0.75 * g));
    }

    /** 阶段 4：入地后从裂口散出的余光、碎岩和贴地冲击波。 */
    private static void renderAftermathFx(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double pT) {
        double after = pT - Strike73Timeline.IMPACT_PORTAL_T;
        Vec3 c = s.target();

        double r = s.power().shockRadius(after);
        double rmax = s.power().shockRadius() * 1.45;
        if (r > 1.0 && r < rmax) {
            double k = r / rmax;
            float a = (float) (0.65 * Math.pow(1.0 - k, 1.15) * Strike73Timeline.smooth(after / 0.04));
            dome(ps, cp, c, r, a, 1f, 0.94f, 0.78f);
            skirt(ps, cp, c, r * 0.985, 3.0 + 0.055 * r, a * 0.85f, 1f, 0.90f, 0.68f);
        }

        if (pT < Strike73Timeline.IMPACT_FRAMES_END) return;
        double visT = pT - Strike73Timeline.IMPACT_FRAMES_END;

        // 1) 紧凑贴地暖白金爆心 + 10 道放射贴地金光冲波（visT 0..0.26s 快速收束）
        if (visT < 0.26) {
            double bu = visT / 0.26;
            float ba = (float) (Math.pow(1.0 - bu, 1.4));
            Vec3 relBase = c.add(0, 1.5 * SC, 0).subtract(cp);
            double kb = impostor(relBase);
            StrikeFxRenderer.softDisc(ps, cam, relBase.scale(kb), (18.0 + 16.0 * bu) * SC * kb, 1f, 0.96f, 0.84f, ba * 0.85f);
            for (int i = 0; i < 10; i++) {
                double ang = 2 * Math.PI * i / 10.0 + 0.15;
                Vec3 dir = new Vec3(Math.cos(ang), 0.12, Math.sin(ang));
                Vec3 from = c.add(dir.scale(4.0 * SC));
                Vec3 to = c.add(dir.scale((18.0 + 28.0 * bu) * SC));
                StrikeFxRenderer.beam(ps, cp, to, from, 0.6 * SC, 3.2 * SC, BLAST_BLADE, 1f, 0.94f, 0.75f, ba * 0.82f);
            }
        }

        if (visT < 1.55) {
            float ca = (float) (1.0 - Strike73Timeline.smooth((visT - 0.80) / 0.75));
            rotatedHorizontalQuad(ps, cp, c.add(0, 0.4, 0), CRACKS, 26.0 * Strike73Timeline.shaftWidthScale(s.power()), 0f, 1f, 0.92f, 0.68f, ca * 0.95f);
        }
    }

    /** 白闪退开后从井口向上绘制光柱。放在染暗天空之后，保留天幕前的光柱。 */
    private static void renderPillars(PoseStack ps, Vec3 cp, ClientStrike73.Strike s, double visT) {
        double rise = Strike73Timeline.smooth(visT / 0.26);
        double fade = 1.0 - Strike73Timeline.smooth((visT - 0.62) / 0.72);
        if (rise * fade <= 0.01) return;

        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        double scale = Strike73Timeline.shaftWidthScale(s.power());
        Vec3 c = s.target();
        Vec3 core = c.add(0, -1.5, 0);
        Vec3 top = core.add(0, 232.0 * SC * rise, 0);
        float brightness = (float) (fade * Strike73Timeline.smooth(visT / 0.09));
        // 贴图两边各有一段柔边，柱身亮部的直径取地表碎石外圈半径。
        double outerRim = StrikeTimeline.SHAFT_RIM_RADIUS * scale;
        double halfWidth = 0.59 * outerRim;
        StrikeFxRenderer.beam(ps, cp, core, top, halfWidth, halfWidth * 0.82, PILLAR_CORE,
                1f, 1f, 1f, brightness);

        Random rnd = new Random(s.id() * 997L + 73L);
        double spread = 16.0 * scale;
        for (int i = 0; i < 12; i++) {
            double angle = rnd.nextDouble() * Math.PI * 2;
            double fraction = rnd.nextDouble();
            double distance = 3.0 + fraction * spread;
            double width = (0.19 + 0.72 * rnd.nextDouble()) * SC;
            double height = (54.0 + 145.0 * rnd.nextDouble()) * SC;
            double grow = Strike73Timeline.smooth((visT - fraction * 0.16) / 0.36);
            if (grow <= 0.01) continue;
            Vec3 base = c.add(Math.cos(angle) * distance, -1.0, Math.sin(angle) * distance);
            StrikeFxRenderer.beam(ps, cp, base, base.add(0, height * grow, 0), width, width * 0.72, PILLAR,
                    1f, 0.96f, 0.84f, (float) (0.66 * grow * fade));
        }
    }

    /** 55 块朝镜头翻滚的不规则五边形高反差飞溅碎岩（迎光侧炽亮白金，背光侧漆黑剪影）。 */
    private static void renderDebrisChunks(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double visT) {
        if (visT < 0 || visT > 1.7) return;
        Random rnd = new Random(s.id() * 131L + 73L);
        Vec3 c = s.target();
        float fade = (float) (1.0 - Strike73Timeline.smooth((visT - 1.05) / 0.65));
        if (fade <= 0.02f) return;
        Vector3f left = new Vector3f(cam.getLeftVector());
        Vector3f up = new Vector3f(cam.getUpVector());
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 55; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2;
            boolean foreground = i < 12;
            double vHoriz = foreground ? (16.0 + rnd.nextDouble() * 24.0) : (10.0 + rnd.nextDouble() * 32.0);
            double vUp = foreground ? (12.0 + rnd.nextDouble() * 16.0) : (8.0 + rnd.nextDouble() * 24.0);
            double x = c.x + Math.cos(ang) * (4.0 + vHoriz * visT);
            double y = c.y + 1.2 + vUp * visT - 12.0 * visT * visT;
            double z = c.z + Math.sin(ang) * (4.0 + vHoriz * visT);
            float rot = (float) (rnd.nextFloat() * 6.28f + visT * (rnd.nextBoolean() ? 3.8 : -3.8));
            double sizeRoll = rnd.nextDouble();
            if (y < c.y - s.pitDepth()) continue;
            Vec3 rel = new Vec3(x, y, z).subtract(cp);
            double k = impostor(rel);
            Vec3 o = rel.scale(k);
            float sz = (float) ((foreground ? (0.7 + 0.85 * sizeRoll) : (0.30 + 0.70 * sizeRoll)) * SC * k);
            float cos = (float) Math.cos(rot), sin = (float) Math.sin(rot);
            Vector3f ax = new Vector3f(left).mul(cos).add(new Vector3f(up).mul(sin)).mul(sz);
            Vector3f ay = new Vector3f(up).mul(cos).sub(new Vector3f(left).mul(sin)).mul(sz * 0.72f);
            float cx = (float) o.x, cy = (float) o.y, cz = (float) o.z;
            // 五边形碎岩（由两片共用中心底边的三角形拼成 QUADS）：下/左迎光炽白金，上/右背光漆黑剪影
            float x0 = cx - ax.x * 1.1f - ay.x * 0.6f, y0 = cy - ax.y * 1.1f - ay.y * 0.6f, z0 = cz - ax.z * 1.1f - ay.z * 0.6f;
            float x1 = cx + ax.x * 0.9f - ay.x * 1.0f, y1 = cy + ax.y * 0.9f - ay.y * 1.0f, z1 = cz + ax.z * 0.9f - ay.z * 1.0f;
            float x2 = cx + ax.x * 1.15f + ay.x * 0.35f, y2 = cy + ax.y * 1.15f + ay.y * 0.35f, z2 = cz + ax.z * 1.15f + ay.z * 0.35f;
            float x3 = cx + ax.x * 0.15f + ay.x * 1.15f, y3 = cy + ax.y * 0.15f + ay.y * 1.15f, z3 = cz + ax.z * 0.15f + ay.z * 1.15f;
            float x4 = cx - ax.x * 0.95f + ay.x * 0.75f, y4 = cy - ax.y * 0.95f + ay.y * 0.75f, z4 = cz - ax.z * 0.95f + ay.z * 0.75f;
            bb.vertex(m, x0, y0, z0).color(1f, 0.96f, 0.80f, fade).endVertex();
            bb.vertex(m, x1, y1, z1).color(1f, 0.92f, 0.68f, fade).endVertex();
            bb.vertex(m, x2, y2, z2).color(0.06f, 0.05f, 0.04f, fade).endVertex();
            bb.vertex(m, x3, y3, z3).color(0.05f, 0.04f, 0.04f, fade).endVertex();

            bb.vertex(m, x0, y0, z0).color(1f, 0.96f, 0.80f, fade).endVertex();
            bb.vertex(m, x3, y3, z3).color(0.05f, 0.04f, 0.04f, fade).endVertex();
            bb.vertex(m, x4, y4, z4).color(0.08f, 0.06f, 0.05f, fade).endVertex();
            bb.vertex(m, x0, y0, z0).color(1f, 0.96f, 0.80f, fade).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static void renderDustCloud(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double after) {
        if (after < 0 || after > 14) return;
        double grow = 1 - Math.exp(-after / 1.8);
        double R = (10 + 44 * grow) * NailScale.CRATER * s.power().crater();
        double fade = Strike73Timeline.smooth(after / 0.25) * (1 - Strike73Timeline.smooth((after - 5.0) / 9.0));
        double warm = Math.exp(-after / 1.0);
        Random rnd = new Random(s.id() * 53L + 17L);
        for (int i = 0; i < 24; i++) {
            double th = rnd.nextDouble() * Math.PI * 2, el = rnd.nextDouble() * 1.0, rf = 0.55 + 0.45 * rnd.nextDouble();
            double y = s.target().y + R * rf * Math.sin(el) * 0.7 + after * (0.9 + 0.7 * rnd.nextDouble());
            Vec3 p = new Vec3(s.target().x + R * rf * Math.cos(el) * Math.cos(th), y, s.target().z + R * rf * Math.cos(el) * Math.sin(th));
            double size = 9 + 0.42 * R * (0.7 + 0.6 * rnd.nextDouble());
            float g = (float) (0.38 + 0.08 * rnd.nextDouble());
            float cr = (float) (g + (1.0 - g) * warm), cg = (float) (g * 0.92 + (0.68 - g * 0.92) * warm), cb = (float) (g * 0.85 + (0.35 - g * 0.85) * warm);
            double near = Strike73Timeline.clamp01((p.distanceTo(cp) - size * 0.5 - 6) / 24);
            StrikeFxRenderer.billboard(ps, cam, cp, p, StrikeFxRenderer.SMOKE, size, (float) (th + after * 0.06), cr, cg, cb, (float) (0.74 * fade * near));
        }
    }

    private static void renderAeroSheath(PoseStack ps, Vec3 cp, Vec3 tip, double rx, double height, float a, float cr, float cg, float cb) {
        if (a <= 0.004f) return;
        Vec3 rel = tip.add(0, height * 0.45, 0).subtract(cp);
        double k = impostor(rel);
        final int U = 32, V = 14;
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        double[][] pts = new double[(U + 1) * (V + 1)][];
        for (int j = 0; j <= V; j++) {
            double vf = (double) j / V;
            double profile = Math.sin(Math.PI * Math.pow(vf, 0.72));
            double yWorld = tip.y + vf * height;
            for (int i = 0; i <= U; i++) {
                double th = 2 * Math.PI * i / U;
                double nx = Math.cos(th), nz = Math.sin(th);
                double xWorld = tip.x + rx * profile * nx;
                double zWorld = tip.z + rx * profile * nz;
                double vx = (xWorld - cp.x) * k, vy = (yWorld - cp.y) * k, vz = (zWorld - cp.z) * k;
                double vl = Math.sqrt(vx * vx + vy * vy + vz * vz) + 1e-6;
                double rim = 1.0 - Math.abs((nx * vx + nz * vz) / vl);
                double tipFade = Math.sin(Math.PI * vf);
                pts[j * (U + 1) + i] = new double[]{vx, vy, vz, a * (0.18 + 0.82 * Math.pow(rim, 1.8)) * tipFade};
            }
        }
        for (int j = 0; j < V; j++) {
            for (int i = 0; i < U; i++) {
                int[] q = {j * (U + 1) + i, (j + 1) * (U + 1) + i, (j + 1) * (U + 1) + i + 1, j * (U + 1) + i + 1};
                for (int idx : q) {
                    double[] v = pts[idx];
                    bb.vertex(m, (float) v[0], (float) v[1], (float) v[2]).color(cr, cg, cb, (float) v[3]).endVertex();
                }
            }
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    /** 面向相机的矩形贴片（halfW / halfH 为世界半宽高）。 */
    private static void billboardRect(PoseStack ps, Camera cam, Vec3 camPos, Vec3 world, ResourceLocation tex,
                                      double halfW, double halfH, float rot, float r, float g, float b, float a) {
        if (a <= 0.001f || halfW <= 0 || halfH <= 0) return;
        Vec3 d = world.subtract(camPos);
        double k = impostor(d);
        Vec3 c = d.scale(k);
        float sw = (float) (halfW * k), sh = (float) (halfH * k);
        Vector3f left = new Vector3f(cam.getLeftVector());
        Vector3f up = new Vector3f(cam.getUpVector());
        float cos = (float) Math.cos(rot), sin = (float) Math.sin(rot);
        Vector3f ax = new Vector3f(left).mul(cos).add(new Vector3f(up).mul(sin)).mul(sw);
        Vector3f ay = new Vector3f(up).mul(cos).sub(new Vector3f(left).mul(sin)).mul(sh);
        StrikeFxRenderer.quad(ps, tex, (float) c.x, (float) c.y, (float) c.z, ax, ay, r, g, b, a);
    }

    private static void rotatedHorizontalQuad(PoseStack ps, Vec3 cp, Vec3 world, ResourceLocation tex, double radius, float rot,
                                              float r, float g, float b, float a) {
        if (a <= 0.002f || radius <= 0) return;
        Vec3 d = world.subtract(cp);
        double k = impostor(d);
        Vec3 c = d.scale(k);
        float s = (float) (radius * k);
        float cos = (float) Math.cos(rot), sin = (float) Math.sin(rot);
        Vector3f ax = new Vector3f(s * cos, 0, s * sin);
        Vector3f ay = new Vector3f(-s * sin, 0, s * cos);
        StrikeFxRenderer.quad(ps, tex, (float) c.x, (float) c.y, (float) c.z, ax, ay, r, g, b, a);
    }

    private static void dome(PoseStack ps, Vec3 cp, Vec3 c, double r, float a, float cr, float cg, float cb) {
        if (a <= 0.003f) return;
        final int U = 56, V = 14;
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        double[][] px = new double[(U + 1) * (V + 1)][];
        for (int j = 0; j <= V; j++) {
            double phi = (Math.PI / 2) * j / V;
            for (int i = 0; i <= U; i++) {
                double th = 2 * Math.PI * i / U;
                double nx = Math.cos(phi) * Math.cos(th), ny = Math.sin(phi), nz = Math.cos(phi) * Math.sin(th);
                double x = c.x + r * nx, y = c.y + r * ny, z = c.z + r * nz;
                double vx = x - cp.x, vy = y - cp.y, vz = z - cp.z, vl = Math.sqrt(vx * vx + vy * vy + vz * vz) + 1e-6;
                double rim = 1 - Math.abs((nx * vx + ny * vy + nz * vz) / vl);
                double base = 1 - 0.5 * Math.sin(phi);
                px[j * (U + 1) + i] = new double[]{vx, vy, vz, a * (0.10 + 0.90 * Math.pow(rim, 2.4)) * base};
            }
        }
        for (int j = 0; j < V; j++) {
            for (int i = 0; i < U; i++) {
                int[] q = {j * (U + 1) + i, (j + 1) * (U + 1) + i, (j + 1) * (U + 1) + i + 1, j * (U + 1) + i + 1};
                for (int idx : q) {
                    double[] v = px[idx];
                    bb.vertex(m, (float) v[0], (float) v[1], (float) v[2]).color(cr, cg, cb, (float) v[3]).endVertex();
                }
            }
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static void skirt(PoseStack ps, Vec3 cp, Vec3 c, double r, double h, float a, float cr, float cg, float cb) {
        if (a <= 0.003f) return;
        final int U = 64;
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < U; i++) {
            double t0 = 2 * Math.PI * i / U, t1 = 2 * Math.PI * (i + 1) / U;
            float x0 = (float) (c.x + r * Math.cos(t0) - cp.x), z0 = (float) (c.z + r * Math.sin(t0) - cp.z);
            float x1 = (float) (c.x + r * Math.cos(t1) - cp.x), z1 = (float) (c.z + r * Math.sin(t1) - cp.z);
            float yb = (float) (c.y - 2 - cp.y), yt = (float) (c.y + h - cp.y);
            bb.vertex(m, x0, yb, z0).color(cr, cg, cb, a).endVertex();
            bb.vertex(m, x0, yt, z0).color(cr, cg, cb, 0f).endVertex();
            bb.vertex(m, x1, yt, z1).color(cr, cg, cb, 0f).endVertex();
            bb.vertex(m, x1, yb, z1).color(cr, cg, cb, a).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static double impostor(Vec3 rel) {
        double dist = rel.length();
        return dist < 1e-3 ? 1.0 : Math.min(1.0, IMPOSTOR_DISTANCE / dist);
    }
}

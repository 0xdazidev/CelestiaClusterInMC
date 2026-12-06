package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientNails;
import dev.celestianail.strike.NailRegistry;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailAnomaly;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

import static dev.celestianail.entity.NailAnomaly.*;

/**
 * 天钉异象：天钉上空的十字光柱（见 NailAnomaly 里的参考描述和时间线）。
 * <p>
 * 全部是加色贴片：光柱 / 光针 / 横臂 / 长光痕是绕自身轴线朝向镜头的光带，十字星竖轴始终对齐世界竖直方向，
 * 光点和光球是普通的朝镜头贴片。贴图亮度预乘在灰度里（alpha 恒为 1），颜色和强度全靠顶点颜色。
 * 在云和天气画完之后画（这一阶段原版已把镜头旋转乘进模型视图矩阵，所以顶点只减去镜头位置，不再乘 PoseStack），
 * 开深度测试：地形、天钉、云挡在前面时会被挡住。交叉点远到超出远裁剪面时，整组顶点按同一比例往镜头挪近（角大小不变）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class NailAnomalyRenderer {
    private static final ResourceLocation STAR = CelestiaNailMod.id("textures/fx/anomaly_star.png");
    private static final ResourceLocation BEAM = CelestiaNailMod.id("textures/fx/anomaly_beam.png");
    private static final ResourceLocation GLOW = CelestiaNailMod.id("textures/fx/crystal_glow.png");
    private static final ResourceLocation SPARK = CelestiaNailMod.id("textures/fx/anomaly_spark.png");
    private static final ResourceLocation SHELL = CelestiaNailMod.id("textures/fx/eitr_shell.png");
    private static final ResourceLocation SEAL = CelestiaNailMod.id("textures/fx/eitr_seal.png");

    /** 白芯、蓝晕、金色、暖白光球；地原胚质的淡紫外壳、紫色 / 蓝色封印丝带、金色外壳。 */
    private static final float[] WHITE = {0.86f, 0.93f, 1.0f}, BLUE = {0.30f, 0.56f, 1.0f}, GOLD = {1.0f, 0.78f, 0.40f}, WARM = {1.0f, 0.93f, 0.80f},
            LAVENDER = {0.62f, 0.50f, 1.0f}, PURPLE = {0.62f, 0.28f, 1.0f}, SEAL_BLUE = {0.36f, 0.42f, 1.0f}, GOLD_SHELL = {1.0f, 0.88f, 0.62f};

    private static final BufferBuilder B_STAR = new BufferBuilder(1 << 12), B_BEAM = new BufferBuilder(1 << 12), B_GLOW = new BufferBuilder(1 << 14),
            B_SPARK = new BufferBuilder(1 << 13), B_SHELL = new BufferBuilder(1 << 10), B_SEAL = new BufferBuilder(1 << 10);

    private NailAnomalyRenderer() { }

    // ---- 每帧的公共状态 ----
    private static Vec3 cp;
    private static double k;          // 替身缩放（1 = 不挪）
    private static Camera cam;
    private static float far = 1f;     // 远处的整体衰减
    /** 贴片和光带的尺寸倍数：光柱、十字星、没入特效随天钉放大（NailScale）；拿在手上的地原胚质不放大。 */
    private static double ws = 1;

    // ---- 透过云层：十字星在冠顶以上两百多格、比云层高，从下面看会被云挡住。画云之前把深度存一份，
    // 画异象时临时换回这份（只有地形、实体、粒子的深度），画完再还原——异象只被地形和实体挡，光透过云层。
    // "极佳"画质下云画在单独的缓冲里、不写主深度，就不用换。----
    private static com.mojang.blaze3d.pipeline.TextureTarget preCloudDepth, savedDepth;
    private static boolean depthSaved;
    private static final Matrix4f SHADER_PACK_MODEL_VIEW = new Matrix4f();
    private static final Matrix4f SHADER_PACK_PROJECTION = new Matrix4f();
    private static boolean shaderPackMatricesReady;

    private static com.mojang.blaze3d.pipeline.TextureTarget ensure(com.mojang.blaze3d.pipeline.TextureTarget t, com.mojang.blaze3d.pipeline.RenderTarget main) {
        if (t == null || t.width != main.width || t.height != main.height) {
            if (t != null) t.destroyBuffers();
            t = new com.mojang.blaze3d.pipeline.TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        }
        return t;
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        var stage = event.getStage();
        if (stage != RenderLevelStageEvent.Stage.AFTER_PARTICLES
                && stage != RenderLevelStageEvent.Stage.AFTER_WEATHER
                && stage != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        Minecraft mc = Minecraft.getInstance();
        if (ModList.get().isLoaded("oculus") && net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse()) {
            // Oculus 在 LevelRenderer 内替换原版着色器。等光影合成结束，再用原来的加色贴图绘制异象。
            depthSaved = false;
            if (stage == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
                shaderPackMatricesReady = ClientNails.anyAnomaly();
                if (shaderPackMatricesReady) {
                    SHADER_PACK_MODEL_VIEW.set(RenderSystem.getModelViewMatrix());
                    SHADER_PACK_PROJECTION.set(RenderSystem.getProjectionMatrix());
                }
            } else if (stage == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
                if (shaderPackMatricesReady && mc.level != null) renderAfterShaderPack(event, mc);
                shaderPackMatricesReady = false;
            }
            return;
        }
        if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            if (mc.level != null && ClientNails.anyAnomaly() && !Minecraft.useShaderTransparency()) {
                var main = mc.getMainRenderTarget();
                preCloudDepth = ensure(preCloudDepth, main);
                preCloudDepth.copyDepthFrom(main);
                main.bindWrite(false);
                depthSaved = true;
            }
            return;
        }
        if (stage != RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        ClientLevel level = mc.level;
        if (level == null || !ClientNails.anyAnomaly()) {
            depthSaved = false;
            return;
        }
        var main = mc.getMainRenderTarget();
        boolean swap = depthSaved && preCloudDepth != null && preCloudDepth.width == main.width && preCloudDepth.height == main.height;
        depthSaved = false;
        if (swap) {
            savedDepth = ensure(savedDepth, main);
            savedDepth.copyDepthFrom(main);
            main.copyDepthFrom(preCloudDepth);
            main.bindWrite(false);
        }
        try {
            renderAll(event, mc, level);
        } finally {
            if (swap) {
                main.copyDepthFrom(savedDepth);
                main.bindWrite(false);
            }
        }
    }

    private static void renderAfterShaderPack(RenderLevelStageEvent event, Minecraft mc) {
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        RenderSystem.backupProjectionMatrix();
        float[] color = RenderSystem.getShaderColor();
        float red = color[0], green = color[1], blue = color[2], alpha = color[3];
        try {
            modelView.setIdentity();
            modelView.mulPoseMatrix(SHADER_PACK_MODEL_VIEW);
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(SHADER_PACK_PROJECTION, VertexSorting.DISTANCE_TO_ORIGIN);
            RenderSystem.setShaderColor(1, 1, 1, 1);
            RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
            mc.getMainRenderTarget().bindWrite(true);
            renderAll(event, mc, mc.level);
        } finally {
            RenderSystem.setShaderColor(red, green, blue, alpha);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    private static void renderAll(RenderLevelStageEvent event, Minecraft mc, ClientLevel level) {
        cam = event.getCamera();
        cp = cam.getPosition();
        float pt = event.getPartialTick();
        // 视距内的天钉用实体的实时位置（悬浮时的上下浮动），视距外按登记的位置
        java.util.Map<java.util.UUID, CelestiaNailEntity> live = new java.util.HashMap<>();
        for (Entity e : level.entitiesForRendering())
            if (e instanceof CelestiaNailEntity n && n.hasAnomaly()) live.put(n.getUUID(), n);
        begin(B_STAR); begin(B_BEAM); begin(B_GLOW); begin(B_SPARK); begin(B_SHELL); begin(B_SEAL);
        for (NailRegistry.Entry a : ClientNails.all()) {
            if (!a.hasAnomaly()) continue;
            CelestiaNailEntity n = live.get(a.id());
            double t, x, z, tip;
            Vec3 origin = n != null ? n.anomalyOrigin() : null;     // 光球只有天钉在视距内时才画
            if (n != null) {
                t = n.anomalySeconds(pt);
                x = Mth.lerp(pt, n.xo, n.getX()); z = Mth.lerp(pt, n.zo, n.getZ());
                tip = CelestiaNailRenderer.tipY(n, pt);
            } else {
                t = ClientNails.anomalySeconds(a, level, pt);
                x = a.x(); z = a.z();
                tip = ClientNails.tipY(a, level, pt);
            }
            // 地下空腔里的天钉：十字星悬在地面以上的高空（按正常悬浮时的冠顶算），光柱从地下的冠顶沿贯穿孔射上去
            double bob = dev.celestianail.entity.NailMotion.hoverBob((level.getGameTime() % 2_400_000L + pt) / 20.0);
            double crossCrown = CelestiaNailEntity.crossCrown(tip, a.groundY(), a.underground(), bob);
            render(level, a.id(), t, x, tip, crossCrown, z, origin, pt, mc.gameRenderer.getDepthFar());
        }
        StrikeFxRenderer.beginAdditive();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        draw(B_BEAM, BEAM);
        draw(B_GLOW, GLOW);
        draw(B_SEAL, SEAL);
        draw(B_SHELL, SHELL);
        draw(B_SPARK, SPARK);
        draw(B_STAR, STAR);
        StrikeFxRenderer.endAdditive();
    }

    private static void begin(BufferBuilder b) {
        b.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
    }

    private static void draw(BufferBuilder b, ResourceLocation tex) {
        RenderSystem.setShaderTexture(0, tex);
        BufferUploader.drawWithShader(b.end());
    }

    private static void render(ClientLevel level, java.util.UUID id, double t, double x, double tip, double crossCrown, double z, Vec3 origin, float pt, float depthFar) {
        if (t < 0) return;
        double gs = (level.getGameTime() % 2_400_000L + pt) / 20.0;
        double crown = tip + CelestiaNailEntity.NAIL_HEIGHT;
        Vec3 cross = new Vec3(x, crossCrown + CROSS_HEIGHT, z);
        double dist = cross.distanceTo(cp);
        k = Math.min(1.0, Math.max(256.0, depthFar * 0.45) / Math.max(1e-3, dist));
        // 很远时稍微淡一点（大气），3 km 外约一半
        far = (float) (1.0 / (1.0 + Math.pow(dist / 3000.0, 2)));
        double phase = (id.getLeastSignificantBits() & 0xffff) / 1000.0;

        // 1. 地原胚质：使用者手前出现被紫色封印缠住的金色光球 → 封印散开 → 金球飞向天钉 → 没入（金色爆闪 + 一圈金色光点）
        Vec3 mid = new Vec3(x, tip + 17.8 * S, z);
        if (origin != null && t < ENTER + 3.0) {
            Vec3 dir = new Vec3(origin.x - x, 0, origin.z - z);
            dir = dir.lengthSqr() < 1e-6 ? new Vec3(0, 0, -1) : dir.normalize();
            Vec3 entry = mid.add(dir.scale(2.4 * S));
            if (t < ENTER) {
                ws = 1;
                renderOrb(t, gs, origin, entry);
            } else {
                ws = S;
                renderEntry(t - ENTER, gs, entry, dir);
            }
        }
        ws = S;

        double shimmer = 0.92 + 0.08 * Math.sin(gs * 2.3 + phase);
        double sc = 1;
        double b = t - BLOOM;
        if (b >= 0) {
            sc = b < 0.25 ? 1.3 * smooth(b / 0.25) : 1.3 - 0.3 * smooth((b - 0.25) / 0.5);
            sc *= 1 + 0.05 * Math.sin(gs * 3.1 + phase);
        }
        // 2. 下段光柱：从冠顶冲到十字星的下尖刺（先快后慢）；最上面一截收细，和空心尖刺的两条亮边接上
        double grow = easeOut((t - BEAM_START) / (BEAM_END - BEAM_START));
        double junction = cross.y - STAR_H * 0.72;          // 和下尖刺重叠一截（尖刺最尖的那段很淡）
        if (grow > 0) {
            Vec3 base = new Vec3(x, crown + 2, z);
            Vec3 top = base.add(0, (junction - base.y) * grow, 0);
            double w = 0.5 + 0.5 * grow;
            Vec3 neck = new Vec3(x, Math.min(top.y, junction - 10 * S), z);
            ribbon(B_BEAM, base, neck, 3.0 * w, 6.5 * w, BLUE, 0.30 * shimmer, BLUE, 0.8 * shimmer);
            ribbon(B_BEAM, base, neck, 0.6 * w, 1.6 * w, WHITE, 0.5 * shimmer, WHITE, 1.0);
            if (top.y > neck.y) {   // 最上面一截收细，接进空心尖刺
                ribbon(B_BEAM, neck, top, 6.5 * w, 3.0 * w, BLUE, 0.8 * shimmer, BLUE, 0.25 * shimmer);
                ribbon(B_BEAM, neck, top, 1.6 * w, 0.5 * w, WHITE, 1.0, WHITE, 0.55);
            }
            if (grow < 1) sprite(B_GLOW, top, 7 + 5 * (1 - grow), WHITE, (float) (0.9 * (1 - grow * grow)));   // 往上冲的光头
        }

        // 3. 十字星：绽开时先冲到 1.3 倍再回落，之后轻微闪烁。空心：只有轮廓亮，中心透出天空（贴图里中心是暗的，周围不再叠柔光）
        if (b >= 0) {
            float tw = (float) (0.9 + 0.1 * Math.sin(gs * 4.7 + phase));
            ws = 1;                                              // STAR_W / STAR_H 已经乘过 NailScale
            upright(B_STAR, cross, STAR_W * sc, STAR_H * sc, WHITE, tw);
            ws = S;
            double flash = 1 - smooth(b / 0.7);
            if (flash > 0) sprite(B_GLOW, cross, 30 + 30 * b, WHITE, (float) (0.9 * flash));

            // 4. 横臂：从横向尖刺的尖端往外 0.8 s 内伸出，臂上一串 ✦ 星点依次亮起、各自闪烁
            double arm = easeOut(b / 0.8);
            Vec3 side = horizontalSide(cross);
            double tipX = STAR_W * 0.72 * sc;
            if (arm > 0) {
                double len = ARM_LENGTH * arm;
                for (int s2 = -1; s2 <= 1; s2 += 2) {
                    Vec3 from = cross.add(side.scale(s2 * tipX * 0.9));
                    ribbon(B_BEAM, from, from.add(side.scale(s2 * len)), 0.35, 0.1, WHITE, 0.7, WHITE, 0.08);
                }
                for (int i = 0; i < 6; i++) {
                    double d = tipX + (1.5 + i * 2.6) * S;
                    if (d > tipX + len) break;
                    double on = smooth((b - 0.25 - 0.09 * i) / 0.25);
                    if (on <= 0) continue;
                    for (int s2 = -1; s2 <= 1; s2 += 2) {
                        float tw2 = (float) (on * (0.55 + 0.45 * Math.sin(gs * 5.0 + i * 1.3 + s2 * 0.7 + phase)));
                        upright(B_SPARK, cross.add(side.scale(s2 * d)), 1.1, 1.5, WHITE, tw2);
                    }
                }
            }

            // 5. 上段光针：从上尖刺的尖端往上长，比下段细得多、越往上越细
            double needle = easeOut((b - 0.2) / 0.9);
            if (needle > 0) {
                Vec3 from = cross.add(0, STAR_H * 0.72 * sc, 0);
                Vec3 top = from.add(0, NEEDLE_LENGTH * needle, 0);
                ribbon(B_BEAM, from, top, 2.0, 0.3, BLUE, 0.4 * shimmer, BLUE, 0.05);
                ribbon(B_BEAM, from, top, 0.5, 0.06, WHITE, 0.95, WHITE, 0.35);
            }
        }

        // 6. 装饰：水平长光痕、光针边的星点、下段一侧往上流的一列光点、绕着光柱飘的暖白光球
        double decor = smooth((t - DECOR_START) / (DECOR_END - DECOR_START));
        if (decor > 0) {
            Vec3 side = horizontalSide(cross);
            for (int s2 = -1; s2 <= 1; s2 += 2) {
                Vec3 from = cross.add(side.scale(s2 * STAR_W * 0.6));
                ribbon(B_BEAM, from, cross.add(side.scale(s2 * STREAK_LENGTH)), 0.5, 0.2, BLUE, 0.22 * decor, BLUE, 0.0);
            }
            Vec3 needleTop = cross.add(0, NEEDLE_LENGTH, 0);
            sprite(B_GLOW, needleTop, 2.2, WHITE, (float) (0.6 * decor));
            for (int i = 0; i < 10; i++) {
                double h = (6 + i * 8.5) * S;
                double off = (i % 2 == 0 ? 1 : -1) * (0.9 + 0.5 * ((i * 7) % 3)) * S;
                float tw = (float) (decor * (0.45 + 0.4 * Math.sin(gs * 3.7 + i * 2.1 + phase)));
                sprite(B_GLOW, cross.add(side.scale(off)).add(0, h, 0), 0.55, WHITE, tw);
            }
            // 光点列：在光柱右边 3.2 格，每 6 格一个，以 4 格/秒往上流
            double lowLen = cross.y - (crown + 2);
            double step = 6.0 * S;
            double flow = (gs * 4.0 * S) % step;
            for (double h = flow; h < lowLen - 4; h += step) {
                double edge = smooth(h / (20 * S)) * smooth((lowLen - 4 - h) / (20 * S));
                sprite(B_GLOW, new Vec3(x, crown + 2 + h, z).add(side.scale(3.2 * S)), 0.55, WHITE, (float) (0.75 * decor * edge));
            }
            // 光球：5 个，高度在下段的 15%–90%，绕光柱慢慢转、上下浮动
            double[] hf = {0.15, 0.32, 0.55, 0.74, 0.9};
            for (int i = 0; i < hf.length; i++) {
                double ang = i * 2.4 + gs * 0.15 + phase;
                double rad = (3.5 + 3.0 * ((i * 5) % 3) / 2.0) * S;
                double y = crown + 2 + lowLen * hf[i] + 3 * S * Math.sin(gs * 0.6 + i * 1.7);
                Vec3 p = new Vec3(x + Math.cos(ang) * rad, y, z + Math.sin(ang) * rad);
                sprite(B_GLOW, p, 3.6, WARM, (float) (0.6 * decor));
                sprite(B_GLOW, p, 1.3, WHITE, (float) (0.95 * decor));
            }
        }
    }

    /** 地原胚质飞入天钉之前：出现、封印散开、飞行。 */
    private static void renderOrb(double t, double gs, Vec3 origin, Vec3 entry) {
        double appear = smooth(t / SUMMON_END);
        double sealGone = smooth((t - SEAL_START) / (SEAL_END - SEAL_START));
        double fly = (t - FLY_START) / (FLY_END - FLY_START);
        Vec3 p = orbPos(t, origin, entry);
        float a = (float) appear;
        double r = 0.34 * (0.4 + 0.6 * appear) * (1 + 0.04 * Math.sin(gs * 9));
        // 金色光核：封印散开后更亮
        float core = (float) (a * (0.75 + 0.25 * sealGone));
        sprite(B_GLOW, p, r * 0.9, WHITE, core);
        sprite(B_GLOW, p, r * 1.7, GOLD, core * 0.9f);
        sprite(B_GLOW, p, r * 3.0, GOLD, core * 0.35f);
        // 外壳：散开前是淡紫色，之后变成金白色
        float[] shellCol = mix(LAVENDER, GOLD_SHELL, sealGone);
        spriteRot(B_SHELL, p, r * 1.25, gs * 0.4, shellCol, a * 0.85f);
        // 封印：两层紫 / 蓝丝带反向旋转，散开时往外扩、变淡
        float seal = (float) (a * (1 - sealGone));
        if (seal > 0.003f) {
            double sr = r * (1.3 + 1.4 * sealGone);
            spriteRot(B_SEAL, p, sr, gs * 1.4, PURPLE, seal * 0.85f);
            spriteRot(B_SEAL, p, sr * 1.06, -gs * 1.1 + 2.0, SEAL_BLUE, seal * 0.6f);
            // 散开时甩出的紫色光点
            if (sealGone > 0) {
                for (int i = 0; i < 10; i++) {
                    double ang = i * 2.39996, rr = r * (1.4 + 3.5 * sealGone);
                    Vec3 off = new Vec3(Math.cos(ang) * rr, Math.sin(ang * 1.7) * rr * 0.7, Math.sin(ang) * rr);
                    sprite(B_GLOW, p.add(off), 0.07 + 0.05 * (i % 3), PURPLE, (float) (seal * 1.2));
                }
            }
        }
        // 飞行：金色拖尾
        if (fly > 0) {
            Vec3 back = orbPos(Math.max(FLY_START, t - 0.18), origin, entry);
            ribbon(B_BEAM, back, p, 0.05, r * 0.9, GOLD, 0.0, GOLD, 0.9);
            sprite(B_GLOW, p, r * 3.2, GOLD, (float) (0.35 * fly));
        }
    }

    private static Vec3 orbPos(double t, Vec3 origin, Vec3 entry) {
        double fly = clamp01((t - FLY_START) / (FLY_END - FLY_START));
        double e = fly * fly * (3 - 2 * fly) * 0.35 + easeIn(fly) * 0.65;     // 先慢后快
        Vec3 p = origin.add(entry.subtract(origin).scale(e));
        double arc = Math.sin(Math.PI * fly) * Math.min(6, origin.distanceTo(entry) * 0.12);   // 微微往上拱的弧线
        double bob = t < FLY_START ? 0.06 * Math.sin(t * 5) : 0;
        return p.add(0, arc + bob, 0);
    }

    /** 没入天钉之后：金色爆闪、一圈往外扩散的金色光点、外壳上留一团慢慢消散的金光。 */
    private static void renderEntry(double dt, double gs, Vec3 entry, Vec3 dir) {
        double flash = 1 - smooth(dt / 0.6);
        if (flash > 0) {
            sprite(B_GLOW, entry, 4 + 14 * dt, GOLD, (float) (0.95 * flash));
            sprite(B_GLOW, entry, 1.5 + 3 * dt, WHITE, (float) flash);
        }
        double ring = 1 - smooth((dt - 0.3) / 1.4);
        if (ring > 0) {
            // 光环所在的平面：竖直、垂直于飞来的方向
            Vec3 u = new Vec3(-dir.z, 0, dir.x), v = new Vec3(0, 1, 0);
            double rr = (1.5 + 8 * easeOut(dt / 1.4)) * S;
            for (int i = 0; i < 28; i++) {
                double ang = i * 2 * Math.PI / 28 + dt * 0.4;
                Vec3 pnt = entry.add(dir.scale(0.6 * S)).add(u.scale(Math.cos(ang) * rr)).add(v.scale(Math.sin(ang) * rr));
                float tw = (float) (ring * (0.5 + 0.5 * Math.sin(gs * 7 + i * 1.9)));
                sprite(B_SPARK, pnt, 0.35 + 0.2 * (i % 3), GOLD, tw);
            }
        }
        double after = 1 - smooth(dt / 2.8);
        if (after > 0) sprite(B_GLOW, entry, 3.5, GOLD, (float) (0.6 * after));
    }

    private static float[] mix(float[] a, float[] b, double k) {
        float f = (float) clamp01(k);
        return new float[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f};
    }

    // ---- 几何 ----

    /** 水平、垂直于视线的方向（横臂和长光痕沿这个方向伸出，从任何角度看都是横的）。 */
    private static Vec3 horizontalSide(Vec3 at) {
        Vec3 v = at.subtract(cp);
        Vec3 s = new Vec3(-v.z, 0, v.x);
        double l = s.length();
        return l < 1e-4 ? new Vec3(1, 0, 0) : s.scale(1 / l);
    }

    /** 相对镜头的位置（替身缩放后）。 */
    private static Vec3 rel(Vec3 w) {
        return w.subtract(cp).scale(k);
    }

    /** 光带：从 a 到 b，宽度方向垂直于轴线和视线；两端各自的半宽、颜色和强度（顶点颜色渐变）。 */
    private static void ribbon(BufferBuilder bb, Vec3 a, Vec3 b, double wa, double wb, float[] ca, double ia, float[] cb, double ib) {
        Vec3 axis = b.subtract(a);
        if (axis.lengthSqr() < 1e-6) return;
        Vec3 mid = a.add(b).scale(0.5);
        Vec3 side = axis.cross(cp.subtract(mid));
        if (side.lengthSqr() < 1e-8) side = new Vec3(1, 0, 0);
        side = side.normalize();
        Vec3 ra = rel(a), rb = rel(b);
        Vec3 sa = side.scale(wa * ws * k), sb = side.scale(wb * ws * k);
        Matrix4f m = new Matrix4f();
        vtx(bb, m, ra.subtract(sa), 0, 0, ca, ia);
        vtx(bb, m, ra.add(sa), 1, 0, ca, ia);
        vtx(bb, m, rb.add(sb), 1, 1, cb, ib);
        vtx(bb, m, rb.subtract(sb), 0, 1, cb, ib);
    }

    /** 竖轴对齐世界竖直方向的贴片（十字星的长尖刺始终朝上下）；从正下 / 正上方看时退化成普通贴片。 */
    private static void upright(BufferBuilder bb, Vec3 c, double sx, double sy, float[] col, double intensity) {
        if (intensity <= 0.002) return;
        Vec3 v = c.subtract(cp);
        double dl = v.length();
        if (dl < 1e-3) return;
        v = v.scale(1 / dl);
        Vec3 up = new Vec3(0, 1, 0).subtract(v.scale(v.y));
        double len = up.length();
        Vec3 side;
        if (len < 1e-3) { up = new Vec3(0, 0, 1); side = new Vec3(1, 0, 0); }
        else { up = up.scale(1 / len); side = up.cross(v).normalize(); }
        quad(bb, rel(c), side.scale(sx * ws * k), up.scale(sy * ws * k), col, intensity);
    }

    /** 普通的朝镜头贴片（光点、光球、柔光）。 */
    private static void sprite(BufferBuilder bb, Vec3 c, double size, float[] col, float intensity) {
        if (intensity <= 0.002) return;
        org.joml.Vector3f l = cam.getLeftVector(), u = cam.getUpVector();
        Vec3 ax = new Vec3(l.x(), l.y(), l.z()).scale(size * ws * k), ay = new Vec3(u.x(), u.y(), u.z()).scale(size * ws * k);
        quad(bb, rel(c), ax, ay, col, intensity);
    }

    /** 朝镜头、绕视线转 rot 弧度的贴片（封印丝带旋转用）。 */
    private static void spriteRot(BufferBuilder bb, Vec3 c, double size, double rot, float[] col, float intensity) {
        if (intensity <= 0.002) return;
        org.joml.Vector3f l = cam.getLeftVector(), u = cam.getUpVector();
        Vec3 L = new Vec3(l.x(), l.y(), l.z()), U = new Vec3(u.x(), u.y(), u.z());
        double cs = Math.cos(rot), sn = Math.sin(rot);
        Vec3 ax = L.scale(cs).add(U.scale(sn)).scale(size * ws * k), ay = U.scale(cs).subtract(L.scale(sn)).scale(size * ws * k);
        quad(bb, rel(c), ax, ay, col, intensity);
    }

    private static void quad(BufferBuilder bb, Vec3 c, Vec3 ax, Vec3 ay, float[] col, double intensity) {
        Matrix4f m = new Matrix4f();
        vtx(bb, m, c.add(ax).add(ay), 0, 0, col, intensity);
        vtx(bb, m, c.add(ax).subtract(ay), 0, 1, col, intensity);
        vtx(bb, m, c.subtract(ax).subtract(ay), 1, 1, col, intensity);
        vtx(bb, m, c.subtract(ax).add(ay), 1, 0, col, intensity);
    }

    private static void vtx(BufferBuilder bb, Matrix4f m, Vec3 p, float u, float v, float[] col, double intensity) {
        float i = (float) Mth.clamp(intensity, 0, 1) * far;
        bb.vertex(m, (float) p.x, (float) p.y, (float) p.z).uv(u, v).color(col[0] * i, col[1] * i, col[2] * i, 1f).endVertex();
    }
}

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
            // 旁观者也要看到完整贯入。近景的明暗冲击帧在天气之后叠加。
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double pT = s.portalSeconds(pt);
                if (pT >= Strike73Timeline.FALL_START_T && pT < Strike73Timeline.PENETRATION_END) {
                    double dt = pT - Strike73Timeline.IMPACT_PORTAL_T;
                    double gold = dt < 0 ? 0.76 - 0.20 * fallProgress(pT)
                            : 0.14 + 0.42 * Math.exp(-dt / 0.28) + 0.35 * Strike73Timeline.smooth((dt - 0.83) / 0.32);
                    renderNail73(ps, cp, s.id(), nailTip(s, pT), (float) gold);
                }
            }

            // 2) 普通混合：撞击后飞溅的高反差碎岩。
            StrikeFxRenderer.beginAdditive();
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            for (ClientStrike73.Strike s : ClientStrike73.active()) {
                double pT = s.portalSeconds(pt);
                if (pT >= Strike73Timeline.IMPACT_PORTAL_T) {
                    double after = pT - Strike73Timeline.IMPACT_PORTAL_T;
                    if (pT >= Strike73Timeline.IMPACT_FRAMES_END && after < 1.9) renderDebrisChunks(ps, cam, cp, s, pT - Strike73Timeline.IMPACT_FRAMES_END);
                }
            }

            // 3) 加色混合：手部光矛、贴地激波与裂纹。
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
                drawScreenWash(1f, 0.10f, 0.085f, 0.215f, (float) darken * daylight * 0.96f, skyBottom, skyFull);
                drawScreenWash(1f, 0.037f, 0.032f, 0.071f, (float) darken * daylight, skyFull, skyFull + 0.48f * pitchScale);
                RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            }
        }
        for (ClientStrike73.Strike s : ClientStrike73.active()) {
            double pT = s.portalSeconds(pt);
            if (pT < Strike73Timeline.FX_FADE_END_T) renderCloudVortex(ps, cp, s, pT);
            if (pT >= Strike73Timeline.IMPACT_PORTAL_T)
                renderDustCloud(ps, cp, s, pT - Strike73Timeline.IMPACT_PORTAL_T);
        }
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        for (ClientStrike73.Strike s : ClientStrike73.active()) {
            double pT = s.portalSeconds(pt);
            if (pT >= 0 && pT <= 4.30) renderPortal(ps, cam, cp, s, pT);
            if (pT >= Strike73Timeline.FALL_START_T && pT < Strike73Timeline.IMPACT_PORTAL_T) renderFallFx(ps, cam, cp, s, pT);
            if (pT >= Strike73Timeline.PILLAR_START) renderPillars(ps, cam, cp, s, pT - Strike73Timeline.PILLAR_START);
        }
        StrikeFxRenderer.endAdditive();
        renderImpactFrames3D(ps, cam, cp, pt);
    }

    private static void renderNail73(PoseStack ps, Vec3 cp, int id, Vec3 tip, float gold) {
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
        models.nail73().renderGoldOverexpose(ps, buffers, gold);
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
        boolean inverse = (u >= 0.32 && u < 0.46) || u >= 0.80;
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
            Vec3 tip = nailTip(best, bestPT);
            Vec3 dNail = tip.subtract(cp);
            NailModels models = NailModels.atDistance(dNail.add(0, 18.0 * SC, 0).length());
            if (models.ready()) {
                RenderSystem.depthMask(true);
                // 沿视线微移，保持投影轮廓，避免与已绘制的实体表面争深度。
                pushNail3D(ps, dNail, StrikeFxRenderer.nailK(dNail) * 0.997, (float) (best.id() * 47 % 360));
                if (u < 0.46 || inverse) {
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
            flare(ps, cam, cp, c.add(0, 2.2, 0), reach * 1.4, 1.8 * SC,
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
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        Matrix4f transform = ps.last().pose();
        Vec3 up = new Vec3(cam.getUpVector());
        double growth = Strike73Timeline.smooth((progress - 0.30) / 0.52);
        for (int ray = 0; ray < 5; ray++) {
            double angle = ray * (2.0 * Math.PI / 5.0) + 0.28;
            Vec3 dir = new Vec3(Math.cos(angle), 0, Math.sin(angle));
            double reach = (24.0 + 18.0 * growth + 3.0 * ray) * SC;
            double height = (7.0 + (ray % 3) * 4.0 + 5.0 * growth) * SC;
            Vec3 previous = base.subtract(cp);
            double previousWidth = 5.4 * SC;
            float previousAlpha = alpha;
            for (int part = 1; part <= 10; part++) {
                double u = part / 10.0;
                Vec3 point = base.add(dir.scale(reach * u)).add(0, height * u * u, 0).subtract(cp);
                double width = (5.4 * Math.pow(1.0 - u, 1.3) + 0.06) * SC;
                float strength = alpha * (float) (1.0 - Strike73Timeline.smooth((u - 0.68) / 0.32));
                for (int side = -1; side <= 1; side += 2) {
                    colorVertex(buffer, transform, previous.add(up.scale(previousWidth * side)), r, g, b, 0f);
                    colorVertex(buffer, transform, previous, r, g, b, previousAlpha);
                    colorVertex(buffer, transform, point, r, g, b, strength);
                    colorVertex(buffer, transform, point.add(up.scale(width * side)), r, g, b, 0f);
                }
                previous = point;
                previousWidth = width;
                previousAlpha = strength;
            }
        }
        BufferUploader.drawWithShader(buffer.end());
    }

    private static void colorVertex(BufferBuilder buffer, Matrix4f transform, Vec3 point, float r, float g, float b, float a) {
        buffer.vertex(transform, (float) point.x, (float) point.y, (float) point.z).color(r, g, b, a).endVertex();
    }

    /** 手部日冕与向上飞出的光矛。 */
    private static void renderHandLaunch(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double t) {
        Vec3 hand = s.castPos();
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        double handFade = t < 0.06 ? t / 0.06 : Math.exp(-(t - 0.06) / 0.44);
        if (handFade > 0.01) {
            double size = (1.6 + 2.8 * Strike73Timeline.smooth(t / 0.35)) * handFade;
            Strike73Effects.billboard(ps, cam, cp, hand, Strike73Effects.STAR, size, size, t * 0.9,
                    1f, 0.94f, 0.72f, (float) (0.88 * handFade), 30f, 0.7f);
            flare(ps, cam, cp, hand, size * 3.0, size * 0.3, 0f, 1f, 0.95f, 0.85f, (float) (0.52 * handFade));
        }

        double progress = Strike73Timeline.clamp01((t - 0.10) / (Strike73Timeline.LAUNCH_SECONDS - 0.10));
        double head = Math.pow(progress, 0.72);
        double tail = Math.pow(Strike73Timeline.clamp01((t - 0.14) / (Strike73Timeline.LAUNCH_SECONDS + 0.06)), 1.35);
        float alpha = (float) Math.min(1.0, 1.0 - (t - Strike73Timeline.LAUNCH_SECONDS) / 0.30);
        if (head <= tail + 0.005 || alpha <= 0.01f) return;

        Vec3 from = hand.lerp(portal, tail);
        Vec3 to = hand.lerp(portal, head);
        Strike73Effects.beam(ps, cp, from, to, 2.7 + 3.8 * head, 0.7 + 2.0 * head,
                1f, 0.96f, 0.85f, alpha, 0.27f, 0.85f, (float) t, (float) (head - tail));
        double star = (3.2 + 6.0 * head) * alpha;
        Strike73Effects.billboard(ps, cam, cp, to, Strike73Effects.STAR, star, star, 0f,
                1f, 0.98f, 0.90f, alpha, 4f, 0f);
        for (int i = 0; i < 4; i++) {
            double f = tail + (head - tail) * ((i + 0.5) / 4.0);
            flare(ps, cam, cp, hand.lerp(portal, f), (4.5 + 8.0 * f) * alpha, (0.55 + 0.9 * f) * alpha,
                    0f, 1f, 0.92f, 0.72f, 0.57f * alpha);
        }
    }

    private static double cloudAlpha(double pT) {
        double in = Strike73Timeline.smooth((pT + 0.50) / 0.72);
        double out = 1.0 - Strike73Timeline.smooth((pT - Strike73Timeline.PILLAR_PEAK) / 1.15);
        return in * out;
    }

    private static void renderCloudVortex(PoseStack ps, Vec3 cp, ClientStrike73.Strike s, double pT) {
        float opacity = (float) cloudAlpha(pT);
        if (opacity <= 0.01f) return;
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        Vec3 nailLight = nailTip(s, pT).add(0, 6.4 * SC, 0);
        double radius = (320.0 + 21.0 * Strike73Timeline.smooth(pT / 3.0)) * SC;
        double approach = Strike73Timeline.smooth((pT - 2.22) / 0.80);
        double after = 1.0 - Strike73Timeline.smooth((pT - Strike73Timeline.IMPACT_PORTAL_T) / 0.48);
        float energy = (float) ((1.68 + 2.55 * approach + 1.3 * Math.exp(-Math.abs(pT) / 0.21)) * after);
        Strike73Effects.volume(ps, cp, portal.add(0, 15.0, 0), nailLight, radius, 65.0 * SC,
                (float) pT, energy, 0f, s.id() % 31 * 1.41f, 0.174f, 0.147f, 0.15f, opacity);
    }

    /** 阶段 1b：破云虹彩激波云环 + 凯尔特三角法阵（外圆 + 三环相扣三角结）+ 斜向白紫十字闪 + 膨胀太阳光球。 */
    private static void renderPortal(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double pT) {
        Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        if (pT < Strike73Timeline.PORTAL_BURST_END) {
            double u = pT / Strike73Timeline.PORTAL_BURST_END;
            double rRing = (28.0 + 315.0 * Math.pow(u, 0.72)) * SC;
            float aRing = (float) (1.0 - Strike73Timeline.smooth((u - 0.18) / 0.70));
            Strike73Effects.horizontal(ps, cp, portal.add(0, -3.0, 0), Strike73Effects.PRISM_RING,
                    rRing, pT * 0.6, 1f, 1f, 1f, aRing, (float) pT);
            if (pT < 0.45) {
                float sa = (float) (1.0 - pT / 0.45);
                double star = (66.0 + 84.0 * (pT / 0.45)) * SC;
                Strike73Effects.billboard(ps, cam, cp, portal, Strike73Effects.STAR, star, star, 0f,
                        1f, 0.92f, 0.68f, sa, 4f, 0f);
            }
        }

        double ringIn = Strike73Timeline.smooth((pT - 0.46) / 0.30);
        double ringOut = 1.0 - Strike73Timeline.smooth((pT - 2.88) / 0.39);
        double charge = Strike73Timeline.smooth((pT - 1.04) / 1.86);
        double bloom = Math.exp(-Math.pow((pT - 0.59) / 0.20, 2));
        double haze = (72.0 + 24.0 * charge) * SC;
        Strike73Effects.billboard(ps, cam, cp, portal, Strike73Effects.GLOW, haze, haze, 0f,
                1f, 0.77f, 0.45f, (float) ((0.43 + 0.22 * bloom + 0.19 * charge) * ringOut), 0f, 0f);
        float ringA = (float) (ringIn * ringOut);
        if (ringA > 0.01f) {
            double open = 0.65 + 0.35 * ringIn;
            double shrink = 1.0 - 0.20 * Strike73Timeline.smooth((pT - 2.65) / 0.45);
            double rad = 36.0 * SC * open * shrink;
            double spin = pT * (0.24 + 0.36 * charge);

            Strike73Effects.horizontal(ps, cp, portal.add(0, -2.0, 0), Strike73Effects.TRIQUETRA, rad,
                    spin, 1f, 0.91f, 0.74f, ringA * 0.86f, 0f);

            // 成阵瞬间斜向白紫十字星芒（portalT 0.22..0.88，还原 ring_crop_1272.jpg）
            if (pT >= 0.22 && pT <= 0.88) {
                double cu = (pT - 0.22) / 0.66;
                float crossA = (float) (Math.sin(Math.PI * cu) * ringA);
                flare(ps, cam, cp, portal, 52.0 * SC, 3.6 * SC, 0.42f, 1f, 0.96f, 0.98f, crossA * 0.92f);
                flare(ps, cam, cp, portal, 42.0 * SC, 3.2 * SC, 0.42f + 1.57f, 0.78f, 0.68f, 1f, crossA * 0.82f);
            }

            // 持续膨胀的中心太阳光球（从针尖亮点随 charge 平滑膨胀至炽白）
            double coreU = Math.max(charge, bloom);
            double radius = (5.5 + 26.0 * coreU) * SC;
            float coreAlpha = ringA * (float) (1.0 - Strike73Timeline.smooth((pT - Strike73Timeline.FALL_START_T) / 0.10));
            Strike73Effects.billboard(ps, cam, cp, portal, Strike73Effects.GLOW, radius, radius, 0f,
                    1f, 0.92f, 0.73f, coreAlpha, 0f, 0f);
            flare(ps, cam, cp, portal, (30.0 + 45.0 * coreU) * SC, (2.5 + 3.5 * coreU) * SC, 0f,
                    1f, 0.90f, 0.82f, coreAlpha * (0.30f + 0.42f * (float) coreU));
        }
    }

    private static double fallProgress(double pT) {
        return Strike73Timeline.clamp01((pT - Strike73Timeline.FALL_START_T) / Strike73Timeline.FALL_DURATION);
    }

    private static Vec3 nailTip(ClientStrike73.Strike s, double pT) {
        return s.target().add(0, Strike73Timeline.altitude(pT) - Strike73Timeline.penetrationDepth(pT), 0);
    }

    /** 钉身自发光，白金长尖套着向尖端收拢的多瓣气动光鞘。 */
    private static void renderFallFx(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double pT) {
        double u = fallProgress(pT);
        Vec3 tip = nailTip(s, pT);
        Vec3 shoulder = tip.add(0, 27.0 * SC, 0);
        Vec3 wake = tip.add(0, (42.0 + 67.0 * u) * SC, 0);
        Strike73Effects.beam(ps, cp, shoulder, wake, 7.0 * SC, 2.5 * SC,
                1f, 0.84f, 0.57f, 0.66f, 0.33f, 0.15f, (float) pT, (float) u);
        Strike73Effects.beam(ps, cp, shoulder, tip, 6.0 * SC, 0.85 * SC,
                1f, 0.94f, 0.78f, 0.80f, 0.40f, 0.65f, (float) pT, (float) u);

        renderAeroSheath(ps, cp, tip, (10.3 + 2.8 * u) * SC, (35.0 + 15.0 * u) * SC, 0.76f, 1f, 0.92f, 0.76f);
        renderAeroSheath(ps, cp, tip.add(0, 0.5 * SC, 0), 15.5 * SC, (46.0 + 12.0 * u) * SC, 0.38f, 1f, 0.86f, 0.59f);

        Vec3 point = tip.add(0, 0.7 * SC, 0);
        Strike73Effects.billboard(ps, cam, cp, point, Strike73Effects.FLARE,
                (62.0 + 70.0 * u) * SC, (2.7 + 2.4 * u) * SC, 0f,
                1f, 0.94f, 0.83f, 0.75f, 0.80f, 0f);
        double halo = (12.0 + 7.0 * u) * SC;
        Strike73Effects.billboard(ps, cam, cp, point, Strike73Effects.GLOW, halo, halo, 0f,
                1f, 0.90f, 0.69f, 0.66f, 0f, 0f);
        double nearGround = u * u;
        Strike73Effects.horizontal(ps, cp, s.target().add(0, 0.35, 0), Strike73Effects.GLOW,
                (16.0 + 36.0 * nearGround) * SC, 0f, 1f, 0.88f, 0.58f, (float) (0.75 * nearGround), 0f);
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

        // 裂口内持续漏光，光柱开始升起后由柱身接替。
        double baseLight = 1.0 - Strike73Timeline.smooth((visT - 0.73) / 0.37);
        if (baseLight > 0.0) {
            Vec3 glow = c.add(0, 6.0 * SC, 0);
            Strike73Effects.billboard(ps, cam, cp, glow, Strike73Effects.GLOW, 30 * SC, 16 * SC, 0,
                    1f, 0.73f, 0.35f, (float) (0.72 * baseLight), 0f, 0f);
            flare(ps, cam, cp, glow, 36 * SC, 3 * SC, 0f, 1f, 0.90f, 0.63f, (float) (0.81 * baseLight));
        }
        if (visT < 0.33) {
            double bu = visT / 0.33;
            float ba = (float) (Math.pow(1.0 - bu, 1.4));
            double wave = (8.0 + 36.0 * Math.sqrt(bu)) * SC;
            Strike73Effects.billboard(ps, cam, cp, c.add(0, wave * 0.24, 0), Strike73Effects.PRISM_RING,
                    wave, wave * 0.72, 0f, 0.87f, 0.94f, 1f, ba * 0.86f, (float) bu, 0f);
            for (int i = 0; i < 14; i++) {
                double ang = 2.40 * i;
                Vec3 dir = new Vec3(Math.cos(ang), 0.17 + 0.61 * Math.pow(Math.sin(ang * 3.0), 2), Math.sin(ang));
                Vec3 from = c.add(dir.scale((3.0 + 18.0 * bu) * SC));
                Vec3 to = c.add(dir.scale((11.0 + 22.0 * bu) * SC));
                Strike73Effects.beam(ps, cp, from, to, 0.74 * SC, 0.14 * SC, 1f, 0.94f, 0.75f,
                        ba * 0.89f, 0.28f, 0f, 0f, 0f);
            }
        }

        if (visT < 1.55) {
            float ca = (float) (1.0 - Strike73Timeline.smooth((visT - 0.80) / 0.75));
            Strike73Effects.horizontal(ps, cp, c.add(0, 0.4, 0), Strike73Effects.CRACKS,
                    26.0 * Strike73Timeline.shaftWidthScale(s.power()), 0f, 1f, 0.92f, 0.68f, ca * 0.95f, 0f);
        }
    }

    /** 光先从井里跑到地面，随后由明亮的先导头和向上追随的流光拉出柱身。 */
    private static void renderPillars(PoseStack ps, Camera cam, Vec3 cp, ClientStrike73.Strike s, double visT) {
        double peak = Strike73Timeline.PILLAR_PEAK - Strike73Timeline.PILLAR_START;
        double rise = Strike73Timeline.smooth((visT - peak + 0.19) / 0.32);
        double fade = 1.0 - Strike73Timeline.smooth((visT - peak - 0.18) / 0.78);
        if (fade <= 0.003) return;

        double scale = Strike73Timeline.shaftWidthScale(s.power());
        Vec3 c = s.target();
        double outerRim = StrikeTimeline.SHAFT_RIM_RADIUS * scale;
        double halfWidth = 0.95 * outerRim;
        Vec3 root = c.add(0, -Math.min(14.0, s.pitDepth() * 0.76), 0);
        Vec3 front = root.add(0, (232.0 * SC + 14.0) * rise, 0);
        float brightness = (float) (fade * Strike73Timeline.smooth((visT - peak + 0.19) / 0.17));
        Strike73Effects.beam(ps, cp, root, front, halfWidth, halfWidth * 0.82,
                1f, 0.99f, 0.94f, brightness, 0.70f, 0.88f, (float) visT, (float) rise);
        Strike73Effects.beam(ps, cp, root, front, halfWidth * 0.46, halfWidth * 0.38,
                1f, 0.99f, 0.95f, brightness * 0.85f, 0.28f, 0.42f, (float) visT, (float) rise);
        float lead = brightness * (float) (1.0 - rise);
        Strike73Effects.billboard(ps, cam, cp, front, Strike73Effects.GLOW, 1.12 * halfWidth, 0.72 * halfWidth, 0f,
                1f, 0.95f, 0.74f, lead, 0f, 0f);

        Random rnd = new Random(s.id() * 997L + 73L);
        double spread = 16.0 * scale;
        for (int i = 0; i < 23; i++) {
            double angle = rnd.nextDouble() * Math.PI * 2;
            double fraction = rnd.nextDouble();
            double distance = (0.34 + 0.74 * fraction) * spread;
            double width = (0.22 + 0.66 * rnd.nextDouble()) * SC;
            double height = (58.0 + 120.0 * rnd.nextDouble()) * SC;
            double grow = Strike73Timeline.smooth((visT - 0.20 * rnd.nextDouble()) / 0.29);
            Vec3 base = c.add(Math.cos(angle) * distance, -2.0, Math.sin(angle) * distance);
            Strike73Effects.beam(ps, cp, base, base.add(0, height * grow, 0), width, width * 0.67,
                    1f, 0.91f, 0.72f, (float) (0.69 * grow * fade), 0.31f, 0.64f, (float) visT, (float) grow);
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
            double age = visT + 0.12;
            double x = c.x + Math.cos(ang) * (4.0 + vHoriz * age);
            double y = c.y + 1.2 + vUp * age - 15.0 * age * age;
            double z = c.z + Math.sin(ang) * (4.0 + vHoriz * age);
            float rot = (float) (rnd.nextFloat() * 6.28f + visT * (rnd.nextBoolean() ? 3.8 : -3.8));
            double sizeRoll = rnd.nextDouble();
            if (y < c.y - s.pitDepth()) continue;
            Vec3 rel = new Vec3(x, y, z).subtract(cp);
            double k = impostor(rel);
            Vec3 o = rel.scale(k);
            float sz = (float) ((foreground ? (0.45 + 0.62 * sizeRoll) : (0.16 + 0.46 * sizeRoll)) * SC * k);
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
            float glint = (float) (0.12 + 0.82 * Math.pow(Math.cos(rot), 4));
            bb.vertex(m, x2, y2, z2).color(glint, glint * 0.91f, glint * 0.73f, fade).endVertex();
            bb.vertex(m, x3, y3, z3).color(glint, glint * 0.84f, glint * 0.65f, fade).endVertex();

            bb.vertex(m, x0, y0, z0).color(1f, 0.96f, 0.80f, fade).endVertex();
            bb.vertex(m, x3, y3, z3).color(glint, glint * 0.84f, glint * 0.65f, fade).endVertex();
            bb.vertex(m, x4, y4, z4).color(glint * 0.72f, glint * 0.64f, glint * 0.53f, fade).endVertex();
            bb.vertex(m, x0, y0, z0).color(1f, 0.96f, 0.80f, fade).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static void renderDustCloud(PoseStack ps, Vec3 cp, ClientStrike73.Strike s, double after) {
        if (after < 0 || after > 8.0) return;
        double spread = 1.0 - Math.exp(-after / 1.5);
        double radius = (13.0 + 41.0 * spread) * NailScale.CRATER * s.power().crater();
        double height = (4.0 + 17.0 * spread) * SC;
        double opacity = Strike73Timeline.smooth(after / 0.42) * (1.0 - Strike73Timeline.smooth((after - 2.0) / 6.0));
        Vec3 center = s.target().add(0, height * 0.37, 0);
        Strike73Effects.volume(ps, cp, center, s.target(), radius, height, (float) (after * 0.54),
                (float) (0.9 * Math.exp(-after / 1.1)), 1f, s.id() % 31 * 1.41f,
                0.24f, 0.20f, 0.16f, (float) (0.68 * opacity));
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
            double profile = Math.sin(Math.PI * vf) * (0.45 + 0.77 * vf);
            double yWorld = tip.y + vf * height;
            for (int i = 0; i <= U; i++) {
                double th = 2 * Math.PI * i / U + 0.28 * vf;
                double nx = Math.cos(th), nz = Math.sin(th);
                double lobe = Math.pow(0.5 + 0.5 * Math.cos(th * 4.0 - 0.90 * vf), 2.0);
                double span = rx * profile * (0.60 + 0.43 * lobe);
                double xWorld = tip.x + span * nx;
                double zWorld = tip.z + span * nz;
                double vx = (xWorld - cp.x) * k, vy = (yWorld - cp.y) * k, vz = (zWorld - cp.z) * k;
                double vl = Math.sqrt(vx * vx + vy * vy + vz * vz) + 1e-6;
                double rim = 1.0 - Math.abs((nx * vx + nz * vz) / vl);
                double tipFade = Math.sin(Math.PI * vf);
                pts[j * (U + 1) + i] = new double[]{vx, vy, vz, a * (0.11 + 0.54 * Math.pow(rim, 2.2) + 0.35 * lobe) * tipFade};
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

    private static void flare(PoseStack ps, Camera cam, Vec3 cp, Vec3 point, double width, double height,
                              float rotation, float r, float g, float b, float alpha) {
        Strike73Effects.billboard(ps, cam, cp, point, Strike73Effects.FLARE, width, height, rotation,
                r, g, b, alpha, 0f, 0f);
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

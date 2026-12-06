package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientImpactFx;
import dev.celestianail.client.ClientStrikes;
import com.mojang.blaze3d.shaders.FogShape;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 打击的空中画面（全部按时间线在客户端画，所以超出服务器视距的玩家也看得到，而且每帧都平滑）：
 * 1. 光团：十字星芒 + 柔光 + 放射光芒，裹着天钉（前面再盖一层白光），8 s 时收缩、天钉冲出来猛扎。没有外圈的大光环；
 *    望远镜放大不做特殊处理，光团只比天钉大几倍，放大时是一团强光包着天钉，天钉勉强看得清；
 * 2. 下落的完整版模型（从打击一开始就在，远处用替身画、带一点大气雾）、尖端的等离子光、身后的尾迹（按速度渐渐出现）、
 *    8.59 s 突破音障时的音爆云、地面上越来越亮的光斑；
 * 3. 命中后贴地向外扩散的冲击波环。
 * MC 的远裁剪面只有渲染距离 × 64 格，所以远处的东西都用"替身"画法：挪近、同比缩小，屏幕上的角大小不变。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class StrikeFxRenderer {
    private static final double IMPOSTOR_DISTANCE = 300.0;
    private static final ResourceLocation STAR = CelestiaNailMod.id("textures/fx/cross_star.png");
    static final ResourceLocation GLOW = CelestiaNailMod.id("textures/fx/glow.png");
    static final ResourceLocation HALO = CelestiaNailMod.id("textures/fx/halo.png");
    static final ResourceLocation RAYS = CelestiaNailMod.id("textures/fx/rays.png");
    private static final ResourceLocation TRAIL = CelestiaNailMod.id("textures/fx/trail.png");
    static final ResourceLocation SMOKE = CelestiaNailMod.id("textures/fx/smoke.png");
    /** 光团中心在天钉中部。 */
    private static final double CORE_OFFSET = 18.0 * dev.celestianail.NailScale.S;
    /** 天钉沿视线方向最多占多深（半长 18 m × S 加上冠部半径）：光团挪到这么远的后面，白光挪到这么近的前面。 */
    private static final double NAIL_DEPTH = 26.0 * dev.celestianail.NailScale.S;
    /** 和天钉大小相关的特效尺寸的倍数。 */
    private static final double SC = dev.celestianail.NailScale.S;

    private StrikeFxRenderer() { }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        boolean strikes = !ClientStrikes.active().isEmpty(), impacts = !ClientImpactFx.active().isEmpty();
        if (!strikes && !impacts) return;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            if (strikes) renderBloom(event);
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        PoseStack ps = event.getPoseStack();
        float pt = event.getPartialTick();

        // 先画天钉本体（不透明）：从打击一开始就在
        for (ClientStrikes.Strike s : ClientStrikes.active()) {
            double t = s.seconds(pt);
            if (t >= 0 && t < StrikeTimeline.COUNTDOWN) renderFallingNail(ps, cp, s, t);
        }

        beginAdditive();
        for (ClientStrikes.Strike s : ClientStrikes.active()) {
            double t = s.seconds(pt);
            Vec3 tip = tip(s, t);
            renderFlash(ps, cam, cp, tip, StrikeTimeline.flash(t));
            if (t >= 0) renderFallFx(ps, cam, cp, s, t, tip);
        }
        for (ClientImpactFx.Impact im : ClientImpactFx.active()) renderShock(ps, cam, cp, im, im.seconds(pt));
        // 天钉前面的白光（普通混合）：最后画，盖住天钉和上面的加色眩光
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        for (ClientStrikes.Strike s : ClientStrikes.active()) {
            double t = s.seconds(pt);
            renderVeil(ps, cam, cp, tip(s, t), StrikeTimeline.flash(t));
        }
        endAdditive();
        if (!ClientImpactFx.active().isEmpty()) {
            beginAdditive();
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            for (ClientImpactFx.Impact im : ClientImpactFx.active()) renderDustCloud(ps, cam, cp, im, im.seconds(pt));
            for (ClientImpactFx.Impact im : ClientImpactFx.active()) if (im.burst()) renderJet(ps, cam, cp, im, im.seconds(pt));
            endAdditive();
        }
    }

    static Vec3 tip(ClientStrikes.Strike s, double t) {
        return s.target().add(0, StrikeTimeline.altitude(t), 0);
    }

    /**
     * 光团：放射光芒、大片柔光、柔光、两层十字星芒。画在天钉正后方、和视线垂直的平面上，整根天钉都挡在它前面，
     * 光像是从天钉身后和四周透出来（以前画在天钉中部，仰视时天钉上半截在平面后面，被加色眩光盖成一片白）。
     * 用和天钉本体一样的替身缩放（nailPlane），不管渲染距离多少，光团和天钉的前后关系都一样。
     */
    static void renderFlash(PoseStack ps, Camera cam, Vec3 cp, Vec3 tip, StrikeTimeline.Flash f) {
        if (f.starAlpha() <= 0 && f.glowAlpha() <= 0) return;
        double[] pl = nailPlane(cp, tip, NAIL_DEPTH);
        if (pl == null) return;
        Vec3 c = new Vec3(pl[0], pl[1], pl[2]);
        double k = pl[3];
        billboardAt(ps, cam, c, RAYS, f.raysSize() * k, f.raysRot(), 0.85f, 0.93f, 1f, f.raysAlpha());
        // 两层柔光用顶点色的高斯圆画（glow.png 亮度在半边长 0.28 处降到一半 → σ ≈ 0.34 × 半边长）：
        // 贴图着色器丢弃 alpha < 0.1 的像素，大片柔光的边缘会变成一圈台阶，放大和夜里很明显
        softDisc(ps, cam, c, f.glowSize() * 1.6 * 0.34 * k, 0.85f, 0.95f, 1f, f.glowAlpha() * 0.6f);
        softDisc(ps, cam, c, f.glowSize() * 0.34 * k, 0.85f, 0.95f, 1f, f.glowAlpha());
        billboardAt(ps, cam, c, STAR, f.starSize() * k, f.starRot(), 1f, 1f, 1f, f.starAlpha());
        billboardAt(ps, cam, c, STAR, f.starSize() * 0.55 * k, f.starRot() + 0.785f, 0.8f, 0.92f, 1f, f.starAlpha() * 0.35f);
    }

    /**
     * 盖在天钉前面的一层白光：普通混合（把底下的颜色往白里拉，而不是加亮），中心最浓、按高斯曲线淡出到 0（veilSize 是高斯的 σ）。
     * 用顶点色画（POSITION_COLOR 着色器只丢弃 alpha = 0 的像素，贴图着色器会丢弃 alpha < 0.1，边缘会有一圈硬边）。
     * 放在天钉前面一点（按替身缩放），有深度测试：被近处的山和方块挡住时不会透出来。
     */
    private static void renderVeil(PoseStack ps, Camera cam, Vec3 cp, Vec3 tip, StrikeTimeline.Flash f) {
        float a = f.veilAlpha();
        if (a <= 0.003f || f.veilSize() <= 0) return;
        double[] fr = nailPlane(cp, tip, -NAIL_DEPTH);
        if (fr == null) return;
        Vec3 c = new Vec3(fr[0], fr[1], fr[2]);
        softDisc(ps, cam, c, f.veilSize() * fr[3], 0.95f, 0.97f, 1f, a);
    }

    /**
     * 面向相机的高斯圆（顶点色，POSITION_COLOR 着色器只丢弃 alpha = 0 的像素，所以一直平滑淡到 0，没有硬边）：
     * 中心 alpha = a，半径 r 处 a·e^-(r/σ)²，画到 3σ。混合方式由调用的地方定（加色 / 普通）。
     */
    static void softDisc(PoseStack ps, Camera cam, Vec3 c, double sigma, float r, float g, float b, float a) {
        if (a <= 0.003f || sigma <= 0) return;
        Vector3f left = new Vector3f(cam.getLeftVector()), up = new Vector3f(cam.getUpVector());
        final int N = 48;
        final double[] RS = {0, 0.25, 0.5, 0.75, 1.0, 1.3, 1.65, 2.05, 2.5, 3.0};
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int j = 0; j < RS.length - 1; j++) {
            float a0 = (float) (a * Math.exp(-RS[j] * RS[j]));
            float a1 = j + 1 == RS.length - 1 ? 0f : (float) (a * Math.exp(-RS[j + 1] * RS[j + 1]));
            for (int i = 0; i < N; i++) {
                double t0 = 2 * Math.PI * i / N, t1 = 2 * Math.PI * (i + 1) / N;
                discVertex(bb, m, c, left, up, RS[j] * sigma, t0, r, g, b, a0);
                discVertex(bb, m, c, left, up, RS[j + 1] * sigma, t0, r, g, b, a1);
                discVertex(bb, m, c, left, up, RS[j + 1] * sigma, t1, r, g, b, a1);
                discVertex(bb, m, c, left, up, RS[j] * sigma, t1, r, g, b, a0);
            }
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    private static void discVertex(BufferBuilder bb, Matrix4f m, Vec3 c, Vector3f left, Vector3f up, double rad, double th,
                                   float r, float g, float b, float a) {
        double x = rad * Math.cos(th), y = rad * Math.sin(th);
        bb.vertex(m, (float) (c.x + left.x() * x + up.x() * y), (float) (c.y + left.y() * x + up.y() * y),
                (float) (c.z + left.z() * x + up.z() * y)).color(r, g, b, a).endVertex();
    }

    /**
     * 天钉中部沿视线挪 shift 米（正 = 往后、负 = 往前）的点在替身空间里的位置：{x, y, z, 尺寸缩放}。
     * 光团画在天钉正后方（+NAIL_DEPTH），白光和透云辉光画在正前方（-NAIL_DEPTH）。镜头贴着天钉时返回 null。
     */
    static double[] nailPlane(Vec3 cp, Vec3 tip, double shift) {
        Vec3 rel = tip.add(0, CORE_OFFSET, 0).subtract(cp);
        double dist = rel.length();
        if (dist < 1e-3) return null;
        double sh = Math.max(shift, -dist * 0.5);
        double k = nailK(tip.subtract(cp)) * (dist + sh) / dist;
        return new double[]{rel.x * k, rel.y * k, rel.z * k, k};
    }

    /** 天钉本体的替身缩放（rel = 尖端相对镜头的位置）：离得太远时挪到 0.4 × 远裁剪距离处、同比缩小。 */
    static double nailK(Vec3 rel) {
        double maxD = Math.max(64.0, Minecraft.getInstance().gameRenderer.getDepthFar() * 0.4);
        return Math.min(1.0, maxD / Math.max(1e-3, rel.length()));
    }

    /**
     * 天钉本体：位置每帧按曲线算；离得太远时挪近缩小（替身），避免被远裁剪面裁掉。
     * 原版的地形雾在渲染距离处就把东西全雾掉了，1550 m 高的天钉会变成一块天空色，所以画它时临时换掉雾参数，
     * 按真实距离和视线仰角给一点大气雾：正上方很清楚，几千米外贴着地平线时比较朦胧。
     */
    private static void renderFallingNail(PoseStack ps, Vec3 cp, ClientStrikes.Strike s, double t) {
        Vec3 d = tip(s, t).subtract(cp);
        NailModels models = NailModels.atDistance(d.add(0, CORE_OFFSET, 0).length());
        if (!models.ready()) return;
        Minecraft mc = Minecraft.getInstance();
        double k = nailK(d);
        float[] fog = pushHaze(d.add(0, CORE_OFFSET, 0), k);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        ps.pushPose();
        ps.translate(d.x * k, d.y * k, d.z * k);
        ps.scale((float) k, (float) k, (float) k);
        ps.mulPose(Axis.YP.rotationDegrees((float) (s.id() * 47 % 360)));
        CelestiaNailRenderer.toModelSpace(ps);
        models.complete().render(ps, buffers, LightTexture.FULL_BRIGHT);
        ps.popPose();
        buffers.endBatch();
        popHaze(fog);
    }

    /**
     * 远处物体的大气雾：原版的地形雾在渲染距离处就把东西全雾成天空色，几百上千格外的天钉会变成一块天空色，
     * 所以画它时临时换掉雾参数，按真实距离和视线仰角给一点大气雾：正上方很清楚，几千米外贴着地平线时比较朦胧。
     * c 是物体中心相对镜头的真实位置，k 是替身缩放（挪近缩小的比例）。返回原来的雾参数，画完用 popHaze 还原。
     */
    static float[] pushHaze(Vec3 c, double k) {
        double real = c.length();
        double horiz = Math.sqrt(c.x * c.x + c.z * c.z) / Math.max(1e-3, real);
        double haze = StrikeTimeline.clamp01(real / 2500.0) * (0.10 + 0.45 * horiz * horiz);
        Vec3 ci = c.scale(k);
        double vd = RenderSystem.getShaderFogShape() == FogShape.SPHERE ? ci.length()
                : Math.max(Math.sqrt(ci.x * ci.x + ci.z * ci.z), Math.abs(ci.y));
        float[] old = {RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd()};
        if (haze < 0.003) {
            RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        } else {
            // 着色器的雾量是 smoothstep(start, end, 距离)：start = 0，反解 end 让替身中心的雾量正好是 haze
            double x = 0.5 - Math.sin(Math.asin(1 - 2 * haze) / 3);
            RenderSystem.setShaderFogStart(0f);
            RenderSystem.setShaderFogEnd((float) (vd / Math.max(1e-3, x)));
        }
        return old;
    }

    static void popHaze(float[] old) {
        RenderSystem.setShaderFogStart(old[0]);
        RenderSystem.setShaderFogEnd(old[1]);
    }

    /** 等离子光、尾迹、音爆云、地面光斑。全部按速度渐渐出现（StrikeTimeline.plasma），不在某一刻突然冒出来。 */
    private static void renderFallFx(PoseStack ps, Camera cam, Vec3 cp, ClientStrikes.Strike s, double t, Vec3 tip) {
        double v = StrikeTimeline.speed(t);
        double vf = v / StrikeTimeline.speed(StrikeTimeline.COUNTDOWN);
        double appear = StrikeTimeline.plasma(t);
        if (appear <= 0.001) return;
        // 尾迹：从冠顶往上拉，长度随速度变长
        double len = Math.min(600, v * 1.3) * appear;
        Vec3 base = tip.add(0, 30 * SC, 0);
        beam(ps, cp, base, base.add(0, len, 0), (5 + 4 * vf) * SC, 1.5 * SC, TRAIL, 1f, 0.9f, 0.78f, (float) (0.42 * appear));
        beam(ps, cp, tip.add(0, 36 * SC, 0), tip.add(0, 36 * SC + len * 0.6, 0), 1.8 * SC, 0.5 * SC, TRAIL, 0.75f, 0.9f, 1f, (float) (0.35 * appear));
        // 尖端的等离子光：白热偏橙的核心 + 外面一圈蓝白
        billboard(ps, cam, cp, tip.add(0, 1 * SC, 0), GLOW, (5 + 8 * vf) * SC, 0f, 1f, 0.86f, 0.62f, (float) (0.9 * appear));
        billboard(ps, cam, cp, tip.add(0, 4 * SC, 0), GLOW, (12 + 12 * vf) * SC, 0f, 0.55f, 0.8f, 1f, (float) (0.32 * appear));
        // 突破音障：一圈横向扩散的白色音爆云 + 一团白光
        double m = t - StrikeTimeline.MACH_TIME;
        if (m >= 0 && m < 0.9) {
            double p = m / 0.9;
            Vec3 c = tip.add(0, CORE_OFFSET, 0);
            flat(ps, cp, c, (14 + 110 * Math.sqrt(p)) * SC, HALO, 1f, 1f, 1f, (float) (0.95 * Math.pow(1 - p, 1.4)));
            flat(ps, cp, c.add(0, -6 * SC, 0), (10 + 70 * Math.sqrt(p)) * SC, HALO, 0.85f, 0.92f, 1f, (float) (0.6 * Math.pow(1 - p, 1.8)));
            billboard(ps, cam, cp, c, GLOW, (40 + 50 * p) * SC, 0f, 1f, 1f, 1f, (float) (0.7 * (1 - p)));
        }
        // 地面光斑：最后两秒越来越大、越来越亮（从无到有，不带底亮度）
        double g = StrikeTimeline.clamp01((t - StrikeTimeline.BREAKOUT_TIME) / (StrikeTimeline.COUNTDOWN - StrikeTimeline.BREAKOUT_TIME));
        flat(ps, cp, s.target().add(0, 0.35, 0), (6 + 34 * g * g) * SC, GLOW, 0.75f, 0.9f, 1f, (float) ((0.15 * g + 0.8 * g * g * g) * appear));
    }

    /**
     * 命中后的冲击波：半球形穹顶，半径按爆炸波公式扩张（StrikeTimeline.shockRadius）。
     * 激波面本身是透明的，靠空气压缩出的凝结雾和折射才看得见，所以中间淡、边缘亮（掠射角方向光程最长）。
     * 底部贴地一圈被掀起的尘土带；中心一团强光（火球）在 0.8 秒内散去。
     * 只有这一个穹顶：以前在它后面还跟着一个"凝结云"穹顶，激波扩出去以后第二个穹顶又冒出来、停在原处，
     * 看上去冲击波闪了两次（用户 2026-11-14 指出）。当天试过改成乳白云壳 + 地面尘浪，用户说新版不行，恢复成原来的样子、只去掉第二个穹顶。
     */
    private static void renderShock(PoseStack ps, Camera cam, Vec3 cp, ClientImpactFx.Impact im, double t) {
        if (im.entry()) {
            // 贯穿打击碰到地表：孔口一团白光，很快收掉（没有冲击波穹顶，能量带进了地下）
            if (t < 0.5) {
                double p = t / 0.5;
                billboard(ps, cam, cp, im.pos.add(0, 4 * SC, 0), GLOW, (40 + 50 * p) * SC, 0f, 1f, 0.97f, 0.9f, (float) (1 - p));
                billboard(ps, cam, cp, im.pos.add(0, 2 * SC, 0), GLOW, (14 + 20 * p) * SC, 0f, 1f, 0.8f, 0.5f, (float) Math.pow(1 - p, 0.7));
            }
            return;
        }
        if (im.burst()) {
            renderFireball(ps, cam, cp, im, t);
            // 孔口：地下炸开约 0.6 秒后火光从孔里冲出来（孔像炮管）
            double j = t - 0.6;
            if (j > 0 && j < 1.4) {
                Vec3 hole = new Vec3(im.pos.x, im.aux, im.pos.z);
                double p = j / 1.4;
                billboard(ps, cam, cp, hole.add(0, 6 + 30 * p, 0), GLOW, (30 + 40 * p) * SC, 0f, 1f, 0.75f, 0.4f, (float) (1 - p));
                billboard(ps, cam, cp, hole.add(0, 3, 0), GLOW, (18 + 10 * p) * SC, 0f, 1f, 0.9f, 0.7f, (float) Math.pow(1 - p, 0.6));
            }
            return;
        }
        double r = im.power.shockRadius(t);
        double rmax = im.power.shockRadius() * 1.6;
        if (r > 1 && r < rmax) {
            double k = r / rmax;
            float a = (float) (0.6 * Math.pow(1 - k, 1.1) * StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 0.05)));
            dome(ps, cp, im.pos, r, a, 0.93f, 0.96f, 1f);
            skirt(ps, cp, im.pos, r * 0.985, 3 + 0.06 * r, a * 0.9f, 1f, 0.95f, 0.86f);
        }
        if (t < 0.8) {
            double p = t / 0.8;
            billboard(ps, cam, cp, im.pos.add(0, 12 * SC, 0), GLOW, (90 + 150 * p) * SC, 0f, 1f, 0.97f, 0.9f, (float) (1 - p));
            billboard(ps, cam, cp, im.pos.add(0, 6 * SC, 0), GLOW, (30 + 60 * p) * SC, 0f, 1f, 0.75f, 0.45f, (float) Math.pow(1 - p, 0.7));
        }
    }

    /**
     * 地下爆炸的火球：一个按空腔形状（椭球）的发光壳，0.25 秒涨满空腔，白 → 橙，1.6 秒内褪掉；中间一团柔光。
     * 有深度测试：只有在空腔里（或从孔里往下看）才看得见，隔着岩石看不见。
     */
    private static void renderFireball(PoseStack ps, Camera cam, Vec3 cp, ClientImpactFx.Impact im, double t) {
        if (t < 0 || t > 1.8 || !im.burstVisible()) return;
        double grow = 1 - Math.pow(1 - StrikeTimeline.clamp01(t / 0.25), 3);
        double fade = 1 - StrikeTimeline.smooth(StrikeTimeline.clamp01((t - 0.2) / 1.6));
        float warm = (float) StrikeTimeline.clamp01(t / 0.5);
        float cr = 1f, cg = 0.97f - 0.35f * warm, cb = 0.9f - 0.65f * warm;
        double rx = StrikeTimeline.CAVE_RX * 0.92 * grow, ry = StrikeTimeline.CAVE_RY * 0.92 * grow;
        ellipsoid(ps, cp, im.pos, rx, ry, (float) (0.75 * fade), cr, cg, cb);
        ellipsoid(ps, cp, im.pos, rx * 0.6, ry * 0.6, (float) (0.5 * fade), 1f, 0.95f, 0.85f);
        billboard(ps, cam, cp, im.pos, GLOW, (30 + 70 * grow) * SC, 0f, 1f, 0.9f, 0.7f, (float) (0.9 * fade));
    }

    /** 椭球壳：边缘亮、正对淡（同 dome，整个球）。 */
    private static void ellipsoid(PoseStack ps, Vec3 cp, Vec3 c, double rx, double ry, float a, float cr, float cg, float cb) {
        if (a <= 0.003f || rx < 0.5) return;
        final int U = 48, V = 24;
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        double[][] px = new double[(U + 1) * (V + 1)][];
        for (int j = 0; j <= V; j++) {
            double phi = -Math.PI / 2 + Math.PI * j / V;
            for (int i = 0; i <= U; i++) {
                double th = 2 * Math.PI * i / U;
                double nx = Math.cos(phi) * Math.cos(th), ny = Math.sin(phi), nz = Math.cos(phi) * Math.sin(th);
                double x = c.x + rx * nx, y = c.y + ry * ny, z = c.z + rx * nz;
                double vx = x - cp.x, vy = y - cp.y, vz = z - cp.z, vl = Math.sqrt(vx * vx + vy * vy + vz * vz) + 1e-6;
                double rim = 1 - Math.abs((nx * vx + ny * vy + nz * vz) / vl);
                px[j * (U + 1) + i] = new double[]{vx, vy, vz, a * (0.25 + 0.75 * Math.pow(rim, 1.6))};
            }
        }
        for (int j = 0; j < V; j++)
            for (int i = 0; i < U; i++) {
                int[] q = {j * (U + 1) + i, (j + 1) * (U + 1) + i, (j + 1) * (U + 1) + i + 1, j * (U + 1) + i + 1};
                for (int idx : q) {
                    double[] v = px[idx];
                    bb.vertex(m, (float) v[0], (float) v[1], (float) v[2]).color(cr, cg, cb, (float) v[3]).endVertex();
                }
            }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    /** 半球壳：逐顶点按视线和法线的夹角算透明度（边缘亮、正对淡）。 */
    private static void dome(PoseStack ps, Vec3 cp, Vec3 c, double r, float a, float cr, float cg, float cb) {
        if (a <= 0.003f) return;
        final int U = 64, V = 16;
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
                double base = 1 - 0.5 * Math.sin(phi);                         // 越靠近地面越浓
                px[j * (U + 1) + i] = new double[]{vx, vy, vz, a * (0.10 + 0.90 * Math.pow(rim, 2.4)) * base};
            }
        }
        for (int j = 0; j < V; j++)
            for (int i = 0; i < U; i++) {
                int[] q = {j * (U + 1) + i, (j + 1) * (U + 1) + i, (j + 1) * (U + 1) + i + 1, j * (U + 1) + i + 1};
                for (int idx : q) {
                    double[] v = px[idx];
                    bb.vertex(m, (float) v[0], (float) v[1], (float) v[2]).color(cr, cg, cb, (float) v[3]).endVertex();
                }
            }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    /** 贴地的尘土带：竖直的环带，底部浓、顶部淡出。 */
    private static void skirt(PoseStack ps, Vec3 cp, Vec3 c, double r, double h, float a, float cr, float cg, float cb) {
        if (a <= 0.003f) return;
        final int U = 72;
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

    /**
     * 贯穿孔里喷出来的烟柱：地下炸开约 0.6 秒后，一串烟团从孔口往上冲（先快后慢，一路变大），头 2.4 秒最密；
     * 刚冲出来的被火光照成橙色，之后变成灰褐色，几秒后散掉。普通透明混合。
     */
    private static void renderJet(PoseStack ps, Camera cam, Vec3 cp, ClientImpactFx.Impact im, double t) {
        if (t < 0.6 || t > 11) return;
        Vec3 hole = new Vec3(im.pos.x, im.aux, im.pos.z);
        if (hole.distanceTo(cp) > 1200) return;
        java.util.Random rnd = new java.util.Random(Double.doubleToLongBits(im.pos.x * 17 + im.pos.z));
        final int N = 46;
        for (int i = 0; i < N; i++) {
            double t0 = 0.6 + (i < 30 ? i * 0.08 : 2.4 + (i - 30) * 0.25);
            double v0 = (i < 30 ? 75 - i * 1.2 : 30 - (i - 30)) * (0.85 + 0.3 * rnd.nextDouble());
            double sway = rnd.nextGaussian() * 0.4, dirA = rnd.nextDouble() * Math.PI * 2;
            double age = t - t0;
            if (age < 0 || age > 7.5) continue;
            double tau = 1.1;
            double h = v0 * tau * (1 - Math.exp(-age / tau));
            double side = (1.5 + sway) * age * age * 0.6;
            Vec3 p = hole.add(Math.cos(dirA) * side, 2 + h, Math.sin(dirA) * side);
            double size = (5 + 9 * age) * SC * (0.8 + 0.4 * rnd.nextDouble());
            double warm = Math.exp(-age / 0.45);
            float g = (float) (0.36 + 0.1 * rnd.nextDouble());
            float cr = (float) (g + (1.0 - g) * warm), cg = (float) (g * 0.95 + (0.55 - g * 0.95) * warm), cb = (float) (g * 0.88 + (0.25 - g * 0.88) * warm);
            double fade = StrikeTimeline.smooth(StrikeTimeline.clamp01(age / 0.12)) * (1 - StrikeTimeline.smooth(StrikeTimeline.clamp01((age - 3.5) / 4.0)));
            double near = StrikeTimeline.clamp01((p.distanceTo(cp) - size * 0.5 - 4) / 20);
            billboard(ps, cam, cp, p, SMOKE, size, (float) (dirA + age * 0.3), cr, cg, cb, (float) (0.85 * fade * near));
        }
    }

    /**
     * 中心的尘烟云：一圈大团烟尘从坑里涌起，向外扩散并慢慢上升，30 秒内散去；
     * 刚炸开时被火球照成橙色，之后变回灰褐色。普通透明混合（不是加色），烟才是暗的。
     */
    private static void renderDustCloud(PoseStack ps, Camera cam, Vec3 cp, ClientImpactFx.Impact im, double t) {
        if (t < 0 || t > 30 || im.burst()) return;
        double grow = 1 - Math.exp(-t / 2.2);
        double R = (10 + 48 * grow) * dev.celestianail.NailScale.CRATER * im.power.crater() * (im.entry() ? 0.35 : 1);      // 烟尘云随坑放大；贯穿孔口只有一小团
        double fade = StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 0.25)) * (1 - StrikeTimeline.smooth(StrikeTimeline.clamp01((t - 12) / 18)));
        double warm = Math.exp(-t / 1.2);
        java.util.Random rnd = new java.util.Random(Double.doubleToLongBits(im.pos.x * 31 + im.pos.z));
        for (int i = 0; i < 30; i++) {
            double th = rnd.nextDouble() * Math.PI * 2, el = rnd.nextDouble() * 1.1, rf = 0.55 + 0.45 * rnd.nextDouble();
            double y = im.pos.y + R * rf * Math.sin(el) * 0.75 + t * (0.8 + 0.8 * rnd.nextDouble());
            Vec3 p = new Vec3(im.pos.x + R * rf * Math.cos(el) * Math.cos(th), y, im.pos.z + R * rf * Math.cos(el) * Math.sin(th));
            double size = 9 + 0.45 * R * (0.7 + 0.6 * rnd.nextDouble());
            float g = (float) (0.40 + 0.08 * rnd.nextDouble());
            float cr = (float) (g + (1.0 - g) * warm), cg = (float) (g * 0.95 + (0.62 - g * 0.95) * warm), cb = (float) (g * 0.88 + (0.32 - g * 0.88) * warm);
            // 离镜头近的烟团淡出：站在烟云里也能看清天钉，不会被几层烟团叠成一片灰
            double near = StrikeTimeline.clamp01((p.distanceTo(cp) - size * 0.5 - 6) / 24);
            billboard(ps, cam, cp, p, SMOKE, size, (float) (th + t * 0.05 * (rnd.nextBoolean() ? 1 : -1)), cr, cg, cb, (float) (0.78 * fade * near));
        }
    }

    /**
     * 透云辉光：云和雨雪画完之后再画一层柔光和星芒，让闪光透过云层。头顶有方块挡着时不画（室内不漏光）。
     * 画在天钉正前方的深度上，深度测试反过来用（GREATER）：只在比天钉更近的东西（云、山）上面画，
     * 开阔天空上不画（那里光团本身已经看得见），天钉本体上也不画——否则加色会把天钉加成一片纯白，放大也看不见。
     * 原版画云和天气之前已经把镜头旋转乘进了 RenderSystem 的模型视图矩阵，这一阶段再用事件给的 PoseStack 会转两次
     * （以前就是这样，透云的那层一直画在错的方向上），所以用单位矩阵，顶点只减去镜头位置。
     */
    private static void renderBloom(RenderLevelStageEvent event) {
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !mc.level.canSeeSky(BlockPos.containing(cp.x, cp.y + 1, cp.z))) return;
        PoseStack ps = new PoseStack();
        float pt = event.getPartialTick();
        beginAdditive();
        RenderSystem.depthFunc(GL11.GL_GREATER);
        for (ClientStrikes.Strike s : ClientStrikes.active()) {
            double t = s.seconds(pt);
            StrikeTimeline.Flash f = StrikeTimeline.flash(t);
            if (f.glowAlpha() <= 0) continue;
            double[] fr = nailPlane(cp, tip(s, t), -NAIL_DEPTH);
            if (fr == null) continue;
            Vec3 c = new Vec3(fr[0], fr[1], fr[2]);
            softDisc(ps, cam, c, f.glowSize() * 1.6 * 0.34 * fr[3], 0.85f, 0.95f, 1f, f.glowAlpha() * 0.6f);
            billboardAt(ps, cam, c, STAR, f.starSize() * 0.85 * fr[3], f.starRot(), 1f, 1f, 1f, f.starAlpha() * 0.45f);
        }
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        endAdditive();
    }

    static void beginAdditive() {
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.depthMask(false);
        RenderSystem.enableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
    }

    static void endAdditive() {
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    /** 替身缩放：返回挪近后的相对位置和缩放系数。 */
    private static double impostor(Vec3 rel) {
        double dist = rel.length();
        return dist < 1e-3 ? 1.0 : Math.min(1.0, IMPOSTOR_DISTANCE / dist);
    }

    /** 面向相机的贴片。size 为世界尺寸的半边长（米）。 */
    static void billboard(PoseStack ps, Camera cam, Vec3 camPos, Vec3 world, ResourceLocation tex, double size, float rot,
                          float r, float g, float b, float a) {
        if (a <= 0.001f || size <= 0) return;
        Vec3 d = world.subtract(camPos);
        double k = impostor(d);
        billboardAt(ps, cam, d.scale(k), tex, size * k, rot, r, g, b, a);
    }

    /** 面向相机的贴片，c 是已经按替身缩放好的相对镜头位置，size 是缩放后的半边长。 */
    static void billboardAt(PoseStack ps, Camera cam, Vec3 c, ResourceLocation tex, double size, float rot,
                            float r, float g, float b, float a) {
        if (a <= 0.001f || size <= 0) return;
        float s = (float) size;
        Vector3f left = new Vector3f(cam.getLeftVector());
        Vector3f up = new Vector3f(cam.getUpVector());
        float cos = (float) Math.cos(rot), sin = (float) Math.sin(rot);
        Vector3f ax = new Vector3f(left).mul(cos).add(new Vector3f(up).mul(sin)).mul(s);
        Vector3f ay = new Vector3f(up).mul(cos).sub(new Vector3f(left).mul(sin)).mul(s);
        quad(ps, tex, (float) c.x, (float) c.y, (float) c.z, ax, ay, r, g, b, a);
    }

    /** 水平贴片（躺在 XZ 平面上），用于光环、地面光斑。 */
    static void flat(PoseStack ps, Vec3 camPos, Vec3 world, double radius, ResourceLocation tex, float r, float g, float b, float a) {
        if (a <= 0.001f || radius <= 0) return;
        Vec3 d = world.subtract(camPos);
        double k = impostor(d);
        Vec3 c = d.scale(k);
        float s = (float) (radius * k);
        quad(ps, tex, (float) c.x, (float) c.y, (float) c.z, new Vector3f(s, 0, 0), new Vector3f(0, 0, s), r, g, b, a);
    }

    /** 沿竖直轴的光带（绕轴朝向相机），from 端亮、to 端淡出。宽度为半宽。 */
    static void beam(PoseStack ps, Vec3 camPos, Vec3 from, Vec3 to, double wFrom, double wTo, ResourceLocation tex,
                     float r, float g, float b, float a) {
        if (a <= 0.001f || from.distanceToSqr(to) < 1e-4) return;
        Vec3 mid = from.add(to).scale(0.5);
        double k = impostor(mid.subtract(camPos));
        Vec3 f = from.subtract(camPos).scale(k), t = to.subtract(camPos).scale(k);
        Vec3 axis = to.subtract(from).normalize();
        Vec3 toCam = camPos.subtract(mid).normalize();
        Vec3 side = axis.cross(toCam);
        if (side.lengthSqr() < 1e-6) side = new Vec3(1, 0, 0);
        side = side.normalize();
        Vec3 sf = side.scale(wFrom * k), st = side.scale(wTo * k);
        RenderSystem.setShaderTexture(0, tex);
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        bb.vertex(m, (float) (f.x - sf.x), (float) (f.y - sf.y), (float) (f.z - sf.z)).uv(0, 0).color(r, g, b, a).endVertex();
        bb.vertex(m, (float) (f.x + sf.x), (float) (f.y + sf.y), (float) (f.z + sf.z)).uv(1, 0).color(r, g, b, a).endVertex();
        bb.vertex(m, (float) (t.x + st.x), (float) (t.y + st.y), (float) (t.z + st.z)).uv(1, 1).color(r, g, b, a).endVertex();
        bb.vertex(m, (float) (t.x - st.x), (float) (t.y - st.y), (float) (t.z - st.z)).uv(0, 1).color(r, g, b, a).endVertex();
        BufferUploader.drawWithShader(bb.end());
    }

    static void quad(PoseStack ps, ResourceLocation tex, float cx, float cy, float cz, Vector3f ax, Vector3f ay,
                             float r, float g, float b, float a) {
        RenderSystem.setShaderTexture(0, tex);
        Matrix4f m = ps.last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        bb.vertex(m, cx + ax.x + ay.x, cy + ax.y + ay.y, cz + ax.z + ay.z).uv(0, 0).color(r, g, b, a).endVertex();
        bb.vertex(m, cx + ax.x - ay.x, cy + ax.y - ay.y, cz + ax.z - ay.z).uv(0, 1).color(r, g, b, a).endVertex();
        bb.vertex(m, cx - ax.x - ay.x, cy - ax.y - ay.y, cz - ax.z - ay.z).uv(1, 1).color(r, g, b, a).endVertex();
        bb.vertex(m, cx - ax.x + ay.x, cy - ax.y + ay.y, cz - ax.z + ay.z).uv(1, 0).color(r, g, b, a).endVertex();
        BufferUploader.drawWithShader(bb.end());
    }
}

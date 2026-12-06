package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientNails;
import dev.celestianail.client.DescentFx;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.strike.DescentTimeline;
import dev.celestianail.strike.NailRegistry;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 缓降打击画在世界里的光（2026-11-22）：
 * <ul>
 * <li>包着天钉的一圈光：天钉身后一大片柔光 + 淡淡的放射光芒，前面只盖一层很薄的白光——天钉一直看得清。夜里更亮、白天淡一些；</li>
 * <li>尖端正下方地面上的光斑，越往下越大越亮；以那里为圆心一圈圈往外扩散的光环（每 2.5 秒一圈，扩到地面爆炸的外沿）；</li>
 * <li>碎裂：冠部一团蓝白的光爆，外面一圈水平的冲击光环飞快扩开（不是动能打击那种黑白冲击帧和十字星芒）。</li>
 * </ul>
 * 位置和天钉本体一样用替身缩放（离得太远时挪近缩小），光和天钉的前后关系不变。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class DescentFxRenderer {
    private static final double SC = dev.celestianail.NailScale.S;
    private static final double CORE = 18 * SC;
    private static final double RING_PERIOD = 2.5;

    private DescentFxRenderer() { }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !DescentFx.active()) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        PoseStack ps = event.getPoseStack();
        float pt = event.getPartialTick();
        float night = Mth.clamp((1f - level.getSkyDarken(pt)) / 0.8f, 0f, 1f);

        StrikeFxRenderer.beginAdditive();
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (e.state() != CelestiaNailEntity.STATE_DESCENDING) continue;
            double t = ClientNails.stateSeconds(e, level, pt);
            Vec3 tip = new Vec3(e.x(), ClientNails.tipY(e, level, pt), e.z());
            wrap(ps, cam, cp, tip, t, night);
            ground(ps, cp, e, t, night);
        }
        for (DescentFx.Shatter s : DescentFx.shatters()) shatter(ps, cam, cp, s, s.seconds(level, pt), night);
        for (DescentFx.Blast b : DescentFx.blasts()) blastFlash(ps, cam, cp, b, b.seconds(level, pt));
        // 前面那层很薄的白光（普通混合）：裹着天钉，但看得清
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        for (DescentFx.Blast b : DescentFx.blasts()) blastSmoke(ps, cam, cp, b, b.seconds(level, pt), night);
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (e.state() != CelestiaNailEntity.STATE_DESCENDING) continue;
            double t = ClientNails.stateSeconds(e, level, pt);
            Vec3 tip = new Vec3(e.x(), ClientNails.tipY(e, level, pt), e.z());
            double[] fr = StrikeFxRenderer.nailPlane(cp, tip, -26 * SC);
            if (fr == null) continue;
            float a = (float) (DescentTimeline.wrap(t) * (0.10 + 0.10 * night));
            StrikeFxRenderer.softDisc(ps, cam, new Vec3(fr[0], fr[1], fr[2]), 20 * SC * fr[3], 0.92f, 0.96f, 1f, a);
        }
        StrikeFxRenderer.endAdditive();
    }

    /** 地面爆炸的火光（加色）：橙白的一团，0.2 秒内褪掉，夜里照得很亮。 */
    private static void blastFlash(PoseStack ps, Camera cam, Vec3 cp, DescentFx.Blast b, double t) {
        if (t < 0 || t > 0.8) return;
        double p = b.power();
        float a = (float) (t < 0.03 ? t / 0.03 : Math.exp(-(t - 0.03) / 0.16));
        Vec3 c = new Vec3(b.x(), b.y() + p * 0.5, b.z());
        StrikeFxRenderer.billboard(ps, cam, cp, c, StrikeFxRenderer.GLOW, p * (1.8 + 2.5 * t), b.spin(), 1f, 0.78f, 0.45f, a);
        StrikeFxRenderer.billboard(ps, cam, cp, c, StrikeFxRenderer.GLOW, p * 0.9, b.spin(), 1f, 0.95f, 0.85f, a);
    }

    /** 爆炸的烟（普通混合）：一大团灰褐色的烟往上翻、慢慢胀大变淡；开头一小段带着火光的橙色。 */
    private static void blastSmoke(PoseStack ps, Camera cam, Vec3 cp, DescentFx.Blast b, double t, float night) {
        if (t < 0 || t > DescentFx.BLAST_LIFE) return;
        double p = b.power();
        double x = t / DescentFx.BLAST_LIFE;
        double size = p * (0.9 + 2.6 * Math.sqrt(x));
        float a = (float) (Math.min(1, t / 0.12) * Math.pow(1 - x, 1.6) * 0.8);
        float hot = (float) Math.max(0, 1 - t / 0.9);
        float shade = 0.36f + 0.12f * (1 - night);
        float r = shade + 0.45f * hot, g = shade * 0.95f + 0.22f * hot, bl = shade * 0.9f;
        Vec3 c = new Vec3(b.x(), b.y() + p * 0.4 + t * (1.5 + p * 0.25), b.z());
        StrikeFxRenderer.billboard(ps, cam, cp, c, StrikeFxRenderer.SMOKE, size, b.spin() + (float) (t * 0.15), r, g, bl, a);
    }

    /** 天钉身后的柔光和放射光芒（加色）。 */
    private static void wrap(PoseStack ps, Camera cam, Vec3 cp, Vec3 tip, double t, float night) {
        double w = DescentTimeline.wrap(t);
        if (w <= 0.001) return;
        double[] pl = StrikeFxRenderer.nailPlane(cp, tip, 26 * SC);
        if (pl == null) return;
        Vec3 c = new Vec3(pl[0], pl[1], pl[2]);
        double k = pl[3];
        double pulse = 1 + 0.06 * Math.sin(t * Math.PI * 1.3) + 0.03 * Math.sin(t * Math.PI * 3.7);
        float dayK = 0.4f + 0.6f * night;
        StrikeFxRenderer.softDisc(ps, cam, c, 46 * SC * pulse * k, 0.70f, 0.85f, 1f, (float) (0.45 * w * dayK));
        StrikeFxRenderer.softDisc(ps, cam, c, 22 * SC * pulse * k, 0.85f, 0.93f, 1f, (float) (0.55 * w * dayK));
        StrikeFxRenderer.billboardAt(ps, cam, c, StrikeFxRenderer.RAYS, 95 * SC * pulse * k, (float) (t * 0.05), 0.80f, 0.90f, 1f, (float) (0.22 * w * dayK));
    }

    /**
     * 地面上的光斑和一圈圈往外扩的光环（贴着地面画，被近处的山和方块挡住）。
     * 高空机器：光环和光墙画在机器那一层（爆炸往外扩的地方）；钻地：地面上只有光斑（天钉还在地面以上时），光环在地下空腔那一层，只有在地下才看得到。
     */
    private static void ground(PoseStack ps, Vec3 cp, NailRegistry.Entry e, double t, float night) {
        DescentTimeline.Geometry geo = e.descentGeometry();
        double p = DescentTimeline.progress(t);
        double size = Math.max(0.4, geo.reach() / DescentTimeline.FRONT_MAX);
        float dayK = 0.35f + 0.65f * night;
        double spot = (14 + 46 * Math.sqrt(p)) * size;
        double spotY = geo.burrow() ? e.groundY() + 0.6 : geo.planeY() + 0.6;
        double tip = geo.tip(t);
        float spotA = (float) ((0.15 + 0.5 * p) * dayK * DescentTimeline.wrap(t));
        if (geo.burrow()) spotA *= (float) StrikeTimeline.clamp01((tip - e.groundY()) / 30.0);
        StrikeFxRenderer.flat(ps, cp, new Vec3(e.x(), spotY, e.z()), spot, StrikeFxRenderer.GLOW, 0.75f, 0.88f, 1f, spotA);
        double f0 = geo.front(t);
        if (f0 <= 0) return;
        double front = f0 + 12 * size;
        double since = t - geo.frontStart();
        for (int i = 0; i < 3; i++) {
            double age = (since % RING_PERIOD) + i * RING_PERIOD;
            if (age > since) continue;
            double x = age / (RING_PERIOD * 3);
            double r = front * Math.sqrt(x);
            float a = (float) ((1 - x) * (1 - x) * (0.45 + 0.55 * geo.intensity(t)) * (0.55f + 0.45f * night));
            Vec3 rc = new Vec3(e.x(), geo.planeY() + 1.0, e.z());
            StrikeFxRenderer.flat(ps, cp, rc, r, StrikeFxRenderer.HALO, 0.80f, 0.90f, 1f, a);
            // 贴地的光环在树林里会被树冠挡住：再立一圈往外推的光墙，从地面一直到树冠上面，顶上淡出
            if (!geo.sky()) wall(ps, cp, rc.add(0, -3, 0), r * 0.86, 34 * Math.min(1.5, size), 0.75f, 0.88f, 1f, a * 0.55f);
        }
    }

    /** 一圈竖着的光墙（加色，顶点色）：半径 r、从 c 往上 h 格，底部亮、顶上淡到 0。离得太远时和别的光一样挪近缩小。 */
    private static void wall(PoseStack ps, Vec3 cp, Vec3 c, double r, double h, float cr, float cg, float cb, float a) {
        if (a <= 0.003f || r <= 1) return;
        Vec3 rel = c.subtract(cp);
        double k = Math.min(1.0, 300.0 / Math.max(1e-3, rel.length()));
        Vec3 o = rel.scale(k);
        double rr = r * k, hh = h * k;
        org.joml.Matrix4f m = ps.last().pose();
        com.mojang.blaze3d.vertex.BufferBuilder bb = com.mojang.blaze3d.vertex.Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionColorShader);
        bb.begin(com.mojang.blaze3d.vertex.VertexFormat.Mode.QUADS, com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_COLOR);
        int n = 96;
        for (int i = 0; i < n; i++) {
            double a0 = Math.PI * 2 * i / n, a1 = Math.PI * 2 * (i + 1) / n;
            float x0 = (float) (o.x + Math.cos(a0) * rr), z0 = (float) (o.z + Math.sin(a0) * rr);
            float x1 = (float) (o.x + Math.cos(a1) * rr), z1 = (float) (o.z + Math.sin(a1) * rr);
            float y0 = (float) o.y, y1 = (float) (o.y + hh);
            bb.vertex(m, x0, y0, z0).color(cr, cg, cb, a).endVertex();
            bb.vertex(m, x1, y0, z1).color(cr, cg, cb, a).endVertex();
            bb.vertex(m, x1, y1, z1).color(cr, cg, cb, 0f).endVertex();
            bb.vertex(m, x0, y1, z0).color(cr, cg, cb, 0f).endVertex();
        }
        com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(bb.end());
        RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionTexColorShader);
    }

    /** 碎裂：冠部的光爆（先猛地胀大再褪去）和一圈飞快扩开的水平冲击光环。 */
    private static void shatter(PoseStack ps, Camera cam, Vec3 cp, DescentFx.Shatter s, double t, float night) {
        if (t < 0 || t > 6 || !s.visible()) return;
        Vec3 rel = s.crown().subtract(cp);
        double k = StrikeFxRenderer.nailK(rel.subtract(0, CORE, 0));
        Vec3 c = rel.scale(k);
        double grow = 1 - Math.exp(-t / 0.12);
        double fade = t < 0.04 ? t / 0.04 : Math.exp(-(t - 0.04) / 0.55);
        float dayK = 0.6f + 0.4f * night;
        StrikeFxRenderer.softDisc(ps, cam, c, (25 + 95 * grow) * SC * k, 0.80f, 0.90f, 1f, (float) (Math.min(1, 1.1 * fade) * dayK));
        StrikeFxRenderer.softDisc(ps, cam, c, (10 + 30 * grow) * SC * k, 1f, 1f, 1f, (float) (Math.min(1, 1.4 * fade)));
        StrikeFxRenderer.billboardAt(ps, cam, c, StrikeFxRenderer.RAYS, (60 + 220 * grow) * SC * k, (float) (t * 0.3), 0.85f, 0.93f, 1f, (float) (0.7 * fade));
        // 水平冲击光环：1.5 秒扩到 260 格（按威力缩放；地下空腔里只扩到洞壁）
        double x = Math.min(1, t / 1.5);
        double rMax = s.underground() ? StrikeTimeline.CAVE_RX * 1.1 : 260 * Math.max(0.5, s.scale());
        double r = rMax * (1 - Math.pow(1 - x, 2));
        float ra = (float) ((1 - x) * 0.9 * dayK);
        StrikeFxRenderer.flat(ps, cp, s.crown(), r, StrikeFxRenderer.HALO, 0.85f, 0.93f, 1f, ra);
        StrikeFxRenderer.flat(ps, cp, s.crown().add(0, -20 * SC, 0), r * 0.8, StrikeFxRenderer.HALO, 0.75f, 0.88f, 1f, ra * 0.6f);
    }
}

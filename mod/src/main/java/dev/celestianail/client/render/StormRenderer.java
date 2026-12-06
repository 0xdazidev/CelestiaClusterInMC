package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.DisasterClient;
import dev.celestianail.client.RiftEffects;
import dev.celestianail.disaster.Disaster;
import dev.celestianail.disaster.Rift;
import dev.celestianail.disaster.Tornado;
import dev.celestianail.sanct.SanctifiedZones;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.List;

/**
 * 灾变从外面、从远处看的样子：龙卷风的漏斗和云盖、沙尘、暴风雪的云和雪幕、大雾的雾海。
 * <p>
 * 画法参考老牌的龙卷风模组 Weather2（Weather, Storms &amp; Tornadoes，Corosus）：不画光滑的面，而是用几千张<b>柔边的云团贴片</b>叠出来——
 * 漏斗是一层层的圆环，每环十几张贴片像瓦片一样贴着漏斗表面（朝外、各自随机偏转 ±45°、往里倾 30°），每张明暗随机；
 * 越靠下的环转得越快（角速度 ∝ (2 − 高度比例) / 半径²），上下层之间互相错动，看起来就是翻滚着旋转的一根；
 * 轮廓处贴片是侧着的、稀的，所以边缘毛茸茸、有颗粒感，没有硬边。顶上的云盖、底下的尘土、周围的沙尘也都是同样的贴片。
 * 这里只借用了它的思路，代码和贴图（tools/textures/make_storm_textures.py 生成的 storm_puff.png）都是自己写的。
 * <p>
 * 所有贴片先攒进一个批次，按离镜头的远近排好（远的先画）再一次画出去，半透明叠起来才对。位置都由（天钉的种子、序号、时间）算出来，不存状态。
 * <ul>
 *   <li><b>龙卷风</b>：以天钉轴线为中心、不移动。颜色：灰色的凝结云，越往下掺进越多卷起来的尘土（DisasterClient.dust）；向阳的一侧亮一些。
 *       刚出现时只有头顶的乌云盖，然后漏斗像一根绳子从云底伸下来、慢慢变粗。风墙里一千多片碎屑绕着飞。
 *       <br><b>火龙卷</b>：下半截的贴片换成火的颜色（黄 → 橙 → 红，自己发光、不随昼夜变暗），上半截熏黑，加上火星和底下的一团光；</li>
 *   <li><b>沙尘暴</b>：龙卷风周围几百团朝着镜头的大尘团，从外面看是一座尘土的穹顶；镜头靠近时附近的尘团淡掉，换成镜头自己的雾和沙粒；</li>
 *   <li><b>暴风雪</b>：压得很低的灰白云盖 + 下面一大团雪雾；</li>
 *   <li><b>大雾</b>：贴地的一片雾海，悬浮的天钉从上面露出来；天钉周围的风眼是雾海中间的一个洞；
 *       时间碎片（Rift）是雾里一个个半透明的泡——从外面看是那个时刻的雾色（黑夜深蓝、正午暖白、黄昏橙红、雷雨暗灰），
 *       亮的泡在雾里透出一团光，黑夜的泡里飘着星星，雷雨的泡打闪时整个一亮；从泡里往外看，泡壁是外面那个时刻的颜色。
 *       鬼打墙时前方雾里浮现出天钉的影子（一道竖着的蓝光）。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class StormRenderer {
    private StormRenderer() { }

    private static final double TAU = Math.PI * 2;

    /** 云团贴片的批次。每张：中心 (3)、两条半轴 (6)、颜色 (4)、贴图格子和翻转 (1)。 */
    private static final class Batch {
        private static final int STRIDE = 14;
        private float[] v = new float[STRIDE * 4096];
        private long[] keys = new long[4096];
        private int n;

        void add(double cx, double cy, double cz, double ax, double ay, double az, double bx, double by, double bz,
                 int cell, float r, float g, float b, float a) {
            if (a <= 0.004f) return;
            if (n == keys.length) {
                keys = Arrays.copyOf(keys, n * 2);
                v = Arrays.copyOf(v, v.length * 2);
            }
            int o = n * STRIDE;
            v[o] = (float) cx; v[o + 1] = (float) cy; v[o + 2] = (float) cz;
            v[o + 3] = (float) ax; v[o + 4] = (float) ay; v[o + 5] = (float) az;
            v[o + 6] = (float) bx; v[o + 7] = (float) by; v[o + 8] = (float) bz;
            // 颜色超过 1 转成字节会绕回 0（白雪雾的蓝色通道 1.02 → 4，画出来发黄），统一夹住
            v[o + 9] = Mth.clamp(r, 0f, 1f); v[o + 10] = Mth.clamp(g, 0f, 1f); v[o + 11] = Mth.clamp(b, 0f, 1f); v[o + 12] = Math.min(1f, a); v[o + 13] = cell;
            float d2 = v[o] * v[o] + v[o + 1] * v[o + 1] + v[o + 2] * v[o + 2];
            keys[n] = ((long) Float.floatToRawIntBits(d2) << 32) | n;     // 正的 float 按位比较和按值比较顺序一样
            n++;
        }

        /** 朝着镜头的一团（left / up 是镜头的左、上方向），在屏幕平面里转 rot。 */
        void billboard(Vector3f left, Vector3f up, double cx, double cy, double cz, double sx, double sy, double rot,
                       int cell, float r, float g, float b, float a) {
            double c = Math.cos(rot), s = Math.sin(rot);
            add(cx, cy, cz, (left.x() * c + up.x() * s) * sx, (left.y() * c + up.y() * s) * sx, (left.z() * c + up.z() * s) * sx,
                    (up.x() * c - left.x() * s) * sy, (up.y() * c - left.y() * s) * sy, (up.z() * c - left.z() * s) * sy, cell, r, g, b, a);
        }

        void draw(Matrix4f pose) {
            if (n == 0) return;
            Arrays.sort(keys, 0, n);
            BufferBuilder bb = Tesselator.getInstance().getBuilder();
            bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            for (int i = n - 1; i >= 0; i--) {
                int o = (int) (keys[i] & 0xffffffffL) * STRIDE;
                float cx = v[o], cy = v[o + 1], cz = v[o + 2], ax = v[o + 3], ay = v[o + 4], az = v[o + 5], bx = v[o + 6], by = v[o + 7], bz = v[o + 8];
                float r = v[o + 9], g = v[o + 10], b = v[o + 11], a = v[o + 12];
                int cell = (int) v[o + 13];
                float u0 = (cell & 1) * 0.5f, v0 = ((cell >> 1) & 1) * 0.5f, u1 = u0 + 0.5f, v1 = v0 + 0.5f;
                if ((cell & 4) != 0) { float t = u0; u0 = u1; u1 = t; }
                if ((cell & 8) != 0) { float t = v0; v0 = v1; v1 = t; }
                bb.vertex(pose, cx - ax - bx, cy - ay - by, cz - az - bz).uv(u0, v1).color(r, g, b, a).endVertex();
                bb.vertex(pose, cx + ax - bx, cy + ay - by, cz + az - bz).uv(u1, v1).color(r, g, b, a).endVertex();
                bb.vertex(pose, cx + ax + bx, cy + ay + by, cz + az + bz).uv(u1, v0).color(r, g, b, a).endVertex();
                bb.vertex(pose, cx - ax + bx, cy - ay + by, cz - az + bz).uv(u0, v0).color(r, g, b, a).endVertex();
            }
            BufferUploader.drawWithShader(bb.end());
            n = 0;
        }
    }

    private static final Batch BATCH = new Batch();

    private static double h(long seed, int i, int k) {
        return SanctifiedZones.hash01(seed, i, k);
    }

    private static float near(double dist, double d0, double d1) {
        return (float) Disaster.smooth((dist - d0) / (d1 - d0));
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        ShaderInstance shader = DisasterClient.puffShader;
        if (level == null || shader == null || DisasterClient.debugClear) return;
        float pt = event.getPartialTick();
        List<Disaster.Zone> zones = DisasterClient.zones(level, pt);
        if (zones.isEmpty()) return;
        Camera cam = event.getCamera();
        if (cam.getFluidInCamera() != FogType.NONE) return;
        Vec3 cp = cam.getPosition();
        double far = mc.gameRenderer.getDepthFar();
        double time = (level.getGameTime() % 2_400_000L + pt) / 20.0;
        float day = DisasterClient.daylight(level, pt);
        // 镜头在天气里：按镜头的雾把远处的东西雾掉（大的东西在雾里看得比地形远一些：先看见一团暗影）；在外面：只有一点大气透视
        float w = Math.min(1f, DisasterClient.weight(pt) * 2f);
        float hazeStart = Mth.lerp(w, 500f, DisasterClient.fogFar * 0.4f), hazeEnd = Mth.lerp(w, 2600f, DisasterClient.fogFar * 3.2f);
        float hazeMax = Mth.lerp(w, 0.35f, 1f);
        float[] fog = DisasterClient.fogColor;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        Matrix4f pose = new Matrix4f();      // 这一阶段模型视图矩阵里已经有镜头旋转了（见 NailGlowRenderer）
        for (Disaster.Zone z : zones) {
            double d = Math.hypot(z.x() - cp.x, z.z() - cp.z);
            if (d - Math.max(z.radius(), Tornado.deckRadius(z) * 1.55) > far * 0.95) continue;
            Vector3f left = cam.getLeftVector(), up = cam.getUpVector();
            boolean tornado = z.type() == Disaster.TORNADO && z.intensity() > 0.01;
            // 碎屑：漏斗背后的那一半先画（会被漏斗挡住），前面的一半最后画
            if (tornado) debris(pose, left, up, cp, z, time, day, true);
            switch (z.type()) {
                case Disaster.TORNADO -> tornado(level, left, up, cp, z, time, day, pt);
                case Disaster.BLIZZARD -> blizzard(left, up, cp, z, time, day);
                case Disaster.RIFT -> rift(level, left, up, cp, z, time, day);
                default -> { }
            }
            RenderSystem.setShaderTexture(0, DisasterClient.PUFF);
            RenderSystem.setShader(() -> shader);
            shader.safeGetUniform("HazeColor").set(fog[0], fog[1], fog[2], hazeMax);
            shader.safeGetUniform("HazeRange").set(hazeStart, hazeEnd);
            BATCH.draw(pose);
            if (z.type() == Disaster.RIFT) riftOverlay(level, pose, cp, z, time, pt, hazeStart, hazeEnd, hazeMax, w);
            if (tornado) {
                debris(pose, left, up, cp, z, time, day, false);
                if (DisasterClient.fire(z.id()) > 0.01f) embers(pose, left, up, cp, z, time);
            }
        }
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    // ---- 龙卷风 ----

    private static final float[][] FIRE = {{1.0f, 0.86f, 0.36f}, {1.0f, 0.60f, 0.14f}, {0.96f, 0.34f, 0.07f}, {0.72f, 0.14f, 0.05f}};

    private static void tornado(ClientLevel level, Vector3f left, Vector3f up, Vec3 cp, Disaster.Zone z, double time, float day, float pt) {
        double I = z.intensity();
        if (I < 0.01) return;
        long seed = z.seed();
        double base = Tornado.baseY(z), H = Tornado.height(z);
        double cx = z.x() - cp.x, cz = z.z() - cp.z, cy = base - cp.y;
        float[] dust = DisasterClient.dust(z.id());
        float loose = DisasterClient.loose(z.id());
        float fire = DisasterClient.fire(z.id());
        // 光：太阳偏东 / 偏西时从那一侧打过来；正午 / 夜里退成固定的侧光
        double sun = level.getSunAngle(pt);
        double lx = -Math.sin(sun) * 0.9 + 0.25, lz = 0.5, ll = Math.hypot(lx, lz);
        lx /= ll; lz /= ll;
        final float cloudR = 0.56f, cloudG = 0.57f, cloudB = 0.60f;
        float[] col = new float[3];

        // 1. 头顶的乌云盖（最先出现）：三层平躺的云团，顺着旋转的方向拉长；最下面一层（云底）最暗，越往外越亮、越稀，边缘参差不齐。
        //    火龙卷：云底靠中间的一圈被下面的火映红
        float deckA = (float) Disaster.smooth(I / 0.3);
        double topR = Tornado.radius(z, 1.0);
        double deckR = Tornado.deckRadius(z) * (0.45 + 0.55 * I);
        double revealD = Disaster.smooth((I - 0.12) / 0.55);
        double inner = 5 + topR * 0.72 * Disaster.smooth(revealD / 0.2);      // 漏斗伸出来以后中间是喇叭口，之前云盖是实心的
        float mixD = 0.30f * dust[3];
        float soot = 0.5f * fire;
        double deckY = cy + H + 2;
        for (int layer = 0; layer < 3; layer++) {
            long ls = seed ^ (0xDEC0L + layer * 7919L);
            float dk = 0.33f + 0.07f * layer;
            float dr = Mth.lerp(mixD, dk, dust[0] * 0.7f), dg = Mth.lerp(mixD, dk * 1.01f, dust[1] * 0.7f), db = Mth.lerp(mixD, dk * 1.06f, dust[2] * 0.7f);
            dr = Mth.lerp(soot, dr, 0.20f); dg = Mth.lerp(soot, dg, 0.15f); db = Mth.lerp(soot, db, 0.13f);
            double rr = inner * (1 + 0.07 * layer);
            for (int ring = 0; rr < deckR && ring < 80; ring++) {
                double s = 16 + 10 * h(ls, ring, 0) + rr * 0.05;
                int cnt = Math.max(6, (int) Math.ceil(TAU * rr / (1.2 * s)));
                double k = (rr - inner) / (deckR - inner);
                double rot = time * (0.07 * topR / rr + 0.012) * (1 - 0.12 * layer) + ring * 2.399;
                // 从三成半径处就开始慢慢变淡，一直淡到边上（之前六成以内都是实的，远看是一块边缘清楚的黑盘子）
                float ringA = (float) (0.86 * deckA * Disaster.smooth(k / 0.05 + 0.4) * Math.pow(1 - Disaster.smooth((k - 0.30) / 0.70), 1.25));
                // 越往外云越薄、被天光照透：颜色往亮灰白靠，和周围的天空接得上
                float rimK = 0.72f * (float) Disaster.smooth((k - 0.22) / 0.66) * (1f - soot);
                float glow = fire * (float) (1 - Disaster.smooth(k / 0.45)) * (layer == 0 ? 0.55f : 0.22f);
                for (int j = 0; j < cnt; j++) {
                    int id = ring * 97 + j;
                    double h1 = h(ls, id, 1), h2 = h(ls, id, 2), h3 = h(ls, id, 3);
                    if (h3 < (k - 0.38) * 1.15) continue;                      // 越往外越稀稀拉拉
                    double th = rot + TAU * j / cnt + (h1 - 0.5) * 0.3;
                    double r = rr * (0.95 + 0.10 * h2);
                    double c = Math.cos(th), sn = Math.sin(th);
                    double y = deckY + layer * 18 + (h1 - 0.5) * 18 + 40 * k * k;
                    float m = (float) (0.66 + 0.40 * h2) * day * (float) (0.86 + 0.14 * (c * lx + sn * lz)) * (0.84f + 0.32f * (float) k);
                    float cr = dr * m, cg = dg * m, cb = db * m;
                    if (rimK > 0.004f) {
                        float lit = (float) (0.76 + 0.14 * h2) * day;
                        cr = Mth.lerp(rimK, cr, lit * 0.96f); cg = Mth.lerp(rimK, cg, lit * 0.98f); cb = Mth.lerp(rimK, cb, lit * 1.03f);
                    }
                    if (glow > 0.004f) {
                        float gk = glow * (0.55f + 0.45f * (float) h1);
                        cr = Mth.lerp(gk, cr, 0.66f); cg = Mth.lerp(gk, cg, 0.19f); cb = Mth.lerp(gk, cb, 0.05f);
                    }
                    double tilt = (h3 - 0.5) * 0.5;
                    // 长轴顺着切向（旋转的流线），短轴沿径向，稍微带一点上下倾斜
                    BATCH.add(cx + c * r, y, cz + sn * r, -sn * s * 1.45, 0, c * s * 1.45, c * s * 0.9, tilt * s, sn * s * 0.9,
                            (id & 3) | ((id >> 2 & 3) << 2), cr, cg, cb, ringA);
                }
                rr += s * 0.72;
            }
        }

        // 1b. 云盖外面零零散散的碎云（朝着镜头的扁云团，越远越淡、越小），再垫一圈很淡很大的灰雾：
        //     乌云和晴空之间是一段渐变，不是一条线
        long ws = seed ^ 0x5C0DL;
        int scud = (int) (230 * deckA);
        for (int i = 0; i < scud; i++) {
            double h1 = h(ws, i, 1), h2 = h(ws, i, 2), h3 = h(ws, i, 3), h4 = h(ws, i, 4);
            double kk = h1 * h1 * 0.4 + h1 * 0.6;
            double rho = deckR * (0.70 + 0.85 * kk);
            double th = h2 * TAU + time * 0.012 * (deckR / rho);
            double x = cx + Math.cos(th) * rho, zz = cz + Math.sin(th) * rho;
            double y = deckY + 18 + (h4 - 0.5) * 70 + 34 * kk;
            double sz = (40 + 44 * h3) * (1 - 0.35 * kk);
            float m = (float) (0.70 + 0.18 * h4) * day;
            float a = 0.42f * deckA * (float) ((1 - kk) * (1 - kk) * (0.45 + 0.55 * h3)) * near(Math.sqrt(x * x + y * y + zz * zz), 60, 160);
            BATCH.billboard(left, up, x, y, zz, sz * 1.5, sz * 0.62, (h2 - 0.5) * 0.5, i & 15,
                    Mth.lerp(soot, m * 0.97f, 0.22f), Mth.lerp(soot, m * 0.99f, 0.18f), Mth.lerp(soot, m * 1.04f, 0.16f), a);
        }
        for (int i = 0; i < 100; i++) {
            long hs2 = seed ^ 0x4A10L;
            double h1 = h(hs2, i, 1), h2 = h(hs2, i, 2), h3 = h(hs2, i, 3), h4 = h(hs2, i, 4);
            double rho = deckR * (0.45 + 0.85 * h1);
            double th = h2 * TAU + time * 0.008;
            double x = cx + Math.cos(th) * rho, zz = cz + Math.sin(th) * rho;
            double y = deckY - 95 + 150 * h3;
            double sz = 110 + 100 * h4;
            float g = (float) (0.50 + 0.10 * h4) * day;
            float a = 0.085f * deckA * (float) (1 - Disaster.smooth((rho / deckR - 0.75) / 0.55)) * near(Math.sqrt(x * x + y * y + zz * zz), 110, 260);
            BATCH.billboard(left, up, x, y, zz, sz, sz * 0.6, (h2 - 0.5) * 0.4, i & 15,
                    Mth.lerp(mixD, g, dust[0] * 0.75f), Mth.lerp(mixD, g * 1.02f, dust[1] * 0.75f), Mth.lerp(mixD, g * 1.07f, dust[2] * 0.75f), a);
        }

        // 2. 沙尘暴：周围一大片朝着镜头的尘团（外面看是一座尘土的穹顶；离镜头近的淡掉）。地上能卷起来的沙土越多越浓
        float[] dc = new float[3];
        DisasterClient.dustColor(z.id(), 1.15f, dc);
        double R = z.radius();
        float hazeA = (float) (I * (0.10 + 0.22 * loose) * Disaster.smooth((I - 0.25) / 0.4));
        int hazeN = (int) (420 * Math.min(1.0, I * 1.5));
        for (int i = 0; i < hazeN; i++) {
            long hs = seed ^ 0x4A2EL;
            double h1 = h(hs, i, 1), h2 = h(hs, i, 2), h3 = h(hs, i, 3), h4 = h(hs, i, 4);
            double rho = R * (0.20 + 0.45 * Math.sqrt(h1));
            double th = h2 * TAU + time * 0.035 * (0.5 + 80.0 / rho);
            double top = (240 - 150 * Math.pow(rho / (R * 0.65), 1.5)) * (0.45 + 0.55 * I);
            double y = z.groundY() - cp.y - 6 + top * h3 * h3;
            double x = cx + Math.cos(th) * rho, zz = cz + Math.sin(th) * rho;
            double dist = Math.sqrt(x * x + y * y + zz * zz);
            double s = 32 + 28 * h4;
            float m = (float) (0.78 + 0.3 * h3) * day;
            float a = hazeA * (float) (1 - 0.6 * h3) * near(dist, 45, 120);
            BATCH.billboard(left, up, x, y, zz, s, s * 0.8, h4 * TAU, i & 15, dc[0] * m, dc[1] * m, dc[2] * m, a);
        }

        // 3. 漏斗：一层层的圆环，从云底往下伸（tip = 漏斗尖此刻伸到的高度比例）。
        //    每环两种贴片：贴着漏斗表面的"瓦片"（随机偏转 ±45°，顺着表面的坡度、稍微往里扣；转到侧对镜头时淡掉，不然轮廓上全是一根根的针）
        //    和朝着镜头的云团（轮廓靠它们撑着，所以边缘是毛茸茸的一团团）
        double reveal = Disaster.smooth((I - 0.12) / 0.55);
        if (reveal <= 0.001) return;
        double tip = 1 - reveal;
        float bodyA = (float) Math.min(1.0, I * 1.5);
        double hn = 0;
        for (int layer = 0; hn <= 1.0 && layer < 900; layer++) {
            double r = funnelRadius(hn, I, tip, z.tw());
            double s = Mth.clamp(r * 0.22, 4.0, 26);
            // 表面的坡度：漏斗往上变粗的地方（尤其是接进云盖的喇叭口）瓦片跟着往外倒；那里一圈圈之间隔得远，按坡度加密
            double slope = (funnelRadius(hn + 0.01, I, tip, z.tw()) - funnelRadius(hn - 0.01, I, tip, z.tw())) / (0.02 * H);
            double step = s * 0.24 / H / Math.sqrt(1 + slope * slope);
            if (hn < tip - 0.01) { hn += step; continue; }
            double phi = Mth.clamp(Math.atan(slope) - 0.35, -0.5, 1.3);
            double sp = Math.sin(phi), cph = Math.cos(phi);
            int cnt = Math.max(8, (int) Math.ceil(TAU * r / (1.1 * s)));
            double omega = Mth.clamp(1300.0 * (2 - hn) / (r * r), 0.02, 2.2);
            double rot = time * omega + layer * 2.399;
            float layerA = bodyA * (float) Disaster.smooth((hn - tip) / 0.05 + 0.15);
            float mix = Mth.clamp(dust[3] * (1.7f - 1.0f * (float) hn), 0f, 1f);
            float br = Mth.lerp(mix, cloudR, dust[0]), bg = Mth.lerp(mix, cloudG, dust[1]), bbl = Mth.lerp(mix, cloudB, dust[2]);
            float fireK = fire * (float) Disaster.smooth((0.95 - hn) / 0.45);
            float sootK = 0.6f * fire * (float) Disaster.smooth((hn - 0.5) / 0.4);
            double y = cy + hn * H;
            int wisps = layer % 3 == 0 ? cnt / 2 : 0;                    // 外面一圈稀一些、淡一些的絮
            int puffs = Math.max(3, cnt / 3);                            // 朝着镜头的云团
            for (int j = 0; j < cnt + wisps + puffs; j++) {
                int kind = j < cnt ? 0 : j < cnt + wisps ? 1 : 2;
                int id = layer * 131 + j;
                double h1 = h(seed, id, 1), h2 = h(seed, id, 2), h3 = h(seed, id, 3);
                double th = kind == 0 ? rot + TAU * j / cnt
                        : kind == 1 ? rot * 0.8 + TAU * (j - cnt) / wisps
                        : rot * 0.9 + TAU * (j - cnt - wisps + h1) / puffs;
                double rr = r * (kind == 0 ? 0.94 + 0.12 * h2 : kind == 1 ? 1.12 + 0.2 * h2 : 0.84 + 0.18 * h2);
                double c = Math.cos(th), sn = Math.sin(th);
                double px = cx + c * rr, py = y + (h2 - 0.5) * s * 0.3, pz = cz + sn * rr;
                funnelColor(col, hn, c * lx + sn * lz, h2, h3, br, bg, bbl, fireK, sootK, day * (1f + 0.25f * mix * loose));
                int cell = (id & 3) | ((id >> 2 & 3) << 2);
                if (kind == 2) {
                    double ss = s * (1.05 + 0.3 * h3);
                    BATCH.billboard(left, up, px, py, pz, ss, ss, h1 * TAU, cell, col[0], col[1], col[2], layerA * 0.50f);
                    continue;
                }
                double ty = th + (h1 - 0.5) * (Math.PI / 2);
                double tc = Math.cos(ty), ts = Math.sin(ty);
                double ss = s * (kind == 1 ? 1.25 : 1.0) * (0.9 + 0.25 * h3);
                // 贴片的法线 = (−tc·cosφ, sinφ, −ts·cosφ)；和视线快要垂直（侧对着镜头）时淡掉
                double pl = Math.sqrt(px * px + py * py + pz * pz);
                double facing = pl < 1e-3 ? 1 : Math.abs((-tc * cph * px + sp * py - ts * cph * pz) / pl);
                float a = layerA * (kind == 1 ? 0.34f : 0.66f) * (float) Disaster.smooth((facing - 0.08) / 0.30);
                BATCH.add(px, py, pz, -ts * ss, 0, tc * ss, tc * sp * ss, cph * ss, ts * sp * ss, cell, col[0], col[1], col[2], a);
            }
            hn += step;
        }

        // 4. 底下贴地翻滚的尘土（漏斗落地以后才有）
        float ground = (float) Disaster.smooth((reveal - 0.9) / 0.1);
        if (ground > 0.01f) {
            double r0 = Tornado.radius(z, 0.03);
            float gk = Math.min(1f, dust[3] * 1.7f);
            float gr = Mth.lerp(gk, cloudR, dust[0]), gg = Mth.lerp(gk, cloudG, dust[1]), gb = Mth.lerp(gk, cloudB, dust[2]);
            long gs = seed ^ 0x5C1A7L;
            for (int i = 0; i < 380; i++) {
                double h1 = h(gs, i, 1), h2 = h(gs, i, 2), h3 = h(gs, i, 3), h4 = h(gs, i, 4);
                double u = h1 * h1;
                double rho = r0 * (0.8 + 1.9 * u);
                double th = h2 * TAU + time * (1.1 / (0.8 + 2.6 * u));
                double y = cy + 1 + 64 * h3 * h3 * (1 - 0.6 * u);
                double s = 10 + 14 * h4;
                float m = (float) (0.6 + 0.45 * h4) * day * (float) (0.82 + 0.18 * (Math.cos(th) * lx + Math.sin(th) * lz));
                float a = 0.42f * ground * (float) (Math.pow(1 - u, 0.6) * (1 - 0.5 * h3));
                float cr = gr * m, cg = gg * m, cb = gb * m;
                if (fire > 0.01f) { float fk = fire * 0.7f * (float) (1 - u); cr = Mth.lerp(fk, cr, 1.0f); cg = Mth.lerp(fk, cg, 0.62f); cb = Mth.lerp(fk, cb, 0.18f); }
                BATCH.billboard(left, up, cx + Math.cos(th) * rho, y, cz + Math.sin(th) * rho, s, s * 0.75, h4 * TAU + time * 0.3, i & 15, cr, cg, cb, a);
            }
        }
        // 火龙卷：底下一团橙色的光（很淡的一大团）
        if (fire > 0.01f) {
            for (int i = 0; i < 5; i++)
                BATCH.billboard(left, up, cx, cy + 20 + 26 * i, cz, 110 - 11 * i, 95 - 9 * i, i * 1.3, i & 15, 1f, 0.55f, 0.16f, 0.08f * fire);
        }
    }

    /** 漏斗在高度比例 hn 处的半径：Tornado.radius，再把还在往下伸的那一截尖收细。 */
    private static double funnelRadius(double hn, double I, double tip, double w) {
        hn = Disaster.clamp01(hn);
        double rope = 0.28 + 0.72 * Disaster.smooth((hn - tip) / 0.28);        // 还在往下伸：尖上细得像根绳
        double wedge = 0.82 + 0.18 * Disaster.smooth(hn / 0.08);               // 落地以后：和风墙一样粗，只在贴地处稍微收一点
        return Tornado.radius(hn, I, w) * Mth.lerp(Disaster.smooth((0.12 - tip) / 0.12), rope, wedge);
    }

    /**
     * 漏斗上一张贴片的颜色：底色（云 + 尘土）× 随机明暗 × 向阳的一侧亮一些；火龙卷时下面大半截换成火的颜色
     * （越靠下越黄，往上变橙、变红；自己发光，不随昼夜变暗），最上面熏黑。
     */
    private static void funnelColor(float[] out, double hn, double sunDot, double h2, double h3, float br, float bg, float bb,
                                    float fireK, float sootK, float day) {
        float m = (float) (0.50 + 0.56 * h3) * (float) (0.80 + 0.20 * sunDot) * (0.82f + 0.18f * (float) hn);
        float cr = br * m * day, cg = bg * m * day, cb = bb * m * day;
        if (sootK > 0) {
            float sk = m * (0.4f + 0.6f * day);
            cr = Mth.lerp(sootK, cr, 0.13f * sk); cg = Mth.lerp(sootK, cg, 0.11f * sk); cb = Mth.lerp(sootK, cb, 0.10f * sk);
        }
        if (fireK > 0) {
            float[] f = FIRE[Math.min(3, (int) (hn * 3.3 + h2 * 1.5))];
            float fm = 0.72f + 0.40f * (float) h3;
            cr = Mth.lerp(fireK, cr, f[0] * fm); cg = Mth.lerp(fireK, cg, f[1] * fm); cb = Mth.lerp(fireK, cb, f[2] * fm);
        }
        out[0] = Math.min(1f, cr); out[1] = Math.min(1f, cg); out[2] = Math.min(1f, cb);
    }

    private static final int DEBRIS = 1800;

    /** 绕着风墙转、螺旋上升的碎屑：大多是深色的尘土碎块，少数是树叶的绿、木头的褐。far = 只画漏斗背后的那一半。 */
    private static void debris(Matrix4f pose, Vector3f left, Vector3f up, Vec3 cp, Disaster.Zone z, double time, float day, boolean far) {
        double I = z.intensity();
        double reveal = Disaster.smooth((I - 0.12) / 0.55);
        if (reveal <= 0.05) return;
        double tip = 1 - reveal;
        double base = Tornado.baseY(z), H = Tornado.height(z);
        double cx = z.x() - cp.x, cz = z.z() - cp.z, cy = base - cp.y;
        double dl = Math.max(1e-3, Math.hypot(cx, cz));
        double fx = cx / dl, fz = cz / dl;                        // 从镜头指向轴线的水平方向
        float[] dust = DisasterClient.dust(z.id());
        long seed = z.seed() ^ 0xDEB815L;
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int count = 0;
        int n = (int) (DEBRIS * Math.min(1.0, I * 1.3));
        for (int i = 0; i < n; i++) {
            double h1 = h(seed, i, 1), h2 = h(seed, i, 2), h3 = h(seed, i, 3), h4 = h(seed, i, 4);
            double rise = 13 + 34 * h2;                             // 格 / 秒
            double hn = (h1 + time * rise / H) % 1.0;
            hn = hn * hn * 0.4 + hn * 0.6;                           // 下半截多一些
            if (hn < tip) continue;
            double r = Tornado.radius(hn, I, z.tw()) * (0.55 + 0.95 * h3) + hn * 22 * h4 * z.tw();
            double th = h4 * TAU + time * Mth.clamp(1000.0 * (2 - hn) / (r * r), 0.05, 2.0) * (0.8 + 0.4 * h2);
            double ox = Math.cos(th) * r, oz = Math.sin(th) * r;
            if ((ox * fx + oz * fz > 0) != far) continue;
            float s = (float) (0.17 + 0.65 * h3 * h3), s2 = s * (float) (0.45 + 0.55 * h1);
            float cr, cg, cb;
            double pick = h(seed, i, 5);
            if (pick < 0.08) { cr = 0.28f; cg = 0.40f; cb = 0.17f; }           // 树叶
            else if (pick < 0.18) { cr = 0.33f; cg = 0.25f; cb = 0.16f; }      // 木头
            else { float k = 0.30f + 0.4f * (float) h2; cr = dust[0] * k; cg = dust[1] * k; cb = dust[2] * k; }
            cr *= day; cg *= day; cb *= day;
            float a = 0.92f * (float) Disaster.smooth((hn - tip) / 0.06);
            float px = (float) (cx + ox), py = (float) (cy + hn * H), pz = (float) (cz + oz);
            double spin = time * (3 + 5 * h2) + h1 * 6;
            float c = (float) Math.cos(spin), sn = (float) Math.sin(spin);
            float ax = (left.x() * c + up.x() * sn) * s, ay = (left.y() * c + up.y() * sn) * s, az = (left.z() * c + up.z() * sn) * s;
            float bx = (up.x() * c - left.x() * sn) * s2, by = (up.y() * c - left.y() * sn) * s2, bz = (up.z() * c - left.z() * sn) * s2;
            bb.vertex(pose, px + ax + bx, py + ay + by, pz + az + bz).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, px + ax - bx, py + ay - by, pz + az - bz).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, px - ax - bx, py - ay - by, pz - az - bz).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, px - ax + bx, py - ay + by, pz - az + bz).color(cr, cg, cb, a).endVertex();
            count++;
        }
        if (count == 0) { bb.end().release(); return; }
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferUploader.drawWithShader(bb.end());
    }

    /** 火龙卷的火星：发光的小点绕着下半截往上窜（加色）。 */
    private static void embers(Matrix4f pose, Vector3f left, Vector3f up, Vec3 cp, Disaster.Zone z, double time) {
        float fire = DisasterClient.fire(z.id());
        double I = z.intensity();
        double tip = 1 - Disaster.smooth((I - 0.12) / 0.55);
        double base = Tornado.baseY(z), H = Tornado.height(z);
        double cx = z.x() - cp.x, cz = z.z() - cp.z, cy = base - cp.y;
        long seed = z.seed() ^ 0xF17EL;
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < 700; i++) {
            double h1 = h(seed, i, 1), h2 = h(seed, i, 2), h3 = h(seed, i, 3);
            double hn = ((h1 + time * (40 + 46 * h2) / H) % 1.0) * 0.92;
            if (hn < tip) continue;
            double r = Tornado.radius(hn, I, z.tw()) * (0.5 + 0.95 * h3);
            double th = h2 * TAU + time * (1.9 - 0.8 * hn);
            float s = (float) (0.24 + 0.46 * h3);
            float a = fire * (float) (1 - hn / 0.92);
            float px = (float) (cx + Math.cos(th) * r), py = (float) (cy + hn * H), pz = (float) (cz + Math.sin(th) * r);
            float ax = left.x() * s, ay = left.y() * s, az = left.z() * s, bx = up.x() * s, by = up.y() * s, bz = up.z() * s;
            float g = 0.78f - 0.45f * (float) hn;
            bb.vertex(pose, px + ax + bx, py + ay + by, pz + az + bz).color(1f, g, 0.22f, a).endVertex();
            bb.vertex(pose, px + ax - bx, py + ay - by, pz + az - bz).color(1f, g, 0.22f, a).endVertex();
            bb.vertex(pose, px - ax - bx, py - ay - by, pz - az - bz).color(1f, g, 0.22f, a).endVertex();
            bb.vertex(pose, px - ax + bx, py - ay + by, pz - az + bz).color(1f, g, 0.22f, a).endVertex();
        }
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.defaultBlendFunc();
    }

    // ---- 暴风雪 ----

    private static void blizzard(Vector3f left, Vector3f up, Vec3 cp, Disaster.Zone z, double time, float day) {
        double I = z.intensity();
        if (I < 0.01) return;
        long seed = z.seed();
        double cx = z.x() - cp.x, cz = z.z() - cp.z, R = z.radius();
        double deckY = z.groundY() + 150 - cp.y;
        float deckA = (float) Disaster.smooth(I / 0.35);
        // 压得很低的云盖：三层平躺的云团，盖住整个范围；最下面一层（云底）最暗，边缘稀稀拉拉
        for (int layer = 0; layer < 3; layer++) {
            long ls = seed ^ (0xB11L + layer * 7919L);
            float shade = 0.44f + 0.10f * layer;
            double rr = 10;
            for (int ring = 0; rr < R * 1.02 && ring < 80; ring++) {
                double s = 20 + 12 * h(ls, ring, 0) + rr * 0.03;
                int cnt = Math.max(5, (int) Math.ceil(TAU * rr / (1.2 * s)));
                double k = rr / (R * 1.02);
                double rot = time * 0.012 * (layer == 1 ? -0.7 : 1) + ring * 2.399;
                float ringA = (float) (0.84 * deckA * (1 - Disaster.smooth((k - 0.7) / 0.3)));
                for (int j = 0; j < cnt; j++) {
                    int id = ring * 97 + j;
                    double h1 = h(ls, id, 1), h2 = h(ls, id, 2), h3 = h(ls, id, 3);
                    if (h3 < (k - 0.7) * 2.0) continue;
                    double th = rot + TAU * j / cnt + (h1 - 0.5) * 0.4;
                    double r = rr * (0.94 + 0.12 * h2);
                    double c = Math.cos(th), sn = Math.sin(th);
                    double yaw = h1 * TAU;
                    float m = (float) (shade + 0.22 * h2) * day + 0.03f;
                    BATCH.add(cx + c * r, deckY + layer * 14 + (h1 - 0.5) * 12 + 26 * k * k, cz + sn * r,
                            Math.cos(yaw) * s * 1.2, 0, Math.sin(yaw) * s * 1.2, -Math.sin(yaw) * s, (h3 - 0.5) * 0.4 * s, Math.cos(yaw) * s,
                            (id & 3) | ((id >> 2 & 3) << 2), m, m * 1.02f, m * 1.07f, ringA);
                }
                rr += s * 0.72;
            }
        }
        // 云盖下面的雪幕：一大团朝着镜头的白色云团（外面看是一堵从云底垂到地面的白墙；离镜头近的淡掉，换成镜头自己的雾和雪片）
        long hs = seed ^ 0x51A0L;
        int n = (int) (900 * Math.min(1.0, I * 1.5));
        for (int i = 0; i < n; i++) {
            double h1 = h(hs, i, 1), h2 = h(hs, i, 2), h3 = h(hs, i, 3), h4 = h(hs, i, 4);
            double u = Math.sqrt(h1);
            double rho = R * 0.9 * u;
            double th = h2 * TAU + time * 0.01;
            double y = z.groundY() - cp.y - 4 + 150 * h3;
            double x = cx + Math.cos(th) * rho, zz = cz + Math.sin(th) * rho;
            double dist = Math.sqrt(x * x + y * y + zz * zz);
            double s = 34 + 30 * h4;
            float m = (float) (0.84 + 0.12 * h4) * day + 0.02f;
            float a = (float) (0.44 * I * (1 - 0.5 * Disaster.smooth((u - 0.75) / 0.25))) * near(dist, 50, 130);
            BATCH.billboard(left, up, x, y, zz, s, s, h4 * TAU, i & 15, m, m * 1.01f, m * 1.04f, a);
        }
    }

    // ---- 大雾 ----

    private static final RiftEffects.View[] RV = new RiftEffects.View[Rift.MAX_BUBBLES];
    private static int rvN;
    /** 长尾的柔光（亮度预乘在灰度里、alpha 恒为 1，见 NailGlowRenderer）：碎片透出来的光、星星、鬼打墙的天钉影子。 */
    private static final ResourceLocation GLOW = CelestiaNailMod.id("textures/fx/crystal_glow.png");

    private static void rift(ClientLevel level, Vector3f left, Vector3f up, Vec3 cp, Disaster.Zone z, double time, float day) {
        double I = z.intensity();
        rvN = I < 0.01 ? 0 : RiftEffects.bubbles(level, z, RV);
        if (I < 0.01) return;
        long seed = z.seed() ^ 0xF06L;
        double cx = z.x() - cp.x, cz = z.z() - cp.z, R = z.radius();
        double eye = Rift.eyeRadius(z);
        double top = 62 * (0.4 + 0.6 * I);
        // 夜里也留一点亮度：月光下的雾海是一片发蓝的灰白
        float lum = 0.20f + 0.80f * day;
        // 贴地的一片雾海：中间高、边上低，慢慢地涌动；悬浮的天钉从上面露出来。
        // 风眼（天钉周围时间飞转的那一圈）是雾海中间的一个洞；时间碎片那里的雾团染成碎片里那个时刻的雾色
        // （远看雾海里一块块深蓝 / 橙红 / 暗灰，像雾里透出另一个时间；比画实心的泡壁自然——那样像雾海上顶着一个个灰球）
        double real = RiftEffects.realTime(level), secs = level.getGameTime() / 20.0;
        float[][] bc = new float[rvN][3];
        for (int b = 0; b < rvN; b++) {
            bubbleColor(RV[b].b(), real, secs, bc[b]);
            float fl = stormFlash(RV[b].b(), secs);
            for (int c = 0; c < 3; c++) bc[b][c] = Mth.lerp(fl, bc[b][c], 0.92f);
        }
        int n = (int) (1400 * Math.min(1.0, I * 1.5));
        for (int i = 0; i < n; i++) {
            double h1 = h(seed, i, 1), h2 = h(seed, i, 2), h3 = h(seed, i, 3), h4 = h(seed, i, 4);
            double u = Math.sqrt(h1);
            double rho = eye * 0.8 + (R * 0.9 - eye * 0.8) * u;
            double un = rho / (R * 0.9);
            double th = h2 * TAU + time * 0.006 * (h4 - 0.3);
            double hh = top * (1 - 0.55 * un * un);
            double y = z.groundY() - cp.y - 8 + (hh + 8) * (0.15 + 0.85 * h3) + 3 * Math.sin(time * 0.1 + h4 * 9);
            double x = cx + Math.cos(th) * rho, zz = cz + Math.sin(th) * rho;
            double dist = Math.sqrt(x * x + y * y + zz * zz);
            double s = 28 + 26 * h4;
            float m = (float) (0.72 + 0.14 * h4) * lum + 0.02f;
            float a = (float) (0.50 * I * (1 - 0.6 * Disaster.smooth((un - 0.72) / 0.28))) * near(dist, 35, 100);
            a *= (float) Disaster.smooth((rho - eye * 0.8) / (eye * 0.6));
            float cr = m * (0.92f + 0.08f * day), cg = m, cb = m * (1.12f - 0.07f * day);
            for (int b = 0; b < rvN && a > 0.004f; b++) {
                RiftEffects.View v = RV[b];
                // 泡上方整根柱子里的雾团都染色（越往上越淡）：雾海的顶面比泡高，只染泡里的雾团的话从上面看不出来
                double bx = v.b().x() - cp.x - x, bz = v.b().z() - cp.z - zz, above = y - (v.cy() - cp.y) - v.b().radius();
                float k = (float) (1 - Disaster.smooth((Math.sqrt(bx * bx + bz * bz) - v.b().radius() * 0.9) / (s * 0.8)))
                        * (float) (1 - 0.45 * Disaster.smooth(above / 45)) * (float) Disaster.smooth(v.b().fade() / 0.5);
                if (k <= 0.004f) continue;
                float mm = 0.9f + 0.2f * (float) h4;
                cr = Mth.lerp(k, cr, bc[b][0] * mm); cg = Mth.lerp(k, cg, bc[b][1] * mm); cb = Mth.lerp(k, cb, bc[b][2] * mm);
            }
            BATCH.billboard(left, up, x, y, zz, s, s * 0.7, h4 * TAU + time * 0.01, i & 15, cr, cg, cb, a);
        }
    }

    /** 碎片里那个时刻的雾色（写进 out），返回那个时刻的昼夜亮度。 */
    private static float bubbleColor(Rift.Bubble b, double real, double secs, float[] out) {
        double tb = Rift.time(b, real, secs);
        float rain = Rift.rain(b);
        float d = DisasterClient.daylightAt(tb, rain, rain);
        DisasterClient.riftFog(d, out);
        switch (b.type()) {
            case Rift.DUSK -> { out[0] *= 1.30f; out[1] *= 0.84f; out[2] *= 0.62f; }
            case Rift.STORM -> { out[0] *= 0.80f; out[1] *= 0.82f; out[2] *= 0.86f; }
            default -> { if (d > 0.6f) { out[0] *= 1.08f; out[1] *= 1.03f; out[2] *= 0.92f; } }
        }
        return d;
    }

    /** 雷雨泡此刻打闪的亮度（0–1）：打闪的那半秒里很快地暗下去。 */
    private static float stormFlash(Rift.Bubble b, double secs) {
        long k = Rift.strike(b, secs);
        if (k == Long.MIN_VALUE) return 0f;
        float q = (float) (secs * 2 - k);
        return (1 - q) * (1 - q);
    }

    /**
     * 碎片的泡（BATCH 画完雾海之后）：远的先画。从外面看只画朝着镜头的那半边球面，颜色是泡里那个时刻的雾色，边缘（侧着看的地方）更浓，
     * 所以是一个看得出轮廓的半透明泡；从泡里往外看画整个内壁，颜色是外面那个时刻的雾色——像隔着一层膜看另一个时间。
     * 然后是加色的光：比外面亮的泡透出一团光（雾里老远就看得见），黑夜的泡里飘着星星，雷雨的泡打闪时一亮；最后是鬼打墙的天钉影子。
     */
    private static void riftOverlay(ClientLevel level, Matrix4f pose, Vec3 cp, Disaster.Zone z, double time, float pt,
                                    float hazeStart, float hazeEnd, float hazeMax, float inFog) {
        ShaderInstance sh = DisasterClient.stormShader;
        double real = RiftEffects.realTime(level);
        float realRain = RiftEffects.realRain();
        double secs = (level.getGameTime() + (double) pt) / 20.0;
        float dayOut = DisasterClient.daylightAt(real, realRain, realRain);
        float[] outCol = new float[3], col = new float[3];
        DisasterClient.riftFog(dayOut, outCol);
        // 远的先画
        Integer[] order = new Integer[rvN];
        double[] dist = new double[rvN];
        for (int i = 0; i < rvN; i++) {
            order[i] = i;
            RiftEffects.View v = RV[i];
            dist[i] = Math.sqrt(sq(v.b().x() - cp.x) + sq(v.cy() - cp.y) + sq(v.b().z() - cp.z));
        }
        Arrays.sort(order, (p, q) -> Double.compare(dist[q], dist[p]));
        if (sh != null && rvN > 0) {
            BufferBuilder bb = Tesselator.getInstance().getBuilder();
            bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            int quads = 0;
            for (int oi : order) {
                RiftEffects.View v = RV[oi];
                Rift.Bubble b = v.b();
                if (dist[oi] - b.radius() > 300) continue;
                boolean inside = dist[oi] < b.radius();
                float dB = bubbleColor(b, real, secs, col);
                float fl = stormFlash(b, secs);
                float fade = (float) Disaster.smooth(b.fade() / 0.5);
                // 泡壁只在走到附近（泡边 25 格内清楚，95 格外没了）才看得见；远处只靠透出来的光（不然雾海上顶着一个个实心的灰球）
                fade *= (float) (1 - Disaster.smooth((dist[oi] - b.radius() - 25) / 70));
                float cr, cg, cb, a0;
                if (inside) { cr = outCol[0]; cg = outCol[1]; cb = outCol[2]; a0 = 0.42f; }
                else {
                    cr = Mth.lerp(fl, col[0], 0.92f); cg = Mth.lerp(fl, col[1], 0.95f); cb = Mth.lerp(fl, col[2], 1.0f);
                    a0 = dB < 0.5f ? 0.80f : 0.42f;      // 黑夜 / 雷雨的泡要够暗才看得出"那是一块夜"（0.52 时在白雾里只是淡淡的灰蓝）
                }
                quads += dome(bb, pose, b.x() - cp.x, v.cy() - cp.y, b.z() - cp.z, b.radius(), inside, cr, cg, cb, a0 * fade);
            }
            if (quads == 0) bb.end().release();
            else {
                RenderSystem.setShaderTexture(0, DisasterClient.NOISE);
                RenderSystem.setShader(() -> sh);
                sh.safeGetUniform("Scroll").set((float) (time * 0.021), (float) (time * 0.013), (float) (-time * 0.017), (float) (time * 0.019));
                sh.safeGetUniform("HazeColor").set(DisasterClient.fogColor[0], DisasterClient.fogColor[1], DisasterClient.fogColor[2], hazeMax * 0.6f);
                sh.safeGetUniform("HazeRange").set(hazeStart, hazeEnd);
                sh.safeGetUniform("Soft").set(-0.35f, 1.05f);
                sh.safeGetUniform("Glow").set(0f);
                BufferUploader.drawWithShader(bb.end());
            }
        }
        ghostShape(pose, time);
        // 加色的光。先画星星（要被地形挡住），再画大团的光和天钉影子（不按深度裁：雾里散开的光本来就不管前面有没有挡着，
        // 按深度裁的话几十格大的光片插进地面，会切出一道横的硬边）
        BufferBuilder gb = Tesselator.getInstance().getBuilder();
        gb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int stars = 0;
        for (int i = 0; i < rvN; i++) {
            RiftEffects.View v = RV[i];
            Rift.Bubble b = v.b();
            float dB = bubbleColor(b, real, secs, col);
            double d = dist[i];
            // 黑夜的泡里飘着星星（近了才看得见）
            if (dB >= 0.4f || d >= b.radius() + 60) continue;
            float fade = (float) Disaster.smooth(b.fade() / 0.5);
            float sk = fade * (float) (1 - Disaster.smooth((d - b.radius()) / 60)) * (0.4f - dB) / 0.3f;
            double gx = b.x() - cp.x, gz = b.z() - cp.z;
            for (int j = 0; j < 46; j++) {
                double h1 = h(b.key(), j, 21), h2 = h(b.key(), j, 22), h3 = h(b.key(), j, 23), h4 = h(b.key(), j, 24);
                double el = 0.12 + 1.35 * h2, az = h1 * TAU, rr = b.radius() * (0.35 + 0.55 * Math.sqrt(h3));
                double sx = gx + Math.cos(el) * Math.cos(az) * rr, sy = v.cy() - cp.y + Math.sin(el) * rr, sz = gz + Math.cos(el) * Math.sin(az) * rr;
                float tw = (float) (0.55 + 0.45 * Math.sin(time * (1.3 + 2.2 * h4) + h4 * 40));
                float br = sk * tw * (0.5f + 0.5f * (float) h4);
                stars += glowQuad(gb, pose, sx, sy, sz, 0.25 + 0.35 * h4, 0.80f * br, 0.86f * br, 1.0f * br);
            }
        }
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.setShaderTexture(0, GLOW);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        if (stars == 0) gb.end().release(); else BufferUploader.drawWithShader(gb.end());
        gb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int glows = 0;
        float fogFar = DisasterClient.fogFar;
        for (int i = 0; i < rvN; i++) {
            RiftEffects.View v = RV[i];
            Rift.Bubble b = v.b();
            float dB = bubbleColor(b, real, secs, col);
            float fade = (float) Disaster.smooth(b.fade() / 0.5);
            double d = dist[i];
            // 雾里老远就看得见一团光（大约 5 倍能见度），雾外几百格都看得见
            float att = (float) (1 - Disaster.smooth((d - b.radius()) / Mth.lerp(inFog, 650f, fogFar * 5f + 30f)));
            att *= (float) Disaster.smooth((d - b.radius() * 0.8) / (b.radius() * 0.5));      // 站在泡里就不画它自己的光（满屏发白）
            if (att <= 0.003f) continue;
            double gx = b.x() - cp.x, gy = v.cy() + b.radius() * 0.5 - cp.y, gz = b.z() - cp.z;
            float glowK = Math.max(0f, (dB - dayOut) * 1.5f - 0.1f) + (b.type() == Rift.DUSK ? 0.45f : 0f);
            float fl = stormFlash(b, secs);
            if (glowK > 0.01f) {
                float k = glowK * fade * att;
                glows += glowQuad(gb, pose, gx, gy, gz, b.radius() * 1.1, col[0] * 0.30f * k, col[1] * 0.30f * k, col[2] * 0.30f * k);
                glows += glowQuad(gb, pose, gx, gy, gz, b.radius() * 2.3, col[0] * 0.16f * k, col[1] * 0.16f * k, col[2] * 0.16f * k);
            }
            if (fl > 0.01f) glows += glowQuad(gb, pose, gx, gy, gz, b.radius() * 1.7, 0.55f * fl * att, 0.60f * fl * att, 0.75f * fl * att);
        }
        // 鬼打墙：前方雾里浮现的天钉影子——晶体的几处蓝光（尖端、腰部晶带、冠口）和一道淡淡的竖光，越靠近边界越清楚。
        // 深色的剪影在加色之前画（ghostShape）
        double[] dir = new double[2];
        float g = RiftEffects.ghost(dir);
        if (g > 0.01f) {
            double gx = dir[0] * GHOST_D, gz = dir[1] * GHOST_D, bob = Math.sin(time * 0.8) * 0.5;
            float br = g * (0.8f + 0.2f * (float) Math.sin(time * 2.1));
            glows += axisQuad(gb, pose, gx, GHOST_Y + 15 + bob, gz, 1.2, 16, 0.05f * br, 0.24f * br, 0.5f * br);       // 柱身一道淡光
            glows += glowQuad(gb, pose, gx, GHOST_Y + 2.5 + bob, gz, 3.0, 0.12f * br, 0.55f * br, 1.0f * br);          // 尖端晶体
            glows += glowQuad(gb, pose, gx, GHOST_Y + 2.5 + bob, gz, 8.0, 0.04f * br, 0.18f * br, 0.36f * br);
            glows += axisQuad(gb, pose, gx, GHOST_Y + 15 + bob, gz, 3.4, 2.6, 0.12f * br, 0.55f * br, 1.0f * br);      // 腰部晶带
            glows += glowQuad(gb, pose, gx, GHOST_Y + 28.5 + bob, gz, 4.2, 0.12f * br, 0.55f * br, 1.0f * br);         // 冠口
            glows += glowQuad(gb, pose, gx, GHOST_Y + 20 + bob, gz, 22, 0.03f * br, 0.12f * br, 0.26f * br);           // 一大团淡蓝
        }
        if (glows == 0) gb.end().release();
        else {
            RenderSystem.disableDepthTest();
            BufferUploader.drawWithShader(gb.end());
            RenderSystem.enableDepthTest();
        }
        RenderSystem.defaultBlendFunc();
    }

    /** 鬼打墙的天钉影子在前方多远、底（尖端）比镜头高多少。 */
    private static final double GHOST_D = 36, GHOST_Y = 1;

    /**
     * 天钉影子的剪影：一根上粗下尖的长钉（底下尖端、上面冠口张开），颜色是压暗的雾色、半透明，像雾里远远的一个黑影。
     * 只按轮廓画两块竖着的梯形（柱身、冠口），朝着镜头。
     */
    private static void ghostShape(Matrix4f pose, double time) {
        double[] dir = new double[2];
        float g = RiftEffects.ghost(dir);
        if (g <= 0.01f) return;
        double gx = dir[0] * GHOST_D, gz = dir[1] * GHOST_D, bob = Math.sin(time * 0.8) * 0.5;
        double l = Math.hypot(gx, gz);
        double sx = -gz / l, sz = gx / l;          // 横向（垂直于视线的水平方向）
        float[] f = DisasterClient.fogColor;
        float r = f[0] * 0.42f, gg = f[1] * 0.45f, b = f[2] * 0.52f, a = 0.55f * g;
        // 柱身：尖端 0.4 → 冠下 3.6 宽；冠口：3.6 → 7.5 → 6 宽
        double[][] rows = {{0, 0.2}, {4, 1.3}, {24, 3.6}, {27.5, 7.5}, {30.5, 6.0}};
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i + 1 < rows.length; i++) {
            double y0 = GHOST_Y + bob + rows[i][0], w0 = rows[i][1], y1 = GHOST_Y + bob + rows[i + 1][0], w1 = rows[i + 1][1];
            bb.vertex(pose, (float) (gx - sx * w0), (float) y0, (float) (gz - sz * w0)).color(r, gg, b, a).endVertex();
            bb.vertex(pose, (float) (gx + sx * w0), (float) y0, (float) (gz + sz * w0)).color(r, gg, b, a).endVertex();
            bb.vertex(pose, (float) (gx + sx * w1), (float) y1, (float) (gz + sz * w1)).color(r, gg, b, a).endVertex();
            bb.vertex(pose, (float) (gx - sx * w1), (float) y1, (float) (gz - sz * w1)).color(r, gg, b, a).endVertex();
        }
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableDepthTest();
    }

    private static double sq(double v) {
        return v * v;
    }

    /**
     * 一个泡的球面（镜头相对坐标的球心 c、半径 r）：从球心往下一点（埋进地里的部分被地形挡住）到顶。
     * 从外面看只画朝着镜头的那半边；顶点的透明度按"侧着看的程度"加浓（轮廓清楚，中间透）。返回画了几个四边形。
     */
    private static int dome(BufferBuilder bb, Matrix4f pose, double cx, double cy, double cz, double r, boolean inside,
                            float cr, float cg, float cb, float a0) {
        if (a0 <= 0.004f) return 0;
        final int NS = 36, NR = 13;
        final double E0 = -0.30;
        int quads = 0;
        double[] vx = new double[4], vy = new double[4], vz = new double[4], vu = new double[4], vv = new double[4];
        float[] va = new float[4], vb = new float[4];
        for (int j = 0; j < NR; j++) {
            double ea = E0 + (Math.PI / 2 - E0) * j / NR, eb = E0 + (Math.PI / 2 - E0) * (j + 1) / NR;
            for (int i = 0; i < NS; i++) {
                double ta = TAU * i / NS, tb = TAU * (i + 1) / NS;
                // 四边形中心的法线：从外面看只要朝着镜头的
                double em = (ea + eb) / 2, tm = (ta + tb) / 2;
                double mx = Math.cos(em) * Math.cos(tm), my = Math.sin(em), mz = Math.cos(em) * Math.sin(tm);
                double px = cx + mx * r, py = cy + my * r, pz = cz + mz * r;
                if (!inside && mx * px + my * py + mz * pz > 0) continue;
                double[][] cs = {{ea, ta}, {ea, tb}, {eb, tb}, {eb, ta}};
                for (int k = 0; k < 4; k++) {
                    double e = cs[k][0], t = cs[k][1];
                    double nx = Math.cos(e) * Math.cos(t), ny = Math.sin(e), nz = Math.cos(e) * Math.sin(t);
                    vx[k] = cx + nx * r; vy[k] = cy + ny * r; vz[k] = cz + nz * r;
                    double l = Math.sqrt(vx[k] * vx[k] + vy[k] * vy[k] + vz[k] * vz[k]);
                    double facing = l < 1e-3 ? 0 : Math.abs((nx * vx[k] + ny * vy[k] + nz * vz[k]) / l);
                    double fres = 1 - facing;
                    va[k] = a0 * (float) (inside ? 0.55 + 0.45 * fres : 0.50 + 0.50 * Math.pow(fres, 1.5));
                    vb[k] = (float) (1 + 0.22 * fres);       // 轮廓稍微亮一点：像一层膜
                    vu[k] = t / TAU * 5; vv[k] = (e - E0) / (Math.PI / 2 - E0) * 1.6;
                }
                for (int k = 0; k < 4; k++)
                    bb.vertex(pose, (float) vx[k], (float) vy[k], (float) vz[k]).uv((float) vu[k], (float) vv[k])
                            .color(Math.min(1f, cr * vb[k]), Math.min(1f, cg * vb[k]), Math.min(1f, cb * vb[k]), Math.min(1f, va[k])).endVertex();
                quads++;
            }
        }
        return quads;
    }

    /** 朝着镜头的一团柔光（加色，亮度在 rgb 里，alpha 恒为 1）。 */
    private static int glowQuad(BufferBuilder bb, Matrix4f pose, double x, double y, double z, double size, float r, float g, float b) {
        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vector3f left = cam.getLeftVector(), up = cam.getUpVector();
        float ax = left.x() * (float) size, ay = left.y() * (float) size, az = left.z() * (float) size;
        float bx = up.x() * (float) size, by = up.y() * (float) size, bz = up.z() * (float) size;
        quad(bb, pose, x, y, z, ax, ay, az, bx, by, bz, r, g, b);
        return 1;
    }

    /** 竖轴对齐的柔光（横向朝着镜头、竖向是世界的竖直方向）。 */
    private static int axisQuad(BufferBuilder bb, Matrix4f pose, double x, double y, double z, double sx, double sy, float r, float g, float b) {
        double l = Math.sqrt(x * x + y * y + z * z);
        if (l < 1e-3) return 0;
        double vx = x / l, vy = y / l, vz = z / l;
        double ux = -vx * vy, uy = 1 - vy * vy, uz = -vz * vy, ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul < 1e-3) return 0;
        ux /= ul; uy /= ul; uz /= ul;
        double sxv = uy * vz - uz * vy, syv = uz * vx - ux * vz, szv = ux * vy - uy * vx;
        quad(bb, pose, x, y, z, (float) (sxv * sx), (float) (syv * sx), (float) (szv * sx), (float) (ux * sy), (float) (uy * sy), (float) (uz * sy), r, g, b);
        return 1;
    }

    private static void quad(BufferBuilder bb, Matrix4f pose, double x, double y, double z, float ax, float ay, float az, float bx, float by, float bz,
                             float r, float g, float b) {
        float cx = (float) x, cy = (float) y, cz = (float) z;
        r = Math.min(1f, r); g = Math.min(1f, g); b = Math.min(1f, b);
        bb.vertex(pose, cx + ax + bx, cy + ay + by, cz + az + bz).uv(0, 0).color(r, g, b, 1f).endVertex();
        bb.vertex(pose, cx + ax - bx, cy + ay - by, cz + az - bz).uv(0, 1).color(r, g, b, 1f).endVertex();
        bb.vertex(pose, cx - ax - bx, cy - ay - by, cz - az - bz).uv(1, 1).color(r, g, b, 1f).endVertex();
        bb.vertex(pose, cx - ax + bx, cy - ay + by, cz - az + bz).uv(1, 0).color(r, g, b, 1f).endVertex();
    }
}

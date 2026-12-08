package dev.celestianail.client;

import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * 闪光照明：高空星芒、下落的等离子光、命中的火球会照亮露天的地面（夜里尤其明显）。
 * 做法：替换主世界的光照效果，在游戏每次算光照颜色表时，把闪光的亮度按天空光等级加上去——
 * 露天的地方（天空光 15）加满，屋檐下逐级减弱，洞里（天空光 0）不受影响。
 */
public final class ClientFlashLight {
    private ClientFlashLight() { }

    private static long cacheTick = Long.MIN_VALUE;
    private static float cachePt = -1;
    private static float cr, cg, cb, ci;
    /** 地下爆炸的闪光：不按天空光等级（空腔、矿道里天空光是 0），镜头离爆心近就整片照亮。 */
    private static float ur, ug, ub;

    /** 当前的照明（颜色已乘强度），同一帧内缓存。 */
    private static void compute(float pt) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) { ci = 0; return; }
        if (level.getGameTime() == cacheTick && pt == cachePt) return;
        cacheTick = level.getGameTime(); cachePt = pt;
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        double r = 0, g = 0, b = 0, u = 0, uglow = 0;
        for (ClientStrikes.Strike s : ClientStrikes.active()) {
            double t = s.seconds(pt);
            if (t < 0 || t > StrikeTimeline.COUNTDOWN) continue;
            double dh = Math.hypot(s.target().x - cam.x, s.target().z - cam.z);
            double fall = 1.0 / (1.0 + Math.pow(dh / 1500.0, 2));
            double star = (0.22 + 0.25 * StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 7.0))) * StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 0.3));
            // 8 s 天钉冲出光团：星芒的光收掉，换成尖端等离子光（按速度渐渐变亮，越接近地面越亮）
            star *= 1 - StrikeTimeline.smooth(StrikeTimeline.clamp01((t - StrikeTimeline.BREAKOUT_TIME) / 0.8));
            double alt = StrikeTimeline.altitude(t);
            double plasma = (0.2 + 0.7 / (1 + Math.pow(alt / 220.0, 2))) * StrikeTimeline.plasma(t);
            double i1 = star * fall, i2 = plasma * fall;
            r += i1 * 0.80 + i2 * 1.00;
            g += i1 * 0.90 + i2 * 0.88;
            b += i1 * 1.00 + i2 * 0.78;
        }
        for (ClientImpactFx.Impact im : ClientImpactFx.active()) {
            double t = im.seconds(pt);
            if (t < 0 || t > 20) continue;
            if (im.burst()) {
                if (!im.burstVisible()) continue;
                double near = 1 - StrikeTimeline.clamp01((im.dist - StrikeTimeline.CAVE_RX) / (StrikeTimeline.CAVE_RX * 2.2));
                u += 1.4 * Math.exp(-t / 0.3) * near;
                uglow += 0.35 * Math.exp(-t / 2.5) * near;               // 空腔里烧红的内壁和余火
                continue;
            }
            double kind = im.entry() ? 0.45 : 1.0;
            double fall = 1.0 / (1.0 + Math.pow(im.dist / 600.0, 2));
            double flash = 1.6 * Math.exp(-t / 0.35) * kind;
            double glow = 0.32 * Math.exp(-t / 4.0) * kind;               // 火球和烟尘里的余火
            r += (flash * 1.0 + glow * 1.0) * fall;
            g += (flash * 0.93 + glow * 0.55) * fall;
            b += (flash * 0.82 + glow * 0.28) * fall;
        }
        if (DescentFx.active()) {
            float[] d = DescentFx.light(level, pt);
            r += d[0]; g += d[1]; b += d[2];
        }
        if (!ClientStrike73.active().isEmpty()) {
            float[] s73 = ClientStrike73.light(pt);
            r += s73[0]; g += s73[1]; b += s73[2];
        }
        ur = (float) (u * 1.0 + uglow * 1.0); ug = (float) (u * 0.93 + uglow * 0.5); ub = (float) (u * 0.82 + uglow * 0.25);
        cr = (float) r; cg = (float) g; cb = (float) b; ci = (float) Math.max(Math.max(r, Math.max(g, b)), ur);
    }

    static void apply(float pt, int skyLevel, Vector3f colors) {
        if (ClientStrikes.active().isEmpty() && ClientImpactFx.active().isEmpty() && !DescentFx.active() && ClientStrike73.active().isEmpty()) return;
        compute(pt);
        if (ci < 0.003f) return;
        float k = skyLevel / 15f;
        k = k * k;
        colors.x = Math.min(1f, colors.x + cr * k + ur);
        colors.y = Math.min(1f, colors.y + cg * k + ug);
        colors.z = Math.min(1f, colors.z + cb * k + ub);
    }

    // ---- 天钉晶体的蓝光 ----
    // 天钉沿轴线放了 15 级光源方块（见 CelestiaNailEntity），但原版的方块光是火把那种暖白色，照在地上和蓝色晶体对不上。
    // 光照颜色表只按"方块光等级 × 天空光等级"查，分不出光是谁发的，所以按镜头离最近一根天钉的距离，
    // 把方块光整体换成蓝色调：48 格内全换，128 格外恢复原版。代价是天钉附近玩家自己放的火把也会偏蓝。

    private static long nailTick = Long.MIN_VALUE;
    private static float nailNear;

    /** 镜头离最近一根天钉有多近（1 = 48 格内，0 = 128 格外），每 tick 算一次。 */
    private static float nailProximity(ClientLevel level) {
        long now = level.getGameTime();
        if (now == nailTick) return nailNear;
        nailTick = now;
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        float best = 0;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof CelestiaNailEntity n)) continue;
            double y0 = n.getY(), y1 = y0 + 36;                       // 尖端到冠顶
            double dy = cam.y < y0 ? y0 - cam.y : cam.y > y1 ? cam.y - y1 : 0;
            double dx = cam.x - n.getX(), dz = cam.z - n.getZ();
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            best = Math.max(best, (float) (1 - StrikeTimeline.smooth(StrikeTimeline.clamp01((d - 48) / 80))));
        }
        nailNear = best;
        return best;
    }

    /**
     * 把这一格方块光的原版暖白色换成晶体的蓝光。原版：亮度 f =（等级亮度 × 闪烁系数），颜色 (f, f·(…), f·(…))，
     * 再和天空光相加后整体乘 0.96。这里减掉原版那份、加上蓝色那份：靠近光源是淡蓝白（#9ECCFF），越远越接近晶体的蓝。
     * 蓝色通道封顶 1，避免蓝色先饱和、绿色继续涨，看起来变成青色。
     */
    static void tintBlockLight(ClientLevel level, float blockFactor, int blockLevel, Vector3f colors) {
        if (blockLevel <= 0) return;
        float p = nailProximity(level);
        if (p <= 0.001f) return;
        float f = LightTexture.getBrightness(level.dimensionType(), blockLevel) * blockFactor;
        float vg = f * ((f * 0.6f + 0.4f) * 0.6f + 0.4f);
        float vb = f * (f * f * 0.6f + 0.4f);
        float s = Math.min(1f, f);
        float k = s * s;
        float tr = s * (0.30f + 0.32f * k), tg = s * (0.58f + 0.22f * k), tb = s;
        float w = 0.96f * p;
        colors.x += (tr - f) * w;
        colors.y += (tg - vg) * w;
        colors.z += (tb - vb) * w;
    }

    /**
     * 云层高度：原版 192。天钉放大后（NailScale）悬浮时冠顶在原地面以上约 141 格，平原上到 y≈220，会穿过原版云层；
     * 抬到 260，常见地形（地面 y ≤ 115）上悬浮的天钉都在云下。十字光柱更高，照样穿过云层。
     */
    public static final float CLOUD_HEIGHT = 260f;

    /** 主世界光照效果：和原版一样，只多了闪光照明、天钉附近的蓝色方块光，云层抬高。 */
    public static final class OverworldWithFlash extends DimensionSpecialEffects.OverworldEffects {
        @Override
        public float getCloudHeight() {
            return CLOUD_HEIGHT + DisasterClient.cloudLift(Minecraft.getInstance().getFrameTime());     // 龙卷风附近的云抬到它的云盖上面
        }

        /** Forge 传进来的 blockLightRedFlicker 实际是原版的"闪烁 + 1.5"，pixelX 是方块光等级，pixelY 是天空光等级。 */
        @Override
        public void adjustLightmapColors(ClientLevel level, float partialTicks, float skyDarken, float blockLightRedFlicker,
                                         float skyLight, int pixelX, int pixelY, Vector3f colors) {
            super.adjustLightmapColors(level, partialTicks, skyDarken, blockLightRedFlicker, skyLight, pixelX, pixelY, colors);
            tintBlockLight(level, blockLightRedFlicker, pixelX, colors);
            DisasterClient.gloom(partialTicks, pixelX, pixelY, colors);     // 极端天气里露天的地方暗一些
            apply(partialTicks, pixelY, colors);
        }
    }
}

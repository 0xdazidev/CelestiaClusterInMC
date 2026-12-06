package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailSounds;
import dev.celestianail.client.render.SanctifiedZoneRenderer;
import dev.celestianail.disaster.Disaster;
import dev.celestianail.disaster.Rift;
import dev.celestianail.network.RiftSlipPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Arrays;

/**
 * 时空错乱（大雾灾变）在客户端的表现，规则见 {@link Rift}（2026-11-15 重做：每种错乱都看得见在哪、走进去才发生）。
 * <ul>
 *   <li><b>时间碎片</b>：镜头在哪个碎片里（或天钉周围的风眼里），就把客户端的时刻和天气换成那里的。跨过碎片边界的 5 格之内平滑过去，
 *       所以走进一个"黑夜"的泡，几步之内太阳就划到地平线下、天黑下来、星星出来；走出来又亮回去。
 *       泡里的雾薄一些（看得见那个时刻的天），颜色也跟着变（DisasterClient 读 {@link #clear()} / {@link #tint}）；</li>
 *   <li><b>雷雨泡</b>按 {@link Rift#strike} 打闪：雾一下子白亮、劈下一道只在客户端的闪电（不伤人、不点火）、接着是雷声；</li>
 *   <li><b>鬼打墙</b>：背对天钉走近浓雾的边界时，前方雾里慢慢浮现出天钉的影子（{@link #ghost}，StormRenderer 画），像是天钉跑到了前面；
 *       跨过边界那一下（服务器发 RiftSlipPacket.WRAP）视野一抽、雾白一下，人已经在对面，眼前那道影子慢慢淡掉。</li>
 * </ul>
 * 只改这个玩家自己看到、听到的东西，不动服务器上的时间和天气（别的地方照常过日子）。所有量都由（天钉, 时间）决定，同在雾里的人看到的一样。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class RiftEffects {
    private RiftEffects() { }

    // ---- 画面的脉冲：视野抽一下、雾白一下（鬼打墙）、闪电 ----

    private static int fovPulse, fogPulseTicks, flashTicks;
    private static float flashPower;
    private static final int FOV_TICKS = 14, FOG_TICKS = 44;

    /** 鬼打墙那一下雾有多浓、多白（0–1）。 */
    public static float fogPulse(float pt) {
        if (fogPulseTicks <= 0) return 0f;
        float t = (FOG_TICKS - fogPulseTicks + pt) / FOG_TICKS;          // 0 → 1
        return t < 0.12f ? t / 0.12f : (float) Math.pow(1 - (t - 0.12f) / 0.88f, 1.6);
    }

    /** 闪电把雾照白的程度 0–1。 */
    public static float flash(float pt) {
        return flashTicks <= 0 ? 0f : Mth.clamp((flashTicks - pt) / 5f, 0f, 1f) * flashPower;
    }

    @SubscribeEvent
    public static void onFov(ViewportEvent.ComputeFov event) {
        if (fovPulse <= 0) return;
        double t = (FOV_TICKS - fovPulse + event.getPartialTick()) / FOV_TICKS;
        // 先猛地收窄，再弹回来一点过头，然后回到原样
        double k = -0.20 * Math.exp(-t * 5) * Math.cos(t * 9);
        event.setFOV(event.getFOV() * (1 + k));
    }

    // ---- 碎片 ----

    /** 一个碎片在客户端：再加上球心的高度（泡中心处的地面往下 0.2 倍半径，所以泡的下沿正好贴着地面）。 */
    public record View(Rift.Bubble b, double cy) { }

    /** 某个大雾灾变此刻的碎片（地面高度客户端自己查，区块没加载就用天钉处的地面）。返回写进 out 的个数。 */
    public static int bubbles(ClientLevel level, Disaster.Zone z, View[] out) {
        int n = Math.min(Rift.count(z), out.length), m = 0;
        for (int i = 0; i < n; i++) {
            Rift.Bubble b = Rift.bubble(z, i);
            if (b.fade() < 0.01) continue;
            int gy = SanctifiedZoneRenderer.ground(level, Mth.floor(b.x()), Mth.floor(b.z()));
            double g = gy == Integer.MIN_VALUE ? z.groundY() : gy;
            out[m++] = new View(b, g - 0.2 * b.radius());
        }
        return m;
    }

    /** 镜头在这个碎片里的程度：边界往里 5 格从 0 到 1；刚冒出来 / 快消失的泡弱一些。 */
    public static double inside(View v, double x, double y, double z) {
        double dx = x - v.b().x(), dy = y - v.cy(), dz = z - v.b().z();
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return Disaster.smooth((v.b().radius() - d) / 5.0) * Disaster.smooth(v.b().fade() / 0.4);
    }

    private static final View[] VIEWS = new View[Rift.MAX_BUBBLES];
    private static final long[] LAST_STRIKE = new long[Rift.MAX_BUBBLES + 1];
    private static int boltId = -73_200_000;

    /** 镜头这一 tick 在碎片 / 风眼里的程度，和所在碎片的种类（−1 = 不在碎片里；风眼按 RACE）。 */
    private static float wBubble, wEye, clear;
    private static int bubbleType = -1;
    private static boolean inPocket;
    private static long pocketKey;
    private static final float[] TINT = {1f, 1f, 1f};

    /** 雾散开多少（0 = 大雾，1 = 薄得能看见天）：泡里 0.8（雷雨泡 0.35），风眼里 1。DisasterClient 据此调能见度和天空的罩子。 */
    public static float clear() {
        return clear;
    }

    /** 在风眼里的程度（能见度比泡里更远）。 */
    public static float eye() {
        return wEye;
    }

    /** 雾色的倍数（黄昏的泡偏橙红，反相成正午的泡偏暖）。 */
    public static void tint(float[] rgb) {
        rgb[0] *= TINT[0]; rgb[1] *= TINT[1]; rgb[2] *= TINT[2];
    }

    // ---- 鬼打墙的影子 ----

    private static float ghost, ghostAfter;
    private static double ghostDirX, ghostDirZ = 1;
    private static int wraps;

    /** 鬼打墙的影子：[强度 0–1, 水平方向 x, z]（影子在镜头前方这个方向 30 格、高 14 格处）。强度为 0 时不画。 */
    public static float ghost(double[] dir) {
        dir[0] = ghostDirX; dir[1] = ghostDirZ;
        return Math.max(ghost, ghostAfter);
    }

    /** 自动测试：到现在为止被鬼打墙绕回来几次。 */
    static int debugWraps() {
        return wraps;
    }

    /** 自动测试：镜头此刻在什么里面。 */
    static String debugState() {
        return String.format(java.util.Locale.ROOT, "bubble %s w %.2f eye %.2f clear %.2f ghost %.2f",
                bubbleType < 0 ? "none" : Rift.TYPE_NAMES[bubbleType], wBubble, wEye, clear, Math.max(ghost, ghostAfter));
    }

    /** 服务器：鬼打墙把你挪到了对面。 */
    public static void onSlip(RiftSlipPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || msg.kind() != RiftSlipPacket.WRAP) return;
        fovPulse = FOV_TICKS;
        fogPulseTicks = FOG_TICKS;
        ghostAfter = 1f;
        ghost = 0f;
        wraps++;
        mc.getSoundManager().play(SimpleSoundInstance.forUI(NailSounds.RIFT_SLIP.get(), 0.95f, 0.8f));
        CelestiaNailMod.LOG.info("Rift wrap (client) #{}", wraps);
    }

    // ---- 时间 / 天气 ----

    private static boolean overriding;
    private static long timeOffset;                 // 真实的 dayTime − gameTime
    private static long lastFakeTime = Long.MIN_VALUE;
    private static double shownTime = Double.NaN;   // 现在显示的时刻（0–24000，连续）
    private static float realRain, realThunder, lastFakeRain = -1, lastFakeThunder = -1, shownRain, shownThunder;

    /** 在包处理之后、世界 tick 之前：看看服务器有没有把时间 / 天气改回去（改了说明那是新的真实值）。 */
    @SubscribeEvent
    public static void onClientTickStart(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        long day = level.getDayTime();
        if (!overriding || day != lastFakeTime) timeOffset = day - level.getGameTime();
        // getThunderLevel 返回的是"雷 × 雨"，所以按当前的雨量还原
        float rain = level.getRainLevel(1f), thunder = level.getThunderLevel(1f);
        if (!overriding || lastFakeRain < 0 || Math.abs(rain - lastFakeRain) > 1e-4f) realRain = rain;
        if (!overriding || lastFakeThunder < 0 || Math.abs(thunder - lastFakeThunder * rain) > 1e-4f) {
            if (rain > 1e-3f) realThunder = Math.min(1f, thunder / rain); else if (!overriding) realThunder = 0f;
        }
    }

    /** 外面（真实）的时刻，给 StormRenderer 算"从泡里往外看"的颜色用。 */
    public static double realTime(ClientLevel level) {
        return Math.floorMod(level.getGameTime() + timeOffset, 24000L);
    }

    public static float realRain() {
        return realRain;
    }

    private static double wrapTime(double d) {
        d %= 24000;
        if (d < -12000) d += 24000; else if (d > 12000) d -= 24000;
        return d;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) { reset(); return; }
        if (mc.isPaused()) return;
        if (fovPulse > 0) fovPulse--;
        if (fogPulseTicks > 0) fogPulseTicks--;
        if (flashTicks > 0) flashTicks--;
        ghostAfter = Math.max(0f, ghostAfter - 1f / 80f);

        Disaster.Zone z = DisasterClient.cameraZone();
        float s = z != null && z.type() == Disaster.RIFT ? DisasterClient.rawStrength() : 0f;
        long now = level.getGameTime();
        double real = Math.floorMod(now + timeOffset, 24000L);
        Vec3 cp = mc.gameRenderer.getMainCamera().getPosition();
        if (s > 0.01f) {
            double secs = now / 20.0;
            // 镜头在哪个碎片里（取最深的那个）、在不在风眼里
            int n = bubbles(level, z, VIEWS);
            View best = null;
            double wb = 0;
            for (int i = 0; i < n; i++) {
                double w = inside(VIEWS[i], cp.x, cp.y, cp.z);
                if (w > wb) { wb = w; best = VIEWS[i]; }
            }
            double rho = Math.hypot(cp.x - z.x(), cp.z - z.z());
            double we = Disaster.smooth((Rift.eyeRadius(z) - rho) / 12.0);
            double k = Disaster.smooth(s * 1.6);
            boolean eyeWins = we >= wb;
            double w = (eyeWins ? we : wb) * k;
            double target = eyeWins ? Rift.eyeTime(z, secs) : best == null ? real : Rift.time(best.b(), real, secs);
            float targetRain = eyeWins || best == null ? 0f : Rift.rain(best.b());
            wBubble = (float) (wb * k);
            wEye = (float) (we * k);
            bubbleType = eyeWins ? (we > 0.01 ? Rift.RACE : -1) : best == null ? -1 : best.b().type();
            float stormClear = !eyeWins && best != null && best.b().type() == Rift.STORM ? 0.35f : 0.8f;
            clear = Math.max(wBubble * stormClear, wEye);
            // 雾色：黄昏的泡偏橙红，正午的泡偏暖
            float tr = 1f, tg = 1f, tb = 1f;
            if (!eyeWins && best != null) {
                if (best.b().type() == Rift.DUSK) { tr = 1.22f; tg = 0.86f; tb = 0.68f; }
                else if (best.b().type() == Rift.OPPOSITE && !Rift.isNight(target)) { tr = 1.06f; tg = 1.02f; tb = 0.93f; }
            }
            TINT[0] = Mth.lerp(wBubble, 1f, tr); TINT[1] = Mth.lerp(wBubble, 1f, tg); TINT[2] = Mth.lerp(wBubble, 1f, tb);

            // 时刻：按"在里面的程度"从真实时刻拨过去；一 tick 最多拨 1500（被传送了也不会一下子跳过去）
            double want = real + wrapTime(target - real) * w;
            if (Double.isNaN(shownTime)) shownTime = real;
            shownTime += Mth.clamp(wrapTime(want - shownTime), -1500, 1500);
            long fake = Math.floorMod((long) shownTime, 24000L);
            level.setDayTime(fake);
            lastFakeTime = fake;
            // 天气：雷雨泡里下雨打雷，别的泡和风眼里是晴天
            float rr = Mth.lerp((float) w, realRain, targetRain), rt = Mth.lerp((float) w, realThunder, targetRain);
            shownRain += Mth.clamp(rr - shownRain, -0.05f, 0.05f);
            shownThunder += Mth.clamp(rt - shownThunder, -0.05f, 0.05f);
            level.setRainLevel(shownRain);
            level.setThunderLevel(shownThunder);
            lastFakeRain = Mth.clamp(shownRain, 0f, 1f); lastFakeThunder = Mth.clamp(shownThunder, 0f, 1f);
            overriding = true;

            // 跨进 / 跨出一个碎片：一声轻响
            boolean in = w > 0.5;
            long key = !in ? 0 : eyeWins ? 1 : best.b().key();
            if (in != inPocket || (in && key != pocketKey)) {
                level.playLocalSound(cp.x, cp.y, cp.z, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.AMBIENT, 0.9f, in ? 0.62f : 0.5f, false);
                if (in) mc.getSoundManager().play(SimpleSoundInstance.forUI(NailSounds.RIFT_SLIP.get(), 1.35f, 0.25f));
            }
            inPocket = in;
            pocketKey = key;

            strikes(level, z, cp, secs, n, best, wb);
            ghostTick(player, z, cp, s);
        } else {
            if (overriding) {
                // 走出雾了：把时间和天气还回去
                level.setDayTime((long) real);
                level.setRainLevel(realRain);
                level.setThunderLevel(realThunder);
                overriding = false;
                lastFakeTime = Long.MIN_VALUE; lastFakeRain = lastFakeThunder = -1;
                shownTime = Double.NaN;
            }
            shownRain = realRain; shownThunder = realThunder;
            wBubble = wEye = clear = 0f;
            bubbleType = -1;
            inPocket = false;
            ghost = 0f;
            Arrays.fill(TINT, 1f);
        }
    }

    /** 雷雨泡打闪：镜头在泡里就闪白、放雷声；泡在 70 格内就劈一道闪电（只在客户端，不伤人不点火）。 */
    private static void strikes(ClientLevel level, Disaster.Zone z, Vec3 cp, double secs, int n, View best, double wb) {
        for (int i = 0; i < n; i++) {
            View v = VIEWS[i];
            if (v.b().type() != Rift.STORM) continue;
            long k = Rift.strike(v.b(), secs);
            int slot = Math.min(v.b().slot(), LAST_STRIKE.length - 1);
            if (k == Long.MIN_VALUE || k == LAST_STRIKE[slot]) continue;
            LAST_STRIKE[slot] = k;
            double d = Math.hypot(cp.x - v.b().x(), cp.z - v.b().z()) - v.b().radius();
            if (d > 70) continue;
            double[] o = Rift.strikeAt(v.b(), k);
            double x = v.b().x() + o[0], zz = v.b().z() + o[1];
            int gy = SanctifiedZoneRenderer.ground(level, Mth.floor(x), Mth.floor(zz));
            LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
            if (bolt != null && gy != Integer.MIN_VALUE) {
                bolt.moveTo(x, gy, zz);
                bolt.setVisualOnly(true);
                level.putNonPlayerEntity(boltId, bolt);
                boltId = boltId <= -73_299_000 ? -73_200_000 : boltId - 1;
            }
            boolean here = v == best && wb > 0.5;
            flashTicks = 6;
            flashPower = here ? 0.8f : (float) (0.45 * (1 - Disaster.smooth(d / 70)));
        }
    }

    /**
     * 鬼打墙的影子：背对天钉、走到浓雾边界往里 32 格以内时，前方（往外的方向）雾里慢慢浮现出天钉的影子，越靠近边界越清楚；
     * 回头看就没了。被绕回来以后，影子在眼前（朝着天钉的方向）再停一会儿，慢慢淡掉（ghostAfter）。
     */
    private static void ghostTick(LocalPlayer player, Disaster.Zone z, Vec3 cp, float s) {
        double wr = Rift.wrapRadius(z);
        double dx = cp.x - z.x(), dz = cp.z - z.z(), rho = Math.hypot(dx, dz);
        if (rho < 1) { ghost = Math.max(0f, ghost - 0.05f); return; }
        double ox = dx / rho, oz = dz / rho;
        Vec3 look = player.getLookAngle();
        double ll = Math.hypot(look.x, look.z);
        double out = ll < 1e-3 ? 0 : (look.x * ox + look.z * oz) / ll;
        double target = rho > wr + 3 || z.intensity() < 0.6 || s < 0.3 ? 0
                : Disaster.smooth((rho - (wr - 32)) / 26) * Disaster.smooth((out - 0.3) / 0.4);
        ghost += (float) ((target - ghost) * 0.08);
        if (ghostAfter > ghost) { ghostDirX = -ox; ghostDirZ = -oz; }     // 绕回来以后：影子在朝着天钉的方向
        else { ghostDirX = ox; ghostDirZ = oz; }
    }

    private static void reset() {
        overriding = false;
        lastFakeTime = Long.MIN_VALUE; lastFakeRain = lastFakeThunder = -1;
        shownTime = Double.NaN;
        fovPulse = fogPulseTicks = flashTicks = 0;
        wBubble = wEye = clear = 0f;
        bubbleType = -1;
        ghost = ghostAfter = 0f;
        inPocket = false;
        Arrays.fill(TINT, 1f);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset();
    }
}

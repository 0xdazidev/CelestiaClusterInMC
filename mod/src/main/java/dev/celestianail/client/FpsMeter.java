package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Arrays;

/**
 * 量帧率（2026-11-24 用户要"稳定 200 帧"）：每帧记一次两帧之间的间隔，算平均帧率、1% / 0.1% 低帧（最慢的 1% / 0.1% 那几帧换算成帧率）和最卡的一帧。
 * <ul>
 * <li>自动测试的 perf 场景用 {@link #start} / {@link #stop} 量一段；</li>
 * <li>平时玩的时候 {@code -Dcelestianail.fpslog=true}（环境变量 NAIL_FPSLOG=true）每 15 秒往日志里写一行，事后看玩的时候到底多少帧。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class FpsMeter {
    private static final boolean LOG = Boolean.getBoolean("celestianail.fpslog");
    private static long[] frames = new long[1 << 16];
    private static int count;
    private static boolean on;
    private static long last, logStart;

    private FpsMeter() { }

    public static void start() {
        count = 0;
        on = true;
    }

    /** 停下来并返回这一段的统计（一行字）。 */
    public static String stop() {
        on = false;
        return stats();
    }

    private static String stats() {
        if (count < 2) return "no frames";
        long[] f = Arrays.copyOf(frames, count);
        long sum = 0;
        for (long x : f) sum += x;
        Arrays.sort(f);
        double avg = count / (sum / 1e9);
        double p99 = f[Math.min(count - 1, (int) Math.floor(count * 0.99))] / 1e9;
        double p999 = f[Math.min(count - 1, (int) Math.floor(count * 0.999))] / 1e9;
        double worst = f[count - 1] / 1e6;
        Minecraft mc = Minecraft.getInstance();
        return String.format(java.util.Locale.ROOT, "avg %.0f fps, 1%% low %.0f, 0.1%% low %.0f, worst frame %.1f ms, %d frames, framebuffer %dx%d",
                avg, 1 / p99, 1 / p999, worst, count, mc.getMainRenderTarget().width, mc.getMainRenderTarget().height);
    }

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        long now = System.nanoTime();
        if (last != 0 && (on || LOG)) {
            if (count == frames.length) frames = Arrays.copyOf(frames, count * 2);
            frames[count++] = now - last;
        }
        last = now;
        if (LOG && !on) {
            if (logStart == 0) logStart = now;
            if (now - logStart > 15_000_000_000L) {
                Minecraft mc = Minecraft.getInstance();
                String where = mc.player == null ? "menu" : String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f", mc.player.getX(), mc.player.getY(), mc.player.getZ());
                CelestiaNailMod.LOG.info("FPS (15 s at {}): {}", where, stats());
                count = 0;
                logStart = now;
            }
        }
    }
}

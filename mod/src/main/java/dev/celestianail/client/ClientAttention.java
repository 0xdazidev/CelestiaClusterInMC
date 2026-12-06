package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.network.AttentionSyncPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端：被天理注视着的工地（服务器同步过来的，见 attention.AttentionServer）。
 * 星画在 client.render.AttentionRenderer；这里管嗡鸣：锁定（≥ 70%）以后工地 160 格内每 12 秒响一遍低沉的嗡鸣，
 * 降临的那 60 秒里音调一路升高、越来越密。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientAttention {
    private static List<AttentionSyncPacket.Site> sites = List.of();
    private static final List<Long> nextHum = new ArrayList<>();

    private ClientAttention() { }

    public static void handle(AttentionSyncPacket msg) {
        sites = List.copyOf(msg.sites());
        nextHum.clear();
        for (int i = 0; i < sites.size(); i++) nextHum.add(0L);
        if (!System.getProperty("celestianail.autotest", "false").equals("false"))
            for (AttentionSyncPacket.Site s : sites)
                CelestiaNailMod.LOG.info("AUTOTEST attention site {} {} {} attention {} descending {}", Math.round(s.x()), Math.round(s.y()), Math.round(s.z()),
                        String.format("%.2f", s.attention()), s.descending());
    }

    public static List<AttentionSyncPacket.Site> sites() {
        return sites;
    }

    /** 星挂在工地正上方、和天钉释放点一样高（地表 + 1550）；地表按客户端已加载的高度图，没加载就用机器的高度。 */
    public static Vec3 starPos(ClientLevel level, AttentionSyncPacket.Site s) {
        int x = (int) Math.floor(s.x()), z = (int) Math.floor(s.z());
        double ground = level.hasChunk(x >> 4, z >> 4) ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) : Math.max(s.y(), 63);
        if (ground <= level.getMinBuildHeight() + 1) ground = Math.max(s.y(), 63);
        return new Vec3(s.x(), ground + dev.celestianail.strike.StrikeTimeline.RELEASE_ALTITUDE, s.z());
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || sites.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level.dimension() != Level.OVERWORLD) return;
        long now = mc.level.getGameTime();
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        for (int i = 0; i < sites.size(); i++) {
            AttentionSyncPacket.Site s = sites.get(i);
            if (s.attention() < 0.7f && !s.descending()) continue;
            double d = Math.hypot(cam.x - s.x(), cam.z - s.z());
            if (d > 160 || now < nextHum.get(i)) continue;
            float pitch = 0.55f, vol = 0.35f;
            long gap = 240;
            if (s.descending()) {
                double q = Math.max(0, Math.min(1, (now - s.start()) / (double) Math.max(1, s.fireAt() - s.start())));
                pitch = (float) (0.6 + 0.35 * q);
                vol = (float) (0.45 + 0.4 * q);
                gap = Math.round(140 - 90 * q);
            }
            // 原版声音的可闻距离是 16 × 音量，低音量的声音放在工地那里远处根本听不见：放在镜头往工地方向 6 格处，响度按距离减弱
            Vec3 dir = new Vec3(s.x() - cam.x, 0, s.z() - cam.z);
            dir = dir.lengthSqr() < 1e-6 ? new Vec3(0, 0, 1) : dir.normalize();
            float k = (float) (1 - d / 160.0);
            NailSoundPlayer.playAtPos(cam.add(dir.scale(6)).add(0, -2, 0), dev.celestianail.NailSounds.HOVER_LOOP.get(), vol * (0.25f + 0.75f * k), pitch);
            nextHum.set(i, now + gap);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        sites = List.of();
        nextHum.clear();
    }
}

package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailMotion;
import dev.celestianail.network.NailSyncPacket;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端的天钉登记表（服务器同步过来的，当前维度）。天钉实体离开视距后，替身（FarNailRenderer）和十字光柱按它画。
 * 位置按和实体一样的曲线算（升空 / 悬浮），所以实体进出视距时替身和实体对得上。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientNails {
    private static final Map<UUID, NailRegistry.Entry> ENTRIES = new LinkedHashMap<>();

    private ClientNails() { }

    public static void handle(NailSyncPacket msg) {
        switch (msg.op()) {
            case NailSyncPacket.CLEAR -> ENTRIES.clear();
            case NailSyncPacket.PUT -> {
                NailRegistry.Entry old = ENTRIES.put(msg.id(), msg.entry());
                // 缓降的天钉停稳碎裂（缓降 → 悬浮）：闪光、大爆炸的画面和声音（远处的玩家也看得到，所以按登记表而不是实体）
                if (old != null && old.state() == CelestiaNailEntity.STATE_DESCENDING && msg.entry().state() == CelestiaNailEntity.STATE_HOVERING)
                    DescentFx.onShatter(msg.entry());
                if ((old == null || old.state() != CelestiaNailEntity.STATE_DESCENDING) && msg.entry().state() == CelestiaNailEntity.STATE_DESCENDING)
                    DescentFx.onAppear(msg.entry());
            }
            case NailSyncPacket.REMOVE -> ENTRIES.remove(msg.id());
            default -> { }
        }
    }

    public static Collection<NailRegistry.Entry> all() {
        return ENTRIES.values();
    }

    public static boolean anyAnomaly() {
        for (NailRegistry.Entry e : ENTRIES.values()) if (e.hasAnomaly()) return true;
        return false;
    }

    public static double stateSeconds(NailRegistry.Entry e, ClientLevel level, float pt) {
        return (level.getGameTime() - e.stateStart() + pt) / 20.0;
    }

    public static double anomalySeconds(NailRegistry.Entry e, ClientLevel level, float pt) {
        return e.hasAnomaly() ? (level.getGameTime() - e.anomalyStart() + pt) / 20.0 : -1;
    }

    public static double hoverY(NailRegistry.Entry e) {
        return CelestiaNailEntity.hoverY(e.groundY(), e.caveY());
    }

    /** 尖端此刻的高度（和 CelestiaNailRenderer.tipY 同一套曲线）。 */
    public static double tipY(NailRegistry.Entry e, ClientLevel level, float pt) {
        return switch (e.state()) {
            case CelestiaNailEntity.STATE_RISING -> NailMotion.riseY(e.fromY(), hoverY(e), stateSeconds(e, level, pt));
            case CelestiaNailEntity.STATE_HOVERING -> hoverY(e) + NailMotion.hoverBob((level.getGameTime() % 2_400_000L + pt) / 20.0);
            case CelestiaNailEntity.STATE_DESCENDING -> dev.celestianail.strike.DescentTimeline.tipY(e.fromY(), hoverY(e), stateSeconds(e, level, pt));
            default -> e.y();
        };
    }

    /** 升空开始以来的秒数；还没升空返回 -1。 */
    public static double riseSeconds(NailRegistry.Entry e, ClientLevel level, float pt) {
        return switch (e.state()) {
            case CelestiaNailEntity.STATE_RISING -> stateSeconds(e, level, pt);
            case CelestiaNailEntity.STATE_HOVERING -> (e.descended() ? 0 : NailMotion.RISE_SECONDS) + stateSeconds(e, level, pt);
            default -> -1;
        };
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ENTRIES.clear();
    }
}

package dev.celestianail.network;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 服务器 → 客户端：服务器上玩法设置（NailConfig 里 server = true 的项）现在的值，以及这个玩家能不能改（OP / 单人游戏的房主）。
 * 登录时、有人改了设置时发。客户端的设置面板联机时按它显示（ClientConfigView）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public record ConfigSyncPacket(Map<String, String> values, boolean canEdit) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(values.size());
        values.forEach((k, v) -> { buf.writeUtf(k); buf.writeUtf(v); });
        buf.writeBoolean(canEdit);
    }

    public static ConfigSyncPacket decode(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), 256);
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) m.put(buf.readUtf(), buf.readUtf());
        return new ConfigSyncPacket(m, buf.readBoolean());
    }

    public static void handle(ConfigSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.config.ClientConfigView.handle(msg));
        ctx.get().setPacketHandled(true);
    }

    /** 能改服务器设置：权限 ≥ 2（OP），或者单人游戏 / 局域网的房主。 */
    public static boolean canEdit(ServerPlayer p) {
        MinecraftServer s = p.getServer();
        return p.hasPermissions(2) || (s != null && s.isSingleplayerOwner(p.getGameProfile()));
    }

    public static ConfigSyncPacket snapshot(ServerPlayer p) {
        Map<String, String> m = new LinkedHashMap<>();
        for (NailConfig.Option o : NailConfig.OPTIONS) if (o.server) m.put(o.key, o.get());
        return new ConfigSyncPacket(m, canEdit(p));
    }

    public static void broadcast(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) NailNetwork.sendTo(p, snapshot(p));
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) NailNetwork.sendTo(sp, snapshot(sp));
    }
}

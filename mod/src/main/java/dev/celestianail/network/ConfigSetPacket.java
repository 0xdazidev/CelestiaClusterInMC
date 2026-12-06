package dev.celestianail.network;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 客户端 → 服务器：在设置面板里改了一项玩法设置。只有 OP / 房主能改；改完存盘，再把新值同步给所有人。 */
public record ConfigSetPacket(String key, String value) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeUtf(key, 128);
        buf.writeUtf(value, 128);
    }

    public static ConfigSetPacket decode(FriendlyByteBuf buf) {
        return new ConfigSetPacket(buf.readUtf(128), buf.readUtf(128));
    }

    public void handle(Supplier<NetworkEvent.Context> ctx) {
        ServerPlayer sp = ctx.get().getSender();
        ctx.get().setPacketHandled(true);
        if (sp == null) return;
        NailConfig.Option o = NailConfig.option(key);
        if (o == null || !o.server) return;
        if (!ConfigSyncPacket.canEdit(sp)) {
            NailNetwork.sendTo(sp, ConfigSyncPacket.snapshot(sp));     // 把面板上的值改回服务器的
            return;
        }
        String before = o.get();
        if (o.set(value)) CelestiaNailMod.LOG.info("Config {}: {} -> {} (by {})", key, before, o.get(), sp.getGameProfile().getName());
        if (sp.getServer() != null) ConfigSyncPacket.broadcast(sp.getServer());
    }
}

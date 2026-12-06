package dev.celestianail.network;

import dev.celestianail.sunmoon.SunMoonServer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 客户端 → 服务器：合上《日月前事》石板时，最远翻到第几页、一共几页（服务器按这个和停留时间算读了多少）。 */
public record SlateClosedPacket(int pagesSeen, int totalPages) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(pagesSeen);
        buf.writeVarInt(totalPages);
    }

    public static SlateClosedPacket decode(FriendlyByteBuf buf) {
        return new SlateClosedPacket(buf.readVarInt(), buf.readVarInt());
    }

    public void handle(Supplier<NetworkEvent.Context> ctx) {
        ServerPlayer sp = ctx.get().getSender();
        if (sp != null) SunMoonServer.onClosed(sp, Math.max(0, Math.min(pagesSeen, totalPages)), Math.max(0, Math.min(totalPages, 200)));
        ctx.get().setPacketHandled(true);
    }
}

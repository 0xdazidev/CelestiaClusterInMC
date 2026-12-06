package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 服务器 → 客户端：一次打击开始（add=true）或结束（add=false）。 */
public record StrikeSyncPacket(int id, boolean add, double x, double y, double z, long startGameTime) {

    public static StrikeSyncPacket remove(int id) {
        return new StrikeSyncPacket(id, false, 0, 0, 0, 0);
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(id);
        buf.writeBoolean(add);
        if (add) {
            buf.writeDouble(x);
            buf.writeDouble(y);
            buf.writeDouble(z);
            buf.writeLong(startGameTime);
        }
    }

    public static StrikeSyncPacket decode(FriendlyByteBuf buf) {
        int id = buf.readVarInt();
        boolean add = buf.readBoolean();
        if (!add) return remove(id);
        return new StrikeSyncPacket(id, true, buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readLong());
    }

    public static void handle(StrikeSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.ClientStrikes.handle(msg));
        ctx.get().setPacketHandled(true);
    }
}

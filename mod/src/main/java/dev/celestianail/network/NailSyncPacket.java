package dev.celestianail.network;

import dev.celestianail.strike.NailRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** 服务器 → 客户端：天钉登记表的变化（清空 / 新增或更新 / 删除）。 */
public record NailSyncPacket(int op, UUID id, NailRegistry.Entry entry) {
    public static final int CLEAR = 0, PUT = 1, REMOVE = 2;
    private static final UUID NIL = new UUID(0, 0);

    public static NailSyncPacket clear() { return new NailSyncPacket(CLEAR, NIL, null); }
    public static NailSyncPacket add(NailRegistry.Entry e) { return new NailSyncPacket(PUT, e.id(), e); }
    public static NailSyncPacket remove(UUID id) { return new NailSyncPacket(REMOVE, id, null); }

    public void encode(FriendlyByteBuf buf) {
        buf.writeByte(op);
        if (op == CLEAR) return;
        buf.writeUUID(id);
        if (op != PUT) return;
        NailRegistry.Entry e = entry;
        buf.writeDouble(e.x()); buf.writeDouble(e.y()); buf.writeDouble(e.z()); buf.writeFloat(e.yaw());
        buf.writeVarInt(e.form()); buf.writeVarInt(e.state()); buf.writeLong(e.stateStart());
        buf.writeDouble(e.fromY()); buf.writeDouble(e.groundY()); buf.writeBoolean(e.crater());
        buf.writeUtf(e.palette(), 32767);   // 拔出来的方块（NailRing.encode）要几 KB
        buf.writeLong(e.anomalyStart());
        buf.writeLong(e.landTime());
        buf.writeVarInt(e.disasterType() + 1);
        buf.writeLong(e.fireUntil());
        buf.writeDouble(e.caveY()); buf.writeDouble(e.pitRadius()); buf.writeDouble(e.pitDepth());
        buf.writeBoolean(e.descended());
        buf.writeDouble(e.descentScale()); buf.writeDouble(e.descentPlaneY()); buf.writeDouble(e.descentReach());
    }

    public static NailSyncPacket decode(FriendlyByteBuf buf) {
        int op = buf.readByte();
        if (op == CLEAR) return clear();
        UUID id = buf.readUUID();
        if (op != PUT) return remove(id);
        return add(new NailRegistry.Entry(id, buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(),
                buf.readVarInt(), buf.readVarInt(), buf.readLong(), buf.readDouble(), buf.readDouble(), buf.readBoolean(),
                buf.readUtf(32767), buf.readLong(), buf.readLong(), buf.readVarInt() - 1, buf.readLong(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readBoolean(),
                buf.readDouble(), buf.readDouble(), buf.readDouble()));
    }

    public static void handle(NailSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.ClientNails.handle(msg));
        ctx.get().setPacketHandled(true);
    }
}

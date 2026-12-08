package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/** 服务器 → 客户端：7.3 新打击模式同步包。 */
public record Strike73SyncPacket(
        int id,
        double x, double y, double z,
        int elapsedTicks,
        float power,
        int planMode,
        double pitDepth,
        double caveY,
        double burstDelaySec,
        boolean hasCaster,
        UUID casterUuid,
        double castX, double castY, double castZ,
        float castYaw
) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(id);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeVarInt(elapsedTicks);
        buf.writeFloat(power);
        buf.writeByte(planMode);
        buf.writeDouble(pitDepth);
        buf.writeDouble(caveY);
        buf.writeDouble(burstDelaySec);
        buf.writeBoolean(hasCaster);
        if (hasCaster) {
            buf.writeUUID(casterUuid);
            buf.writeDouble(castX);
            buf.writeDouble(castY);
            buf.writeDouble(castZ);
            buf.writeFloat(castYaw);
        }
    }

    public static Strike73SyncPacket decode(FriendlyByteBuf buf) {
        int id = buf.readVarInt();
        double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble();
        int elapsed = buf.readVarInt();
        float power = buf.readFloat();
        int planMode = buf.readByte();
        double pitDepth = buf.readDouble();
        double caveY = buf.readDouble();
        double burstDelaySec = buf.readDouble();
        boolean hasCaster = buf.readBoolean();
        UUID uuid = hasCaster ? buf.readUUID() : new UUID(0L, 0L);
        double cx = hasCaster ? buf.readDouble() : 0;
        double cy = hasCaster ? buf.readDouble() : 0;
        double cz = hasCaster ? buf.readDouble() : 0;
        float cyaw = hasCaster ? buf.readFloat() : 0f;
        return new Strike73SyncPacket(id, x, y, z, elapsed, power, planMode, pitDepth, caveY, burstDelaySec,
                hasCaster, uuid, cx, cy, cz, cyaw);
    }

    public static void handle(Strike73SyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.ClientStrike73.handle(msg)));
        ctx.get().setPacketHandled(true);
    }
}

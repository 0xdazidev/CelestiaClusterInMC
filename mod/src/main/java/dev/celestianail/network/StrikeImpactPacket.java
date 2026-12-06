package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 服务器 → 客户端：天钉命中。半径等参数客户端从 StrikeTimeline 取。
 * kind：SURFACE = 地表撞击（坐标是撞击点）；ENTRY = 贯穿打击碰到地表（坐标是孔口，aux = 空腔中心的高度）；
 * BURST = 贯穿打击在机器那层炸开（坐标是空腔中心，aux = 地表孔口的高度）。
 * power = 动能打击的能量倍数（设置"动能打击威力"，见 StrikePower）：震屏、冲击波、尘土的范围按它换算。
 */
public record StrikeImpactPacket(int id, double x, double y, double z, int kind, double aux, float power) {
    public static final int SURFACE = 0, ENTRY = 1, BURST = 2;

    public StrikeImpactPacket(int id, double x, double y, double z, int kind, double aux) {
        this(id, x, y, z, kind, aux, 1f);
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(id);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeByte(kind);
        buf.writeDouble(aux);
        buf.writeFloat(power);
    }

    public static StrikeImpactPacket decode(FriendlyByteBuf buf) {
        return new StrikeImpactPacket(buf.readVarInt(), buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readByte(), buf.readDouble(), buf.readFloat());
    }

    public static void handle(StrikeImpactPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.ClientImpactFx.start(msg));
        ctx.get().setPacketHandled(true);
    }
}

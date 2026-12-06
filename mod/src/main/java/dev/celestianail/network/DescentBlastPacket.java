package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 服务器 → 客户端：缓降打击这一 tick 地面上的几次爆炸（x, y, z, 威力，按四个一组排）。
 * 原版只把爆炸的粒子和声音发给 64 格内的人，远处什么都看不到；客户端收到后在爆炸处画一团火光和一大团往上翻的烟（DescentFx / DescentFxRenderer），
 * 几百格外也看得出地面在一圈圈地炸。
 */
public record DescentBlastPacket(float[] blasts) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(blasts.length / 4);
        for (float f : blasts) buf.writeFloat(f);
    }

    public static DescentBlastPacket decode(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), 64);
        float[] b = new float[n * 4];
        for (int i = 0; i < b.length; i++) b[i] = buf.readFloat();
        return new DescentBlastPacket(b);
    }

    public static void handle(DescentBlastPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.DescentFx.onBlasts(msg.blasts()));
        ctx.get().setPacketHandled(true);
    }
}

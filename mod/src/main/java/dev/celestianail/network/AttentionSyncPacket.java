package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 服务器 → 客户端：主世界里被天理注视着的工地（注视值 ≥ 30% 的，每台机器一处），客户端在它正上方的高空画星、在附近放嗡鸣。
 * 正在降临的那一处 start / fireAt 是星芒越闪越亮的开始和打下去的时刻（gameTime），其余是 0。整张表每次整个换掉。
 */
public record AttentionSyncPacket(List<Site> sites) {
    public record Site(double x, double y, double z, float attention, long start, long fireAt) {
        public boolean descending() { return fireAt > 0; }
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(sites.size());
        for (Site s : sites) {
            buf.writeDouble(s.x()); buf.writeDouble(s.y()); buf.writeDouble(s.z());
            buf.writeFloat(s.attention()); buf.writeLong(s.start()); buf.writeLong(s.fireAt());
        }
    }

    public static AttentionSyncPacket decode(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<Site> l = new ArrayList<>(n);
        for (int i = 0; i < n; i++) l.add(new Site(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(), buf.readLong(), buf.readLong()));
        return new AttentionSyncPacket(l);
    }

    public static void handle(AttentionSyncPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.ClientAttention.handle(msg));
        ctx.get().setPacketHandled(true);
    }
}

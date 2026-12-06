package dev.celestianail.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 服务器 → 客户端：时空错乱把这个玩家挪走了（紧接着就是相对传送）。客户端据此做画面和声音：
 * WRAP = 鬼打墙（从对面走回来；视野一抽、雾一下子白到什么都看不见再散开，眼前的天钉影子慢慢淡掉）。
 * REWIND（时间回溯）是 2026-11-15 重做以前的玩法，服务器已经不发了，常量留着保持包格式不变。
 */
public record RiftSlipPacket(int kind, int ticksBack) {
    public static final int REWIND = 0, WRAP = 1;

    public void encode(FriendlyByteBuf buf) {
        buf.writeByte(kind);
        buf.writeVarInt(ticksBack);
    }

    public static RiftSlipPacket decode(FriendlyByteBuf buf) {
        return new RiftSlipPacket(buf.readByte(), buf.readVarInt());
    }

    public static void handle(RiftSlipPacket msg, Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.celestianail.client.RiftEffects.onSlip(msg));
        ctx.get().setPacketHandled(true);
    }
}

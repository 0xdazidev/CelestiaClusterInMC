package dev.celestianail.network;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class NailNetwork {
    private static final String VERSION = "8";   // 8：碎片环的 palette 字段放得下几 KB（拔出来的方块）
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            CelestiaNailMod.id("main"), () -> VERSION, VERSION::equals, VERSION::equals);

    private NailNetwork() { }

    public static void register() {
        int id = 0;
        CHANNEL.messageBuilder(StrikeSyncPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(StrikeSyncPacket::encode)
                .decoder(StrikeSyncPacket::decode)
                .consumerMainThread(StrikeSyncPacket::handle)
                .add();
        CHANNEL.messageBuilder(StrikeImpactPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(StrikeImpactPacket::encode)
                .decoder(StrikeImpactPacket::decode)
                .consumerMainThread(StrikeImpactPacket::handle)
                .add();
        CHANNEL.messageBuilder(NailSyncPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(NailSyncPacket::encode)
                .decoder(NailSyncPacket::decode)
                .consumerMainThread(NailSyncPacket::handle)
                .add();
        CHANNEL.messageBuilder(RiftSlipPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(RiftSlipPacket::encode)
                .decoder(RiftSlipPacket::decode)
                .consumerMainThread(RiftSlipPacket::handle)
                .add();
        CHANNEL.messageBuilder(AttentionSyncPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(AttentionSyncPacket::encode)
                .decoder(AttentionSyncPacket::decode)
                .consumerMainThread(AttentionSyncPacket::handle)
                .add();
        CHANNEL.messageBuilder(SlateClosedPacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(SlateClosedPacket::encode)
                .decoder(SlateClosedPacket::decode)
                .consumerMainThread(SlateClosedPacket::handle)
                .add();
        CHANNEL.messageBuilder(ConfigSyncPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ConfigSyncPacket::encode)
                .decoder(ConfigSyncPacket::decode)
                .consumerMainThread(ConfigSyncPacket::handle)
                .add();
        CHANNEL.messageBuilder(DescentBlastPacket.class, id++, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(DescentBlastPacket::encode)
                .decoder(DescentBlastPacket::decode)
                .consumerMainThread(DescentBlastPacket::handle)
                .add();
        CHANNEL.messageBuilder(ConfigSetPacket.class, id++, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ConfigSetPacket::encode)
                .decoder(ConfigSetPacket::decode)
                .consumerMainThread(ConfigSetPacket::handle)
                .add();
    }

    public static void sendTo(ServerPlayer player, Object msg) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), msg);
    }
}

package dev.celestianail.client.config;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import dev.celestianail.network.ConfigSetPacket;
import dev.celestianail.network.ConfigSyncPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashMap;
import java.util.Map;

/**
 * 设置面板读写设置的地方。玩法设置（Option.server）：
 * <ul>
 * <li>在主菜单 / 单人游戏 / 自己开的局域网：直接读写本机的 config/celestianail-common.toml（内置服务器用的就是它），再同步给局域网里的人；</li>
 * <li>连着别人的服务器：显示服务器同步过来的值（ConfigSyncPacket），改了发给服务器，只有 OP 能改。</li>
 * </ul>
 * 画面设置（天钉模型风格）永远只改本机。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientConfigView {
    private static final Map<String, String> SERVER = new HashMap<>();
    private static boolean serverCanEdit;
    /** 设置变了（面板打开时有人改了服务器设置）：面板看到就刷新。 */
    private static int revision;

    private ClientConfigView() { }

    public static void handle(ConfigSyncPacket msg) {
        SERVER.clear();
        SERVER.putAll(msg.values());
        serverCanEdit = msg.canEdit();
        revision++;
    }

    public static int revision() { return revision; }

    private static NailConfig.Tuning tuning;
    private static int tuningRevision = -1;
    private static long tuningTick = Long.MIN_VALUE;

    /**
     * 画面这边用的威力和范围设置：联机时是服务器同步过来的值，单人游戏是本机的设置（就是内置服务器用的那份），
     * 所以客户端算出来的灾变范围、圣土块布局和服务器的一样。每秒最多重读一次（设置变了立刻重读）。
     */
    public static NailConfig.Tuning tuning() {
        Minecraft mc = Minecraft.getInstance();
        long tick = mc.level == null ? 0 : mc.level.getGameTime() / 20;
        if (tuning == null || tuningRevision != revision || tuningTick != tick) {
            tuning = new NailConfig.Tuning(i("strike.kineticPower"), i("strike.descentPower"), i("sanct.range"), i("disaster.blizzardRange"),
                    i("disaster.fogRange"), i("disaster.desertRange"), i("disaster.tornadoDiameter"), i("disaster.tornadoHeight"));
            tuningRevision = revision;
            tuningTick = tick;
        }
        return tuning;
    }

    private static int i(String key) {
        return getInt(NailConfig.option(key));
    }

    /** 连着别人的服务器（不是自己的单人 / 局域网内置服务器）。 */
    public static boolean remote() {
        Minecraft mc = Minecraft.getInstance();
        return mc.getSingleplayerServer() == null && mc.getConnection() != null;
    }

    public static boolean canEdit(NailConfig.Option o) {
        return !o.server || !remote() || serverCanEdit;
    }

    public static String get(NailConfig.Option o) {
        if (o.server && remote()) return SERVER.getOrDefault(o.key, o.get());
        return o.get();
    }

    public static boolean getBool(NailConfig.Option o) { return Boolean.parseBoolean(get(o)); }

    public static int getInt(NailConfig.Option o) {
        try { return Integer.parseInt(get(o)); } catch (NumberFormatException e) { return Integer.parseInt(o.defaultValue()); }
    }

    public static Enum<?> getEnum(NailConfig.Option o) {
        String v = get(o);
        for (Enum<?> e : o.values) if (e.name().equals(v)) return e;
        return o.values[0];
    }

    public static void set(NailConfig.Option o, String value) {
        if (value.equals(get(o))) return;
        if (!o.server) { o.set(value); revision++; return; }
        Minecraft mc = Minecraft.getInstance();
        if (remote()) {
            if (!serverCanEdit) return;
            SERVER.put(o.key, value);                      // 先显示新值，服务器存好后会再同步一次
            dev.celestianail.network.NailNetwork.CHANNEL.sendToServer(new ConfigSetPacket(o.key, value));
            return;
        }
        String before = o.get();
        if (!o.set(value)) return;
        CelestiaNailMod.LOG.info("Config {}: {} -> {} (settings screen)", o.key, before, o.get());
        revision++;
        MinecraftServer s = mc.getSingleplayerServer();
        if (s != null) s.execute(() -> ConfigSyncPacket.broadcast(s));
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        SERVER.clear();
        serverCanEdit = false;
    }
}

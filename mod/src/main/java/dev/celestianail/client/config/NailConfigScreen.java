package dev.celestianail.client.config;

import com.mojang.blaze3d.platform.InputConstants;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * 设置面板的入口：
 * <ul>
 * <li>模组列表（主菜单 / 暂停菜单的"模组"）里天钉的"配置"按钮——这是 Forge 给所有模组的通用入口；</li>
 * <li>游戏里按快捷键（默认 O，可在"按键绑定"的"天钉"分类里改）。</li>
 * </ul>
 * 装了 Cloth Config（很多模组共用的设置界面库）就用它的界面（ClothConfigScreen），没装就用自带的简单界面（SimpleConfigScreen），
 * 两个界面都按 NailConfig.OPTIONS 这张表生成，读写都走 ClientConfigView。
 */
public final class NailConfigScreen {
    private NailConfigScreen() { }

    public static final KeyMapping OPEN_KEY = new KeyMapping("key.celestianail.settings", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_O, "key.categories.celestianail");

    public static Screen create(Screen parent) {
        if (ModList.get().isLoaded("cloth_config")) {
            try {
                return ClothConfigScreen.build(parent);
            } catch (Throwable t) {                      // Cloth Config 版本不对之类：退回自带的界面
                CelestiaNailMod.LOG.warn("Cloth Config screen failed, using the built-in settings screen", t);
            }
        }
        return new SimpleConfigScreen(parent);
    }

    /** 测试用：打开 Cloth Config 的界面并先显示某个分类（没装就是自带的界面）。 */
    public static Screen createAt(Screen parent, String group) {
        if (ModList.get().isLoaded("cloth_config")) {
            try {
                return ClothConfigScreen.build(parent, group);
            } catch (Throwable t) {
                CelestiaNailMod.LOG.warn("Cloth Config screen failed", t);
            }
        }
        return new SimpleConfigScreen(parent);
    }

    /** 测试用：不管装没装 Cloth Config，打开自带的简单界面。 */
    public static Screen createSimple(Screen parent) {
        return new SimpleConfigScreen(parent);
    }

    /** 模组构造时调（只在客户端）：登记模组列表里的"配置"按钮。 */
    @SuppressWarnings("removal")
    public static void registerConfigButton() {
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> create(parent)));
    }

    // ---- 文字 ----

    public static Component title() { return Component.translatable("config.celestianail.title"); }
    public static Component name(NailConfig.Option o) { return Component.translatable(o.langKey()); }
    public static Component tooltip(NailConfig.Option o) { return Component.translatable(o.langKey() + ".tooltip"); }
    public static Component enumName(NailConfig.Option o, Enum<?> e) { return Component.translatable(o.langKey() + "." + NailConfig.lower(e)); }
    public static Component percent(int v) { return Component.literal(v + "%"); }

    /** 整数项的值（带单位）："120%" / "380 格"。 */
    public static Component value(NailConfig.Option o, int v) {
        return o.unit == NailConfig.Unit.BLOCKS ? Component.translatable("config.celestianail.blocks", v) : percent(v);
    }

    /** 威力项按物理换算出来的结果（TNT 当量、坑多大、冲击波多远……），其余项返回 null。 */
    public static Component detail(NailConfig.Option o, int v) {
        switch (o.key) {
            case "strike.kineticPower" -> {
                dev.celestianail.strike.StrikePower pw = dev.celestianail.strike.StrikePower.of(v / 100.0);
                return Component.translatable("config.celestianail.strike.kineticPower.detail", Math.round(pw.tntTons()),
                        Math.round(pw.craterRadius()), Math.round(pw.craterDepth()), Math.round(pw.killRadius()), Math.round(pw.shockRadius()));
            }
            case "strike.descentPower" -> {
                double f = dev.celestianail.strike.DescentTimeline.scale(v / 100.0);
                return Component.translatable("config.celestianail.strike.descentPower.detail", Math.round(dev.celestianail.strike.DescentTimeline.FRONT_MAX * f),
                        String.format("%.1f", Math.min(12, 8.8 * f)), String.format("%.1f", Math.min(16, 16 * f)), Math.round(Math.max(10, Math.min(60, 26 * f))));
            }
            default -> { return null; }
        }
    }

    /** 值加上换算结果（Cloth Config 的滑条够宽，写在一起）。 */
    public static Component valueLong(NailConfig.Option o, int v) {
        Component d = detail(o, v);
        return d == null ? value(o, v) : Component.empty().append(value(o, v)).append("  (").append(d).append(")");
    }

    /** 联机时面板上方的一行说明（玩法设置以服务器为准；不是 OP 改不了）；单人游戏返回 null。 */
    public static Component serverNote() {
        if (!ClientConfigView.remote()) return null;
        boolean op = ClientConfigView.canEdit(NailConfig.option("strike.mode"));
        return Component.translatable(op ? "config.celestianail.server_op" : "config.celestianail.server_readonly");
    }

    /** 选项分组（面板里的分类 / 小标题）。 */
    public static final String[][] GROUPS = {
            {"render", "render.nailStyle"},
            {"strike", "strike.mode", "strike.playAnimation", "strike.kineticPower", "strike.descentPower"},
            {"machine", "machine.enabled", "machine.strictness", "machine.lagCrackdown", "machine.lagBan"},
            {"disaster", "disaster.enabled", "disaster.blizzardRange", "disaster.fogRange", "disaster.desertRange", "disaster.tornadoDiameter", "disaster.tornadoHeight"},
            {"sanct", "sanct.range"},
            {"misc", "summon.slate"},
    };

    /** 自带界面里每个分组放在哪一列（三列）。 */
    public static int column(String group) {
        return switch (group) {
            case "machine", "sanct" -> 1;
            case "disaster" -> 2;
            default -> 0;
        };
    }

    public static Component group(String g) { return Component.translatable("config.celestianail.group." + g); }

    @Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Keys {
        private Keys() { }

        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent event) {
            event.register(OPEN_KEY);
        }
    }

    @Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
    public static final class Ticker {
        private Ticker() { }

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            while (OPEN_KEY.consumeClick()) {
                if (mc.screen == null && mc.player != null) mc.setScreen(create(null));
            }
        }
    }
}

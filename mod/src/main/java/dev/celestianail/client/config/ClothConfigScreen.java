package dev.celestianail.client.config;

import dev.celestianail.NailConfig;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** 用 Cloth Config 画的设置面板（只在装了 Cloth Config 时才会加载这个类）。点"保存"时把改了的项写回去。 */
final class ClothConfigScreen {
    private ClothConfigScreen() { }

    static Screen build(Screen parent) {
        return build(parent, null);
    }

    /** startGroup = 打开时先显示哪个分类（测试截图用；null = 第一个）。 */
    static Screen build(Screen parent, String startGroup) {
        ConfigBuilder builder = ConfigBuilder.create().setParentScreen(parent).setTitle(NailConfigScreen.title());
        ConfigEntryBuilder eb = builder.entryBuilder();
        Map<NailConfig.Option, String> pending = new LinkedHashMap<>();
        Component note = NailConfigScreen.serverNote();
        int index = 0, startIndex = 0;
        for (String[] g : NailConfigScreen.GROUPS) {
            ConfigCategory cat = builder.getOrCreateCategory(NailConfigScreen.group(g[0]));
            if (g[0].equals(startGroup)) startIndex = index;
            index++;
            boolean anyServer = false;
            for (int i = 1; i < g.length; i++) anyServer |= NailConfig.option(g[i]).server;
            if (note != null && anyServer) cat.addEntry(eb.startTextDescription(note.copy().withStyle(ChatFormatting.GRAY)).build());
            for (int i = 1; i < g.length; i++) {
                NailConfig.Option o = NailConfig.option(g[i]);
                switch (o.kind) {
                    case BOOL -> cat.addEntry(eb.startBooleanToggle(NailConfigScreen.name(o), ClientConfigView.getBool(o))
                            .setDefaultValue(Boolean.parseBoolean(o.defaultValue()))
                            .setYesNoTextSupplier(b -> Component.translatable(b ? "config.celestianail.on" : "config.celestianail.off"))
                            .setTooltip(NailConfigScreen.tooltip(o))
                            .setSaveConsumer(b -> pending.put(o, String.valueOf(b)))
                            .build());
                    case INT -> cat.addEntry(eb.startIntSlider(NailConfigScreen.name(o), ClientConfigView.getInt(o), o.min, o.max)
                            .setDefaultValue(Integer.parseInt(o.defaultValue()))
                            .setTextGetter(v -> NailConfigScreen.value(o, v))
                            // 滑条窄，换算结果（TNT 当量、坑多大……）放在提示里，跟着滑条实时变
                            .setTooltipSupplier((Integer v) -> {
                                Component d = NailConfigScreen.detail(o, v);
                                return java.util.Optional.of(d == null ? new Component[]{NailConfigScreen.tooltip(o)}
                                        : new Component[]{NailConfigScreen.tooltip(o), Component.empty(), d.copy().withStyle(ChatFormatting.YELLOW)});
                            })
                            .setSaveConsumer(v -> pending.put(o, String.valueOf(v)))
                            .build());
                    case ENUM -> addEnum(cat, eb, o, pending);
                }
            }
        }
        builder.setSavingRunnable(() -> {
            pending.forEach(ClientConfigView::set);
            pending.clear();
        });
        Screen screen = builder.build();
        if (startIndex > 0 && screen instanceof me.shedaniel.clothconfig2.gui.AbstractConfigScreen a) a.selectedCategoryIndex = startIndex;
        return screen;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void addEnum(ConfigCategory cat, ConfigEntryBuilder eb, NailConfig.Option o, Map<NailConfig.Option, String> pending) {
        Class cls = o.values[0].getDeclaringClass();
        Enum def = null;
        for (Enum<?> e : o.values) if (e.name().equals(o.defaultValue())) def = e;
        cat.addEntry(eb.startEnumSelector(NailConfigScreen.name(o), cls, ClientConfigView.getEnum(o))
                .setDefaultValue(def)
                .setEnumNameProvider(e -> NailConfigScreen.enumName(o, (Enum<?>) e))
                .setTooltip(NailConfigScreen.tooltip(o))
                .setSaveConsumer(v -> pending.put(o, ((Enum<?>) v).name()))
                .build());
    }
}

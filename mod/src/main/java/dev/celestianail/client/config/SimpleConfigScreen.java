package dev.celestianail.client.config;

import dev.celestianail.NailConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 没装 Cloth Config 时的设置面板：原版控件，按分组排成两列，每改一项立刻生效（不用点保存）。
 * 联机时不是 OP，玩法设置的按钮是灰的。
 */
final class SimpleConfigScreen extends Screen {
    private final Screen parent;
    private int seenRevision;
    private final List<Header> headers = new ArrayList<>();

    private record Header(Component text, int x, int y) { }

    SimpleConfigScreen(Screen parent) {
        super(NailConfigScreen.title());
        this.parent = parent;
    }

    @Override
    protected void init() {
        clearWidgets();
        headers.clear();
        seenRevision = ClientConfigView.revision();
        int gap = 8, rowH = 22;
        int colW = Math.min(150, (width - 24 - 2 * gap) / 3);
        int left = width / 2 - colW - gap - colW / 2;
        // 三列：画面 / 打击 / 其他，生电机器 / 圣土化，灾变
        int[] colY = {44, 44, 44};
        for (String[] g : NailConfigScreen.GROUPS) {
            int col = NailConfigScreen.column(g[0]);
            int x = left + col * (colW + gap);
            headers.add(new Header(NailConfigScreen.group(g[0]), x, colY[col]));
            colY[col] += 12;
            for (int i = 1; i < g.length; i++) {
                AbstractWidget w = widget(NailConfig.option(g[i]), x, colY[col], colW);
                addRenderableWidget(w);
                colY[col] += rowH;
            }
            colY[col] += 6;
        }
        int bottom = Math.max(colY[0], Math.max(colY[1], colY[2])) + 6;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(width / 2 - 100, Math.min(height - 28, bottom), 200, 20).build());
    }

    private AbstractWidget widget(NailConfig.Option o, int x, int y, int w) {
        Tooltip tip = Tooltip.create(NailConfigScreen.tooltip(o));
        AbstractWidget out = switch (o.kind) {
            case BOOL -> CycleButton.booleanBuilder(Component.translatable("config.celestianail.on"), Component.translatable("config.celestianail.off"))
                    .withInitialValue(ClientConfigView.getBool(o))
                    .create(x, y, w, 20, NailConfigScreen.name(o), (b, v) -> ClientConfigView.set(o, String.valueOf(v)));
            case ENUM -> CycleButton.<Enum<?>>builder(e -> NailConfigScreen.enumName(o, e))
                    .withValues(Arrays.asList(o.values))
                    .withInitialValue(ClientConfigView.getEnum(o))
                    .create(x, y, w, 20, NailConfigScreen.name(o), (b, v) -> ClientConfigView.set(o, v.name()));
            case INT -> new IntSlider(o, x, y, w);
        };
        if (o.kind != NailConfig.Kind.INT) out.setTooltip(tip);
        out.active = ClientConfigView.canEdit(o);
        return out;
    }

    /** 整数滑条（按这一项的档位，百分比或格数）；威力项的提示里写着换算出来的坑多大、冲击波多远。 */
    private static final class IntSlider extends AbstractSliderButton {
        private final NailConfig.Option o;

        IntSlider(NailConfig.Option o, int x, int y, int w) {
            super(x, y, w, 20, Component.empty(), (ClientConfigView.getInt(o) - o.min) / (double) (o.max - o.min));
            this.o = o;
            updateMessage();
        }

        private int current() {
            int step = Math.max(1, o.step);
            int v = (int) Math.round((o.min + value * (o.max - o.min)) / (double) step) * step;
            return Math.max(o.min, Math.min(o.max, v));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.empty().append(NailConfigScreen.name(o)).append(": ").append(NailConfigScreen.value(o, current())));
            Component d = NailConfigScreen.detail(o, current());
            setTooltip(Tooltip.create(d == null ? NailConfigScreen.tooltip(o)
                    : Component.empty().append(NailConfigScreen.tooltip(o)).append("\n\n").append(d)));
        }

        @Override
        protected void applyValue() {
            ClientConfigView.set(o, String.valueOf(current()));
        }
    }

    @Override
    public void tick() {
        if (ClientConfigView.revision() != seenRevision) init();          // 服务器那边有人改了设置：刷新
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float pt) {
        renderBackground(g);
        g.drawCenteredString(font, title, width / 2, 14, 0xFFFFFF);
        Component note = NailConfigScreen.serverNote();
        if (note != null) g.drawCenteredString(font, note, width / 2, 28, 0xA0A0A0);
        for (Header h : headers) g.drawString(font, h.text(), h.x(), h.y(), 0xE0C878);
        super.render(g, mouseX, mouseY, pt);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}

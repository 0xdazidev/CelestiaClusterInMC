package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.network.SlateClosedPacket;
import dev.celestianail.sunmoon.SunMoonText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.PageButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * 《日月前事》的阅读界面：石板底（textures/gui/sun_moon_slate.png，和原版书一样大、文字区一样），字是淡金色的刻痕（右下压一道暗边）。
 * 文字来自 SunMoonText.forLanguage：config 里放了原文就显示原文，否则显示模组自带的转述。
 * 不暂停游戏（单人时暂停的话服务器时间不走，读了多久就算不出来）。合上时把最远翻到的页数发给服务器。
 */
public class SlateScreen extends Screen {
    private static final ResourceLocation BG = CelestiaNailMod.id("textures/gui/sun_moon_slate.png");
    private static final int TEXT_W = 114, LINES = 14, LINE_H = 9;
    private static final int TEXT = 0xFFEEDCA0, HEAD = 0xFFFFF2C4, SHADOW = 0xFF2A2E38, INDICATOR = 0xFFBAC2D1;

    private record Line(FormattedCharSequence text, int color, boolean center) { }

    private final List<List<Line>> pages = new ArrayList<>();
    private List<Line> cur;
    private int page, maxSeen;
    private PageButton forward, back;
    private boolean reported;

    public SlateScreen() {
        super(Component.translatable("item.celestianail.before_sun_and_moon"));
    }

    public static void open() {
        Minecraft.getInstance().setScreen(new SlateScreen());
    }

    @Override
    protected void init() {
        if (pages.isEmpty()) paginate();
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(width / 2 - 100, 196, 200, 20).build());
        int x = (width - 192) / 2;
        forward = addRenderableWidget(new PageButton(x + 116, 159, true, b -> turn(1), true));
        back = addRenderableWidget(new PageButton(x + 43, 159, false, b -> turn(-1), true));
        updateButtons();
    }

    /**
     * 排版：--- 换页，"## " 标题居中，空行分段，按 114 像素折行，每页 14 行。
     * 标题折成几行时各行尽量一样长（有逗号就在逗号后面断）；标题下面至少还能放两行正文，否则挪到下一页；
     * 段落第一行不单独压在页底、最后一行不单独跑到下一页。
     */
    private void paginate() {
        String text = SunMoonText.forLanguage(minecraft.getLanguageManager().getSelected());
        cur = new ArrayList<>();
        for (String raw : text.replace("\r", "").split("\n")) {
            String l = raw.strip();
            if (l.equals("---")) { newPage(); continue; }
            if (l.isEmpty()) {
                if (!cur.isEmpty()) put(new Line(FormattedCharSequence.EMPTY, TEXT, false));
                continue;
            }
            // 标题：英文用 "## "；中文原文每段开头是【鸽子衔枝之年】这样的一行，也当标题（居中、更亮）
            boolean head = l.startsWith("## ") || (l.startsWith("【") && l.endsWith("】") && l.length() <= 24);
            if (l.startsWith("## ")) l = l.substring(3).strip();
            boolean gap = l.matches("[.…·。]{1,6}");                // 原文缺失处的省略号：居中
            List<String> ls = head ? wrapBalanced(l) : wrap(l, TEXT_W);
            int room = LINES - cur.size(), n = ls.size();
            if (head) {
                if (!cur.isEmpty() && room < n + 2) newPage();
            } else if (n > room && room > 0) {
                if (room == 1 || (n - room == 1 && room == 2)) newPage();
                else if (n - room == 1) {
                    for (String s : ls.subList(0, room - 1)) put(line(s, TEXT, gap));
                    newPage();
                    ls = ls.subList(room - 1, n);
                }
            }
            for (String s : ls) put(line(s, head ? HEAD : TEXT, head || gap));
        }
        newPage();
        if (pages.isEmpty()) pages.add(List.of());
    }

    private static Line line(String s, int color, boolean center) {
        return new Line(Component.literal(s).getVisualOrderText(), color, center);
    }

    private void newPage() {
        if (!cur.isEmpty()) { pages.add(cur); cur = new ArrayList<>(); }
    }

    private void put(Line line) {
        if (cur.size() >= LINES) {
            newPage();
            if (line.text() == FormattedCharSequence.EMPTY) return;      // 新的一页不从空行开始
        }
        cur.add(line);
    }

    /** 句读、后引号、省略号、破折号不放行首；前引号不放行尾。 */
    private static final String NO_START = "，。、；：？！」』）》〉】”’…—·,.;:?!)";
    private static final String NO_END = "「『（《〈【“‘(";

    private static boolean hasHan(String l) {
        return l.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    /**
     * 折行。没有汉字的行用原版的折法（按空格）；有汉字的行按字折（原版按空格折，中文一整段没有空格，会在任意一个字后面断开，
     * 句号逗号常常落到行首）：一个字一个字往里放，放不下时如果下一个字是不能放行首的标点，就把这一行最后一个字也挪到下一行，和标点一起走。
     */
    private List<String> wrap(String l, int maxW) {
        List<String> out = new ArrayList<>();
        if (!hasHan(l)) {
            for (FormattedText t : font.getSplitter().splitLines(l, maxW, Style.EMPTY)) out.add(t.getString());
            return out;
        }
        int[] cps = l.codePoints().toArray();
        int start = 0;
        while (start < cps.length) {
            int end = start, w = 0;
            while (end < cps.length) {
                int cw = font.width(new String(cps, end, 1));
                if (w + cw > maxW && end > start) break;
                w += cw;
                end++;
            }
            if (end < cps.length) {
                int e = end;
                // 往回挪，直到断点后面那个字可以放行首、断点前面那个字可以放行尾（最多挪 3 个字，挪不动就硬断）
                while (e > start + 1 && e > end - 3
                        && (NO_START.indexOf(cps[e]) >= 0 || NO_END.indexOf(cps[e - 1]) >= 0)) e--;
                if (NO_START.indexOf(cps[e]) < 0 && NO_END.indexOf(cps[e - 1]) < 0) end = e;
            }
            out.add(new String(cps, start, end - start));
            start = end;
        }
        return out;
    }

    /** 标题折行：行数和普通折法一样，但各行尽量一样长；有逗号、而且在逗号后面断不多占行，就在逗号后面断。 */
    private List<String> wrapBalanced(String l) {
        List<String> plain = wrap(l, TEXT_W);
        int n = plain.size();
        if (n <= 1) return plain;
        for (String comma : new String[]{"，", ", "}) {
            int i = l.indexOf(comma);
            if (i <= 0) continue;
            String a = l.substring(0, i + 1).strip(), b = l.substring(i + comma.length()).strip();
            List<String> la = even(a, wrap(a, TEXT_W).size()), lb = even(b, wrap(b, TEXT_W).size());
            if (!b.isEmpty() && la.size() + lb.size() == n) {
                List<String> out = new ArrayList<>(la);
                out.addAll(lb);
                return out;
            }
        }
        return even(l, n);
    }

    /** 折成 n 行时最窄能折多窄：二分找最小的宽度，让折出来还是 n 行。 */
    private List<String> even(String l, int n) {
        if (n <= 1) return wrap(l, TEXT_W);
        int lo = Math.max(1, font.width(l) / n), hi = TEXT_W;
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (wrap(l, mid).size() <= n) hi = mid; else lo = mid + 1;
        }
        return wrap(l, lo);
    }

    public int pageCount() {
        return pages.size();
    }

    public void turn(int d) {
        page = Math.max(0, Math.min(pages.size() - 1, page + d));
        maxSeen = Math.max(maxSeen, page);
        updateButtons();
    }

    private void updateButtons() {
        if (forward != null) forward.visible = page < pages.size() - 1;
        if (back != null) back.visible = page > 0;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (super.keyPressed(key, scan, mods)) return true;
        if (key == 266) { turn(-1); return true; }          // Page Up
        if (key == 267) { turn(1); return true; }           // Page Down
        return false;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int x = (width - 192) / 2, y = 2;
        g.blit(BG, x, y, 0, 0, 192, 192);
        Component ind = Component.translatable("book.pageIndicator", page + 1, Math.max(pages.size(), 1));
        g.drawString(font, ind, x + 144 - font.width(ind), 18, INDICATOR, false);
        List<Line> lines = pages.get(page);
        for (int i = 0; i < lines.size(); i++) {
            Line ln = lines.get(i);
            int lx = x + 36 + (ln.center() ? (TEXT_W - font.width(ln.text())) / 2 : 0);
            int ly = 32 + i * LINE_H;
            g.drawString(font, ln.text(), lx + 1, ly + 1, SHADOW, false);
            g.drawString(font, ln.text(), lx, ly, ln.color(), false);
        }
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        super.removed();
        if (reported) return;
        reported = true;
        NailNetwork.CHANNEL.sendToServer(new SlateClosedPacket(maxSeen + 1, pages.size()));
    }
}

package dev.celestianail.sunmoon;

import dev.celestianail.CelestiaNailMod;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 《日月前事》的文字：石板上显示的内容、聊天比对用的"参考文本"，以及把一段文字切成可比对的字块（客户端、服务器共用，不碰客户端类）。
 * <p>
 * 模组里只带自己写的转述（assets/celestianail/sun_moon/zh_cn.txt、en_us.txt）和一张专有名词表（keywords.txt）——原文是米哈游的文字，不打包进来。
 * 想看原文、或者让聊天里念原文也能被逐字认出来：把原文贴进 config/celestianail/sun_moon/ 下的 .txt（zh_cn.txt / en_us.txt 会替换石板上对应语言的内容，
 * 其余任意文件名都只当参考文本，繁体、别的译本都可以放）。
 * <p>
 * 文本格式：单独一行 {@code ---} 换页；{@code ## } 开头的是标题（居中、更亮）；空行分段。
 */
public final class SunMoonText {
    private static final String RES = "/assets/celestianail/sun_moon/";
    private static Map<Integer, Integer> t2s;

    private SunMoonText() { }

    public static Path configDir() {
        return FMLPaths.CONFIGDIR.get().resolve("celestianail").resolve("sun_moon");
    }

    /** 第一次用时建好 config 目录和说明文件。 */
    public static void ensureConfigDir() {
        Path dir = configDir();
        try {
            Files.createDirectories(dir);
            Path readme = dir.resolve("README.txt");
            if (!Files.exists(readme)) {
                Files.writeString(readme, """
                        《日月前事》石板的文字 / Text of the "Before Sun and Moon" slate

                        模组自带的是转述，不是原文。把原文贴进这个目录：
                          zh_cn.txt  —— 中文界面时石板显示它（zh_tw.txt 同理）
                          en_us.txt  —— 英文界面时石板显示它
                          其他任意 .txt —— 只用来比对聊天（繁体、别的译本都可以放），这个说明文件除外
                        聊天里念出的片段会和这里所有文件逐字比对：念得越长、累计越全，越容易招来天钉（仍然是小概率）。
                        格式：直接把原文整段复制进来就行（太长会自动分页，【……】这样的一行会当成标题）；
                        也可以自己用单独一行 --- 换页、"## " 开头写标题。文件用 UTF-8 编码。
                        改完以后重进世界，或者执行 /celestianail sunmoon reload。

                        The mod only ships a retelling. Paste the original text here:
                          en_us.txt / zh_cn.txt — shown on the slate for that language
                          any other .txt — only used to recognise recitations in chat (other translations welcome)
                        Format: a line with just --- starts a new page; lines starting with "## " are headings. UTF-8.
                        """, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            CelestiaNailMod.LOG.warn("Sun-moon slate: cannot create {}: {}", dir, e.toString());
        }
    }

    /** 石板上显示的文字：config 里对应语言的原文优先，没有就用模组自带的转述（中文系统用中文，其余用英文）。 */
    public static String forLanguage(String lang) {
        lang = lang == null ? "en_us" : lang.toLowerCase(Locale.ROOT);
        boolean zh = lang.startsWith("zh");
        for (String name : zh ? List.of(lang, "zh_cn") : List.of(lang, "en_us")) {
            String s = readConfig(name + ".txt");
            if (s != null && !s.isBlank()) return s;
        }
        String s = readResource(zh ? "zh_cn.txt" : "en_us.txt");
        return s == null ? "" : s;
    }

    /** 聊天比对用的全文参考：自带的两篇转述 + config 目录里所有 .txt（README 除外）。 */
    public static List<Map.Entry<String, String>> referenceTexts() {
        List<Map.Entry<String, String>> out = new ArrayList<>();
        for (String n : List.of("zh_cn.txt", "en_us.txt")) {
            String s = readResource(n);
            if (s != null) out.add(Map.entry("builtin/" + n, s));
        }
        Path dir = configDir();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> files = Files.list(dir)) {
                files.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt"))
                        .filter(p -> !p.getFileName().toString().equalsIgnoreCase("README.txt"))
                        .sorted()
                        .forEach(p -> {
                            try {
                                String s = Files.readString(p, StandardCharsets.UTF_8);
                                if (!s.isBlank()) out.add(Map.entry("config/" + p.getFileName(), s));
                            } catch (IOException e) {
                                CelestiaNailMod.LOG.warn("Sun-moon slate: cannot read {}: {}", p, e.toString());
                            }
                        });
            } catch (IOException e) {
                CelestiaNailMod.LOG.warn("Sun-moon slate: cannot list {}: {}", dir, e.toString());
            }
        }
        return out;
    }

    /** 专有名词表：每组若干种说法。 */
    public static List<List<String>> keywordGroups() {
        List<List<String>> out = new ArrayList<>();
        String s = readResource("keywords.txt");
        if (s == null) return out;
        for (String line : s.split("\n")) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            List<String> g = new ArrayList<>();
            for (String a : line.split("\\|")) if (!a.isBlank()) g.add(a.strip());
            if (!g.isEmpty()) out.add(g);
        }
        return out;
    }

    private static String readConfig(String name) {
        Path p = configDir().resolve(name);
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            CelestiaNailMod.LOG.warn("Sun-moon slate: cannot read {}: {}", p, e.toString());
            return null;
        }
    }

    static String readResource(String name) {
        try (InputStream in = SunMoonText.class.getResourceAsStream(RES + name)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    // ---- 切字块 ----

    private static synchronized Map<Integer, Integer> t2s() {
        if (t2s != null) return t2s;
        Map<Integer, Integer> m = new HashMap<>();
        String s = readResource("t2s.txt");
        if (s != null) {
            for (String line : s.split("\n")) {
                if (line.startsWith("#")) continue;
                int[] cps = line.strip().codePoints().toArray();
                for (int i = 0; i + 1 < cps.length; i += 2) m.put(cps[i], cps[i + 1]);
            }
        }
        t2s = m;
        return m;
    }

    /** 标题、换页这些排版记号不算正文。 */
    public static String stripMarkup(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n")) {
            String l = line.strip();
            if (l.equals("---")) continue;
            if (l.startsWith("## ")) l = l.substring(3);
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    /**
     * 把文字切成字块：汉字一个字一块（繁体先转成简体），拉丁字母 / 数字连成的词一个词一块（转小写），标点和空格都丢掉。
     * 汉字块就是它的码点（正数），词块是词的哈希并把最高位置 1（负数），两种不会撞。
     */
    public static int[] tokens(String text) {
        Map<Integer, Integer> map = t2s();
        List<Integer> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        text.codePoints().forEach(cp -> {
            Integer simp = map.get(cp);
            if (simp != null) cp = simp;
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                flush(word, out);
                out.add(cp);
            } else if (Character.isLetterOrDigit(cp)) {
                word.appendCodePoint(Character.toLowerCase(cp));
            } else {
                flush(word, out);
            }
        });
        flush(word, out);
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    private static void flush(StringBuilder word, List<Integer> out) {
        if (word.length() == 0) return;
        out.add(word.toString().hashCode() | Integer.MIN_VALUE);
        word.setLength(0);
    }

    /** 字块的分量：汉字 1，词 1.25（四个词 ≈ 五个汉字）。 */
    public static double weight(int token) {
        return token < 0 ? 1.25 : 1.0;
    }
}

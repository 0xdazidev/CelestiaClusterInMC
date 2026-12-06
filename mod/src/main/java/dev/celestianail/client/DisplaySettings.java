package dev.celestianail.client;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 建窗口之前就要知道的显示设置（WindowRetinaMixin 用）：这时 Forge 的配置系统还没起来，只能自己读 config/celestianail-display.properties。
 * <ul>
 * <li>halfResolution（默认 true）：苹果视网膜屏上不按 2 倍像素渲染，帧率高很多、画面糊一点。别的系统上这个提示没有作用。</li>
 * </ul>
 * 系统属性 celestianail.halfres=true/false 优先（自动测试默认保持 2 倍，截图分辨率和以前一致；量帧率时用 NAIL_HALFRES 打开）。
 */
public final class DisplaySettings {
    private static Boolean half;

    private DisplaySettings() { }

    public static boolean halfResolution() {
        if (half != null) return half;
        String prop = System.getProperty("celestianail.halfres", "");
        if (prop.equals("true") || prop.equals("false")) return half = Boolean.parseBoolean(prop);
        if (!System.getProperty("celestianail.autotest", "false").equals("false")) return half = false;
        Path file = Path.of("config", "celestianail-display.properties");
        Properties p = new Properties();
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
            } else {
                Files.createDirectories(file.getParent());
                try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                    w.write("# Celestia Nail display settings (read before the game window is created; restart the game after changing)\n");
                    w.write("# halfResolution=true: on Apple Retina screens render at the window size in points instead of 2x pixels\n");
                    w.write("#   (much higher frame rate, slightly softer image). No effect on other systems.\n");
                    w.write("halfResolution=true\n");
                }
            }
        } catch (IOException ignored) { }
        return half = Boolean.parseBoolean(p.getProperty("halfResolution", "true").trim());
    }
}

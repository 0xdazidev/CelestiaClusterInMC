package dev.celestianail.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.celestianail.client.DisplaySettings;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 苹果视网膜屏上不按 2 倍像素渲染（2026-11-24 用户：卡，"不让它以四倍分辨率渲染"）。
 * <p>
 * GLFW 在 macOS 上默认给窗口开 2 倍的帧缓冲（GLFW_COCOA_RETINA_FRAMEBUFFER），Studio Display 上 2048×1152 点的全屏实际画 4096×2304 像素，
 * 是 1080p 的 4.5 倍。原版没有开关，Fabric 有 retiNO 这个模组做这件事，Forge 1.20.1 没有，所以自己来：
 * 原版在 Window 的构造函数里先 glfwDefaultWindowHints、设几个提示，然后经 Forge 的 ImmediateWindowHandler.setupMinecraftWindow 建窗口，
 * 在建窗口之前补一个"不要 2 倍帧缓冲"的提示。画面按点数渲染、由系统放大到屏幕上（会糊一点，像素少了 3/4）。
 * 开关在 config/celestianail-display.properties（窗口建出来的时候 Forge 的配置还没读，只能自己读文件），见 {@link DisplaySettings}。
 * Forge 的早期加载窗口（fml.toml 的 earlyWindowControl）开着的话窗口是 Forge 先建好的，这个提示不起作用；本工程里它是关着的。
 */
@Mixin(Window.class)
public abstract class WindowRetinaMixin {
    /** Forge 1.20.1 的首个窗口提示在默认提示重置之后，Oculus 和 Embeddium 分别包装这两侧的调用。 */
    @Redirect(method = "<init>", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lorg/lwjgl/glfw/GLFW;glfwWindowHint(II)V"))
    private void celestianail$applyRetinaHint(int hint, int value) {
        GLFW.glfwWindowHint(hint, value);
        if (!System.getProperty("celestianail.autotest", "false").equals("false")) {
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUS_ON_SHOW, GLFW.GLFW_FALSE);
        }
        if (DisplaySettings.halfResolution()) {
            GLFW.glfwWindowHint(GLFW.GLFW_COCOA_RETINA_FRAMEBUFFER, GLFW.GLFW_FALSE);
            org.slf4j.LoggerFactory.getLogger("celestianail").info("Retina framebuffer off: rendering at window size in points (half resolution on HiDPI screens)");
        }
    }
}

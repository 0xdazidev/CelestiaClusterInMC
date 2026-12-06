package dev.celestianail.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.celestianail.CelestiaNailMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 开发用录像（只在自动测试里用，DevAutoTest 的 rec / recStop 步骤控制）。
 * <p>
 * 画面：每帧画完（RenderTickEvent END：世界和 GUI 都画进主画面了、还没贴到窗口上）从主画面读像素，交给 ffmpeg 编成 mp4。
 * 读像素分三步流水：这一帧先在显卡上整块拷到 4 个槽之一，两帧后再从那个槽读进 PBO，再过两帧映射出来，CPU 不用干等这一帧画完。按墙上时钟出固定帧率：
 * 游戏帧率高于输出帧率就丢帧、低于就重复上一帧（和 OBS 一样），所以视频里的时间和真实时间一致。
 * 不依赖屏幕录制：窗口被挡住、屏幕睡着都不影响（以前用 macOS screencapture 录窗口区域，会录进别的东西）。
 * <p>
 * 声音：测试客户端几乎静音、系统声音也录不下来，所以每帧把正在播放的声音（哪个文件、音量、音高、位置）和听者的位置、朝向
 * 记到 <片段>.sounds.txt，tools/dev/mix_reel_audio.py 按它离线混出音轨。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class DevRecorder {
    private static final boolean ENABLED = !System.getProperty("celestianail.autotest", "false").equals("false");
    private static final int NPBO = 4, POOL = 24;
    private static final String[] FFMPEG = {"/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "ffmpeg"};

    private static int[] pbo;
    private static final long[] pboTime = new long[NPBO];
    private static final boolean[] pboFull = new boolean[NPBO];
    private static int pboW, pboH, pboIdx;
    private static long frameStart;
    private static volatile Clip clip;

    private DevRecorder() { }

    private record Frame(ByteBuffer buf, long t) { }

    private static final class Clip {
        final String name;
        final int fps, w, h;
        final Process ff;
        final OutputStream out;
        final ArrayBlockingQueue<Frame> queue = new ArrayBlockingQueue<>(POOL);
        final ArrayBlockingQueue<ByteBuffer> pool = new ArrayBlockingQueue<>(POOL);
        final PrintWriter sound;
        final long t0 = System.nanoTime();
        volatile boolean closing;
        volatile long stopAt = Long.MAX_VALUE;
        Thread writer;
        int rendered, dropped, written, dups;
        final Map<SoundInstance, Integer> ids = new IdentityHashMap<>();
        final Map<Integer, String> last = new java.util.HashMap<>();
        long lastListener;              // 0 = 还没写过
        long firstCapture;              // 第一次读像素的那一帧 = 写线程的 t0

        Clip(String name, int fps, int w, int h, Process ff, PrintWriter sound) {
            this.name = name; this.fps = fps; this.w = w; this.h = h; this.ff = ff; this.out = ff.getOutputStream(); this.sound = sound;
            for (int i = 0; i < POOL; i++) pool.add(ByteBuffer.allocateDirect(w * h * 4));
        }

        double sec(long nanos) { return (nanos - t0) / 1e9; }
    }

    public static boolean recording() { return clip != null; }

    /**
     * 录像时的界面：0 = 不管（原样），1 = 干净（只留望远镜、冻伤、暗角之类画面效果和本模组的覆盖层，去掉快捷栏、准星、手），
     * 2 = 生存（再留下血条、饥饿、快捷栏，看得出在掉血 / 冻僵），3 = 干净 + 快捷栏上方的提示文字，
     * 4 = 玩家自己的视角（快捷栏、准星、手、聊天栏都留着，只去掉提示弹窗和着火画面：拍读石板、聊天里念），5 = 干净 + 聊天栏。
     * 录像时 hideGui 要关着，否则望远镜和冲击帧这些覆盖层也一起没了。
     */
    public static volatile int hud = 0;
    private static final java.util.Set<String> KEEP_CLEAN = java.util.Set.of("spyglass", "vignette", "frostbite", "portal", "helmet");
    /** 3 = 干净 + 快捷栏上方的提示文字（拍鬼打墙时要看得见"背对着天钉是走不出这片雾的"）。 */
    private static final java.util.Set<String> KEEP_HINT = java.util.Set.of("spyglass", "vignette", "frostbite", "portal", "helmet", "record_overlay");
    private static final java.util.Set<String> KEEP_CHAT = java.util.Set.of("spyglass", "vignette", "frostbite", "portal", "helmet", "chat_panel");
    private static final java.util.Set<String> KEEP_SURVIVAL = java.util.Set.of("spyglass", "vignette", "frostbite", "portal", "helmet",
            "hotbar", "player_health", "food_level", "armor_level", "air_level", "experience_bar", "mount_health");

    @SubscribeEvent
    public static void onOverlay(net.minecraftforge.client.event.RenderGuiOverlayEvent.Pre event) {
        if (!ENABLED || hud == 0 || hud == 4) return;
        var id = event.getOverlay().id();
        if (!id.getNamespace().equals("minecraft")) return;      // 本模组（冲击帧、圣土透镜等）和别的模组的覆盖层照常画
        if (!(hud == 1 ? KEEP_CLEAN : hud == 3 ? KEEP_HINT : hud == 5 ? KEEP_CHAT : KEEP_SURVIVAL).contains(id.getPath())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onHand(net.minecraftforge.client.event.RenderHandEvent event) {
        if (ENABLED && hud != 0 && hud != 4) event.setCanceled(true);
    }

    /** 录像时去掉第一人称的着火画面（挡住半个画面）。 */
    @SubscribeEvent
    public static void onScreenEffect(net.minecraftforge.client.event.RenderBlockScreenEffectEvent event) {
        if (ENABLED && hud != 0 && event.getOverlayType() == net.minecraftforge.client.event.RenderBlockScreenEffectEvent.OverlayType.FIRE)
            event.setCanceled(true);
    }

    /** 录像时右上角不弹提示（"解锁新配方"之类）。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (ENABLED && hud != 0 && event.phase == TickEvent.Phase.END) Minecraft.getInstance().getToasts().clear();
    }

    /** 开始录一个片段：run/recordings/<name>.mp4（已经在录就先结束上一个）。 */
    public static void start(String name, int fps) {
        if (!ENABLED) return;
        stop();
        Minecraft mc = Minecraft.getInstance();
        RenderTarget rt = mc.getMainRenderTarget();
        int w = rt.width & ~1, h = rt.height & ~1;   // yuv420p 要偶数
        try {
            File dir = new File(mc.gameDirectory, "recordings");
            Files.createDirectories(dir.toPath());
            Path mp4 = dir.toPath().resolve(name + ".mp4");
            String ffmpeg = FFMPEG[FFMPEG.length - 1];
            for (String f : FFMPEG) if (new File(f).canExecute()) { ffmpeg = f; break; }
            ProcessBuilder pb = new ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "warning", "-y",
                    "-f", "rawvideo", "-pix_fmt", "bgra", "-s", w + "x" + h, "-framerate", String.valueOf(fps), "-i", "-",
                    "-vf", "vflip", "-c:v", "h264_videotoolbox", "-b:v", "60M", "-maxrate", "90M", "-bufsize", "120M",
                    "-pix_fmt", "yuv420p", "-movflags", "+faststart", mp4.toString());
            pb.redirectErrorStream(true);
            pb.redirectOutput(dir.toPath().resolve(name + ".ffmpeg.log").toFile());
            Process ff = pb.start();
            PrintWriter snd = new PrintWriter(Files.newBufferedWriter(dir.toPath().resolve(name + ".sounds.txt")));
            snd.printf(Locale.ROOT, "# clip %s fps %d size %dx%d%n", name, fps, w, h);
            Clip c = new Clip(name, fps, w, h, ff, snd);
            c.writer = new Thread(() -> writeLoop(c), "celestianail-recorder");
            c.writer.setDaemon(true);
            c.writer.start();
            clip = c;
            lastCapture = 0;
            java.util.Arrays.fill(pboFull, false);
            java.util.Arrays.fill(readIssued, false);
            CelestiaNailMod.LOG.info("AUTOTEST rec start {} {}x{} @{} -> {} (game fps before {})", name, w, h, fps, mp4, mc.getFps());
        } catch (IOException ex) {
            CelestiaNailMod.LOG.error("AUTOTEST rec start failed", ex);
        }
    }

    /** 结束当前片段（等 ffmpeg 写完文件）。 */
    public static void stop() {
        Clip c = clip;
        if (c == null) return;
        clip = null;
        c.stopAt = System.nanoTime();
        c.closing = true;
        try {
            c.writer.join(20000);
            c.out.close();
            c.ff.waitFor(60, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException ex) {
            CelestiaNailMod.LOG.error("AUTOTEST rec stop", ex);
        }
        c.sound.close();
        double len = c.sec(c.stopAt);
        CelestiaNailMod.LOG.info("AUTOTEST rec stop {} {}s: game frames {} ({} fps), dropped {}, video frames {}, repeated {}",
                c.name, String.format(Locale.ROOT, "%.1f", len), c.rendered, String.format(Locale.ROOT, "%.1f", c.rendered / Math.max(0.1, len)),
                c.dropped, c.written, c.dups);
    }

    /** 写线程：固定帧率，输出时刻 t0 + k/fps 用不晚于它的最新一帧。 */
    private static void writeLoop(Clip c) {
        long step = 1_000_000_000L / c.fps;
        long next = Long.MIN_VALUE;
        Frame prev = null;
        byte[] arr = new byte[c.w * c.h * 4];
        Frame inArr = null;
        try {
            while (true) {
                Frame f = c.queue.poll(50, TimeUnit.MILLISECONDS);
                if (f == null) {
                    if (c.closing && c.queue.isEmpty()) break;
                    continue;
                }
                if (prev == null) { prev = f; next = f.t; continue; }
                while (next < f.t) {
                    if (inArr != prev) { prev.buf.rewind(); prev.buf.get(arr); inArr = prev; } else c.dups++;
                    c.out.write(arr);
                    c.written++;
                    next += step;
                }
                prev.buf.clear();
                c.pool.offer(prev.buf);
                prev = f;
            }
            if (prev != null) {
                long end = Math.max(prev.t + step, c.stopAt);
                while (next < end) {
                    if (inArr != prev) { prev.buf.rewind(); prev.buf.get(arr); inArr = prev; } else c.dups++;
                    c.out.write(arr);
                    c.written++;
                    next += step;
                }
            }
        } catch (IOException | InterruptedException ex) {
            CelestiaNailMod.LOG.error("AUTOTEST rec writer", ex);
        }
    }

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (!ENABLED) return;
        if (event.phase == TickEvent.Phase.START) {
            long now = System.nanoTime();
            if (prevFrameStart != 0) frameDt = frameDt * 0.8 + Math.min(100e6, now - prevFrameStart) * 0.2;
            prevFrameStart = now;
            frameStart = now;
            return;
        }
        Clip c = clip;
        if (c == null) return;
        try {
            capture(c);
            logSounds(c, frameStart);
        } catch (RuntimeException ex) {
            CelestiaNailMod.LOG.error("AUTOTEST rec capture", ex);
            stop();
        }
    }

    /**
     * 用不上的帧不读（读像素很贵）。写线程给输出时刻 t0 + k/fps 用"不晚于它的最新一帧"，所以一帧只有在它和下一帧之间夹着输出时刻时才会被用上；
     * 下一帧什么时候来用最近的帧间隔估计（frameDt）。第一次读的那一帧就是 t0。
     */
    private static long lastCapture, prevFrameStart;
    private static double frameDt = 16e6;

    private static void capture(Clip c) {
        long step = 1_000_000_000L / c.fps;
        if (lastCapture != 0) {
            long k = (frameStart - c.firstCapture + step - 1) / step;          // 不早于这一帧的第一个输出时刻
            long slot = c.firstCapture + k * step;
            if (slot > frameStart + frameDt * 1.5) return;                      // 下一帧来之前（帧间隔会抖，放宽到 1.5 倍）没有输出时刻：用不上
        } else c.firstCapture = frameStart;
        lastCapture = frameStart;
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        if ((rt.width & ~1) != c.w || (rt.height & ~1) != c.h) return;   // 录的时候窗口大小变了：跳过
        int size = c.w * c.h * 4;
        if (pbo == null || pboW != c.w || pboH != c.h) allocate(c.w, c.h, size);
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        if (scissor) GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
        int sl = pboIdx;
        // 1) 这个槽四帧前拷出来、两帧前发了读取的那一帧：现在映射出来（早就传完了，不用等）
        if (readIssued[sl]) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[sl]);
            ByteBuffer m = GL30.glMapBufferRange(GL21.GL_PIXEL_PACK_BUFFER, 0, size, GL30.GL_MAP_READ_BIT);
            if (m != null) {
                ByteBuffer dst = c.pool.poll();
                if (dst != null) {
                    dst.clear();
                    dst.put(m);
                    dst.flip();
                    if (!c.queue.offer(new Frame(dst, pboTime[sl]))) { c.pool.offer(dst); c.dropped++; }
                } else c.dropped++;
                GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
            }
            readIssued[sl] = false;
        }
        // 2) 这一帧在显卡上整块拷到这个槽自己的帧缓冲（异步，不等）
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, rt.frameBufferId);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fbo[sl]);
        GL30.glBlitFramebuffer(0, 0, c.w, c.h, 0, 0, c.w, c.h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        pboTime[sl] = frameStart;
        pboFull[sl] = true;
        c.rendered++;
        // 3) 两帧前拷好的那个槽：从它的帧缓冲读进 PBO（那次拷贝早做完了，这里不会卡住等这一帧画完）
        int rd = (sl + NPBO - 2) % NPBO;
        if (pboFull[rd] && !readIssued[rd]) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo[rd]);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[rd]);
            GL11.glReadPixels(0, 0, c.w, c.h, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, 0L);
            readIssued[rd] = true;
            pboFull[rd] = false;
        }
        pboIdx = (pboIdx + 1) % NPBO;
        if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPack);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
    }

    private static int[] fbo, rbo;
    private static final boolean[] readIssued = new boolean[NPBO];

    /** 每个槽一个帧缓冲（颜色用渲染缓冲，不碰原版缓存的贴图绑定）和一个 PBO。 */
    private static void allocate(int w, int h, int size) {
        if (pbo != null) { GL15.glDeleteBuffers(pbo); GL30.glDeleteFramebuffers(fbo); GL30.glDeleteRenderbuffers(rbo); }
        pbo = new int[NPBO]; fbo = new int[NPBO]; rbo = new int[NPBO];
        GL15.glGenBuffers(pbo);
        GL30.glGenFramebuffers(fbo);
        GL30.glGenRenderbuffers(rbo);
        int prevPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevFb = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        int prevRb = GL11.glGetInteger(GL30.GL_RENDERBUFFER_BINDING);
        for (int k = 0; k < NPBO; k++) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[k]);
            GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, size, GL15.GL_STREAM_READ);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, rbo[k]);
            GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL11.GL_RGBA8, w, h);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo[k]);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL30.GL_RENDERBUFFER, rbo[k]);
        }
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPack);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, prevRb);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFb);
        pboW = w; pboH = h; pboIdx = 0;
        java.util.Arrays.fill(pboFull, false);
        java.util.Arrays.fill(readIssued, false);
    }

    // ---- 声音 ----

    private static java.lang.reflect.Field fEngine, fChannels;

    @SuppressWarnings("unchecked")
    private static Map<SoundInstance, ?> playing(Minecraft mc) {
        try {
            if (fEngine == null) {
                fEngine = net.minecraft.client.sounds.SoundManager.class.getDeclaredField("soundEngine");
                fEngine.setAccessible(true);
                fChannels = net.minecraft.client.sounds.SoundEngine.class.getDeclaredField("instanceToChannel");
                fChannels.setAccessible(true);
            }
            return (Map<SoundInstance, ?>) fChannels.get(fEngine.get(mc.getSoundManager()));
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    /**
     * 每帧：听者（位置、朝前、朝上，最多每 50 ms 一行）、新出现的声音（S 行：编号、文件、类别、循环、相对、衰减、衰减距离）、
     * 声音的音量 / 音高 / 位置（V 行，变了才写）、停了的声音（E 行）。时间是片段开头起的秒数（这一帧开始画的时刻）。
     */
    private static void logSounds(Clip c, long now) {
        Minecraft mc = Minecraft.getInstance();
        var cam = mc.gameRenderer.getMainCamera();
        double t = c.sec(now);
        PrintWriter w = c.sound;
        if (c.lastListener == 0 || now - c.lastListener >= 50_000_000L) {
            var p = cam.getPosition();
            var f = cam.getLookVector();
            var u = cam.getUpVector();
            w.printf(Locale.ROOT, "L %.3f %.2f %.2f %.2f %.4f %.4f %.4f %.4f %.4f %.4f%n", t, p.x, p.y, p.z, f.x(), f.y(), f.z(), u.x(), u.y(), u.z());
            c.lastListener = now;
        }
        Map<SoundInstance, ?> m = playing(mc);
        if (m == null) return;
        java.util.Set<Integer> alive = new java.util.HashSet<>();
        for (SoundInstance s : m.keySet()) {
            Integer id = c.ids.get(s);
            if (id == null) {
                Sound snd = s.getSound();
                if (snd == null) continue;
                id = c.ids.size() + 1;
                c.ids.put(s, id);
                w.printf(Locale.ROOT, "S %.3f %d %s %s %s %s %s %d%n", t, id, snd.getPath(), s.getSource().getName(), s.isLooping(), s.isRelative(),
                        s.getAttenuation().name(), snd.getAttenuationDistance());
            }
            alive.add(id);
            String v = String.format(Locale.ROOT, "%.3f %.3f %.1f %.1f %.1f", s.getVolume(), s.getPitch(), s.getX(), s.getY(), s.getZ());
            if (!v.equals(c.last.get(id))) {
                w.printf(Locale.ROOT, "V %.3f %d %s%n", t, id, v);
                c.last.put(id, v);
            }
        }
        for (var it = c.last.keySet().iterator(); it.hasNext(); ) {
            int id = it.next();
            if (!alive.contains(id)) { w.printf(Locale.ROOT, "E %.3f %d%n", t, id); it.remove(); }
        }
    }
}

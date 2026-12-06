package dev.celestianail.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.render.SanctifiedZoneRenderer;
import dev.celestianail.sanct.SanctifiedWorld;
import dev.celestianail.sanct.SanctifiedZones;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 「圣土化」的屏幕效果，照参考视频（走进圣土化区域之后）：像隔着一层起伏的水波 / 融化的冰看出去——
 * <ol>
 *   <li>中间清楚；边缘的画面被平滑地扭曲（水波纹似的折射，没有锐利的棱角），三原色错开一点，上面浮着几道平滑弯曲的细亮光线（焦散）
 *       和偶尔一段沿大弧线的彩虹，整个边缘蒙着一层不规则的、偏暖的乳白强光，都慢慢流动
 *       （着色器 shaders/core/sanct_lens.fsh，对这一帧世界画面本身做，在任何界面之前）；</li>
 *   <li>边缘四处闪着小光点和四角星；</li>
 *   <li>刚踏进去：轻微白闪一下，屏幕上方提示「「圣土化」区域十分危险，请勿靠近」；待得越久（状态等级越高、血越少）清楚的范围越小、
 *       折射越狠、越白；每升一级白闪一下，倒下时全屏白闪；离开后一两秒内恢复。</li>
 * </ol>
 * 在荒漠化的地面上挂的是轻度圣土化：只有很淡的一圈边缘折射，不提示、不白闪。
 * 另外：带着这个状态时，血条上的爱心换成白色、中间一个凯尔特三角（覆盖在原版红心的填充部分上，原版的外框、抖动、闪烁照旧）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class SanctifiedOverlay {
    private static final ResourceLocation SPARKLE = CelestiaNailMod.id("textures/fx/sanct_sparkle.png");
    private static final ResourceLocation GLINT = CelestiaNailMod.id("textures/fx/sanct_glint.png");
    private static final ResourceLocation HEARTS = CelestiaNailMod.id("textures/gui/sanct_hearts.png");

    /** 透镜着色器（ClientSetup 注册）。 */
    public static ShaderInstance lensShader;
    private static TextureTarget sceneCopy;

    private SanctifiedOverlay() { }

    // ---- 状态（客户端 tick 里更新，画的时候按帧间插值） ----
    private static float intensity, prevIntensity;
    private static float flash, prevFlash;
    private static boolean wasActive, deathFlashed, wasPatch;
    private static int lastAmp = -1;
    private static double inside;
    /** 提示文字出现以来的 tick 数；≥ WARN_TICKS 不画。 */
    private static int warnTicks = 1000;
    private static final int WARN_TICKS = 80;

    private static final class Spark {
        float x, y, size, age, life;
        boolean glint;
    }

    private static final List<Spark> SPARKS = new ArrayList<>();
    private static final RandomSource RND = RandomSource.create();

    public static boolean active(Player p) {
        return p != null && p.hasEffect(CelestiaNailMod.SANCTIFIED.get());
    }

    /** 清楚区域的半径（以半个屏幕高为 1，横向再乘 1.18）。和着色器里的 R0 一致。 */
    private static float clearRadius(float I) {
        return Mth.lerp(Mth.clamp(I, 0f, 1f), 1.28f, 0.50f);
    }

    /** 玩家此刻站在圣土块上（客户端按同一套布局自己算，和服务器的判定一样）。 */
    static boolean inPatch(Minecraft mc, Player p) {
        ClientLevel level = mc.level;
        int bx = p.getBlockX(), bz = p.getBlockZ();
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (!e.hasAnomaly()) continue;
            double t = ClientNails.anomalySeconds(e, level, 0);
            if (t < SanctifiedZones.START) continue;
            double k = dev.celestianail.client.config.ClientConfigView.tuning().sanct();
            if (Math.hypot(p.getX() - e.x(), p.getZ() - e.z()) > SanctifiedZones.frontRadius(t, k) + 40) continue;
            SanctifiedZones.Patch pa = SanctifiedZones.layout(e.id(), e.x(), e.z(), k).at(bx, bz, t);
            if (pa == null) continue;
            int gy = SanctifiedZoneRenderer.ground(level, bx, bz);
            if (gy != Integer.MIN_VALUE && p.getY() >= gy - pa.depth && p.getY() <= gy + pa.maxHeight) return true;
        }
        return false;
    }

    /** 玩家脚下的荒漠化程度。 */
    static double stageHere(Minecraft mc, Player p) {
        double v = 0;
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (!e.hasAnomaly()) continue;
            double t = ClientNails.anomalySeconds(e, mc.level, 0);
            double d = Math.hypot(p.getX() - e.x(), p.getZ() - e.z());
            v = Math.max(v, SanctifiedWorld.stage(SanctifiedWorld.seed(e.id()), p.getBlockX(), p.getBlockZ(),
                    d / dev.celestianail.client.config.ClientConfigView.tuning().sanct(), t));
        }
        return v;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        prevIntensity = intensity;
        prevFlash = flash;
        if (player == null || mc.level == null) {
            intensity = prevIntensity = flash = prevFlash = 0;
            wasActive = false;
            SPARKS.clear();
            return;
        }
        if (mc.isPaused()) return;
        MobEffectInstance inst = player.getEffect(CelestiaNailMod.SANCTIFIED.get());
        boolean on = inst != null;
        // 圣土块里是完整的效果；荒漠上是轻度的。附近根本没有出现异象的天钉（比如用指令直接给的状态）也按圣土块算
        boolean patch = on && (inPatch(mc, player) || !ClientNails.anyAnomaly() || inst.getAmplifier() > 0);
        float target = 0;
        if (on && patch) {
            int amp = inst.getAmplifier();
            if (!wasActive || !wasPatch) {
                inside = 0;
                flash = Math.max(flash, 0.45f);
                warnTicks = 0;
                lastAmp = amp;
            }
            if (amp > lastAmp) {
                flash = Math.max(flash, 0.35f + 0.1f * amp);
                lastAmp = amp;
            }
            inside += 0.05;
            float hurt = 1f - Mth.clamp(player.getHealth() / Math.max(1f, player.getMaxHealth()), 0f, 1f);
            target = Mth.clamp(0.30f + 0.20f * amp + 0.03f * (float) Math.min(inside, 3.0) + 0.15f * hurt, 0f, 1f);
        } else if (on) {
            target = stageHere(mc, player) >= 3.6 ? 0.22f : 0.14f;
        }
        float rate = target > intensity ? 0.10f : 0.045f;
        intensity += (target - intensity) * rate;
        if (intensity < 0.002f && target == 0) intensity = 0;
        // 倒下：全屏白闪
        if (player.isDeadOrDying()) {
            if (!deathFlashed && (on || intensity > 0.05f)) {
                flash = 1f;
                deathFlashed = true;
            }
        } else deathFlashed = false;
        flash *= deathFlashed ? 0.955f : 0.88f;
        if (flash < 0.003f) flash = 0;
        if (warnTicks < WARN_TICKS) warnTicks++;
        wasActive = on;
        wasPatch = on && patch;

        // 边缘的小闪光（带色散彩边）和四角星：只出现在清楚区域以外，越强越多
        for (Iterator<Spark> it = SPARKS.iterator(); it.hasNext(); ) {
            Spark s = it.next();
            s.age += 0.05f;
            if (s.age >= s.life) it.remove();
        }
        if (intensity > 0.05f) {
            float perTick = (2f + 26f * intensity) * 0.05f;
            int n = (int) perTick + (RND.nextFloat() < perTick - (int) perTick ? 1 : 0);
            float r0 = clearRadius(intensity);
            float aspect = (float) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
            for (int i = 0; i < n; i++) {
                float x = RND.nextFloat(), y = RND.nextFloat();
                float px = (x - 0.5f) * 2f * aspect / 1.18f, py = (y - 0.5f) * 2f;
                float r = (float) Math.hypot(px, py);
                if (r < r0 + 0.05f * RND.nextFloat()) continue;
                Spark s = new Spark();
                s.x = x; s.y = y;
                s.glint = RND.nextFloat() < 0.7f;
                s.size = s.glint ? 4f + 9f * RND.nextFloat() : 5f + 14f * RND.nextFloat() * RND.nextFloat();
                s.life = s.glint ? 0.25f + 0.4f * RND.nextFloat() : 0.45f + 0.6f * RND.nextFloat();
                SPARKS.add(s);
            }
        }
    }

    // ---- 1. 透镜：对世界画面本身做折射（在所有界面之前） ----

    public static final IGuiOverlay LENS = SanctifiedOverlay::renderLens;

    private static void renderLens(ForgeGui gui, GuiGraphics g, float pt, int w, int h) {
        float I = Mth.lerp(pt, prevIntensity, intensity);
        if (I <= 0.003f || lensShader == null) return;
        Minecraft mc = Minecraft.getInstance();
        g.flush();
        RenderTarget main = mc.getMainRenderTarget();
        if (sceneCopy == null || sceneCopy.width != main.width || sceneCopy.height != main.height) {
            if (sceneCopy != null) sceneCopy.destroyBuffers();
            sceneCopy = new TextureTarget(main.width, main.height, false, Minecraft.ON_OSX);
            sceneCopy.setFilterMode(9729);   // GL_LINEAR：扭曲取样时平滑
        }
        // 先把扭曲后的画面画进另一张贴图（同一张贴图不能边读边写），再整张盖回主画面
        double time = mc.level != null ? (mc.level.getGameTime() % 24000L + pt) / 20.0 : 0;
        lensShader.safeGetUniform("Intensity").set(I);
        lensShader.safeGetUniform("LensTime").set((float) time);
        sceneCopy.bindWrite(true);
        RenderSystem.setShader(() -> lensShader);
        RenderSystem.setShaderTexture(0, main.getColorTextureId());
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        Matrix4f m = g.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        bb.vertex(m, 0, h, 0).uv(0f, 0f).endVertex();
        bb.vertex(m, w, h, 0).uv(1f, 0f).endVertex();
        bb.vertex(m, w, 0, 0).uv(1f, 1f).endVertex();
        bb.vertex(m, 0, 0, 0).uv(0f, 1f).endVertex();
        BufferUploader.drawWithShader(bb.end());
        // 盖回主画面（blitToScreen 会改投影矩阵，前后存取一下，后面的界面照常画）
        main.bindWrite(true);
        RenderSystem.backupProjectionMatrix();
        sceneCopy.blitToScreen(main.width, main.height, true);
        RenderSystem.restoreProjectionMatrix();
        main.bindWrite(true);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
    }

    // ---- 2. 彩虹折射弧、反光弧、小闪光、四角星、白闪、提示（在原版暗角之上、快捷栏和血条之下） ----

    public static final IGuiOverlay OVERLAY = SanctifiedOverlay::render;

    private static void render(ForgeGui gui, GuiGraphics g, float pt, int w, int h) {
        Minecraft mc = Minecraft.getInstance();
        float I = Mth.lerp(pt, prevIntensity, intensity);
        float F = Mth.lerp(pt, prevFlash, flash);
        boolean warn = warnTicks < WARN_TICKS && wasPatch;
        if (I <= 0.003f && F <= 0.003f && !warn) return;
        double time = mc.level != null ? (mc.level.getGameTime() % 2_400_000L + pt) / 20.0 : 0;

        RenderSystem.disableDepthTest();
        RenderSystem.enableBlend();
        if (I > 0.003f) {
            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
            for (Spark s : SPARKS) {
                float k = s.age / s.life;
                float tw = (float) Math.pow(Math.sin(Math.PI * k), s.glint ? 2.0 : 1.5);
                float sz = s.size * (0.5f + 0.5f * tw) * 2f;
                if (sz < 1f) continue;
                g.setColor(1f, 1f, 1f, Math.min(1f, tw * (0.55f + 0.45f * I)));
                int px = Math.round(s.x * w - sz / 2), py = Math.round(s.y * h - sz / 2), is = Math.round(sz);
                if (s.glint) g.blit(GLINT, px, py, is, is, 0f, 0f, 64, 64, 64, 64);
                else g.blit(SPARKLE, px, py, is, is, 0f, 0f, 128, 128, 128, 128);
            }
            RenderSystem.defaultBlendFunc();
        }
        g.setColor(1f, 1f, 1f, 1f);
        // 白闪
        if (F > 0.003f) {
            int a8 = Math.min(255, Math.round(F * 255));
            g.fill(0, 0, w, h, (a8 << 24) | 0xF6F9FF);
        }
        // 提示文字
        if (warn) {
            float t = warnTicks + pt;
            float alpha = Math.min(1f, t / 6f) * Math.min(1f, (WARN_TICKS - t) / 15f);
            if (alpha > 0.03f) {
                int a8 = Math.round(alpha * 255);
                Component msg = Component.translatable("hud.celestianail.sanct_warning");
                g.drawCenteredString(mc.font, msg, w / 2, Math.round(h * 0.17f), (a8 << 24) | 0xFFFFFF);
            }
        }
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
    }

    // ---- 白色爱心：原版画完血条之后，按原版同一套位置（含低血量时的抖动、生命恢复的跳动）把红心的填充盖成白心 ----

    private static int healthTop = Integer.MIN_VALUE;
    private static final java.lang.reflect.Field F_DISPLAY = guiField("f_92974_"), F_BLINK = guiField("f_92976_");   // Gui.displayHealth / healthBlinkTime

    private static java.lang.reflect.Field guiField(String srg) {
        try {
            return net.minecraftforge.fml.util.ObfuscationReflectionHelper.findField(net.minecraft.client.gui.Gui.class, srg);
        } catch (Exception e) {
            CelestiaNailMod.LOG.warn("Gui field {} not found, white hearts skip the blink overlay", srg);
            return null;
        }
    }

    @SubscribeEvent
    public static void onOverlayPre(RenderGuiOverlayEvent.Pre event) {
        if (!event.getOverlay().id().equals(VanillaGuiOverlay.PLAYER_HEALTH.id())) return;
        healthTop = Minecraft.getInstance().gui instanceof ForgeGui fg ? event.getWindow().getGuiScaledHeight() - fg.leftHeight : Integer.MIN_VALUE;
    }

    @SubscribeEvent
    public static void onOverlayPost(RenderGuiOverlayEvent.Post event) {
        if (!event.getOverlay().id().equals(VanillaGuiOverlay.PLAYER_HEALTH.id()) || healthTop == Integer.MIN_VALUE) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.gameMode == null || !mc.gameMode.canHurtPlayer() || !(mc.getCameraEntity() instanceof Player player)) return;
        if (!active(player)) return;
        GuiGraphics g = event.getGuiGraphics();
        int width = event.getWindow().getGuiScaledWidth();
        int health = Mth.ceil(player.getHealth());
        float healthMax = Math.max((float) player.getAttributeValue(Attributes.MAX_HEALTH), health);
        int absorb = Mth.ceil(player.getAbsorptionAmount());
        int rows = Mth.ceil((healthMax + absorb) / 2.0F / 10.0F);
        int rowHeight = Math.max(10 - (rows - 2), 3);
        int ticks = mc.gui.getGuiTicks();
        RandomSource random = RandomSource.create((long) (ticks * 312871));   // 和原版同一个种子 → 同样的抖动
        int left = width / 2 - 91, top = healthTop;
        int regen = player.hasEffect(MobEffects.REGENERATION) ? ticks % Mth.ceil(healthMax + 5.0F) : -1;
        int containers = Mth.ceil(healthMax / 2.0), absorbHearts = Mth.ceil(absorb / 2.0);
        // 刚掉的血：原版在受伤后约 1 秒内把掉的那几颗心画成一闪一闪的浅色心（displayHealth / healthBlinkTime 是原版自己的状态，反射读）
        int displayHealth = health;
        boolean blink = false;
        try {
            if (F_DISPLAY != null && F_BLINK != null) {
                displayHealth = F_DISPLAY.getInt(mc.gui);
                long blinkTime = F_BLINK.getLong(mc.gui);
                blink = blinkTime > (long) ticks && (blinkTime - (long) ticks) / 3L % 2L == 1L;
            }
        } catch (IllegalAccessException ignored) { }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        for (int i = containers + absorbHearts - 1; i >= 0; --i) {
            int x = left + (i % 10) * 8, y = top - (i / 10) * rowHeight;
            if (health + absorb <= 4) y += random.nextInt(2);
            if (i < containers && i == regen) y -= 2;
            int j2 = i * 2;
            // 和原版同样的顺序：先画闪烁层（刚掉的血），再画现有的血
            if (blink && j2 < displayHealth) {
                boolean half = j2 + 1 == displayHealth;
                g.blit(HEARTS, x, y, 9, 9, half ? 108f : 72f, 0f, 36, 36, 144, 36);
            }
            if (j2 < health) {
                boolean half = j2 + 1 == health;
                g.blit(HEARTS, x, y, 9, 9, half ? 36f : 0f, 0f, 36, 36, 144, 36);
            }
        }
        RenderSystem.disableBlend();
    }

    private static float smooth(float x) {
        x = Mth.clamp(x, 0f, 1f);
        return x * x * (3 - 2 * x);
    }
}

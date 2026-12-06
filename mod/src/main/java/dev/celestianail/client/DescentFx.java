package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailSounds;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailMotion;
import dev.celestianail.strike.DescentTimeline;
import dev.celestianail.strike.NailRegistry;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/**
 * 缓降打击的客户端部分（2026-11-22）：声音、粒子、碎裂的闪光（全屏一层淡蓝白，迅速褪去——和动能打击的黑白冲击帧不一样）、整片照亮。
 * 画在世界里的光（包着天钉的光、地面光斑、扩散的光环、碎裂时的光爆）在 render.DescentFxRenderer。
 * 全按天钉登记表（ClientNails）来，实体不在视距里的远处玩家也看得到、听得到。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class DescentFx {
    private DescentFx() { }

    /**
     * 一次碎裂：冠部的位置、碎裂时的 gameTime、镜头当时离它多远；scale = 威力换算的长度倍数；
     * underground = 钻到地下空腔里碎的；visible = 镜头看得到这次闪光（地下的只有在空腔附近、或者人也在地下附近才看得到）。
     */
    public record Shatter(Vec3 crown, Vec3 ground, long at, double dist, double scale, boolean underground, boolean visible) {
        public double seconds(ClientLevel level, float pt) { return (level.getGameTime() - at + pt) / 20.0; }
    }

    private static final List<Shatter> SHATTERS = new ArrayList<>();

    /** 地面上的一次爆炸（DescentBlastPacket）：火光一闪、一团烟往上翻。 */
    public record Blast(double x, double y, double z, float power, long at, float spin) {
        public double seconds(ClientLevel level, float pt) { return (level.getGameTime() - at + pt) / 20.0; }
    }

    private static final List<Blast> BLASTS = new ArrayList<>();
    public static final double BLAST_LIFE = 6.0;
    /** 按声速晚到的远处爆炸声：{到达 gameTime, x, y, z, 威力}。 */
    private static final List<double[]> FAR_BOOMS = new ArrayList<>();

    public static List<Blast> blasts() { return BLASTS; }

    /** 收到这一 tick 的地面爆炸：记下来画火光和烟；镜头在 56 格外的话，按声速晚一点放一声闷闷的爆炸（64 格外听不到原版的爆炸声）。 */
    public static void onBlasts(float[] b) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Vec3 c = cam();
        for (int i = 0; i + 3 < b.length; i += 4) {
            BLASTS.add(new Blast(b[i], b[i + 1], b[i + 2], b[i + 3], level.getGameTime(), RND.nextFloat() * 6.28f));
            double d = c.distanceTo(new Vec3(b[i], b[i + 1], b[i + 2]));
            if (d > 56 && d < 900 && (i == 0 || b[i + 3] > 9)) FAR_BOOMS.add(new double[]{level.getGameTime() + d / StrikeTimeline.SOUND_SPEED * 20, b[i], b[i + 1], b[i + 2], b[i + 3]});
        }
        while (BLASTS.size() > 700) BLASTS.remove(0);
    }
    /** 按声速晚到的声音：{到达 gameTime, 音量, 0 = 近处 / 1 = 远处}。 */
    private static final List<double[]> PENDING = new ArrayList<>();
    private static final RandomSource RND = RandomSource.create();

    public static List<Shatter> shatters() { return SHATTERS; }

    /** 有正在缓降的天钉，或者刚碎裂不久。 */
    public static boolean active() {
        if (!SHATTERS.isEmpty() || !BLASTS.isEmpty()) return true;
        for (NailRegistry.Entry e : ClientNails.all()) if (e.state() == CelestiaNailEntity.STATE_DESCENDING) return true;
        return false;
    }

    public static double crownOffset() { return 40 * dev.celestianail.NailScale.S; }

    private static Vec3 cam() {
        return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
    }

    /** 天钉出现在高空：星芒声、现身声（离得越远越小，声音放在镜头往天钉方向几格处，原版声音最远只传 16 × 音量格）。 */
    static void onAppear(NailRegistry.Entry e) {
        Vec3 p = new Vec3(e.x(), e.fromY() + 18, e.z());
        playToward(p, NailSounds.STAR_APPEAR.get(), 1.0f, 0.75f, 1600);
        playToward(p, NailSounds.REVEAL.get(), 0.9f, 0.7f, 1600);
        playToward(p, NailSounds.CHARGE.get(), 0.7f, 0.6f, 1200);
    }

    /**
     * 停稳碎裂：记下闪光；光的声音马上到，爆炸声按声速晚到；震屏。
     * 钻到地下碎的：只有镜头在空腔附近（或者在地下、离得不远）才看得到闪光；地面上的人只听到一声闷响、脚下一震。
     */
    static void onShatter(NailRegistry.Entry e) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        double hover = ClientNails.hoverY(e);
        Vec3 crown = new Vec3(e.x(), hover + crownOffset(), e.z());
        Vec3 cp = cam();
        double d = cp.distanceTo(crown);
        boolean under = e.underground();
        boolean camUnder = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, net.minecraft.core.BlockPos.containing(cp)) < 8;
        boolean visible = !under || d < StrikeTimeline.CAVE_RX * 1.6 || (camUnder && d < StrikeTimeline.CAVE_RX * 3.2);
        SHATTERS.add(new Shatter(crown, new Vec3(e.x(), e.groundY(), e.z()), level.getGameTime(), d, e.descentScale(), under, visible));
        if (visible) {
            playToward(crown, NailSounds.REVEAL.get(), 1.0f, 1.25f, 2000);
            playToward(crown, NailSounds.STAR_APPEAR.get(), 1.0f, 1.5f, 2000);
        }
        // 地下的爆炸声走岩石，几乎立刻到，闷一些
        double delay = under ? 0.1 : d / StrikeTimeline.SOUND_SPEED;
        double vol = Math.max(0.15, 1 - d / (2500 * Math.max(0.5, e.descentScale()))) * (under && !visible ? 0.6 : 1);
        PENDING.add(new double[]{level.getGameTime() + delay * 20, vol, d < 320 && visible ? 0 : 1});
        ClientShake.addNear(crown, under ? 2.4 : 3.0, 420 * e.descentScale(), 2.2, 0.6);
    }

    /** 声音放在镜头往 src 方向 6 格处（远处也听得到），音量按距离线性减到 range 处为 0。 */
    static void playToward(Vec3 src, SoundEvent sound, float volume, float pitch, double range) {
        Vec3 c = cam();
        Vec3 d = src.subtract(c);
        double dist = d.length();
        double gain = Math.max(0, 1 - dist / range);
        if (gain <= 0.01) return;
        Vec3 at = dist < 8 ? src : c.add(d.scale(6 / dist));
        ClientImpactFx.logSound(sound.getLocation().getPath(), gain * volume);
        Minecraft.getInstance().getSoundManager().play(new SimpleSoundInstance(sound, SoundSource.HOSTILE,
                (float) (volume * gain), pitch, RandomSource.create(), at.x, at.y, at.z));
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.isPaused()) return;
        long now = level.getGameTime();
        SHATTERS.removeIf(s -> now - s.at() > 20 * 6);
        BLASTS.removeIf(bl -> now - bl.at() > BLAST_LIFE * 20);
        FAR_BOOMS.removeIf(fb -> {
            if (now < fb[0]) return false;
            playToward(new Vec3(fb[1], fb[2], fb[3]), SoundEvents.GENERIC_EXPLODE, (float) Math.min(1.0, 0.5 + fb[4] / 16), 0.5f + RND.nextFloat() * 0.25f, 900);
            return true;
        });
        PENDING.removeIf(p -> {
            if (now < p[0]) return false;
            Vec3 c = cam();
            SoundEvent s = p[2] == 0 ? NailSounds.IMPACT_NEAR.get() : NailSounds.IMPACT_FAR.get();
            ClientImpactFx.logSound(s.getLocation().getPath(), p[1]);
            mc.getSoundManager().play(SimpleSoundInstance.forUI(s, 0.85f, (float) p[1]));
            return true;
        });
        Vec3 c = cam();
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (e.state() != CelestiaNailEntity.STATE_DESCENDING) continue;
            double t = ClientNails.stateSeconds(e, level, 0);
            double tip = ClientNails.tipY(e, level, 0);
            double k = DescentTimeline.intensity(t);
            Vec3 ground = new Vec3(e.x(), e.groundY(), e.z());
            // 低沉的呼啸，越往下越响（每 4 秒一遍）
            if (now % 80 == 0) playToward(new Vec3(e.x(), tip + 18, e.z()), NailSounds.FALL_ROAR.get(), (float) (0.45 + 0.55 * k), 0.5f, 900);
            // 天钉身上往下掉的光点
            if (c.distanceTo(new Vec3(e.x(), tip + 18, e.z())) < 260) {
                for (int i = 0; i < 3; i++) {
                    double a = RND.nextDouble() * Math.PI * 2, r = (2.4 + RND.nextDouble() * 1.5) * dev.celestianail.NailScale.S;
                    level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true, e.x() + Math.cos(a) * r, tip + RND.nextDouble() * 46, e.z() + Math.sin(a) * r,
                            Math.cos(a) * 0.05, -0.15 - RND.nextDouble() * 0.2, Math.sin(a) * 0.05);
                }
            }
        }
    }

    /** 整片照亮（ClientFlashLight 用）：缓降时淡蓝白的天光（夜里看得出来），碎裂那一下的闪光。返回 {r, g, b}，已乘强度。 */
    static float[] light(ClientLevel level, float pt) {
        double r = 0, g = 0, b = 0;
        Vec3 c = cam();
        boolean camUnder = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, net.minecraft.core.BlockPos.containing(c)) < 8;
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (e.state() != CelestiaNailEntity.STATE_DESCENDING) continue;
            double t = ClientNails.stateSeconds(e, level, pt);
            double tip = ClientNails.tipY(e, level, pt);
            // 钻进地里以后，地面上的人看不到天钉的光了（慢慢收掉）
            double buried = camUnder ? 1 : StrikeTimeline.clamp01((tip + CelestiaNailEntity.NAIL_HEIGHT - e.groundY()) / 20.0);
            double d = c.distanceTo(new Vec3(e.x(), tip + 18, e.z()));
            double fall = 1.0 / (1.0 + Math.pow(d / 420.0, 2));
            double i = (0.06 + 0.16 * DescentTimeline.progress(t)) * DescentTimeline.wrap(t) * fall * buried;
            r += i * 0.80; g += i * 0.90; b += i * 1.0;
        }
        for (Shatter s : SHATTERS) {
            if (!s.visible()) continue;
            double t = s.seconds(level, pt);
            double fall = 1.0 / (1.0 + Math.pow(s.dist() / 700.0, 2));
            double i = (t < 0.06 ? t / 0.06 : Math.exp(-(t - 0.06) / 0.4)) * 1.3 * fall;
            r += i * 0.85; g += i * 0.93; b += i * 1.0;
        }
        return new float[]{(float) r, (float) g, (float) b};
    }

    /** 碎裂的全屏闪光：一层淡蓝白，0.05 秒亮起、0.4 秒内褪去；对着天钉看时最亮，背对着也会亮一些。 */
    public static final IGuiOverlay OVERLAY = (gui, g, partialTick, width, height) -> {
        if (SHATTERS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        double best = 0;
        Vec3 look = Vec3.directionFromRotation(mc.gameRenderer.getMainCamera().getXRot(), mc.gameRenderer.getMainCamera().getYRot());
        for (Shatter s : SHATTERS) {
            double t = s.seconds(mc.level, partialTick);
            if (t > 1.2 || !s.visible()) continue;
            double face = Math.max(0, look.dot(s.crown().subtract(cam()).normalize()));
            double peak = (0.35 + 0.4 * face) * Math.max(0.12, 1 - s.dist() / 2200.0);
            double a = peak * (t < 0.05 ? t / 0.05 : Math.exp(-(t - 0.05) / 0.22));
            best = Math.max(best, a);
        }
        if (best > 0.004) g.fill(0, 0, width, height, ((int) (Math.min(1, best) * 255) << 24) | 0xDCEBFF);
    };

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        SHATTERS.clear();
        PENDING.clear();
        BLASTS.clear();
        FAR_BOOMS.clear();
    }

    /** 悬浮高度（给渲染用）。 */
    public static double hoverY(NailRegistry.Entry e) {
        return e.groundY() + NailMotion.HOVER_HEIGHT;
    }
}

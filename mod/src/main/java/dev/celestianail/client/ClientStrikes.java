package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailSounds;
import dev.celestianail.network.StrikeSyncPacket;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** 客户端记录的进行中打击（服务器广播来的），以及下落过程中的粒子和音爆。 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientStrikes {
    public static final class Strike {
        private final int id;
        private final Vec3 target;
        private final long startGameTime;
        double boomTime = -1;
        boolean startPlayed, boomPlayed, whooshPlayed;

        Strike(int id, Vec3 target, long start) {
            this.id = id; this.target = target; this.startGameTime = start;
        }

        public int id() { return id; }
        public Vec3 target() { return target; }

        /** 已经过去的秒数（含帧间插值）。 */
        public double seconds(float partialTick) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return -1;
            return (mc.level.getGameTime() - startGameTime + partialTick) / 20.0;
        }
    }

    private static final Map<Integer, Strike> ACTIVE = new LinkedHashMap<>();
    /** 音爆的到达时刻（绝对 gameTime）。大多数观察者听到音爆时天钉已经落地，所以打击结束后还要留着这个排期。 */
    private static final Map<Integer, double[]> BOOMS = new LinkedHashMap<>();   // id → {到达 gameTime, 音量}
    private static final RandomSource RND = RandomSource.create();

    private ClientStrikes() { }

    public static void handle(StrikeSyncPacket msg) {
        if (msg.add()) ACTIVE.put(msg.id(), new Strike(msg.id(), new Vec3(msg.x(), msg.y(), msg.z()), msg.startGameTime()));
        else {
            Strike s = ACTIVE.remove(msg.id());
            if (s != null && !s.boomPlayed && s.boomTime > 0) {
                Minecraft mc = Minecraft.getInstance();
                double d = mc.gameRenderer.getMainCamera().getPosition().distanceTo(s.target);
                BOOMS.put(s.id, new double[]{s.startGameTime + s.boomTime * 20, Math.max(0.2, 1.0 - d / 2500.0)});
            }
        }
    }

    public static Collection<Strike> active() {
        return ACTIVE.values();
    }

    /** 离玩家最近的一次打击（水平距离），超出范围返回 null。 */
    public static Strike nearest(Vec3 pos, double range) {
        Strike best = null;
        double bestD = range * range;
        for (Strike s : ACTIVE.values()) {
            double dx = s.target.x - pos.x, dz = s.target.z - pos.z, d = dx * dx + dz * dz;
            if (d <= bestD) { bestD = d; best = s; }
        }
        return best;
    }

    /** 马赫锥第一次扫到听者的时刻：min over τ ≥ 突破音障时刻 { τ + 距离 / 声速 }。 */
    static double boomArrival(Strike s, Vec3 listener) {
        double best = Double.MAX_VALUE;
        for (double tau = StrikeTimeline.MACH_TIME; tau <= StrikeTimeline.COUNTDOWN; tau += 0.01) {
            Vec3 src = s.target.add(0, StrikeTimeline.altitude(tau) + 18 * dev.celestianail.NailScale.S, 0);
            best = Math.min(best, tau + src.distanceTo(listener) / StrikeTimeline.SOUND_SPEED);
        }
        return best;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || (ACTIVE.isEmpty() && BOOMS.isEmpty())) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        long now = mc.level.getGameTime();
        BOOMS.values().removeIf(b -> {
            if (now < b[0]) return false;
            if (now < b[0] + 40) ClientImpactFx.play(NailSounds.SONIC_BOOM.get(), 1.0f, (float) b[1]);
            return true;
        });
        Vec3 ear = mc.gameRenderer.getMainCamera().getPosition();
        for (Strike s : ACTIVE.values()) {
            double t = s.seconds(0);
            s.boomTime = boomArrival(s, ear);   // 每 tick 按当前镜头位置重算
            double dist = ear.distanceTo(s.target);
            if (!s.startPlayed) {
                s.startPlayed = true;
                // 只在打击刚开始时播（中途登录的玩家没法从中间接上，干脆不播）
                if (t < 0.5) {
                    float v = (float) Math.max(0.3, 1.0 - dist / 5000.0);
                    ClientImpactFx.play(NailSounds.STAR_APPEAR.get(), 1.0f, v);
                    ClientImpactFx.play(NailSounds.CHARGE.get(), 1.0f, v * 0.9f);
                }
            }
            if (!s.whooshPlayed && t >= StrikeTimeline.BREAKOUT_TIME) {
                s.whooshPlayed = true;
                if (t < StrikeTimeline.BREAKOUT_TIME + 0.5) {
                    float v = (float) Math.max(0.15, 1.0 - dist / 2500.0);
                    ClientImpactFx.play(NailSounds.REVEAL.get(), 1.0f, v);
                    ClientImpactFx.play(NailSounds.FALL_ROAR.get(), 1.0f, v);
                }
            }
            if (!s.boomPlayed && t >= s.boomTime) {
                s.boomPlayed = true;
                double d = ear.distanceTo(s.target);
                float vol = (float) Math.max(0.2, 1.0 - d / 2500.0);
                ClientImpactFx.play(NailSounds.SONIC_BOOM.get(), 1.0f, vol);
            }
            if (t >= StrikeTimeline.BREAKOUT_TIME && t < StrikeTimeline.COUNTDOWN) shed(mc.level, s, t);
        }
        // 防止服务器的"结束"包丢失时残留
        ACTIVE.values().removeIf(s -> s.seconds(0) > StrikeTimeline.COUNTDOWN + 5);
    }

    /** 下落时甩出的晶块光点和尾迹烟：沿这一 tick 扫过的那段路径撒。 */
    private static void shed(ClientLevel level, Strike s, double t) {
        double tipNow = s.target.y + StrikeTimeline.altitude(t);
        double tipPrev = s.target.y + StrikeTimeline.altitude(t - 0.05);
        for (int i = 0; i < 10; i++) {
            double y = tipNow + RND.nextDouble() * 34;
            level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true, s.target.x + RND.nextGaussian() * 3, y, s.target.z + RND.nextGaussian() * 3,
                    RND.nextGaussian() * 0.15, 0.4 + RND.nextDouble() * 0.6, RND.nextGaussian() * 0.15);
        }
        for (int i = 0; i < 8; i++) {
            double y = tipNow + 30 + (tipPrev - tipNow) * RND.nextDouble();
            level.addAlwaysVisibleParticle(ParticleTypes.CLOUD, true, s.target.x + RND.nextGaussian() * 4, y, s.target.z + RND.nextGaussian() * 4,
                    RND.nextGaussian() * 0.05, 0.02, RND.nextGaussian() * 0.05);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
        BOOMS.clear();
    }
}

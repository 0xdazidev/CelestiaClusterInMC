package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailConfig;
import dev.celestianail.NailScale;
import dev.celestianail.NailSounds;
import dev.celestianail.network.Strike73SyncPacket;
import dev.celestianail.strike.Strike73Timeline;
import dev.celestianail.strike.StrikePower;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端：7.3 新打击模式的状态管理、音效、粒子、光照与高反差冲击帧覆盖层。
 * 不写入 ClientStrikes，因此绝不显示倒计时 HUD。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientStrike73 {

    public static final class Strike {
        private final int id;
        private final Vec3 target;
        private int clientTicks;
        private final StrikePower power;
        private final int planMode;
        private final double pitDepth;
        private final double caveY;
        private final double burstDelaySec;
        private final boolean hasCaster;
        private final UUID casterUuid;
        private final Vec3 castPos;
        private final float castYaw;
        boolean launchPlayed, portalPlayed, fallPlayed, impactPlayed, debrisSpawned;
        double lastFrontR;

        Strike(Strike73SyncPacket msg) {
            this.id = msg.id();
            this.target = new Vec3(msg.x(), msg.y(), msg.z());
            this.clientTicks = msg.elapsedTicks();
            this.power = StrikePower.of(msg.power());
            this.planMode = msg.planMode();
            this.pitDepth = msg.pitDepth();
            this.caveY = msg.caveY();
            this.burstDelaySec = msg.burstDelaySec();
            this.hasCaster = msg.hasCaster();
            this.casterUuid = msg.casterUuid();
            this.castPos = new Vec3(msg.castX(), msg.castY(), msg.castZ());
            this.castYaw = msg.castYaw();
        }

        public int id() { return id; }
        public Vec3 target() { return target; }
        public StrikePower power() { return power; }
        public double pitDepth() { return pitDepth; }
        public boolean hasCaster() { return hasCaster; }
        public UUID casterUuid() { return casterUuid; }
        public Vec3 castPos() { return castPos; }
        public float castYaw() { return castYaw; }

        public double seconds(float pt) {
            return (clientTicks + pt) / 20.0;
        }

        public double portalSeconds(float pt) {
            return seconds(pt) - Strike73Timeline.launchDuration(hasCaster);
        }
    }

    private static final Map<Integer, Strike> ACTIVE = new LinkedHashMap<>();
    private static final RandomSource RND = RandomSource.create();

    private ClientStrike73() { }

    public static void handle(Strike73SyncPacket msg) {
        Strike s = new Strike(msg);
        ACTIVE.put(s.id(), s);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && NailConfig.playAnimation()) {
            double gk = Strike73Timeline.guaranteedKillRadius(s.power(), s.hasCaster());
            double d = mc.player.position().distanceTo(s.target());
            if (d <= gk && s.portalSeconds(0) < Strike73Timeline.CINEMATIC_END_T - 0.5) {
                Strike73Cinematic.start(s);
            }
        }
        if (s.hasCaster() && s.seconds(0) < 0.4) {
            ClientImpactFx.play(NailSounds.STRIKE73_LAUNCH.get(), 1.0f, 0.95f);
            s.launchPlayed = true;
        }
    }

    public static Collection<Strike> active() {
        return ACTIVE.values();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) { ACTIVE.clear(); return; }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();

        for (Strike s : ACTIVE.values()) {
            double t = s.seconds(0);
            double pt = s.portalSeconds(0);
            double dist = cam.distanceTo(s.target());

            if (!s.launchPlayed && s.hasCaster() && t >= 0 && t < 0.4) {
                s.launchPlayed = true;
                ClientImpactFx.play(NailSounds.STRIKE73_LAUNCH.get(), 1.0f, (float) Math.max(0.25, 1.0 - dist / 2500.0));
            }
            if (!s.portalPlayed && pt >= 0 && pt < 0.5) {
                s.portalPlayed = true;
                float v = (float) Math.max(0.25, 1.0 - dist / 4000.0);
                ClientImpactFx.play(NailSounds.STRIKE73_PORTAL.get(), 1.0f, v);
                if (s.hasCaster()) ClientShake.addNear(s.target(), 1.4, 800, 0.4, 3.0);
            }
            if (!s.fallPlayed && pt >= Strike73Timeline.FALL_START_T && pt < Strike73Timeline.IMPACT_PORTAL_T + 0.1) {
                s.fallPlayed = true;
                float v = (float) Math.max(0.20, 1.0 - dist / 3000.0);
                ClientImpactFx.play(NailSounds.STRIKE73_FALL.get(), 1.0f, v);
            }

            // 手部粒子
            if (s.hasCaster() && t >= 0 && t < Strike73Timeline.LAUNCH_SECONDS) {
                for (int i = 0; i < 2; i++) {
                    level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true,
                            s.castPos().x + RND.nextGaussian() * 0.35, s.castPos().y + RND.nextGaussian() * 0.35, s.castPos().z + RND.nextGaussian() * 0.35,
                            RND.nextGaussian() * 0.04, 0.25 + RND.nextDouble() * 0.4, RND.nextGaussian() * 0.04);
                }
            }

            // 破云星尘
            if (pt >= 0 && pt < 0.65 && dist < 1200) {
                Vec3 portal = s.target().add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
                for (int i = 0; i < 5; i++) {
                    double a = RND.nextDouble() * Math.PI * 2;
                    level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true,
                            portal.x + Math.cos(a) * 14, portal.y + RND.nextGaussian() * 4, portal.z + Math.sin(a) * 14,
                            Math.cos(a) * 1.2, RND.nextGaussian() * 0.3, Math.sin(a) * 1.2);
                }
            }

            // 命中（音效按声速或运镜时立刻、震屏、碎块粒子）
            double impactArrive = Strike73Cinematic.isActive() ? 0.0 : s.power().shockTime(dist);
            if (!s.impactPlayed && pt >= Strike73Timeline.IMPACT_PORTAL_T + impactArrive) {
                s.impactPlayed = true;
                float vol = (float) Math.max(0.18, 1.0 - dist / 2400.0);
                ClientImpactFx.play(dist < 450.0 * NailScale.S ? NailSounds.STRIKE73_IMPACT.get() : NailSounds.STRIKE73_IMPACT_FAR.get(), 1.0f, vol);
                double amp = 7.0 * Math.max(0, 1 - dist / s.power().shakeRadius());
                if (amp > 0.02) ClientShake.add(amp, 3.2, 1.4);
            }
            if (!s.debrisSpawned && pt >= Strike73Timeline.IMPACT_PORTAL_T) {
                s.debrisSpawned = true;
                if (dist < 650 * NailScale.S * s.power().blast()) spawnDebris(level, s.target(), s.power());
            }
            if (pt > Strike73Timeline.IMPACT_PORTAL_T && pt < Strike73Timeline.FX_FADE_END_T + 8.0) {
                frontParticles(level, s, pt - Strike73Timeline.IMPACT_PORTAL_T);
            }
            if (!mc.isPaused()) {
                s.clientTicks++;
            }
        }
        ACTIVE.values().removeIf(s -> s.portalSeconds(0) > Strike73Timeline.FX_FADE_END_T + 10.0);
    }

    private static void spawnDebris(ClientLevel level, Vec3 c, StrikePower pw) {
        double R = pw.craterRadius();
        ParticleOptions[] debris = {
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DEEPSLATE.defaultBlockState())};
        for (int i = 0; i < 84; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = RND.nextDouble() * R * 0.75;
            double v = 0.7 + RND.nextDouble() * 2.0;
            level.addAlwaysVisibleParticle(debris[RND.nextInt(debris.length)], true, c.x + Math.cos(a) * r, c.y + 1, c.z + Math.sin(a) * r,
                    Math.cos(a) * v * 0.6, 0.7 + RND.nextDouble() * 1.8, Math.sin(a) * v * 0.6);
        }
        for (int i = 0; i < 38; i++) {
            double a = RND.nextDouble() * Math.PI * 2;
            level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true, c.x + RND.nextGaussian() * 5, c.y + 2 + RND.nextDouble() * 10, c.z + RND.nextGaussian() * 5,
                    Math.cos(a) * (0.4 + RND.nextDouble()), 0.3 + RND.nextDouble() * 1.1, Math.sin(a) * (0.4 + RND.nextDouble()));
        }
    }

    private static void frontParticles(ClientLevel level, Strike s, double sinceImpact) {
        double r0 = s.lastFrontR;
        double r1 = s.power().shockRadius(sinceImpact);
        s.lastFrontR = r1;
        if (r1 > s.power().shockRadius() * 1.15 || r1 < s.power().craterRadius()) return;
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        int n = (int) Math.min(32, 8 + r1 * 0.12);
        for (int i = 0; i < n; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = r0 + (r1 - r0) * RND.nextDouble();
            int x = (int) Math.floor(s.target().x + Math.cos(a) * r), z = (int) Math.floor(s.target().z + Math.sin(a) * r);
            if (cam.distanceToSqr(x, cam.y, z) > 320 * 320) continue;
            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            double vx = Math.cos(a), vz = Math.sin(a);
            level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, true, x + 0.5, ground + 0.5, z + 0.5, vx * 0.35, 0.08 + RND.nextDouble() * 0.1, vz * 0.35);
            if (top > ground && r < s.power().leafStripMax()) {
                var leaf = level.getBlockState(new BlockPos(x, top - 1, z));
                if (leaf.is(BlockTags.LEAVES) || leaf.is(Blocks.VINE)) {
                    for (int k = 0; k < 2; k++) {
                        level.addAlwaysVisibleParticle(new BlockParticleOption(ParticleTypes.BLOCK, leaf), true,
                                x + RND.nextDouble(), top - 1 - RND.nextDouble() * 3, z + RND.nextDouble(),
                                vx * (0.8 + RND.nextDouble()), 0.2 + RND.nextDouble() * 0.4, vz * (0.8 + RND.nextDouble()));
                    }
                }
            }
        }
    }

    /** 暖白金天光照明（接入 ClientFlashLight）。 */
    static float[] light(float pt) {
        if (ACTIVE.isEmpty()) return new float[]{0f, 0f, 0f};
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double r = 0, g = 0, b = 0;
        for (Strike s : ACTIVE.values()) {
            double t = s.seconds(pt);
            double pT = s.portalSeconds(pt);
            if (t < 0 || pT > Strike73Timeline.FX_FADE_END_T) continue;
            double dh = Math.hypot(s.target().x - cam.x, s.target().z - cam.z);
            double fall = 1.0 / (1.0 + Math.pow(dh / 900.0, 2));
            double intensity = 0.0;
            if (s.hasCaster() && t < Strike73Timeline.LAUNCH_SECONDS) {
                double dHand = cam.distanceTo(s.castPos());
                intensity += 0.55 * Math.exp(-t / 0.45) / (1.0 + Math.pow(dHand / 60.0, 2));
            }
            if (pT >= 0 && pT < Strike73Timeline.IMPACT_PORTAL_T) {
                double burst = pT < 0.4 ? Math.exp(-pT / 0.25) * 0.9 : 0.0;
                double charge = 0.25 + 0.55 * Strike73Timeline.smooth(pT / Strike73Timeline.IMPACT_PORTAL_T);
                intensity += (burst + charge) * fall;
            } else if (pT >= Strike73Timeline.IMPACT_PORTAL_T) {
                double dt = pT - Strike73Timeline.IMPACT_PORTAL_T;
                double imp = 1.5 * Math.exp(-dt / 0.35);
                double entryFlash = 1.3 * Math.exp(-Math.pow((pT - Strike73Timeline.PENETRATION_END) / 0.16, 2));
                intensity += (imp + entryFlash) * fall;
            }
            r += intensity * 1.00;
            g += intensity * 0.90;
            b += intensity * 0.68;
        }
        return new float[]{(float) r, (float) g, (float) b};
    }

    /** 天钉沉入地表时的短促白闪，以及运镜黑边。 */
    public static final IGuiOverlay OVERLAY = (gui, g, partialTick, width, height) -> {
        if (ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        Strike best = null;
        double bestDist = Double.MAX_VALUE;
        for (Strike s : ACTIVE.values()) {
            double d = cam.distanceTo(s.target());
            if (d < bestDist) { bestDist = d; best = s; }
        }
        if (best != null) {
            double pt = best.portalSeconds(partialTick);
            if (pt >= Strike73Timeline.IMPACT_PORTAL_T && pt < Strike73Timeline.PENETRATION_END + 0.19) {
                double sinceEntry = pt - Strike73Timeline.PENETRATION_END;
                double widthSec = sinceEntry < 0.0 ? 0.075 : 0.19;
                double pulse = 1.0 - Strike73Timeline.smooth(Math.abs(sinceEntry) / widthSec);
                double reach = Strike73Cinematic.isActive() ? 1.0 : 1.0 - Strike73Timeline.smooth((bestDist - 34.0) / 420.0);
                double a = 0.92 * pulse * reach;
                if (a > 0.004) g.fill(0, 0, width, height, argb(a, 0xFFFDF2));
            }
        }
        // 电影宽银幕黑边（最后画，盖在所有特效之上）
        float lb = Strike73Cinematic.letterboxAlpha(partialTick);
        if (lb > 0.01f) {
            int barH = (int) Math.round(height * 0.085 * lb);
            int col = ((int) (lb * 255) << 24);
            g.fill(0, 0, width, barH, col);
            g.fill(0, height - barH, width, height, col);
        }
    };

    private static int argb(double alpha, int rgb) {
        return ((int) (Strike73Timeline.clamp01(alpha) * 255) << 24) | rgb;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
    }
}

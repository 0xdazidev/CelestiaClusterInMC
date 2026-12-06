package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.network.StrikeImpactPacket;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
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
 * 命中时的客户端表现：
 * - 光：立刻到。400 × NailScale 格内放 PV 那组冲击帧（白色划痕 → 黑白反相爆裂 → 十字星芒，每帧 0.1 s）再全屏白闪；更远只有白闪，按距离变弱。
 * - 声音和震屏：按 343 m/s 的声速延迟到达。
 * - 尘土、碎块、晶块、烟柱：600 × NailScale 格内生成。
 * 完整版换破损版、地形挖坑都发生在白闪最亮的那几帧里。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientImpactFx {
    private static final ResourceLocation STREAK = CelestiaNailMod.id("textures/fx/impact_streak.png");
    private static final ResourceLocation BURST = CelestiaNailMod.id("textures/fx/impact_burst.png");
    private static final ResourceLocation CROSS = CelestiaNailMod.id("textures/fx/impact_cross.png");
    private static final double FRAMES_RANGE = 400.0 * dev.celestianail.NailScale.S;   // 随天钉放大（NailScale）

    public static final class Impact {
        public final Vec3 pos;
        public final long gameTime;
        public final double dist;
        /** StrikeImpactPacket.SURFACE / ENTRY（贯穿打击碰到地表）/ BURST（在机器那层炸开）。 */
        public final int kind;
        /** ENTRY：空腔中心的高度；BURST：地表孔口的高度。 */
        public final double aux;
        /** 威力（设置"动能打击威力"）：震屏、冲击波、尘土的范围按它换算。 */
        public final dev.celestianail.strike.StrikePower power;
        boolean heard, jetDone;
        /** 命中那一刻镜头在不在地下（头顶没有天空）：地下爆炸只有在地下附近（或就在空腔边上）才看得到闪光。 */
        boolean camUnderground;
        final double shakeAmp;

        Impact(Vec3 pos, long gameTime, double dist, int kind, double aux, double power) {
            this.pos = pos; this.gameTime = gameTime; this.dist = dist; this.kind = kind; this.aux = aux;
            this.power = dev.celestianail.strike.StrikePower.of(kind == StrikeImpactPacket.SURFACE ? power : 1.0);
            double amp = 6.0 * Math.max(0, 1 - dist / this.power.shakeRadius());
            if (kind == StrikeImpactPacket.ENTRY) amp *= 0.35;                       // 碰到地表：能量大部分带进了地下
            if (kind == StrikeImpactPacket.BURST) amp = 7.0 * Math.max(0, 1 - dist / (StrikeTimeline.SHAKE_RADIUS * 0.6));
            this.shakeAmp = amp;
        }

        public boolean surface() { return kind == StrikeImpactPacket.SURFACE; }
        public boolean burst() { return kind == StrikeImpactPacket.BURST; }
        public boolean entry() { return kind == StrikeImpactPacket.ENTRY; }

        /** 地下爆炸：镜头离爆心够近（在空腔、矿道里，或就在上面）才看得到冲击帧和白闪。 */
        public boolean burstVisible() {
            return burst() && (dist < StrikeTimeline.CAVE_RX * 1.4 || (camUnderground && dist < StrikeTimeline.CAVE_RX * 3.2));
        }

        public double seconds(float pt) {
            Minecraft mc = Minecraft.getInstance();
            return mc.level == null ? 99 : (mc.level.getGameTime() - gameTime + pt) / 20.0;
        }
    }

    private static final List<Impact> ACTIVE = new ArrayList<>();
    /** 一共收到过几次命中（自动测试等命中用）。 */
    public static int started;
    private static final RandomSource RND = RandomSource.create();

    private ClientImpactFx() { }

    public static List<Impact> active() {
        return ACTIVE;
    }

    public static void start(StrikeImpactPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        Vec3 c = new Vec3(msg.x(), msg.y(), msg.z());
        double d = mc.gameRenderer.getMainCamera().getPosition().distanceTo(c);
        Impact im = new Impact(c, mc.level.getGameTime(), d, msg.kind(), msg.aux(), msg.power());
        im.camUnderground = mc.level.getBrightness(net.minecraft.world.level.LightLayer.SKY,
                net.minecraft.core.BlockPos.containing(mc.gameRenderer.getMainCamera().getPosition())) < 8;
        ACTIVE.add(im);
        started++;
        logSound("impactfx_marker", 0);
        if (im.surface() && d < 600 * dev.celestianail.NailScale.S * im.power.blast()) spawnDebris(mc.level, c, im.power);
        if (im.entry() && d < 600 * dev.celestianail.NailScale.S) spawnEntry(mc.level, c);
        if (im.burstVisible()) spawnBurst(mc.level, c);
        CelestiaNailMod.LOG.info("Celestia impact FX kind {} at {} (distance {} m)", msg.kind(), c, Math.round(d));
    }

    /** 贯穿打击碰到地表：孔口一圈翻起的碎石和尘土，往上冲的一股烟。 */
    private static void spawnEntry(ClientLevel level, Vec3 c) {
        double S = dev.celestianail.NailScale.S;
        for (int i = 0; i < 3; i++)
            level.addAlwaysVisibleParticle(ParticleTypes.EXPLOSION_EMITTER, true, c.x + RND.nextGaussian() * 3, c.y + 1, c.z + RND.nextGaussian() * 3, 0, 0, 0);
        for (int i = 0; i < 120; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = RND.nextDouble() * 5 * S;
            level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true, c.x + Math.cos(a) * r, c.y + RND.nextDouble() * 4, c.z + Math.sin(a) * r,
                    RND.nextGaussian() * 0.03, 0.25 + RND.nextDouble() * 0.5, RND.nextGaussian() * 0.03);
        }
        ParticleOptions[] debris = {
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.COBBLED_DEEPSLATE.defaultBlockState())};
        for (int i = 0; i < 260; i++) {
            double a = RND.nextDouble() * Math.PI * 2, v = 0.4 + RND.nextDouble() * 1.4;
            level.addAlwaysVisibleParticle(debris[RND.nextInt(debris.length)], true, c.x + Math.cos(a) * 3, c.y + 1, c.z + Math.sin(a) * 3,
                    Math.cos(a) * v * 0.5, 0.6 + RND.nextDouble() * 1.6, Math.sin(a) * v * 0.5);
        }
        for (int i = 0; i < 140; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = 5 + RND.nextDouble() * 12, v = 0.5 + RND.nextDouble();
            level.addAlwaysVisibleParticle(ParticleTypes.CLOUD, true, c.x + Math.cos(a) * r, c.y + 0.6, c.z + Math.sin(a) * r,
                    Math.cos(a) * v, 0.04 + RND.nextDouble() * 0.1, Math.sin(a) * v);
        }
    }

    /** 地下爆炸（镜头在附近时）：火球填满空腔、顶上掉碎石、烟尘翻滚。 */
    private static void spawnBurst(ClientLevel level, Vec3 c) {
        double RX = StrikeTimeline.CAVE_RX, RY = StrikeTimeline.CAVE_RY;
        for (int i = 0; i < 14; i++)
            level.addAlwaysVisibleParticle(ParticleTypes.EXPLOSION_EMITTER, true, c.x + RND.nextGaussian() * RX * 0.3, c.y + RND.nextGaussian() * RY * 0.25,
                    c.z + RND.nextGaussian() * RX * 0.3, 0, 0, 0);
        for (int i = 0; i < 400; i++) {
            double ux = RND.nextGaussian(), uy = RND.nextGaussian(), uz = RND.nextGaussian(), l = Math.sqrt(ux * ux + uy * uy + uz * uz) + 1e-6;
            double r = Math.pow(RND.nextDouble(), 0.5) * 0.85, v = 0.6 + RND.nextDouble() * 1.6;
            level.addAlwaysVisibleParticle(i % 3 == 0 ? ParticleTypes.FLAME : ParticleTypes.LARGE_SMOKE, true,
                    c.x + ux / l * RX * r, c.y + uy / l * RY * r, c.z + uz / l * RX * r, ux / l * v * 0.4, uy / l * v * 0.3, uz / l * v * 0.4);
        }
        ParticleOptions[] debris = {
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DEEPSLATE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.MAGMA_BLOCK.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.GRAVEL.defaultBlockState())};
        for (int i = 0; i < 500; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = Math.sqrt(RND.nextDouble()) * RX * 0.85;
            double top = c.y + RY * Math.sqrt(Math.max(0, 1 - (r / RX) * (r / RX))) * 0.9;
            level.addAlwaysVisibleParticle(debris[RND.nextInt(debris.length)], true, c.x + Math.cos(a) * r, top - RND.nextDouble() * 4, c.z + Math.sin(a) * r,
                    RND.nextGaussian() * 0.05, -0.2 - RND.nextDouble() * 0.6, RND.nextGaussian() * 0.05);
        }
    }

    private static void spawnDebris(ClientLevel level, Vec3 c, dev.celestianail.strike.StrikePower pw) {
        double R = pw.craterRadius();
        for (int i = 0; i < 10; i++)
            level.addAlwaysVisibleParticle(ParticleTypes.EXPLOSION_EMITTER, true, c.x + RND.nextGaussian() * 8 * dev.celestianail.NailScale.S, c.y + 2 + RND.nextDouble() * 6, c.z + RND.nextGaussian() * 8 * dev.celestianail.NailScale.S, 0, 0, 0);
        for (int i = 0; i < 160; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = RND.nextDouble() * 14 * dev.celestianail.NailScale.S;
            level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true, c.x + Math.cos(a) * r, c.y + RND.nextDouble() * 8, c.z + Math.sin(a) * r,
                    RND.nextGaussian() * 0.02, 0.12 + RND.nextDouble() * 0.35, RND.nextGaussian() * 0.02);
        }
        for (int i = 0; i < 260; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = 4 + RND.nextDouble() * R;
            double v = 0.8 + RND.nextDouble() * 1.8;
            level.addAlwaysVisibleParticle(ParticleTypes.CLOUD, true, c.x + Math.cos(a) * r, c.y + 1 + RND.nextDouble() * 3, c.z + Math.sin(a) * r,
                    Math.cos(a) * v, 0.05 + RND.nextDouble() * 0.2, Math.sin(a) * v);
        }
        ParticleOptions[] debris = {
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DEEPSLATE.defaultBlockState()),
                new BlockParticleOption(ParticleTypes.BLOCK, Blocks.MAGMA_BLOCK.defaultBlockState())};
        for (int i = 0; i < 320; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = RND.nextDouble() * R * 0.8;
            double v = 0.6 + RND.nextDouble() * 2.2;
            level.addAlwaysVisibleParticle(debris[RND.nextInt(debris.length)], true, c.x + Math.cos(a) * r, c.y + 1, c.z + Math.sin(a) * r,
                    Math.cos(a) * v * 0.6, 0.6 + RND.nextDouble() * 1.8, Math.sin(a) * v * 0.6);
        }
        for (int i = 0; i < 120; i++) {
            double a = RND.nextDouble() * Math.PI * 2;
            level.addAlwaysVisibleParticle(ParticleTypes.END_ROD, true, c.x + RND.nextGaussian() * 4, c.y + 3 + RND.nextDouble() * 10, c.z + RND.nextGaussian() * 4,
                    Math.cos(a) * (0.3 + RND.nextDouble()), 0.2 + RND.nextDouble() * 0.9, Math.sin(a) * (0.3 + RND.nextDouble()));
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) { ACTIVE.clear(); return; }
        for (Impact im : ACTIVE) {
            double t = im.seconds(0);
            if (im.burst()) { burstTick(mc, im, t); continue; }
            double arrive = im.power.shockTime(im.dist);   // 爆炸声就是冲击波本身
            if (!im.heard && t >= arrive) {
                im.heard = true;
                float vol = (float) Math.max(0.15, 1.0 - im.dist / 2000.0);
                if (im.entry()) vol *= 0.55f;                     // 贯穿打击碰到地表：一声闷响，大的在后头（地下）
                // 400 格内是近处的爆炸（清脆的炸裂 + 碎石雨），更远只剩低沉的轰鸣
                play(im.dist < FRAMES_RANGE && im.surface() ? dev.celestianail.NailSounds.IMPACT_NEAR.get() : dev.celestianail.NailSounds.IMPACT_FAR.get(),
                        im.entry() ? 1.2f : 1.0f, vol);
                if (im.shakeAmp > 0.01) ClientShake.add(im.shakeAmp, im.entry() ? 1.5 : 3.5, 1.5);
            }
        }
        for (Impact im : ACTIVE) if (im.surface()) frontParticles(mc.level, im, im.seconds(0));
        ACTIVE.removeIf(im -> im.seconds(0) > (im.burst() ? 12 : Math.max(32, im.power.shockTime(im.dist) + 6)));
    }

    /**
     * 地下爆炸：声音和震动走岩石（约 3 km/s，几乎立刻到），镜头离爆心越近越响、越震；空腔、矿道里的人听到的是近处的炸裂声。
     * 约 0.6 秒后贯穿孔里喷出火光和尘柱（孔像炮管），持续几秒；镜头在地下（头顶没有天空）时，身边的空气里涌过一阵烟尘，背离爆心的方向。
     */
    private static void burstTick(Minecraft mc, Impact im, double t) {
        ClientLevel level = mc.level;
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        double arrive = im.dist / 3000.0;
        if (!im.heard && t >= arrive) {
            im.heard = true;
            boolean near = im.dist < StrikeTimeline.CAVE_RX * 4;
            float vol = (float) Math.max(0.12, 1.0 - im.dist / 1400.0);
            play(near ? dev.celestianail.NailSounds.IMPACT_NEAR.get() : dev.celestianail.NailSounds.IMPACT_FAR.get(), near ? 0.85f : 0.7f, vol);
            if (im.shakeAmp > 0.01) ClientShake.add(im.shakeAmp, 4.0, near ? 2.0 : 1.2);
        }
        Vec3 hole = new Vec3(im.pos.x, im.aux, im.pos.z);
        double dh = cam.distanceTo(hole);
        // 孔口喷出的火光和尘柱
        if (t > 0.6 && t < 6.0 && dh < 500) {
            double k = t < 1.4 ? 1.0 : Math.max(0, 1 - (t - 1.4) / 4.6);
            int n = (int) Math.round(30 * k);
            for (int i = 0; i < n; i++) {
                double a = RND.nextDouble() * Math.PI * 2, r = RND.nextDouble() * StrikeTimeline.SHAFT_RADIUS;
                double up = (1.5 + RND.nextDouble() * 2.5) * (0.4 + 0.6 * k);
                level.addAlwaysVisibleParticle(i % 4 == 0 ? ParticleTypes.FLAME : i % 4 == 1 ? ParticleTypes.LAVA : ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                        hole.x + Math.cos(a) * r, hole.y + 0.5, hole.z + Math.sin(a) * r, RND.nextGaussian() * 0.08, up, RND.nextGaussian() * 0.08);
            }
            if (t < 1.4) for (int i = 0; i < 8; i++)
                level.addAlwaysVisibleParticle(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.COBBLED_DEEPSLATE.defaultBlockState()), true,
                        hole.x + RND.nextGaussian() * 2, hole.y + 1, hole.z + RND.nextGaussian() * 2, RND.nextGaussian() * 0.3, 2.0 + RND.nextDouble() * 2.5, RND.nextGaussian() * 0.3);
        }
        if (!im.jetDone && t > 0.6) {
            im.jetDone = true;
            if (dh < 900) for (int i = 0; i < 3; i++)
                level.addAlwaysVisibleParticle(ParticleTypes.EXPLOSION_EMITTER, true, hole.x, hole.y + 2 + i * 4, hole.z, 0, 0, 0);
        }
        // 地下：烟尘顺着矿道涌过来（冲击波按约 400 m/s 走到镜头这里以后的几秒）
        net.minecraft.core.BlockPos cb = net.minecraft.core.BlockPos.containing(cam);
        boolean underground = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, cb) < 4;
        double reach = im.dist / 400.0;
        if (underground && im.dist < 200 && t > reach && t < reach + 6) {
            double k = 1 - (t - reach) / 6;
            Vec3 dir = cam.subtract(im.pos).normalize();
            for (int i = 0; i < (int) (24 * k); i++) {
                double px = cam.x + RND.nextGaussian() * 6, py = cam.y + RND.nextGaussian() * 2.5, pz = cam.z + RND.nextGaussian() * 6;
                if (!level.getBlockState(net.minecraft.core.BlockPos.containing(px, py, pz)).isAir()) continue;
                double v = 0.3 + 0.5 * k;
                level.addAlwaysVisibleParticle(i % 3 == 0 ? ParticleTypes.LARGE_SMOKE : ParticleTypes.CAMPFIRE_COSY_SMOKE, true, px, py, pz,
                        dir.x * v + RND.nextGaussian() * 0.05, dir.y * v * 0.3, dir.z * v + RND.nextGaussian() * 0.05);
            }
        }
    }

    /** 冲击波前沿经过的地方：掀起一圈贴地尘土；有树叶的地方吹出一团叶子碎片（服务器同时在删树叶）。 */
    private static void frontParticles(ClientLevel level, Impact im, double t) {
        double r0 = im.power.shockRadius(t - 0.05), r1 = im.power.shockRadius(t);
        if (r1 > im.power.shockRadius() * 1.2 || r1 < im.power.craterRadius()) return;
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        int n = (int) Math.min(80, 20 + r1 * 0.25);
        for (int i = 0; i < n; i++) {
            double a = RND.nextDouble() * Math.PI * 2, r = r0 + (r1 - r0) * RND.nextDouble();
            int x = (int) Math.floor(im.pos.x + Math.cos(a) * r), z = (int) Math.floor(im.pos.z + Math.sin(a) * r);
            if (cam.distanceToSqr(x, cam.y, z) > 320 * 320) continue;
            int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
            double vx = Math.cos(a), vz = Math.sin(a);
            level.addAlwaysVisibleParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE, true, x + 0.5, ground + 0.5, z + 0.5, vx * 0.35, 0.08 + RND.nextDouble() * 0.1, vz * 0.35);
            if (top > ground && r < im.power.leafStripMax()) {
                var leaf = level.getBlockState(new net.minecraft.core.BlockPos(x, top - 1, z));
                if (leaf.is(net.minecraft.tags.BlockTags.LEAVES) || leaf.is(net.minecraft.world.level.block.Blocks.VINE)) {
                    for (int k = 0; k < 6; k++)
                        level.addAlwaysVisibleParticle(new BlockParticleOption(ParticleTypes.BLOCK, leaf), true,
                                x + RND.nextDouble(), top - 1 - RND.nextDouble() * 3, z + RND.nextDouble(),
                                vx * (0.8 + RND.nextDouble()), 0.2 + RND.nextDouble() * 0.4, vz * (0.8 + RND.nextDouble()));
                }
            }
        }
    }

    static void play(SoundEvent sound, float pitch, float volume) {
        logSound(sound.getLocation().getPath(), volume);
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
    }

    /** 自动测试时记录音效播放（gameTime + 音量），录像配音轨用。 */
    public static void logSound(String name, double volume) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || System.getProperty("celestianail.autotest", "false").equals("false")) return;
        CelestiaNailMod.LOG.info("AUTOTEST sound {} {} {}", name, String.format("%.3f", volume), mc.level.getGameTime());
    }

    /** 全屏冲击帧和白闪。 */
    public static final IGuiOverlay OVERLAY = (gui, g, partialTick, width, height) -> {
        if (ACTIVE.isEmpty()) return;
        Impact im = null;
        // 地下爆炸只有附近（空腔、矿道里）看得见；贯穿打击碰到地表只闪一下白光
        for (Impact i : ACTIVE) if ((!i.burst() || i.burstVisible()) && (im == null || i.dist < im.dist)) im = i;
        if (im == null) return;
        double t = im.seconds(partialTick);
        if (t > 1.5) return;
        if (im.entry()) {
            double peak = 0.75 * Math.max(0.1, 1 - im.dist / 1500.0);
            double a = peak * (1.0 - StrikeTimeline.clamp01(t / 0.35));
            if (a > 0) g.fill(0, 0, width, height, argb(a, 0xF4FAFF));
            return;
        }
        if (im.dist < FRAMES_RANGE) {
            ResourceLocation frame = t < 0.1 ? STREAK : t < 0.2 ? BURST : t < 0.3 ? CROSS : null;
            if (frame != null) {
                g.blit(frame, 0, 0, width, height, 0f, 0f, 1024, 512, 1024, 512);
                return;
            }
            double a = Math.pow(1.0 - StrikeTimeline.clamp01((t - 0.3) / 0.45), 2);   // 快速褪去，露出冲击波穹顶
            if (a > 0) g.fill(0, 0, width, height, argb(a, 0xFFFFFF));
        } else {
            double peak = 0.85 * Math.max(0.15, 1 - im.dist / 2500.0);
            double a = peak * (1.0 - StrikeTimeline.clamp01(t / 0.9));
            if (a > 0) g.fill(0, 0, width, height, argb(a, 0xF4FAFF));
        }
    };

    private static int argb(double alpha, int rgb) {
        return ((int) (StrikeTimeline.clamp01(alpha) * 255) << 24) | rgb;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
    }
}

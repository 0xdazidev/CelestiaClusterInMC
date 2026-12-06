package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * 服务器端：进行中的缓降打击（时间线见 DescentTimeline）。天钉本身是一个处在 STATE_DESCENDING 的实体，位置由它自己按曲线算；
 * 这里管它周围的事：以尖端正下方为圆心，爆炸一圈圈往外扩、越往下越猛、零星起火（原版 TNT 爆炸，粒子和声音也是原版的），
 * 碾过路径上的生物，清掉天钉经过的方块，停稳那一刻来一次大爆炸。碎裂的闪光、碎片炸开由客户端看到天钉"缓降 → 悬浮"时自己画（DescentFx）。
 * <p>
 * 三种打法（Kind）：
 * <ul>
 * <li>SURFACE：地表——爆炸在地面那一层往外扩，停稳时天钉正下方大爆炸；</li>
 * <li>SKY：被高空的机器招来——小爆炸在机器那一层往外扩（只炸有方块的地方），尖端穿过机器时在机器那里大爆炸，天钉照常停在悬浮高度；</li>
 * <li>BURROW：被地下的机器招来——天钉在地上钻洞穿下去，钻进地面以后小爆炸在机器那层往外扩，停在机器那层炸出的空腔里（在地下悬浮）。</li>
 * </ul>
 * 不管哪种，天钉经过的地方（冠部那么粗的一根柱子）都清掉，不会有方块卡在天钉身上。
 * 不许破坏方块（mobGriefing 关着）时一律按 SURFACE：爆炸照样有、伤害照样算，只是不炸方块、不点火、不清方块。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class DescentStrike {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("celestianail_descent", Comparator.comparingLong(ChunkPos::toLong));
    /** 冠部炸开的碎石烟尘发给多远的人（远距离粒子最远 512 格）。 */
    private static final double FAR_PARTICLES = 512;
    /** 地面爆炸的火光和烟团（DescentBlastPacket）发给水平距离多远的人。 */
    private static final double BLAST_RANGE = 1536;
    /** 天钉经过时清掉的那根柱子的半径：冠部最宽约 7.6 × S 格，再留一点余量（= 动能打击的下落路径半径）。 */
    private static final double PATH_RADIUS = StrikeTimeline.PATH_RADIUS;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    public enum Kind { SURFACE, SKY, BURROW }

    private static final class Job {
        final ResourceKey<Level> dimension;
        final UUID nail;
        final Kind kind;
        final Vec3 ground;                  // 尖端正下方、原地面上的那一点
        final Vec3 machine;                 // 机器的重心（SURFACE 时就是 ground）
        final double scale;                 // 威力换算出的长度倍数
        final double skyLo, skyHi;          // 高空机器占的高度范围
        final double caveY;                 // 钻地：空腔中心
        final DescentTimeline.Geometry geo;
        final long start;
        final ChunkPos chunk;
        final int ticketRadius;
        double acc;
        int blasts, cleared;
        /** 天钉经过的柱子已经清到多低了（往下清）。 */
        double clearedTo;
        boolean bigDone, entered;
        /** 跟着爆炸外沿走的冲击：剥光树叶、吹掉草木、零星点火（只有地表的打击有）。 */
        BlastFieldJob field;
        /** 钻地：停稳时炸出的空腔。 */
        CaveJob cave;
        /** 地表：停稳时正下方炸出的焦黑浅坑（把前面小爆炸没炸干净的残块一起清掉）。 */
        CraterJob bowl;
        long bowlAt;
        /** 高空机器：大爆炸把机器那一层剩下的方块整片扫掉。 */
        SlabJob slab;
        boolean caveCleaned;
        boolean shattered;
        long shatterAt;

        Job(ResourceKey<Level> dimension, UUID nail, Kind kind, Vec3 ground, Vec3 machine, double scale, double skyLo, double skyHi,
            double caveY, DescentTimeline.Geometry geo, long start) {
            this.dimension = dimension; this.nail = nail; this.kind = kind; this.ground = ground; this.machine = machine;
            this.scale = scale; this.skyLo = skyLo; this.skyHi = skyHi; this.caveY = caveY; this.geo = geo; this.start = start;
            this.chunk = new ChunkPos(BlockPos.containing(ground));
            // 只要爆炸的范围加载着就行（没加载的地方 hasChunk 会跳过）；多加载一圈会一口气生成上百个区块，服务器卡好几秒（2026-11-22 实测）
            double reach = Math.max(geo.reach(), kind == Kind.BURROW ? StrikeTimeline.CAVE_RX * StrikeTimeline.CAVE_SHELL : 16);
            this.ticketRadius = (int) Math.ceil(reach / 16.0);
            this.clearedTo = geo.fromY() + CelestiaNailEntity.NAIL_HEIGHT + 2;
        }

        Vec3 plane() {
            return new Vec3(ground.x, geo.planeY(), ground.z);
        }
    }

    private static final List<Job> ACTIVE = new ArrayList<>();

    private DescentStrike() { }

    /** 指令 / 引导器：在 target（地表上的点）正上方开始一次缓降打击，威力按设置。 */
    public static void start(ServerLevel level, Vec3 target) {
        start(level, StrikePlan.surface(target));
    }

    /**
     * 按打法开始一次缓降打击（被机器招来时按机器在哪一层）。机器在地下、可离基岩太近放不下空腔时返回 false（改用动能打击）。
     */
    public static boolean start(ServerLevel level, StrikePlan plan) {
        boolean grief = level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
        double scale = DescentTimeline.scale(dev.celestianail.NailConfig.tuning().descent());
        Vec3 target = plan.target();
        Kind kind = Kind.SURFACE;
        double caveY = Double.NaN, planeY = Double.NaN, reach = Double.NaN;
        if (grief && plan.mode() == StrikePlan.Mode.SKY) {
            kind = Kind.SKY;
            planeY = plan.machineY();
            reach = skyReach(level, target, plan.skyLo(), plan.skyHi(), scale);
        } else if (grief && (plan.mode() == StrikePlan.Mode.SHALLOW || plan.mode() == StrikePlan.Mode.DEEP)) {
            caveY = plan.burrowCaveY(level.getMinBuildHeight());
            if (Double.isNaN(caveY)) return false;
            kind = Kind.BURROW;
            reach = Math.max(StrikeTimeline.CAVE_RX * 0.9, Math.min(DescentTimeline.FRONT_MAX, StrikeTimeline.CAVE_RX * 1.15 * scale));
        }
        CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
        if (nail == null) return false;
        nail.moveTo(target.x, target.y + DescentTimeline.START_HEIGHT, target.z, level.random.nextFloat() * 360f, 0f);
        nail.startDescent(target.y);
        if (kind == Kind.BURROW) nail.setCave(caveY);
        nail.setDescentShape(scale, planeY, reach);
        level.addFreshEntity(nail);
        Vec3 machine = kind == Kind.SURFACE ? target : new Vec3(target.x, plan.machineY(), target.z);
        Job j = new Job(level.dimension(), nail.getUUID(), kind, target, machine, scale, plan.skyLo(), plan.skyHi(), caveY,
                nail.descentGeometry(), level.getGameTime());
        if (grief && kind == Kind.SURFACE) {
            double R = j.geo.reach();
            j.field = new BlastFieldJob(level, BlockPos.containing(target), 0, R * 0.8, R + 12, 3, R + 6, 0.32);
        }
        level.getChunkSource().addRegionTicket(TICKET, j.chunk, j.ticketRadius, j.chunk);
        ACTIVE.add(j);
        CelestiaNailMod.LOG.info("Celestia descent strike ({}) started over {} in {}: appears {} blocks up, settles at y={} in {} s; power {}% (scale {}), blast plane y={}, reach {}{}",
                kind, target, level.dimension().location(), Math.round(DescentTimeline.START_HEIGHT), Math.round(j.geo.hoverY()), DescentTimeline.SECONDS,
                Math.round(Math.pow(scale, 3) * 100), String.format("%.2f", scale), Math.round(j.geo.planeY()), Math.round(j.geo.reach()),
                kind == Kind.SKY ? ", machine y " + Math.round(plan.skyLo()) + ".." + Math.round(plan.skyHi())
                        : kind == Kind.BURROW ? ", cavity at y=" + Math.round(caveY) + " (machine y=" + Math.round(plan.machineY()) + ")" : "");
        return true;
    }

    /**
     * 高空机器有多大：在机器那一层（skyLo..skyHi）里隔一格取样，找出有方块的地方离轴线的距离，取 90% 的方块都在里面的那个半径再加一圈。
     * 小爆炸只扩到这里（再往外是空气，炸了也白炸）。
     */
    private static double skyReach(ServerLevel level, Vec3 c, double lo, double hi, double scale) {
        int R = (int) Math.ceil(DescentTimeline.FRONT_MAX * Math.max(1, scale));
        int y0 = (int) Math.floor(lo), y1 = (int) Math.ceil(hi);
        List<Double> d = new ArrayList<>();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int cx = (int) Math.floor(c.x), cz = (int) Math.floor(c.z);
        for (int dx = -R; dx <= R; dx += 2)
            for (int dz = -R; dz <= R; dz += 2) {
                double r = Math.sqrt(dx * dx + dz * dz);
                if (r > R || !level.hasChunk((cx + dx) >> 4, (cz + dz) >> 4)) continue;
                for (int y = y0; y <= y1; y += 2) {
                    if (!level.getBlockState(p.set(cx + dx, y, cz + dz)).isAir()) { d.add(r); break; }
                }
            }
        if (d.isEmpty()) return 24;
        d.sort(Double::compare);
        double r90 = d.get((int) Math.floor((d.size() - 1) * 0.9));
        return Math.max(12, Math.min(DescentTimeline.FRONT_MAX * scale, r90 + 8));
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.level.isClientSide || ACTIVE.isEmpty()) return;
        ServerLevel level = (ServerLevel) event.level;
        Iterator<Job> it = ACTIVE.iterator();
        while (it.hasNext()) {
            Job j = it.next();
            if (j.dimension != level.dimension()) continue;
            long now = level.getGameTime();
            double t = (now - j.start) / 20.0;
            Entity e = level.getEntity(j.nail);
            if (j.slab != null && !j.slab.done()) j.slab.tick(12000);
            if (!j.shattered) {
                if (e == null && t > 2) {                         // 天钉被指令清掉了：打击也结束
                    finish(level, j, it);
                    continue;
                }
                double tip = j.geo.tip(t);
                if (grief(level)) clearPath(level, j, tip);
                blasts(level, j, t);
                if (j.field != null && !j.field.done()) j.field.tick(j.geo.front(t) - 2, 6000, 4000);
                if (e instanceof CelestiaNailEntity n) crush(level, n);
                if (now % 20 == 0) vaporizeDrops(level, j, Math.max(j.geo.front(t), 24) + 8);
                if (j.kind == Kind.SKY && !j.bigDone && tip <= j.machine.y) {
                    j.bigDone = true;
                    bigBlast(level, j, j.machine);
                }
                if (j.kind == Kind.BURROW && !j.entered && tip <= j.ground.y) {
                    j.entered = true;
                    entryBlast(level, j);
                }
                if (t >= DescentTimeline.SECONDS) {
                    j.shattered = true;
                    j.shatterAt = now;
                    shatter(level, j, e instanceof CelestiaNailEntity n ? n : null);
                }
            } else {
                long since = now - j.shatterAt;
                if (since == 20 || since == 60) vaporizeDrops(level, j, j.geo.reach() + 10);
                // 停稳那一下的冲击把外沿以外一圈也扫掉
                if (j.field != null && !j.field.done()) j.field.tick(j.geo.reach() + 12, 6000, 4000);
                if (j.bowl != null && !j.bowl.done()) {
                    j.bowl.tick(10 + (now - j.bowlAt) / 20.0 * 90, 8000);
                    if (j.bowl.done()) CelestiaNailMod.LOG.info("Celestia descent final blast bowl done: {} block ops", j.bowl.ops());
                }
                if (j.cave != null && !j.cave.done()) {
                    j.cave.tick(8 + since / 20.0 * 60, 6000);
                    if (j.cave.done()) CelestiaNailMod.LOG.info("Celestia descent cavity done: {} block ops in {} ms", j.cave.ops(), String.format("%.1f", j.cave.millis()));
                }
                if (j.cave != null && j.cave.done() && !j.caveCleaned) {
                    j.caveCleaned = true;
                    Vec3 b = new Vec3(j.ground.x, j.caveY, j.ground.z);
                    double rx = StrikeTimeline.CAVE_RX * 1.3, ry = StrikeTimeline.CAVE_RY * 1.3;
                    for (Entity d : level.getEntities((Entity) null, new AABB(b.x - rx, b.y - ry, b.z - rx, b.x + rx, b.y + ry, b.z + rx),
                            d -> d instanceof ItemEntity || d instanceof ExperienceOrb))
                        if (j.cave.rho(d.getX(), d.getY(), d.getZ()) < 1.3) d.discard();
                }
                boolean fieldDone = j.field == null || j.field.done();
                boolean caveDone = j.cave == null || j.caveCleaned;
                boolean bowlDone = j.bowl == null || j.bowl.done();
                boolean slabDone = j.slab == null || j.slab.done();
                if (since > 100 && fieldDone && caveDone && bowlDone && slabDone) {
                    CelestiaNailMod.LOG.info("Celestia descent ({}) over {}: {} blasts, {} path blocks cleared, big blast {}{}", j.kind, j.ground, j.blasts, j.cleared,
                            j.bigDone ? "done" : "not done", j.field == null ? "" : String.format(", %d leaves + %d plants stripped, %d fires, %d of %d columns skipped (not loaded), field %.1f ms%s",
                                    j.field.leaves(), j.field.plants(), j.field.fires(), j.field.skipped(), j.field.columns(), j.field.millis(),
                                    System.getProperty("celestianail.autotest", "false").equals("false") ? "" : "; audit: " + j.field.audit()));
                    finish(level, j, it);
                }
            }
        }
    }

    private static void finish(ServerLevel level, Job j, Iterator<Job> it) {
        level.getChunkSource().removeRegionTicket(TICKET, j.chunk, j.ticketRadius, j.chunk);
        it.remove();
    }

    private static boolean grief(ServerLevel level) {
        return level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
    }

    private static Level.ExplosionInteraction interaction(ServerLevel level) {
        return grief(level) ? Level.ExplosionInteraction.TNT : Level.ExplosionInteraction.NONE;
    }

    /** 每次小爆炸的威力：原来 3.5–8.8（TNT 是 4），按威力的长度倍数缩放；最多 12（再大原版的爆炸太费）。 */
    private static float power(Job j, double k, RandomSource r) {
        return (float) Math.max(1.2, Math.min(12, (3.5 + 4.0 * k + r.nextDouble() * 1.3) * j.scale));
    }

    /**
     * 这一 tick 的小爆炸：七成落在扩散的外沿一圈，三成落在里面；越往下越密、越猛，有的会点火。
     * <ul>
     * <li>地表：六成炸在最上面（树冠、房顶），四成炸在地面：只炸地面的话，丛林里茂密的树冠把爆炸全挡住了，远处看不出来（2026-11-22 实测）；</li>
     * <li>高空机器：炸在机器那一层有方块的地方（这一列没有方块就换个地方，试几次都没有就算了）；</li>
     * <li>钻地：尖端进了地面才开始，炸在机器那层空腔的范围里（岩石里）。</li>
     * </ul>
     * 爆炸的位置和威力另外发给 1.5 公里内的人画火光和烟团（原版的粒子只发给 64 格内）。
     */
    private static void blasts(ServerLevel level, Job j, double t) {
        double R = j.geo.front(t);
        if (R <= 0) return;
        double k = j.geo.intensity(t);
        // 高空机器、地下空腔的范围比地表的小：次数按范围减一些（高空机器按面积减，平台中间留给天钉自己撞穿；尖端穿过去以后几秒内停下）
        double rate = 0.05 + 0.7 * Math.pow(k, 1.4);
        double rel = j.geo.reach() / (DescentTimeline.FRONT_MAX * j.scale);
        if (j.kind == Kind.SKY) {
            rate *= j.scale * j.scale * Math.max(0.15, rel * rel);
            double after = t - j.geo.frontEnd();
            if (after > 0) rate *= Math.exp(-after / 4.0);
        } else if (j.kind == Kind.BURROW) {
            rate *= j.scale * j.scale * Math.min(1, rel + 0.3);
        } else {
            rate = DescentTimeline.explosionsPerTick(t, j.scale);
        }
        rate = Math.min(2.0, rate);
        j.acc += rate;
        RandomSource r = level.random;
        boolean grief = grief(level);
        float[] fx = new float[4 * Math.min(16, (int) j.acc)];
        int n = 0;
        while (j.acc >= 1) {
            j.acc -= 1;
            double[] at = null;
            for (int tries = 0; tries < (j.kind == Kind.SKY ? 4 : 1) && at == null; tries++) {
                double a = r.nextDouble() * Math.PI * 2;
                double d = r.nextDouble() < 0.7 ? R * (0.72 + 0.28 * r.nextDouble()) : R * Math.sqrt(r.nextDouble()) * 0.75;
                // 高空机器：天钉到之前不炸正中间（天钉要经过的那根柱子），留给天钉自己撞穿
                if (j.kind == Kind.SKY && t < j.geo.frontEnd()) d = Math.max(d, PATH_RADIUS + 2 + r.nextDouble() * 3);
                at = spot(level, j, j.ground.x + Math.cos(a) * d, j.ground.z + Math.sin(a) * d, d, r);
            }
            if (at == null) continue;
            float power = power(j, k, r);
            boolean fire = grief && r.nextDouble() < (j.kind == Kind.BURROW ? 0.08 : 0.25 + 0.4 * k);
            level.explode(null, NailDamage.source(level, j.kind == Kind.BURROW ? NailDamage.BURST : NailDamage.DESCENT_BLAST), null, at[0], at[1], at[2], power, fire, interaction(level));
            j.blasts++;
            if (n * 4 < fx.length) { fx[n * 4] = (float) at[0]; fx[n * 4 + 1] = (float) at[1] + 0.3f; fx[n * 4 + 2] = (float) at[2]; fx[n * 4 + 3] = power; n++; }
        }
        if (n > 0) sendBlasts(level, j.ground, Arrays.copyOf(fx, n * 4));
        if (level.getGameTime() % 100 == 0)
            CelestiaNailMod.LOG.info("Celestia descent ({}) over {}: t={} s, {} blasts so far, {} path blocks cleared, front r={}, intensity {}",
                    j.kind, j.ground, String.format("%.0f", t), j.blasts, j.cleared, Math.round(R), String.format("%.2f", k));
    }

    /** 一次小爆炸炸在哪（x, y, z）；这里炸不了（没加载、高空机器那一列没有方块）返回 null。 */
    private static double[] spot(ServerLevel level, Job j, double fx, double fz, double d, RandomSource r) {
        int x = (int) Math.floor(fx), z = (int) Math.floor(fz);
        if (!level.hasChunk(x >> 4, z >> 4)) return null;
        switch (j.kind) {
            case SKY -> {
                // 机器那一层：从离重心近的高度往外找一格有方块的
                BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
                int my = (int) Math.floor(j.machine.y), lo = (int) Math.floor(j.skyLo), hi = (int) Math.ceil(j.skyHi);
                for (int k = 0; k <= Math.max(my - lo, hi - my); k++) {
                    for (int s = -1; s <= 1; s += 2) {
                        int y = my + s * k;
                        if (y < lo || y > hi) continue;
                        if (!level.getBlockState(p.set(x, y, z)).isAir()) return new double[]{x + 0.5, y + 0.5, z + 0.5};
                        if (k == 0) break;
                    }
                }
                return null;
            }
            case BURROW -> {
                // 空腔那一层：离中心越远，上下的范围越扁（椭球）
                double ry = StrikeTimeline.CAVE_RY * Math.sqrt(Math.max(0.05, 1 - Math.pow(Math.min(1, d / Math.max(1, j.geo.reach())), 2)));
                double y = j.caveY + (r.nextDouble() * 2 - 1) * ry * 0.85;
                return new double[]{x + 0.5, y, z + 0.5};
            }
            default -> {
                boolean top = r.nextDouble() < 0.6;
                int y = level.getHeight(top ? Heightmap.Types.MOTION_BLOCKING : Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                return new double[]{x + 0.5, y + 0.2, z + 0.5};
            }
        }
    }

    private static void sendBlasts(ServerLevel level, Vec3 c, float[] fx) {
        dev.celestianail.network.DescentBlastPacket pkt = new dev.celestianail.network.DescentBlastPacket(fx);
        for (ServerPlayer p : level.players()) {
            double dx = p.getX() - c.x, dz = p.getZ() - c.z;
            if (dx * dx + dz * dz <= BLAST_RANGE * BLAST_RANGE) dev.celestianail.network.NailNetwork.sendTo(p, pkt);
        }
    }

    /**
     * 天钉经过的地方：尖端从上一 tick 的高度降到现在的高度，这一段（半径 PATH_RADIUS 的柱子，边缘带点起伏）里的方块全部清掉，
     * 不掉落、容器先清空；基岩这类挖不动的不动。钻地时孔壁和孔口冒碎石、尘土，隔一会儿响一声岩石碎裂。
     */
    private static void clearPath(ServerLevel level, Job j, double tip) {
        double bottom = Math.max(tip - 0.5, j.geo.hoverY() - 0.5);
        if (bottom >= j.clearedTo) return;
        int y1 = (int) Math.floor(j.clearedTo), y0 = (int) Math.floor(bottom);
        j.clearedTo = bottom;
        int top = Math.min(y1, level.getMaxBuildHeight() - 1), bot = Math.max(y0, level.getMinBuildHeight() + 1);
        if (bot > top) return;
        int cx = (int) Math.floor(j.ground.x), cz = (int) Math.floor(j.ground.z);
        int R = (int) Math.ceil(PATH_RADIUS + 1);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int here = 0;
        BlockState sample = null;
        for (int y = bot; y <= top; y++)
            for (int dx = -R; dx <= R; dx++)
                for (int dz = -R; dz <= R; dz++) {
                    double edge = PATH_RADIUS + 0.7 * Math.sin(Math.atan2(dz, dx) * 5 + y * 0.37);
                    if (dx * dx + dz * dz > edge * edge) continue;
                    p.set(cx + dx, y, cz + dz);
                    if (!level.hasChunk(p.getX() >> 4, p.getZ() >> 4)) continue;
                    BlockState st = level.getBlockState(p);
                    if (st.isAir() || CraterJob.unbreakable(level, st, p)) continue;
                    if (st.hasBlockEntity()) net.minecraft.world.Clearable.tryClear(level.getBlockEntity(p));
                    if (sample == null && st.getFluidState().isEmpty()) sample = st;
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
                    here++;
                }
        j.cleared += here;
        if (here > 20) {
            double my = (bot + top) * 0.5;
            Vec3 at = new Vec3(j.ground.x, my, j.ground.z);
            BlockState debris = sample != null ? sample : Blocks.STONE.defaultBlockState();
            particles(level, at, 256, new BlockParticleOption(ParticleTypes.BLOCK, debris), Math.min(200, here / 3), PATH_RADIUS * 0.7, 1.5, PATH_RADIUS * 0.7, 0.6);
            particles(level, at, 256, ParticleTypes.CAMPFIRE_COSY_SMOKE, Math.min(40, here / 20), PATH_RADIUS * 0.6, 1.0, PATH_RADIUS * 0.6, 0.04);
            if (level.getGameTime() % 6 == 0)
                level.playSound(null, j.ground.x, my, j.ground.z, SoundEvents.DEEPSLATE_BREAK, SoundSource.BLOCKS, 6f, 0.5f + level.random.nextFloat() * 0.2f);
        }
        // 钻地：孔口一直往外喷尘土和碎石（地面上的人看到的就是这个）
        if (j.kind == Kind.BURROW && j.entered && level.getGameTime() % 3 == 0) {
            Vec3 hole = new Vec3(j.ground.x, j.ground.y + 1, j.ground.z);
            particles(level, hole, 384, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, 16, PATH_RADIUS * 0.6, 0.5, PATH_RADIUS * 0.6, 0.06);
            particles(level, hole, 256, new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()), 30, PATH_RADIUS * 0.5, 0.5, PATH_RADIUS * 0.5, 0.9);
        }
    }

    /** 粒子发给 range 格内的人（强制远距离显示：普通的 sendParticles 只发给 32 格内）。 */
    private static void particles(ServerLevel level, Vec3 c, double range, net.minecraft.core.particles.ParticleOptions type, int count,
                                  double dx, double dy, double dz, double speed) {
        for (ServerPlayer p : level.players())
            if (p.distanceToSqr(c) <= range * range) level.sendParticles(p, type, true, c.x, c.y, c.z, count, dx, dy, dz, speed);
    }

    /** 天钉碾过的地方：被天钉身子挤到的生物直接压死（三千多吨的石柱）。 */
    private static void crush(ServerLevel level, CelestiaNailEntity n) {
        double r = 3.2 * dev.celestianail.NailScale.S;
        AABB box = new AABB(n.getX() - r, n.getY() - 1, n.getZ() - r, n.getX() + r, n.getY() + CelestiaNailEntity.NAIL_HEIGHT, n.getZ() + r);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, DescentStrike::canHurt))
            e.hurt(NailDamage.source(level, NailDamage.CRUSH), 10000f);
    }

    private static boolean canHurt(Entity e) {
        if (!e.isAlive()) return false;
        if (e instanceof Player p) return !p.isCreative() && !p.isSpectator();
        return true;
    }

    /** 爆炸掉出来的东西被高温烧掉（几百次 TNT 级的爆炸会掉出上万个掉落物，服务器扛不住）：只清刚掉出来的。 */
    private static void vaporizeDrops(ServerLevel level, Job j, double radius) {
        Vec3 c = j.plane();
        double lo = Math.min(c.y, j.ground.y) - 50, hi = Math.max(c.y, j.ground.y) + 60;
        AABB box = new AABB(c.x - radius, lo, c.z - radius, c.x + radius, hi, c.z + radius);
        for (Entity e : level.getEntities((Entity) null, box, e -> (e instanceof ItemEntity || e instanceof ExperienceOrb) && e.tickCount < 60))
            e.discard();
    }

    /** 钻地：尖端碰到地面的那一下——孔口炸开一圈、碎石尘土往上冲（大的在后头，地下）。 */
    private static void entryBlast(ServerLevel level, Job j) {
        Vec3 g = j.ground;
        level.explode(null, NailDamage.source(level, j.kind == Kind.BURROW ? NailDamage.BURST : NailDamage.DESCENT_BLAST), null, g.x, g.y + 0.5, g.z, (float) Math.min(10, 6 * j.scale), false, interaction(level));
        sendBlasts(level, g, new float[]{(float) g.x, (float) g.y + 1, (float) g.z, (float) (10 * j.scale)});
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(g) > FAR_PARTICLES * FAR_PARTICLES) continue;
            level.sendParticles(p, ParticleTypes.EXPLOSION_EMITTER, true, g.x, g.y + 2, g.z, 4, 4, 2, 4, 0);
            level.sendParticles(p, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true, g.x, g.y + 2, g.z, 120, PATH_RADIUS * 0.6, 2, PATH_RADIUS * 0.6, 0.15);
            level.sendParticles(p, new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()), true, g.x, g.y + 2, g.z, 300,
                    PATH_RADIUS, 2, PATH_RADIUS, 1.2);
        }
        CelestiaNailMod.LOG.info("Celestia descent over {}: the tip entered the ground, drilling down to the cavity at y={}", g, Math.round(j.caveY));
    }

    /**
     * 在 c（机器那里）的大爆炸：正中一次，外面再炸一圈（高空机器只炸有方块的地方）；附近的生物被掀翻、受伤。
     * 地表的打击就是天钉正下方的地面（停稳那一刻）。
     */
    private static void bigBlast(ServerLevel level, Job j, Vec3 c) {
        boolean grief = grief(level);
        double f = j.scale;
        level.explode(null, NailDamage.source(level, j.kind == Kind.BURROW ? NailDamage.BURST : NailDamage.DESCENT_BLAST), null, c.x, c.y, c.z, (float) Math.min(16, 16 * f), grief && j.kind != Kind.BURROW, interaction(level));
        int ringN = 12;
        float[] fx = new float[4 * (ringN + 1)];
        fx[0] = (float) c.x; fx[1] = (float) c.y + 1; fx[2] = (float) c.z; fx[3] = (float) (24 * f);     // 正中那一团画大一些
        int m = 1;
        RandomSource r = level.random;
        double ringR = j.kind == Kind.SKY ? Math.min(j.geo.reach() * 0.7, 20 * f) : j.kind == Kind.BURROW ? StrikeTimeline.CAVE_RX * 0.55 : 34 * f;
        for (int i = 0; i < ringN; i++) {
            double a = i * Math.PI * 2 / ringN + r.nextDouble() * 0.3, d = ringR * (0.8 + 0.4 * r.nextDouble());
            double[] at = spot(level, j, c.x + Math.cos(a) * d, c.z + Math.sin(a) * d, d, r);
            if (at == null) continue;
            if (j.kind == Kind.SURFACE) at[1] += 0.1;
            float pw = (float) Math.min(12, 10 * f);
            level.explode(null, NailDamage.source(level, j.kind == Kind.BURROW ? NailDamage.BURST : NailDamage.DESCENT_BLAST), null, at[0], at[1], at[2], pw, grief && j.kind == Kind.SURFACE && r.nextBoolean(), interaction(level));
            fx[m * 4] = (float) at[0]; fx[m * 4 + 1] = (float) at[1] + 0.5f; fx[m * 4 + 2] = (float) at[2]; fx[m * 4 + 3] = (float) (13 * f); m++;
        }
        sendBlasts(level, c, Arrays.copyOf(fx, m * 4));
        knock(level, c, 64 * f, 30);
        // 原版的爆炸炸不动前面小爆炸剩下的石头块（2026-11-22 用户："最后一次大爆炸威力太小，周围没清干净的几块石头都没清掉"）：
        // 地表在正下方炸出一个焦黑的浅坑（和撞击坑一样的做法，按冲击波前沿往外挖）；高空机器把机器那一层、机器范围内剩下的方块整片扫掉
        if (grief && j.kind == Kind.SURFACE) {
            double br = Math.max(10, Math.min(60, 26 * f)), bd = Math.max(4, Math.min(22, 9 * f));
            j.bowl = new CraterJob(level, BlockPos.containing(c.x, c.y - 0.5, c.z), br, bd);
            j.bowlAt = level.getGameTime();
            j.bowl.tick(10, 8000);
        } else if (grief && j.kind == Kind.SKY) {
            j.slab = new SlabJob(level, c, j.geo.reach() + 5, (int) Math.floor(j.skyLo) - 2, (int) Math.ceil(j.skyHi) + 2);
            j.slab.tick(12000);
        }
        if (j.kind == Kind.SKY) {
            for (ServerPlayer p : level.players()) {
                if (p.distanceToSqr(c) > FAR_PARTICLES * FAR_PARTICLES) continue;
                level.sendParticles(p, ParticleTypes.EXPLOSION_EMITTER, true, c.x, c.y, c.z, 10, 8, 3, 8, 0);
                level.sendParticles(p, new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()), true, c.x, c.y, c.z, 600, 12, 4, 12, 1.2);
            }
        }
        CelestiaNailMod.LOG.info("Celestia descent ({}) big blast at {} {} {}", j.kind, Math.round(c.x), Math.round(c.y), Math.round(c.z));
    }

    /**
     * 高空机器的大爆炸：机器那一层（ylo..yhi）、离轴线 radius 格以内的方块全部清掉（边缘带点起伏），从中心往外、每 tick 有上限。
     * 不掉落、容器先清空，挖不动的（基岩之类）不动。
     */
    static final class SlabJob {
        private final ServerLevel level;
        private final int cx, cz, ylo, yhi;
        private final double radius;
        private final List<int[]> columns = new ArrayList<>();
        private int index;
        long ops;

        SlabJob(ServerLevel level, Vec3 c, double radius, int ylo, int yhi) {
            this.level = level;
            this.cx = (int) Math.floor(c.x); this.cz = (int) Math.floor(c.z);
            this.radius = radius; this.ylo = Math.max(level.getMinBuildHeight(), ylo); this.yhi = Math.min(level.getMaxBuildHeight() - 1, yhi);
            int r = (int) Math.ceil(radius + 2);
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    double edge = radius + 1.5 * Math.sin(Math.atan2(dz, dx) * 4 + 1.3) + 1.0 * Math.sin(Math.atan2(dz, dx) * 9);
                    if (dx * dx + dz * dz <= edge * edge) columns.add(new int[]{dx, dz});
                }
            columns.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
        }

        boolean done() { return index >= columns.size(); }

        void tick(int budget) {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            int used = 0;
            while (index < columns.size() && used < budget) {
                int[] col = columns.get(index++);
                int x = cx + col[0], z = cz + col[1];
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                for (int y = ylo; y <= yhi; y++) {
                    used++;
                    BlockState st = level.getBlockState(p.set(x, y, z));
                    if (st.isAir() || CraterJob.unbreakable(level, st, p)) continue;
                    if (st.hasBlockEntity()) net.minecraft.world.Clearable.tryClear(level.getBlockEntity(p));
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
                    ops++;
                }
            }
            if (done()) CelestiaNailMod.LOG.info("Celestia descent: sky machine layer swept, {} blocks cleared (r={}, y {}..{})", ops, Math.round(radius), ylo, yhi);
        }
    }

    /** 冲击波：c 附近 R 格内的生物被掀翻、受伤（最多 maxDamage）。 */
    private static void knock(ServerLevel level, Vec3 c, double R, double maxDamage) {
        AABB box = new AABB(c.x - R, c.y - R, c.z - R, c.x + R, c.y + R, c.z + R);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, DescentStrike::canHurt)) {
            double d = e.position().distanceTo(c);
            if (d > R) continue;
            double f = 1 - d / R;
            e.hurt(NailDamage.source(level, NailDamage.DESCENT_BLAST), (float) (maxDamage * f * f + 2));
            Vec3 away = e.position().subtract(c).normalize();
            e.push(away.x * 2.0 * f, 0.5 * f + 0.2, away.z * 2.0 * f);
            e.hurtMarked = true;
        }
    }

    /**
     * 停稳的那一刻：
     * <ul>
     * <li>地表：天钉正下方一次大爆炸，外面再炸一圈；</li>
     * <li>高空机器：机器在悬浮高度以下（尖端没穿过它）的话，这时候在机器那里大爆炸；</li>
     * <li>钻地：在机器那里大爆炸，炸出空腔（CaveJob，和贯穿打击的一样），空腔里的东西全没了。</li>
     * </ul>
     * 冠部附近的生物被冲击波掀翻、受伤。天钉碎裂（变成破损版、碎片炸开）是实体自己在同一 tick 做的；闪光、震屏、声音客户端画。
     */
    private static void shatter(ServerLevel level, Job j, CelestiaNailEntity n) {
        double hover = n != null ? n.hoverY() : j.geo.hoverY();
        double crownY = hover + 40 * dev.celestianail.NailScale.S;
        Vec3 crown = new Vec3(j.ground.x, crownY, j.ground.z);
        switch (j.kind) {
            case SURFACE -> {
                int cy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(j.ground.x), (int) Math.floor(j.ground.z));
                bigBlast(level, j, new Vec3(j.ground.x, cy + 0.5, j.ground.z));
                j.bigDone = true;
            }
            case SKY -> {
                if (!j.bigDone) { j.bigDone = true; bigBlast(level, j, j.machine); }
            }
            case BURROW -> {
                j.bigDone = true;
                bigBlast(level, j, j.machine);
                if (grief(level)) {
                    j.cave = new CaveJob(level, j.ground.x, j.caveY, j.ground.z);
                    j.cave.tick(8, 6000);
                }
                // 空腔和碎裂带里的生物直接没了
                double rx = StrikeTimeline.CAVE_RX * StrikeTimeline.CAVE_SHELL, ry = StrikeTimeline.CAVE_RY * StrikeTimeline.CAVE_SHELL;
                Vec3 b = new Vec3(j.ground.x, j.caveY, j.ground.z);
                for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(b.x - rx, b.y - ry, b.z - rx, b.x + rx, b.y + ry, b.z + rx), DescentStrike::canHurt)) {
                    double ux = (e.getX() - b.x) / rx, uy = (e.getY() - b.y) / ry, uz = (e.getZ() - b.z) / rx;
                    if (ux * ux + uy * uy + uz * uz <= 1) e.hurt(NailDamage.source(level, NailDamage.BURST), 10000f);
                }
            }
        }
        // 冠部炸开：碎石和烟尘（所有 512 格内的人都看得到；地下的只有附近的人）
        double range = j.kind == Kind.BURROW ? 160 : FAR_PARTICLES;
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(crown) > range * range) continue;
            level.sendParticles(p, ParticleTypes.EXPLOSION_EMITTER, true, crown.x, crown.y, crown.z, 8, 6, 5, 6, 0);
            level.sendParticles(p, ParticleTypes.CLOUD, true, crown.x, crown.y, crown.z, 160, 8, 6, 8, 0.5);
            level.sendParticles(p, ParticleTypes.END_ROD, true, crown.x, crown.y, crown.z, 120, 4, 4, 4, 0.9);
        }
        knock(level, crown, 48 * j.scale, 24);
        CelestiaNailMod.LOG.info("Celestia descent strike ({}) over {} settled at y={} and shattered", j.kind, j.ground, Math.round(hover));
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        ACTIVE.clear();
    }
}

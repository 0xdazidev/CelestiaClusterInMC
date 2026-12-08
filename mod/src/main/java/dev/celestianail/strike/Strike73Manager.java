package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.network.Strike73SyncPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.Clearable;
import net.minecraft.world.damagesource.DamageSource;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 服务器端：7.3 新打击模式（极速动能打击，打击后不留天钉实体）。
 * <p>
 * 必死范围内的玩家在撞击后的演出宽限期内免摔伤，随后汽化。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class Strike73Manager {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("celestianail_strike73", Comparator.comparingLong(ChunkPos::toLong));
    private static final int CRATER_BUDGET = 6000;
    private static final int IMPACT_SHAFT_BUDGET = 4000;
    private static final int BLAST_WRITE_BUDGET = 2800;

    private record Pending(Entity entity, long atGameTime, double distance) { }

    public static final class Strike73 {
        public final int id;
        public final ResourceKey<Level> dimension;
        public final Vec3 target;
        public final StrikePlan plan;
        public final long startGameTime;
        final ChunkPos chunk;
        final int ticketRadius;
        final StrikePower power;
        final boolean hasCaster;
        final UUID casterUuid;
        final Vec3 castPos;
        final float castYaw;
        final double guaranteedKillR;
        final int impactTicks;
        final double launchDur;
        boolean impacted;
        long impactGameTime;
        boolean skyCarved;
        BlastFieldJob blast;
        ShaftJob shaft;
        CaveJob cave;
        TunnelBlastJob tunnel;
        long burstGameTime = Long.MAX_VALUE;
        boolean burst, caveCleaned;
        final List<Pending> pending = new ArrayList<>();
        final List<Pending> vaporizePending = new ArrayList<>();
        final List<Pending> deepPending = new ArrayList<>();

        Strike73(int id, ResourceKey<Level> dimension, StrikePlan plan, long start, @Nullable Player caster) {
            this.id = id;
            this.dimension = dimension;
            this.plan = plan;
            this.target = plan.target();
            this.startGameTime = start;
            this.power = plan.strikePower();
            this.chunk = new ChunkPos(BlockPos.containing(target));
            double reach = Math.max(CraterJob.reach(plan.pitRadius()),
                    plan.mode() == StrikePlan.Mode.DEEP ? StrikeTimeline.CAVE_RX * StrikeTimeline.CAVE_SHELL * 1.15 : 0);
            this.ticketRadius = (int) Math.ceil(reach / 16.0) + 2;
            this.hasCaster = caster != null;
            if (caster != null) {
                this.casterUuid = caster.getUUID();
                Vec3 look = caster.getViewVector(1.0f);
                Vec3 right = look.cross(new Vec3(0, 1, 0));
                right = right.lengthSqr() < 1e-6 ? new Vec3(1, 0, 0) : right.normalize();
                this.castPos = caster.getEyePosition().add(look.scale(1.15)).add(right.scale(0.42)).add(0, -0.15, 0);
                this.castYaw = caster.getYRot();
            } else {
                this.casterUuid = new UUID(0L, 0L);
                this.castPos = Vec3.ZERO;
                this.castYaw = 0f;
            }
            this.launchDur = Strike73Timeline.launchDuration(hasCaster);
            this.impactTicks = Strike73Timeline.impactTicks(hasCaster);
            this.guaranteedKillR = Strike73Timeline.guaranteedKillRadius(power, hasCaster);
        }

        Vec3 burstCenter() {
            return new Vec3(target.x, plan.caveY(), target.z);
        }
    }

    private static final Map<Integer, Strike73> ACTIVE = new LinkedHashMap<>();
    private static int nextId = 1;

    private Strike73Manager() { }

    public static Strike73 start(ServerLevel level, Vec3 target, @Nullable Player caster) {
        return start(level, StrikePlan.surface(target), caster);
    }

    public static Strike73 start(ServerLevel level, StrikePlan plan, @Nullable Player caster) {
        if (plan.mode() != StrikePlan.Mode.SURFACE && !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) {
            plan = StrikePlan.surface(plan.target());
        }
        Strike73 s = new Strike73(nextId++, level.dimension(), plan, level.getGameTime(), caster);
        ACTIVE.put(s.id, s);
        if (caster != null) caster.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        level.getChunkSource().addRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
        Strike73SyncPacket pkt = toPacket(level, s);
        for (ServerPlayer p : nearby(level, s.target, StrikeTimeline.BROADCAST_RANGE)) {
            NailNetwork.sendTo(p, pkt);
        }
        CelestiaNailMod.LOG.info("Celestia 7.3 strike #{} started at {} in {} (caster={}, {})",
                s.id, s.target, level.dimension().location(), s.hasCaster, plan.describe());
        return s;
    }

    private static Strike73SyncPacket toPacket(ServerLevel level, Strike73 s) {
        int pm = s.plan.mode() == StrikePlan.Mode.DEEP ? 1 : 0;
        double cy = Double.isNaN(s.plan.caveY()) ? 0.0 : s.plan.caveY();
        double pen = s.plan.mode() == StrikePlan.Mode.DEEP ? StrikeTimeline.penetrationSeconds(s.plan.burstDepth()) : 0.0;
        int elapsed = (int) Math.max(0L, level.getGameTime() - s.startGameTime);
        return new Strike73SyncPacket(
                s.id, s.target.x, s.target.y, s.target.z, elapsed, (float) s.power.p(),
                pm, s.plan.pitDepth(), cy, pen,
                s.hasCaster, s.casterUuid, s.castPos.x, s.castPos.y, s.castPos.z, s.castYaw
        );
    }

    private static List<ServerPlayer> nearby(ServerLevel level, Vec3 target, double range) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            double dx = p.getX() - target.x, dz = p.getZ() - target.z;
            if (dx * dx + dz * dz <= range * range) out.add(p);
        }
        return out;
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.level.isClientSide || ACTIVE.isEmpty()) return;
        ServerLevel level = (ServerLevel) event.level;
        Iterator<Strike73> it = ACTIVE.values().iterator();
        while (it.hasNext()) {
            Strike73 s = it.next();
            if (s.dimension != level.dimension()) continue;
            long t = level.getGameTime() - s.startGameTime;
            if (!s.impacted) {
                double portalT = t / 20.0 - s.launchDur;
                if (portalT >= Strike73Timeline.FALL_START_T) {
                    pathDamage(level, s, portalT);
                    if (s.plan.mode() == StrikePlan.Mode.SKY && !s.skyCarved
                            && s.target.y + Strike73Timeline.altitude(portalT) <= s.plan.skyHi()) {
                        s.skyCarved = true;
                        carveSkyPath(level, s);
                    }
                }
                if (t >= s.impactTicks) impact(level, s);
                continue;
            }
            // 必死动画玩家在白闪前保持免摔死，到点汽化
            s.vaporizePending.removeIf(p -> {
                Entity e = p.entity();
                if (!e.isAlive()) return true;
                e.fallDistance = 0f;
                if (level.getGameTime() < p.atGameTime()) return false;
                if (e instanceof LivingEntity le && canHurt(le)) {
                    le.hurt(NailDamage.source(level, NailDamage.IMPACT), 10000f);
                }
                return true;
            });

            if (s.plan.mode() == StrikePlan.Mode.DEEP) {
                if (deepTick(level, s) && s.vaporizePending.isEmpty()) {
                    level.getChunkSource().removeRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
                    it.remove();
                }
                continue;
            }
            long since = level.getGameTime() - s.impactGameTime;
            double front = s.power.shockRadius(since / 20.0);
            if (s.shaft != null && !s.shaft.done()) s.shaft.tick(IMPACT_SHAFT_BUDGET);
            if (s.blast != null && !s.blast.done()) s.blast.tick(front, 40000, BLAST_WRITE_BUDGET);
            s.pending.removeIf(p -> {
                if (level.getGameTime() < p.atGameTime()) return false;
                shock(level, s, p.entity(), p.distance());
                return true;
            });
            boolean terrainDone = (s.shaft == null || s.shaft.done()) && (s.blast == null || s.blast.done());
            if (terrainDone && s.pending.isEmpty() && s.vaporizePending.isEmpty() && since > 100) {
                level.getChunkSource().removeRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
                it.remove();
            }
        }
    }

    private static void pathDamage(ServerLevel level, Strike73 s, double portalT) {
        double tipNow = s.target.y + Strike73Timeline.altitude(portalT);
        double tipPrev = s.target.y + Strike73Timeline.altitude(portalT - 0.05);
        double r = StrikeTimeline.PATH_RADIUS;
        AABB box = new AABB(s.target.x - r, tipNow, s.target.z - r, s.target.x + r, tipPrev + StrikeTimeline.NAIL_LENGTH, s.target.z + r);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, Strike73Manager::canHurt)) {
            if (e instanceof Player && e.position().distanceTo(s.target) <= s.guaranteedKillR) continue;
            e.hurt(NailDamage.source(level, NailDamage.IMPACT), 10000f);
        }
    }

    private static void impact(ServerLevel level, Strike73 s) {
        s.impacted = true;
        s.impactGameTime = level.getGameTime();
        Vec3 c = s.target;
        // 注意：7.3 模式绝不生成 CelestiaNailEntity！
        if (s.plan.mode() == StrikePlan.Mode.DEEP) {
            entry(level, s);
            return;
        }
        if (level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) {
            int maxClear = s.plan.mode() == StrikePlan.Mode.SKY ? (int) Math.floor(s.plan.skyLo()) - 1 : Integer.MAX_VALUE;
            StrikePower pw = s.power;
            double widthScale = Strike73Timeline.shaftWidthScale(pw);
            double pitBottom = Math.max(level.getMinBuildHeight() + 5, c.y - Math.max(24.0, s.plan.pitDepth() * 2.4));
            s.shaft = new ShaftJob(level, c.x, c.y, c.z, pitBottom, widthScale, maxClear);
            s.shaft.tick(IMPACT_SHAFT_BUDGET);
            double shaftMouth = StrikeTimeline.SHAFT_RADIUS * widthScale * 2.0;
            s.blast = new BlastFieldJob(level, BlockPos.containing(c), shaftMouth, pw.leafStripFull(), pw.leafStripMax(),
                    Math.max(pw.fireMin(), s.plan.pitRadius() + 2), pw.fireMax(), 0.30);
        }
        long vaporizeAt = s.impactGameTime + 30; // 保留命中后的演出宽限期。
        double R = s.power.shockRadius();
        AABB box = new AABB(c.x - R, c.y - 64, c.z - R, c.x + R, c.y + 128, c.z + R);
        for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof CelestiaNailEntity))) {
            double d = e.position().distanceTo(c);
            if (d > R) continue;
            if (e instanceof Player p && canHurt(p) && d <= s.guaranteedKillR) {
                s.vaporizePending.add(new Pending(p, vaporizeAt, d));
                continue;
            }
            if (d <= s.plan.pitRadius()) {
                shock(level, s, e, d);
            } else {
                s.pending.add(new Pending(e, level.getGameTime() + (long) Math.ceil(s.power.shockTime(d) * 20), d));
            }
        }
        CelestiaNailMod.LOG.info("Celestia 7.3 strike #{} impact at {} (no nail entity left, vaporizeQueued={})",
                s.id, c, s.vaporizePending.size());
    }

    private static void entry(ServerLevel level, Strike73 s) {
        Vec3 c = s.target;
        double caveTop = s.plan.caveY() + StrikeTimeline.CAVE_RY * 0.9;
        s.shaft = new ShaftJob(level, c.x, c.y, c.z, caveTop);
        s.shaft.tick(CRATER_BUDGET);
        double pen = StrikeTimeline.penetrationSeconds(s.plan.burstDepth());
        s.burstGameTime = s.impactGameTime + Math.max(1, Math.round(pen * 20));
        double fr = StrikeTimeline.SHAFT_RADIUS * 2.5;
        AABB box = new AABB(c.x - 24, caveTop, c.z - 24, c.x + 24, c.y + 12, c.z + 24);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, Strike73Manager::canHurt)) {
            double dh = Math.hypot(e.getX() - c.x, e.getZ() - c.z);
            if (dh <= fr) { e.hurt(NailDamage.source(level, NailDamage.IMPACT), 10000f); continue; }
            if (e.getY() < c.y - 3) continue;
            double f = 1 - dh / 34.0;
            e.hurt(NailDamage.source(level, NailDamage.SHOCKWAVE), (float) (14 * f + 2));
            Vec3 away = e.position().subtract(c).multiply(1, 0, 1).normalize();
            e.push(away.x * 1.2 * f, 0.5 * f + 0.2, away.z * 1.2 * f);
            e.hurtMarked = true;
        }
    }

    private static boolean deepTick(ServerLevel level, Strike73 s) {
        long now = level.getGameTime();
        if (s.shaft != null && !s.shaft.done()) s.shaft.tick(CRATER_BUDGET);
        if (!s.burst) {
            if (now >= s.burstGameTime) burst(level, s);
            return false;
        }
        double since = (now - s.burstGameTime) / 20.0;
        if (s.cave != null && !s.cave.done()) s.cave.tick(8 + since * 60, CRATER_BUDGET);
        if (s.cave != null && s.cave.done() && !s.caveCleaned) {
            s.caveCleaned = true;
            Vec3 b = s.burstCenter();
            AABB box = new AABB(b.x - StrikeTimeline.CAVE_RX * 1.3, b.y - StrikeTimeline.CAVE_RY * 1.3, b.z - StrikeTimeline.CAVE_RX * 1.3,
                    b.x + StrikeTimeline.CAVE_RX * 1.3, b.y + StrikeTimeline.CAVE_RY * 1.3, b.z + StrikeTimeline.CAVE_RX * 1.3);
            for (Entity e : level.getEntities((Entity) null, box, e -> e instanceof ItemEntity || e instanceof ExperienceOrb)) {
                if (s.cave.rho(e.getX(), e.getY(), e.getZ()) < 1.3) e.discard();
            }
        }
        if (s.tunnel != null && !s.tunnel.done()) s.tunnel.tick(StrikeTimeline.CAVE_RX + since * 400, 25000);
        if (s.tunnel != null) {
            boolean finished = s.tunnel.done();
            s.deepPending.removeIf(p -> {
                Entity e = p.entity();
                if (!e.isAlive()) return true;
                int d = s.tunnel.distance(e.blockPosition());
                if (d < 0) d = s.tunnel.distance(e.blockPosition().above());
                if (d >= 0) { tunnelShock(level, s, e, d); return true; }
                if (!finished) return false;
                if (p.distance() <= StrikeTimeline.CAVE_RX * 1.6 && e instanceof LivingEntity le && canHurt(e)) {
                    le.hurt(NailDamage.source(level, NailDamage.BURST), 6f);
                }
                return true;
            });
        }
        boolean shaftDone = s.shaft == null || s.shaft.done();
        boolean caveDone = s.cave == null || (s.cave.done() && s.caveCleaned);
        boolean tunnelDone = s.tunnel == null || s.tunnel.done();
        return shaftDone && caveDone && tunnelDone && s.deepPending.isEmpty() && since > 5;
    }

    private static void burst(ServerLevel level, Strike73 s) {
        s.burst = true;
        Vec3 b = s.burstCenter();
        s.cave = new CaveJob(level, b.x, b.y, b.z);
        s.cave.tick(8, CRATER_BUDGET);
        s.tunnel = new TunnelBlastJob(level, s.cave, BlockPos.containing(b));
        double R = TunnelBlastJob.MAX_DIST + 10;
        AABB box = new AABB(b.x - R, b.y - R, b.z - R, b.x + R, b.y + R, b.z + R);
        for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof CelestiaNailEntity))) {
            double rho = s.cave.rho(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ());
            if (rho <= StrikeTimeline.CAVE_SHELL) {
                if (e instanceof ItemEntity || e instanceof ExperienceOrb) e.discard();
                else if (e instanceof LivingEntity le && canHurt(e)) le.hurt(NailDamage.source(level, NailDamage.BURST), 10000f);
                continue;
            }
            s.deepPending.add(new Pending(e, 0, e.position().distanceTo(b)));
        }
    }

    private static void tunnelShock(ServerLevel level, Strike73 s, Entity e, int d) {
        if (e instanceof ItemEntity || e instanceof ExperienceOrb) {
            if (d <= 60) e.discard();
            return;
        }
        if (!(e instanceof LivingEntity le) || !canHurt(e)) return;
        double kill = 70;
        if (d <= kill) {
            le.hurt(NailDamage.source(level, NailDamage.BURST), 10000f);
            return;
        }
        double f = 1 - (d - kill) / (TunnelBlastJob.MAX_DIST - kill);
        if (f <= 0) return;
        le.hurt(NailDamage.source(level, NailDamage.BURST), (float) (30 * f * f + 2));
        Vec3 away = e.position().subtract(s.burstCenter()).normalize();
        le.push(away.x * 1.5 * f, 0.3 * f, away.z * 1.5 * f);
        le.hurtMarked = true;
    }

    private static void carveSkyPath(ServerLevel level, Strike73 s) {
        if (!level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return;
        Vec3 c = s.target;
        int lo = (int) Math.floor(s.plan.skyLo()), hi = (int) Math.ceil(s.plan.skyHi());
        double R = StrikeTimeline.PATH_RADIUS, F = 24;
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int r = (int) Math.ceil(F);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > F) continue;
                double edge = R + 0.8 * Math.sin(Math.atan2(dz, dx) * 5);
                for (int y = lo - (d < edge ? 0 : 6); y <= hi + (d < edge ? 0 : 6); y++) {
                    p.set((int) Math.floor(c.x) + dx, y, (int) Math.floor(c.z) + dz);
                    BlockState st = level.getBlockState(p);
                    if (st.isAir() || CraterJob.unbreakable(level, st, p)) continue;
                    if (d < edge || TunnelBlastJob.fragile(st)) {
                        if (st.hasBlockEntity()) Clearable.tryClear(level.getBlockEntity(p));
                        level.setBlock(p, Blocks.AIR.defaultBlockState(), flags);
                    }
                }
            }
        }
        double my = (lo + hi) * 0.5;
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, c.x, my, c.z, 6, R * 0.5, (hi - lo) * 0.3, R * 0.5, 0);
        level.sendParticles(ParticleTypes.CLOUD, c.x, my, c.z, 300, R, (hi - lo) * 0.4, R, 0.6);
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.STONE.defaultBlockState()),
                c.x, my, c.z, 400, R, (hi - lo) * 0.4, R, 1.0);
    }

    private static void shock(ServerLevel level, Strike73 s, Entity e, double d) {
        if (!e.isAlive()) return;
        if (e instanceof ItemEntity || e instanceof ExperienceOrb) {
            if (d <= s.plan.pitRadius() * 1.2) e.discard();
            return;
        }
        if (!(e instanceof LivingEntity le) || !canHurt(e)) return;
        double kill = s.power.killRadius(), shockR = s.power.shockRadius();
        if (d <= kill) {
            le.hurt(NailDamage.source(level, NailDamage.IMPACT), 10000f);
            return;
        }
        double f = 1 - (d - kill) / (shockR - kill);
        le.hurt(NailDamage.source(level, NailDamage.SHOCKWAVE), (float) (36 * f * f + 2));
        Vec3 away = e.position().subtract(s.target).multiply(1, 0, 1).normalize();
        le.push(away.x * 2.5 * f, 0.6 * f + 0.2, away.z * 2.5 * f);
        le.hurtMarked = true;
    }

    private static boolean canHurt(Entity e) {
        if (!e.isAlive()) return false;
        if (e instanceof Player p) return !p.isCreative() && !p.isSpectator();
        return true;
    }

    private static void resync(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        long now = level.getGameTime();
        for (Strike73 s : ACTIVE.values()) {
            if (s.dimension != player.level().dimension()) continue;
            double elapsed = (now - s.startGameTime) / 20.0 - s.launchDur;
            if (elapsed > Strike73Timeline.FX_FADE_END_T) continue;
            NailNetwork.sendTo(player, toPacket(level, s));
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) resync(sp);
    }

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) resync(sp);
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        ACTIVE.clear();
    }
}

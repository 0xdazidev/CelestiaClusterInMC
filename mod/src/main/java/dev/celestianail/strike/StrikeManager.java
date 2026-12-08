package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.network.StrikeImpactPacket;
import dev.celestianail.network.StrikeSyncPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务器端：进行中的打击。时间线由服务器按 gameTime 驱动，开始/命中/结束时广播给附近玩家。
 * 下落过程的画面完全由客户端按时间线自己画（所以超出服务器视距的玩家也看得到），服务器只负责路径伤害和撞击。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class StrikeManager {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("celestianail_strike", Comparator.comparingLong(ChunkPos::toLong));
    private static final int CRATER_BUDGET = 6000;                                    // 每 tick 最多写多少方块

    public static final class Strike {
        public final int id;
        public final ResourceKey<Level> dimension;
        public final Vec3 target;
        public final StrikePlan plan;
        public final long startGameTime;
        final ChunkPos chunk;
        final int ticketRadius;
        boolean impacted;
        long impactGameTime;
        CraterJob crater;
        BlastFieldJob blast;
        final List<Pending> pending = new ArrayList<>();
        // 高空机器：天钉穿过机器那一层时挖穿路径（只做一次）
        boolean skyCarved;
        // 贯穿打击：孔、空腔、沿通道的冲击波；钻到机器那层时（burstGameTime）炸开
        ShaftJob shaft;
        CaveJob cave;
        TunnelBlastJob tunnel;
        long burstGameTime = Long.MAX_VALUE;
        boolean burst, caveCleaned;
        final List<Pending> deepPending = new ArrayList<>();
        /** 威力（设置"动能打击威力"）：冲击波、击杀、起火、震屏的范围都按它换算。 */
        final StrikePower power;
        /** 严打崩服机器的那一次（死亡提示是"高天的审判"）。 */
        boolean judgement;

        Strike(int id, ResourceKey<Level> dimension, StrikePlan plan, long start) {
            this.id = id; this.dimension = dimension; this.plan = plan; this.target = plan.target(); this.startGameTime = start;
            this.power = plan.strikePower();
            this.chunk = new ChunkPos(BlockPos.containing(target));
            double reach = Math.max(CraterJob.reach(plan.pitRadius()), plan.mode() == StrikePlan.Mode.DEEP ? StrikeTimeline.CAVE_RX * StrikeTimeline.CAVE_SHELL * 1.15 : 0);
            this.ticketRadius = (int) Math.ceil(reach / 16.0) + 2;
        }

        Vec3 burstCenter() {
            return new Vec3(target.x, plan.caveY(), target.z);
        }
    }

    /** 冲击波还没扫到的实体：到时间再结算。 */
    record Pending(Entity entity, long atGameTime, double distance) { }

    private static final Map<Integer, Strike> ACTIVE = new LinkedHashMap<>();
    private static int nextId = 1;

    private StrikeManager() { }

    public static Strike start(ServerLevel level, Vec3 target) {
        return start(level, StrikePlan.surface(target), null);
    }

    public static Strike start(ServerLevel level, Vec3 target, @javax.annotation.Nullable Player caster) {
        return start(level, StrikePlan.surface(target), caster);
    }

    /**
     * 按打法开始一次打击（生电机器招来的天钉用 StrikePlan.forMachine 选打法）。
     * 设置里选了"缓降"时改成缓降打击（DescentStrike，返回 null）；选了"7.3新打击模式"时走 Strike73Manager（返回 null）。
     */
    public static Strike start(ServerLevel level, StrikePlan plan) {
        return start(level, plan, null);
    }

    public static Strike start(ServerLevel level, StrikePlan plan, @javax.annotation.Nullable Player caster) {
        var mode = dev.celestianail.NailConfig.strikeMode();
        if (mode == dev.celestianail.NailConfig.StrikeMode.DESCENT && DescentStrike.start(level, plan)) return null;
        if (mode == dev.celestianail.NailConfig.StrikeMode.STRIKE_73) {
            Strike73Manager.start(level, plan, caster);
            return null;
        }
        return startKinetic(level, plan);
    }

    /** 严打崩服机器：动能打击，打死的人死亡提示是"卷入了高天的审判"。 */
    public static Strike startJudgement(ServerLevel level, StrikePlan plan) {
        Strike s = startKinetic(level, plan);
        s.judgement = true;
        return s;
    }

    /** 这次打击里某一种伤害（严打崩服机器那一次一律算"审判"）。 */
    private static net.minecraft.world.damagesource.DamageSource dmg(ServerLevel level, Strike s, net.minecraft.resources.ResourceKey<net.minecraft.world.damagesource.DamageType> kind) {
        return NailDamage.source(level, s != null && s.judgement ? NailDamage.JUDGEMENT : kind);
    }

    /** 动能打击（不管设置）：1550 m 高空 10 秒砸下来。不许破坏方块（mobGriefing 关着）时一律打地表。 */
    public static Strike startKinetic(ServerLevel level, StrikePlan plan) {
        if (plan.mode() != StrikePlan.Mode.SURFACE && !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) plan = StrikePlan.surface(plan.target());
        Vec3 target = plan.target();
        Strike s = new Strike(nextId++, level.dimension(), plan, level.getGameTime());
        ACTIVE.put(s.id, s);
        // 落点区域强制加载，玩家离得再远，坑也照样挖
        level.getChunkSource().addRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
        StrikeSyncPacket pkt = new StrikeSyncPacket(s.id, true, target.x, target.y, target.z, s.startGameTime);
        for (ServerPlayer p : nearby(level, target, StrikeTimeline.BROADCAST_RANGE)) {
            NailNetwork.sendTo(p, pkt);   // 星芒出现和倒数积蓄的声音由客户端收到这个包后播放
        }
        CelestiaNailMod.LOG.info("Celestia strike #{} started at {} in {} ({})", s.id, target, level.dimension().location(), plan.describe());
        return s;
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
        Iterator<Strike> it = ACTIVE.values().iterator();
        while (it.hasNext()) {
            Strike s = it.next();
            if (s.dimension != level.dimension()) continue;
            long t = level.getGameTime() - s.startGameTime;
            if (!s.impacted) {
                if (t >= StrikeTimeline.BREAKOUT_TICKS) pathDamage(level, s, t);
                if (s.plan.mode() == StrikePlan.Mode.SKY && !s.skyCarved && s.target.y + StrikeTimeline.altitude(t / 20.0) <= s.plan.skyHi()) {
                    s.skyCarved = true;
                    carveSkyPath(level, s);
                }
                if (t >= StrikeTimeline.COUNTDOWN_TICKS) impact(level, s);
                continue;
            }
            if (s.plan.mode() == StrikePlan.Mode.DEEP) {
                if (deepTick(level, s)) {
                    level.getChunkSource().removeRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
                    it.remove();
                }
                continue;
            }
            // 命中之后：冲击波向外推进，挖坑跟着前沿走，扫到的实体结算伤害
            long since = level.getGameTime() - s.impactGameTime;
            double front = Math.max(s.plan.pitRadius() * 0.6, s.power.shockRadius(since / 20.0));
            if (s.crater != null && !s.crater.done()) {
                s.crater.tick(front, CRATER_BUDGET);
                if (s.crater.done())
                    CelestiaNailMod.LOG.info("Celestia strike #{} crater done: {} block ops in {} ms", s.id, s.crater.ops(), String.format("%.1f", s.crater.millis()));
            }
            if (s.blast != null && !s.blast.done()) {
                s.blast.tick(front, 40000, 8000);
                if (s.blast.done() && !System.getProperty("celestianail.autotest", "false").equals("false"))
                    CelestiaNailMod.LOG.info("Celestia strike #{} blast audit: {}", s.id, s.blast.audit());
                if (s.blast.done())
                    CelestiaNailMod.LOG.info("Celestia strike #{} blast field done: {} leaves + {} vines/plants stripped, {} fires, {} ms", s.id, s.blast.leaves(), s.blast.plants(), s.blast.fires(), String.format("%.1f", s.blast.millis()));
            }
            s.pending.removeIf(p -> {
                if (level.getGameTime() < p.atGameTime()) return false;
                shock(level, s, p.entity(), p.distance());
                return true;
            });
            boolean craterDone = (s.crater == null || s.crater.done()) && (s.blast == null || s.blast.done());
            if (craterDone && s.pending.isEmpty() && since > 100) {
                level.getChunkSource().removeRegionTicket(TICKET, s.chunk, s.ticketRadius, s.chunk);
                it.remove();
            }
        }
    }

    /** 下落路径：天钉这一 tick 扫过的体积内的生物直接击杀。 */
    private static void pathDamage(ServerLevel level, Strike s, long t) {
        double tipNow = s.target.y + StrikeTimeline.altitude(t / 20.0);
        double tipPrev = s.target.y + StrikeTimeline.altitude((t - 1) / 20.0);
        double r = StrikeTimeline.PATH_RADIUS;
        AABB box = new AABB(s.target.x - r, tipNow, s.target.z - r, s.target.x + r, tipPrev + StrikeTimeline.NAIL_LENGTH, s.target.z + r);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, StrikeManager::canHurt)) {
            e.hurt(dmg(level, s, NailDamage.IMPACT), 10000f);
        }
    }

    private static boolean canHurt(Entity e) {
        if (!e.isAlive()) return false;
        if (e instanceof Player p) return !p.isCreative() && !p.isSpectator();
        return true;
    }

    private static void impact(ServerLevel level, Strike s) {
        s.impacted = true;
        s.impactGameTime = level.getGameTime();
        Vec3 c = s.target;
        if (s.plan.mode() == StrikePlan.Mode.DEEP) {
            entry(level, s);
            return;
        }
        // 客户端：冲击帧、白闪、震屏、延迟音爆、尘土。下落画面同时结束。
        for (ServerPlayer p : nearby(level, c, StrikeTimeline.BROADCAST_RANGE)) {
            NailNetwork.sendTo(p, new StrikeImpactPacket(s.id, c.x, c.y, c.z, StrikeImpactPacket.SURFACE, 0, (float) s.power.p()));
            NailNetwork.sendTo(p, StrikeSyncPacket.remove(s.id));
        }
        // 破损版插在坑底，尖端埋进去
        CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
        if (nail != null) {
            nail.moveTo(c.x, c.y - s.plan.pitDepth() - StrikeTimeline.EMBED_DEPTH, c.z, level.random.nextFloat() * 360f, 0f);
            nail.setForm(CelestiaNailEntity.FORM_BROKEN);
            nail.embed(c.y, samplePalette(level, c, s.plan.pitRadius(), s.plan.pitDepth()));   // 挖坑之前先记下坑里有哪些方块，升空时的碎片环用它们
            if (s.plan.mode() == StrikePlan.Mode.SHALLOW || Math.abs(s.plan.pitRadius() - StrikeTimeline.CRATER_RADIUS) > 0.5)
                nail.setPit(s.plan.pitRadius(), s.plan.pitDepth());
            level.addFreshEntity(nail);
        }
        if (level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) {
            int maxClear = s.plan.mode() == StrikePlan.Mode.SKY ? (int) Math.floor(s.plan.skyLo()) - 1 : Integer.MAX_VALUE;
            s.crater = new CraterJob(level, BlockPos.containing(c), s.plan.pitRadius(), s.plan.pitDepth(), maxClear);
            s.crater.tick(s.plan.pitRadius() * 0.6, CRATER_BUDGET);
            StrikePower pw = s.power;
            s.blast = new BlastFieldJob(level, BlockPos.containing(c), s.plan.pitRadius() - 1, pw.leafStripFull(), pw.leafStripMax(),
                    Math.max(pw.fireMin(), s.plan.pitRadius() + 2), pw.fireMax(), 0.30);
        }
        // 伤害：坑内立即，坑外等冲击波扫到（343 m/s）
        double R = s.power.shockRadius();
        AABB box = new AABB(c.x - R, c.y - 64, c.z - R, c.x + R, c.y + 128, c.z + R);
        for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof CelestiaNailEntity))) {
            double d = e.position().distanceTo(c);
            if (d > R) continue;
            if (d <= s.plan.pitRadius()) {
                shock(level, s, e, d);
            } else {
                s.pending.add(new Pending(e, level.getGameTime() + (long) Math.ceil(s.power.shockTime(d) * 20), d));
            }
        }
        CelestiaNailMod.LOG.info("Celestia strike #{} impact at {}: {} entities queued (power {}%, ~{} t TNT, crater r={} d={}, kill r={}, shock r={}, fires to {})",
                s.id, c, s.pending.size(), Math.round(s.power.p() * 100), Math.round(s.power.tntTons()), Math.round(s.plan.pitRadius()), Math.round(s.plan.pitDepth()),
                Math.round(s.power.killRadius()), Math.round(s.power.shockRadius()), Math.round(s.power.fireMax()));
    }

    /** 在将要挖掉的碗形区域里随机取样，按出现次数取前 6 种实心方块（排除液体、树叶、带方块实体的）。 */
    private static String samplePalette(ServerLevel level, Vec3 c, double R, double D) {
        net.minecraft.util.RandomSource rnd = net.minecraft.util.RandomSource.create(BlockPos.containing(c).asLong());
        return samplePalette(level, i -> {
            double a = rnd.nextDouble() * Math.PI * 2, r = Math.sqrt(rnd.nextDouble()) * R;
            double k = r / R;
            int depth = (int) (rnd.nextDouble() * D * (1 - k * k));
            return BlockPos.containing(c.x + Math.cos(a) * r, c.y - 1 - depth, c.z + Math.sin(a) * r);
        });
    }

    /** 在将要炸成空腔的椭球里随机取样。 */
    private static String sampleCavePalette(ServerLevel level, Vec3 c) {
        net.minecraft.util.RandomSource rnd = net.minecraft.util.RandomSource.create(BlockPos.containing(c).asLong());
        return samplePalette(level, i -> {
            double ux, uy, uz;
            do { ux = rnd.nextDouble() * 2 - 1; uy = rnd.nextDouble() * 2 - 1; uz = rnd.nextDouble() * 2 - 1; } while (ux * ux + uy * uy + uz * uz > 1);
            return BlockPos.containing(c.x + ux * StrikeTimeline.CAVE_RX, c.y + uy * StrikeTimeline.CAVE_RY, c.z + uz * StrikeTimeline.CAVE_RX);
        });
    }

    private static String samplePalette(ServerLevel level, java.util.function.IntFunction<BlockPos> sampler) {
        java.util.Map<net.minecraft.world.level.block.Block, Integer> count = new java.util.HashMap<>();
        for (int i = 0; i < 600; i++) {
            BlockPos p = sampler.apply(i);
            net.minecraft.world.level.block.state.BlockState s = level.getBlockState(p);
            if (s.isAir() || !s.getFluidState().isEmpty() || s.hasBlockEntity()
                    || s.is(net.minecraft.tags.BlockTags.LEAVES) || !s.isSolidRender(level, p)) continue;
            count.merge(s.getBlock(), 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        count.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(6).forEach(e -> {
            if (sb.length() > 0) sb.append(',');
            sb.append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(e.getKey()));
        });
        String palette = sb.length() > 0 ? sb.toString() : CelestiaNailEntity.DEFAULT_PALETTE;
        CelestiaNailMod.LOG.info("Crater palette: {}", palette);
        return palette;
    }

    // ---- 贯穿打击：碰到地表 → 钻到机器那层 → 炸出空腔，天钉停在空腔里 ----

    /** 碰到地表：留下贯穿孔，孔口一圈碎石；钻地用时按深度算，到时间在机器那层炸开。 */
    private static void entry(ServerLevel level, Strike s) {
        Vec3 c = s.target;
        double caveTop = s.plan.caveY() + StrikeTimeline.CAVE_RY * 0.9;
        for (ServerPlayer p : nearby(level, c, StrikeTimeline.BROADCAST_RANGE)) {
            NailNetwork.sendTo(p, new StrikeImpactPacket(s.id, c.x, c.y, c.z, StrikeImpactPacket.ENTRY, s.plan.caveY()));
            NailNetwork.sendTo(p, StrikeSyncPacket.remove(s.id));
        }
        s.shaft = new ShaftJob(level, c.x, c.y, c.z, caveTop);
        s.shaft.tick(CRATER_BUDGET);
        double pen = StrikeTimeline.penetrationSeconds(s.plan.burstDepth());
        s.burstGameTime = s.impactGameTime + Math.max(1, Math.round(pen * 20));
        // 孔里和孔口：天钉钻过去的地方直接击杀；孔口附近被掀翻
        double fr = StrikeTimeline.SHAFT_RADIUS * 2.5;
        AABB box = new AABB(c.x - 24, caveTop, c.z - 24, c.x + 24, c.y + 12, c.z + 24);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, StrikeManager::canHurt)) {
            double dh = Math.hypot(e.getX() - c.x, e.getZ() - c.z);
            if (dh <= fr) { e.hurt(dmg(level, s, NailDamage.IMPACT), 10000f); continue; }
            if (e.getY() < c.y - 3) continue;
            double f = 1 - dh / 34.0;
            e.hurt(dmg(level, s, NailDamage.SHOCKWAVE), (float) (14 * f + 2));
            Vec3 away = e.position().subtract(c).multiply(1, 0, 1).normalize();
            e.push(away.x * 1.2 * f, 0.5 * f + 0.2, away.z * 1.2 * f);
            e.hurtMarked = true;
        }
        CelestiaNailMod.LOG.info("Celestia strike #{} entered the ground at {}: drilling {} blocks ({} s) to the cavity at y={}",
                s.id, c, Math.round(s.plan.burstDepth()), String.format("%.2f", pen), Math.round(s.plan.caveY()));
    }

    /** 贯穿打击命中之后的每一 tick。全部做完返回 true。 */
    private static boolean deepTick(ServerLevel level, Strike s) {
        long now = level.getGameTime();
        if (s.shaft != null && !s.shaft.done()) s.shaft.tick(CRATER_BUDGET);
        if (!s.burst) {
            if (now >= s.burstGameTime) burst(level, s);
            return false;
        }
        double since = (now - s.burstGameTime) / 20.0;
        if (s.cave != null && !s.cave.done()) {
            // 岩石里的冲击波比空气里快得多；空腔从中心往外挖，约 1 秒到边，之后按写方块的上限慢慢补完
            s.cave.tick(8 + since * 60, CRATER_BUDGET);
            if (s.cave.done())
                CelestiaNailMod.LOG.info("Celestia strike #{} cavity done: {} block ops in {} ms", s.id, s.cave.ops(), String.format("%.1f", s.cave.millis()));
        }
        if (s.cave != null && s.cave.done() && !s.caveCleaned) {
            s.caveCleaned = true;
            // 挖空腔时容器已经清空了；空腔里剩下的掉落物、经验球清掉
            Vec3 b = s.burstCenter();
            AABB box = new AABB(b.x - StrikeTimeline.CAVE_RX * 1.3, b.y - StrikeTimeline.CAVE_RY * 1.3, b.z - StrikeTimeline.CAVE_RX * 1.3,
                    b.x + StrikeTimeline.CAVE_RX * 1.3, b.y + StrikeTimeline.CAVE_RY * 1.3, b.z + StrikeTimeline.CAVE_RX * 1.3);
            for (Entity e : level.getEntities((Entity) null, box, e -> e instanceof ItemEntity || e instanceof ExperienceOrb))
                if (s.cave.rho(e.getX(), e.getY(), e.getZ()) < 1.3) e.discard();
        }
        if (s.tunnel != null && !s.tunnel.done()) {
            s.tunnel.tick(StrikeTimeline.CAVE_RX + since * 400, 25000);
            if (s.tunnel.done())
                CelestiaNailMod.LOG.info("Celestia strike #{} tunnel blast done: {} seed cells at the cavity wall, {} cells reached, {} fragile blocks shattered, {} ms",
                        s.id, s.tunnel.seeds(), s.tunnel.visited(), s.tunnel.shattered(), String.format("%.1f", s.tunnel.millis()));
        }
        if (s.tunnel != null) {
            boolean finished = s.tunnel.done();
            s.deepPending.removeIf(p -> {
                Entity e = p.entity();
                if (!e.isAlive()) return true;
                int d = s.tunnel.distance(e.blockPosition());
                if (d < 0) d = s.tunnel.distance(e.blockPosition().above());
                if (d >= 0) { tunnelShock(level, s, e, d); return true; }
                if (!finished) return false;
                // 冲击波到不了（被实心岩石隔开）：离得近的只被震伤
                if (p.distance() <= StrikeTimeline.CAVE_RX * 1.6 && e instanceof LivingEntity le && canHurt(e))
                    le.hurt(dmg(level, s, NailDamage.BURST), 6f);
                return true;
            });
        }
        boolean shaftDone = s.shaft == null || s.shaft.done();
        boolean caveDone = s.cave == null || (s.cave.done() && s.caveCleaned);
        boolean tunnelDone = s.tunnel == null || s.tunnel.done();
        return shaftDone && caveDone && tunnelDone && s.deepPending.isEmpty() && since > 5;
    }

    /** 钻到机器那层：炸开。天钉停在空腔底（尖端埋进去），之后右键就在空腔里升起、悬浮。 */
    private static void burst(ServerLevel level, Strike s) {
        s.burst = true;
        Vec3 b = s.burstCenter();
        for (ServerPlayer p : nearby(level, b, StrikeTimeline.BROADCAST_RANGE))
            NailNetwork.sendTo(p, new StrikeImpactPacket(s.id, b.x, b.y, b.z, StrikeImpactPacket.BURST, s.target.y));
        String palette = sampleCavePalette(level, b);
        CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
        if (nail != null) {
            nail.moveTo(b.x, b.y - StrikeTimeline.CAVE_RY - StrikeTimeline.EMBED_DEPTH, b.z, level.random.nextFloat() * 360f, 0f);
            nail.setForm(CelestiaNailEntity.FORM_BROKEN);
            nail.embed(s.target.y, palette);
            nail.setCave(b.y);
            level.addFreshEntity(nail);
        }
        s.cave = new CaveJob(level, b.x, b.y, b.z);
        s.cave.tick(8, CRATER_BUDGET);
        s.tunnel = new TunnelBlastJob(level, s.cave, BlockPos.containing(b));
        // 空腔和碎裂带里的直接击杀；外面的等冲击波顺着通道走到再结算
        double R = TunnelBlastJob.MAX_DIST + 10;
        AABB box = new AABB(b.x - R, b.y - R, b.z - R, b.x + R, b.y + R, b.z + R);
        for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof CelestiaNailEntity))) {
            double rho = s.cave.rho(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ());
            if (rho <= StrikeTimeline.CAVE_SHELL) {
                if (e instanceof ItemEntity || e instanceof ExperienceOrb) e.discard();
                else if (e instanceof LivingEntity le && canHurt(e)) le.hurt(dmg(level, s, NailDamage.BURST), 10000f);
                continue;
            }
            s.deepPending.add(new Pending(e, 0, e.position().distanceTo(b)));
        }
        CelestiaNailMod.LOG.info("Celestia strike #{} burst at {}: {} entities queued for the tunnel blast", s.id, b, s.deepPending.size());
    }

    /** 冲击波顺着通道走到一个实体：按沿通道走的距离结算。 */
    private static void tunnelShock(ServerLevel level, Strike s, Entity e, int d) {
        if (e instanceof ItemEntity || e instanceof ExperienceOrb) {
            if (d <= 60) e.discard();
            return;
        }
        if (!(e instanceof LivingEntity le) || !canHurt(e)) return;
        double kill = 70;
        if (d <= kill) {
            le.hurt(dmg(level, s, NailDamage.BURST), 10000f);
            return;
        }
        double f = 1 - (d - kill) / (TunnelBlastJob.MAX_DIST - kill);
        if (f <= 0) return;
        le.hurt(dmg(level, s, NailDamage.BURST), (float) (30 * f * f + 2));
        Vec3 away = e.position().subtract(s.burstCenter()).normalize();
        le.push(away.x * 1.5 * f, 0.3 * f, away.z * 1.5 * f);
        le.hurtMarked = true;
    }

    // ---- 高空机器：天钉竖直穿过它 ----

    /** 天钉穿过机器那一层：路径（半径 PATH_RADIUS）挖穿；音爆激波把路径附近一圈的易碎红石件震碎。 */
    private static void carveSkyPath(ServerLevel level, Strike s) {
        if (!level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return;
        long t0 = System.nanoTime();
        Vec3 c = s.target;
        int lo = (int) Math.floor(s.plan.skyLo()), hi = (int) Math.ceil(s.plan.skyHi());
        double R = StrikeTimeline.PATH_RADIUS, F = 24;
        int flags = net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE
                | net.minecraft.world.level.block.Block.UPDATE_SUPPRESS_DROPS;
        int carved = 0, shattered = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int r = (int) Math.ceil(F);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > F) continue;
                double edge = R + 0.8 * Math.sin(Math.atan2(dz, dx) * 5);
                for (int y = lo - (d < edge ? 0 : 6); y <= hi + (d < edge ? 0 : 6); y++) {
                    p.set((int) Math.floor(c.x) + dx, y, (int) Math.floor(c.z) + dz);
                    net.minecraft.world.level.block.state.BlockState st = level.getBlockState(p);
                    if (st.isAir() || CraterJob.unbreakable(level, st, p)) continue;
                    if (d < edge || TunnelBlastJob.fragile(st)) {
                        if (st.hasBlockEntity()) net.minecraft.world.Clearable.tryClear(level.getBlockEntity(p));
                        level.setBlock(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), flags);
                        if (d < edge) carved++; else shattered++;
                    }
                }
            }
        // 碎屑和烟尘（服务器发粒子，附近的玩家都看得见）
        double my = (lo + hi) * 0.5;
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.EXPLOSION_EMITTER, c.x, my, c.z, 6, R * 0.5, (hi - lo) * 0.3, R * 0.5, 0);
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.CLOUD, c.x, my, c.z, 300, R, (hi - lo) * 0.4, R, 0.6);
        level.sendParticles(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK,
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()), c.x, my, c.z, 400, R, (hi - lo) * 0.4, R, 1.0);
        CelestiaNailMod.LOG.info("Celestia strike #{} passed through the sky machine at y {}..{}: {} blocks carved, {} fragile blocks shattered, {} ms",
                s.id, lo, hi, carved, shattered, String.format("%.1f", (System.nanoTime() - t0) / 1e6));
    }

    /** 冲击波扫到一个实体。 */
    private static void shock(ServerLevel level, Strike s, Entity e, double d) {
        if (!e.isAlive()) return;
        if (e instanceof ItemEntity || e instanceof ExperienceOrb) {
            if (d <= s.plan.pitRadius() * 1.2) e.discard();
            return;
        }
        if (!(e instanceof LivingEntity le) || !canHurt(e)) return;
        double kill = s.power.killRadius(), shockR = s.power.shockRadius();
        if (d <= kill) {
            le.hurt(dmg(level, s, NailDamage.IMPACT), 10000f);
            return;
        }
        double f = 1 - (d - kill) / (shockR - kill);
        le.hurt(dmg(level, s, NailDamage.SHOCKWAVE), (float) (36 * f * f + 2));
        Vec3 away = e.position().subtract(s.target).multiply(1, 0, 1).normalize();
        le.push(away.x * 2.5 * f, 0.6 * f + 0.2, away.z * 2.5 * f);
        le.hurtMarked = true;
    }

    /** 玩家登录或换维度时，把该维度还没命中的打击补发给他。 */
    private static void resync(ServerPlayer player) {
        for (Strike s : ACTIVE.values()) {
            if (s.impacted || s.dimension != player.level().dimension()) continue;
            NailNetwork.sendTo(player, new StrikeSyncPacket(s.id, true, s.target.x, s.target.y, s.target.z, s.startGameTime));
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

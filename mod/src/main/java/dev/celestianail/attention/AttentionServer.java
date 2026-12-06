package dev.celestianail.attention;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.network.AttentionSyncPacket;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.strike.StrikeManager;
import dev.celestianail.strike.StrikePlan;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 天理注视值（见 docs/PLAN.md「生存：大型生电机器招来天钉」）。只在主世界。
 * <p>
 * 每分钟一次：把 MachineScanner 的区块统计汇总到 4×4 区块的格子里，每个格子看以它为中心的 3×3 格窗口（192×192 格，机器压在格子边界上也不会被拆开）：
 * <pre>
 *   机器分数 M = 零件规模 S × 运转系数 c + 2 × 每分钟击杀数 + 每分钟产出（铁傀儡 5、掉落物 0.05）
 *   运转系数 c = 1.5 × √(每单位零件每分钟的活塞推拉 / 红石变化次数 ÷ 4)，0（关着）… 1.5（≥ 4 次）
 * </pre>
 * M 按 5 分钟半衰期平滑后超过容许线 TOLERANCE 就涨，越大涨得越快但有上限（gainPerMinute：最快 20 分钟满）；低于容许线按半衰期约 2 个游戏日消退；
 * 放零件的玩家在线时才涨（不知道是谁放的就看附近有没有人）。数值是 2026-11-19 拿真实机器的投影实测后定的（docs/DEV.md「校准」）。
 * <ul>
 * <li>≥ 30% 注视：告诉放零件的玩家原因（只说一次）；夜里工地正上方的高空出现一颗很淡的十字星（客户端画，见 ClientAttention）；</li>
 * <li>≥ 70% 锁定：星越来越亮，白天也看得见，附近有低频嗡鸣；</li>
 * <li>100% 降临：星芒越闪越亮 60 秒，然后打下去 —— 落点是"零件 × 运转量"加权的重心，按机器的深度选打法（StrikePlan.forMachine）。</li>
 * </ul>
 * 不加 Boss 栏，也不提示"再运转多久天钉就会降临"（用户要求，预警只用世界里看得见的东西）。
 * <p>
 * 设置（2026-11-22，NailConfig）：
 * <ul>
 * <li>判定严格度 m（25%–400%）：拿来和容许线比、算涨速的分数是 平滑分数 × m（m 越大，越小的机器也会被注意到、涨得越快）；崩服机器的各条门槛都除以 m。</li>
 * <li>严打崩服 / 卡服机器：另算一个崩服分数 L（lagScore，≥ 1 认定）——空转的红石（大量零件高速运转却没有任何产出）、活塞反复推拉发光方块、
 *     实体堆积（上千个掉落物 / 上百个矿车、盔甲架，同一格堆几十个）、高速刷实体（下落方块、投掷物、TNT、经验球）、
 *     一个区块的容器里塞了 1 MB 以上的书页数据（封区块）。认定后：每分钟涨 min(2, L) / 3（1.5–3 分钟满，L ≥ 4 直接满），放机器的人不在线也涨，
 *     降临前的星芒只闪 15 秒，只用动能打击、坑放大 1.25 倍，打完清掉周围堆积的实体和塞满书页数据的容器。</li>
 * <li>关掉"大型生电机器会招来天钉"：不再评估（已经在闪的降临照常打下去）。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class AttentionServer {
    /** 容许线：（平滑后的）机器分数低于它永远不会被注意到。 */
    public static final double TOLERANCE = 150;
    /**
     * 注视值每分钟涨 (1 / FASTEST_MIN) × x / (x + HALF_X)，x = 平滑分数 − 容许线：再大的机器也要 FASTEST_MIN 分钟才满（预警的星有时间一档档亮起来），
     * x = HALF_X 时是最快的一半（2 × FASTEST_MIN 分钟）。2026-11-19 拿真实机器的投影校准，见 docs/DEV.md「校准」。
     */
    public static final double FASTEST_MIN = 20, HALF_X = 1800;
    /** 运转系数 c = C_MAX × √(每单位零件每分钟的运转次数 / ACT_FULL)，不动就是 0（关着的机器不算）。 */
    public static final double C_MAX = 1.5, ACT_FULL = 4;
    public static final double KILL_WEIGHT = 2;
    /** 分数先按这个半衰期（分钟）平滑再比容许线：甘蔗这类机器一阵一阵地动，按单分钟算会忽高忽低。 */
    public static final double SMOOTH_HALF_MIN = 5;
    /** 停下来以后的半衰期（分钟）：2 个游戏日。 */
    public static final double HALF_LIFE_MIN = 40;
    public static final float NOTICE = 0.3f, LOCK = 0.7f;
    /** 降临前星芒越闪越亮的时间（tick）；测试时可以用 -Dcelestianail.attention.preflash=秒 改短。 */
    public static final int PREFLASH_TICKS = Integer.getInteger("celestianail.attention.preflash",
            System.getProperty("celestianail.autotest", "false").equals("false") ? 60 : 15) * 20;   // 自动测试里缩到 15 秒
    private static final int EVAL_INTERVAL = 1200;

    // ---- 崩服 / 卡服机器（严打）。门槛都是判定严格度 100% 时的，实际门槛 = 门槛 / 严格度 ----
    /** 崩服机器的注视值每分钟涨 min(2, L) / LAG_FILL_MIN；L ≥ LAG_INSTANT 直接满。 */
    public static final double LAG_FILL_MIN = 3, LAG_INSTANT = 4;
    /** 崩服机器降临前星芒闪多久（tick）。 */
    public static final int LAG_PREFLASH_TICKS = Integer.getInteger("celestianail.attention.lagpreflash",
            System.getProperty("celestianail.autotest", "false").equals("false") ? 15 : 8) * 20;
    /** 原因（消息里说哪一条）。 */
    public static final int LAG_CHURN = 0, LAG_LIGHT = 1, LAG_PILE = 2, LAG_SPAM = 3, LAG_BOOK = 4;
    /** 空转：运转次数 ÷ (1 + 200 × 每分钟产出) ≥ 20000 次/分，而且平均每个零件每分钟动 30 次以上（2 秒一次的时钟）。 */
    static final double CHURN_MIN = 20000, CHURN_DENSITY = 30;
    /** 活塞推拉发光方块：每分钟 600 次（每秒 10 次）。 */
    static final double LIGHT_MIN = 600;
    /** 实体堆积（3×3 格窗口里同时存在的个数）：掉落物、矿车、船、盔甲架、下落方块、点燃的 TNT、投掷物、经验球、物品展示框 / 画；最后一项是同一格里最多堆了几个（不算掉落物）。 */
    static final String[] PILE_NAMES = {"item", "minecart", "boat", "armor_stand", "falling_block", "tnt", "projectile", "experience_orb", "item_frame", "stack"};
    // 门槛定得比"卡"高得多，只抓明摆着是故意的：大型刷物品机的收集区、漏斗矿车收集、地图画墙的展示框、刷沙机、TNT 复制的世界吞噬者都不会到
    static final double[] PILE_MIN = {1000, 150, 100, 150, 300, 400, 400, 600, 1500, 40};
    /** 每分钟刷出：下落方块、投掷物、点燃的 TNT、经验球。 */
    static final double[] SPAM_MIN = {9000, 4000, 12000, 12000};
    static final String[] SPAM_NAMES = {"falling_block", "projectile", "tnt", "experience_orb"};
    /** 单个区块的容器（加上格子里地上的掉落物）里物品 NBT 的字节数：1 MB（原版区块数据包上限 2 MB，到了进来的人就被踢）。 */
    static final double NBT_MIN = 1024 * 1024;

    /** 校准用：照常算分数、打日志，但注视值不涨不落、不会降临（/celestianail attention dry on）。 */
    public static volatile boolean dryRun;

    private static long lastEval = Long.MIN_VALUE;
    private static boolean lastEnabled = true;
    /** 崩服机器被打以后清场：什么时候、在哪（命中之后几秒）。 */
    private static long purgeAt = Long.MIN_VALUE;
    private static boolean purged;
    private static Vec3 purgePos = Vec3.ZERO;
    /** 严打崩服：清场时要封禁的人（给崩服机器放过零件的玩家）。 */
    private static List<UUID> pendingBans = List.of();
    private static AttentionSyncPacket lastSync = new AttentionSyncPacket(List.of());

    private AttentionServer() { }

    public static long cellKey(int chunkX, int chunkZ) {
        return ChunkPos.asLong(chunkX >> 2, chunkZ >> 2);
    }

    public static long cellAt(BlockPos p) {
        return cellKey(p.getX() >> 4, p.getZ() >> 4);
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        long now = level.getGameTime();
        AttentionData d = AttentionData.get(level);
        if (d.descent != null && now >= d.descent.fireAt()) fire(level, d);
        if (purgeAt != Long.MIN_VALUE && !purged && now >= purgeAt) { purged = true; purge(level, purgePos); }
        if (purgeAt != Long.MIN_VALUE && now >= purgeAt + 600) purgeAt = Long.MIN_VALUE;          // 清场后 30 秒，那一处才重新算
        boolean enabled = dev.celestianail.NailConfig.machineEnabled();
        if (enabled != lastEnabled) { lastEnabled = enabled; sync(level, d); }     // 设置里开关了：星马上出现 / 消失
        if (!enabled) return;
        MachineScanner.tick(level, 6);
        if (lastEval == Long.MIN_VALUE || now < lastEval) lastEval = now;
        if (now - lastEval >= EVAL_INTERVAL) evaluate(level);
    }

    /** 汇总一个格子里各区块的统计。 */
    private static final class Agg {
        double parts, act, kills, throughput, sx, sy, sz, tx, ty, tz, tw;
        int yMin = Integer.MAX_VALUE, yMax = Integer.MIN_VALUE;
        final int[] counts = new int[MachineScanner.TYPES];
        // 崩服信号（每分钟的量 / 现存的个数）
        double lightMoves, nbt, lx, ly, lz, lw;
        final double[] spam = new double[SPAM_MIN.length];
        final double[] pile = new double[PILE_MIN.length];
        /** 每种堆积实体的位置之和（找那一种的重心）；堆得最密的那一格。 */
        final double[][] pileSum = new double[PILE_MIN.length][3];
        long stackPos;

        void add(Agg o) {
            parts += o.parts; act += o.act; kills += o.kills; throughput += o.throughput;
            sx += o.sx; sy += o.sy; sz += o.sz; tx += o.tx; ty += o.ty; tz += o.tz; tw += o.tw;
            yMin = Math.min(yMin, o.yMin); yMax = Math.max(yMax, o.yMax);
            for (int i = 0; i < counts.length; i++) counts[i] += o.counts[i];
            lightMoves += o.lightMoves; nbt = Math.max(nbt, o.nbt); lx += o.lx; ly += o.ly; lz += o.lz; lw += o.lw;
            for (int i = 0; i < spam.length; i++) spam[i] += o.spam[i];
            for (int i = 0; i < pile.length - 1; i++) {
                pile[i] += o.pile[i];
                for (int k = 0; k < 3; k++) pileSum[i][k] += o.pileSum[i][k];
            }
            if (o.pile[pile.length - 1] > pile[pile.length - 1]) { pile[pile.length - 1] = o.pile[pile.length - 1]; stackPos = o.stackPos; }
        }
    }

    /** 每分钟一次（指令也可以立刻来一次）：汇总、更新注视值、提示、开始降临、同步给客户端。 */
    public static void evaluate(ServerLevel level) {
        long now = level.getGameTime();
        double elapsed = Math.max(20, lastEval == Long.MIN_VALUE ? EVAL_INTERVAL : now - lastEval);
        lastEval = now;
        double perMin = 1200.0 / elapsed, dtMin = elapsed / 1200.0;
        AttentionData d = AttentionData.get(level);

        Map<Long, Agg> aggs = new HashMap<>();
        for (Map.Entry<Long, MachineScanner.ChunkStat> e : MachineScanner.STATS.entrySet()) {
            int cx = ChunkPos.getX(e.getKey()), cz = ChunkPos.getZ(e.getKey());
            long key = cellKey(cx, cz);
            MachineScanner.ChunkStat st = e.getValue();
            Agg a = aggs.computeIfAbsent(key, k -> new Agg());
            a.parts += st.parts; a.sx += st.sx; a.sy += st.sy; a.sz += st.sz;
            if (st.parts > 0) { a.yMin = Math.min(a.yMin, st.yMin); a.yMax = Math.max(a.yMax, st.yMax); }
            for (int i = 0; i < a.counts.length; i++) a.counts[i] += st.counts[i];
            a.act += st.act * perMin; a.kills += st.kills * perMin; a.throughput += st.throughput * perMin;
            a.tx += st.tx; a.ty += st.ty; a.tz += st.tz; a.tw += st.tw;
            a.lightMoves += st.lightMoves * perMin; a.nbt = Math.max(a.nbt, st.nbtBytes);
            a.spam[0] += st.spamFalling * perMin; a.spam[1] += st.spamProjectile * perMin; a.spam[2] += st.spamTnt * perMin; a.spam[3] += st.spamOrbs * perMin;
            a.lx += st.lx; a.ly += st.ly; a.lz += st.lz; a.lw += st.lw;
            if (st.nbtBytes >= MachineScanner.NBT_KEEP) {
                double w = st.nbtBytes / 65536.0;
                a.lx += (cx * 16 + 8) * w; a.ly += st.nbtY * w; a.lz += (cz * 16 + 8) * w; a.lw += w;
            }
            st.resetActivity();
            if (!st.placers.isEmpty()) {
                AttentionData.Cell cell = d.cell(key);
                st.placers.forEach((u, w) -> cell.contributors.merge(u, w, Float::sum));
                st.placers.clear();
                trimContributors(cell);
            }
        }

        boolean crackdown = dev.celestianail.NailConfig.lagCrackdown();
        double strict = dev.celestianail.NailConfig.machineStrictness();
        if (crackdown) census(level, aggs);

        long bestKey = 0;
        AttentionData.Cell bestCell = null;
        Set<Long> keys = new HashSet<>(aggs.keySet());
        keys.addAll(d.cells.keySet());
        for (long key : keys) {
            int gx = ChunkPos.getX(key), gz = ChunkPos.getZ(key);
            Agg w = new Agg();
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    Agg a = aggs.get(ChunkPos.asLong(gx + dx, gz + dz));
                    if (a != null) w.add(a);
                }
            AttentionData.Cell cell = d.cells.get(key);
            if (cell == null && w.parts <= 0 && w.kills <= 0 && w.throughput <= 0 && w.lw <= 0 && w.nbt < MachineScanner.NBT_KEEP && pileMax(w) <= 0) continue;
            if (cell == null) cell = d.cell(key);
            double S = w.parts;
            double c = C_MAX * Math.sqrt(clamp01(w.act / Math.max(S, 1) / ACT_FULL));
            double M = S * c + KILL_WEIGHT * w.kills + w.throughput;
            cell.score = M; cell.parts = S; cell.coef = c; cell.activity = w.act; cell.kills = w.kills; cell.throughput = w.throughput;
            cell.smooth += (M - cell.smooth) * (1 - Math.pow(0.5, dtMin / SMOOTH_HALF_MIN));
            double Ms = cell.smooth;
            System.arraycopy(w.counts, 0, cell.counts, 0, w.counts.length);
            // 重心：零件按规模 × 运转系数、击杀 / 产出按它们的分数，加权平均
            double wp = S * c, wt = KILL_WEIGHT * w.kills + w.throughput;
            double px = S > 0 ? w.sx / S : 0, py = S > 0 ? w.sy / S : 0, pz = S > 0 ? w.sz / S : 0;
            double qx = w.tw > 0 ? w.tx / w.tw : px, qy = w.tw > 0 ? w.ty / w.tw : py, qz = w.tw > 0 ? w.tz / w.tw : pz;
            if (S <= 0) wp = 0;
            if (w.tw <= 0) wt = 0;
            double sum = wp + wt;
            if (sum > 0) {
                cell.cx = (px * wp + qx * wt) / sum; cell.cy = (py * wp + qy * wt) / sum; cell.cz = (pz * wp + qz * wt) / sum;
                cell.yLo = w.yMin == Integer.MAX_VALUE ? cell.cy : Math.min(w.yMin, cell.cy);
                cell.yHi = w.yMax == Integer.MIN_VALUE ? cell.cy : Math.max(w.yMax + 1, cell.cy);
                cell.evaluated = true;
            }
            float before = cell.attention;
            if (bestCell == null || M > bestCell.score) { bestCell = cell; bestKey = key; }
            lagScore(cell, key, w, crackdown, strict, now);
            double Me = Ms * strict;                       // 判定严格度：分数乘上它再和容许线比、算涨速
            if (cell.lag >= 1 && !cell.evaluated && w.lw > 0) {
                cell.cx = cell.lcx; cell.cy = cell.lcy; cell.cz = cell.lcz; cell.yLo = cell.lcy - 3; cell.yHi = cell.lcy + 3; cell.evaluated = true;
            }
            if (dryRun) {
                // 校准：不动注视值
            } else if (cell.lag >= 1) {
                // 崩服机器：涨得快得多，放机器的人不在线也涨
                cell.attention = cell.lag >= LAG_INSTANT ? 1f : (float) Math.min(1.0, cell.attention + Math.min(2, cell.lag) / LAG_FILL_MIN * dtMin);
            } else if (Me > TOLERANCE) {
                if (builderPresent(level, cell)) cell.attention = (float) Math.min(1.0, cell.attention + gainPerMinute(Me) * dtMin);
            } else {
                cell.attention *= (float) Math.pow(0.5, dtMin / HALF_LIFE_MIN);
                if (cell.attention < 1e-4f) cell.attention = 0;
            }
            if (cell.attention < 0.15f) cell.warned = false;
            if ((cell.attention >= NOTICE || cell.lag >= 1) && !cell.warned && cell.evaluated && isRepresentative(d, key)) {
                cell.warned = true;
                notice(level, cell);
            }
            if (M > 1 || before > 0 || cell.lag > 0.3)
                CelestiaNailMod.LOG.info("Attention cell {},{}: M={} smooth {} x strictness {} (parts {} x coef {} + kills {}/min + output {}/min), lag score {}{}, attention {} -> {}{}",
                        gx, gz, Math.round(M), Math.round(Ms), String.format("%.2f", strict), Math.round(S), String.format("%.2f", c), Math.round(w.kills), Math.round(w.throughput),
                        String.format("%.2f", cell.lag), cell.lagReason >= 0 ? " (" + lagWhy(cell) + ")" : "",
                        String.format("%.3f", before), String.format("%.3f", cell.attention), cell.evaluated ? " centroid " + Math.round(cell.cx) + " " + Math.round(cell.cy) + " " + Math.round(cell.cz) : "");
        }
        if (dryRun && bestCell != null) {
            AttentionData.Cell b = bestCell;
            StringBuilder parts = new StringBuilder();
            for (int i = 0; i < MachineScanner.TYPES; i++)
                if (b.counts[i] > 0) parts.append(' ').append(MachineScanner.key(MachineScanner.TYPE_BLOCKS[i]).getPath()).append('=').append(b.counts[i]);
            CelestiaNailMod.LOG.info("Attention calib: cell {},{} over {} s: M={} parts={} coef={} act={}/min kills={}/min output={}/min{} | smooth={}",
                    ChunkPos.getX(bestKey), ChunkPos.getZ(bestKey), String.format("%.1f", elapsed / 20.0), String.format("%.1f", b.score),
                    String.format("%.1f", b.parts), String.format("%.3f", b.coef), String.format("%.1f", b.activity),
                    String.format("%.2f", b.kills), String.format("%.2f", b.throughput), parts, String.format("%.1f", b.smooth));
        }
        d.cells.entrySet().removeIf(e -> e.getValue().attention <= 0 && e.getValue().contributors.isEmpty() && e.getValue().score <= 0);
        afterUpdate(level, d);
    }

    /** 满了就开始降临（同一时间只有一处），然后同步给客户端。 */
    private static void afterUpdate(ServerLevel level, AttentionData d) {
        long now = level.getGameTime();
        if (d.descent == null && !dryRun) {
            long best = 0;
            AttentionData.Cell bc = null;
            for (Map.Entry<Long, AttentionData.Cell> e : d.cells.entrySet()) {
                AttentionData.Cell c = e.getValue();
                if (c.attention >= 1f && c.evaluated && (bc == null || c.lag > bc.lag || (c.lag == bc.lag && c.score > bc.score))) { bc = c; best = e.getKey(); }
            }
            if (bc != null) {
                boolean lag = bc.lag >= 1 && dev.celestianail.NailConfig.lagCrackdown();
                int pre = lag ? LAG_PREFLASH_TICKS : PREFLASH_TICKS;
                d.descent = new AttentionData.Descent(best, bc.cx, bc.cy, bc.cz, bc.yLo, bc.yHi, now, now + pre, lag);
                CelestiaNailMod.LOG.info("Attention: descent begins over the {} at {} {} {} (fires in {} s)", lag ? "LAG MACHINE (" + lagWhy(bc) + ")" : "machine",
                        Math.round(bc.cx), Math.round(bc.cy), Math.round(bc.cz), pre / 20);
            }
        }
        d.setDirty();
        sync(level, d);
    }

    /** 现在有没有正在进行的降临（星芒在闪、还没打下去）。 */
    public static boolean descentActive(ServerLevel level) {
        return level.dimension() == Level.OVERWORLD && AttentionData.get(level).descent != null;
    }

    /**
     * 不是机器招来的降临（《日月前事》石板，见 sunmoon 包）：at 正上方亮起星芒，PREFLASH_TICKS 后打下去；
     * 打法照样按 at 的深度选（站在地面上就打地表，在地下就贯穿到那一层）。同一时间只有一处降临，已经有了就返回 false。
     */
    public static boolean summonAt(ServerLevel level, Vec3 at, String cause) {
        if (level.dimension() != Level.OVERWORLD) return false;
        AttentionData d = AttentionData.get(level);
        if (d.descent != null) return false;
        long now = level.getGameTime();
        d.descent = new AttentionData.Descent(cellAt(BlockPos.containing(at)), at.x, at.y, at.z, at.y, at.y, now, now + PREFLASH_TICKS, false);
        CelestiaNailMod.LOG.info("Attention: descent summoned by {} at {} {} {} (fires in {} s)", cause,
                Math.round(at.x), Math.round(at.y), Math.round(at.z), PREFLASH_TICKS / 20);
        d.setDirty();
        sync(level, d);
        return true;
    }

    /** 降临：按机器的深度选打法，打下去；周围 5×5 格的注视值清零。 */
    private static void fire(ServerLevel level, AttentionData d) {
        AttentionData.Descent ds = d.descent;
        d.descent = null;
        StrikePlan plan = StrikePlan.forMachine(level, new Vec3(ds.x(), ds.y(), ds.z()), ds.yLo(), ds.yHi());
        if (ds.lag()) {
            // 严打崩服机器：不管设置一律动能打击，地表 / 浅埋的坑放大 1.25 倍；命中几秒后清掉周围堆积的实体、塞满书页数据的容器
            if (plan.mode() == StrikePlan.Mode.SURFACE || plan.mode() == StrikePlan.Mode.SHALLOW)
                plan = plan.withPit(plan.pitRadius() * 1.25, plan.pitDepth() * 1.15);
            StrikeManager.startJudgement(level, plan);
            pendingBans = lagBuilders(d, ds.cell());
            purgeAt = level.getGameTime() + dev.celestianail.strike.StrikeTimeline.COUNTDOWN_TICKS + 60
                    + Math.round(dev.celestianail.strike.StrikeTimeline.penetrationSeconds(plan.burstDepth()) * 20);
            purgePos = new Vec3(ds.x(), ds.y(), ds.z());
            purged = false;
        } else {
            StrikeManager.start(level, plan);
        }
        int gx = ChunkPos.getX(ds.cell()), gz = ChunkPos.getZ(ds.cell());
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++) {
                AttentionData.Cell c = d.cells.get(ChunkPos.asLong(gx + dx, gz + dz));
                if (c != null) { c.attention = 0; c.warned = false; }
            }
        d.setDirty();
        sync(level, d);
    }

    /** 放零件的玩家有人在线；不知道是谁放的（模组装上之前就有的机器）就看附近 192 格内有没有人。 */
    private static boolean builderPresent(ServerLevel level, AttentionData.Cell cell) {
        if (!cell.contributors.isEmpty()) {
            for (UUID u : cell.contributors.keySet()) if (level.getServer().getPlayerList().getPlayer(u) != null) return true;
            return false;
        }
        for (ServerPlayer p : level.players())
            if (Math.hypot(p.getX() - cell.cx, p.getZ() - cell.cz) < 192) return true;
        return false;
    }

    private static void trimContributors(AttentionData.Cell cell) {
        if (cell.contributors.size() <= 8) return;
        List<Map.Entry<UUID, Float>> l = new ArrayList<>(cell.contributors.entrySet());
        l.sort((a, b) -> Float.compare(b.getValue(), a.getValue()));
        cell.contributors.clear();
        for (int i = 0; i < 8; i++) cell.contributors.put(l.get(i).getKey(), l.get(i).getValue());
    }

    /** 同一台机器周围几个格子都在涨，只让注视值最高的那个格子出面（提示一次、画一颗星）。 */
    private static boolean isRepresentative(AttentionData d, long key) {
        AttentionData.Cell me = d.cells.get(key);
        if (me == null) return false;
        int gx = ChunkPos.getX(key), gz = ChunkPos.getZ(key);
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                long k = ChunkPos.asLong(gx + dx, gz + dz);
                AttentionData.Cell o = d.cells.get(k);
                if (o == null) continue;
                if (o.attention > me.attention || (o.attention == me.attention && k > key)) return false;
            }
        return true;
    }

    /** 告诉放零件的玩家（不知道是谁就告诉附近的人）：天穹注意到了这里，以及为什么。 */
    private static void notice(ServerLevel level, AttentionData.Cell cell) {
        List<Component> reasons = new ArrayList<>();
        boolean lag = cell.lag >= 1 && dev.celestianail.NailConfig.lagCrackdown();
        if (lag) {
            reasons.add(lagReasonText(cell));
        } else if (cell.parts >= 40) {
            Integer[] idx = new Integer[MachineScanner.TYPES];
            for (int i = 0; i < idx.length; i++) idx[i] = i;
            java.util.Arrays.sort(idx, (a, b) -> Integer.compare(cell.counts[b], cell.counts[a]));
            MutableComponent list = Component.empty();
            int shown = 0;
            for (int i : idx) {
                if (cell.counts[i] <= 0 || shown >= 3) break;
                if (shown > 0) list.append(" · ");
                Component name = i == MachineScanner.TYPES - 1 ? Component.translatable("message.celestianail.attention_other")
                        : Component.translatable(MachineScanner.TYPE_BLOCKS[i].getDescriptionId());
                list.append(name).append(" " + cell.counts[i]);
                shown++;
            }
            reasons.add(Component.translatable("message.celestianail.attention_parts", list));
        }
        if (!lag && cell.kills >= 20) reasons.add(Component.translatable("message.celestianail.attention_kills", Math.round(cell.kills)));
        if (reasons.isEmpty()) reasons.add(Component.translatable("message.celestianail.attention_output"));
        MutableComponent body = Component.empty();
        for (int i = 0; i < reasons.size(); i++) {
            if (i > 0) body.append(Component.translatable("message.celestianail.attention_sep"));
            body.append(reasons.get(i));
        }
        Component msg = Component.translatable(lag ? "message.celestianail.attention_lag" : "message.celestianail.attention_notice", body)
                .withStyle(s -> s.withColor(lag ? 0xFFD0C8 : 0xCFE3FF).withItalic(true));
        Set<ServerPlayer> to = new HashSet<>();
        for (UUID u : cell.contributors.keySet()) {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(u);
            if (p != null) to.add(p);
        }
        if (to.isEmpty() || lag)
            for (ServerPlayer p : level.players()) if (Math.hypot(p.getX() - cell.cx, p.getZ() - cell.cz) < 192) to.add(p);
        for (ServerPlayer p : to) p.sendSystemMessage(msg);
        CelestiaNailMod.LOG.info("Attention notice to {} player(s): {}", to.size(), msg.getString());
    }

    // ---- 同步给客户端（画星、嗡鸣） ----

    private static void sync(ServerLevel level, AttentionData d) {
        List<AttentionSyncPacket.Site> sites = new ArrayList<>();
        for (Map.Entry<Long, AttentionData.Cell> e : d.cells.entrySet()) {
            AttentionData.Cell c = e.getValue();
            if (c.attention < NOTICE || !c.evaluated || !isRepresentative(d, e.getKey()) || !dev.celestianail.NailConfig.machineEnabled()) continue;
            if (d.descent != null && d.descent.cell() == e.getKey()) continue;
            // 降临的星就挂在这个工地上方（同一台机器跨了相邻的格子时）：不再另画一颗注视星，免得两颗叠在一起
            if (d.descent != null && Math.hypot(c.cx - d.descent.x(), c.cz - d.descent.z()) < 48) continue;
            sites.add(new AttentionSyncPacket.Site(c.cx, c.cy, c.cz, Math.min(c.attention, 0.999f), 0, 0));
        }
        if (d.descent != null) {
            AttentionData.Descent ds = d.descent;
            sites.add(new AttentionSyncPacket.Site(ds.x(), ds.y(), ds.z(), 1f, ds.start(), ds.fireAt()));
        }
        lastSync = new AttentionSyncPacket(sites);
        for (ServerPlayer p : level.players()) NailNetwork.sendTo(p, lastSync);
    }

    private static void resync(ServerPlayer p) {
        NailNetwork.sendTo(p, p.level().dimension() == Level.OVERWORLD ? lastSync : new AttentionSyncPacket(List.of()));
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
        lastEval = Long.MIN_VALUE;
        purgeAt = Long.MIN_VALUE;
        lastSync = new AttentionSyncPacket(List.of());
    }

    // ---- 指令 ----

    /** pos 附近（12 格 = 768 格以内）分数最高的格子；附近没有机器就是 pos 所在的格子。 */
    public static long siteNear(ServerLevel level, BlockPos pos) {
        AttentionData d = AttentionData.get(level);
        long here = cellAt(pos);
        int gx = ChunkPos.getX(here), gz = ChunkPos.getZ(here);
        long best = here;
        double bs = 0, bp = 0;
        // 分数一样（比如刚评估过、这几秒里机器没动，全是 0）就按零件数挑，免得挑到旁边的空格子上（2026-11-21 录像时碰到）
        for (Map.Entry<Long, AttentionData.Cell> e : d.cells.entrySet()) {
            int x = ChunkPos.getX(e.getKey()), z = ChunkPos.getZ(e.getKey());
            if (Math.max(Math.abs(x - gx), Math.abs(z - gz)) > 12) continue;
            AttentionData.Cell c = e.getValue();
            if (c.score > bs || (c.score == bs && c.parts > bp)) { bs = c.score; bp = c.parts; best = e.getKey(); }
        }
        return best;
    }

    /** /celestianail attention：附近的工地。 */
    public static List<String> describe(ServerLevel level, BlockPos pos) {
        AttentionData d = AttentionData.get(level);
        List<String> out = new ArrayList<>();
        long here = cellAt(pos);
        int gx = ChunkPos.getX(here), gz = ChunkPos.getZ(here);
        for (int dx = -3; dx <= 3; dx++)
            for (int dz = -3; dz <= 3; dz++) {
                long k = ChunkPos.asLong(gx + dx, gz + dz);
                AttentionData.Cell c = d.cells.get(k);
                if (c == null || (c.score < 1 && c.attention <= 0) || !isRepresentative(d, k)) continue;
                StringBuilder parts = new StringBuilder();
                for (int i = 0; i < MachineScanner.TYPES; i++)
                    if (c.counts[i] > 0) parts.append(' ').append(MachineScanner.key(MachineScanner.TYPE_BLOCKS[i]).getPath()).append('=').append(c.counts[i]);
                out.add(String.format("[%d,%d] attention %.1f%%  M=%.0f (parts %.0f x %.2f, act %.0f/min, kills %.0f/min, output %.0f/min)  centroid %.0f %.0f %.0f  y %.0f..%.0f%s  lag %.2f%s",
                        gx + dx, gz + dz, c.attention * 100, c.score, c.parts, c.coef, c.activity, c.kills, c.throughput, c.cx, c.cy, c.cz, c.yLo, c.yHi, parts,
                        c.lag, c.lagReason >= 0 ? " (" + lagWhy(c) + ")" : ""));
            }
        if (d.descent != null)
            out.add(String.format("descent over %.0f %.0f %.0f, fires in %.0f s", d.descent.x(), d.descent.y(), d.descent.z(), (d.descent.fireAt() - level.getGameTime()) / 20.0));
        if (out.isEmpty()) out.add("no machine sites nearby");
        return out;
    }

    /** /celestianail attention set <值>：把附近那个工地的注视值设成 value（0..1），然后立刻评估一次。 */
    public static void set(ServerLevel level, BlockPos pos, float value) {
        // 先评估一次，算出重心。30 秒内评估过就不再评估：窗口只有几秒时运转次数太少，分数算成 0（录像时连着设几次碰到）
        if (lastEval == Long.MIN_VALUE || level.getGameTime() - lastEval > 600) evaluate(level);
        AttentionData d = AttentionData.get(level);
        long key = siteNear(level, pos);
        AttentionData.Cell c = d.cell(key);
        c.attention = Math.max(0, Math.min(1, value));
        if (c.attention < NOTICE) c.warned = false;
        else if (!c.warned && c.evaluated && isRepresentative(d, key)) { c.warned = true; notice(level, c); }
        d.setDirty();
        afterUpdate(level, d);
    }

    // ---- 崩服 / 卡服机器 ----

    /** 每分钟数一遍主世界里的实体：按区块（再并进 4×4 区块的格子）数各种容易堆积的实体，以及同一格里最多堆了几个（不算掉落物）。 */
    private static void census(ServerLevel level, Map<Long, Agg> aggs) {
        Map<Long, Integer> perBlock = new HashMap<>();
        Map<Long, Long> blockCell = new HashMap<>();
        for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
            int type = pileType(e);
            if (type < 0) continue;
            long key = cellKey(e.getBlockX() >> 4, e.getBlockZ() >> 4);
            Agg a = aggs.computeIfAbsent(key, k -> new Agg());
            a.pile[type]++;
            a.pileSum[type][0] += e.getX(); a.pileSum[type][1] += e.getY(); a.pileSum[type][2] += e.getZ();
            double w = 0.02;
            a.lx += e.getX() * w; a.ly += e.getY() * w; a.lz += e.getZ() * w; a.lw += w;
            if (e instanceof net.minecraft.world.entity.item.ItemEntity it && it.getItem().hasTag()) a.nbt += it.getItem().getTag().sizeInBytes();
            if (type != 0) {
                long bp = e.blockPosition().asLong();
                perBlock.merge(bp, 1, Integer::sum);
                blockCell.put(bp, key);
            }
        }
        int si = PILE_MIN.length - 1;
        perBlock.forEach((bp, n) -> {
            Agg a = aggs.get(blockCell.get(bp));
            if (a != null && n > a.pile[si]) { a.pile[si] = n; a.stackPos = bp; }
        });
    }

    /** 实体属于哪一种容易堆积的（PILE_NAMES 的下标），不是返回 -1。 */
    private static int pileType(net.minecraft.world.entity.Entity e) {
        if (e instanceof net.minecraft.world.entity.item.ItemEntity) return 0;
        if (e instanceof net.minecraft.world.entity.vehicle.AbstractMinecart) return 1;
        if (e instanceof net.minecraft.world.entity.vehicle.Boat) return 2;
        if (e instanceof net.minecraft.world.entity.decoration.ArmorStand) return 3;
        if (e instanceof net.minecraft.world.entity.item.FallingBlockEntity) return 4;
        if (e instanceof net.minecraft.world.entity.item.PrimedTnt) return 5;
        if (e instanceof net.minecraft.world.entity.projectile.Projectile) return 6;
        if (e instanceof net.minecraft.world.entity.ExperienceOrb) return 7;
        if (e instanceof net.minecraft.world.entity.decoration.HangingEntity) return 8;
        return -1;
    }

    private static double pileMax(Agg w) {
        double m = 0;
        for (double v : w.pile) m = Math.max(m, v);
        return m;
    }

    /**
     * 崩服分数 L（门槛都按判定严格度缩放），记在格子上：每一条信号 ÷ 门槛，取最大的那条当原因。没开严打时也算（指令能看到），但不起作用。
     * 空转那一条要"运转得多"和"每个零件都在高速动"两个条件同时满足（取两者的较小值）：世界吞噬者、树场这类正经机器运转多但每个零件动得慢，
     * 刷怪塔、刷铁机有产出，都不会被算成空转。
     */
    private static void lagScore(AttentionData.Cell cell, long key, Agg w, boolean crackdown, double strict, long now) {
        double best = 0;
        int reason = -1, kind = -1;
        double amount = 0;
        double useful = w.kills + w.throughput;
        double churn = w.act / (1 + 200 * useful);
        double rc = Math.min(churn / (CHURN_MIN / strict), (w.act / Math.max(w.parts, 1)) / (CHURN_DENSITY / strict));
        if (w.parts >= 32 && rc > best) { best = rc; reason = LAG_CHURN; amount = w.parts; }
        double rl = w.lightMoves / (LIGHT_MIN / strict);
        if (rl > best) { best = rl; reason = LAG_LIGHT; amount = w.lightMoves; }
        for (int i = 0; i < PILE_MIN.length; i++) {
            double r = w.pile[i] / (PILE_MIN[i] / strict);
            if (r > best) { best = r; reason = LAG_PILE; kind = i; amount = w.pile[i]; }
        }
        for (int i = 0; i < SPAM_MIN.length; i++) {
            double r = w.spam[i] / (SPAM_MIN[i] / strict);
            if (r > best) { best = r; reason = LAG_SPAM; kind = i; amount = w.spam[i]; }
        }
        double rb = w.nbt / (NBT_MIN / strict);
        if (rb > best) { best = rb; reason = LAG_BOOK; amount = w.nbt / 1024; }
        if (w.lw > 0) { cell.lcx = w.lx / w.lw; cell.lcy = w.ly / w.lw; cell.lcz = w.lz / w.lw; }
        else { cell.lcx = cell.cx; cell.lcy = cell.cy; cell.lcz = cell.cz; }
        // 堆积实体：落点按堆得最密的那一格 / 那一种实体自己的重心（别处零零星星的同类，比如废弃矿井里的矿车，不该把落点拉偏）
        if (reason == LAG_PILE) {
            if (kind == PILE_MIN.length - 1) {
                BlockPos sp = BlockPos.of(w.stackPos);
                cell.lcx = sp.getX() + 0.5; cell.lcy = sp.getY() + 0.5; cell.lcz = sp.getZ() + 0.5;
            } else if (w.pile[kind] > 0) {
                cell.lcx = w.pileSum[kind][0] / w.pile[kind]; cell.lcy = w.pileSum[kind][1] / w.pile[kind]; cell.lcz = w.pileSum[kind][2] / w.pile[kind];
            }
        }
        // 每个格子看的是周围 3×3 格的窗口，同一处崩服机器会让周围好几个格子同时超标：只认崩服信号的重心所在的那一格（不然提示发好几遍、星也好几颗）
        boolean here = reason == LAG_CHURN || cellAt(BlockPos.containing(cell.lcx, cell.lcy, cell.lcz)) == key;
        // 刚打过的崩服机器：清场之前（命中后几秒）它还在，不再认定一次，免得接着又招来一根
        boolean cooling = purgeAt != Long.MIN_VALUE && now < purgeAt + 600
                && Math.hypot(cell.lcx - purgePos.x, cell.lcz - purgePos.z) < 192;
        cell.lag = crackdown && here && !cooling ? best : Math.min(best, 0.999);
        cell.lagReason = best > 0.3 ? reason : -1;
        cell.lagKind = kind;
        cell.lagAmount = amount;
        // 不是空转的崩服机器（刷实体、堆实体、推光源、封区块）：落点按这些信号的重心，不按零件的重心
        if (cell.lag >= 1 && reason != LAG_CHURN && w.lw > 0) {
            cell.cx = cell.lcx; cell.cy = cell.lcy; cell.cz = cell.lcz;
            cell.yLo = Math.min(cell.yLo, cell.lcy - 3); cell.yHi = Math.max(cell.yHi, cell.lcy + 3);
            cell.evaluated = true;
        }
    }

    private static String lagWhy(AttentionData.Cell c) {
        return switch (c.lagReason) {
            case LAG_CHURN -> "idle redstone churn, parts " + Math.round(c.lagAmount);
            case LAG_LIGHT -> "light sources pushed " + Math.round(c.lagAmount) + "/min";
            case LAG_PILE -> "pile of " + Math.round(c.lagAmount) + " " + PILE_NAMES[c.lagKind];
            case LAG_SPAM -> Math.round(c.lagAmount) + " " + SPAM_NAMES[c.lagKind] + " spawned/min";
            case LAG_BOOK -> Math.round(c.lagAmount) + " KB of item NBT in containers";
            default -> "none";
        };
    }

    private static Component lagReasonText(AttentionData.Cell c) {
        String n = String.valueOf(Math.round(c.lagAmount));
        return switch (c.lagReason) {
            case LAG_CHURN -> Component.translatable("message.celestianail.lag_churn", n);
            case LAG_LIGHT -> Component.translatable("message.celestianail.lag_light", n);
            case LAG_PILE -> Component.translatable("message.celestianail.lag_pile", n, Component.translatable("message.celestianail.lag_entity." + PILE_NAMES[c.lagKind]));
            case LAG_SPAM -> Component.translatable("message.celestianail.lag_spam", n, Component.translatable("message.celestianail.lag_entity." + SPAM_NAMES[c.lagKind]));
            default -> Component.translatable("message.celestianail.lag_book", n);
        };
    }

    /**
     * 崩服机器被打以后清场：周围 160 格内堆积的实体（掉落物、矿车、船、盔甲架、下落方块、TNT、投掷物、经验球、展示框）全部清掉，
     * 塞满书页数据（物品 NBT ≥ 64 KB）的容器清空。
     */
    private static void purge(ServerLevel level, Vec3 c) {
        double R = 160;
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(c.x - R, level.getMinBuildHeight(), c.z - R, c.x + R, level.getMaxBuildHeight(), c.z + R);
        int n = 0;
        for (net.minecraft.world.entity.Entity e : level.getEntities((net.minecraft.world.entity.Entity) null, box, e -> pileType(e) >= 0)) { e.discard(); n++; }
        int cleared = 0;
        int cx = (int) Math.floor(c.x) >> 4, cz = (int) Math.floor(c.z) >> 4;
        for (int dx = -10; dx <= 10; dx++)
            for (int dz = -10; dz <= 10; dz++) {
                net.minecraft.world.level.chunk.LevelChunk ch = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                if (ch == null) continue;
                for (net.minecraft.world.level.block.entity.BlockEntity be : List.copyOf(ch.getBlockEntities().values())) {
                    if (!(be instanceof net.minecraft.world.Container ct)) continue;
                    long bytes = 0;
                    for (int i = 0; i < ct.getContainerSize(); i++) { var st = ct.getItem(i); if (st.hasTag()) bytes += st.getTag().sizeInBytes(); }
                    if (bytes >= 64 * 1024) { ct.clearContent(); be.setChanged(); cleared++; }
                }
            }
        CelestiaNailMod.LOG.info("Attention: purged the lag machine site at {} {} {}: {} piled-up entities removed, {} oversized containers emptied",
                Math.round(c.x), Math.round(c.y), Math.round(c.z), n, cleared);
        if (dev.celestianail.NailConfig.lagBan()) {
            for (UUID u : pendingBans) banBuilder(level.getServer(), u, null);
        }
        pendingBans = List.of();
    }

    /**
     * 崩服机器是谁放的：降临那一格和周围一圈格子里放过零件的玩家，只算放得多的（不到最多那个人的 15% 的不算，路过顺手放了一两个方块的不冤枉）。
     * 实体堆（矿车、盔甲架）不是放方块，常常查不到人——查不到就不封。
     */
    private static List<UUID> lagBuilders(AttentionData d, long cell) {
        Map<UUID, Float> w = new java.util.HashMap<>();
        int gx = ChunkPos.getX(cell), gz = ChunkPos.getZ(cell);
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                AttentionData.Cell c = d.cells.get(ChunkPos.asLong(gx + dx, gz + dz));
                if (c != null) c.contributors.forEach((u, f) -> w.merge(u, f, Float::sum));
            }
        float max = 0;
        for (float f : w.values()) max = Math.max(max, f);
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, Float> e : w.entrySet()) if (e.getValue() >= 0.15f * max && max > 0) out.add(e.getKey());
        CelestiaNailMod.LOG.info("Attention: lag machine builders {} (of {} contributors)", out, w.size());
        return out;
    }

    /** 封禁的理由（存在服务器的封禁名单里，被封的人再进服时看到的就是这一句）。 */
    public static final String BAN_REASON = "因试图破坏世界的运行规则而被永久从地脉中抹除";

    public enum BanResult { BANNED, SPARED, UNKNOWN, ALREADY }

    /**
     * 封禁一个放了崩服机器的人：加进封禁名单（来源"天钉"），在线就踢下线（踢出原因就是那句理由）。管理员和单人游戏的房主不封。
     * profile 为 null 时按 UUID 查（在线玩家 / 服务器的玩家缓存）；查不到名字就不封。
     */
    public static BanResult banBuilder(net.minecraft.server.MinecraftServer server, UUID id, com.mojang.authlib.GameProfile profile) {
        net.minecraft.server.players.PlayerList list = server.getPlayerList();
        ServerPlayer online = list.getPlayer(id);
        if (profile == null) profile = online != null ? online.getGameProfile() : server.getProfileCache() == null ? null : server.getProfileCache().get(id).orElse(null);
        if (profile == null) {
            CelestiaNailMod.LOG.info("Attention: lag machine builder {} not banned (unknown name)", id);
            return BanResult.UNKNOWN;
        }
        if (list.isOp(profile) || server.isSingleplayerOwner(profile)) {
            CelestiaNailMod.LOG.info("Attention: lag machine builder {} spared (operator / host)", profile.getName());
            return BanResult.SPARED;
        }
        if (list.getBans().isBanned(profile)) return BanResult.ALREADY;
        list.getBans().add(new net.minecraft.server.players.UserBanListEntry(profile, null, "天钉 / Celestia Nail", null, BAN_REASON));
        if (online != null) online.connection.disconnect(Component.translatable("message.celestianail.lag_banned_kick"));
        CelestiaNailMod.LOG.info("Attention: lag machine builder {} banned: {}", profile.getName(), BAN_REASON);
        return BanResult.BANNED;
    }

    /** 平滑分数为 Ms 时注视值每分钟涨多少（0..1/FASTEST_MIN）。 */
    public static double gainPerMinute(double Ms) {
        double x = Ms - TOLERANCE;
        return x <= 0 ? 0 : x / (x + HALF_X) / FASTEST_MIN;
    }

    private static double clamp01(double x) {
        return x < 0 ? 0 : (x > 1 ? 1 : x);
    }
}

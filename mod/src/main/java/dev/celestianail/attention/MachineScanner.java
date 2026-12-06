package dev.celestianail.attention;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.PistonEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 数主世界里每个区块的机器零件（规模），并给机器的运转计数（见 docs/PLAN.md「生存：大型生电机器招来天钉」）。
 * <ul>
 * <li>规模：区块加载时扫描，先用区块段的调色板判断有没有零件（没有就整段跳过），有才逐格数；放置 / 破坏零件时标脏重扫，
 *     有零件的区块每 5 分钟再重扫一遍兜底（活塞、飞行器会搬方块）。权重见 weight()，数据包可以往标签 celestianail:machine_parts 里加别的方块（权重 1）。</li>
 * <li>运转：只用 Forge 自带的事件，每次只给所在区块的计数器加一点：活塞推拉、红石信号变化、不是玩家的生物死亡（刷怪塔的击杀室）、
 *     铁傀儡生成、掉落物生成。</li>
 * </ul>
 * 这些都只在内存里（区块卸载就丢掉），每分钟由 AttentionServer 汇总成工地的分数。谁放的零件按放置事件记下，汇总时并进存档。
 * <p>
 * 崩服 / 卡服机器的信号（2026-11-22，"严打崩服机器"用，见 AttentionServer.lagScore）：活塞推拉发光方块的次数（光照更新刷屏）、
 * 刷出下落方块 / 投掷物 / 点燃的 TNT / 经验球的速度、区块里容器装的物品 NBT 有多大（塞满成书的潜影盒"封区块"）。
 * 实体堆积（同一格堆几十个矿车、盔甲架）在 AttentionServer 每分钟评估时直接数。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class MachineScanner {
    public static final TagKey<Block> EXTRA_PARTS = TagKey.create(Registries.BLOCK, CelestiaNailMod.id("machine_parts"));

    /** 零件种类（统计个数，预警时说"活塞 412 · 漏斗 230 · 侦测器 188"）。 */
    public static final Block[] TYPE_BLOCKS = {Blocks.PISTON, Blocks.OBSERVER, Blocks.HOPPER, Blocks.COMPARATOR, Blocks.REPEATER,
            Blocks.DISPENSER, Blocks.SLIME_BLOCK, Blocks.REDSTONE_WIRE, Blocks.TNT, Blocks.REDSTONE_TORCH, Blocks.POWERED_RAIL, Blocks.COMMAND_BLOCK};
    public static final int TYPES = TYPE_BLOCKS.length;

    /** 零件的种类（TYPE_BLOCKS 的下标），不是零件返回 -1。 */
    public static int type(BlockState s) {
        Block b = s.getBlock();
        if (b == Blocks.PISTON || b == Blocks.STICKY_PISTON) return 0;
        if (b == Blocks.OBSERVER) return 1;
        if (b == Blocks.HOPPER) return 2;
        if (b == Blocks.COMPARATOR) return 3;
        if (b == Blocks.REPEATER) return 4;
        if (b == Blocks.DISPENSER || b == Blocks.DROPPER) return 5;
        if (b == Blocks.SLIME_BLOCK || b == Blocks.HONEY_BLOCK) return 6;
        if (b == Blocks.REDSTONE_WIRE) return 7;
        if (b == Blocks.TNT) return 8;
        if (b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH) return 9;
        if (b == Blocks.POWERED_RAIL || b == Blocks.DETECTOR_RAIL || b == Blocks.ACTIVATOR_RAIL) return 10;
        if (s.is(EXTRA_PARTS)) return 11;
        return -1;
    }

    private static final float[] TYPE_WEIGHT = {2f, 2f, 1.5f, 1f, 0.5f, 1f, 1f, 0.2f, 3f, 0.3f, 0.3f, 1f};

    /** 零件的权重（规模按它加权）。 */
    public static float weight(BlockState s) {
        int t = type(s);
        return t < 0 ? 0f : TYPE_WEIGHT[t];
    }

    public static boolean isPart(BlockState s) {
        return type(s) >= 0;
    }

    /** 红石信号变化算运转：这些方块通知邻居时计一次。 */
    private static boolean redstoneish(BlockState s) {
        Block b = s.getBlock();
        return b == Blocks.REDSTONE_WIRE || b == Blocks.REPEATER || b == Blocks.COMPARATOR || b == Blocks.OBSERVER
                || b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH || b == Blocks.PISTON || b == Blocks.STICKY_PISTON
                || b == Blocks.DISPENSER || b == Blocks.DROPPER || b == Blocks.HOPPER || b == Blocks.REDSTONE_LAMP;
    }

    /** 一个区块的统计。规模部分每次扫描整个换掉，运转计数一直累加，AttentionServer 每分钟取走清零。 */
    public static final class ChunkStat {
        // 规模（扫描得到）
        public float parts;
        public final int[] counts = new int[TYPES];
        public double sx, sy, sz;                   // 零件位置 × 权重之和（算重心）
        public int yMin = Integer.MAX_VALUE, yMax = Integer.MIN_VALUE;
        // 运转（事件计数）
        public float act, kills, throughput;
        public double tx, ty, tz, tw;              // 击杀 / 铁傀儡 / 掉落物的位置之和（刷怪塔那种零件少、产出多的机器按它找重心）
        public final Map<UUID, Float> placers = new HashMap<>();
        long scannedAt;
        // 崩服机器的信号：推拉发光方块的次数、刷出各种实体的个数（每分钟取走清零），容器里物品 NBT 的字节数（扫描得到）
        public float lightMoves, spamFalling, spamProjectile, spamTnt, spamOrbs;
        public double lx, ly, lz, lw;              // 这些信号发生的位置之和（找崩服机器的重心）
        public long nbtBytes;
        /** 这些容器的平均高度（按字节数加权）。 */
        public double nbtY;

        void resetActivity() {
            act = 0; kills = 0; throughput = 0; tx = ty = tz = tw = 0;
            lightMoves = 0; spamFalling = spamProjectile = spamTnt = spamOrbs = 0; lx = ly = lz = lw = 0;
        }

        void lag(double x, double y, double z, double w) {
            lx += x * w; ly += y * w; lz += z * w; lw += w;
        }
    }

    static final Map<Long, ChunkStat> STATS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Long> QUEUE = new ConcurrentLinkedQueue<>();
    private static final java.util.Set<Long> QUEUED = ConcurrentHashMap.newKeySet();

    private MachineScanner() { }

    static boolean tracked(Level level) {
        return level instanceof ServerLevel && level.dimension() == Level.OVERWORLD;
    }

    private static void enqueue(long chunk) {
        if (QUEUED.add(chunk)) QUEUE.add(chunk);
    }

    private static ChunkStat stat(BlockPos p) {
        return STATS.computeIfAbsent(ChunkPos.asLong(p.getX() >> 4, p.getZ() >> 4), k -> new ChunkStat());
    }

    // ---- 扫描 ----

    /** 每 tick 扫几个排队的区块（AttentionServer 在主世界的 tick 里调）。 */
    static void tick(ServerLevel level, int budget) {
        long now = level.getGameTime();
        for (int i = 0; i < budget; i++) {
            Long k = QUEUE.poll();
            if (k == null) break;
            QUEUED.remove(k);
            int cx = ChunkPos.getX(k), cz = ChunkPos.getZ(k);
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) { STATS.remove(k); continue; }
            scan(level, chunk, now);
        }
        // 有零件的区块每 5 分钟重扫一遍
        if (now % 200 == 0) {
            for (Map.Entry<Long, ChunkStat> e : STATS.entrySet())
                if (e.getValue().parts > 0 && now - e.getValue().scannedAt > 6000) enqueue(e.getKey());
        }
    }

    static void scan(ServerLevel level, LevelChunk chunk, long now) {
        ChunkPos cp = chunk.getPos();
        ChunkStat old = STATS.get(cp.toLong());
        ChunkStat st = new ChunkStat();
        if (old != null) {
            st.act = old.act; st.kills = old.kills; st.throughput = old.throughput;
            st.tx = old.tx; st.ty = old.ty; st.tz = old.tz; st.tw = old.tw;
            st.placers.putAll(old.placers);
            st.lightMoves = old.lightMoves; st.spamFalling = old.spamFalling; st.spamProjectile = old.spamProjectile;
            st.spamTnt = old.spamTnt; st.spamOrbs = old.spamOrbs; st.lx = old.lx; st.ly = old.ly; st.lz = old.lz; st.lw = old.lw;
        }
        long[] nbt = containerNbt(chunk);
        st.nbtBytes = nbt[0];
        st.nbtY = nbt[0] > 0 ? nbt[1] / (double) nbt[0] : 64;
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection sec = sections[i];
            if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(MachineScanner::isPart)) continue;
            int by = chunk.getSectionYFromSectionIndex(i) << 4;
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        BlockState s = sec.getBlockState(x, y, z);
                        int t = type(s);
                        if (t < 0) continue;
                        float w = TYPE_WEIGHT[t];
                        int wy = by + y;
                        st.parts += w;
                        st.counts[t]++;
                        st.sx += (cp.getMinBlockX() + x + 0.5) * w; st.sy += (wy + 0.5) * w; st.sz += (cp.getMinBlockZ() + z + 0.5) * w;
                        st.yMin = Math.min(st.yMin, wy); st.yMax = Math.max(st.yMax, wy);
                    }
        }
        st.scannedAt = now;
        if (st.parts <= 0 && st.act <= 0 && st.kills <= 0 && st.throughput <= 0 && st.placers.isEmpty() && st.lw <= 0 && st.nbtBytes < NBT_KEEP)
            STATS.remove(cp.toLong());
        else STATS.put(cp.toLong(), st);
    }

    /** 区块里容器的物品 NBT 不到这么多字节就不记（普通的箱子、附魔书、几本成书都远远不到）。 */
    static final long NBT_KEEP = 32 * 1024;

    /**
     * 区块里所有容器（箱子、潜影盒、漏斗、投掷器……）和讲台上的物品 NBT 一共多少字节。"封区块"（book ban）就是往一个区块的箱子里
     * 塞满写满字的成书 / 装书的潜影盒，区块数据大到发不出去，进来的人一律被踢。
     */
    /** 返回 {总字节数, 字节数 × 高度之和}。 */
    static long[] containerNbt(LevelChunk chunk) {
        long sum = 0, ySum = 0;
        for (net.minecraft.world.level.block.entity.BlockEntity be : chunk.getBlockEntities().values()) {
            long b = 0;
            if (be instanceof net.minecraft.world.Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    net.minecraft.world.item.ItemStack st = c.getItem(i);
                    if (!st.isEmpty() && st.hasTag()) b += st.getTag().sizeInBytes();
                }
            } else if (be instanceof net.minecraft.world.level.block.entity.LecternBlockEntity lec && lec.getBook().hasTag()) {
                b += lec.getBook().getTag().sizeInBytes();
            }
            sum += b;
            ySum += b * be.getBlockPos().getY();
        }
        return new long[]{sum, ySum};
    }

    /** 测试 / 指令：把附近已加载的区块全部重扫一遍（立刻）。 */
    public static int rescanAround(ServerLevel level, BlockPos center, int chunkRadius) {
        int n = 0;
        int cx = center.getX() >> 4, cz = center.getZ() >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++)
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                LevelChunk c = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                if (c == null) continue;
                scan(level, c, level.getGameTime());
                n++;
            }
        return n;
    }

    // ---- 事件 ----

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof Level l && tracked(l) && event.getChunk() instanceof LevelChunk c) enqueue(c.getPos().toLong());
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof Level l && tracked(l)) STATS.remove(event.getChunk().getPos().toLong());
    }

    @SubscribeEvent
    public static void onPlace(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getLevel() instanceof Level l) || !tracked(l)) return;
        float w = weight(event.getPlacedBlock());
        if (w <= 0) return;
        enqueue(ChunkPos.asLong(event.getPos().getX() >> 4, event.getPos().getZ() >> 4));
        if (event.getEntity() instanceof Player p) stat(event.getPos()).placers.merge(p.getUUID(), w, Float::sum);
    }

    @SubscribeEvent
    public static void onBreak(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof Level l) || !tracked(l)) return;
        if (isPart(event.getState())) enqueue(ChunkPos.asLong(event.getPos().getX() >> 4, event.getPos().getZ() >> 4));
    }

    @SubscribeEvent
    public static void onPiston(PistonEvent.Pre event) {
        if (!(event.getLevel() instanceof Level l) || !tracked(l)) return;
        ChunkStat st = stat(event.getPos());
        st.act += 1f;
        // 推 / 拉的是发光的方块（萤石、海晶灯、红石灯……）：每推一次都要重算一大片光照，崩服机器常用
        BlockPos front = event.getPos().relative(event.getDirection());
        if (l.getBlockState(front).getLightEmission(l, front) > 0 || l.getBlockState(front.relative(event.getDirection())).getLightEmission(l, front.relative(event.getDirection())) > 0) {
            st.lightMoves += 1f;
            st.lag(front.getX() + 0.5, front.getY() + 0.5, front.getZ() + 0.5, 1);
        }
        // 飞行器、世界吞噬者会把零件搬进别的区块（搬方块不触发放置事件）：有活塞在动的区块 30 秒内没扫过就重扫，
        // 不然新区块的零件一直是 0、旧区块要等 5 分钟才清掉（2026-11-19 校准时发现）
        if (l.getGameTime() - st.scannedAt > 600) enqueue(ChunkPos.asLong(event.getPos().getX() >> 4, event.getPos().getZ() >> 4));
    }

    @SubscribeEvent
    public static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        if (!(event.getLevel() instanceof Level l) || !tracked(l)) return;
        if (!redstoneish(event.getState())) return;
        ChunkStat st = STATS.get(ChunkPos.asLong(event.getPos().getX() >> 4, event.getPos().getZ() >> 4));
        if (st != null && st.parts > 0) st.act += 0.25f;          // 只算有零件的区块（别处的零星红石不管）
    }

    @SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        var e = event.getEntity();
        if (e instanceof Player || !tracked(e.level())) return;
        ChunkStat st = stat(e.blockPosition());
        st.kills += 1f;
        st.tx += e.getX() * 2; st.ty += e.getY() * 2; st.tz += e.getZ() * 2; st.tw += 2;
    }

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent event) {
        if (event.loadedFromDisk() || !tracked(event.getLevel())) return;
        var e = event.getEntity();
        // 崩服机器常刷的实体：下落方块（沙子、铁砧）、投掷物（箭、雪球、烟花、凋灵之首）、点燃的 TNT、经验球
        if (e instanceof net.minecraft.world.entity.item.FallingBlockEntity) { ChunkStat st = stat(e.blockPosition()); st.spamFalling++; st.lag(e.getX(), e.getY(), e.getZ(), 0.05); return; }
        if (e instanceof net.minecraft.world.entity.projectile.Projectile) { ChunkStat st = stat(e.blockPosition()); st.spamProjectile++; st.lag(e.getX(), e.getY(), e.getZ(), 0.05); return; }
        if (e instanceof net.minecraft.world.entity.item.PrimedTnt) { ChunkStat st = stat(e.blockPosition()); st.spamTnt++; st.lag(e.getX(), e.getY(), e.getZ(), 0.2); return; }
        if (e instanceof net.minecraft.world.entity.ExperienceOrb) { ChunkStat st = stat(e.blockPosition()); st.spamOrbs++; st.lag(e.getX(), e.getY(), e.getZ(), 0.01); return; }
        float w;
        if (e instanceof IronGolem) w = 5f;
        else if (e instanceof ItemEntity) w = 0.05f;
        else return;
        ChunkStat st = stat(e.blockPosition());
        st.throughput += w;
        st.tx += e.getX() * w; st.ty += e.getY() * w; st.tz += e.getZ() * w; st.tw += w;
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        STATS.clear();
        QUEUE.clear();
        QUEUED.clear();
    }

    static ResourceLocation key(Block b) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b);
    }
}

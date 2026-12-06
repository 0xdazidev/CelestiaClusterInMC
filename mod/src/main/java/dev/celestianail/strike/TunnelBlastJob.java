package dev.celestianail.strike;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 地下爆炸的冲击波顺着空气走：从空腔的边上往外，在连通的空气里（矿道、机器房间、天然洞穴）做广度优先搜索，记下每一格"沿通道走的距离"。
 * 被实心岩石隔开的地方冲击波过不去（那里只有震动，见 StrikeManager）。空腔里面的东西炸开时已经全部结算（StrikeManager.burst），
 * 所以不在空腔里面一格格地搜（以前从中心搜，光空腔本身就二十多万格，2026-11-19 搜满了上限、服务器卡了 2 秒）：
 * 先找出空腔边界外面一层本来就是空的格子（矿道、洞穴和空腔相交的地方），按它到中心的直线距离当起点，再往外搜。
 * <ul>
 * <li>能走的格子：空气、没有碰撞箱的方块（红石粉、铁轨、火把……）、易碎件；空腔里面不走；</li>
 * <li>易碎件（红石粉、中继器、比较器、红石火把、拉杆、按钮、铁轨、压力板、玻璃、玻璃板等）在 FRAGILE_RANGE 内被震碎，不掉落；
 *     玻璃震碎以后冲击波接着往里走；</li>
 * <li>生物按这个距离结算（StrikeManager 查 distance()）。</li>
 * </ul>
 * 前沿跟着时间走（冲击波在通道里约 400 m/s），每 tick 有处理格数的上限，总格数和最远距离也有上限（大溶洞里不会无限扩散）。
 */
public final class TunnelBlastJob {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    /** 沿通道最远传多远（格）。 */
    public static final int MAX_DIST = 170;
    /** 易碎件在这个距离内被震碎。 */
    public static final int FRAGILE_RANGE = 120;
    private static final int MAX_NODES = 160_000;

    private final ServerLevel level;
    private final CaveJob cave;
    private final BlockPos center;
    private final Long2IntOpenHashMap dist = new Long2IntOpenHashMap();
    private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
    private boolean seeded;
    private int shattered, seeds;
    private long nanos;

    public TunnelBlastJob(ServerLevel level, CaveJob cave, BlockPos center) {
        this.level = level;
        this.cave = cave;
        this.center = center;
        dist.defaultReturnValue(-1);
    }

    public boolean done() { return seeded && queue.isEmpty(); }
    public int seeds() { return seeds; }

    /** 空腔边界外面一层（rho 1.0–1.1）里本来就能走的格子，按到中心的直线距离排好当起点。 */
    private void seed() {
        seeded = true;
        double rx = StrikeTimeline.CAVE_RX * 1.25, ry = StrikeTimeline.CAVE_RY * 1.25;
        java.util.List<long[]> list = new java.util.ArrayList<>();
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        int r = (int) Math.ceil(rx), h = (int) Math.ceil(ry);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++)
                for (int dy = -h; dy <= h; dy++) {
                    double e = (dx * dx + dz * dz) / (rx * rx) + (double) (dy * dy) / (ry * ry);
                    if (e > 1) continue;
                    // 噪声只扭 ±9%：离边界远的先跳过，不算噪声
                    double raw = Math.sqrt((dx * dx + dz * dz) / (StrikeTimeline.CAVE_RX * StrikeTimeline.CAVE_RX) + (double) (dy * dy) / (StrikeTimeline.CAVE_RY * StrikeTimeline.CAVE_RY));
                    if (raw < 0.9 || raw > 1.22) continue;
                    q.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (level.isOutsideBuildHeight(q) || !level.isLoaded(q)) continue;
                    double rho = cave.rho(q.getX() + 0.5, q.getY() + 0.5, q.getZ() + 0.5);
                    if (rho < 1.0 || rho >= 1.1) continue;
                    BlockState s = level.getBlockState(q);
                    if (!s.getFluidState().isEmpty() || !(s.isAir() || s.getCollisionShape(level, q).isEmpty() || fragile(s))) continue;
                    list.add(new long[]{(long) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz)), q.asLong()});
                }
        list.sort((a, b) -> Long.compare(a[0], b[0]));
        for (long[] l : list) {
            if (dist.containsKey(l[1])) continue;
            dist.put(l[1], (int) l[0]);
            queue.enqueue(l[1]);
        }
        seeds = list.size();
    }
    public int shattered() { return shattered; }
    public int visited() { return dist.size(); }
    public double millis() { return nanos / 1e6; }

    /** 沿通道到这一格的距离；冲击波没到（或到不了）返回 -1。 */
    public int distance(BlockPos p) {
        return dist.get(p.asLong());
    }

    /** 处理距离不超过 front 的格子，最多 budget 格。 */
    public void tick(double front, int budget) {
        long t0 = System.nanoTime();
        if (!seeded) seed();
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(), q = new BlockPos.MutableBlockPos();
        while (!queue.isEmpty() && n < budget) {
            long cur = queue.firstLong();
            int d = dist.get(cur);
            if (d > front) break;
            queue.dequeueLong();
            n++;
            if (d >= MAX_DIST || dist.size() > MAX_NODES) continue;
            p.set(cur);
            for (Direction dir : Direction.values()) {
                q.setWithOffset(p, dir);
                if (level.isOutsideBuildHeight(q) || !level.isLoaded(q)) continue;
                long k = q.asLong();
                if (dist.containsKey(k)) continue;
                BlockState s = level.getBlockState(q);
                if (cave.rho(q.getX() + 0.5, q.getY() + 0.5, q.getZ() + 0.5) < 1.0) continue;     // 空腔里面炸开时已经结算过
                // 不走水和岩浆：含水层、地下湖连成一大片，搜进去就是几十万格（2026-11-19 每次都搜满上限）
                boolean pass = s.getFluidState().isEmpty() && (s.isAir() || s.getCollisionShape(level, q).isEmpty());
                if (fragile(s) && d + 1 <= FRAGILE_RANGE) {
                    level.setBlock(q, s.getFluidState().isEmpty() ? Blocks.AIR.defaultBlockState() : s.getFluidState().createLegacyBlock(), FLAGS);
                    shattered++;
                    pass = true;
                }
                if (!pass) continue;
                dist.put(k, d + 1);
                queue.enqueue(k);
            }
        }
        nanos += System.nanoTime() - t0;
    }

    /** 冲击波一吹就碎的东西。 */
    public static boolean fragile(BlockState s) {
        return s.is(Blocks.REDSTONE_WIRE) || s.is(Blocks.REPEATER) || s.is(Blocks.COMPARATOR)
                || s.is(Blocks.REDSTONE_TORCH) || s.is(Blocks.REDSTONE_WALL_TORCH) || s.is(Blocks.LEVER)
                || s.is(BlockTags.BUTTONS) || s.is(BlockTags.RAILS) || s.is(BlockTags.PRESSURE_PLATES)
                || s.is(Blocks.TORCH) || s.is(Blocks.WALL_TORCH) || s.is(Blocks.SOUL_TORCH) || s.is(Blocks.SOUL_WALL_TORCH)
                || s.is(Blocks.TRIPWIRE) || s.is(Blocks.TRIPWIRE_HOOK) || s.is(Blocks.DAYLIGHT_DETECTOR)
                || s.is(Blocks.LANTERN) || s.is(Blocks.SOUL_LANTERN) || s.is(BlockTags.FLOWER_POTS)
                || s.is(net.minecraftforge.common.Tags.Blocks.GLASS) || s.is(net.minecraftforge.common.Tags.Blocks.GLASS_PANES);
    }
}

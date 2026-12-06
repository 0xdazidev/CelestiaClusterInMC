package dev.celestianail.strike;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.tags.BlockTags;

import java.util.ArrayList;
import java.util.List;

/**
 * 贯穿打击在机器那一层炸出的空腔：椭球（水平半轴 CAVE_RX、竖直半轴 CAVE_RY），边界用三维噪声扭过，不是光滑的椭球。
 * 里面清空；内壁一层焦黑（黑石、玄武岩、岩浆块、少量黑曜石，同地表坑）；外面一圈碎裂带（到 CAVE_SHELL 倍）：
 * 石头 → 圆石 / 沙砾，深板岩 → 深板岩圆石，越往外越少。
 * 和挖坑一样按列从中心往外处理、跟着前沿走，每 tick 有写方块的上限；不触发邻居更新、不掉落物品；
 * 箱子之类的容器先清空再删（不然里面的东西会喷一地）。基岩这类硬度 < 0 的方块不动，黑曜石照样挖掉。
 */
public final class CaveJob {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private final ServerLevel level;
    private final double cx, cy, cz, rx, ry;
    private final long seed;
    private final RandomSource rnd;
    private final List<int[]> columns = new ArrayList<>();
    private int index;
    private long ops, nanos;

    public CaveJob(ServerLevel level, double cx, double cy, double cz) {
        this.level = level;
        this.cx = cx; this.cy = cy; this.cz = cz;
        this.rx = StrikeTimeline.CAVE_RX; this.ry = StrikeTimeline.CAVE_RY;
        this.seed = BlockPos.containing(cx, cy, cz).asLong() * 0x9E3779B97F4A7C15L + 17;
        this.rnd = RandomSource.create(seed);
        int r = (int) Math.ceil(rx * StrikeTimeline.CAVE_SHELL * 1.1);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++)
                if (dx * dx + dz * dz <= r * r) columns.add(new int[]{dx, dz});
        columns.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
    }

    public boolean done() { return index >= columns.size(); }
    public long ops() { return ops; }
    public double millis() { return nanos / 1e6; }

    /** 归一化的"离中心多远"：< 1 在空腔里，1..CAVE_SHELL 是碎裂带。边界按三维噪声扭 ±9%。 */
    public double rho(double x, double y, double z) {
        double ux = (x - cx) / rx, uy = (y - cy) / ry, uz = (z - cz) / rx;
        double r = Math.sqrt(ux * ux + uy * uy + uz * uz);
        double n = 0.65 * noise(x / 13.0, y / 11.0, z / 13.0) + 0.35 * noise(x / 5.0 + 31, y / 5.0, z / 5.0 - 17);
        return r * (1 + 0.18 * (n - 0.5));
    }

    /** 处理水平距离不超过 front 的列，最多 budget 次写方块。 */
    public void tick(double front, int budget) {
        long t0 = System.nanoTime();
        int used = 0;
        while (index < columns.size() && used < budget) {
            int[] c = columns.get(index);
            if (Math.sqrt(c[0] * c[0] + c[1] * c[1]) > front) break;
            used += column(c[0], c[1]);
            index++;
        }
        ops += used;
        nanos += System.nanoTime() - t0;
    }

    private int column(int dx, int dz) {
        int x = (int) Math.floor(cx) + dx, z = (int) Math.floor(cz) + dz;
        double hx = (x + 0.5 - cx) / (rx * StrikeTimeline.CAVE_SHELL * 1.1), hz = (z + 0.5 - cz) / (rx * StrikeTimeline.CAVE_SHELL * 1.1);
        double h2 = hx * hx + hz * hz;
        if (h2 >= 1) return 0;
        double span = ry * StrikeTimeline.CAVE_SHELL * 1.1 * Math.sqrt(1 - h2);
        int y0 = Math.max(level.getMinBuildHeight(), (int) Math.floor(cy - span)), y1 = Math.min(level.getMaxBuildHeight() - 1, (int) Math.ceil(cy + span));
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = y0; y <= y1; y++) {
            double r = rho(x + 0.5, y + 0.5, z + 0.5);
            if (r >= StrikeTimeline.CAVE_SHELL) continue;
            p.set(x, y, z);
            BlockState s = level.getBlockState(p);
            if (CraterJob.unbreakable(level, s, p)) continue;                 // 基岩之类（正在推拉的活塞不算）
            if (r < 1.0) {
                if (s.isAir()) continue;
                if (s.hasBlockEntity()) Clearable.tryClear(level.getBlockEntity(p));
                level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
                n++;
            } else if (r < 1.06) {
                // 内壁：焦黑。底下（下半球）多铺岩浆块和黑曜石，像地表坑的坑底
                if (s.isAir() && y > cy) continue;                                 // 顶上本来是空的就不往空中铺
                if (s.hasBlockEntity()) Clearable.tryClear(level.getBlockEntity(p));
                level.setBlock(p, lining(x, y, z), FLAGS);
                n++;
            } else {
                // 碎裂带：越往外越少
                double k = (r - 1.06) / (StrikeTimeline.CAVE_SHELL - 1.06);
                if (rnd.nextDouble() > 0.85 * (1 - k)) continue;
                BlockState f = fractured(s);
                if (f == null) continue;
                level.setBlock(p, f, FLAGS);
                n++;
            }
        }
        return n;
    }

    /**
     * 内壁：焦黑的岩石（黑石、玄武岩、深板岩圆石、少量黑曜石），大片相连、不是一格一格随机撒。
     * 岩浆块只在空腔底部成片出现（按噪声，一摊一摊的），以前到处随机撒，黑暗里像满天的橙色碎屑（2026-11-19）。
     */
    private BlockState lining(int x, int y, int z) {
        double n = noise(x / 6.0 + 101, y / 6.0, z / 6.0 - 57);
        float f = rnd.nextFloat();
        boolean floor = y < cy - ry * 0.55;
        if (floor && n > 0.68 && f < 0.85) return Blocks.MAGMA_BLOCK.defaultBlockState();
        if (floor && n < 0.25 && f < 0.6) return Blocks.OBSIDIAN.defaultBlockState();
        if (n > 0.55) return f < 0.8 ? Blocks.BASALT.defaultBlockState() : Blocks.BLACKSTONE.defaultBlockState();
        if (n > 0.35) return f < 0.75 ? Blocks.BLACKSTONE.defaultBlockState() : Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        return f < 0.6 ? Blocks.COBBLED_DEEPSLATE.defaultBlockState() : Blocks.SMOOTH_BASALT.defaultBlockState();
    }

    /** 碎裂带：石头碎成圆石 / 沙砾，深板岩碎成深板岩圆石；别的不动（返回 null）。 */
    private BlockState fractured(BlockState s) {
        float f = rnd.nextFloat();
        if (s.is(Blocks.DEEPSLATE) || s.is(Blocks.TUFF)) return f < 0.8 ? Blocks.COBBLED_DEEPSLATE.defaultBlockState() : Blocks.GRAVEL.defaultBlockState();
        if (s.is(BlockTags.BASE_STONE_OVERWORLD)) return f < 0.7 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.GRAVEL.defaultBlockState();
        if (s.is(BlockTags.DIRT)) return Blocks.COARSE_DIRT.defaultBlockState();
        return null;
    }

    /** 三维值噪声，0..1。 */
    private double noise(double x, double y, double z) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y), z0 = (int) Math.floor(z);
        double fx = x - x0, fy = y - y0, fz = z - z0;
        fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy); fz = fz * fz * (3 - 2 * fz);
        double c000 = hash(x0, y0, z0), c100 = hash(x0 + 1, y0, z0), c010 = hash(x0, y0 + 1, z0), c110 = hash(x0 + 1, y0 + 1, z0);
        double c001 = hash(x0, y0, z0 + 1), c101 = hash(x0 + 1, y0, z0 + 1), c011 = hash(x0, y0 + 1, z0 + 1), c111 = hash(x0 + 1, y0 + 1, z0 + 1);
        double a = c000 + (c100 - c000) * fx, b = c010 + (c110 - c010) * fx, c = c001 + (c101 - c001) * fx, d = c011 + (c111 - c011) * fx;
        double e = a + (b - a) * fy, g = c + (d - c) * fy;
        return e + (g - e) * fz;
    }

    private double hash(int x, int y, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }
}

package dev.celestianail.strike;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;

/**
 * 坑外的冲击波效果，跟着前沿一圈圈往外处理：
 * - 剥树叶：150 格内全部吹掉，150–250 格按距离递减（从 100% 到 20%）。
 * - 挂在树上、需要依附的东西（藤蔓、发光地衣、垂根、红树胎生苗、可可豆、孢子花、苔藓地毯、积雪层）在 250 格内一律吹掉，
 *   避免树叶没了它们还悬在半空。
 * - 地面植物（草、蕨、花、树苗、浆果丛、杜鹃花丛等）按同样的概率吹掉；按整列判断，两格高的植物上下两半一起处理。
 * - 零星着火：39–120 格内按 8×8 的斑块随机点燃地表，越近越密，大约只有 5% 的地面着火，不会整片烧。
 * 只处理已加载的区块；用高度图快速跳过没有树叶的列；每 tick 有列数和写方块的上限。
 * <p>
 * 缓降打击（DescentStrike）也用它，半径换成跟着地面爆炸的外沿走（第二个构造函数）。
 */
public final class BlastFieldJob {
    private static final int LEAF_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private final ServerLevel level;
    private final BlockPos center;
    private final long seed;
    private final List<int[]> columns = new ArrayList<>();
    private int index;
    private int leaves, plants, fires, skipped;
    private long nanos;
    /** 剥树叶：stripFull 以内全剥，到 stripMax 递减到 20%；点火：fireMin..fireMax，斑块密度最高 fireDensity。 */
    private final double stripFull, stripMax, fireMin, fireMax, fireDensity;

    public BlastFieldJob(ServerLevel level, BlockPos center) {
        // 坑里由 CraterJob 整列清空，从坑沿开始处理
        this(level, center, StrikeTimeline.CRATER_RADIUS - 1, StrikeTimeline.LEAF_STRIP_FULL, StrikeTimeline.LEAF_STRIP_MAX,
                StrikeTimeline.FIRE_MIN, StrikeTimeline.FIRE_MAX, 0.30);
    }

    public BlastFieldJob(ServerLevel level, BlockPos center, double rmin, double stripFull, double stripMax,
                         double fireMin, double fireMax, double fireDensity) {
        this.level = level;
        this.center = center;
        this.seed = center.asLong() * 31 + 7;
        this.stripFull = stripFull; this.stripMax = stripMax;
        this.fireMin = fireMin; this.fireMax = fireMax; this.fireDensity = fireDensity;
        int R = (int) Math.ceil(Math.max(stripMax, fireMax));
        for (int dx = -R; dx <= R; dx++)
            for (int dz = -R; dz <= R; dz++) {
                int d2 = dx * dx + dz * dz;
                if (d2 >= rmin * rmin && d2 <= R * R) columns.add(new int[]{dx, dz, d2});
            }
        columns.sort((a, b) -> Integer.compare(a[2], b[2]));
    }

    public boolean done() { return index >= columns.size(); }
    public int leaves() { return leaves; }
    public int plants() { return plants; }
    public int fires() { return fires; }
    /** 区块没加载、跳过了多少列。 */
    public int skipped() { return skipped; }
    public int columns() { return columns.size(); }
    public double millis() { return nanos / 1e6; }

    public void tick(double front, int columnBudget, int writeBudget) {
        long t0 = System.nanoTime();
        int cols = 0, writes = 0;
        double f2 = front * front;
        while (index < columns.size() && cols < columnBudget && writes < writeBudget) {
            int[] c = columns.get(index);
            if (c[2] > f2) break;
            writes += column(c[0], c[1], Math.sqrt(c[2]));
            cols++;
            index++;
        }
        nanos += System.nanoTime() - t0;
    }

    private int column(int dx, int dz, double r) {
        int x = center.getX() + dx, z = center.getZ() + dz;
        if (!level.hasChunk(x >> 4, z >> 4)) { skipped++; return 0; }
        int n = 0;
        int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);          // 最高的非空气方块之上
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        if (r <= stripMax && surface > ground - 1) {
            double keep = r <= stripFull ? 1.0 : Mth.lerp((r - stripFull) / (stripMax - stripFull), 1.0, 0.2);
            boolean columnPlants = hash(x, 0, z, 4) < keep;
            for (int y = surface - 1; y >= ground; y--) {
                p.set(x, y, z);
                BlockState s = level.getBlockState(p);
                if (s.isAir()) continue;
                boolean remove;
                if (s.is(BlockTags.LEAVES)) remove = hash(x, y, z, 1) < keep;
                else if (fragile(s)) remove = true;
                else if (groundPlant(s)) remove = columnPlants;
                else continue;
                if (!remove) continue;
                level.setBlock(p, Blocks.AIR.defaultBlockState(), LEAF_FLAGS);
                if (s.is(BlockTags.LEAVES)) leaves++; else plants++;
                n++;
            }
        }
        if (r >= fireMin && r <= fireMax) {
            double k = (r - fireMin) / (fireMax - fireMin);
            double patch = 0.03 + fireDensity * Math.pow(1 - k, 1.3);
            if (hash(x >> 3, 0, z >> 3, 2) < patch && hash(x, 0, z, 3) < 0.45) {
                p.set(x, ground, z);
                if (level.getBlockState(p).isAir() && BaseFireBlock.canBePlacedAt(level, p, Direction.NORTH)) {
                    level.setBlock(p, BaseFireBlock.getState(level, p), Block.UPDATE_ALL);
                    fires++;
                    n++;
                }
            }
        }
        return n;
    }

    /** 自检：重新扫一遍处理过的列，统计残留的依附类方块（应为 0）和还剩的树叶。只在测试时调用。 */
    public String audit() {
        int fragileLeft = 0, leavesLeft = 0, scanned = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int[] c : columns) {
            int x = center.getX() + c[0], z = center.getZ() + c[1];
            if (!level.hasChunk(x >> 4, z >> 4)) continue;
            scanned++;
            int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            for (int y = surface - 1; y >= ground; y--) {
                BlockState s = level.getBlockState(p.set(x, y, z));
                if (fragile(s)) fragileLeft++;
                else if (s.is(BlockTags.LEAVES)) leavesLeft++;
            }
        }
        return "scanned " + scanned + " columns, fragile left " + fragileLeft + ", leaves left " + leavesLeft;
    }

    /** 依附在别的方块上、树叶没了就会悬空的东西。 */
    static boolean fragile(BlockState s) {
        return s.is(Blocks.VINE) || s.is(Blocks.GLOW_LICHEN) || s.is(Blocks.HANGING_ROOTS)
                || s.is(Blocks.CAVE_VINES) || s.is(Blocks.CAVE_VINES_PLANT)
                || s.is(Blocks.WEEPING_VINES) || s.is(Blocks.WEEPING_VINES_PLANT)
                || s.is(Blocks.TWISTING_VINES) || s.is(Blocks.TWISTING_VINES_PLANT)
                || s.is(Blocks.MANGROVE_PROPAGULE) || s.is(Blocks.COCOA) || s.is(Blocks.SPORE_BLOSSOM)
                || s.is(Blocks.MOSS_CARPET) || s.is(Blocks.SNOW);
    }

    /** 长在地面上的植物。 */
    static boolean groundPlant(BlockState s) {
        return s.is(Blocks.GRASS) || s.is(Blocks.TALL_GRASS) || s.is(Blocks.FERN) || s.is(Blocks.LARGE_FERN)
                || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS) || s.is(Blocks.DEAD_BUSH)
                || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.AZALEA) || s.is(Blocks.FLOWERING_AZALEA)
                || s.is(Blocks.PINK_PETALS) || s.is(Blocks.BROWN_MUSHROOM) || s.is(Blocks.RED_MUSHROOM);
    }

    private double hash(int x, int y, int z, int salt) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L) ^ (salt * 0x27D4EB2F165667C5L);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }
}

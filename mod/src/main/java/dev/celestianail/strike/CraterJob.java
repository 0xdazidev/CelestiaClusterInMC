package dev.celestianail.strike;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayList;
import java.util.List;

/**
 * 挖坑：碗形坑（抛物面）+ 坑壁焦黑 + 坑沿一圈抛出物。
 * 参考 The Shooting Star 的思路：按列从中心往外处理，跟着冲击波前沿走，每 tick 有操作上限，不触发邻居更新、不掉落物品。
 * 坑边上的水在挖完后安排一次流体更新，让它自然流进坑里。
 * <p>
 * 坑壁（2026-11-23 用户：大威力的坑在山地里"一刀切"成几十格高的竖直圆筒墙）：以前坑口以内比落点高的地全部清掉、坑口以外一格不动，
 * 落点周围的地比落点高（谷地、恶地台地边、山脚）时坑口就是一圈竖直的墙，坑越大越明显。现实里简单撞击坑的内壁是一整段斜坡，
 * 陡的上部塌进坑里，坡脚堆着塌下来的碎石。现在：
 * <ul>
 * <li>坑口外面比"坡面"高的地也切掉：坡面从坑口接着碗壁的坡度往外往上（tan ≈ 2D/R，默认约 40°），最多往外延伸 1.3 R（不超过 100 格）；</li>
 * <li>坑口轮廓和坡度都按方向起伏（几个低频正弦叠加），不是正圆、不是一样陡；每列再抖一格；</li>
 * <li>坡脚（碗里靠坑口的一圈）按外面坡有多高堆一层塌下来的碎石：坑壁上露出来的地层方块 + 砂砾、圆石、砂土；</li>
 * <li>切面低处撒一层焦土碎石接上坑底，高处露出原来的地层；抛出物只堆在没怎么切的坑沿上（不往陡坡上贴）。</li>
 * </ul>
 */
public final class CraterJob {
    /** 写方块的标记：通知客户端 + 已知形状 + 不掉落，不通知邻居（避免连锁更新）。 */
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    /** 按方向记坑口外坡的高度、坡上的方块（360° 分成这么多份）。 */
    private static final int BINS = 96;

    private final ServerLevel level;
    private final BlockPos center;
    private final double radius, depth;
    /** 坡面的基础坡度（tan），坡面最多伸到坑口外多远。 */
    private final double slope, ext;
    /** 坑沿抛出物最厚多少格。 */
    private final double rimHeight;
    /** 只清到这个高度为止（高空机器那种打法：天钉穿过的机器只挖穿路径，坑不把整列清到天上）。 */
    private final int maxClearY;
    private final List<int[]> columns = new ArrayList<>();
    private final RandomSource rnd;
    /** 坑口轮廓、坡度的起伏：每项 {频率, 振幅, 相位}。 */
    private final double[][] rimWave, slopeWave;
    /** 每个方向坑口外坡顶比落点高多少格（挖之前量的），坡上露出来的方块（坡脚碎石用）。 */
    private final float[] wallH = new float[BINS];
    private final BlockState[] wallBlock = new BlockState[BINS];
    private int index;
    private long ops;
    private long nanos;

    public CraterJob(ServerLevel level, BlockPos center, double radius, double depth) {
        this(level, center, radius, depth, Integer.MAX_VALUE);
    }

    public CraterJob(ServerLevel level, BlockPos center, double radius, double depth, int maxClearY) {
        this.level = level;
        this.maxClearY = maxClearY;
        this.center = center;
        this.radius = radius;
        this.depth = depth;
        this.slope = Math.max(0.6, Math.min(1.2, 2 * depth / radius));
        this.ext = extension(radius);
        this.rimHeight = Math.max(3.0, 0.085 * radius);
        this.rnd = RandomSource.create(center.asLong());
        this.rimWave = waves(new int[]{2, 3, 5, 8}, new double[]{0.45, 0.3, 0.15, 0.1});
        this.slopeWave = waves(new int[]{2, 3, 4, 7}, new double[]{0.4, 0.3, 0.2, 0.1});
        double maxRim = radius * 1.07;
        double reach = maxRim + ext;
        int r = (int) Math.ceil(reach);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++)
                if (dx * dx + dz * dz <= reach * reach) columns.add(new int[]{dx, dz});
        columns.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
        surveyWalls();
    }

    /** 坡面最多伸到坑口外多远。 */
    static double extension(double radius) {
        return Math.min(1.3 * radius, 100);
    }

    /** 挖坑会碰到的最远距离（打击开始时按它强制加载区块）。 */
    public static double reach(double radius) {
        return radius * 1.07 + extension(radius) + 2;
    }

    private double[][] waves(int[] freq, double[] amp) {
        double[][] w = new double[freq.length][];
        for (int i = 0; i < freq.length; i++) w[i] = new double[]{freq[i], amp[i], rnd.nextDouble() * Math.PI * 2};
        return w;
    }

    /** -1 … 1 的低频起伏（按方向）。 */
    private static double wave(double[][] w, double theta) {
        double s = 0;
        for (double[] k : w) s += k[1] * Math.sin(k[0] * theta + k[2]);
        return s;
    }

    /** 这个方向的坑口半径。 */
    private double rimAt(double theta) {
        return radius * (1 + 0.065 * wave(rimWave, theta));
    }

    /** 这个方向的坡度（tan）。 */
    private double slopeAt(double theta) {
        return slope * (1 + 0.18 * wave(slopeWave, theta));
    }

    private static int bin(double theta) {
        int b = (int) Math.floor((theta + Math.PI) / (Math.PI * 2) * BINS);
        return Math.floorMod(b, BINS);
    }

    /** 挖之前沿每个方向往外量：坑口外的地比落点高多少（坡脚碎石按它堆），顺手取一块坡上的方块。 */
    private void surveyWalls() {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int b = 0; b < BINS; b++) {
            double th = (b + 0.5) / BINS * Math.PI * 2 - Math.PI;
            double rim = rimAt(th), s = slopeAt(th);
            float best = 0;
            int bestX = 0, bestZ = 0, bestTop = center.getY();
            for (double d = 2; d <= ext; d += 4) {
                int x = center.getX() + (int) Math.round(Math.cos(th) * (rim + d));
                int z = center.getZ() + (int) Math.round(Math.sin(th) * (rim + d));
                if (!level.hasChunk(x >> 4, z >> 4)) break;
                int top = Math.min(maxClearY, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
                // 只算真的会被切掉的那一截（地面高出坡面的部分）
                float h = (float) Math.min(top - center.getY(), d * s + 6);
                if (h > best) { best = h; bestX = x; bestZ = z; bestTop = top; }
            }
            wallH[b] = best;
            BlockState pick = Blocks.STONE.defaultBlockState();
            if (best > 2) {
                for (int tries = 0; tries < 6; tries++) {
                    int y = center.getY() + 1 + rnd.nextInt(Math.max(1, bestTop - center.getY() - 1));
                    p.set(bestX, y, bestZ);
                    BlockState s2 = level.getBlockState(p);
                    if (s2.isSolidRender(level, p) && !s2.hasBlockEntity() && !unbreakable(s2, p)) { pick = s2; break; }
                }
            }
            wallBlock[b] = pick;
        }
    }

    public boolean done() {
        return index >= columns.size();
    }

    public long ops() { return ops; }
    public double millis() { return nanos / 1e6; }

    /** 处理半径不超过 front 的列，最多 budget 次写方块。 */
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
        int x = center.getX() + dx, z = center.getZ() + dz;
        // 没加载的区块不碰（读高度会当场加载 / 生成区块，服务器卡住）；打击开始时已经按 reach() 强制加载了
        if (!level.hasChunk(x >> 4, z >> 4)) return 0;
        double r = Math.sqrt(dx * dx + dz * dz);
        double th = Math.atan2(dz, dx);
        double rim = rimAt(th);
        int cy = center.getY();
        int top = Math.min(maxClearY, Math.max(level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z)));
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        if (r < rim) {
            double k = r / rim;
            int floor = cy - (int) Math.round(depth * (1 - k * k) + (rnd.nextDouble() - 0.5) * 1.2);
            n += clear(x, z, floor, top);
            p.set(x, floor, z);
            BlockState fs = level.getBlockState(p);
            // 原来的地面比碗底还低（湖面、低地）：坑底不往空中 / 水里铺，不然会在湖面上方悬一层碗形的石壳（2026-11-13 踩过）
            boolean solidFloor = !unbreakable(fs, p) && !fs.isAir() && fs.getFluidState().isEmpty();
            if (solidFloor) {
                level.setBlock(p, lining(k), FLAGS);
                n++;
                n += talus(x, z, floor, k, th);
            }
            if (r > rim - 2.5) n += letFluidsIn(x, z, floor, top);
        } else {
            double over = r - rim;
            int cut = (int) Math.floor(cy + over * slopeAt(th) + (rnd.nextDouble() - 0.5) * 1.4);
            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            int cutDepth = 0;
            if (over <= ext && Math.min(maxClearY, ground) - 1 > cut) {
                // 坑口外比坡面高的地：切成斜坡（不再是坑口一圈竖直的墙）
                cutDepth = Math.min(maxClearY, ground) - 1 - cut;
                n += clear(x, z, cut, top);
                n += letFluidsIn(x, z, cut, top);
                // 切面低处撒焦土碎石，和坑底接上；越往上越少，高处露出原来的地层
                double low = 0.2 * depth + 4;
                double h = cut - cy;
                p.set(x, cut, z);
                BlockState cs = level.getBlockState(p);
                if (h < low && rnd.nextDouble() < 0.6 * (1 - h / low) && cs.isSolidRender(level, p) && !unbreakable(cs, p) && !cs.hasBlockEntity()) {
                    level.setBlock(p, rnd.nextFloat() < 0.5 ? lining(0.9) : ejecta(), FLAGS);
                    n++;
                }
            }
            // 坑沿抛出物：越靠近坑口越厚；只堆在没怎么切的坑沿上，不往陡坡上贴
            double outer = rim * 1.35;
            if (r < outer && cutDepth <= 2) n += ejectaPile(x, z, (r - rim) / (outer - rim));
        }
        return n;
    }

    /** 清掉 (floor, top] 这一段。 */
    private int clear(int x, int z, int floor, int top) {
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = top; y > floor; y--) {
            p.set(x, y, z);
            BlockState s = level.getBlockState(p);
            if (s.isAir() || unbreakable(s, p)) continue;
            if (s.hasBlockEntity()) net.minecraft.world.Clearable.tryClear(level.getBlockEntity(p));   // 箱子里的东西不喷出来
            level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
            n++;
        }
        return n;
    }

    /** 坡脚碎石：外面的坡越高堆得越厚，从坑口往里 1/3 R 渐薄到没有。 */
    private int talus(int x, int z, int floor, double k, double th) {
        if (k < 0.66) return 0;
        int b = bin(th);
        double wh = wallH[b];
        if (wh < 4) return 0;
        double f = (k - 0.66) / 0.34;
        f = f * f * (3 - 2 * f);
        double thick = Math.min(0.22 * wh, 0.13 * radius) * f * (0.6 + 0.4 * (0.5 + 0.5 * wave(slopeWave, th * 3.0 + 1.7)));
        int t = (int) Math.round(thick + (rnd.nextDouble() - 0.5) * 1.5);
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int i = 1; i <= t; i++) {
            p.set(x, floor + i, z);
            if (!level.getBlockState(p).isAir()) break;
            float q = rnd.nextFloat();
            BlockState s = q < 0.45 ? wallBlock[b] : q < 0.7 ? Blocks.GRAVEL.defaultBlockState()
                    : q < 0.85 ? Blocks.COBBLESTONE.defaultBlockState() : Blocks.COARSE_DIRT.defaultBlockState();
            level.setBlock(p, s, FLAGS);
            n++;
        }
        return n;
    }

    /** 坑沿一圈抛出物，f = 0（坑口）… 1（最外圈）。 */
    private int ejectaPile(int x, int z, double f) {
        int h = (int) Math.round(rimHeight * Math.pow(1 - f, 1.6) + (rnd.nextDouble() - 0.5));
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        p.set(x, ground - 1, z);
        BlockState gs = level.getBlockState(p);
        if (!gs.getFluidState().isEmpty()) return 0;     // 落在水面上的抛出物沉下去了，不浮在水上
        int n = 0;
        if (gs.is(Blocks.GRASS_BLOCK) || gs.is(Blocks.PODZOL) || gs.is(Blocks.MYCELIUM)) {
            level.setBlock(p, rnd.nextFloat() < 0.6 ? Blocks.COARSE_DIRT.defaultBlockState() : Blocks.ROOTED_DIRT.defaultBlockState(), FLAGS);
            n++;
        }
        for (int i = 0; i < h; i++) {
            p.set(x, ground + i, z);
            if (!level.getBlockState(p).canBeReplaced()) continue;
            level.setBlock(p, ejecta(), FLAGS);
            n++;
        }
        return n;
    }

    /** 坑边的水：让它流进来。 */
    private int letFluidsIn(int x, int z, int floor, int top) {
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = floor; y <= top + 1; y++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                p.set(x + d.getStepX(), y, z + d.getStepZ());
                FluidState fl = level.getFluidState(p);
                if (!fl.isEmpty()) {
                    level.scheduleTick(p.immutable(), fl.getType(), 4);
                    n++;
                }
            }
        }
        return n;
    }

    private boolean unbreakable(BlockState s, BlockPos p) {
        return unbreakable(level, s, p);
    }

    /**
     * 挖不动的方块（基岩之类，硬度 < 0）。正在推拉的活塞（minecraft:moving_piston）硬度也是 −1，但它不是基岩：
     * 跳过它的话，等它推完会把活塞头 / 被推的方块放回原处，悬在挖空的地方（2026-11-19 空腔里飘着一排排活塞头）。
     */
    public static boolean unbreakable(net.minecraft.world.level.BlockGetter level, BlockState s, BlockPos p) {
        return s.getDestroySpeed(level, p) < 0 && !s.is(Blocks.MOVING_PISTON);
    }

    private BlockState lining(double k) {
        float f = rnd.nextFloat();
        if (k < 0.3) {
            if (f < 0.25) return Blocks.MAGMA_BLOCK.defaultBlockState();
            if (f < 0.4) return Blocks.OBSIDIAN.defaultBlockState();
            return Blocks.BLACKSTONE.defaultBlockState();
        }
        if (k < 0.8) {
            if (f < 0.45) return Blocks.BLACKSTONE.defaultBlockState();
            if (f < 0.75) return Blocks.BASALT.defaultBlockState();
            if (f < 0.85) return Blocks.MAGMA_BLOCK.defaultBlockState();
            return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        }
        if (f < 0.4) return Blocks.COARSE_DIRT.defaultBlockState();
        if (f < 0.7) return Blocks.GRAVEL.defaultBlockState();
        return Blocks.BLACKSTONE.defaultBlockState();
    }

    private BlockState ejecta() {
        float f = rnd.nextFloat();
        if (f < 0.35) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        if (f < 0.6) return Blocks.GRAVEL.defaultBlockState();
        if (f < 0.85) return Blocks.COARSE_DIRT.defaultBlockState();
        return Blocks.TUFF.defaultBlockState();
    }
}

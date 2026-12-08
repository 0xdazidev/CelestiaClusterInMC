package dev.celestianail.strike;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;

/**
 * 贯穿打击的孔：天钉从地表钻下去留下的竖井（半径 SHAFT_RADIUS，井壁稀稀拉拉一层焦黑），孔口是一圈漏斗（往上张开到约 2 倍），
 * 外面翻起一圈碎石（越靠近孔口越厚），再往外几道放射状的裂纹（地表换成砂土 / 沙砾）。
 * 从上往下处理（天钉钻下去的方向），每 tick 有写方块的上限；不触发邻居更新、不掉落物品。
 */
public final class ShaftJob {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    private static final double FUNNEL = 6.0;          // 漏斗深度
    private static final double CRACKS = 22.0;          // 裂纹外沿

    private final ServerLevel level;
    private final int cx, cz;
    private final double surface, bottom;
    private final double shaftRadius, rimRadius, crackRadius;
    private final int maxClearY;
    private final RandomSource rnd;
    private final List<int[]> work = new ArrayList<>();
    private int index;
    private long ops;

    /** surface = 地表高度（撞击点），bottom = 井底（空腔顶）。 */
    public ShaftJob(ServerLevel level, double x, double surface, double z, double bottom) {
        this(level, x, surface, z, bottom, 1.0, Integer.MAX_VALUE);
    }

    ShaftJob(ServerLevel level, double x, double surface, double z, double bottom, double widthScale, int maxClearY) {
        this.level = level;
        this.cx = (int) Math.floor(x); this.cz = (int) Math.floor(z);
        this.surface = surface; this.bottom = bottom;
        this.shaftRadius = StrikeTimeline.SHAFT_RADIUS * widthScale;
        this.rimRadius = StrikeTimeline.SHAFT_RIM_RADIUS * widthScale;
        this.crackRadius = CRACKS * widthScale;
        this.maxClearY = maxClearY;
        this.rnd = RandomSource.create(BlockPos.containing(x, surface, z).asLong() ^ 0x5AF7L);
        // 先处理地表（孔口、碎石圈、裂纹），再一层层往下
        int r = (int) Math.ceil(crackRadius);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++)
                if (dx * dx + dz * dz <= r * r) work.add(new int[]{dx, dz, Integer.MIN_VALUE});
        int top = (int) Math.floor(surface - FUNNEL), bot = (int) Math.floor(bottom);
        for (int y = top; y >= bot; y--) work.add(new int[]{0, 0, y});
    }

    public boolean done() { return index >= work.size(); }
    public long ops() { return ops; }

    public void tick(int budget) {
        int used = 0;
        while (index < work.size() && used < budget) {
            int[] w = work.get(index++);
            used += w[2] == Integer.MIN_VALUE ? surfaceColumn(w[0], w[1]) : layer(w[2]);
        }
        ops += used;
    }

    /** 孔口附近的一列：漏斗挖空、碎石圈、裂纹。 */
    private int surfaceColumn(int dx, int dz) {
        int x = cx + dx, z = cz + dz;
        double r = Math.sqrt(dx * dx + dz * dz);
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        double funnelR = shaftRadius * 2.0;
        if (r < funnelR) {
            // 漏斗：孔口半径 2 倍，往下 FUNNEL 格收到井的半径；连地面上的东西一起清掉
            double k = r / funnelR;
            double floor = surface - FUNNEL * (1 - k) / (1 - 1 / 2.0);
            int top = Math.min(maxClearY, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) + 1);
            for (int y = top; y >= (int) Math.floor(floor); y--) n += clear(p.set(x, y, z));
            return n;
        }
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (ground > maxClearY) return 0;
        if (r < rimRadius) {
            // 翻起的碎石：孔口最厚（3 格），往外变薄
            double f = (r - funnelR) / (rimRadius - funnelR);
            int h = (int) Math.round(3.0 * Math.pow(1 - f, 1.5) + (rnd.nextDouble() - 0.5));
            BlockState gs = level.getBlockState(p.set(x, ground - 1, z));
            if (!gs.getFluidState().isEmpty()) return 0;
            for (int i = 0; i < h && ground + i <= maxClearY; i++) {
                p.set(x, ground + i, z);
                if (!level.getBlockState(p).canBeReplaced()) continue;
                level.setBlock(p, ejecta(), FLAGS);
                n++;
            }
            return n;
        }
        // 放射状的裂纹：8 道，宽 1–2 格，往外变细、断断续续
        double a = Math.atan2(dz, dx);
        double best = 1e9;
        for (int i = 0; i < 8; i++) {
            double ai = i * Math.PI / 4 + 0.35 * Math.sin(i * 2.3) + 0.06 * Math.sin(r * 0.5 + i);
            double da = Math.abs(Math.atan2(Math.sin(a - ai), Math.cos(a - ai)));
            best = Math.min(best, da * r);
        }
        double width = 1.4 * (1 - (r - rimRadius) / (crackRadius - rimRadius));
        if (best > width || rnd.nextFloat() < 0.15) return 0;
        BlockState gs = level.getBlockState(p.set(x, ground - 1, z));
        if (gs.isAir() || !gs.getFluidState().isEmpty() || CraterJob.unbreakable(level, gs, p)) return 0;
        level.setBlock(p, rnd.nextFloat() < 0.55 ? Blocks.COARSE_DIRT.defaultBlockState() : Blocks.GRAVEL.defaultBlockState(), FLAGS);
        // 裂纹上的花草也没了
        BlockState above = level.getBlockState(p.set(x, ground, z));
        if (BlastFieldJob.groundPlant(above)) { level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS); n++; }
        return n + 1;
    }

    /** 竖井的一层：半径 SHAFT_RADIUS（略有起伏）内清空，井壁一圈稀稀拉拉的焦黑。 */
    private int layer(int y) {
        int n = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        double R = shaftRadius;
        int r = (int) Math.ceil(R + 1.5);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                double edge = R + 0.6 * Math.sin(Math.atan2(dz, dx) * 3 + y * 0.37) + 0.4 * Math.sin(y * 0.21 + dx);
                p.set(cx + dx, y, cz + dz);
                if (d < edge) {
                    n += clear(p);
                } else if (d < edge + 1.2 && rnd.nextFloat() < 0.45) {
                    BlockState s = level.getBlockState(p);
                    if (s.isAir() || CraterJob.unbreakable(level, s, p)) continue;
                    if (s.hasBlockEntity()) Clearable.tryClear(level.getBlockEntity(p));
                    level.setBlock(p, rnd.nextFloat() < 0.6 ? Blocks.BLACKSTONE.defaultBlockState() : Blocks.BASALT.defaultBlockState(), FLAGS);
                    n++;
                }
            }
        return n;
    }

    private int clear(BlockPos p) {
        BlockState s = level.getBlockState(p);
        if (s.isAir() || CraterJob.unbreakable(level, s, p)) return 0;
        if (s.hasBlockEntity()) Clearable.tryClear(level.getBlockEntity(p));
        level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
        return 1;
    }

    private BlockState ejecta() {
        float f = rnd.nextFloat();
        if (f < 0.4) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        if (f < 0.65) return Blocks.GRAVEL.defaultBlockState();
        if (f < 0.85) return Blocks.COBBLESTONE.defaultBlockState();
        return Blocks.COARSE_DIRT.defaultBlockState();
    }
}

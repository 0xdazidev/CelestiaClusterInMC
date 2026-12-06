package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * 一次打击打到哪一层（生电机器招来天钉，见 docs/PLAN.md「生存：大型生电机器招来天钉」）。
 * <p>
 * d = 机器重心在原地面（天然地表）以下的格数：
 * <ul>
 * <li>SURFACE：d ≤ 坑深（约 19 格），或者普通的打击 —— 照常打地表；</li>
 * <li>SHALLOW：19 < d ≤ 45 —— 浅埋爆炸，露天大坑一直挖到机器那层以下几格（现实里浅埋爆炸的坑本来就比地表爆炸大）；</li>
 * <li>DEEP：d > 45 —— 天钉贯穿下去，在机器那层炸出空腔，最后停在空腔里（在地下悬浮，不带灾变）；</li>
 * <li>SKY：机器重心比下面的天然地面高出 24 格以上（刷怪塔平台）—— 天钉竖直穿过机器，再在下面的地面成坑。</li>
 * </ul>
 * target 永远是地表的撞击点（下落画面、倒数都对着它）；其余是这一种打法要用的高度。
 * power = 动能打击的能量倍数（设置"动能打击威力"，见 StrikePower），坑的大小已经按它换算好了。
 */
public record StrikePlan(Mode mode, Vec3 target, double machineY, double caveY, double pitRadius, double pitDepth,
                         double skyLo, double skyHi, double power) {

    public enum Mode { SURFACE, SHALLOW, DEEP, SKY }

    private static volatile StrikePlan last;

    /** 最近一次按机器选的打法（测试机位用）。 */
    public static StrikePlan last() {
        return last;
    }

    /** 普通的打击（引导器 / 指令）：打地表，威力按服务器的设置。 */
    public static StrikePlan surface(Vec3 target) {
        return surface(target, StrikePower.configured());
    }

    public static StrikePlan surface(Vec3 target, StrikePower pw) {
        return new StrikePlan(Mode.SURFACE, target, target.y, Double.NaN, pw.craterRadius(), pw.craterDepth(), 0, 0, pw.p());
    }

    public StrikePower strikePower() {
        return StrikePower.of(power);
    }

    /** 换一个坑的大小（严打崩服机器的坑放大）。 */
    public StrikePlan withPit(double radius, double depth) {
        return new StrikePlan(mode, target, machineY, caveY, radius, depth, skyLo, skyHi, power);
    }

    /**
     * 缓降打击钻到地下时，天钉停在哪个空腔里（空腔中心的高度）：深埋的机器就是贯穿打击的那个空腔；
     * 浅埋的机器（离地表不到 45 格，空腔放不进去）把空腔往下挪到岩顶刚好 CAVE_ROOF 厚的地方，空腔的上半截正好包住机器那一层。
     * 离基岩太近放不下空腔返回 NaN。
     */
    public double burrowCaveY(int minBuildHeight) {
        if (mode == Mode.DEEP) return caveY;
        if (mode != Mode.SHALLOW) return Double.NaN;
        double caveHi = target.y - StrikeTimeline.CAVE_ROOF - StrikeTimeline.CAVE_RY;
        double caveLo = minBuildHeight + 5 + StrikeTimeline.CAVE_RY;
        return caveHi >= caveLo ? caveHi : Double.NaN;
    }

    /** 贯穿打击：从地表钻到爆心要多深。 */
    public double burstDepth() {
        return mode == Mode.DEEP ? target.y - caveY : 0;
    }

    /**
     * 按机器的重心（和它占的高度范围 yLo..yHi）选打法。
     * 原地面 = 重心那一列最上面的"天然地表"：从高度图往下找，跳过玩家的建筑、平台、树，找到天然的土石（下面还连着实心方块）。
     */
    public static StrikePlan forMachine(ServerLevel level, Vec3 centroid, double yLo, double yHi) {
        int x = (int) Math.floor(centroid.x), z = (int) Math.floor(centroid.z);
        level.getChunk(x >> 4, z >> 4);
        int ground = naturalGround(level, x, z);
        double surf = ground + 1;                                  // 地表（站人的那一格的底面）
        Vec3 target = new Vec3(x + 0.5, surf, z + 0.5);
        double rel = centroid.y - surf;
        double d = -rel;
        int minY = level.getMinBuildHeight();
        StrikePower pw = StrikePower.configured();
        double cr = pw.craterRadius(), cd = pw.craterDepth(), pp = pw.p();
        StrikePlan p;
        if (rel > StrikeTimeline.SKY_MIN) {
            p = new StrikePlan(Mode.SKY, target, centroid.y, Double.NaN, cr, cd, Math.max(surf + 4, yLo - 3), yHi + 3, pp);
        } else if (d <= Math.max(StrikeTimeline.SHALLOW_MIN, cd)) {
            p = new StrikePlan(Mode.SURFACE, target, centroid.y, Double.NaN, cr, cd, 0, 0, pp);
        } else {
            double caveHi = surf - StrikeTimeline.CAVE_ROOF - StrikeTimeline.CAVE_RY;            // 岩顶至少 CAVE_ROOF 厚
            double caveLo = minY + 5 + StrikeTimeline.CAVE_RY;                                   // 空腔底在基岩以上
            if (d > StrikeTimeline.DEEP_MIN && caveHi >= caveLo) {
                double cy = Math.max(caveLo, Math.min(centroid.y, caveHi));
                p = new StrikePlan(Mode.DEEP, target, centroid.y, cy, cr, cd, 0, 0, pp);
            } else {
                // 浅埋爆炸：坑挖到机器那层以下 6 格；越深坑口越大（最多 1.3 倍）；不挖穿基岩
                double depth = Math.min(d + 6, surf - minY - 6);
                double k = Math.min(1, (d - StrikeTimeline.SHALLOW_MIN) / (StrikeTimeline.DEEP_MIN - StrikeTimeline.SHALLOW_MIN));
                p = new StrikePlan(Mode.SHALLOW, target, centroid.y, Double.NaN, cr * (1 + 0.3 * k), Math.max(depth, cd), 0, 0, pp);
            }
        }
        CelestiaNailMod.LOG.info("Strike plan for machine at {} (y {}..{}): natural ground {}, {} {}", fmt(centroid), Math.round(yLo), Math.round(yHi),
                ground, p.mode, p.describe());
        last = p;
        return p;
    }

    public String describe() {
        return switch (mode) {
            case SURFACE -> "surface crater r=" + Math.round(pitRadius) + " d=" + Math.round(pitDepth) + (power != 1 ? " (power " + Math.round(power * 100) + "%)" : "");
            case SHALLOW -> "shallow-buried crater r=" + Math.round(pitRadius) + " d=" + Math.round(pitDepth);
            case DEEP -> "penetrate " + Math.round(burstDepth()) + " blocks, cavity centre y=" + Math.round(caveY);
            case SKY -> "pass through y " + Math.round(skyLo) + ".." + Math.round(skyHi);
        };
    }

    private static String fmt(Vec3 v) {
        return Math.round(v.x) + " " + Math.round(v.y) + " " + Math.round(v.z);
    }

    /** 这一列最上面的天然地表方块的高度（找不到就用高度图）。 */
    public static int naturalGround(ServerLevel level, int x, int z) {
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        int min = level.getMinBuildHeight();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = top; y > min + 4 && y > top - 400; y--) {
            BlockState s = level.getBlockState(p.set(x, y, z));
            if (!natural(s)) continue;
            // 下面还连着 3 格实心的才算地面（悬空的一两层泥土平台不算）
            boolean solid = true;
            for (int k = 1; k <= 3 && solid; k++) {
                BlockState b = level.getBlockState(p.set(x, y - k, z));
                solid = !b.isAir() && (b.getFluidState().isEmpty() || natural(b));
            }
            if (solid) return y;
        }
        return top;
    }

    static boolean natural(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SAND) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE)
                || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW) || s.is(Blocks.ICE) || s.is(Blocks.PACKED_ICE) || s.is(Blocks.BLUE_ICE)
                || s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(Blocks.CALCITE) || s.is(Blocks.DRIPSTONE_BLOCK) || s.is(Blocks.MOSS_BLOCK) || s.is(Blocks.MUD)
                || s.is(Blocks.SMOOTH_BASALT) || s.is(Blocks.AMETHYST_BLOCK) || s.is(dev.celestianail.CelestiaNailMod.SANCTIFIED_SAND.get())
                || s.is(dev.celestianail.CelestiaNailMod.SANCTIFIED_STONE.get()) || s.is(dev.celestianail.CelestiaNailMod.SANCTIFIED_SALT.get());
    }
}

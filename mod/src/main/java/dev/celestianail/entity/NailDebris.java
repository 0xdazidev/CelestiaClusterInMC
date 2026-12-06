package dev.celestianail.entity;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.strike.CraterJob;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 升空时碎片环外圈的方块从哪里拔（服务器）。
 * <p>
 * 坑底 / 地面：在天钉周围按面积均匀撒点（坑大的时候也只在 40 格内，不然 1000% 威力的坑半径 90 格，几百团摊开来稀稀拉拉，
 * 看不出"被吸起来"——2026-11-23 第一版自测），取那一列最上面露出来的方块；另有一成五从坑中间往坑壁平着打射线，拔坑壁上的。
 * 地下空腔：从空腔中心往四周打射线，碰到的第一块露在外面的实心方块。
 * 起点再往旁边、往里随机连上 0–3 块，成一团 1–4 格的（凋灵风暴拔地时也是一块块、一小团一小团的）。天钉正下方 4.5 格内不拔（尖端还插着）。
 * 只拔完整的实心方块（不拔带方块实体的、基岩这类挖不动的、液体、树叶、半砖）。
 */
public final class NailDebris {
    private NailDebris() { }

    /** 挑好要拔的方块，编码成 palette 字段（NailRing.encode）；挑不出来返回 null。 */
    public static String collect(ServerLevel level, CelestiaNailEntity nail) {
        NailRing.Site site = nail.site();
        if (site.descended()) return null;
        RandomSource rnd = RandomSource.create(nail.getUUID().getMostSignificantBits() ^ 0x5EEDL);
        double nx = nail.getX(), nz = nail.getZ(), gy = nail.getGroundY();
        if (Double.isNaN(gy)) gy = nail.getY();
        int bx = Mth.floor(nx), by = Mth.floor(gy), bz = Mth.floor(nz);
        Vec3 c;
        double maxLen, elevLo, elevHi, area;
        int want;
        if (site.cave()) {
            c = new Vec3(nx, nail.caveY(), nz);
            maxLen = StrikeTimeline.CAVE_RX * 1.4;
            elevLo = -80; elevHi = 30;
            area = 0;
            want = NailRing.DEBRIS_CAVE;
        } else if (site.crater()) {
            c = new Vec3(nx, gy - 0.35 * site.pitDepth(), nz);
            maxLen = site.pitRadius() * 1.6;
            elevLo = -22; elevHi = 8;
            area = Math.min(0.78 * site.pitRadius(), 40);
            want = NailRing.DEBRIS_CRATER;
        } else {
            c = new Vec3(nx, nail.getY() + 4, nz);
            maxLen = 40;
            elevLo = -80; elevHi = -12;
            area = 24;
            want = NailRing.DEBRIS_FLAT;
        }
        Set<Long> used = new HashSet<>();
        List<NailRing.Piece> pieces = new ArrayList<>();
        int length = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int tries = 0; tries < want * 12 && pieces.size() < want && length < 28000; tries++) {
            double az = rnd.nextDouble() * Math.PI * 2;
            BlockPos hit = null;
            if (area > 0 && rnd.nextFloat() < 0.85) {
                // 按面积均匀撒点，取那一列最上面露出来的方块
                double rr = Math.sqrt(rnd.nextDouble()) * area;
                int x = Mth.floor(nx + Math.cos(az) * rr), z = Mth.floor(nz + Math.sin(az) * rr);
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                p.set(x, top, z);
                BlockState s = level.getBlockState(p);
                if (usable(level, s, p)) hit = p.immutable();
                if (hit == null || used.contains(hit.asLong())) continue;
                if (Math.hypot(hit.getX() + 0.5 - nx, hit.getZ() + 0.5 - nz) < 4.5) continue;
            }
            double el = Math.toRadians(elevLo + rnd.nextDouble() * (elevHi - elevLo));
            double dx = Math.cos(el) * Math.cos(az), dy = Math.sin(el), dz = Math.cos(el) * Math.sin(az);
            for (double d = 1; hit == null && d <= maxLen; d += 0.5) {
                p.set(Mth.floor(c.x + dx * d), Mth.floor(c.y + dy * d), Mth.floor(c.z + dz * d));
                if (!level.isLoaded(p)) break;
                BlockState s = level.getBlockState(p);
                if (!s.getFluidState().isEmpty()) break;                  // 不拔水下的
                if (s.isAir() || s.canBeReplaced()) continue;             // 空气、草、光源方块：穿过去
                if (usable(level, s, p)) hit = p.immutable();
                break;
            }
            if (hit == null || used.contains(hit.asLong())) continue;
            if (Math.hypot(hit.getX() + 0.5 - nx, hit.getZ() + 0.5 - nz) < 4.5) continue;
            List<BlockPos> cells = new ArrayList<>();
            cells.add(hit);
            used.add(hit.asLong());
            int size = 1 + (rnd.nextFloat() < 0.45 ? 1 : 0) + (rnd.nextFloat() < 0.25 ? 1 : 0) + (rnd.nextFloat() < 0.1 ? 1 : 0);
            for (int a = 0; a < 10 && cells.size() < size; a++) {
                BlockPos from = cells.get(rnd.nextInt(cells.size()));
                BlockPos q = from.relative(Direction.getRandom(rnd));
                if (used.contains(q.asLong()) || !level.isLoaded(q)) continue;
                BlockState s = level.getBlockState(q);
                if (!usable(level, s, q) || Math.hypot(q.getX() + 0.5 - nx, q.getZ() + 0.5 - nz) < 4.5) continue;
                cells.add(q);
                used.add(q.asLong());
            }
            List<int[]> rel = new ArrayList<>();
            List<BlockState> states = new ArrayList<>();
            for (BlockPos q : cells) {
                rel.add(new int[]{q.getX() - bx, q.getY() - by, q.getZ() - bz});
                states.add(level.getBlockState(q));
            }
            pieces.add(new NailRing.Piece(rel, states));
            length += cells.size() * 16;
        }
        if (pieces.isEmpty()) return null;
        String s = NailRing.encode(pieces);
        CelestiaNailMod.LOG.info("Nail {} rise: {} debris pieces ({} blocks) picked from the {}", nail.getUUID(), pieces.size(),
                pieces.stream().mapToInt(x -> x.cells().size()).sum(), site.cave() ? "cave" : site.crater() ? "crater" : "ground");
        return s;
    }

    private static boolean usable(ServerLevel level, BlockState s, BlockPos p) {
        return s.isSolidRender(level, p) && !s.hasBlockEntity() && !CraterJob.unbreakable(level, s, p) && s.getFluidState().isEmpty()
                && !s.is(Blocks.LIGHT);
    }

    /**
     * 离地时刻在 (fromT, toT] 之间的方块团：把世界里的那几格挖掉（还是原来那块才挖：中间被玩家换掉的不动），掉落物不掉。
     * 通知邻居（上面的沙子砂砾会掉下来、旁边的水会流进来），坑底留下被拔走的坑洼。
     */
    public static void removeDue(ServerLevel level, CelestiaNailEntity nail, List<NailRing.Slot> slots, double fromT, double toT) {
        double nx = nail.getX(), nz = nail.getZ(), gy = nail.getGroundY();
        int n = 0;
        for (NailRing.Slot s : slots) {
            if (s.nailFragment || !s.torn || s.liftAt <= fromT || s.liftAt > toT) continue;
            for (int k = 0; k < s.blocks.length; k++) {
                BlockPos q = s.blockPos(nx, gy, nz, k);
                if (!level.isLoaded(q)) continue;
                BlockState cur = level.getBlockState(q);
                if (!cur.is(s.blocks[k].getBlock())) continue;
                level.setBlock(q, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                n++;
            }
        }
        if (n > 0 && toT - fromT > 2) CelestiaNailMod.LOG.info("Nail {} debris: removed {} blocks at once ({}..{} s)", nail.getUUID(), n,
                String.format("%.1f", fromT), String.format("%.1f", toT));
    }
}

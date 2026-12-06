package dev.celestianail.sanct;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把环境的圣土化（SanctifiedWorld 的程度）落实到方块上：以区块为单位，玩家附近已加载、又在荒漠化前沿以内的区块，
 * 每 30 秒左右处理一遍（每 tick 最多几个区块、几千次方块改动）。
 * <p>
 * 每一列的目标状态只由 (x, z, 时间) 决定，处理是幂等的（同样的程度处理几遍结果一样，程度变高才会继续变），
 * 部分转化（"这一阶段有多少比例的草方块变成泥土"）用每一列固定的哈希值判定，所以不需要存"处理到哪了"：
 * 区块卸载再加载、服务器重启、快进时间，下一遍处理自然会补到当前该有的样子。
 * 换方块不触发邻居更新（沙子不塌、水不流进来），只同步给客户端。
 * <ol>
 *   <li>枯萎（0.4→1.4）：花草枯死（贴地的有些变成枯灌木，其余消失），藤蔓消失；草方块一部分露出泥土；</li>
 *   <li>干旱（1.2→2.4）：树叶掉光、积雪化掉；草方块都变成砂土；水面开始下降（每遍最多降 6 格），干掉的湖底、河床铺一层盐壳；</li>
 *   <li>沙漠化（2.6→3.5）：树干变成白骨木（保留树形）；表层三格的土、砾石、黏土变成沙子；水整列清光（干旱以后流进来的流动水也随时清掉）；</li>
 *   <li>白色荒漠（3.7→4）：松软地面变圣土沙、岩石变圣土石；枯灌木、仙人掌没了。</li>
 * </ol>
 * 玩家建的东西（木板、石砖……）不会被改：只改天然的土、沙、石头、植物和水。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class SanctifiedTerrain {
    private SanctifiedTerrain() { }

    private static final int SCAN_EVERY = 40, SCAN_RADIUS = 10;
    /** 同一个区块隔多久再处理一遍（自动测试时缩短，好在几十秒里看到水一层层退下去）。 */
    private static final long REPROCESS = !System.getProperty("celestianail.autotest", "false").equals("false") ? 100 : 600;
    private static final int CHUNK_BUDGET = 3, CHANGE_BUDGET = 5000;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private static final class State {
        final ArrayDeque<Long> queue = new ArrayDeque<>();
        final Set<Long> queued = new HashSet<>();
        final Map<Long, Long> done = new HashMap<>();
    }

    private static final Map<ResourceKey<Level>, State> STATES = new HashMap<>();
    private static final List<int[]> SPIRAL = new ArrayList<>();
    static {
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++)
            for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++)
                if (dx * dx + dz * dz <= SCAN_RADIUS * SCAN_RADIUS + 1) SPIRAL.add(new int[]{dx, dz});
        SPIRAL.sort((a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
    }

    /** 快进时间之后：所有区块都马上重新处理一遍。 */
    public static void invalidate(ServerLevel level) {
        State st = STATES.get(level.dimension());
        if (st != null) st.done.clear();
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        List<SanctifiedServer.Nail> nails = null;
        State st = STATES.get(level.dimension());
        if (now % SCAN_EVERY == 0) {
            nails = activeNails(level);
            if (nails.isEmpty()) { STATES.remove(level.dimension()); return; }
            if (st == null) { st = new State(); STATES.put(level.dimension(), st); }
            for (ServerPlayer p : level.players()) {
                int pcx = p.chunkPosition().x, pcz = p.chunkPosition().z;
                for (int[] o : SPIRAL) {
                    int cx = pcx + o[0], cz = pcz + o[1];
                    long key = ChunkPos.asLong(cx, cz);
                    if (st.queued.contains(key)) continue;
                    Long last = st.done.get(key);
                    if (last != null && now - last < REPROCESS) continue;
                    if (!inRange(nails, cx, cz)) continue;
                    if (level.getChunkSource().getChunkNow(cx, cz) == null) continue;
                    st.queue.add(key);
                    st.queued.add(key);
                }
            }
        }
        if (st == null || st.queue.isEmpty()) return;
        if (nails == null) nails = activeNails(level);
        if (nails.isEmpty()) return;
        int chunks = 0, changes = 0;
        while (!st.queue.isEmpty() && chunks < CHUNK_BUDGET && changes < CHANGE_BUDGET) {
            long key = st.queue.poll();
            st.queued.remove(key);
            LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
            if (chunk == null) continue;
            changes += processChunk(level, chunk, nails);
            st.done.put(key, now);
            chunks++;
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        State st = STATES.get(level.dimension());
        if (st != null) st.done.remove(event.getChunk().getPos().toLong());
    }

    private static List<SanctifiedServer.Nail> activeNails(ServerLevel level) {
        List<SanctifiedServer.Nail> out = new ArrayList<>();
        for (SanctifiedServer.Nail n : SanctifiedServer.nails(level)) if (n.envFront() > 0) out.add(n);
        return out;
    }

    private static boolean inRange(List<SanctifiedServer.Nail> nails, int cx, int cz) {
        double x = (cx << 4) + 8, z = (cz << 4) + 8;
        for (SanctifiedServer.Nail n : nails) if (Math.hypot(x - n.x(), z - n.z()) <= n.envFront() + 12) return true;
        return false;
    }

    // ---- 一个区块 ----

    static int processChunk(ServerLevel level, LevelChunk chunk, List<SanctifiedServer.Nail> nails) {
        ChunkPos cp = chunk.getPos();
        int changes = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = cp.getMinBlockX() + lx, z = cp.getMinBlockZ() + lz;
                double v = 0;
                long seed = 0;
                for (SanctifiedServer.Nail n : nails) {
                    double d = Math.hypot(x + 0.5 - n.x(), z + 0.5 - n.z());
                    if (d > n.envFront()) continue;
                    double s = n.stage(x, z, d);
                    if (s > v) { v = s; seed = n.seed(); }
                }
                if (v < 0.4) continue;
                changes += column(level, chunk, pos, x, z, v, seed);
            }
        }
        return changes;
    }

    /** 往下最多扫多少格（深水也要扫到底，白色荒漠里整列清光）。 */
    private static final int MAX_SCAN = 96;

    /** 一列：从最上面的方块往下扫，分出植物 / 树叶 / 树干 / 积雪冰 / 水，找到地面，再按程度改。返回改了多少个方块。 */
    private static int column(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, double v, long seed) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        int minY = level.getMinBuildHeight();
        if (top < minY) return 0;
        int[] plants = new int[MAX_SCAN], leaves = new int[MAX_SCAN], logs = new int[MAX_SCAN], covers = new int[MAX_SCAN];
        int np = 0, nl = 0, ng = 0, nc = 0;
        int waterTop = Integer.MIN_VALUE, waterBottom = Integer.MIN_VALUE, ground = Integer.MIN_VALUE;
        for (int y = top, i = 0; y >= minY && i < MAX_SCAN; y--, i++) {
            BlockState s = chunk.getBlockState(pos.set(x, y, z));
            if (s.isAir() || (s.is(Blocks.LIGHT) && s.getFluidState().isEmpty())) continue;   // 天钉放的隐形光源方块当空气
            if (s.getFluidState().is(FluidTags.WATER)) {
                if (waterTop == Integer.MIN_VALUE) waterTop = y;
                waterBottom = y;
                continue;
            }
            if (s.is(BlockTags.LEAVES)) { leaves[nl++] = y; continue; }
            if (s.is(BlockTags.LOGS)) { logs[ng++] = y; continue; }
            if (isPlant(s)) { plants[np++] = y; continue; }
            if (isCover(s)) { covers[nc++] = y; continue; }
            if (s.getFluidState().is(FluidTags.LAVA)) return 0;
            // 压在水面上的碎块（比如坑边一两层抛出物）：下面 4 格内还有水就不当地面，接着往下扫，下面的水也要能干掉
            if (waterBelow(chunk, pos, x, y, z, minY)) continue;
            ground = y;
            break;
        }
        double h1 = SanctifiedZones.hash01(seed ^ 0x11L, x, z), h2 = SanctifiedZones.hash01(seed ^ 0x22L, x, z), h3 = SanctifiedZones.hash01(seed ^ 0x33L, x, z);
        int changes = 0;

        // 1. 植物枯萎：贴地的一部分变成枯灌木（白色荒漠里连枯灌木也没了），其余消失；高的植物两半一起拿掉
        if (h1 < clamp((v - 0.4) / 1.0)) {
            for (int k = 0; k < np; k++) {
                int y = plants[k];
                BlockState s = chunk.getBlockState(pos.set(x, y, z));
                if (!isPlant(s)) continue;
                if (s.is(Blocks.DEAD_BUSH)) {
                    if (v >= 3.7 && h2 < (v - 3.7) / 0.3) changes += set(level, pos, Blocks.AIR.defaultBlockState());
                    continue;
                }
                if (s.getBlock() instanceof DoublePlantBlock) {
                    changes += set(level, pos, Blocks.AIR.defaultBlockState());
                    BlockPos other = s.getValue(DoublePlantBlock.HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER ? pos.above() : pos.below();
                    if (level.getBlockState(other).is(s.getBlock())) changes += set(level, other, Blocks.AIR.defaultBlockState());
                    continue;
                }
                boolean onGround = ground != Integer.MIN_VALUE && y == ground + 1;
                BlockState repl = onGround && h2 < 0.28 && v < 3.7 && deadBushCanSit(chunk.getBlockState(new BlockPos(x, ground, z)))
                        ? Blocks.DEAD_BUSH.defaultBlockState() : Blocks.AIR.defaultBlockState();
                changes += set(level, pos.set(x, y, z), repl);
            }
        }
        // 2. 树叶掉光（干旱）
        if (h3 < clamp((v - 1.2) / 1.2)) for (int k = 0; k < nl; k++) changes += set(level, pos.set(x, leaves[k], z), Blocks.AIR.defaultBlockState());
        // 3. 白骨树：树叶掉光以后，树干变成白色石质的"白骨木"，保留原来的树形和朝向（沙漠化起，之后一直留着）
        if (v >= 2.6 && h3 < clamp((v - 2.6) / 0.6)) {
            for (int k = 0; k < ng; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, logs[k], z));
                BlockState bone = CelestiaNailMod.SANCTIFIED_LOG.get().defaultBlockState();
                if (s.hasProperty(BlockStateProperties.AXIS)) bone = bone.setValue(BlockStateProperties.AXIS, s.getValue(BlockStateProperties.AXIS));
                changes += set(level, pos, bone);
            }
        }
        // 4. 积雪化掉、冰没了（暴风雪灾变正在积雪的地方不化：圣土化不影响那里的极端天气）
        if (v >= 1.8 && !dev.celestianail.disaster.DisasterTerrain.snowing(level.dimension(), x, z)) {
            for (int k = 0; k < nc; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, covers[k], z));
                boolean ice = s.is(BlockTags.ICE);
                if (!ice || v >= 2.5) changes += set(level, pos, Blocks.AIR.defaultBlockState());
            }
        }
        boolean hadWater = waterTop != Integer.MIN_VALUE;
        // 5. 水退下去：程度越高，能干涸的水越深（干旱时只有 ≤ 2 格的浅水，沙漠化以后越来越深，白色荒漠里全部干涸）；
        //    够得着的水每一遍最多降 6 格，所以浅的岸边先露出来，深处慢慢跟着退
        boolean wet = waterTop != Integer.MIN_VALUE;
        if (wet && v >= 1.6) {
            int depth = waterTop - waterBottom + 1;
            double reach = v < 2.4 ? 2 : 2 + (v - 2.4) * 25;
            // 沙漠化（≥ 3）以后：这一列的水整列清光，不再一层层退（周围彻底干涸）
            int drop = v >= 3.0 ? depth : depth <= reach ? Math.min(depth, 6) : 0;
            for (int k = 0; k < drop; k++) {
                int y = waterTop - k;
                BlockState s = chunk.getBlockState(pos.set(x, y, z));
                if (s.hasProperty(BlockStateProperties.WATERLOGGED) && !isAquaticPlant(s)) changes += set(level, pos, s.setValue(BlockStateProperties.WATERLOGGED, false));
                else changes += set(level, pos, Blocks.AIR.defaultBlockState());
            }
            // 干旱以后，从外面流进来的流动水（不是水源）也清掉，免得干掉的湖又被河水灌满
            if (v >= 2.4 && drop < depth) {
                for (int y = waterTop - drop; y >= waterBottom; y--) {
                    BlockState s = chunk.getBlockState(pos.set(x, y, z));
                    if (s.getBlock() == Blocks.WATER && !s.getFluidState().isSource()) changes += set(level, pos, Blocks.AIR.defaultBlockState());
                }
            }
            wet = drop < depth;
        }
        // 5b. 沙漠化以后，这一列往下 MAX_SCAN 格内藏在碎石、岩缝底下的水也清掉（不然它们会从缝里流出来，把干掉的地方又灌上）
        if (v >= 3.0) {
            for (int y = top, i = 0; y >= minY && i < MAX_SCAN; y--, i++) {
                BlockState s = chunk.getBlockState(pos.set(x, y, z));
                if (!s.getFluidState().is(FluidTags.WATER)) continue;
                if (s.hasProperty(BlockStateProperties.WATERLOGGED) && !isAquaticPlant(s)) changes += set(level, pos, s.setValue(BlockStateProperties.WATERLOGGED, false));
                else changes += set(level, pos, Blocks.AIR.defaultBlockState());
            }
            wet = false;
        }
        // 6b. 刚干涸的湖底、河床：铺一层带龟裂纹的盐壳（之后不再变沙，干掉的湖是一片白色平地，不是一个坑）
        if (hadWater && !wet && ground != Integer.MIN_VALUE) {
            BlockState s = chunk.getBlockState(pos.set(x, ground, z));
            if (isSoft(s) || isStone(s) || s.is(CelestiaNailMod.SANCTIFIED_SAND.get())) changes += set(level, pos, CelestiaNailMod.SANCTIFIED_SALT.get().defaultBlockState());
            return changes;
        }
        // 6c. 地面（水干了才轮到）：白色荒漠 > 沙漠 > 砂土 > 泥土，程度高的覆盖程度低的
        if (!wet && ground != Integer.MIN_VALUE) {
            if (v >= 3.7 && h1 < clamp((v - 3.7) / 0.3) + 1e-6) {
                // 松软的地面变圣土沙，岩石变圣土石（三格深）
                BlockState white = CelestiaNailMod.SANCTIFIED_SAND.get().defaultBlockState(), stone = CelestiaNailMod.SANCTIFIED_STONE.get().defaultBlockState();
                for (int k = 0; k < 3; k++) {
                    BlockState s = chunk.getBlockState(pos.set(x, ground - k, z));
                    if (s.is(CelestiaNailMod.SANCTIFIED_SAND.get()) || s.is(CelestiaNailMod.SANCTIFIED_STONE.get())) continue;
                    if (isSoft(s)) changes += set(level, pos, white);
                    else if (isStone(s)) changes += set(level, pos, stone);
                    else break;
                }
            } else if (v >= 2.9 && h1 < clamp((v - 2.9) / 0.6)) {
                for (int k = 0; k < 3; k++) {
                    BlockState s = chunk.getBlockState(pos.set(x, ground - k, z));
                    if (s.is(BlockTags.SAND)) continue;
                    if (isSoil(s)) changes += set(level, pos, Blocks.SAND.defaultBlockState());
                    else break;
                }
            } else {
                BlockState s = chunk.getBlockState(pos.set(x, ground, z));
                if (v >= 1.9 && h2 < clamp((v - 1.9) / 0.5)) {
                    if (isLivingSoil(s) || s.is(Blocks.DIRT)) changes += set(level, pos, Blocks.COARSE_DIRT.defaultBlockState());
                } else if (v >= 0.7 && h1 < clamp((v - 0.7) / 1.0)) {
                    if (isLivingSoil(s)) changes += set(level, pos, Blocks.DIRT.defaultBlockState());
                }
            }
        }
        return changes;
    }

    private static boolean waterBelow(LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int y, int z, int minY) {
        for (int k = 1; k <= 4 && y - k >= minY; k++)
            if (chunk.getBlockState(pos.set(x, y - k, z)).getFluidState().is(FluidTags.WATER)) return true;
        return false;
    }

    private static int set(ServerLevel level, BlockPos pos, BlockState state) {
        if (level.getBlockState(pos) == state) return 0;
        level.setBlock(pos, state, FLAGS);
        return 1;
    }

    private static double clamp(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }

    private static boolean isPlant(BlockState s) {
        Block b = s.getBlock();
        return b instanceof BushBlock || b instanceof VineBlock || b instanceof SugarCaneBlock || b instanceof CactusBlock
                || b instanceof BambooStalkBlock || b instanceof BambooSaplingBlock
                || s.is(BlockTags.FLOWERS) || s.is(BlockTags.REPLACEABLE_BY_TREES) || s.is(Blocks.MOSS_CARPET)
                || s.is(Blocks.GLOW_LICHEN) || s.is(Blocks.HANGING_ROOTS) || s.is(Blocks.COCOA);
    }

    private static boolean isAquaticPlant(BlockState s) {
        return s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS) || s.is(Blocks.KELP) || s.is(Blocks.KELP_PLANT) || s.is(Blocks.SEA_PICKLE);
    }

    private static boolean isCover(BlockState s) {
        return s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW) || s.is(BlockTags.ICE);
    }

    /** 还活着的土（会先露出泥土的那些）。 */
    private static boolean isLivingSoil(BlockState s) {
        return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM) || s.is(Blocks.MOSS_BLOCK)
                || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT_PATH);
    }

    /** 会变成沙子的土。 */
    private static boolean isSoil(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY)
                || s.is(Blocks.MUD) || s.is(Blocks.PACKED_MUD);
    }

    /** 白色荒漠里会变成圣土沙的松软地面（三格深）。 */
    private static boolean isSoft(BlockState s) {
        return isSoil(s) || s.is(BlockTags.SAND) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE) || s.is(BlockTags.TERRACOTTA);
    }

    /** 白色荒漠里表面一格会变成圣土沙的天然岩石（包括撞击坑里烧焦的黑石、玄武岩、岩浆块）。 */
    private static boolean isStone(BlockState s) {
        return s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(Blocks.COBBLESTONE) || s.is(Blocks.COBBLED_DEEPSLATE) || s.is(Blocks.CALCITE)
                || s.is(Blocks.BLACKSTONE) || s.is(Blocks.BASALT) || s.is(Blocks.SMOOTH_BASALT) || s.is(Blocks.MAGMA_BLOCK)
                || s.is(Blocks.DRIPSTONE_BLOCK) || s.is(Blocks.MOSSY_COBBLESTONE);
    }

    private static boolean deadBushCanSit(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.TERRACOTTA);
    }
}

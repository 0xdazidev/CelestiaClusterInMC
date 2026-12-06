package dev.celestianail.disaster;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.sanct.SanctifiedZones;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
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
 * 灾变对地表的改造（和 SanctifiedTerrain 一样的做法：玩家附近已加载的区块每 30 秒左右处理一遍，每一列的目标状态只由
 * (x, z, 时间) 决定、处理是幂等的，所以不存进度；换方块不触发邻居更新）。进度 P 见 Disaster.Zone.progress，单位约等于"天钉正下方过了几个游戏日"。
 * <p>
 * <b>沙漠化</b>（龙卷风 + 沙尘暴）——变成普通的沙漠，用原版的沙子，不是圣土沙：
 * <ol>
 *   <li>P 0.03→0.4：花草枯死（贴地的有些变枯灌木，其余没了）；0.15→0.65 草方块露出泥土，0.5→1.1 变成砂土；</li>
 *   <li>P 0.25→1.15：树叶一片片掉光（树干留着，是枯树）；0.4 起积雪化掉、冰化成水；</li>
 *   <li>P 1.0→2.2：表层四格的土、砾石、黏土变成沙子（水底也是）；</li>
 *   <li>P 2.2 以上：沙地上零星长出枯灌木和仙人掌。</li>
 * </ol>
 * 水不动（沙漠里也有河和绿洲）。
 * <p>
 * <b>积雪</b>（暴风雪）：
 * <ol>
 *   <li>一开始地面落一层薄雪，草方块变成覆雪的；花草被雪埋掉；</li>
 *   <li>雪越积越厚：基础厚度 = 24 层（3 格）× (P/3)^0.75 × 这一列的"雪堆"噪声（0.45–1，平滑变化，所以是起伏的雪堆而不是一刀切的平面）。
 *       整格的部分用雪块（能站人），零头用雪层；少数几处（约 7%，成片的小窝）最上面一格是细雪，会陷进去；</li>
 *   <li>雪顺着地形重新分布（像真的雪一样先填低处、风把凸起处刮薄）：基础厚度再加上"周围 5×5 的地面比这一格平均高多少"×8 层
 *       （每格先截到 ±2 格），所以坑和沟被填平、单独凸起的石头只剩薄薄一层，雪面比地面平滑得多，不会一格格冒出雪柱；
 *       背风一侧（风向和客户端的雪花一致）、高出来的地形后面 1–3 格多积一些，拖出一条雪尾巴。洼地里最深 4 格，雪面不超过周围地面 3 格；</li>
 *   <li>冻住的湖面：冰上积雪被风刮成顺风的长条——够厚的地方冰面换成雪块（和冰面齐平，下面还是水），再厚的在上面接着堆雪层，其余露着冰；</li>
 *   <li>P 0.4→2.4：树叶一片片掉光，没掉的树叶和光秃的树干顶上顶着一层雪；P 0.35 起水面结冰；</li>
 *   <li>火把、营火这些热源旁边（方块光 > 11）不积雪，和原版一样。</li>
 * </ol>
 * 只在实心方块的顶面上堆（半砖、栅栏、箱子这些上面不堆），屋顶上会积雪、屋里不会（原木屋顶 = 下面是空气的原木，也算屋顶；
 * 玩家放的树叶（persistent）算方块，不会掉光）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class DisasterTerrain {
    private DisasterTerrain() { }

    private static final int SCAN_EVERY = 40, SCAN_RADIUS = 10;
    private static final long REPROCESS = !System.getProperty("celestianail.autotest", "false").equals("false") ? 100 : 600;
    private static final int CHUNK_BUDGET = 3, CHANGE_BUDGET = 5000;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    private static final int MAX_SCAN = 96;
    /** 积雪最深多少层（8 层 = 1 格）。 */
    public static final int MAX_LAYERS = 24;
    /** 洼地里填雪最多多少层。 */
    private static final int MAX_FILL = 32;
    /** 积雪看周围地形用的地面高度表：区块外各多算 G 格。 */
    private static final int G = 3, GW = 16 + 2 * G;
    private static final int NO_GROUND = Integer.MIN_VALUE;
    /** 5×5 高斯权重（σ = 1.25）。 */
    private static final double[] W5 = new double[25];
    static {
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) W5[(i + 2) * 5 + j + 2] = Math.exp(-(i * i + j * j) / 3.125);
    }
    /** 往下扫一列时每个方块算哪一类。 */
    private static final int SKIP = 0, LEAF = 1, LOG = 2, COVER = 3, PLANT = 4, GROUND = 5, WATER = 6, LAVA = 7;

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

    static void forget(ServerLevel level) {
        STATES.remove(level.dimension());
    }

    private static List<Disaster.Zone> active(ServerLevel level) {
        List<Disaster.Zone> out = new ArrayList<>();
        for (Disaster.Zone z : DisasterServer.snapshot(level.dimension()))
            if (z.type() != Disaster.RIFT && z.front() > 0) out.add(z);
        return out;
    }

    /** (x, z) 这一列正在积雪（暴风雪的地表改造已经推进到这里）：圣土化的干旱不化这里的雪和冰。 */
    public static boolean snowing(ResourceKey<Level> dim, int x, int z) {
        for (Disaster.Zone zn : DisasterServer.snapshot(dim))
            if (zn.type() == Disaster.BLIZZARD && zn.progress(x, z) > 0) return true;
        return false;
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        List<Disaster.Zone> zones = null;
        State st = STATES.get(level.dimension());
        if (now % SCAN_EVERY == 7) {
            zones = active(level);
            if (zones.isEmpty()) { STATES.remove(level.dimension()); return; }
            if (st == null) { st = new State(); STATES.put(level.dimension(), st); }
            for (ServerPlayer p : level.players()) {
                int pcx = p.chunkPosition().x, pcz = p.chunkPosition().z;
                for (int[] o : SPIRAL) {
                    int cx = pcx + o[0], cz = pcz + o[1];
                    long key = ChunkPos.asLong(cx, cz);
                    if (st.queued.contains(key)) continue;
                    Long last = st.done.get(key);
                    if (last != null && now - last < REPROCESS) continue;
                    if (!inRange(zones, cx, cz)) continue;
                    if (level.getChunkSource().getChunkNow(cx, cz) == null) continue;
                    st.queue.add(key);
                    st.queued.add(key);
                }
            }
        }
        if (st == null || st.queue.isEmpty()) return;
        if (zones == null) zones = active(level);
        if (zones.isEmpty()) return;
        int chunks = 0, changes = 0;
        while (!st.queue.isEmpty() && chunks < CHUNK_BUDGET && changes < CHANGE_BUDGET) {
            long key = st.queue.poll();
            st.queued.remove(key);
            LevelChunk chunk = level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
            if (chunk == null) continue;
            changes += processChunk(level, chunk, zones);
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

    private static boolean inRange(List<Disaster.Zone> zones, int cx, int cz) {
        double x = (cx << 4) + 8, z = (cz << 4) + 8;
        for (Disaster.Zone n : zones) if (Math.hypot(x - n.x(), z - n.z()) <= n.front() + 12) return true;
        return false;
    }

    static int processChunk(ServerLevel level, LevelChunk chunk, List<Disaster.Zone> zones) {
        ChunkPos cp = chunk.getPos();
        int changes = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int[] grid = null;
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = cp.getMinBlockX() + lx, z = cp.getMinBlockZ() + lz;
                Disaster.Zone zn = Disaster.terrainZone(zones, x, z);
                if (zn == null) continue;
                double p = zn.progress(x, z);
                if (p < 0.02) continue;
                if (zn.type() == Disaster.BLIZZARD && grid == null) grid = groundGrid(level, cp, pos);
                changes += zn.type() == Disaster.BLIZZARD ? snowColumn(level, chunk, pos, x, z, p, zn.seed(), grid, lx + G, lz + G)
                        : desertColumn(level, chunk, pos, x, z, p, zn.seed());
            }
        }
        return changes;
    }

    // ---- 沙漠化 ----

    private static int desertColumn(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, double p, long seed) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        int minY = level.getMinBuildHeight();
        if (top < minY) return 0;
        int[] plants = new int[MAX_SCAN], leaves = new int[MAX_SCAN], covers = new int[MAX_SCAN];
        int np = 0, nl = 0, nc = 0;
        int ground = Integer.MIN_VALUE;
        boolean wet = false;
        for (int y = top, i = 0; y >= minY && i < MAX_SCAN; y--, i++) {
            BlockState s = chunk.getBlockState(pos.set(x, y, z));
            if (s.isAir() || s.is(Blocks.LIGHT)) continue;
            if (s.getFluidState().is(FluidTags.WATER)) { wet = true; continue; }
            if (s.is(BlockTags.LEAVES)) { leaves[nl++] = y; continue; }
            if (s.is(BlockTags.LOGS)) continue;
            if (isPlant(s)) { plants[np++] = y; continue; }
            if (isCover(s)) { covers[nc++] = y; continue; }
            if (s.getFluidState().is(FluidTags.LAVA)) return 0;
            ground = y;
            break;
        }
        double h1 = SanctifiedZones.hash01(seed ^ 0xA1L, x, z), h2 = SanctifiedZones.hash01(seed ^ 0xA2L, x, z), h3 = SanctifiedZones.hash01(seed ^ 0xA3L, x, z);
        int changes = 0;
        // 1. 花草枯死
        if (h1 < clamp((p - 0.03) / 0.37)) {
            for (int k = 0; k < np; k++) {
                int y = plants[k];
                BlockState s = chunk.getBlockState(pos.set(x, y, z));
                if (!isPlant(s) || s.is(Blocks.DEAD_BUSH) || s.getBlock() instanceof CactusBlock) continue;
                if (s.getBlock() instanceof DoublePlantBlock) {
                    changes += set(level, pos, Blocks.AIR.defaultBlockState());
                    BlockPos other = s.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
                    if (level.getBlockState(other).is(s.getBlock())) changes += set(level, other, Blocks.AIR.defaultBlockState());
                    continue;
                }
                boolean onGround = ground != Integer.MIN_VALUE && y == ground + 1 && !wet;
                BlockState repl = onGround && h2 < 0.22 && deadBushCanSit(chunk.getBlockState(new BlockPos(x, ground, z)))
                        ? Blocks.DEAD_BUSH.defaultBlockState() : Blocks.AIR.defaultBlockState();
                changes += set(level, pos.set(x, y, z), repl);
            }
        }
        // 2. 树叶一片片掉光
        double lf = clamp((p - 0.25) / 0.9);
        if (lf > 0) for (int k = 0; k < nl; k++)
            if (SanctifiedZones.hash01(seed ^ (leaves[k] * 0x9E3779B1L), x, z) < lf) changes += set(level, pos.set(x, leaves[k], z), Blocks.AIR.defaultBlockState());
        // 3. 积雪化掉、冰化成水
        if (p >= 0.4) {
            for (int k = 0; k < nc; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, covers[k], z));
                changes += set(level, pos, s.is(Blocks.ICE) || s.is(Blocks.FROSTED_ICE) ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState());
            }
        }
        if (ground == Integer.MIN_VALUE) return changes;
        // 4. 地面：泥土 → 砂土 → 沙子。每一步"进度要到多少才变"按 u 错开很宽的一段，u = 成片的噪声（9 格一片）+ 每列的随机：
        //    同一片地方差不多一起变，所以过渡带是犬牙交错、深浅夹杂的一块块，不是一圈圈整齐的带子
        double u = 0.62 * SanctifiedZones.valueNoise(seed ^ 0xC0FFEEL, x / 9.0, z / 9.0) + 0.38 * h1;
        if (p >= 1.0 + 1.3 * u) {
            for (int k = 0; k < 4; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, ground - k, z));
                if (s.is(BlockTags.SAND) || s.is(Blocks.SANDSTONE)) continue;
                if (isSoil(s)) changes += set(level, pos, Blocks.SAND.defaultBlockState());
                else break;
            }
            // 5. 风沙也会盖住裸露的石头（不然山坡、台地上是一层沙一层石头的条纹）：最上面一格变沙子，下面两格变砂岩。
            //    只动底下是实心的天然地面（底下悬空的多半是屋顶之类，不碰）；水底不动；坑中心的黑石 / 岩浆块 / 黑曜石不算石头，保持原样
            if (!wet && p >= 1.5 + 1.5 * u && isBareRock(chunk.getBlockState(pos.set(x, ground, z)))
                    && isFirm(chunk.getBlockState(pos.set(x, ground - 1, z))) && isFirm(chunk.getBlockState(pos.set(x, ground - 2, z)))) {
                changes += set(level, pos.set(x, ground, z), Blocks.SAND.defaultBlockState());
                for (int k = 1; k <= 2; k++)
                    if (isBareRock(chunk.getBlockState(pos.set(x, ground - k, z)))) changes += set(level, pos, Blocks.SANDSTONE.defaultBlockState());
            }
            // 6. 沙地上零星的枯灌木和仙人掌
            if (p >= 2.2 && !wet && chunk.getBlockState(pos.set(x, ground, z)).is(Blocks.SAND) && chunk.getBlockState(pos.set(x, ground + 1, z)).isAir()) {
                if (h3 < 0.009) changes += set(level, pos.set(x, ground + 1, z), Blocks.DEAD_BUSH.defaultBlockState());
                else if (h3 < 0.0105) changes += cactus(level, pos, x, ground + 1, z, 1 + (int) (h2 * 3));
            }
        } else if (!wet) {
            BlockState s = chunk.getBlockState(pos.set(x, ground, z));
            if (p >= 0.5 + 0.85 * u) {
                if (isLivingSoil(s) || s.is(Blocks.DIRT)) changes += set(level, pos, Blocks.COARSE_DIRT.defaultBlockState());
            } else if (p >= 0.15 + 0.55 * u) {
                if (isLivingSoil(s)) changes += set(level, pos, Blocks.DIRT.defaultBlockState());
            }
        }
        return changes;
    }

    /** 会被风沙盖住的裸露石头：石头、花岗岩 / 闪长岩 / 安山岩、凝灰岩、深板岩、深板岩圆石、方解石。 */
    private static boolean isBareRock(BlockState s) {
        return s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(Blocks.COBBLED_DEEPSLATE) || s.is(Blocks.CALCITE);
    }

    /** 实心的天然地面（石头、土、沙、砂岩、矿石之类）：用来判断"这是地面，不是悬空的屋顶"。 */
    private static boolean isFirm(BlockState s) {
        return isBareRock(s) || isSoil(s) || s.is(BlockTags.SAND) || s.is(Blocks.SANDSTONE) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.BLACKSTONE) || s.is(Blocks.MAGMA_BLOCK) || s.is(Blocks.OBSIDIAN) || s.is(Blocks.COBBLESTONE)
                || s.is(net.minecraftforge.common.Tags.Blocks.ORES);
    }

    /** 仙人掌：四周必须是空的（不然一有更新就会掉）。 */
    private static int cactus(ServerLevel level, BlockPos.MutableBlockPos pos, int x, int y, int z, int height) {
        for (int k = 0; k < height; k++) {
            if (!level.getBlockState(pos.set(x, y + k, z)).isAir()) return 0;
            for (Direction d : Direction.Plane.HORIZONTAL) if (!level.getBlockState(pos.set(x + d.getStepX(), y + k, z + d.getStepZ())).isAir()) return 0;
        }
        int n = 0;
        for (int k = 0; k < height; k++) n += set(level, pos.set(x, y + k, z), Blocks.CACTUS.defaultBlockState());
        return n;
    }

    // ---- 积雪 ----

    /** 这一列的积雪目标厚度（层，0–24）。 */
    public static int targetLayers(double p, int x, int z, long seed) {
        if (p < 0.02) return 0;
        double drift = 0.45 + 0.55 * (0.7 * SanctifiedZones.valueNoise(seed ^ 0xD81F7L, x / 19.0, z / 19.0)
                + 0.3 * SanctifiedZones.valueNoise(seed ^ 0x2B5C9L, x / 6.0, z / 6.0));
        double l = MAX_LAYERS * Math.pow(clamp(p / 3.0), 0.75) * drift;
        return Math.max(1, Math.min(MAX_LAYERS, (int) Math.round(l)));
    }

    /** 细雪窝：约 7% 的地方，成片的小窝。 */
    private static boolean powderPocket(long seed, int x, int z) {
        return SanctifiedZones.valueNoise(seed ^ 0x90DE5L, x / 5.0, z / 5.0) > 0.80;
    }

    /** 暴风雪的风往哪个方向吹（弧度），和客户端雪花的方向（DisasterClient.advanceWind）一致。 */
    private static double windAngle(long seed) {
        return (seed & 1023) / 1023.0 * Math.PI * 2;
    }

    /**
     * 往下扫一列时这个方块算哪一类。玩家放的树叶（persistent）、下面是空气的原木（原木屋顶、横着的树枝）算地面；
     * 下面是水的雪块是冰上积雪换成的，也算地面（湖面）。会改 pos。
     */
    private static int kind(LevelChunk c, BlockPos.MutableBlockPos pos, BlockState s, int x, int y, int z) {
        if (s.isAir() || s.is(Blocks.LIGHT)) return SKIP;
        if (s.is(BlockTags.LEAVES))
            return s.hasProperty(LeavesBlock.PERSISTENT) && s.getValue(LeavesBlock.PERSISTENT) ? GROUND : LEAF;
        if (s.is(BlockTags.LOGS)) return c.getBlockState(pos.set(x, y - 1, z)).isAir() ? GROUND : LOG;
        if (isSnow(s)) return c.getFluidState(pos.set(x, y - 1, z)).is(FluidTags.WATER) ? GROUND : COVER;
        FluidState f = s.getFluidState();
        if (f.is(FluidTags.LAVA)) return LAVA;
        if (f.is(FluidTags.WATER)) return WATER;
        if (isPlant(s)) return PLANT;
        return GROUND;
    }

    /** 这一列的地面高度（不算雪、花草、天然树叶和树干；水面算地面），和 snowColumn 往下扫的规则一样。 */
    private static int groundY(LevelChunk c, BlockPos.MutableBlockPos pos, int x, int z, int minY) {
        int top = c.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        for (int y = top, i = 0; y >= minY && i < MAX_SCAN; y--, i++) {
            int k = kind(c, pos, c.getBlockState(pos.set(x, y, z)), x, y, z);
            if (k >= GROUND) return y;
        }
        return NO_GROUND;
    }

    /** 这个区块连同四周各 G 格的地面高度表（没加载的区块记 NO_GROUND，不去加载它）。 */
    private static int[] groundGrid(ServerLevel level, ChunkPos cp, BlockPos.MutableBlockPos pos) {
        int[] g = new int[GW * GW];
        int x0 = cp.getMinBlockX() - G, z0 = cp.getMinBlockZ() - G, minY = level.getMinBuildHeight();
        LevelChunk c = null;
        long cur = Long.MIN_VALUE;
        for (int i = 0; i < GW; i++) {
            for (int j = 0; j < GW; j++) {
                int x = x0 + i, z = z0 + j;
                long key = ChunkPos.asLong(x >> 4, z >> 4);
                if (key != cur) { cur = key; c = level.getChunkSource().getChunkNow(x >> 4, z >> 4); }
                g[i * GW + j] = c == null ? NO_GROUND : groundY(c, pos, x, z, minY);
            }
        }
        return g;
    }

    /**
     * 周围 5×5 的地面平均比这一格高多少格（每格先截到 ±2，按距离加权）：正 = 坑 / 沟，雪往里填；负 = 凸起，雪被刮薄。
     * 一格宽一格深的坑 ≈ +0.89，单独冒出一格的石头 ≈ −0.89，所以都被抹平。
     */
    private static double hollow(int[] grid, int gi, int gj, int g) {
        double sum = 0, wsum = 0;
        for (int di = -2; di <= 2; di++) {
            for (int dj = -2; dj <= 2; dj++) {
                int h = grid[(gi + di) * GW + gj + dj];
                if (h == NO_GROUND) continue;
                double w = W5[(di + 2) * 5 + dj + 2];
                sum += w * Math.max(-2, Math.min(2, h - g));
                wsum += w;
            }
        }
        return wsum > 0 ? sum / wsum : 0;
    }

    /** 背风处多积的雪（层，0–8，按满厚度算）：上风 1–3 格有比这里高的地形，就在它后面拖出一条雪尾巴，离得越远越少。 */
    private static double lee(int[] grid, int gi, int gj, int g, double wx, double wz) {
        double best = 0;
        for (int k = 1; k <= G; k++) {
            int h = grid[(gi - (int) Math.round(wx * k)) * GW + gj - (int) Math.round(wz * k)];
            if (h == NO_GROUND) continue;
            best = Math.max(best, Math.min(2, h - g) / 2.0 * (1 - (k - 1) / 3.0) * 8);
        }
        return best;
    }

    /** 冰面上的雪留下多少（0.05–1）：顺着风拉长的条带（顺风 26 格、横向 6 格一片），其余被刮到只剩冰。 */
    private static double iceSweep(long seed, int x, int z, double wx, double wz) {
        double along = x * wx + z * wz, across = -x * wz + z * wx;
        double n = 0.72 * SanctifiedZones.valueNoise(seed ^ 0x5EE9L, along / 26.0, across / 6.0)
                + 0.28 * SanctifiedZones.valueNoise(seed ^ 0x5EEAL, along / 8.0, across / 3.0);
        return 0.05 + 0.95 * smooth((n - 0.32) / 0.36);
    }

    private static double smooth(double t) {
        t = clamp(t);
        return t * t * (3 - 2 * t);
    }

    private static int snowColumn(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, double p, long seed,
                                  int[] grid, int gi, int gj) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        int minY = level.getMinBuildHeight();
        if (top < minY) return 0;
        int[] leaves = new int[MAX_SCAN], plants = new int[MAX_SCAN], covers = new int[MAX_SCAN];
        int nl = 0, np = 0, nc = 0;
        int ground = Integer.MIN_VALUE, crown = Integer.MIN_VALUE;     // crown = 最上面的树叶 / 树干
        boolean water = false;
        scan:
        for (int y = top, i = 0; y >= minY && i < MAX_SCAN; y--, i++) {
            BlockState s = chunk.getBlockState(pos.set(x, y, z));
            switch (kind(chunk, pos, s, x, y, z)) {
                case SKIP -> { }
                case LEAF -> { leaves[nl++] = y; if (crown == Integer.MIN_VALUE) crown = y; }
                case LOG -> { if (crown == Integer.MIN_VALUE) crown = y; }
                case COVER -> covers[nc++] = y;
                case PLANT -> plants[np++] = y;
                case LAVA -> { return 0; }
                // 水面：水、水面上的海带 / 海草都算（会冻住）；含水的台阶、栅栏之类是玩家的东西，不动
                case WATER -> { water = s.getFluidState().isSource() && freezable(s); ground = y; break scan; }
                default -> { ground = y; break scan; }
            }
        }
        int changes = 0;
        double h1 = SanctifiedZones.hash01(seed ^ 0xB1L, x, z);
        // 树叶一片片掉光
        double lf = clamp((p - 0.4) / 2.0);
        if (lf > 0) {
            for (int k = 0; k < nl; k++) {
                if (SanctifiedZones.hash01(seed ^ (leaves[k] * 0x9E3779B1L), x, z) >= lf) continue;
                changes += set(level, pos.set(x, leaves[k], z), Blocks.AIR.defaultBlockState());
                if (leaves[k] == crown) crown = Integer.MIN_VALUE;
            }
        }
        if (ground == Integer.MIN_VALUE) return changes + dropFloating(level, chunk, pos, x, z, covers, nc, Integer.MAX_VALUE);
        BlockState g = chunk.getBlockState(pos.set(x, ground, z));
        if (g.getFluidState().is(FluidTags.WATER)) {
            // 水面结冰：从岸边往湖心冻（见 freezes）；只冻水源（和水面上的海带、海草），含水的方块不动；旁边有亮光源（> 11）的不冻
            if (!water || !freezes(level, x, ground, z, p, seed, h1)) return changes;
            if (level.getBrightness(LightLayer.BLOCK, pos.set(x, ground + 1, z)) > 11) return changes;
            changes += set(level, pos.set(x, ground, z), Blocks.ICE.defaultBlockState());
            g = Blocks.ICE.defaultBlockState();
        }
        boolean ice = g.is(BlockTags.ICE);
        // 湖面：冻住的水面，或者冰上的积雪已经换成的雪块（下面是水；只有一格深的水坑换成雪块以后就当普通地面）
        boolean lake = g.is(Blocks.ICE) || (isSnow(g) && chunk.getFluidState(pos.set(x, ground - 1, z)).is(FluidTags.WATER));
        boolean sturdy = ice || g.isFaceSturdy(level, pos.set(x, ground, z), Direction.UP);
        int target = 0;
        if (sturdy && level.getBrightness(LightLayer.BLOCK, pos.set(x, ground + 1, z)) <= 11) {
            int base = targetLayers(p, x, z, seed);
            double wa = windAngle(seed), wx = Math.cos(wa), wz = Math.sin(wa);
            // 先填低处、凸起处刮薄，背风处多一些
            double depth = base + 8 * hollow(grid, gi, gj, ground) + lee(grid, gi, gj, ground, wx, wz) * base / (double) MAX_LAYERS;
            target = (int) Math.round(Math.min(MAX_FILL, depth));
            // 露在雪面上的凸起（被风刮干净的石头）：一半顶着薄薄一层
            if (target <= 0) target = SanctifiedZones.hash01(seed ^ 0xD05FL, x, z) < 0.5 ? 1 : 0;
            if (lake) {
                // 冰面又平又滑，雪被风刮成顺风的长条：够厚（≥ 半格）的地方冰面换成雪块，再厚的在上面接着堆，其余露着冰
                int l = (int) Math.round(depth * iceSweep(seed, x, z, wx, wz));
                if (g.is(Blocks.ICE) && l >= 4) {
                    changes += set(level, pos.set(x, ground, z), Blocks.SNOW_BLOCK.defaultBlockState());
                    g = Blocks.SNOW_BLOCK.defaultBlockState();
                }
                target = isSnow(g) ? Math.max(0, Math.min(MAX_FILL, l - 8)) : 0;
            } else if (ice) {
                // 别的冰（浮冰、冰山）：雪层放不到冰上，只堆整格
                target = target / 2 >= 8 ? (target / 2 / 8) * 8 : 0;
            }
        }
        boolean powder = !ice && !lake && target >= 16 && powderPocket(seed, x, z);
        if (powder) target = (target / 8) * 8;              // 细雪上面放不住雪层
        // 现有的雪堆有多厚
        int cur = 0, y = ground + 1;
        while (y - ground <= 4) {
            BlockState s = chunk.getBlockState(pos.set(x, y, z));
            if (s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW)) { cur += 8; y++; continue; }
            if (s.is(Blocks.SNOW)) cur += s.getValue(SnowLayerBlock.LAYERS);
            break;
        }
        int pileTop = ground + (cur + 7) / 8;
        if (target > cur) {
            int full = target / 8, part = target % 8;
            for (int k = 0; k < full; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, ground + 1 + k, z));
                if (!buriable(s)) { full = k; part = 0; break; }
                changes += bury(level, pos, s, powder && full >= 2 && k == full - 1 ? Blocks.POWDER_SNOW.defaultBlockState() : Blocks.SNOW_BLOCK.defaultBlockState());
            }
            if (part > 0) {
                BlockState s = chunk.getBlockState(pos.set(x, ground + 1 + full, z));
                if (buriable(s)) changes += bury(level, pos, s, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, part));
                else part = 0;
            }
            pileTop = ground + full + (part > 0 ? 1 : 0);
            cur = full * 8 + part;
        }
        // 草方块覆雪
        if (cur > 0 && g.hasProperty(BlockStateProperties.SNOWY) && !g.getValue(BlockStateProperties.SNOWY))
            changes += set(level, pos.set(x, ground, z), g.setValue(BlockStateProperties.SNOWY, true));
        // 没被雪埋住的花草也冻死了
        if (h1 < clamp((p - 0.05) / 0.5)) {
            for (int k = 0; k < np; k++) {
                BlockState s = chunk.getBlockState(pos.set(x, plants[k], z));
                if (isPlant(s)) changes += bury(level, pos, s, Blocks.AIR.defaultBlockState());
            }
        }
        // 树冠 / 光秃的树干顶上一层雪
        if (crown != Integer.MIN_VALUE && crown > pileTop && p > 0.05) {
            BlockState c = chunk.getBlockState(pos.set(x, crown, z));
            BlockState above = chunk.getBlockState(pos.set(x, crown + 1, z));
            if ((c.is(BlockTags.LEAVES) || c.is(BlockTags.LOGS)) && (above.isAir() || above.is(Blocks.SNOW))
                    && level.getBrightness(LightLayer.BLOCK, pos) <= 11) {
                int want = p < 1.0 ? 1 : 2;
                if (!above.is(Blocks.SNOW) || above.getValue(SnowLayerBlock.LAYERS) < want)
                    changes += set(level, pos, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, want));
            }
        }
        return changes + dropFloating(level, chunk, pos, x, z, covers, nc, pileTop);
    }

    /** 会冻住的水面方块：水、海带、海草。 */
    private static boolean freezable(BlockState s) {
        return s.is(Blocks.WATER) || s.is(Blocks.KELP) || s.is(Blocks.KELP_PLANT) || s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS);
    }

    private static final int[] SHORE_R = {1, 2, 3, 5, 7, 10, 14, 19, 25};
    private static final double[][] DIR8 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {0.71, 0.71}, {-0.71, 0.71}, {0.71, -0.71}, {-0.71, -0.71}};

    /**
     * 这一格水面现在冻上了没有：冰从岸边往湖心长，进度 P 每多 0.06 往外长约 1 格（边缘按 7 格一片的噪声弯弯曲曲、每格再错开一点），
     * 所以先是岸边一圈冰，然后越来越宽，湖心最后冻上（P ≈ 2.5 以后整片冻住）；大海离岸远的地方就一直是开阔的水面。
     * "岸" = 同一高度上不是水也不是冰的方块（冰原来也是水，算水，所以冻到哪里只看 P，不看之前冻了多少，结果是确定的）。
     * 没加载的区块当成水（不去加载它）。
     */
    private static boolean freezes(ServerLevel level, int x, int y, int z, double p, long seed, double h1) {
        if (p < 0.35) return false;
        double edge = (0.6 + 0.8 * SanctifiedZones.valueNoise(seed ^ 0x1CE5L, x / 7.0, z / 7.0)) * (0.85 + 0.3 * h1);
        double reach = (p - 0.35) / 0.06 * edge;
        if (reach >= 26) return true;
        BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
        for (int r : SHORE_R) {
            if (r > reach) return false;
            for (double[] d : DIR8) {
                q.set(x + (int) Math.round(d[0] * r), y, z + (int) Math.round(d[1] * r));
                if (!level.isLoaded(q)) continue;
                BlockState s = level.getBlockState(q);
                // 冰上积雪换成的雪块也还是湖面（岸边的地面在这一层是土、沙、石头，雪在它上面一层）
                if (!s.getFluidState().is(FluidTags.WATER) && !s.is(BlockTags.ICE) && !isSnow(s)) return true;
            }
        }
        return false;
    }

    /** 树叶掉了以后悬在半空的雪层：拿掉。 */
    private static int dropFloating(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, int[] covers, int nc, int pileTop) {
        int changes = 0;
        for (int k = 0; k < nc; k++) {
            int y = covers[k];
            if (y <= pileTop) continue;
            BlockState s = chunk.getBlockState(pos.set(x, y, z));
            if (!s.is(Blocks.SNOW)) continue;
            BlockState below = chunk.getBlockState(pos.set(x, y - 1, z));
            if (below.isAir()) changes += set(level, pos.set(x, y, z), Blocks.AIR.defaultBlockState());
        }
        return changes;
    }

    private static boolean isSnow(BlockState s) {
        return s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW);
    }

    /** 雪可以占掉的位置：空气、已有的雪、花草。 */
    private static boolean buriable(BlockState s) {
        return s.isAir() || isSnow(s) || (isPlant(s) && s.getFluidState().isEmpty());
    }

    /** 把这一格换成雪（或空气）；原来是两格高的植物就把另一半也拿掉。 */
    private static int bury(ServerLevel level, BlockPos.MutableBlockPos pos, BlockState old, BlockState state) {
        int n = 0;
        if (old.getBlock() instanceof DoublePlantBlock && old.hasProperty(DoublePlantBlock.HALF)) {
            BlockPos other = old.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
            if (level.getBlockState(other).is(old.getBlock())) n += set(level, other, Blocks.AIR.defaultBlockState());
        }
        return n + set(level, pos, state);
    }

    // ---- 共用 ----

    private static int set(ServerLevel level, BlockPos pos, BlockState state) {
        if (level.getBlockState(pos) == state) return 0;
        level.setBlock(pos, state, FLAGS);
        return 1;
    }

    private static double clamp(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }

    public static boolean isPlant(BlockState s) {
        Block b = s.getBlock();
        return b instanceof BushBlock || b instanceof VineBlock || b instanceof SugarCaneBlock || b instanceof CactusBlock
                || b instanceof BambooStalkBlock || b instanceof BambooSaplingBlock
                || s.is(BlockTags.FLOWERS) || s.is(BlockTags.REPLACEABLE_BY_TREES) || s.is(Blocks.MOSS_CARPET)
                || s.is(Blocks.GLOW_LICHEN) || s.is(Blocks.HANGING_ROOTS) || s.is(Blocks.COCOA);
    }

    private static boolean isCover(BlockState s) {
        return isSnow(s) || s.is(BlockTags.ICE);
    }

    private static boolean isLivingSoil(BlockState s) {
        return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM) || s.is(Blocks.MOSS_BLOCK)
                || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT_PATH);
    }

    private static boolean isSoil(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY)
                || s.is(Blocks.MUD) || s.is(Blocks.PACKED_MUD);
    }

    private static boolean deadBushCanSit(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.TERRACOTTA);
    }
}

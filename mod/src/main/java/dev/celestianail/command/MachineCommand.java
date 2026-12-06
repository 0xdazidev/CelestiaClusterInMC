package dev.celestianail.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.attention.AttentionServer;
import dev.celestianail.attention.MachineScanner;
import dev.celestianail.strike.StrikeManager;
import dev.celestianail.strike.StrikePlan;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * 生电机器招来天钉的指令（需要 OP）：
 * <ul>
 * <li>/celestianail attention [info] —— 附近工地的分数、注视值、零件明细；</li>
 * <li>/celestianail attention set &lt;0..1&gt; —— 把附近那个工地的注视值设成这么多（满 1 就开始降临）；</li>
 * <li>/celestianail attention evaluate —— 立刻评估一次（平时每分钟一次）；attention scan —— 把附近的区块重扫一遍；</li>
 * <li>/celestianail machinestrike &lt;坐标&gt; —— 当作机器的重心在那里，按深度选打法打下去；</li>
 * <li>/celestianail testmachine &lt;surface|shallow|deep|sky&gt; —— 测试：在玩家 +Z 80 格处搭一台会一直运转的机器（侦测器时钟 + 粘性活塞 + 漏斗），
 *     地下的连着一条 150 格的矿道（地上有红石粉、铁轨、火把、玻璃板，40 / 100 / 160 格处各放一只不会动的尸壳）；</li>
 * <li>/celestianail machineview &lt;机位&gt; —— 测试机位；machineprobe —— 看测试机器附近的生物还剩多少血。</li>
 * </ul>
 */
public final class MachineCommand {
    private MachineCommand() { }

    /** 最近一台测试机器：中心、原地面、机器底层的高度、哪一种。 */
    private static BlockPos machineCenter;
    private static int machineGround, machineBase;
    private static String machineKind = "surface";
    /** 搭好了几台（自动测试等它变了再往下走：开发客户端里服务器和客户端在同一个进程）。 */
    public static volatile int built;
    /** 最近一次 machineview 传送到哪（自动测试等镜头真的到了再锁朝向：服务器卡的时候传送会晚到）。 */
    public static volatile int viewSeq;
    public static volatile Vec3 viewPos = Vec3.ZERO;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("celestianail")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("attention")
                        .executes(MachineCommand::info)
                        .then(Commands.literal("info").executes(MachineCommand::info))
                        .then(Commands.literal("evaluate").executes(c -> { AttentionServer.evaluate(c.getSource().getLevel()); return info(c); }))
                        .then(Commands.literal("scan").executes(c -> {
                            int n = MachineScanner.rescanAround(c.getSource().getLevel(), BlockPos.containing(c.getSource().getPosition()), 12);
                            c.getSource().sendSuccess(() -> Component.literal("Rescanned " + n + " chunk(s)"), true);
                            return n;
                        }))
                        .then(Commands.literal("dry")
                                .then(Commands.literal("on").executes(c -> { AttentionServer.dryRun = true; c.getSource().sendSuccess(() -> Component.literal("Attention dry run on (scores only)"), true); return 1; }))
                                .then(Commands.literal("off").executes(c -> { AttentionServer.dryRun = false; c.getSource().sendSuccess(() -> Component.literal("Attention dry run off"), true); return 1; })))
                        .then(Commands.literal("set")
                                .then(Commands.argument("value", FloatArgumentType.floatArg(0, 1))
                                        .executes(c -> {
                                            AttentionServer.set(c.getSource().getLevel(), BlockPos.containing(c.getSource().getPosition()), FloatArgumentType.getFloat(c, "value"));
                                            return info(c);
                                        }))))
                .then(Commands.literal("machinestrike")
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .executes(c -> machineStrike(c, Vec3Argument.getVec3(c, "pos")))))
                .then(Commands.literal("testmachine")
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("surface", "shallow", "deep", "sky", "mobfarm"), b))
                                .executes(c -> testMachine(c, StringArgumentType.getString(c, "kind")))))
                .then(Commands.literal("testsite")
                        .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(4, 60))
                                                .executes(c -> testSite(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x"),
                                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z"),
                                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "radius")))))))
                .then(Commands.literal("machineview")
                        .then(Commands.argument("view", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("machine", "side", "skyclose", "far", "hole", "crater", "cavity", "cavitylow", "tunnel", "nail", "activate", "star", "anomaly", "anomalyfar"), b))
                                .executes(c -> view(c, StringArgumentType.getString(c, "view")))))
                .then(Commands.literal("machineprobe").executes(MachineCommand::probe)));
    }

    private static int info(CommandContext<CommandSourceStack> c) {
        List<String> lines = AttentionServer.describe(c.getSource().getLevel(), BlockPos.containing(c.getSource().getPosition()));
        for (String l : lines) {
            c.getSource().sendSuccess(() -> Component.literal(l), false);
            CelestiaNailMod.LOG.info("Attention info: {}", l);
        }
        return lines.size();
    }

    private static int machineStrike(CommandContext<CommandSourceStack> c, Vec3 pos) {
        ServerLevel level = c.getSource().getLevel();
        StrikePlan plan = StrikePlan.forMachine(level, pos, pos.y - 3, pos.y + 3);
        StrikeManager.start(level, plan);
        NailCommand.setStrikeTarget(plan.target());
        c.getSource().sendSuccess(() -> Component.literal("Machine strike: " + plan.mode() + ", " + plan.describe()), true);
        return 1;
    }

    // ---- 测试机器 ----

    private static int testMachine(CommandContext<CommandSourceStack> c, String kind) {
        ServerLevel level = c.getSource().getLevel();
        Vec3 p = c.getSource().getPosition();
        if (kind.equals("mobfarm")) return mobFarm(c, level, BlockPos.containing(p));
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z) + 80;
        // 只加载用得到的区块（房间、矿道）；以前一口气加载 29×13 个，新区块要现生成，服务器卡了 20 秒
        for (int cx = (x - 10) >> 4; cx <= (x + 13 + 152) >> 4; cx++) for (int cz = (z - 12) >> 4; cz <= (z + 12) >> 4; cz++) level.getChunk(cx, cz);
        int g = StrikePlan.naturalGround(level, x, z);
        int min = level.getMinBuildHeight();
        int base = switch (kind) {
            case "shallow" -> g + 1 - 32;
            case "deep" -> Math.max(min + 14, g + 1 - 74);
            case "sky" -> g + 1 + 72;
            default -> g + 1;
        };
        machineCenter = new BlockPos(x, base, z);
        machineGround = g;
        machineBase = base;
        machineKind = kind;
        boolean underground = kind.equals("shallow") || kind.equals("deep");
        if (underground) {
            // 机器房间和矿道先砌一圈石头再挖空（挖穿含水层的话水会灌进来，2026-11-19 矿道里的羊打击前就淹死了）
            fill(level, x - 9, base - 2, z - 12, x + 13, base + 8, z + 11, Blocks.STONE.defaultBlockState());
            fill(level, x + 13, base - 1, z - 2, x + 13 + 151, base + 3, z + 2, Blocks.STONE.defaultBlockState());
            // 机器房间：清空，地板铺石头，顶上挂几盏萤石（截图时看得见）
            fill(level, x - 8, base - 1, z - 11, x + 12, base + 7, z + 10, Blocks.AIR.defaultBlockState());
            fill(level, x - 8, base - 2, z - 11, x + 12, base - 2, z + 10, Blocks.STONE.defaultBlockState());
            for (int gx = x - 6; gx <= x + 10; gx += 8) for (int gz = z - 9; gz <= z + 9; gz += 6) level.setBlock(new BlockPos(gx, base + 8, gz), Blocks.GLOWSTONE.defaultBlockState(), 3);
            // 矿道：往 +X 150 格，3 宽 3 高；地上每隔几格有红石粉、铁轨、火把，每 20 格一面玻璃板
            int t0 = x + 13, t1 = x + 13 + 150;
            fill(level, t0, base, z - 1, t1, base + 2, z + 1, Blocks.AIR.defaultBlockState());
            fill(level, t0, base - 1, z - 1, t1, base - 1, z + 1, Blocks.STONE.defaultBlockState());
            for (int tx = t0 + 2; tx <= t1; tx += 3) {
                level.setBlock(new BlockPos(tx, base, z - 1), Blocks.REDSTONE_WIRE.defaultBlockState(), 2);
                level.setBlock(new BlockPos(tx, base, z + 1), Blocks.RAIL.defaultBlockState(), 2);
                if ((tx - t0) % 9 == 2) level.setBlock(new BlockPos(tx, base + 2, z), Blocks.GLOWSTONE.defaultBlockState(), 2);
            }
            for (int tx = t0 + 10; tx <= t1; tx += 20) fill(level, tx, base, z - 1, tx, base + 2, z + 1, Blocks.GLASS_PANE.defaultBlockState());
            // 测试世界是和平难度，敌对生物一放下去就被删掉了，所以用羊
            for (int off : new int[]{40, 100, 160}) {
                Mob m = EntityType.SHEEP.create(level);
                if (m == null) continue;
                m.moveTo(x + off + 0.5, base, z + 0.5, 90f, 0f);
                m.setNoAi(true);
                m.setPersistenceRequired();
                m.setCustomName(Component.literal("probe " + off));
                level.addFreshEntity(m);
            }
        } else if (kind.equals("sky")) {
            fill(level, x - 8, base - 1, z - 11, x + 12, base - 1, z + 10, Blocks.GLASS.defaultBlockState());
        }
        buildRows(level, x - 3, base, z - 8, 2, 3, 16);
        Vec3 target = new Vec3(x + 0.5, g + 1, z + 0.5);
        NailCommand.setStrikeTarget(target);
        MachineScanner.rescanAround(level, machineCenter, 12);
        CelestiaNailMod.LOG.info("Test machine '{}' at {} {} {} (natural ground {})", kind, x, base, z, g);
        built++;
        c.getSource().sendSuccess(() -> Component.literal("Test machine " + kind + " at " + x + " " + base + " " + z + ", ground " + g), true);
        return 1;
    }

    /** 最近一次 testsite 平整出来的地面高度（自动测试按它摆机位、贴投影）。 */
    public static volatile int siteGround;

    /**
     * 录像用（2026-11-21）：以 (x, z) 为中心清出一块平地——半径 r 内压平到中心那一列的天然地表高度、树都砍掉，
     * 外面 14 格按 smoothstep 渐变回原来的地形，边界带一点起伏（不是一刀切的圆）。记成测试工地（machineview、strikeview 按它取景），
     * 之后由自动测试用 WorldEdit 把真实机器的投影贴上去。只改方块不更新邻居（不掉落、不冲水）。
     */
    private static int testSite(CommandContext<CommandSourceStack> c, int x, int z, int r) {
        ServerLevel level = c.getSource().getLevel();
        int blend = 14, R = r + blend + 4;
        for (int cx = (x - R) >> 4; cx <= (x + R) >> 4; cx++) for (int cz = (z - R) >> 4; cz <= (z + R) >> 4; cz++) level.getChunk(cx, cz);
        int g = StrikePlan.naturalGround(level, x, z);
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), dirt = Blocks.DIRT.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int writes = 0;
        for (int dx = -R; dx <= R; dx++)
            for (int dz = -R; dz <= R; dz++) {
                double a = Math.atan2(dz, dx);
                double wobble = 2.5 * Math.sin(a * 5 + 0.7) + 1.5 * Math.sin(a * 3 + 2.1) + 1.0 * Math.sin(a * 9 + 4.0);
                double d = Math.sqrt(dx * dx + dz * dz), core = r + wobble;
                if (d > core + blend) continue;
                int px = x + dx, pz = z + dz;
                int ng = StrikePlan.naturalGround(level, px, pz);
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, px, pz);
                int target;
                if (d <= core) target = g;
                else {
                    double t = (d - core) / blend;
                    t = t * t * (3 - 2 * t);
                    target = (int) Math.round(g + (ng - g) * t);
                }
                for (int y = target + 1; y <= Math.max(top, ng) + 1; y++) { level.setBlock(p.set(px, y, pz), air, 2); writes++; }
                for (int y = ng + 1; y < target; y++) { level.setBlock(p.set(px, y, pz), dirt, 2); writes++; }
                if (target != ng || !level.getBlockState(p.set(px, target, pz)).is(net.minecraft.tags.BlockTags.DIRT)) {
                    level.setBlock(p.set(px, target, pz), grass, 2);
                    writes++;
                }
            }
        machineCenter = new BlockPos(x, g + 1, z);
        machineGround = g;
        machineBase = g + 1;
        machineKind = "surface";
        siteGround = g;
        NailCommand.setStrikeTarget(new Vec3(x + 0.5, g + 1, z + 0.5));
        CelestiaNailMod.LOG.info("Test site at {} {} radius {} (ground {}, {} block writes)", x, z, r, g, writes);
        built++;
        c.getSource().sendSuccess(() -> Component.literal("Test site at " + x + " " + z + ", ground " + g), true);
        return 1;
    }

    /**
     * 测试用刷怪塔（校准注视值，2026-11-19）：玩家站的地方是挂机点，旁边一排漏斗 + 箱子收东西；往上 28 格是 3 层黑暗的刷怪层（19×19，每层 2 格高，
     * 末影人刷不出来）。每层中间一条 17 格长的落口（z = cz），两边各 8 格：地板上每隔 3 列沉下去一条水道，水源在最外头，流 7 格刚好停在落口边上；
     * 水道之间是 2 格宽的刷怪台，怪走进水道就被冲下落口，摔 29 格以上落在漏斗上摔死。挂机点离最近的刷怪台 29 格（≥ 24 才刷）；
     * 整座塔在玩家头顶，玩家要在 y ≥ 190 左右，这样地面和洞穴都在 128 格外，只有这座塔刷怪。
     */
    private static int mobFarm(CommandContext<CommandSourceStack> c, ServerLevel level, BlockPos at) {
        int cx = at.getX(), cz = at.getZ() + 4, L = at.getY();
        int f0 = L + 28, floors = 3, top = f0 + 4 * (floors - 1) + 3;
        BlockState stone = Blocks.STONE.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
        for (int x = (cx - 10) >> 4; x <= (cx + 10) >> 4; x++) for (int z = (cz - 10) >> 4; z <= (cz + 10) >> 4; z++) level.getChunk(x, z);
        fill(level, cx - 10, L - 3, cz - 10, cx + 10, top + 1, cz + 10, air);
        // 落井：1 宽 17 长，四面石头
        fill(level, cx - 9, L, cz - 1, cx + 9, f0 - 2, cz - 1, stone);
        fill(level, cx - 9, L, cz + 1, cx + 9, f0 - 2, cz + 1, stone);
        fill(level, cx - 9, L, cz, cx - 9, f0 - 2, cz, stone);
        fill(level, cx + 9, L, cz, cx + 9, f0 - 2, cz, stone);
        // 收集：漏斗朝下进箱子
        for (int x = cx - 8; x <= cx + 8; x++) {
            level.setBlock(new BlockPos(x, L - 2, cz), Blocks.CHEST.defaultBlockState(), 2);
            level.setBlock(new BlockPos(x, L - 1, cz), Blocks.HOPPER.defaultBlockState(), 2);
        }
        // 挂机台（玻璃）
        fill(level, cx - 1, L - 1, cz + 3, cx + 1, L - 1, cz + 5, Blocks.GLASS.defaultBlockState());
        for (int k = 0; k < floors; k++) {
            int f = f0 + 4 * k;
            fill(level, cx - 9, f - 1, cz - 9, cx + 9, f, cz + 9, stone);                 // 两层厚的地板（下面那层是下一层的天花板）
            fill(level, cx - 9, f + 1, cz - 9, cx + 9, f + 2, cz - 9, stone);             // 四面墙
            fill(level, cx - 9, f + 1, cz + 9, cx + 9, f + 2, cz + 9, stone);
            fill(level, cx - 9, f + 1, cz - 9, cx - 9, f + 2, cz + 9, stone);
            fill(level, cx + 9, f + 1, cz - 9, cx + 9, f + 2, cz + 9, stone);
            fill(level, cx - 8, f - 1, cz, cx + 8, f, cz, air);                            // 落口
            for (int j = 0; j < 6; j++) {
                int x = cx - 8 + 3 * j;
                fill(level, x, f, cz + 1, x, f, cz + 8, air);
                fill(level, x, f, cz - 8, x, f, cz - 1, air);
            }
        }
        fill(level, cx - 9, top, cz - 9, cx + 9, top, cz + 9, stone);                     // 屋顶
        for (int k = 0; k < floors; k++) {
            int f = f0 + 4 * k;
            for (int j = 0; j < 6; j++) {
                int x = cx - 8 + 3 * j;
                level.setBlock(new BlockPos(x, f, cz + 8), Blocks.WATER.defaultBlockState(), 3);
                level.setBlock(new BlockPos(x, f, cz - 8), Blocks.WATER.defaultBlockState(), 3);
            }
        }
        machineCenter = new BlockPos(cx, L, cz);
        machineGround = L - 1;
        machineBase = L;
        machineKind = "mobfarm";
        MachineScanner.rescanAround(level, machineCenter, 4);
        CelestiaNailMod.LOG.info("Test mob farm at {} {} {} (floors {}..{})", cx, L, cz, f0, f0 + 4 * (floors - 1));
        built++;
        c.getSource().sendSuccess(() -> Component.literal("Test mob farm at " + cx + " " + L + " " + cz), true);
        return 1;
    }

    /**
     * 一直运转的机器：每一格是 [粘性活塞 ← 侦测器 ⇄ 侦测器 → 粘性活塞]，两个面对面的侦测器互相触发，成了一个时钟，两头的活塞跟着来回推；
     * 最下面一层底下垫一排漏斗。rows 列 × layers 层（隔一格）× len 长。
     */
    private static void buildRows(ServerLevel level, int x0, int base, int z0, int rows, int layers, int len) {
        BlockState west = Blocks.STICKY_PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.WEST);
        BlockState east = Blocks.STICKY_PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST);
        BlockState obsE = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.EAST);
        BlockState obsW = Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, Direction.WEST);
        for (int r = 0; r < rows; r++) {
            int xr = x0 + r * 7;
            for (int l = 0; l < layers; l++) {
                int y = base + l * 2;
                for (int i = 0; i < len; i++) {
                    int z = z0 + i;
                    fill(level, xr - 2, y, z, xr + 3, y + 1, z, Blocks.AIR.defaultBlockState());
                    if (l == 0) {
                        level.setBlock(new BlockPos(xr, y - 1, z), Blocks.HOPPER.defaultBlockState(), 2);
                        level.setBlock(new BlockPos(xr + 1, y - 1, z), Blocks.HOPPER.defaultBlockState(), 2);
                    }
                    level.setBlock(new BlockPos(xr - 1, y, z), west, 3);
                    level.setBlock(new BlockPos(xr + 2, y, z), east, 3);
                    level.setBlock(new BlockPos(xr, y, z), obsE, 3);
                    level.setBlock(new BlockPos(xr + 1, y, z), obsW, 3);     // 第二个放下去时第一个看到变化，时钟就转起来了
                }
            }
        }
    }

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState s) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++)
                    level.setBlock(p.set(x, y, z), s, 2);
    }

    // ---- 机位 ----

    private static int view(CommandContext<CommandSourceStack> c, String v) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (machineCenter == null) return 0;
        ServerPlayer player = c.getSource().getPlayerOrException();
        ServerLevel level = c.getSource().getLevel();
        double x = machineCenter.getX() + 0.5, z = machineCenter.getZ() + 0.5, g = machineGround + 1, b = machineBase;
        StrikePlan plan = StrikePlan.last();
        double cy = plan != null && plan.mode() == StrikePlan.Mode.DEEP ? plan.caveY() : b + 3;
        double hoverTip = cy - dev.celestianail.strike.StrikeTimeline.CAVE_RY + dev.celestianail.strike.StrikeTimeline.CAVE_HOVER_CLEAR;
        switch (v) {
            case "machine" -> {
                if (machineKind.equals("surface") || machineKind.equals("sky")) look(player, level, new Vec3(x + 26, b + 10, z - 26), new Vec3(x + 2, b + 2, z), false);
                else look(player, level, new Vec3(x - 7, b + 4, z - 10), new Vec3(x + 4, b + 1, z + 2), false);
            }
            case "side" -> look(player, level, new Vec3(x, machineKind.equals("sky") ? b + 6 : g + 14, z - 90), new Vec3(x, machineKind.equals("sky") ? b + 8 : g + 26, z), true);
            case "far" -> look(player, level, new Vec3(x, g + 50, z - 260), new Vec3(x, g + 30, z), true);
            // 高空机器：斜上方贴近看平台（天钉穿过以后平台中间少一块）
            case "skyclose" -> look(player, level, new Vec3(x + 30, b + 18, z - 40), new Vec3(x + 1, b + 1, z), false);
            case "hole" -> look(player, level, new Vec3(x + 4, g + 26, z - 10), new Vec3(x, g - 10, z), true);
            case "crater" -> look(player, level, new Vec3(x, g + 60, z - 85), new Vec3(x, g - 20, z), true);
            // 空腔里面：从空腔边上往中间看（天钉插在空腔底 / 悬浮在中间）
            case "cavity" -> look(player, level, new Vec3(x - 26, cy - 8, z - 18), new Vec3(x, hoverTip + 22, z), false);
            case "cavitylow" -> look(player, level, new Vec3(x - 30, cy - 22, z - 4), new Vec3(x, cy - 10, z), false);
            case "tunnel" -> look(player, level, new Vec3(x + 64, b + 1, z + 0.5), new Vec3(x, b + 1, z + 0.5), false);
            case "nail" -> look(player, level, new Vec3(x - 14, hoverTip + 2, z - 14), new Vec3(x, hoverTip + 30, z), false);
            // 贴近插在空腔底的天钉（右键要在 6 格内）
            case "activate" -> look(player, level, new Vec3(x - 5.5, cy - dev.celestianail.strike.StrikeTimeline.CAVE_RY + 6, z + 0.5), new Vec3(x, cy - dev.celestianail.strike.StrikeTimeline.CAVE_RY + 8, z), false);
            // 天上的预警星：在工地南边 500 格仰望地表 + 1550 处
            case "star" -> look(player, level, new Vec3(x, g + 20, z - 520), new Vec3(x, g + 1550, z), true);
            // 异象：地面上看从孔里射出来的光柱和高空的十字星
            case "anomaly" -> look(player, level, new Vec3(x, g + 30, z - 160), new Vec3(x, g + 200, z), true);
            case "anomalyfar" -> look(player, level, new Vec3(x, g + 60, z - 420), new Vec3(x, g + 220, z), true);
            default -> { return 0; }
        }
        return 1;
    }

    /** 传送到 from（aboveGround = 至少在地面以上 2 格）并看向 at。 */
    private static void look(ServerPlayer player, ServerLevel level, Vec3 from, Vec3 at, boolean aboveGround) {
        level.getChunk((int) Math.floor(from.x) >> 4, (int) Math.floor(from.z) >> 4);
        double y = from.y;
        if (aboveGround) {
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(from.x), (int) Math.floor(from.z));
            y = Math.max(y, top + 2);
        }
        Vec3 d = at.subtract(from.x, y + 1.62, from.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        player.teleportTo(level, from.x, y, from.z, yaw, pitch);
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        viewPos = new Vec3(from.x, y, from.z);
        viewSeq++;
    }

    private static int probe(CommandContext<CommandSourceStack> c) {
        if (machineCenter == null) return 0;
        ServerLevel level = c.getSource().getLevel();
        AABB box = new AABB(machineCenter).inflate(220);
        int n = 0;
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, e -> e.hasCustomName())) {
            String line = String.format("%s at %.0f %.0f %.0f: health %.1f / %.1f", e.getCustomName().getString(), e.getX(), e.getY(), e.getZ(), e.getHealth(), e.getMaxHealth());
            CelestiaNailMod.LOG.info("Machine probe: {}", line);
            c.getSource().sendSuccess(() -> Component.literal(line), false);
            n++;
        }
        CelestiaNailMod.LOG.info("Machine probe: {} named entities alive", n);
        for (dev.celestianail.entity.CelestiaNailEntity nail : level.getEntitiesOfClass(dev.celestianail.entity.CelestiaNailEntity.class, box)) {
            String line = String.format("nail at %.1f %.1f %.1f state %d underground %s caveY %.1f hoverY %.1f ground %.1f disaster %d hasLanded %s",
                    nail.getX(), nail.getY(), nail.getZ(), nail.getState(), nail.isUnderground(), nail.caveY(), nail.hoverY(), nail.getGroundY(),
                    nail.getDisasterType(), nail.hasLanded());
            CelestiaNailMod.LOG.info("Machine probe: {}", line);
            c.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return n;
    }
}

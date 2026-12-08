package dev.celestianail.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 测试指令：
 * /celestianail spawn <complete|broken|reassembled> [pos]   不给坐标时刷在视线前方 25 格的地面上
 * /celestianail clear                                        删掉当前维度所有天钉
 */
public final class NailCommand {
    private static final Map<String, Integer> FORMS = Map.of(
            "complete", CelestiaNailEntity.FORM_COMPLETE,
            "broken", CelestiaNailEntity.FORM_BROKEN,
            "reassembled", CelestiaNailEntity.FORM_REASSEMBLED);

    private NailCommand() { }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("celestianail")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("spawn")
                        .then(Commands.argument("form", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(FORMS.keySet(), b))
                                .executes(c -> spawn(c, null))
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .executes(c -> spawn(c, Vec3Argument.getVec3(c, "pos"))))))
                .then(Commands.literal("clear").executes(NailCommand::clear))
                .then(Commands.literal("testscene").executes(NailCommand::testScene))
                .then(Commands.literal("testview")
                        .then(Commands.argument("view", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("overview", "crowns", "tips", "side", "glow"), b))
                                .executes(NailCommand::testView)))
                // 测试：把所有死亡提示、封禁 / 清场 / 缓降的提示打到聊天栏（封禁用一个假的离线玩家试一遍再解封；自己是房主，只会被"放过"）
                .then(Commands.literal("testtext").executes(NailCommand::testText))
                // 测试：从 (x, z) 往外绕圈找一块干的平地（40 格内没有水），记成打击点
                .then(Commands.literal("findland")
                        .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .executes(c -> findLand(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("strike")
                        .executes(c -> strike(c, null))
                        .then(Commands.literal("target").executes(c -> strikeTarget == null ? 0 : strike(c, strikeTarget)))
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .executes(c -> strike(c, Vec3Argument.getVec3(c, "pos")))))
                .then(Commands.literal("strike73")
                        .executes(c -> strike73(c, null, true))
                        .then(Commands.literal("nohand")
                                .executes(c -> strike73(c, null, false))
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .executes(c -> strike73(c, Vec3Argument.getVec3(c, "pos"), false))))
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .executes(c -> strike73(c, Vec3Argument.getVec3(c, "pos"), true))))
                .then(Commands.literal("teststrike").executes(NailCommand::testStrike))
                // 缓降打击（不管设置里选的哪种打击方式）：不给坐标就打玩家 +Z 80 格处
                .then(Commands.literal("descent")
                        .executes(c -> descent(c, null))
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .executes(c -> descent(c, Vec3Argument.getVec3(c, "pos")))))
                // 测试：在玩家 +Z 80 格处（或给定的 x z）摆一个假机器的壳子——高空平台（sky：地面以上 130 格，比悬浮的尖端高；skylow：60 格，比尖端低）/
                // 浅埋（shallow，地下约 30 格）/ 深埋（deep，地下约 70 格）——再用缓降打击去打它（会运转的真机器用 testmachine，见 MachineCommand）
                .then(Commands.literal("descentmachine")
                        .then(Commands.argument("where", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("sky", "skylow", "shallow", "deep"), b))
                                .executes(c -> testMachine(c, null, null))
                                .then(Commands.literal("target").executes(c -> strikeTarget == null ? 0
                                        : testMachine(c, (int) Math.floor(strikeTarget.x), (int) Math.floor(strikeTarget.z))))
                                .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                .executes(c -> testMachine(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x"),
                                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z")))))))
                // 设置（和设置面板里的一样，服务器上没有界面时用）：不给值就列出来
                .then(Commands.literal("config")
                        .executes(NailCommand::configList)
                        .then(Commands.argument("key", StringArgumentType.string())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(dev.celestianail.NailConfig.OPTIONS.stream().filter(o -> o.server).map(o -> o.key), b))
                                .executes(NailCommand::configList)
                                .then(Commands.argument("value", StringArgumentType.word())
                                        .suggests((c, b) -> {
                                            var o = dev.celestianail.NailConfig.option(StringArgumentType.getString(c, "key"));
                                            if (o == null) return b.buildFuture();
                                            return switch (o.kind) {
                                                case BOOL -> SharedSuggestionProvider.suggest(List.of("true", "false"), b);
                                                case ENUM -> SharedSuggestionProvider.suggest(java.util.Arrays.stream(o.values).map(Enum::name), b);
                                                case INT -> SharedSuggestionProvider.suggest(List.of(String.valueOf(o.min), "100", String.valueOf(o.max)), b);
                                            };
                                        })
                                        .executes(NailCommand::configSet))))
                // 测试"严打崩服机器"：在玩家 +Z 40 格处摆一台假的崩服机器（同一格堆 count 个矿车 / 盔甲架，或者塞满成书的箱子）
                .then(Commands.literal("testlag")
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("carts", "stands", "books"), b))
                                .executes(c -> testLag(c, 160))
                                .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 2000))
                                        .executes(c -> testLag(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"))))))
                // 录像用：先记下打击点（strikeview 的机位都相对它），镜头摆好了再用 strike 打下去
                .then(Commands.literal("settarget")
                        .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .executes(c -> {
                                            ServerLevel lv = c.getSource().getLevel();
                                            int tx = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x");
                                            int tz = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z");
                                            lv.getChunk(tx >> 4, tz >> 4);
                                            int ty = lv.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
                                            strikeTarget = new Vec3(tx + 0.5, ty, tz + 0.5);
                                            c.getSource().sendSuccess(() -> Component.literal("Strike target " + tx + " " + ty + " " + tz), false);
                                            return 1;
                                        }))))
                .then(Commands.literal("sanctify")
                        .then(Commands.literal("info").executes(c -> sanctify(c, 0, false)))
                        .then(Commands.literal("advance")
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0))
                                        .executes(c -> sanctify(c, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), false))))
                        .then(Commands.literal("set")
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0))
                                        .executes(c -> sanctify(c, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), true)))))
                .then(Commands.literal("disaster")
                        .then(Commands.literal("info").executes(c -> disaster(c, null, Double.NaN, false)))
                        .then(Commands.literal("set")
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("tornado", "blizzard", "rift", "none"), b))
                                        .executes(c -> disaster(c, StringArgumentType.getString(c, "type"), Double.NaN, false))))
                        .then(Commands.literal("advance")
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0))
                                        .executes(c -> disaster(c, null, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), false))))
                        .then(Commands.literal("at")
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-1200))
                                        .executes(c -> disaster(c, null, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), true))))
                        .then(Commands.literal("ignite").executes(NailCommand::disasterIgnite))
                        .then(Commands.literal("extinguish").executes(c -> { int n = dev.celestianail.disaster.DisasterServer.extinguish(c.getSource().getLevel());
                            c.getSource().sendSuccess(() -> Component.literal("Extinguished " + n + " fire(s)"), true); return 1; }))
                        .then(Commands.literal("burn")
                                .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 400))
                                        .executes(c -> { int n = dev.celestianail.disaster.DisasterServer.debugBurn(c.getSource().getLevel(),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"));
                                            c.getSource().sendSuccess(() -> Component.literal("Placed " + n + " fire(s) next to the tornado wall"), true); return 1; })))
                        .then(Commands.literal("bubble")
                                .then(Commands.argument("kind", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("opposite", "dusk", "storm", "race", "off"), b))
                                        .executes(c -> {
                                            String k = StringArgumentType.getString(c, "kind");
                                            int type = dev.celestianail.disaster.Rift.byName(k);
                                            if (type >= 0 && dev.celestianail.disaster.Rift.debugType < 0 && strikeTarget != null) dryBubbleSpot(c.getSource().getLevel(), strikeTarget);
                                            dev.celestianail.disaster.Rift.debugType = type;
                                            c.getSource().sendSuccess(() -> Component.literal(String.format(java.util.Locale.ROOT, "Rift test bubble: %s at %+.0f %+.0f",
                                                    k, dev.celestianail.disaster.Rift.debugDX, dev.celestianail.disaster.Rift.debugDZ)), true);
                                            return 1;
                                        })))
                        .then(Commands.literal("wrap").executes(c -> dev.celestianail.disaster.DisasterServer.debugWrap(c.getSource().getPlayerOrException()) ? 1 : 0)))
                .then(Commands.literal("testdisaster")
                        .then(Commands.argument("type", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("tornado", "blizzard", "rift"), b))
                                .executes(c -> testDisaster(c, 1200, false))
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-1200))
                                        .executes(c -> testDisaster(c, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), false))
                                        .then(Commands.literal("hover")
                                                .executes(c -> testDisaster(c, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds"), true))))))
                .then(Commands.literal("testcave")
                        .then(Commands.literal("tp").executes(NailCommand::testCaveTp))
                        .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .executes(c -> testCave(c, com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z"))))))
                .then(Commands.literal("testanomaly")
                        .executes(c -> testAnomaly(c, 9.0))
                        .then(Commands.argument("secondsAgo", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0))
                                .executes(c -> testAnomaly(c, com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "secondsAgo")))))
                .then(Commands.literal("strikeview")
                        .then(Commands.argument("view", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("far", "farlow", "farhigh", "zoomfar", "anomalymid", "anomalywide", "anomalycross", "anomalyuse", "anomalycrack", "below", "near", "crater", "descentfar", "descentmid", "descentground", "descentnear", "descentoblique", "descenttop", "descentbreak", "skyside", "skyclose", "burrowside", "cave", "powerside", "powertop", "descentcrown", "track", "activate", "rise", "riseclose", "ringbelow", "groundwide", "overview", "shake", "ringwide", "sanctmap", "sanctwide", "sanctground", "sanctouter",
                                        "stormfar", "stormmid", "stormnear", "stormeye", "stormground", "stormfield", "stormmap", "stormtop", "stormlake", "stormlakeup", "stormedge", "stormclose", "stormstand", "stormwall", "stormfire", "riftbubble", "riftinside", "riftedge", "rifteye", "stormfar0", "stormmid0", "stormnear0", "horizon"), b))
                                .executes(NailCommand::strikeView))));
    }

    /** 不给坐标时打在玩家视线前方 60 格的地面上。 */
    private static int strike(CommandContext<CommandSourceStack> ctx, Vec3 pos) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        if (pos == null) {
            Vec3 look = src.getEntity() != null ? src.getEntity().getLookAngle() : new Vec3(0, 0, 1);
            Vec3 flat = new Vec3(look.x, 0, look.z);
            flat = flat.lengthSqr() < 1e-6 ? new Vec3(0, 0, 1) : flat.normalize();
            pos = src.getPosition().add(flat.scale(60));
        }
        int x = (int) Math.floor(pos.x), z = (int) Math.floor(pos.z);
        // 先把那个区块加载好：没加载的区块读高度直接给世界最底层（-64），2026-11-23 自动测试刚传送过去就打，打出一个直通基岩的大坑
        level.getChunk(x >> 4, z >> 4);
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
        net.minecraft.world.entity.player.Player caster = src.getEntity() instanceof net.minecraft.world.entity.player.Player p ? p : null;
        dev.celestianail.strike.StrikeManager.start(level, strikeTarget, caster);
        src.sendSuccess(() -> Component.literal("Celestia strike called at " + x + " " + y + " " + z), true);
        return 1;
    }

    /** 7.3 新打击模式：不给坐标时打在玩家视线前方 60 格的地面上。 */
    private static int strike73(CommandContext<CommandSourceStack> ctx, Vec3 pos, boolean withHand) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        if (pos == null) {
            Vec3 look = src.getEntity() != null ? src.getEntity().getLookAngle() : new Vec3(0, 0, 1);
            Vec3 flat = new Vec3(look.x, 0, look.z);
            flat = flat.lengthSqr() < 1e-6 ? new Vec3(0, 0, 1) : flat.normalize();
            pos = src.getPosition().add(flat.scale(60));
        }
        int x = (int) Math.floor(pos.x), z = (int) Math.floor(pos.z);
        level.getChunk(x >> 4, z >> 4);
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
        net.minecraft.world.entity.player.Player caster = withHand && src.getEntity() instanceof net.minecraft.world.entity.player.Player p ? p : null;
        dev.celestianail.strike.Strike73Manager.start(level, strikeTarget, caster);
        src.sendSuccess(() -> Component.literal("Celestia 7.3 strike called at " + x + " " + y + " " + z), true);
        return 1;
    }

    public static Vec3 lastTarget() {
        return strikeTarget;
    }

    private static Vec3 strikeTarget;

    private static int testText(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        if (!(src.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)) return 0;
        java.util.List<net.minecraft.resources.ResourceKey<net.minecraft.world.damagesource.DamageType>> kinds = java.util.List.of(
                dev.celestianail.strike.NailDamage.IMPACT, dev.celestianail.strike.NailDamage.SHOCKWAVE, dev.celestianail.strike.NailDamage.CRUSH,
                dev.celestianail.strike.NailDamage.DESCENT_BLAST, dev.celestianail.strike.NailDamage.BURST, dev.celestianail.strike.NailDamage.FROST,
                dev.celestianail.strike.NailDamage.JUDGEMENT, dev.celestianail.disaster.DisasterServer.TORNADO_DAMAGE, dev.celestianail.sanct.SanctifiedEffect.DAMAGE);
        for (var k : kinds) {
            Component line = dev.celestianail.strike.NailDamage.source(level, k).getLocalizedDeathMessage(player);
            player.sendSystemMessage(line);
            CelestiaNailMod.LOG.info("testtext death {}: {}", k.location(), line.getString());
        }
        // 封禁：假的离线玩家（封了再解封），再拿自己试一次（房主不封）
        com.mojang.authlib.GameProfile fake = new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes("celestianail-lagtester".getBytes()), "lagtester");
        var r1 = dev.celestianail.attention.AttentionServer.banBuilder(level.getServer(), fake.getId(), fake);
        var entry = level.getServer().getPlayerList().getBans().get(fake);
        String reason = entry == null ? "(none)" : entry.getReason();
        level.getServer().getPlayerList().getBans().remove(fake);
        var r2 = dev.celestianail.attention.AttentionServer.banBuilder(level.getServer(), player.getUUID(), null);
        player.sendSystemMessage(Component.literal("[test] fake player: " + r1 + ", ban reason: " + reason + " (pardoned); you: " + r2).withStyle(net.minecraft.ChatFormatting.GRAY));
        player.sendSystemMessage(Component.translatable("message.celestianail.lag_banned_kick").withStyle(net.minecraft.ChatFormatting.GRAY));
        CelestiaNailMod.LOG.info("testtext ban: fake {} reason '{}', self {}", r1, reason, r2);
        return 1;
    }

    /** 测试用：现在记下的打击点（单人游戏里客户端的自动测试直接读）。 */
    public static Vec3 currentTarget() {
        return strikeTarget;
    }

    /** 从 (x0, z0) 往外绕圈（每 32 格一个点，最远 480 格）找一块 40 格内没有水的地，记成打击点。 */
    private static int findLand(CommandContext<CommandSourceStack> ctx, int x0, int z0) {
        ServerLevel level = ctx.getSource().getLevel();
        for (int ring = 0; ring <= 15; ring++) {
            int n = ring == 0 ? 1 : ring * 8;
            for (int i = 0; i < n; i++) {
                double a = i * Math.PI * 2 / n;
                int x = x0 + (int) Math.round(Math.cos(a) * ring * 32), z = z0 + (int) Math.round(Math.sin(a) * ring * 32);
                boolean dry = true;
                for (int k = 0; k < 13 && dry; k++) {
                    double b = k * Math.PI * 2 / 12, r = k == 12 ? 0 : 40;
                    int sx = x + (int) Math.round(Math.cos(b) * r), sz = z + (int) Math.round(Math.sin(b) * r);
                    level.getChunk(sx >> 4, sz >> 4);
                    int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, sx, sz);
                    var st = level.getBlockState(new net.minecraft.core.BlockPos(sx, top - 1, sz));
                    if (!st.getFluidState().isEmpty() || st.is(net.minecraft.tags.BlockTags.ICE)) dry = false;
                }
                if (!dry) continue;
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
                final int fx = x, fy = y, fz = z;
                CelestiaNailMod.LOG.info("findland {} {} -> {} {} {}", x0, z0, x, y, z);
                ctx.getSource().sendSuccess(() -> Component.literal("Dry land at " + fx + " " + fy + " " + fz), false);
                return 1;
            }
        }
        ctx.getSource().sendFailure(Component.literal("No dry land near " + x0 + " " + z0));
        return 0;
    }
    /** testmachine 摆的假机器的高度、缓降钻地时空腔中心的高度（strikeview 的 sky* / cave* 机位用）。 */
    private static double testMachineY = Double.NaN, testCaveY = Double.NaN;

    /**
     * 摆一台假机器再用缓降打击打它（不管设置里选的哪种打击方式）：
     * sky = 地面以上 130 格的平台（比悬浮的尖端高，天钉会穿过它）；skylow = 60 格（比尖端低，停稳时在机器那里大爆炸）；
     * shallow = 地下约 30 格的机房；deep = 地下约 70 格的机房。
     */
    private static int testMachine(CommandContext<CommandSourceStack> ctx, Integer px, Integer pz) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        String where = StringArgumentType.getString(ctx, "where");
        int x = px != null ? px : (int) Math.floor(src.getPosition().x), z = pz != null ? pz : (int) Math.floor(src.getPosition().z + 80);
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) level.getChunk((x >> 4) + dx, (z >> 4) + dz);
        int gy = dev.celestianail.strike.StrikePlan.naturalGround(level, x, z) + 1;
        int y0;
        net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos();
        net.minecraft.world.level.block.state.BlockState[] parts = {
                net.minecraft.world.level.block.Blocks.REDSTONE_BLOCK.defaultBlockState(), net.minecraft.world.level.block.Blocks.OBSERVER.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.PISTON.defaultBlockState(), net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState(),
                net.minecraft.world.level.block.Blocks.REDSTONE_LAMP.defaultBlockState(), net.minecraft.world.level.block.Blocks.SLIME_BLOCK.defaultBlockState()};
        java.util.Random rnd = new java.util.Random(x * 31L + z);
        int R = 13;
        if (where.startsWith("sky")) {
            y0 = gy + (where.equals("skylow") ? 60 : 130);
            for (int dx = -R; dx <= R; dx++)
                for (int dz = -R; dz <= R; dz++) {
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d > R + 0.5) continue;
                    level.setBlock(p.set(x + dx, y0, z + dz), net.minecraft.world.level.block.Blocks.SMOOTH_STONE.defaultBlockState(), 2);
                    if (d > R - 0.7) for (int k = 1; k <= 3; k++) level.setBlock(p.set(x + dx, y0 + k, z + dz), net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState(), 2);
                    else if ((dx + dz) % 3 == 0) level.setBlock(p.set(x + dx, y0 + 1, z + dz), parts[rnd.nextInt(parts.length)], 2);
                }
        } else {
            y0 = where.equals("deep") ? gy - 70 : gy - 30;
            y0 = Math.max(level.getMinBuildHeight() + 8, y0);
            for (int dx = -8; dx <= 8; dx++)
                for (int dz = -8; dz <= 8; dz++)
                    for (int dy = -1; dy <= 5; dy++) {
                        boolean wall = Math.abs(dx) == 8 || Math.abs(dz) == 8 || dy == -1 || dy == 5;
                        level.setBlock(p.set(x + dx, y0 + dy, z + dz), wall ? net.minecraft.world.level.block.Blocks.STONE_BRICKS.defaultBlockState()
                                : dy == 0 && (dx + dz) % 2 == 0 ? parts[rnd.nextInt(parts.length)] : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                    }
        }
        Vec3 centroid = new Vec3(x + 0.5, y0 + 2, z + 0.5);
        dev.celestianail.strike.StrikePlan plan = dev.celestianail.strike.StrikePlan.forMachine(level, centroid, y0, y0 + 4);
        strikeTarget = plan.target();
        testMachineY = centroid.y;
        testCaveY = plan.burrowCaveY(level.getMinBuildHeight());
        boolean ok = dev.celestianail.strike.DescentStrike.start(level, plan);
        src.sendSuccess(() -> Component.literal("Test machine (" + where + ") at " + x + " " + Math.round(centroid.y) + " " + z + ", ground " + gy + ": " + plan.mode()
                + (ok ? ", descent strike started" : ", descent impossible (too close to bedrock)")), true);
        return ok ? 1 : 0;
    }

    /** 缓降打击：不给坐标就打玩家 +Z 80 格处（和 teststrike 一样记下目标点，strikeview 的机位对着它）。 */
    private static int descent(CommandContext<CommandSourceStack> ctx, Vec3 pos) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        if (pos == null) pos = src.getPosition().add(0, 0, 80);
        int x = (int) Math.floor(pos.x), z = (int) Math.floor(pos.z);
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
        dev.celestianail.strike.DescentStrike.start(level, strikeTarget);
        src.sendSuccess(() -> Component.literal("Celestia descent strike over " + x + " " + y + " " + z), true);
        return 1;
    }

    private static int configList(CommandContext<CommandSourceStack> ctx) {
        String only = null;
        try { only = StringArgumentType.getString(ctx, "key"); } catch (IllegalArgumentException ignored) { }
        for (var o : dev.celestianail.NailConfig.OPTIONS) {
            if (!o.server || (only != null && !o.key.equals(only))) continue;
            String line = o.key + " = " + o.get() + (o.kind == dev.celestianail.NailConfig.Kind.INT ? " (" + o.min + ".." + o.max + ")" : "")
                    + (o.kind == dev.celestianail.NailConfig.Kind.ENUM ? " " + java.util.Arrays.toString(o.values) : "");
            ctx.getSource().sendSuccess(() -> Component.translatable(o.langKey()).append(": " + line), false);
        }
        return 1;
    }

    private static int configSet(CommandContext<CommandSourceStack> ctx) {
        var o = dev.celestianail.NailConfig.option(StringArgumentType.getString(ctx, "key"));
        String v = StringArgumentType.getString(ctx, "value");
        if (o == null || !o.server) { ctx.getSource().sendFailure(Component.literal("Unknown setting")); return 0; }
        if (!o.set(v)) { ctx.getSource().sendFailure(Component.literal("Invalid value: " + v)); return 0; }
        dev.celestianail.network.ConfigSyncPacket.broadcast(ctx.getSource().getServer());
        ctx.getSource().sendSuccess(() -> Component.translatable(o.langKey()).append(": " + o.key + " = " + o.get()), true);
        return 1;
    }

    /** 假的崩服机器：玩家 +Z 40 格处的地面上。carts / stands：同一格堆 count 个矿车 / 盔甲架；books：一排箱子塞满写满字的成书（约 count KB）。 */
    private static int testLag(CommandContext<CommandSourceStack> ctx, int count) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        String kind = StringArgumentType.getString(ctx, "kind");
        int x = (int) Math.floor(src.getPosition().x), z = (int) Math.floor(src.getPosition().z) + 40;
        level.getChunk(x >> 4, z >> 4);                  // 刚传送过来区块可能还没加载，高度图是空的（会把箱子放到世界底部）
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        switch (kind) {
            case "carts", "stands" -> {
                for (int i = 0; i < count; i++) {
                    net.minecraft.world.entity.Entity e = kind.equals("carts")
                            ? new net.minecraft.world.entity.vehicle.Minecart(level, x + 0.5, y, z + 0.5)
                            : new net.minecraft.world.entity.decoration.ArmorStand(level, x + 0.5, y, z + 0.5);
                    if (e instanceof net.minecraft.world.entity.decoration.ArmorStand as) as.setNoGravity(true);
                    level.addFreshEntity(e);
                }
            }
            case "books" -> {
                // 每本成书 50 页、每页 500 个字符，约 50 KB 的 NBT；一个箱子 27 本 ≈ 1.4 MB
                String page = "\"" + "x".repeat(500) + "\"";
                net.minecraft.world.item.ItemStack book = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WRITTEN_BOOK);
                net.minecraft.nbt.CompoundTag tag = book.getOrCreateTag();
                tag.putString("title", "lag"); tag.putString("author", "test");
                net.minecraft.nbt.ListTag pages = new net.minecraft.nbt.ListTag();
                for (int i = 0; i < 50; i++) pages.add(net.minecraft.nbt.StringTag.valueOf(page));
                tag.put("pages", pages);
                int books = Math.max(1, count / 50), chests = (books + 26) / 27;
                for (int c = 0; c < chests; c++) {
                    BlockPos p = new BlockPos(x + c, y, z);
                    level.setBlock(p, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState(), 3);
                    if (level.getBlockEntity(p) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest)
                        for (int i = 0; i < 27 && c * 27 + i < books; i++) chest.setItem(i, book.copy());
                }
                dev.celestianail.attention.MachineScanner.rescanAround(level, new BlockPos(x, y, z), 1);
            }
            default -> { src.sendFailure(Component.literal("kind: carts | stands | books")); return 0; }
        }
        src.sendSuccess(() -> Component.literal("Test lag machine (" + kind + " x" + count + ") at " + x + " " + y + " " + z), true);
        return 1;
    }

    /** 别的测试指令（MachineCommand）打下去以后，strikeview 的机位也对着它。 */
    public static void setStrikeTarget(Vec3 t) {
        strikeTarget = t;
    }

    /** 测试：在玩家 +Z 方向 80 格处召唤一次打击，并记下目标点。 */
    private static int testStrike(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        clear(ctx);
        int x = (int) Math.floor(src.getPosition().x), z = (int) Math.floor(src.getPosition().z) + 80;
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
        dev.celestianail.strike.StrikeManager.start(level, strikeTarget);
        return 1;
    }

    /**
     * 圣土化快进：advance 秒数 = 把这个维度里所有出现异象的天钉的异象开始时间往前挪（圣土块、荒漠化都跟着跳到那个阶段）；
     * set 秒数 = 直接设成异象已经过了这么久；info = 看现在到哪了。1 个游戏日 = 1200 秒。
     * 参考（天钉附近）：6 分钟开始枯萎，2 天干旱，5 天沙漠化，第 9–12 天变成白色荒漠；圣土块 5 天蔓延到 3000 格，荒漠化前沿 15 天推到 3000 格。
     */
    private static int sanctify(CommandContext<CommandSourceStack> ctx, double seconds, boolean absolute) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        int n = 0;
        double age = -1;
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof CelestiaNailEntity nail) || !nail.hasAnomaly()) continue;
            double now = nail.anomalySeconds(0);
            double shift = absolute ? seconds - now : seconds;
            if (Math.abs(shift) > 1e-3) nail.shiftAnomaly(Math.round(shift * 20));
            age = Math.max(age, nail.anomalySeconds(0));
            n++;
        }
        if (n == 0) {
            src.sendFailure(Component.translatable("message.celestianail.sanct_none"));
            return 0;
        }
        if (seconds > 0 || absolute) dev.celestianail.sanct.SanctifiedTerrain.invalidate(level);
        double a = age;
        String ageText = a >= 1200 ? String.format("%.2f 游戏日 (%.0f s)", a / 1200, a) : String.format("%.0f s", a);
        src.sendSuccess(() -> Component.translatable("message.celestianail.sanct_info", ageText,
                String.format("%.0f", dev.celestianail.sanct.SanctifiedZones.frontRadius(a, dev.celestianail.NailConfig.tuning().sanct())),
                String.format("%.0f", dev.celestianail.sanct.SanctifiedWorld.frontRadius(a, dev.celestianail.NailConfig.tuning().sanct()))), true);
        return n;
    }

    /**
     * 灾变（极端天气）：info = 看现在到哪了；set <种类> = 换一种（none = 不要）；advance 秒数 = 快进；at 秒数 = 直接设成"灾变已经开始了这么久"
     * （负数 = 还要等这么久才开始；落地后要过一个游戏日 = 1200 秒才开始）。作用于这个维度里所有落过地的天钉。
     * 参考（天钉附近）：0.75 天天气完全成形；沙漠化约 1 天开始出沙子、2.2 天全是沙；积雪约 1 天 1 格、3 天 3 格。
     */
    private static int disaster(CommandContext<CommandSourceStack> ctx, String type, double seconds, boolean absolute) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        int n = 0;
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof CelestiaNailEntity nail) || !nail.hasLanded()) continue;
            if (type != null) nail.setDisasterType(dev.celestianail.disaster.Disaster.byName(type));
            if (!Double.isNaN(seconds)) nail.setDisasterSeconds(absolute ? seconds : nail.disasterSeconds() + seconds);
            double t = nail.disasterSeconds();
            String name = dev.celestianail.disaster.Disaster.name(nail.getDisasterType());
            String when = t < 0 ? String.format("%.0f s 后开始", -t) : t >= 1200 ? String.format("已开始 %.2f 游戏日 (%.0f s)", t / 1200, t) : String.format("已开始 %.0f s", t);
            src.sendSuccess(() -> Component.translatable("message.celestianail.disaster_info",
                    Component.translatable("disaster.celestianail." + name), when,
                    String.format("%.0f", dev.celestianail.disaster.Disaster.frontRadius(t))), true);
            n++;
        }
        if (n == 0) {
            src.sendFailure(Component.translatable("message.celestianail.disaster_none"));
            return 0;
        }
        if (type != null || !Double.isNaN(seconds)) dev.celestianail.disaster.DisasterTerrain.invalidate(level);
        return n;
    }

    /** 测试：直接把龙卷风点着（火龙卷），烧 60 秒。 */
    private static int disasterIgnite(CommandContext<CommandSourceStack> ctx) {
        int n = 0;
        for (Entity e : ctx.getSource().getLevel().getAllEntities()) {
            if (e instanceof CelestiaNailEntity nail && nail.getDisasterType() == dev.celestianail.disaster.Disaster.TORNADO) { nail.setFireTicks(1200); n++; }
        }
        return n;
    }

    /**
     * 测试：把刚 teststrike 打下来、插在坑里的那根（没有就在玩家 +Z 方向 80 格处放一根悬浮的）设成指定的灾变，已经开始了 seconds 秒。
     * 加 hover = 让坑里那根直接变成悬浮（看龙卷风把悬浮的天钉包在里面）。
     */
    private static int testDisaster(CommandContext<CommandSourceStack> ctx, double seconds, boolean hover) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        int type = dev.celestianail.disaster.Disaster.byName(StringArgumentType.getString(ctx, "type"));
        if (type < 0) return 0;
        CelestiaNailEntity nail = null;
        if (strikeTarget != null) {
            for (Entity e : level.getAllEntities()) {
                if (e instanceof CelestiaNailEntity n && Math.hypot(n.getX() - strikeTarget.x, n.getZ() - strikeTarget.z) < 8) { nail = n; break; }
            }
        }
        if (nail == null) {
            clear(ctx);
            int x = (int) Math.floor(src.getPosition().x), z = (int) Math.floor(src.getPosition().z) + 80;
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
            nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
            if (nail == null) return 0;
            nail.moveTo(x + 0.5, y, z + 0.5, 0f, 0f);
            level.addFreshEntity(nail);
            nail.debugHover(y, -1);
        } else if (hover && nail.getState() == CelestiaNailEntity.STATE_EMBEDDED) {
            nail.debugHover(nail.getGroundY(), -1);
        }
        nail.setDisasterType(type);
        nail.setDisasterSeconds(seconds);
        dev.celestianail.disaster.DisasterTerrain.invalidate(level);
        src.sendSuccess(() -> Component.literal("Disaster " + dev.celestianail.disaster.Disaster.name(type) + " at t=" + seconds + " s"), true);
        return 1;
    }

    private static net.minecraft.core.BlockPos lastCave;

    /** 测试：在 (x, z) 这一列地面以下 7–11 格挖一个 9×5×9 的洞（检查圣土是立体的）。地面高度按服务器算，区块没加载会加载。 */
    private static int testCave(CommandContext<CommandSourceStack> ctx, int x, int z) {
        ServerLevel level = ctx.getSource().getLevel();
        int gy = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        for (int dx = -4; dx <= 4; dx++)
            for (int dz = -4; dz <= 4; dz++)
                for (int dy = 0; dy <= 4; dy++)
                    level.setBlock(new net.minecraft.core.BlockPos(x + dx, gy - 11 + dy, z + dz), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
        lastCave = new net.minecraft.core.BlockPos(x, gy - 11, z);
        CelestiaNailMod.LOG.info("testcave at {} {} {}", x, gy - 11, z);
        return 1;
    }

    private static int testCaveTp(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (lastCave == null) return 0;
        net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayerOrException();
        player.teleportTo(ctx.getSource().getLevel(), lastCave.getX() - 2.5, lastCave.getY(), lastCave.getZ() - 2.5, 30f, 12f);
        return 1;
    }

    /**
     * 测试：在玩家 +Z 方向 80 格处直接放一根已经悬浮的破损版，异象在 secondsAgo 秒前触发（默认 9 秒：圣土化区域马上开始冒出来）。
     * 省掉打击和升空，用来调圣土化区域；strikeview 的机位照样以这里为目标点。刚 teststrike 过的话改用坑里那根（见下）。
     */
    private static int testAnomaly(CommandContext<CommandSourceStack> ctx, double secondsAgo) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        // 刚打过一次（teststrike）的话，直接把插在坑里的那根变成悬浮 + 异象：有坑、周围树叶也被吹光了，和真实流程一样
        if (strikeTarget != null) {
            for (Entity e : level.getAllEntities()) {
                if (e instanceof CelestiaNailEntity n && (n.getState() == CelestiaNailEntity.STATE_EMBEDDED || n.getState() == CelestiaNailEntity.STATE_HOVERING)
                        && Math.hypot(n.getX() - strikeTarget.x, n.getZ() - strikeTarget.z) < 8) {
                    n.debugHover(n.getGroundY(), secondsAgo);
                    src.sendSuccess(() -> Component.literal("Embedded nail now hovering with anomaly"), true);
                    return 1;
                }
            }
        }
        clear(ctx);
        int x = (int) Math.floor(src.getPosition().x), z = (int) Math.floor(src.getPosition().z) + 80;
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        strikeTarget = new Vec3(x + 0.5, y, z + 0.5);
        CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
        if (nail == null) return 0;
        nail.moveTo(x + 0.5, y, z + 0.5, 0f, 0f);
        level.addFreshEntity(nail);
        nail.debugHover(y, secondsAgo);
        src.sendSuccess(() -> Component.literal("Hovering nail with anomaly at " + x + " " + y + " " + z), true);
        return 1;
    }

    /** 测试机位：far / farlow = 目标南边 320 格仰望（高 / 低）；below = 正下方仰望；near = 70 格外平视；crater = 坑上方俯视。 */
    private static int strikeView(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (strikeTarget == null) return 0;
        net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = ctx.getSource().getLevel();
        Vec3 t = strikeTarget;
        final double K = dev.celestianail.NailScale.S;   // 机位随天钉大小放大，构图不变
        switch (StringArgumentType.getString(ctx, "view")) {
            case "below" -> tpAbove(player, level, t.x + 6 * K, t.y + 3 * K, t.z - 6 * K, 0f, -88f);
            case "near" -> tpAbove(player, level, t.x, t.y + 12 * K, t.z - 70 * K, 0f, -10f);
            case "farlow" -> tpAbove(player, level, t.x, t.y + 40 * K, t.z - 320 * K, 0f, -14f);
            case "farhigh" -> tpAbove(player, level, t.x, t.y + 120 * K, t.z - 320 * K, 0f, -70f);
            case "zoomfar" -> tpAbove(player, level, t.x, t.y + 80 * K, t.z - 1100 * K, 0f, -50f);
            // 录像的开场远景：南边 1.8 公里、离地 60 格，地平线在画面下方，高空的星芒在上方三分之一（超视距模组画远处地形）
            case "horizon" -> tpAbove(player, level, t.x + 260, t.y + 60, t.z - 1800, 8.2f, -24f);
            // 天钉异象：悬浮天钉冠顶约 t.y+108，十字交叉点约 t.y+278，光针顶约 t.y+373
            case "anomalymid" -> tpAbove(player, level, t.x, t.y + 120 * K, t.z - 300 * K, 0f, -14f);
            case "anomalywide" -> tpAbove(player, level, t.x, t.y + 60 * K, t.z - 460 * K, 0f, -19f);
            case "anomalycross" -> tpAbove(player, level, t.x, t.y + 255 * K, t.z - 110 * K, 0f, -12f);
            case "anomalyuse" -> tpAbove(player, level, t.x, t.y + 86 * K, t.z - 42 * K, 0f, -3f);
            case "anomalycrack" -> tpAbove(player, level, t.x + 6 * K, t.y + 86 * K, t.z - 17 * K, -18f, -4f);
            case "crater" -> tpAbove(player, level, t.x, t.y + 48 * K, t.z - 62 * K, 0f, 36f);
            // 缓降打击：远处仰望高空出现的天钉 / 中景看降到一半 / 稍高处俯看地面一圈圈的爆炸 / 停稳碎裂（冠顶约 t.y + 140）
            case "descentfar" -> tpAbove(player, level, t.x + 40, t.y + 30, t.z - 380, 6f, -38f);
            case "descentmid" -> tpAbove(player, level, t.x + 30, t.y + 60, t.z - 260, 6f, -16f);
            case "descentground" -> tpAbove(player, level, t.x + 20, t.y + 110, t.z - 230, 5f, 14f);
            case "descentnear" -> tpAbove(player, level, t.x + 15, t.y + 40, t.z - 150, 5f, 4f);
            // 斜上方 / 正上方俯看（都在原版渲染距离以内：更远的地方是超视距模组的远景缓存，看不到刚炸出来的地形）
            case "descentoblique" -> player.teleportTo(level, t.x + 20, t.y + 85, t.z - 115, 6f, 30f);
            case "descenttop" -> player.teleportTo(level, t.x + 20, t.y + 125, t.z - 15, 0f, 90f);
            case "descentbreak" -> tpAbove(player, level, t.x + 25, t.y + 80, t.z - 230, 6f, -10f);
            // testmachine：高空平台的侧面 / 斜上方；钻地的孔口斜上方；空腔里面（看停在里面的天钉）
            // 动能打击威力对比：远处侧面看冲击波穹顶 / 正上方俯看坑（170 格高，原版渲染距离以内）
            case "powerside" -> tpAbove(player, level, t.x + 60, t.y + 120, t.z - 520, 7f, 8f);
            case "powertop" -> player.teleportTo(level, t.x, t.y + 170, t.z, 0f, 90f);
            // 缓降碎裂特写：冠部高度（悬浮尖端 + 冠部约 t.y + 140），90 格外平视
            case "descentcrown" -> player.teleportTo(level, t.x + 20, t.y + 140, t.z - 88, 13f, 2f);
            case "skyside" -> player.teleportTo(level, t.x + 20, (Double.isNaN(testMachineY) ? t.y + 130 : testMachineY) + 12, t.z - 95, 8f, -12f);
            case "skyclose" -> player.teleportTo(level, t.x + 15, (Double.isNaN(testMachineY) ? t.y + 130 : testMachineY) + 30, t.z - 70, 8f, 18f);
            case "burrowside" -> player.teleportTo(level, t.x + 15, t.y + 75, t.z - 60, 12f, 48f);
            case "cave" -> player.teleportTo(level, t.x + 26, (Double.isNaN(testCaveY) ? t.y - 60 : testCaveY) - 14, t.z - 6, 78f, -14f);
            // 跟拍要在云层上方：云层 2026-11 抬到了 y=260（ClientFlashLight.CLOUD_HEIGHT），原来的 t.y+150K 正好卡在云里，
            // 一块云挡在天钉前面像个白方块（用户以为天钉是半途才生成的）
            case "track" -> tpAbove(player, level, t.x, Math.max(t.y + 150 * K, 300), t.z - 170 * K, 0f, -60f);
            case "activate" -> tpAbove(player, level, t.x + 4.5 * K, t.y - 10 * K, t.z, 90f, 0f);
            case "rise" -> tpAbove(player, level, t.x + 30 * K, t.y + 40 * K, t.z - 92 * K, -18f, -10f);
            case "riseclose" -> tpAbove(player, level, t.x + 55 * K, t.y + 95 * K, t.z - 55 * K, 45f, 8f);
            case "shake" -> tpAbove(player, level, t.x + 18 * K, t.y - 4 * K, t.z, 90f, -6f);
            case "ringwide" -> tpAbove(player, level, t.x, t.y + 92 * K, t.z - 165 * K, 0f, 0f);
            case "groundwide" -> tpAbove(player, level, t.x, t.y + 30 * K, t.z - 110 * K, 0f, 12f);
            case "overview" -> tpAbove(player, level, t.x, t.y + 85 * K, t.z - 190 * K, 0f, 26f);
            case "sanctmap" -> player.teleportTo(level, t.x + 22 * K, t.y + 140 * K, t.z - 22 * K, 0f, 90f);   // 正上方俯视圣土化区域分布（稍微错开，别站在十字光柱里）
            case "sanctouter" -> tpAbove(player, level, t.x + 300 * K, t.y + 22 * K, t.z + 20 * K, 95f, 8f);   // 外圈（褪色的草木）往天钉方向看
            case "sanctground" -> tpAbove(player, level, t.x + 45 * K, t.y + 6 * K, t.z - 45 * K, 45f, 6f);
            case "sanctwide" -> tpAbove(player, level, t.x + 40 * K, t.y + 24 * K, t.z - 120 * K, 18f, 10f);
            case "ringbelow" -> tpAbove(player, level, t.x + 20 * K, t.y + 30 * K, t.z - 20 * K, 45f, -62f);
            // 灾变：远景（灾变范围外）/ 中景 / 近景 / 风眼里仰望 / 贴地平视 / 俯视 / 范围边缘往里看
            // 2026-11-15 龙卷风放大到地面半径 55、高 400 格，远中近三个机位跟着往外挪、往上仰（大雾 / 暴风雪也用这几个，照样看得全）
            case "stormfar" -> tpAbove(player, level, t.x, t.y + 90, t.z - 850, 0f, -15f);
            case "stormmid" -> tpAbove(player, level, t.x, t.y + 70, t.z - 460, 0f, -21f);
            case "stormnear" -> tpAbove(player, level, t.x, t.y + 24, t.z - 210, 0f, -28f);
            case "stormeye" -> tpAbove(player, level, t.x + 9, t.y + 4, t.z - 9, 45f, -66f);
            // 大雾的风眼里：离天钉 28 格、稍高一点，斜着往上看天钉和后面飞转的天
            case "rifteye" -> tpAbove(player, level, t.x, t.y + 14, t.z - 28, 0f, -38f);
            // 2026-11-15 以前的远 / 中 / 近机位：拍改前改后的对比图用（同一个位置看龙卷风变大了多少）
            case "stormfar0" -> tpAbove(player, level, t.x, t.y + 70, t.z - 560, 0f, -8f);
            case "stormmid0" -> tpAbove(player, level, t.x, t.y + 50, t.z - 300, 0f, -14f);
            case "stormnear0" -> tpAbove(player, level, t.x, t.y + 18, t.z - 135, 0f, -24f);
            case "stormground" -> tpAbove(player, level, t.x + 95, t.y + 3, t.z - 150, 30f, 2f);
            case "stormfield" -> tpAbove(player, level, t.x + 200, t.y + 8, t.z - 80, 68f, -12f);     // 坑外面的野地里，回头看龙卷风
            case "stormmap" -> player.teleportTo(level, t.x + 175, t.y + 140, t.z - 175, 45f, 40f);   // 斜着俯视（站在漏斗外面）
            case "stormtop" -> player.teleportTo(level, t.x, t.y + 235, t.z - 1, 0f, 90f);           // 正上方垂直往下看（看地表改造的整体形状）
            case "stormlake", "stormlakeup" -> {
                // 离天钉最近的一大片水面（水 / 冰 / 冰上的雪），站到它和天钉之间的岸上看过去；lakeup = 高处斜着往下看
                double[] lk = findLake(level, t.x, t.z);
                if (lk == null) { ctx.getSource().sendFailure(Component.literal("no lake near the nail")); return 0; }
                boolean upView = StringArgumentType.getString(ctx, "view").equals("stormlakeup");
                double dx = t.x - lk[0], dz = t.z - lk[1], dl = Math.max(1e-3, Math.hypot(dx, dz));
                double back = upView ? 34 : 15, hgt = upView ? 26 : 5;
                double cx = lk[0] + dx / dl * back, cz = lk[1] + dz / dl * back;
                int gy = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(cx), (int) Math.floor(cz));
                double cy = Math.max(gy, lk[2]) + hgt;
                float yaw = (float) (Math.toDegrees(Math.atan2(-(lk[0] - cx), lk[1] - cz)) + (upView ? 0 : 20));
                float pitch = (float) Math.toDegrees(Math.atan2(cy - lk[2], back)) * (upView ? 1f : 0.55f);
                player.teleportTo(level, cx, cy, cz, yaw, pitch);
                ctx.getSource().sendSuccess(() -> Component.literal(String.format(java.util.Locale.ROOT, "lake at %.0f %.0f %.0f", lk[0], lk[2], lk[1])), false);
            }
            // 风墙北边那堆测试火（disaster burn，中心在天钉北边 1.1 × 地面半径处）和后面的龙卷风一起拍：
            // 按火堆那儿真实的地面高度摆机位——站在火堆北边 34 格、偏西 12 格、高 24 格，往下看火堆、龙卷风的下半截在后面
            // （第一次按天钉的地面高度摆，火堆被坑沿的沙丘挡住了，录出来看不见火）
            case "stormfire" -> {
                double wallR = dev.celestianail.disaster.Tornado.radius(0.04, 1.0, dev.celestianail.NailConfig.tuning().tornadoWidth());
                int fx = (int) Math.floor(t.x), fz = (int) Math.floor(t.z - wallR * 1.1);
                level.getChunk(fx >> 4, fz >> 4);
                int fy = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fx, fz);
                // 机位旁边光秃秃的树干会挡住半边画面（2026-11-15 东边那个机位就被一根丛林树干挡了）：把机位周围 10 格内的树干、树叶拿掉
                int ex = fx - 12, ez = fz - 34;
                net.minecraft.core.BlockPos.MutableBlockPos q = new net.minecraft.core.BlockPos.MutableBlockPos();
                for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) for (int y = fy - 8; y <= fy + 45; y++) {
                    var st = level.getBlockState(q.set(ex + dx, y, ez + dz));
                    if (st.is(net.minecraft.tags.BlockTags.LOGS) || st.is(net.minecraft.tags.BlockTags.LEAVES))
                        level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                }
                tpAbove(player, level, ex + 0.5, fy + 24, ez + 0.5, -10.6f, 14f);
            }
            case "stormedge" -> tpAbove(player, level, t.x + 20, t.y + 12, t.z - 215, 5f, 2f);
            case "stormclose" -> tpAbove(player, level, t.x + 70, t.y - 30, t.z - 70, 45f, 14f);
            // 站在地上（不飞）：灾变里面 / 龙卷风的风墙上
            case "stormstand", "stormwall", "riftbubble", "riftinside", "riftedge" -> {
                String v = StringArgumentType.getString(ctx, "view");
                double x, z;
                float yaw, pitch = 0f;
                double bdx = dev.celestianail.disaster.Rift.debugDX, bdz = dev.celestianail.disaster.Rift.debugDZ, bl = Math.max(1e-3, Math.hypot(bdx, bdz));
                double ox = bdx / bl, oz = bdz / bl;           // 从天钉指向测试泡（往外）
                double bx = t.x + bdx, bz = t.z + bdz, br = dev.celestianail.disaster.Rift.DEBUG_R;
                switch (v) {
                    case "stormwall" -> { x = t.x + 54.5; z = t.z + 0.5; yaw = 90f; pitch = -20f; }        // 风墙上（地面半径 55）
                    // 测试用的时间碎片（Rift.debugType）：泡外 10 格处（远离天钉的一侧）回头看着它 / 泡里离中心 0.4 倍半径处往外看泡的另一头
                    case "riftbubble" -> { x = bx + ox * (br + 10); z = bz + oz * (br + 10); yaw = (float) Math.toDegrees(Math.atan2(ox, -oz)); pitch = -8f; }
                    case "riftinside" -> { x = bx - ox * br * 0.4; z = bz - oz * br * 0.4; yaw = (float) Math.toDegrees(Math.atan2(-ox, oz)); pitch = -10f; }
                    // 鬼打墙：天钉正北（−z）、浓雾边界往里 14 格，背对天钉站着（面朝北）。
                    // 那里是丛林，走两步就卡在树干和树叶上（2026-11-15 第一次测试一步都没走动），所以先铺两条平路：
                    // 这边从边界往里 18 格到往外 8 格，对面（被绕回去的地方）从边界往里 32 格到往外 8 格
                    case "riftedge" -> {
                        double wr = 0.62 * 380;
                        for (dev.celestianail.disaster.Disaster.Zone dz : dev.celestianail.disaster.DisasterServer.zones(level))
                            if (dz.type() == dev.celestianail.disaster.Disaster.RIFT) wr = dev.celestianail.disaster.Rift.wrapRadius(dz);
                        int ry = (int) Math.floor(t.y);
                        testRoad(level, t.x, t.z, -1, wr - 18, wr + 8, ry);
                        testRoad(level, t.x, t.z, 1, wr - 32, wr + 8, ry);
                        player.teleportTo(level, t.x + 0.5, ry + 0.1, t.z - wr + 14, 180f, 0f);
                        player.getAbilities().flying = false;
                        player.onUpdateAbilities();
                        return 1;
                    }
                    default -> { x = t.x + 70.5; z = t.z - 69.5; yaw = 45f; }
                }
                // 先把那块区块加载出来，否则高度图是空的，会传送到世界底下掉进虚空
                level.getChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z));
                player.teleportTo(level, x, y + 0.1, z, yaw, pitch);
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
                return 1;
            }
            default -> tpAbove(player, level, t.x, t.y + 40 * K, t.z - 320 * K, 0f, -42f);
        }
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        return 1;
    }

    /**
     * 测试泡放在哪：天钉周围 85 / 110 / 135 格、每 10° 一个候选，看候选点周围（半径 8 / 18 / 30 格一圈）有没有水（有就不要），
     * 地面起伏和头顶的树叶越少越好，挑最好的写进 Rift.debugDX / debugDZ。
     */
    private static void dryBubbleSpot(ServerLevel level, Vec3 t) {
        double best = -1e9;
        for (int a = 0; a < 36; a++) for (double rho : new double[]{85, 110, 135}) {
            double ang = a * Math.PI / 18, cx = t.x + Math.cos(ang) * rho, cz = t.z + Math.sin(ang) * rho;
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            double leaves = 0;
            boolean ok = true;
            for (int k = 0; k < 25 && ok; k++) {
                double rr = k == 0 ? 0 : k <= 8 ? 8 : k <= 16 ? 18 : 30, aa = k * 0.785;
                int x = (int) Math.floor(cx + Math.cos(aa) * rr), z = (int) Math.floor(cz + Math.sin(aa) * rr);
                level.getChunk(x >> 4, z >> 4);
                int g = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                int gl = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                if (!level.getBlockState(new net.minecraft.core.BlockPos(x, g - 1, z)).getFluidState().isEmpty()) ok = false;
                lo = Math.min(lo, g); hi = Math.max(hi, g);
                leaves += Math.min(12, gl - g);
            }
            if (!ok) continue;
            double score = -2.0 * (hi - lo) - 0.6 * leaves - 0.05 * rho;
            if (score > best) { best = score; dev.celestianail.disaster.Rift.debugDX = Math.cos(ang) * rho; dev.celestianail.disaster.Rift.debugDZ = Math.sin(ang) * rho; }
        }
    }

    /** 测试用的平路：天钉南北方向（dir = −1 往北 / +1 往南）r0–r1 格，3 格宽，路面在 y−1（草方块，下面垫土），路面以上 40 格清空。 */
    private static void testRoad(ServerLevel level, double cx, double cz, int dir, double r0, double r1, int y) {
        net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos();
        int x0 = (int) Math.floor(cx);
        for (int r = (int) Math.floor(r0); r <= (int) Math.ceil(r1); r++) {
            int z = (int) Math.floor(cz + dir * r);
            level.getChunk(x0 >> 4, z >> 4);
            for (int dx = -1; dx <= 1; dx++) {
                int x = x0 + dx;
                for (int k = 0; k < 40; k++) level.setBlock(p.set(x, y + k, z), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                level.setBlock(p.set(x, y - 1, z), net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                for (int k = 2; k < 8; k++) {
                    if (level.getBlockState(p.set(x, y - k, z)).isSolidRender(level, p)) break;
                    level.setBlock(p, net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(), 2);
                }
            }
        }
    }

    /** 天钉 40–200 格内离它最近的水面（水、冰、冰上不超过 3 格雪），而且周围 5 格见方大多也是水面（不是小水坑）：[x, z, 水面高度]，没有返回 null。 */
    private static double[] findLake(ServerLevel level, double ox, double oz) {
        for (int r = 40; r <= 200; r += 3) {
            int n = Math.max(24, (int) (2 * Math.PI * r / 3));
            for (int i = 0; i < n; i++) {
                double a = 2 * Math.PI * i / n;
                int x = (int) Math.floor(ox + Math.cos(a) * r), z = (int) Math.floor(oz + Math.sin(a) * r);
                int sy = lakeSurface(level, x, z);
                if (sy == Integer.MIN_VALUE) continue;
                int wet = 0;
                for (int ddx = -2; ddx <= 2; ddx += 2) for (int ddz = -2; ddz <= 2; ddz += 2) if (lakeSurface(level, x + ddx * 2, z + ddz * 2) == sy) wet++;
                if (wet >= 8) return new double[]{x + 0.5, z + 0.5, sy};
            }
        }
        return null;
    }

    private static int lakeSurface(ServerLevel level, int x, int z) {
        net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos(x, 0, z);
        if (!level.isLoaded(p)) return Integer.MIN_VALUE;
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        for (int k = 0; k < 4; k++, y--) {
            net.minecraft.world.level.block.state.BlockState s = level.getBlockState(p.setY(y));
            if (s.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.SNOW) || s.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW)) continue;
            return s.is(net.minecraft.world.level.block.Blocks.WATER) || s.is(net.minecraft.tags.BlockTags.ICE) ? y : Integer.MIN_VALUE;
        }
        return Integer.MIN_VALUE;
    }

    /** 测试机位：不低于那一列地面（含树叶）以上 2 格，免得落进树冠或山里。坑里的机位本来就在地面以上，不受影响。 */
    private static void tpAbove(net.minecraft.server.level.ServerPlayer player, ServerLevel level, double x, double y, double z, float yaw, float pitch) {
        int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z));
        player.teleportTo(level, x, Math.max(y, top + 2), z, yaw, pitch);
    }

    /** 测试场景原点（服务器端算好的地面高度）。 */
    private static net.minecraft.core.BlockPos sceneOrigin;

    /** 在玩家前方（+Z）45 格摆三根：+X 完整版、中间破损版、-X 破损版+碎片放回原位。高度按服务器端地面算。 */
    private static int testScene(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        clear(ctx);
        int ox = (int) Math.floor(src.getPosition().x);
        int oz = (int) Math.floor(src.getPosition().z) + 45;
        int oy = Integer.MIN_VALUE;
        int sp = (int) Math.round(18 * dev.celestianail.NailScale.S);
        int[][] layout = {{sp, CelestiaNailEntity.FORM_COMPLETE}, {0, CelestiaNailEntity.FORM_BROKEN}, {-sp, CelestiaNailEntity.FORM_REASSEMBLED}};
        for (int[] l : layout) {
            int x = ox + l[0];
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, oz);
            oy = Math.max(oy, y);
            CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
            if (nail == null) continue;
            nail.moveTo(x + 0.5, y, oz + 0.5, 0f, 0f);
            nail.setForm(l[1]);
            level.addFreshEntity(nail);
        }
        sceneOrigin = new net.minecraft.core.BlockPos(ox, oy, oz);
        src.sendSuccess(() -> Component.literal("Test scene at " + sceneOrigin.toShortString()), true);
        return 1;
    }

    private static int testView(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (sceneOrigin == null) testScene(ctx);
        net.minecraft.server.level.ServerPlayer player = ctx.getSource().getPlayerOrException();
        double x = sceneOrigin.getX() + 0.5, y = sceneOrigin.getY(), z = sceneOrigin.getZ() + 0.5;
        final double K = dev.celestianail.NailScale.S;
        String view = StringArgumentType.getString(ctx, "view");
        switch (view) {
            case "crowns" -> player.teleportTo(ctx.getSource().getLevel(), x, y + 32 * K, z - 30 * K, 0f, 4f);
            case "tips" -> player.teleportTo(ctx.getSource().getLevel(), x, y + 4 * K, z - 24 * K, 0f, -4f);
            case "side" -> player.teleportTo(ctx.getSource().getLevel(), x + 75 * K, y + 18 * K, z, 90f, -8f);
            case "glow" -> player.teleportTo(ctx.getSource().getLevel(), x + 40 * K, y + 12 * K, z - 40 * K, 45f, -6f);
            default -> player.teleportTo(ctx.getSource().getLevel(), x, y + 16 * K, z - 62 * K, 0f, -12f);
        }
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        return 1;
    }

    private static int spawn(CommandContext<CommandSourceStack> ctx, Vec3 pos) {
        CommandSourceStack src = ctx.getSource();
        String formName = StringArgumentType.getString(ctx, "form");
        Integer form = FORMS.get(formName);
        if (form == null) {
            src.sendFailure(Component.literal("Unknown form: " + formName));
            return 0;
        }
        ServerLevel level = src.getLevel();
        if (pos == null) {
            Vec3 eye = src.getPosition();
            Vec3 look = src.getEntity() != null ? src.getEntity().getLookAngle() : new Vec3(0, 0, 1);
            Vec3 flat = new Vec3(look.x, 0, look.z);
            flat = flat.lengthSqr() < 1e-6 ? new Vec3(0, 0, 1) : flat.normalize();
            Vec3 p = eye.add(flat.scale(25));
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    (int) Math.floor(p.x), (int) Math.floor(p.z));
            pos = new Vec3(p.x, y, p.z);
        }
        CelestiaNailEntity nail = CelestiaNailMod.CELESTIA_NAIL.get().create(level);
        if (nail == null) return 0;
        nail.moveTo(pos.x, pos.y, pos.z, 0f, 0f);
        nail.setForm(form);
        level.addFreshEntity(nail);
        Vec3 fp = pos;
        src.sendSuccess(() -> Component.literal(String.format("Spawned %s nail at %.1f %.1f %.1f", formName, fp.x, fp.y, fp.z)), true);
        return 1;
    }

    private static int clear(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        List<Entity> nails = new ArrayList<>();
        for (Entity e : level.getAllEntities()) if (e instanceof CelestiaNailEntity) nails.add(e);
        nails.forEach(Entity::discard);
        ctx.getSource().sendSuccess(() -> Component.literal("Removed " + nails.size() + " nail(s)"), true);
        return nails.size();
    }
}

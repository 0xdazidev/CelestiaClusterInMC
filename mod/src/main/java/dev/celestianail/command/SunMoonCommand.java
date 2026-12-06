package dev.celestianail.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.sunmoon.SunMoonLoot;
import dev.celestianail.sunmoon.SunMoonMatcher;
import dev.celestianail.sunmoon.SunMoonServer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 《日月前事》石板的测试指令（结果同时写进日志，开发服务器上的 FakePlayer 收不到消息）：
 * <pre>
 * /celestianail sunmoon recite &lt;文字&gt;         当成这个人在聊天里念，只算不掷骰：对上多少、新念到多少、累计多全、概率多少
 * /celestianail sunmoon reset                  清掉自己的念诵进度和冷却
 * /celestianail sunmoon loot &lt;表|all&gt; [次数]   在脚下放一个箱子，按战利品表真的生成 N 次，数出了几块石板（走的是原版开箱的那条路）
 * /celestianail sunmoon summon                 直接在自己附近招来一次（测试降临）
 * /celestianail sunmoon reload                 重新读 config/celestianail/sun_moon/ 里的原文
 * </pre>
 */
public final class SunMoonCommand {
    private SunMoonCommand() { }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("celestianail")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("sunmoon")
                        .then(Commands.literal("recite")
                                .then(Commands.argument("text", StringArgumentType.greedyString()).executes(SunMoonCommand::recite)))
                        .then(Commands.literal("reset").executes(c -> {
                            SunMoonServer.resetProgress(c.getSource().getPlayerOrException());
                            return say(c, "recital progress cleared");
                        }))
                        .then(Commands.literal("loot")
                                .then(Commands.argument("table", ResourceLocationArgument.id())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggestResource(SunMoonLoot.currentChances().keySet(), b))
                                        .executes(c -> loot(c, 1000))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 100000))
                                                .executes(c -> loot(c, IntegerArgumentType.getInteger(c, "count")))))
                                .then(Commands.literal("all")
                                        .executes(c -> lootAll(c, 1000))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 100000))
                                                .executes(c -> lootAll(c, IntegerArgumentType.getInteger(c, "count"))))))
                        .then(Commands.literal("summon").executes(c -> {
                            boolean ok = SunMoonServer.summon(c.getSource().getPlayerOrException(), "command");
                            return say(c, ok ? "descent summoned" : "not summoned (not in overworld, or a descent is already under way)");
                        }))
                        .then(Commands.literal("reload").executes(c -> {
                            SunMoonServer.reload();
                            SunMoonMatcher m = SunMoonServer.matcher();
                            return say(c, "reloaded: " + m.refCount() + " text(s) " + m.refNames() + ", " + m.groupCount() + " keyword group(s)");
                        }))));
    }

    private static int say(CommandContext<CommandSourceStack> c, String msg) {
        CelestiaNailMod.LOG.info("Sun-moon command: {}", msg);
        c.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int recite(CommandContext<CommandSourceStack> c) throws CommandSyntaxException {
        ServerPlayer p = c.getSource().getPlayerOrException();
        String text = StringArgumentType.getString(c, "text");
        SunMoonMatcher.Result r = SunMoonServer.recite(p, text, false);
        double chance = r.newCov() > 0 ? SunMoonServer.chance(r.newCov(), r.cov()) : 0;
        return say(c, String.format("recite [%s] matched %.1f, new %.2f%%, total %.1f%% -> chance %.4f%%",
                r.best(), r.matched(), r.newCov() * 100, r.cov() * 100, chance * 100));
    }

    private static int lootAll(CommandContext<CommandSourceStack> c, int n) throws CommandSyntaxException {
        Map<ResourceLocation, Double> chances = SunMoonLoot.currentChances();
        if (chances.isEmpty()) return say(c, "no loot modifier loaded");
        List<ResourceLocation> tables = new ArrayList<>(chances.keySet());
        tables.sort((a, b) -> Double.compare(chances.get(b), chances.get(a)));
        for (ResourceLocation t : tables) lootOne(c, t, n);
        return tables.size();
    }

    private static int loot(CommandContext<CommandSourceStack> c, int n) throws CommandSyntaxException {
        return lootOne(c, ResourceLocationArgument.getId(c, "table"), n);
    }

    /**
     * 在脚下放一个箱子，设好战利品表，unpackLootTable（和玩家第一次打开箱子同一条路），数石板，清空，重复 n 次。
     * 带探险家地图的表（沉船地图箱、水下遗迹）每开一次箱子都要搜一遍结构，几千次能把服务器卡死（2026-11-20 看门狗关服）：
     * 这几张改成不带坐标直接掷战利品表（地图函数没有坐标就不搜），修改器照样生效。
     */
    private static int lootOne(CommandContext<CommandSourceStack> c, ResourceLocation table, int n) {
        ServerLevel level = c.getSource().getLevel();
        if (table.getPath().contains("shipwreck_map") || table.getPath().contains("underwater_ruin")) {
            net.minecraft.world.level.storage.loot.LootTable lt = level.getServer().getLootData().getLootTable(table);
            int found = 0, stacks = 0;
            for (int i = 0; i < n; i++) {
                for (ItemStack st : lt.getRandomItems(new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                        .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.EMPTY))) {
                    stacks++;
                    if (st.is(CelestiaNailMod.SUN_MOON_SLATE.get())) found++;
                }
            }
            Double want = SunMoonLoot.currentChances().get(table);
            return say(c, String.format("loot %s x%d (rolled without position, no map search): %d slate(s) = %.2f%% (configured %s), %.1f stacks per roll",
                    table, n, found, 100.0 * found / n, want == null ? "none" : String.format("%.1f%%", want * 100), (double) stacks / n));
        }
        BlockPos pos = BlockPos.containing(c.getSource().getPosition()).below(2);
        BlockState old = level.getBlockState(pos);
        level.setBlock(pos, Blocks.CHEST.defaultBlockState(), 2);
        int found = 0, stacks = 0;
        if (level.getBlockEntity(pos) instanceof RandomizableContainerBlockEntity be) {
            for (int i = 0; i < n; i++) {
                be.setLootTable(table, level.getRandom().nextLong());
                be.unpackLootTable(null);
                for (int s = 0; s < be.getContainerSize(); s++) {
                    ItemStack st = be.getItem(s);
                    if (st.isEmpty()) continue;
                    stacks++;
                    if (st.is(CelestiaNailMod.SUN_MOON_SLATE.get())) found++;
                }
                be.clearContent();
            }
        }
        level.setBlock(pos, old, 2);
        Double want = SunMoonLoot.currentChances().get(table);
        return say(c, String.format("loot %s x%d: %d slate(s) = %.2f%% (configured %s), %.1f stacks per chest", table, n, found, 100.0 * found / n,
                want == null ? "none" : String.format("%.1f%%", want * 100), (double) stacks / n));
    }
}

package dev.celestianail.attention;

import com.mojang.authlib.GameProfile;
import dev.celestianail.CelestiaNailMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameType;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 校准注视值用（开发服务器，-Dcelestianail.calib=all|quick|名字）：把真实机器的投影一台台贴进世界跑一会，日志里记分数（2026-11-19）。
 * <p>
 * 带画面的开发客户端在屏幕锁着的时候一开窗口就崩（GLFW 枚举显示器），所以放在专用服务器上跑：放一个假玩家（FakePlayer，OP、创造模式）
 * 加进世界当"挂机的人"——区块按它加载，附近照常刷怪、作物照常随机刻生长；WorldEdit 指令（//schem load、//paste -e）也以它的身份执行。
 * 每台机器：假玩家过去 → 贴投影 / 搭测试机器 → 重扫区块 → 先评估一次清掉贴投影时的计数 → 假玩家去挂机点待 seconds 秒（每分钟自动评估）→ 再评估一次。
 * 日志里 "AUTOTEST calib begin/end 名字" 之间的 "Attention calib:" 行就是分数，tools/calib_report.py 汇总。跑完打印 "CALIB DONE" 并关服。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class ServerCalib {
    private static final String RAW = System.getProperty("celestianail.calib", "");
    /** live:名字 —— 不开"只算不涨"，注视值照常累积（验证新公式真的会涨；满了也不会打，每台跑完前清零）。 */
    private static final boolean LIVE = RAW.startsWith("live:");
    private static final String WHICH = LIVE ? RAW.substring(5) : RAW;

    /**
     * 一台要量的机器。schems：要贴的投影（run/config/worldedit/schematics/ 下的名字）和各自相对 (x, y, z) 的偏移；
     * size：整台的大小；afk：量分数时玩家待在哪（相对）；start：贴好后执行的指令（比如拨开关）；testmachine：不贴投影，改用 /celestianail testmachine；
     * tickSpeed：随机刻速度（甘蔗这类靠随机刻生长的机器，3 分钟里根本长不到下一次收割，就开 10 倍再量，汇总时按比例折回 3，见 tools/calib_report.py）。
     */
    public record Spec(String label, int x, int y, int z, String[] schems, int[][] offsets, int[] size, double[] afk, int seconds,
                       String start, String testmachine, int tickSpeed) { }

    private static Spec paste(String label, int x, int y, int z, String schem, int[] size, double[] afk, int seconds) {
        return paste(label, x, y, z, schem, size, afk, seconds, 3);
    }

    private static Spec paste(String label, int x, int y, int z, String schem, int[] size, double[] afk, int seconds, int tickSpeed) {
        return new Spec(label, x, y, z, new String[]{schem}, new int[][]{{0, 0, 0}}, size, afk, seconds, null, null, tickSpeed);
    }

    /** 要量的机器（自己搭的 + MineMev 上下载的真实机器，见 docs/DEV.md「校准」）。 */
    public static List<Spec> specs() {
        int X = 2000, Z = 29, D = 400;
        List<Spec> all = new ArrayList<>();
        // 自己搭的刷怪塔：3 层 19×19 黑暗刷怪层 + 水道 + 摔落；挂机点 y 200（地面、洞穴都在 128 格外）
        all.add(new Spec("self_mobfarm", X, 200, Z, new String[0], new int[0][], new int[]{21, 40, 21}, new double[]{0.5, 0, 0.5}, 300, null, "mobfarm", 3));
        // 自己搭的：原来的测试机器（侦测器时钟 + 粘性活塞 + 漏斗，2 列 × 3 层 × 16），搭在 +Z 80 格的地面上
        all.add(new Spec("self_clockarray", X + D, 120, Z, new String[0], new int[0][], new int[]{16, 8, 22}, new double[]{-10.5, 0, 70.5}, 90, null, "surface", 3));
        all.add(paste("cane_tower", X + 2 * D, 120, Z, "cane_tower", new int[]{36, 33, 37}, new double[]{18, 36, -8}, 420, 30));
        all.add(paste("iron_3k", X + 3 * D, 120, Z, "iron_3k", new int[]{53, 27, 54}, new double[]{26, 30, -8}, 240));
        all.add(paste("iron_9k", X + 4 * D, 120, Z, "iron_9k", new int[]{80, 23, 45}, new double[]{40, 26, -8}, 240));
        all.add(paste("mob_early", X + 5 * D, 200, Z, "mob_early", new int[]{45, 77, 45}, new double[]{22.5, 2, -4.5}, 300));
        all.add(paste("mob_sorter", X + 6 * D, 150, Z, "mob_sorter", new int[]{47, 147, 47}, new double[]{22.5, 6, -4.5}, 300));
        // 世界吞噬者：返回站和出发站中间隔 100 格（投影里两个站贴在一起），拨出发站的音符盒启动（音符盒上面压着朝下的侦测器）。
        // 它往 +Z 飞（离开返回站），挂机点放在前方 300 格：玩家不跟着走的话 2 分钟就飞出模拟距离（160 格）停下了（2026-11-19 试跑）
        int wx = X + 7 * D, wy = 100, wz = Z;
        all.add(new Spec("worldeater_red", wx, wy, wz, new String[]{"we_return", "we_outbound"}, new int[][]{{0, 0, 0}, {0, 0, 128}},
                new int[]{84, 88, 156}, new double[]{42, 95, 300}, 240,
                "setblock " + (wx + 81) + " " + (wy + 3) + " " + (wz + 128 + 25) + " minecraft:note_block[instrument=harp,note=1]", null, 3));
        all.add(paste("spruce_tnt_idle", X + 8 * D, 120, Z, "spruce_tnt", new int[]{26, 37, 23}, new double[]{13, 40, -8}, 60));
        all.add(paste("tree12_idle", X + 9 * D, 120, Z, "tree12", new int[]{27, 55, 19}, new double[]{13, 58, -8}, 60));
        all.add(paste("cane_450k", X + 10 * D, -63, Z, "cane_450k", new int[]{78, 379, 71}, new double[]{39, 330, -10}, 420, 30));
        return all;
    }

    public static List<Spec> select(String which) {
        List<Spec> all = specs(), run = new ArrayList<>();
        if (which.equals("quick")) { run.add(all.get(2)); run.add(all.get(7)); }
        else if (which.isEmpty() || which.equals("all")) run.addAll(all);
        else for (Spec c : all) for (String w : which.split(",")) if (c.label().contains(w)) { run.add(c); break; }
        return run;
    }

    // ---- 服务器上的时间表 ----

    private record Step(int at, Consumer<MinecraftServer> action) { }

    private static final List<Step> STEPS = new ArrayList<>();
    private static int tick = -1, next;
    private static Predicate<MinecraftServer> gate;
    private static String gateName;
    private static int gateWait;
    private static FakePlayer fake;

    private static void at(int t, Consumer<MinecraftServer> a) { STEPS.add(new Step(t, a)); }

    private static void waitFor(int t, String name, Predicate<MinecraftServer> cond) {
        at(t, s -> { gate = cond; gateName = name; gateWait = 0; });
    }

    private static void cmd(MinecraftServer s, String command) {
        CelestiaNailMod.LOG.info("AUTOTEST cmd: /{}", command);
        s.getCommands().performPrefixedCommand(fake.createCommandSourceStack(), command);
    }

    private static void moveTo(MinecraftServer s, double x, double y, double z) {
        ServerLevel level = s.overworld();
        fake.moveTo(x, y, z, 0f, 0f);
        level.getChunkSource().move(fake);
    }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (WHICH.isEmpty() || !event.getServer().isDedicatedServer()) return;
        MinecraftServer server = event.getServer();
        ServerLevel level = server.overworld();
        GameProfile gp = new GameProfile(UUID.fromString("c0ffee00-ca11-4b00-8000-000000000001"), "calib");
        server.getPlayerList().op(gp);
        fake = FakePlayerFactory.get(level, gp);
        fake.setGameMode(GameType.CREATIVE);
        fake.getAbilities().flying = true;
        fake.moveTo(2000, 150, 29, 0f, 0f);
        level.addNewPlayer(fake);
        CelestiaNailMod.LOG.info("CALIB start '{}': fake player in level, players now {}", WHICH, level.players().size());
        if (WHICH.equals("sunmoon")) { scheduleSunMoon(); return; }
        schedule(select(WHICH));
    }

    private static void schedule(List<Spec> run) {
        at(20, s -> {
            cmd(s, "difficulty normal");
            cmd(s, "time set 6000");
            cmd(s, "weather clear");
            cmd(s, "gamerule doDaylightCycle false");
            cmd(s, "gamerule doWeatherCycle false");
            cmd(s, "gamerule mobGriefing true");
            cmd(s, "gamerule doMobSpawning true");
            if (!LIVE) cmd(s, "celestianail attention dry on");
            // 开发服务器的 server.properties 里 spawn-monsters=false（刷怪塔一只怪都没有，2026-11-19），不改配置文件，这里直接打开；
            // 要放在 /difficulty 之后（改难度时服务器会按配置文件重设一遍）
            for (ServerLevel l : s.getAllLevels()) l.setSpawnSettings(true, true);
        });
        int t = 40;
        for (Spec c : run) t = one(t, c);
        at(t, s -> cmd(s, "celestianail attention dry off"));
        at(t + 5, s -> {
            CelestiaNailMod.LOG.info("CALIB DONE");
            s.halt(false);
        });
    }

    private static boolean chunkReady(MinecraftServer s, double x, double z) {
        return s.overworld().getChunkSource().getChunkNow((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4) != null;
    }

    private static int one(int t, Spec c) {
        at(t, s -> {
            CelestiaNailMod.LOG.info("AUTOTEST calib begin {}", c.label());
            cmd(s, "gamerule randomTickSpeed " + c.tickSpeed());
            CelestiaNailMod.LOG.info("AUTOTEST calib tickspeed {}", c.tickSpeed());
            moveTo(s, c.x() + 0.5, Math.max(c.y(), 100), c.z() + 0.5);
        });
        waitFor(t + 1, "calib arrive " + c.label(), s -> chunkReady(s, c.x(), c.z()));
        int u = t + 40;
        if (c.testmachine() != null) {
            at(u, s -> moveTo(s, c.x() + 0.5, c.y(), c.z() + 0.5));
            at(u + 10, s -> cmd(s, "celestianail testmachine " + c.testmachine()));
            u += 20;
        } else {
            for (int i = 0; i < c.schems().length; i++) {
                int[] o = c.offsets()[i];
                String name = c.schems()[i];
                at(u, s -> moveTo(s, c.x() + o[0] + 0.5, c.y() + o[1], c.z() + o[2] + 0.5));
                waitFor(u + 1, "paste spot " + name, s -> chunkReady(s, c.x() + o[0], c.z() + o[2]));
                at(u + 10, s -> cmd(s, "/schem load " + name));
                at(u + 20, s -> cmd(s, "//paste -e"));
                u += 40;
            }
        }
        // 先放到机器旁边，重扫区块；开关；等 8 秒（机器起步）后评估一次清掉计数，再去挂机点
        at(u + 10, s -> moveTo(s, c.x() + c.afk()[0], c.y() + c.afk()[1], c.z() + c.afk()[2]));
        at(u + 20, s -> cmd(s, "celestianail attention scan"));
        if (c.start() != null) at(u + 30, s -> cmd(s, c.start()));
        at(u + 190, s -> cmd(s, "celestianail attention evaluate"));
        int end = u + 190 + (LIVE ? Math.max(c.seconds(), 360) : c.seconds()) * 20;      // 实际累积要跑久一点（分数先平滑，5 分钟半衰期）
        at(end, s -> cmd(s, "celestianail attention evaluate"));
        at(end + 2, s -> {
            ServerLevel level = s.overworld();
            CelestiaNailMod.LOG.info(String.format(Locale.ROOT, "AUTOTEST calib fake at %.1f %.1f %.1f, entities near: %d",
                    fake.getX(), fake.getY(), fake.getZ(),
                    level.getEntities(fake, fake.getBoundingBox().inflate(128)).size()));
        });
        if (LIVE) at(end + 3, s -> cmd(s, "celestianail attention info"));
        at(end + 4, s -> CelestiaNailMod.LOG.info("AUTOTEST calib end {}", c.label()));
        return end + 10;
    }

    // ---- 《日月前事》石板自测（NAIL_CALIB=sunmoon ./calib_server.sh sunmoon）----

    private static void sm(MinecraftServer s, String label, String text) {
        CelestiaNailMod.LOG.info("SUNMOON TEST {}: {}", label, text);
        cmd(s, "celestianail sunmoon recite " + text);
    }

    /** 把一篇文字按句子切成不超过 maxLen 字的几段（聊天一条最多 256 字）。 */
    private static List<String> chunks(String text, int maxLen) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String sent : text.replace("\n", " ").split("(?<=[。！？；.!?;])")) {
            if (cur.length() + sent.length() > maxLen && cur.length() > 0) { out.add(cur.toString().strip()); cur.setLength(0); }
            cur.append(sent);
        }
        if (!cur.toString().isBlank()) out.add(cur.toString().strip());
        return out;
    }

    /** 当成同一个人一条条念，返回累计概率 1 − Π(1 − pᵢ)。 */
    private static double reciteAll(List<String> parts, String label) {
        dev.celestianail.sunmoon.SunMoonServer.resetProgress(fake);
        double miss = 1;
        int i = 0;
        for (String part : parts) {
            dev.celestianail.sunmoon.SunMoonMatcher.Result r = dev.celestianail.sunmoon.SunMoonServer.recite(fake, part, false);
            double p = r.newCov() > 0 ? dev.celestianail.sunmoon.SunMoonServer.chance(r.newCov(), r.cov()) : 0;
            miss *= 1 - p;
            i++;
            CelestiaNailMod.LOG.info(String.format(Locale.ROOT, "SUNMOON FULL %s #%d (%d chars): [%s] new %.2f%% total %.1f%% p %.3f%% cumulative %.2f%%",
                    label, i, part.length(), r.best(), r.newCov() * 100, r.cov() * 100, p * 100, (1 - miss) * 100));
        }
        CelestiaNailMod.LOG.info(String.format(Locale.ROOT, "SUNMOON FULL %s total: %d messages -> cumulative chance %.2f%%", label, parts.size(), (1 - miss) * 100));
        return 1 - miss;
    }

    private static void scheduleSunMoon() {
        int X = 1200, Z = 29;
        at(20, s -> {
            cmd(s, "difficulty normal");
            cmd(s, "time set 6000");
            cmd(s, "weather clear");
            cmd(s, "gamerule doDaylightCycle false");
            cmd(s, "gamerule mobGriefing true");
            moveTo(s, X + 0.5, 150, Z + 0.5);
        });
        waitFor(21, "sunmoon arrive", s -> chunkReady(s, X, Z));
        at(60, s -> {
            int h = s.overworld().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, X, Z);
            moveTo(s, X + 0.5, h, Z + 0.5);
            CelestiaNailMod.LOG.info("SUNMOON TEST surface y {}", h);
        });
        // 1. 箱子：每张表真的开 3000 次箱子
        at(80, s -> cmd(s, "celestianail sunmoon loot all 3000"));
        // 2. 念诵比对
        at(100, s -> {
            cmd(s, "celestianail sunmoon reset");
            sm(s, "A random chat", "今天挖到好多钻石了哈哈哈，晚上一起去下界吧");
            sm(s, "B builtin zh sentence", "王座之主被称作「原初的那一位」。它与统治旧世界的七位龙王开战");
            sm(s, "C same again", "王座之主被称作「原初的那一位」。它与统治旧世界的七位龙王开战");
            cmd(s, "celestianail sunmoon reset");
            sm(s, "D traditional", "王座之主被稱作「原初的那一位」。它與統治舊世界的七位龍王開戰");
            cmd(s, "celestianail sunmoon reset");
            sm(s, "E english", "Its master, the Primordial One, made war on the seven dragon sovereigns of the old world");
            sm(s, "E2 english, other case and punctuation", "its MASTER the primordial one -- made war on the Seven Dragon Sovereigns");
            cmd(s, "celestianail sunmoon reset");
            sm(s, "F names only", "听说卡伊洛斯和赫利俄斯都在渊下宫");
            sm(s, "G one name", "Kairos");
            sm(s, "H english chat", "I think the ark and the lotus story are cool");
            cmd(s, "celestianail sunmoon reset");
        });
        // 3. 把自带的转述从头到尾念一遍（中、英），以及只念前一半
        at(140, s -> {
            for (String lang : new String[]{"zh_cn", "en_us"}) {
                String text = dev.celestianail.sunmoon.SunMoonText.stripMarkup(dev.celestianail.sunmoon.SunMoonText.forLanguage(lang));
                List<String> parts = chunks(text, lang.equals("zh_cn") ? 100 : 230);
                reciteAll(parts, lang + " full");
                reciteAll(parts.subList(0, parts.size() / 2), lang + " half");
                reciteAll(parts.subList(0, 1), lang + " first message");
            }
            dev.celestianail.sunmoon.SunMoonServer.resetProgress(fake);
        });
        // 4. config 目录里放一篇"原文"：重新读进来以后能逐字认出来；测完删掉
        java.nio.file.Path variant = dev.celestianail.sunmoon.SunMoonText.configDir().resolve("selftest_variant.txt");
        at(160, s -> {
            try {
                java.nio.file.Files.createDirectories(variant.getParent());
                java.nio.file.Files.writeString(variant, "自测用的异文：渊下的灯火照着石阶，书记在门后数着盔甲的脚步声，一直数到天明。\n第二段：石阶尽头有一扇不肯打开的门。\n");
            } catch (java.io.IOException e) { CelestiaNailMod.LOG.error("write variant", e); }
            cmd(s, "celestianail sunmoon reload");
            sm(s, "I config variant", "书记在门后数着盔甲的脚步声，一直数到天明");
            try { java.nio.file.Files.deleteIfExists(variant); } catch (java.io.IOException ignored) { }
            cmd(s, "celestianail sunmoon reload");
            cmd(s, "celestianail sunmoon reset");
        });
        // 5. 读石板：认真读 30 秒 → 正常掷骰；马上再读 → 冷却；清掉冷却后 2 秒翻完 → 几乎不算读
        at(200, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST read: open, close after 30 s at 9/9"); dev.celestianail.sunmoon.SunMoonServer.onOpened(fake); });
        at(800, s -> dev.celestianail.sunmoon.SunMoonServer.onClosed(fake, 9, 9));
        at(810, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST read again right away (cooldown)"); dev.celestianail.sunmoon.SunMoonServer.onOpened(fake); });
        at(850, s -> dev.celestianail.sunmoon.SunMoonServer.onClosed(fake, 9, 9));
        at(860, s -> { cmd(s, "celestianail sunmoon reset"); CelestiaNailMod.LOG.info("SUNMOON TEST flip through 9 pages in 2 s"); dev.celestianail.sunmoon.SunMoonServer.onOpened(fake); });
        at(900, s -> dev.celestianail.sunmoon.SunMoonServer.onClosed(fake, 9, 9));
        at(905, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST read 3 of 9 pages slowly"); cmd(s, "celestianail sunmoon reset"); dev.celestianail.sunmoon.SunMoonServer.onOpened(fake); });
        at(1205, s -> dev.celestianail.sunmoon.SunMoonServer.onClosed(fake, 3, 9));
        // 6. 聊天整条路：发一条 ServerChatEvent，强制命中 → 降临（星芒 60 秒后打下去，地表）
        at(1220, s -> {
            cmd(s, "celestianail sunmoon reset");
            CelestiaNailMod.LOG.info("SUNMOON TEST chat event with forced hit");
            dev.celestianail.sunmoon.SunMoonServer.forceHit = true;
            String msg = "王座之主被称作「原初的那一位」。它与统治旧世界的七位龙王开战";
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.ServerChatEvent(fake, msg, net.minecraft.network.chat.Component.literal(msg)));
            dev.celestianail.sunmoon.SunMoonServer.forceHit = false;
        });
        at(1225, s -> CelestiaNailMod.LOG.info("SUNMOON TEST descent active: {}", AttentionServer.descentActive(s.overworld())));
        at(1230, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST second summon while one is under way"); cmd(s, "celestianail sunmoon summon"); });
        at(1240, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST chat during descent (should not roll)"); cmd(s, "celestianail sunmoon reset");
            String msg = "后来第二个王座从天外到来，像是创世的大战又打了一遍";
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.ServerChatEvent(fake, msg, net.minecraft.network.chat.Component.literal(msg))); });
        // 7. 地下：在 y = -30 招来 → 应该选贯穿（DEEP）
        int UX = 1800;
        at(2560, s -> moveTo(s, UX + 0.5, -30, Z + 0.5));
        waitFor(2561, "sunmoon underground", s -> chunkReady(s, UX, Z));
        at(2600, s -> { CelestiaNailMod.LOG.info("SUNMOON TEST underground summon at y -30"); cmd(s, "celestianail sunmoon summon"); });
        at(3960, s -> CelestiaNailMod.LOG.info("SUNMOON TEST last plan: {}", dev.celestianail.strike.StrikePlan.last() == null ? "none" : dev.celestianail.strike.StrikePlan.last().describe()));
        at(3980, s -> {
            CelestiaNailMod.LOG.info("CALIB DONE");
            s.halt(false);
        });
    }

    /** 服务器停下以后进程不会自己退出（WorldEdit、超视距模组留着非守护线程），校准跑完就直接退出进程。 */
    @SubscribeEvent
    public static void onStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        if (fake == null) return;
        Thread t = new Thread(() -> System.exit(0), "calib-exit");
        t.setDaemon(true);
        t.start();
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || STEPS.isEmpty() || fake == null) return;
        MinecraftServer s = event.getServer();
        if (gate != null) {
            boolean ok;
            try { ok = gate.test(s); } catch (RuntimeException e) { ok = false; }
            if (!ok && ++gateWait < 1200) return;
            CelestiaNailMod.LOG.info("AUTOTEST wait {}: {} after {} ticks", gateName, ok ? "ok" : "TIMEOUT", gateWait);
            gate = null;
        }
        tick++;
        if (tick == 0) STEPS.sort(java.util.Comparator.comparingInt(Step::at));
        while (next < STEPS.size() && STEPS.get(next).at() <= tick) {
            try {
                STEPS.get(next).action().accept(s);
            } catch (Exception ex) {
                CelestiaNailMod.LOG.error("CALIB step failed", ex);
            }
            next++;
        }
    }

    private ServerCalib() { }
}

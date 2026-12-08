package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import dev.celestianail.sanct.SanctifiedZones;

/**
 * 开发用自动测试（只有 -Dcelestianail.autotest=true 时启用）：进世界后自动刷天钉、移动镜头、截图到 run/screenshots/。
 * 截图文件名以 nail_ 开头，脚本跑完在日志里打印 "AUTOTEST DONE"。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class DevAutoTest {
    /** true / scene：三根并排的静态场景；strike：一次完整的召唤倒数。 */
    private static final String MODE = System.getProperty("celestianail.autotest", "false");
    private static final boolean ENABLED = !MODE.equals("false");
    private static final List<Step> STEPS = new ArrayList<>();
    private static int tick = -1;
    private static int permWait = 0;
    private static int next = 0;
    /** 不为空时计时暂停，直到条件满足（或等满 60 秒），用来等服务器那边的事（比如天钉落地）真正发生。 */
    private static java.util.function.Predicate<Minecraft> gate;
    private static String gateName;
    private static int gateWait;

    private record Step(int at, Consumer<Minecraft> action) { }

    private static void waitFor(int t, String name, java.util.function.Predicate<Minecraft> cond) {
        at(t, mc -> { gate = cond; gateName = name; gateWait = 0; });
    }

    private DevAutoTest() { }

    private static void at(int t, Consumer<Minecraft> a) {
        STEPS.add(new Step(t, a));
    }

    private static void cmd(Minecraft mc, String command) {
        CelestiaNailMod.LOG.info("AUTOTEST cmd: /{}", command);
        mc.player.connection.sendCommand(command);
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "nail_" + name + ".png", mc.getMainRenderTarget(),
                msg -> CelestiaNailMod.LOG.info("AUTOTEST screenshot {}: {}", name, msg.getString()));
    }

    static {
        if (MODE.equals("strike")) strikeScenario();
        else if (MODE.equals("video")) videoScenario();
        else if (MODE.equals("rise")) riseScenario(false);
        else if (MODE.equals("impact")) impactScenario(false);
        else if (MODE.equals("night")) impactScenario(true);
        else if (MODE.equals("showday")) showcase(false);
        else if (MODE.equals("shownight")) showcase(true);
        else if (MODE.equals("risevideo")) riseScenario(true);
        else if (MODE.equals("glow")) glowScenario();
        else if (MODE.equals("nightrise")) riseScenario(false, true);
        else if (MODE.equals("zoom")) zoomScenario(false);
        else if (MODE.equals("anomaly")) anomalyScenario(false);
        else if (MODE.equals("anomalynight")) anomalyScenario(true);
        else if (MODE.equals("anomalyshader")) anomalyShaderScenario();
        else if (MODE.equals("zoomnight")) zoomScenario(true);
        else if (MODE.equals("sanct")) sanctScenario(false);
        else if (MODE.equals("lens")) lensScenario();
        else if (MODE.equals("sanctnight")) sanctScenario(true);
        else if (MODE.equals("sanctfx")) sanctFxScenario();
        else if (MODE.equals("tornado")) tornadoScenario();
        else if (MODE.equals("tornadocmp")) tornadoCmpScenario();
        else if (MODE.equals("blizzard")) blizzardScenario();
        else if (MODE.equals("snowdebug")) snowDebugScenario();
        else if (MODE.equals("rift")) riftScenario();
        else if (MODE.equals("reeltest")) reelTestScenario();
        else if (MODE.equals("dhpregen")) dhPregenScenario();
        else if (MODE.equals("reel_strike")) reelStrike();
        else if (MODE.equals("reel_tornado")) reelTornado();
        else if (MODE.equals("reel_blizzard")) reelBlizzard();
        else if (MODE.equals("reel_rift")) reelRift();
        else if (MODE.equals("reel_sanct")) reelSanct();
        else if (MODE.equals("machinedeep")) machineDeepScenario();
        else if (MODE.equals("machinemodes")) machineModesScenario();
        else if (MODE.startsWith("machinecalib")) machineCalibScenario(MODE.substring("machinecalib".length()));
        else if (MODE.equals("slate")) slateScenario();
        else if (MODE.equals("slatepages")) slatePagesScenario();
        else if (MODE.equals("reel_machine")) reelMachine();
        else if (MODE.startsWith("voidtest")) voidTestScenario();
        else if (MODE.equals("reel_read")) reelSummon(false);
        else if (MODE.equals("reel_chat")) reelSummon(true);
        else if (MODE.equals("blocky")) blockyScenario();
        else if (MODE.equals("descent")) descentScenario(false);
        else if (MODE.equals("descentnight")) descentScenario(true);
        else if (MODE.equals("lagtest")) lagScenario();
        else if (MODE.equals("descentreel")) descentReel();
        else if (MODE.equals("power")) powerScenario();
        else if (MODE.startsWith("mdescent_")) machineDescentScenario(MODE.substring("mdescent_".length()));
        else if (MODE.equals("tornadosize")) tornadoSizeScenario();
        else if (MODE.equals("descentburst")) descentBurstScenario();
        else if (MODE.equals("texttest")) textScenario();
        else if (MODE.equals("craterfix")) craterFixScenario();
        else if (MODE.equals("nailcost")) nailCostScenario();
        else if (MODE.equals("perf")) perfScenario();
        else if (MODE.equals("strike73")) strike73Scenario();
        else if (MODE.equals("reel_strike73")) reelStrike73Scenario(false);
        else if (MODE.equals("reel_strike73_day")) reelStrike73Scenario(true);
        else sceneScenario();
    }

    // ---- 录像（DevRecorder：游戏里直接读画面编码，run/recordings/<名字>.mp4） ----

    private static void rec(int t, String name) {
        at(t, mc -> DevRecorder.start(name, REC_FPS));
    }

    private static void recStop(int t) {
        at(t, mc -> DevRecorder.stop());
    }

    /** 录像帧率：读画面像素很贵，录的时候游戏只剩 45–50 帧，60 帧输出会夹着重复帧（一卡一卡），30 帧每帧都是新画面。 */
    private static final int REC_FPS = Integer.getInteger("celestianail.recfps", 30);

    /**
     * 录像前的准备：隐藏界面和聊天、关掉指令回显。总音量设成 0.0001（-80 dB，听不见）而不是 0：总音量为 0 时原版根本不创建声音
     * （2026-11-14 实测，声音日志里一个都没有），DevRecorder 就记不下来做离线配音了。
     */
    private static void recSetup(Minecraft mc) {
        mc.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).set(1.0e-4);
        mc.options.hideGui = false;                 // 望远镜、冲击帧这些覆盖层要 GUI 开着才画；快捷栏、准星、手由 DevRecorder.hud 去掉
        DevRecorder.hud = 1;
        mc.options.guiScale().set(3);
        mc.resizeDisplay();
        mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN);
        cmd(mc, "gamerule sendCommandFeedback false");
        cmd(mc, "gamerule commandBlockOutput false");
        CelestiaNailMod.LOG.info("AUTOTEST rec setup: framebuffer {}x{}", mc.getMainRenderTarget().width, mc.getMainRenderTarget().height);
    }

    /** 录像功能自检：远处看一次打击（录两段），日志里有每段的游戏帧率、丢帧、重复帧。 */
    private static void reelTestScenario() {
        int s0 = 101;
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            recSetup(mc);
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
        });
        at(60, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 - 1, mc -> cmd(mc, "celestianail teststrike"));
        at(s0 + 1, mc -> cmd(mc, "celestianail strikeview far"));
        rec(s0 + 2, "test_far");
        at(s0 + 150, mc -> cmd(mc, "celestianail strikeview track"));
        at(s0 + 152, mc -> tracking = true);
        recStop(s0 + 149);
        rec(s0 + 153, "test_track");
        at(s0 + 199, mc -> { tracking = false; cmd(mc, "celestianail strikeview farlow"); });
        recStop(s0 + 330);
        done(s0 + 335);
    }

    /**
     * 超视距（Distant Horizons）预生成：以打击点（出生点北边 80 格）为中心生成半径 128 区块的远景，然后正常退出（存好 DH 的数据库），
     * 再由脚本把 saves/nailtest/data/DistantHorizons.sqlite 拷进测试世界模板。外面建了 run/.autotest_stop 文件就退出。
     */
    private static void dhPregenScenario() {
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 49.5 180 109.5");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
        });
        at(40, mc -> cmd(mc, "dh pregen start minecraft:overworld 49 110 128"));
        for (int k = 1; k <= 1200; k++) {
            int t = 40 + k * 100;
            at(t, mc -> {
                CelestiaNailMod.LOG.info("AUTOTEST pregen alive fps {}", mc.getFps());
                if (new java.io.File(mc.gameDirectory, ".autotest_stop").exists()) {
                    CelestiaNailMod.LOG.info("AUTOTEST pregen stop requested");
                    cmd(mc, "dh pregen status");
                    mc.stop();
                }
            });
        }
    }

    // ---- 展示录像（reel_*）：每段一个场景，每个镜头录成 run/recordings/<名字>.mp4，名字按出片顺序；
    //      剪辑脚本 tools/dev/make_reel.py 按名字配字幕、拼成一条。打击只在 reel_strike 里拍，灾变和圣土那几段的打击不录（去掉重复）。

    /** 镜头慢慢转：每秒转 yawRate / pitchRate 度（从开始转的那一帧的朝向算起）；两个都是 0 = 停。 */
    private static volatile float[] pan;
    private static long panStart;
    private static float panYaw0, panPitch0;

    private static void pan(int t, float yawRate, float pitchRate) {
        at(t, mc -> {
            panStart = 0;
            if (yawRate == 0 && pitchRate == 0) { pan = null; return; }
            lockRot = null;
            pan = new float[]{yawRate, pitchRate};
        });
    }

    /** 一个镜头：t 切机位（view 为 null 就不切），settle tick 后开始录 dur tick，录的时候每秒转 yawRate 度。返回结束的 tick。 */
    private static int shotClip(int t, String view, String name, int settle, int dur, float yawRate) {
        if (view != null) view(t, view);
        if (yawRate != 0) pan(t + settle - 2, yawRate, 0);
        rec(t + settle, name);
        recStop(t + settle + dur);
        if (yawRate != 0) pan(t + settle + dur, 0, 0);
        return t + settle + dur;
    }

    /**
     * 天钉降落（连续的一次打击，按时间顺序切机位，不重复）：
     * 1.8 公里外的地平线远景（星芒出现、变大）→ 同一处举望远镜（天钉裹在强光里）→ 云层上方跟拍（冲出光团、音障、猛扎）
     * → 南边 320 格低角度看命中（冲击波穹顶、凝结云、尘烟）→ 近处看坑、火点、吹光的树 → 坑边看插在坑里的天钉。
     */
    private static void reelStrike() {
        int s0 = 420;                                   // 打击开始的 tick
        at(30, mc -> {
            recSetup(mc);
            // 上午：太阳在东边。正午太阳在头顶，跟拍仰头看天钉时原版太阳（一个白方块）正好在天钉上面，像一块白板
            cmd(mc, "time set 3000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick true");
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:spyglass");
        });
        at(36, mc -> cmd(mc, "celestianail settarget 49 109"));
        // 打击点和几个近处机位（跟拍、低角度、坑边）的区块一直加载着，镜头从 1.8 公里外切回来时不用现等
        at(38, mc -> {
            cmd(mc, "forceload add -47 13 145 205");
            cmd(mc, "forceload add -47 -163 145 12");
            cmd(mc, "forceload add -47 -339 145 -164");
        });
        view(44, "horizon");
        at(s0 - 1, mc -> {
            cmd(mc, "celestianail strike 49 0 109");
            CelestiaNailMod.LOG.info("AUTOTEST reel strike start {}", mc.level.getGameTime());
        });
        rec(s0 - 12, "a01_horizon");
        recStop(s0 + 92);
        // 举望远镜：镜头每帧对准天钉
        at(s0 + 90, mc -> tracking = true);
        at(s0 + 92, mc -> mc.options.keyUse.setDown(true));
        // 望远镜视线正好穿过云层（离镜头约 170 格处），放大后一块块原版云挡在前面：这一个镜头先关掉云
        at(s0 + 96, mc -> mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF));
        rec(s0 + 100, "a02_spyglass");
        recStop(s0 + 147);
        at(s0 + 146, mc -> {
            mc.options.keyUse.setDown(false);
            mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.FANCY);
            cmd(mc, "celestianail strikeview track");
        });
        rec(s0 + 151, "a03_track");
        recStop(s0 + 188);
        // 命中前 0.6 秒切到低角度机位（传送要几个 tick 才到），命中那一刻画面已经在这儿了
        at(s0 + 188, mc -> { tracking = false; cmd(mc, "celestianail strikeview farlow"); });
        rec(s0 + 196, "a04_impact");
        recStop(s0 + 335);
        shotClip(s0 + 336, "groundwide", "a05_aftermath", 4, 126, 0.8f);
        shotClip(s0 + 468, "crater", "a06_crater", 6, 100, 0f);
        done(s0 + 580);
    }

    /** 录像版的灾变开场：打一次（不录）、等天钉插进坑里、设灾变，界面换成录像用的。 */
    private static void reelStorm(String type, double seconds, boolean hover) {
        stormSetup(type, seconds, hover);
        at(31, mc -> {
            recSetup(mc);
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule doFireTick false");
        });
        // 真实流程里灾变在落地一天后才开始，砸出来的火早灭了：每种灾变开拍前都把天钉周围的火清掉
        // （disaster extinguish 只管龙卷风、只清 80 格内；doFireTick 关着，岩浆块也不会再点火）
        at(303, mc -> clearFires(mc, 220));
        at(330, mc -> clearFires(mc, 220));     // 第一个镜头（302 切过去）已经在天钉附近，区块都加载了
        at(366, mc -> clearFires(mc, 220));
    }

    /** 把天钉周围 r 格内地表附近的火全清掉（问本地服务器，在服务器线程上做）。 */
    private static void clearFires(Minecraft mc, int r) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        server.execute(() -> {
            var level = server.overworld();
            dev.celestianail.entity.CelestiaNailEntity nail = null;
            for (net.minecraft.world.entity.Entity e : level.getAllEntities())
                if (e instanceof dev.celestianail.entity.CelestiaNailEntity n) { nail = n; break; }
            if (nail == null) return;
            int cx = (int) Math.floor(nail.getX()), cz = (int) Math.floor(nail.getZ()), n = 0;
            net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos();
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                // 只清已加载的区块（强制加载几百个区块会让服务器卡住一阵，后面的指令全被推迟）；所以要等镜头先到天钉附近再清
                if (level.getChunkSource().getChunkNow((cx + dx) >> 4, (cz + dz) >> 4) == null) continue;
                int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, cx + dx, cz + dz);
                for (int y = top + 1; y > top - 30; y--)
                    if (level.getBlockState(p.set(cx + dx, y, cz + dz)).is(net.minecraft.tags.BlockTags.FIRE)) {
                        level.setBlock(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                        n++;
                    }
            }
            CelestiaNailMod.LOG.info("AUTOTEST cleared {} fire blocks", n);
        });
    }

    /**
     * 龙卷风 + 沙尘暴：阶段一 乌云聚集 → 阶段二 漏斗云往下伸 → 阶段三 成形（远 / 近 / 沙尘暴里 / 风眼里）
     * → 阶段四 沙漠化（第 3 天、第 6 天）→ 玩法：站到风墙上被卷起来 → 风墙边点一小堆火（点不着）→ 烧一大片（点成火龙卷）→ 火龙卷（白天 / 夜里）。
     * 2026-11-15 龙卷风放大、火龙卷改成要大火以后重录。
     */
    private static void reelTornado() {
        reelStorm("tornado", 200, true);
        int t = shotClip(340, "stormmid", "b01_clouds", 50, 100, 1.2f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 450"));
        t = shotClip(t + 4, null, "b02_funnel", 60, 100, 1.2f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 900"));
        t = shotClip(t + 4, "stormfar", "b03_far", 80, 110, 0.8f);
        // 近景和沙尘暴里这两个机位旁边的区块，开拍前的几次清火时还没加载，砸坑留下的火还在（2026-11-15 录出来画面里有零星火苗）：到了以后再清一次
        at(t + 30, mc -> clearFires(mc, 260));
        t = shotClip(t + 3, "stormnear", "b04_near", 60, 110, 1.5f);
        at(t + 30, mc -> clearFires(mc, 260));
        t = shotClip(t + 3, "stormground", "b05_sandstorm", 60, 110, 2f);
        t = shotClip(t + 3, "stormeye", "b06_eye", 50, 100, 6f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 3600"));
        t = shotClip(t + 5, "stormfield", "b07_day3", 190, 110, 1f);
        t = shotClip(t + 3, "stormmap", "b08_day3_map", 50, 90, 0f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 7200"));
        t = shotClip(t + 5, "stormfield", "b09_day6", 190, 100, 1f);
        // 生存模式站到风墙上被卷起来（在点火之前拍：火龙卷时人会着火，第一人称的火焰挡住半个画面）
        int w = t + 5;
        at(w, mc -> {
            cmd(mc, "gamemode survival");
            cmd(mc, "effect give @s minecraft:fire_resistance 60 0 true");
            cmd(mc, "effect give @s minecraft:resistance 60 4 true");      // 被甩出去会摔死（死亡画面进了录像），抗性 V 免伤
            DevRecorder.hud = 2;
        });
        view(w + 4, "stormwall");
        for (int k = 0; k < 10; k++) logPlayer(w + 10 + k * 20, "wall");
        rec(w + 8, "b10_wall");
        recStop(w + 190);
        at(w + 192, mc -> { cmd(mc, "gamemode creative"); cmd(mc, "effect clear @s"); DevRecorder.hud = 1; });
        // 火龙卷要大火：风墙北边点一小堆火（9 处），录 8 秒——龙卷风不变；再铺一大片（144 处，像一片林子烧起来），几秒内点着
        int f = w + 196;
        view(f, "stormfire");
        at(f + 40, mc -> cmd(mc, "celestianail disaster burn 9"));
        rec(f + 30, "b11_small_fire");
        logTornadoFire(f + 190, "small-fire");
        recStop(f + 195);
        at(f + 200, mc -> cmd(mc, "celestianail disaster burn 144"));
        rec(f + 197, "b12_big_fire");
        // 大火每扫一遍（约 1.8 秒）有一半的机会点着，第二次录的时候 8 秒都没点着、画面里龙卷风一直没变：
        // 等到真的点着再往下走（等的时候时间线停着、录像照录），点着以后再录 5 秒
        waitFor(f + 230, "tornado burning", mc -> {
            for (dev.celestianail.disaster.Disaster.Zone z : DisasterClient.zones(mc.level, 0))
                if (z.type() == dev.celestianail.disaster.Disaster.TORNADO && z.burning()) return true;
            return false;
        });
        logTornadoFire(f + 232, "big-fire-caught");
        recStop(f + 330);
        t = f + 330;
        at(t + 2, mc -> cmd(mc, "celestianail disaster ignite"));          // 万一还没点着（日志里看得出来），后面两个火龙卷镜头照拍
        t = shotClip(t + 5, "stormnear", "b13_fire", 60, 120, 1f);
        at(t + 3, mc -> cmd(mc, "time set 18000"));
        t = shotClip(t + 5, "stormmid", "b14_fire_night", 60, 110, 0.8f);
        done(t + 10);
    }

    /**
     * 暴风雪：阶段一 开始下雪 → 第 1 天积雪、草木开始枯萎 → 第 2 天湖面从岸边冻起来 → 第 3 天积雪最深 3 格（地面 / 近看 / 远景）
     * → 玩法：露天站着会冻僵掉血 → 第 6 天湖面整片冻住。
     */
    private static void reelBlizzard() {
        reelStorm("blizzard", 300, false);
        int t = shotClip(302, "stormnear", "c01_start", 70, 100, 1.2f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 1200"));
        // 地面机位（stormground）在一片枯树干中间，树干挡在镜头前：暴风雪改用坑边（stormclose）和范围边缘往里看（stormedge）
        t = shotClip(t + 5, "stormclose", "c02_day1", 250, 110, 1.5f);
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 2400"));
        t = shotClip(t + 5, "stormlake", "c03_day2_lake", 150, 100, -2f);   // 往左转：右边近处是砸出来的土块
        at(t + 3, mc -> cmd(mc, "celestianail disaster at 3600"));
        t = shotClip(t + 5, "stormedge", "c04_day3", 230, 110, 1.5f);
        t = shotClip(t + 3, "stormclose", "c05_day3_close", 60, 100, 1f);
        t = shotClip(t + 3, "stormfar", "c06_day3_far", 80, 100, 0.8f);
        int f = t + 4;
        at(f, mc -> { cmd(mc, "gamemode survival"); DevRecorder.hud = 2; });
        view(f + 4, "stormstand");
        for (int k = 0; k < 6; k++) logPlayer(f + 20 + k * 50, "freeze");
        rec(f + 24, "c07_freeze");
        recStop(f + 300);
        at(f + 304, mc -> { cmd(mc, "gamemode creative"); DevRecorder.hud = 1; cmd(mc, "celestianail disaster at 7200"); });
        t = shotClip(f + 306, "stormlake", "c08_day6_lake", 170, 100, 1f);
        done(t + 8);
    }

    /**
     * 大雾 + 时空错乱（2026-11-15 重做）：雾海远景 → 风眼里时间飞转 → 四种时间碎片（泡外看 → 走进泡里）→ 鬼打墙（前方浮现天钉的影子 → 绕回来 → 倒退着出去）。
     */
    private static void reelRift() {
        reelStorm("rift", 3600, true);
        int t = shotClip(302, "stormfar", "d01_far", 90, 110, 0.8f);
        t = shotClip(t + 3, "stormmid", "d02_mid", 60, 100, 1f);
        t = shotClip(t + 3, "stormeye", "d03_eye_race", 60, 200, 2f);
        String[] kinds = {"opposite", "dusk", "storm", "race"};
        for (int k = 0; k < kinds.length; k++) {
            String kind = kinds[k];
            at(t + 2, mc -> cmd(mc, "celestianail disaster bubble " + kind));
            // 泡挑在天钉旁边一块干的空地上，离开头几次清火时的镜头远，那儿的区块当时没加载，砸坑点着的树还在烧（2026-11-15 录出来四个泡的镜头里都有火）：到了再清
            at(t + 25, mc -> clearFires(mc, 300));
            t = shotClip(t + 3, "riftbubble", String.format("d%02d_%s_out", 4 + 2 * k, kind), 50, 90, 0f);
            t = shotClip(t + 3, "riftinside", String.format("d%02d_%s_in", 5 + 2 * k, kind), 40, kind.equals("storm") ? 200 : 110, 1.5f);
        }
        at(t + 2, mc -> cmd(mc, "celestianail disaster bubble off"));
        int w = t + 5;
        view(w, "riftedge");
        // 快捷栏上方的提示（"背对着天钉是走不出这片雾的"）要录进去：界面换成"干净 + 提示文字"
        at(w + 30, mc -> { cmd(mc, "gamemode survival"); DevRecorder.hud = 3; mc.options.keyUp.setDown(true); });
        rec(w + 32, "d12_wrap");
        for (int k = 0; k < 8; k++) logPlayer(w + 40 + k * 15, "walk-out");
        at(w + 170, mc -> mc.options.keyUp.setDown(false));
        at(w + 180, mc -> mc.options.keyDown.setDown(true));
        for (int k = 0; k < 6; k++) logPlayer(w + 200 + k * 25, "back-out");
        at(w + 345, mc -> mc.options.keyDown.setDown(false));
        recStop(w + 350);
        at(w + 352, mc -> { DevRecorder.hud = 1; CelestiaNailMod.LOG.info("AUTOTEST rift wraps {}", RiftEffects.debugWraps()); });
        done(w + 360);
    }

    /**
     * 圣土化：天钉异象和圣土块的分布 → 同一机位看一块圣土长大（刚冒出来 / 5 分钟 / 20 分钟 / 1 小时长足）→ 走进圣土里 → 夜里远看 / 夜里站在里面。
     */
    private static void reelSanct() {
        sanctReelSetup();
        int t = shotClip(312, "sanctwide", "e01_overview", 60, 110, 0.8f);
        double[] ages = {15, 300, 1200, 3600};
        String[] names = {"e02_grow15s", "e03_grow5m", "e04_grow20m", "e05_grow1h"};
        for (int k = 0; k < ages.length; k++) {
            int t0 = t + 5 + 110 * k;
            double age = ages[k];
            at(t0, mc -> { if (fxPatch != null) cmd(mc, String.format(java.util.Locale.ROOT, "celestianail sanctify set %.1f", fxPatch.appear + age)); });
            at(t0 + 4, mc -> sanctFxGo(mc, FXP[2] + 12, -2f, false));
            rec(t0 + 40, names[k]);
            recStop(t0 + 105);
        }
        int i0 = t + 5 + 110 * ages.length;
        at(i0, mc -> sanctFxGo(mc, FXP[2] * 0.8, -4f, true));
        pan(i0 + 48, 3f, 0);
        rec(i0 + 50, "e06_inside");
        recStop(i0 + 170);
        pan(i0 + 170, 0, 0);
        at(i0 + 175, mc -> cmd(mc, "time set 18000"));
        at(i0 + 177, mc -> sanctFxGo(mc, FXP[2] + 12, -2f, false));
        rec(i0 + 230, "e07_night_far");
        recStop(i0 + 330);
        at(i0 + 335, mc -> sanctFxGo(mc, FXP[2] * 0.8, -4f, true));
        pan(i0 + 388, 3f, 0);
        rec(i0 + 390, "e08_night_inside");
        recStop(i0 + 510);
        pan(i0 + 510, 0, 0);
        at(i0 + 512, mc -> lockRot = null);
        done(i0 + 515);
    }

    /** reelSanct 的开场（和 sanctFxScenario 一样：打一次、等插进坑里、出异象、快进到第 2 天、挑一块单独的圣土）。 */
    private static void sanctReelSetup() {
        at(30, mc -> {
            recSetup(mc);
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        waitFor(299, "nail embedded", mc -> {
            var server = mc.getSingleplayerServer();
            if (server == null) return true;
            try {
                for (net.minecraft.world.entity.Entity e : server.overworld().getAllEntities())
                    if (e instanceof dev.celestianail.entity.CelestiaNailEntity n && n.getState() == dev.celestianail.entity.CelestiaNailEntity.STATE_EMBEDDED)
                        return true;
            } catch (RuntimeException ex) {
                return false;
            }
            return false;
        });
        at(300, mc -> cmd(mc, "celestianail testanomaly 9"));
        at(306, mc -> cmd(mc, "celestianail sanctify set 2400"));
        waitFor(308, "anomaly synced", mc -> sanctNail(mc) != null);
        at(310, DevAutoTest::sanctFxPick);
    }

    // ---- 2026-11-22：设置面板、方块风格的天钉、缓降打击、严打崩服机器 ----

    private static void style(Minecraft mc, String v) {
        dev.celestianail.NailConfig.option("render.nailStyle").set(v);
        CelestiaNailMod.LOG.info("AUTOTEST nail style {}", v);
    }

    /** 三根并排的天钉：精细版和方块风格各拍远景、冠部、尖端；再拍两个设置界面（Cloth Config 的和自带的）。最后把设置改回精细。 */
    private static void blockyScenario() {
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "celestianail testscene");
            style(mc, "DETAILED");
        });
        String[] views = {"overview", "crowns", "tips"};
        int t = 60;
        for (String st : new String[]{"DETAILED", "BLOCKY"}) {
            at(t, mc -> style(mc, st));
            for (String v : views) {
                at(t, mc -> cmd(mc, "celestianail testview " + v));
                at(t + 60, mc -> shot(mc, "blocky_" + st.toLowerCase() + "_" + v));
                t += 70;
            }
        }
        // 夜里看方块风格（晶体发光）
        at(t, mc -> { cmd(mc, "time set 18000"); cmd(mc, "celestianail testview overview"); });
        at(t + 70, mc -> shot(mc, "blocky_blocky_night"));
        t += 80;
        at(t, mc -> { cmd(mc, "time set 6000"); mc.options.hideGui = false; mc.setScreen(dev.celestianail.client.config.NailConfigScreen.create(null)); });
        at(t + 30, mc -> shot(mc, "settings_cloth"));
        at(t + 40, mc -> mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createSimple(null)));
        at(t + 70, mc -> shot(mc, "settings_simple"));
        at(t + 80, mc -> { mc.setScreen(null); style(mc, "DETAILED"); });
        done(t + 90);
    }

    /**
     * 缓降打击（不管设置，直接用指令）：远处看天钉出现、降到一半、地面一圈圈的爆炸、停稳碎裂的闪光和碎片炸开。
     * night = 半夜（包着天钉的光更显眼）。时间按 DescentTimeline：50 秒停稳。
     */
    private static void descentScenario(boolean night) {
        String px = night ? "descentnight_" : "descent_";
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "gamemode creative");
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
        });
        int s0 = 61;
        at(s0, mc -> cmd(mc, "celestianail descent 49 0 200"));      // 出生点北边 80 格是个湖，水里的爆炸不炸方块：换到湖对面的丛林
        view(s0 + 40, "descentfar");                 // 等服务器那边真的开始了（记下了目标点）再切机位
        snap(s0 + 80, px + "a_appear_4s");
        snap(s0 + 300, px + "b_far_15s");
        view(s0 + 420, "descentmid");
        snap(s0 + 500, px + "c_mid_25s");
        view(s0 + 560, "descentnear");
        snap(s0 + 620, px + "d_near_31s");
        snap(s0 + 720, px + "e_near_36s");
        view(s0 + 760, "descentoblique");
        snap(s0 + 840, px + "f_oblique_42s");
        view(s0 + 900, "descentbreak");
        snap(s0 + 960, px + "g_low_48s");
        // 碎裂那一刻按客户端真的收到"缓降 → 悬浮"算（服务器卡一下会晚几秒）
        waitFor(s0 + 970, "shatter", mc -> !DescentFx.shatters().isEmpty());
        snap(s0 + 971, px + "h_flash_0.05s");
        snap(s0 + 974, px + "i_flash_0.2s");
        snap(s0 + 980, px + "j_flash_0.5s");
        snap(s0 + 1000, px + "k_burst_1.5s");
        snap(s0 + 1040, px + "l_ring_3.5s");
        snap(s0 + 1130, px + "m_hover_8s");
        view(s0 + 1140, "descentoblique");
        snap(s0 + 1200, px + "n_after_12s");
        view(s0 + 1210, "descenttop");
        snap(s0 + 1270, px + "o_top_15s");
        done(s0 + 1280);
    }

    // ---- 2026-11-22 第二批：威力和范围的设置、缓降打高空 / 地下的机器 ----

    private static void config(Minecraft mc, String key, Object value) {
        cmd(mc, "celestianail config " + key + " " + value);
    }

    /**
     * 设置面板（自带的、Cloth Config 的"打击"和"灾变"两页），再按 30% / 100% / 400% 三档威力各打一次动能打击：
     * 远处侧面拍命中 0.25 / 0.8 秒的冲击波穹顶，20 秒后坑挖完了从正上方 170 格俯拍（三张用同一个高度，比得出大小）。
     * 最后把威力改回 100%，顺手在日志里算一下圣土化范围 0.5 / 1 / 2 倍时布局的块数和最远距离。
     */
    // ---- 帧率（2026-11-24 用户：卡，要稳定 200 帧；见 FpsMeter）----

    /** 量一段：先等 settle tick 让画面稳定，再量 len tick；量的时候每 tick 把镜头水平转 spin 度（0 = 不转）。 */
    private static int measure(int t, String name, int settle, int len, float spin) {
        at(t + settle, mc -> FpsMeter.start());
        if (spin != 0) for (int k = 0; k < len; k++) at(t + settle + k, mc -> mc.player.setYRot(mc.player.getYRot() + spin));
        at(t + settle + len, mc -> CelestiaNailMod.LOG.info("AUTOTEST fps {}: {}", name, FpsMeter.stop()));
        snap(t + settle + len / 2, "perf_" + name);
        return t + settle + len + 2;
    }

    /**
     * 帧率：关掉垂直同步和帧率上限，按玩家会碰到的几种画面各量 12 秒——出生点高处看远景（超视距）、站在地上转一圈、
     * 打击瞬间、悬浮的天钉 + 碎片环 + 异象、圣土化区域、龙卷风、大雾。窗口用 NAIL_WIDTH / NAIL_HEIGHT 控制
     * （视网膜屏上 1024×576 点 = 2048×1152 像素，和关掉 2 倍缓冲后 2048×1152 点的全屏一样多的像素）。
     */
    private static void nailCostScenario() {
        at(30, mc -> {
            mc.options.hideGui = true;
            mc.options.enableVsync().set(false);
            mc.options.framerateLimit().set(260);
            cmd(mc, "gamemode spectator");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "forceload add 177 -10");
            cmd(mc, "tp @s 177.5 130 -90");
        });
        at(75, mc -> cmd(mc, "celestianail testanomaly 30"));
        int tick = 110;
        for (int count : new int[]{1, 0}) {
            if (count == 0) {
                at(tick, mc -> cmd(mc, "celestianail clear"));
                tick += 40;
            }
            for (String view : new String[]{"ringwide", "anomalycrack"}) {
                at(tick, mc -> cmd(mc, "celestianail strikeview " + view));
                at(tick + 110, mc -> {
                    CelestiaNailMod.LOG.info("NAILCOST {} nails={} expected={} camera={}", view,
                            ClientNails.all().size(), count, mc.gameRenderer.getMainCamera().getPosition());
                    FpsMeter.start();
                });
                at(tick + 350, mc -> CelestiaNailMod.LOG.info("NAILCOST {} nails={} {}", view,
                        ClientNails.all().size(), FpsMeter.stop()));
                at(tick + 351, mc -> shot(mc, "cost_" + view + "_" + count));
                tick += 360;
            }
        }
        at(tick, mc -> cmd(mc, "forceload remove 177 -10"));
        done(tick + 10);
        at(tick + 20, Minecraft::stop);
    }

    private static void perfScenario() {
        int[] seen = new int[1];
        at(30, mc -> {
            mc.options.hideGui = true;
            mc.options.enableVsync().set(false);
            mc.options.framerateLimit().set(260);
            cmd(mc, "gamemode spectator");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick false");
            config(mc, "strike.mode", "KINETIC");
            config(mc, "strike.kineticPower", 100);
            cmd(mc, "tp @s 49.5 140 29.5 facing 49.5 110 900");
            CelestiaNailMod.LOG.info("AUTOTEST perf options: vsync {}, maxFps {}, render distance {}, graphics {}",
                    mc.options.enableVsync().get(), mc.options.framerateLimit().get(), mc.options.renderDistance().get(), mc.options.graphicsMode().get());
        });
        int t = measure(40, "landscape", 300, 240, 0);
        at(t, mc -> { cmd(mc, "gamemode creative"); cmd(mc, "tp @s 110.5 100 40.5"); });
        at(t + 3, mc -> flying(mc, false));
        t = measure(t, "ground_spin", 120, 240, 1.5f);
        at(t, mc -> {
            cmd(mc, "gamemode spectator");
            cmd(mc, "tp @s 177.5 130 -90 facing 177.5 70 5");
            cmd(mc, "celestianail findland 177 5");
        });
        at(t + 100, mc -> { seen[0] = ClientImpactFx.started; cmd(mc, "celestianail strike target"); });
        at(t + 102, mc -> cmd(mc, "celestianail strikeview powerside"));
        waitFor(t + 104, "impact", mc -> ClientImpactFx.started > seen[0]);
        t = measure(t + 104, "strike_impact", 2, 200, 0);
        at(t + 300, mc -> cmd(mc, "celestianail testanomaly 30"));
        at(t + 305, mc -> cmd(mc, "celestianail strikeview anomalywide"));
        t = measure(t + 305, "hover_anomaly", 160, 240, 0);
        at(t, mc -> cmd(mc, "celestianail strikeview ringwide"));
        t = measure(t, "hover_ring", 120, 240, 0);
        at(t, mc -> cmd(mc, "celestianail sanctify advance 3000"));
        at(t + 40, mc -> cmd(mc, "celestianail strikeview sanctwide"));
        t = measure(t + 40, "sanct", 200, 240, 0);
        at(t, mc -> { cmd(mc, "celestianail disaster set tornado"); cmd(mc, "celestianail disaster at 900"); });
        at(t + 20, mc -> cmd(mc, "celestianail strikeview stormnear"));
        t = measure(t + 20, "tornado", 200, 240, 0);
        at(t, mc -> { cmd(mc, "celestianail disaster set rift"); cmd(mc, "celestianail disaster at 900"); });
        at(t + 20, mc -> cmd(mc, "celestianail strikeview rifteye"));
        t = measure(t + 20, "fog", 200, 240, 0);
        at(t, mc -> cmd(mc, "celestianail disaster set none"));
        done(t + 10);
    }

    // ---- 坑壁、碎片环、碰撞（2026-11-23 用户：大威力的坑壁一刀切成竖直的墙；升空前坑里躺着巨大的方块；天钉没有碰撞体积） ----

    /** 这一次打击的落点 (x, z)，和登记表里离它最近的天钉的 (x, 原地面, z)。 */
    private static double[] fixTarget = {0, 0}, fixCenter = {0, 0, 0};

    /**
     * 按登记表找（实体只同步给 160 格内的玩家，机位远的时候客户端没有这根天钉的实体；
     * 第一次用最近的实体，结果拿了别处的天钉当原点，坑里的机位全钻进了地底）。
     */
    private static double[] nailBase(Minecraft mc) {
        dev.celestianail.strike.NailRegistry.Entry best = null;
        double bd = 64 * 64;
        for (var e : ClientNails.all()) {
            double d = Math.pow(e.x() - fixTarget[0], 2) + Math.pow(e.z() - fixTarget[1], 2);
            if (d < bd && !Double.isNaN(e.groundY())) { bd = d; best = e; }
        }
        if (best != null) fixCenter = new double[]{best.x(), best.groundY(), best.z()};
        return fixCenter;
    }

    /** 以天钉的 (x, 原地面, z) 为原点摆机位。 */
    private static void tpRel(Minecraft mc, double dx, double dy, double dz, double fx, double fy, double fz) {
        double[] c = nailBase(mc);
        cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                c[0] + dx, c[1] + dy, c[2] + dz, c[0] + fx, c[1] + fy, c[2] + fz));
    }

    /** 斜上方俯瞰一张，再站在坑底四个方向各看一面坑壁。R、D = 坑的半径、深度（只用来摆机位）。 */
    private static int craterShots(int t, String px, double R, double D) {
        // 一下子传送到一两百格外，近处的区块要等服务器发过来（没到的地方超视距画的是挖坑前的远景），所以多等几秒
        at(t, mc -> tpRel(mc, 1.5 * R, 0.85 * R, 1.5 * R, 0, -0.3 * D, 0));
        snap(t + 160, px + "a_overview");
        at(t + 165, mc -> tpRel(mc, 0, 1.6 * R, 0.35 * R, 0, -D, 0));
        snap(t + 265, px + "f_top");
        double fy = -0.8 * D + 3.5;                    // 离中心 0.45 R 处的坑底以上 3.5 格
        double[][] cams = {{0, 0.45, 0, -1}, {0, -0.45, 0, 1}, {0.45, 0, -1, 0}, {-0.45, 0, 1, 0}};
        String[] names = {"b_wall_north", "c_wall_south", "d_wall_west", "e_wall_east"};
        for (int i = 0; i < 4; i++) {
            double[] c = cams[i];
            int ti = t + 275 + i * 55;
            at(ti, mc -> tpRel(mc, c[0] * R, fy, c[1] * R, c[2] * R, fy + 0.3 * D, c[3] * R));
            snap(ti + 45, px + names[i]);
        }
        return t + 275 + 4 * 55;
    }

    private static void flying(Minecraft mc, boolean on) {
        mc.player.getAbilities().flying = on;
        mc.player.onUpdateAbilities();
    }

    /** 碰撞：从冠部上方掉下来应该站在冠顶上；悬停在柱身东边往西推，应该停在柱身外。 */
    private static int collisionTest(int t) {
        at(t, mc -> {
            cmd(mc, "gamemode creative");
            var n = nearestNail(mc);
            if (n != null) cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f", n.getX() + 0.3, n.getY() + 50, n.getZ() + 0.2));
        });
        at(t + 3, mc -> flying(mc, false));
        at(t + 60, mc -> {
            var n = nearestNail(mc);
            if (n != null) CelestiaNailMod.LOG.info("AUTOTEST collide top: feet {} above the tip (crown top ~45.6), onGround {}",
                    String.format("%.2f", mc.player.getY() - n.getY()), mc.player.onGround());
        });
        at(t + 65, mc -> {
            var n = nearestNail(mc);
            if (n != null) cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f", n.getX() + 7, n.getY() + 15, n.getZ()));
        });
        at(t + 68, mc -> flying(mc, true));
        for (int k = 0; k < 30; k++) at(t + 70 + k, mc -> mc.player.setDeltaMovement(-0.3, 0, 0));
        at(t + 102, mc -> {
            var n = nearestNail(mc);
            if (n != null) CelestiaNailMod.LOG.info("AUTOTEST collide side: player x {} from the axis (shaft half-width 2.5 + 0.3)",
                    String.format("%.2f", mc.player.getX() - n.getX()));
        });
        return t + 105;
    }

    /** 升空：坑底低机位连拍方块被拔起来，远景看环，回看坑底留下的坑洼；最后站在悬浮的天钉冠顶上，看人跟不跟着上下浮动。 */
    private static int riseTest(int t, double R, double D) {
        at(t, mc -> {
            cmd(mc, "gamemode creative");
            var n = nearestNail(mc);
            if (n != null) cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                    n.getX() + 5.5, n.getY() + 20, n.getZ(), n.getX(), n.getY() + 20, n.getZ()));
        });
        at(t + 2, mc -> flying(mc, true));
        int r0 = t + 6;
        at(r0, mc -> {
            var n = nearestNail(mc);
            if (n == null) { CelestiaNailMod.LOG.error("AUTOTEST no nail to activate"); return; }
            CelestiaNailMod.LOG.info("AUTOTEST rise interact: {}", mc.gameMode.interact(mc.player, n, net.minecraft.world.InteractionHand.MAIN_HAND));
        });
        // 离中心 0.45 R 处坑底以上 6 格（坑底 = -D(1-k²)），朝天钉脚下偏上看：方块从镜头和天钉之间、周围被拔起来；同时录一段原速的
        at(r0 + 2, mc -> {
            cmd(mc, "gamemode spectator");
            tpRel(mc, 0.32 * R, -0.8 * D + 6, 0.32 * R, -0.1 * R, -0.8 * D + 14, -0.1 * R);
            recSetup(mc);
        });
        rec(r0 + 4, "craterfix_rise");
        recStop(r0 + 4 + 20 * 17);
        for (double s : new double[]{0.6, 3.5, 5, 6.5, 8, 10, 13})
            snap(r0 + (int) Math.round(s * 20), String.format(java.util.Locale.ROOT, "rise_%04.1fs", s));
        at(r0 + 300, mc -> tpRel(mc, 2.3 * R, 25, 0.4 * R, 0, 100, 0));
        at(r0 + 350, mc -> mc.options.hideGui = true);
        snap(r0 + 340, "rise_17s_wide");
        snap(r0 + 480, "rise_24s_wide");
        at(r0 + 490, mc -> tpRel(mc, 0.35 * R, 6, 0.55 * R, 0, -D, 0));
        snap(r0 + 540, "rise_after_crater_floor");
        // 站在悬浮的天钉冠顶上 8 秒（一个浮动周期），脚和尖端的高差应该一直是 ~45.6
        at(r0 + 550, mc -> {
            cmd(mc, "gamemode creative");
            var n = nearestNail(mc);
            if (n != null) cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f", n.getX() + 0.3, n.getY() + 49, n.getZ() + 0.2));
        });
        at(r0 + 553, mc -> flying(mc, false));
        for (int k = 0; k <= 8; k++) {
            int kk = k;
            at(r0 + 600 + k * 20, mc -> {
                var n = nearestNail(mc);
                if (n != null) CelestiaNailMod.LOG.info("AUTOTEST hover ride {}s: feet {} above the tip, onGround {}", kk,
                        String.format("%.2f", mc.player.getY() - dev.celestianail.client.render.CelestiaNailRenderer.tipY(n, 0)), mc.player.onGround());
            });
        }
        return r0 + 770;
    }

    /**
     * 在用户打过的两个地方各打一次：恶地边上的谷地（-479, 88）用 100%，恶地高台（-585, -125）用 1000%；
     * 坑挖完后俯瞰 + 坑底四面看坑壁；1000% 那根再测碰撞、升空（碎片环从地里拔方块）和站在悬浮的天钉上。
     */
    private static void craterFixScenario() {
        int[] seen = new int[1];
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "gamemode spectator");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick false");
            config(mc, "strike.mode", "KINETIC");
            config(mc, "strike.kineticPower", 100);
            cmd(mc, "tp @s -479.5 190 200 facing -479.5 80 88.5");
        });
        at(260, mc -> { seen[0] = ClientImpactFx.started; fixTarget = new double[]{-479.5, 88.5}; cmd(mc, "celestianail strike -479.5 0 88.5"); });
        waitFor(262, "impact 100%", mc -> ClientImpactFx.started > seen[0]);
        int t = craterShots(262 + 420, "fix_b100_", 46, 18.6);
        at(t + 5, mc -> {
            config(mc, "strike.kineticPower", 1000);
            cmd(mc, "tp @s -585.5 240 -340 facing -585.5 100 -125.5");
        });
        at(t + 245, mc -> { seen[0] = ClientImpactFx.started; fixTarget = new double[]{-585.5, -125.5}; cmd(mc, "celestianail strike -585.5 0 -125.5"); });
        waitFor(t + 247, "impact 1000%", mc -> ClientImpactFx.started > seen[0]);
        t = craterShots(t + 247 + 700, "fix_a1000_", 90, 36);
        t = collisionTest(t + 5);
        t = riseTest(t + 5, 90, 36);
        at(t, mc -> config(mc, "strike.kineticPower", 100));
        done(t + 5);
    }

    private static void powerScenario() {
        at(30, mc -> {
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            config(mc, "strike.mode", "KINETIC");
            config(mc, "strike.kineticPower", 100);
        });
        at(40, mc -> { mc.options.hideGui = false; mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createSimple(null)); });
        at(70, mc -> shot(mc, "tune_settings_simple"));
        at(75, mc -> mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createAt(null, "strike")));
        at(105, mc -> shot(mc, "tune_settings_cloth_strike"));
        at(110, mc -> mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createAt(null, "disaster")));
        at(140, mc -> shot(mc, "tune_settings_cloth_disaster"));
        at(145, mc -> { mc.setScreen(null); mc.options.hideGui = true; });
        int[] pct = {30, 100, 400};
        int[][] site = {{177, 5}, {349, 29}, {49, 200}};
        int[] seen = new int[1];
        int t = 150;
        for (int k = 0; k < pct.length; k++) {
            int p = pct[k], sx = site[k][0], sz = site[k][1];
            String px = "power_" + p + "_";
            at(t, mc -> { config(mc, "strike.kineticPower", p); cmd(mc, "celestianail findland " + sx + " " + sz); });
            at(t + 6, mc -> { seen[0] = ClientImpactFx.started; cmd(mc, "celestianail strike target"); });
            view(t + 10, "powerside");
            waitFor(t + 11, "impact " + p, mc -> ClientImpactFx.started > seen[0]);
            snap(t + 16, px + "a_shock_0.25s");
            snap(t + 27, px + "b_shock_0.8s");
            view(t + 700, "powertop");                  // 35 秒后：尘烟散了、镜头附近的区块也画完了再俯拍
            snap(t + 800, px + "c_crater_top");
            t += 810;
        }
        at(t, mc -> {
            config(mc, "strike.kineticPower", 100);
            java.util.UUID id = new java.util.UUID(0x1234L, 0x5678L);
            for (double k : new double[]{0.5, 1.0, 2.0}) {
                var lay = dev.celestianail.sanct.SanctifiedZones.layout(id, 0, 0, k);
                double far = 0, sum = 0;
                for (var pa : lay.patches) { far = Math.max(far, pa.nailDist); sum += pa.nailDist; }
                CelestiaNailMod.LOG.info("AUTOTEST sanct range x{}: {} patches, farthest {} blocks, mean {} blocks, front at 5 days {} blocks",
                        k, lay.patches.size(), Math.round(far), Math.round(sum / lay.patches.size()), Math.round(dev.celestianail.sanct.SanctifiedZones.frontRadius(7000, k)));
            }
        });
        done(t + 10);
    }

    /** 新出现的缓降天钉（自动测试等它出现）。 */
    private static boolean anyDescending() {
        for (dev.celestianail.strike.NailRegistry.Entry e : ClientNails.all())
            if (e.state() == dev.celestianail.entity.CelestiaNailEntity.STATE_DESCENDING) return true;
        return false;
    }

    /**
     * 缓降打击打假机器（descentmachine）：sky = 地面以上 130 格的平台（尖端约 36 秒时穿过它），skylow = 60 格（比悬浮的尖端低），
     * shallow / deep = 地下 30 / 70 格的机房（钻洞穿下去，停在空腔里）。按时间拍几张，碎裂后再拍几张；地下的最后钻进空腔里拍（开夜视）。
     */
    private static void machineDescentScenario(String where) {
        String px = "md_" + where + "_";
        boolean sky = where.startsWith("sky");
        at(30, mc -> {
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "effect give @s night_vision 9999 0 true");
            config(mc, "strike.descentPower", 100);
            mc.options.hideGui = true;
        });
        at(36, mc -> cmd(mc, "celestianail findland 49 200"));
        at(44, mc -> cmd(mc, "celestianail descentmachine " + where + " target"));
        waitFor(45, "descent started", mc -> anyDescending());
        String side = sky ? "skyside" : "burrowside";
        view(48, side);
        int s0 = 46;
        int[] secs = sky ? new int[]{6, 20, 26, 30, 33} : new int[]{6, 20, 28, 32, 35, 38, 42};
        for (int sec : secs) snap(s0 + sec * 20, px + String.format(java.util.Locale.ROOT, "%02ds", sec));
        if (where.equals("sky")) {
            view(s0 + 670, "skyclose");                // 33.5 s 起近一点看尖端穿过平台（服务器开头卡过的话会提前一两秒）
            for (int sec : new int[]{34, 35, 36, 37, 38, 40}) snap(s0 + sec * 20 + 5, px + "close_" + sec + "s");
            view(s0 + 815, side);
        } else if (where.equals("skylow")) {
            for (int sec : new int[]{38, 42}) snap(s0 + sec * 20, px + String.format(java.util.Locale.ROOT, "%02ds", sec));
        }
        // 碎裂那一刻按客户端收到"缓降 → 悬浮"算（服务器开头卡过会追帧，比客户端的计时早几秒）
        waitFor(s0 + 860, "shatter", mc -> !DescentFx.shatters().isEmpty());
        snap(s0 + 861, px + "shatter_0.05s");
        snap(s0 + 866, px + "shatter_0.3s");
        snap(s0 + 880, px + "shatter_1s");
        snap(s0 + 920, px + "shatter_3s");
        if (sky) {
            view(s0 + 1000, "skyclose");
            snap(s0 + 1060, px + "after_close");
            done(s0 + 1070);
        } else {
            snap(s0 + 1000, px + "after_entry");
            view(s0 + 1080, "cave");                   // 碎裂后 11 秒：空腔挖完了，钻进去看
            snap(s0 + 1160, px + "cave_a");
            at(s0 + 1165, mc -> cmd(mc, "tp @s ~ ~ ~ ~40 ~5"));
            snap(s0 + 1210, px + "cave_b");
            done(s0 + 1220);
        }
    }

    /** 缓降碎裂的特写：冠部高度、90 格外，看七块碎片从天钉上原来的位置崩出去（0.05 → 3.5 秒）。 */
    private static void descentBurstScenario() {
        at(30, mc -> {
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            config(mc, "strike.descentPower", 100);
            mc.options.hideGui = true;
        });
        at(36, mc -> cmd(mc, "celestianail findland 49 200"));
        waitFor(37, "dry land found", mc -> dev.celestianail.command.NailCommand.currentTarget() != null);
        at(45, mc -> { var t = dev.celestianail.command.NailCommand.currentTarget();
            cmd(mc, String.format(java.util.Locale.ROOT, "celestianail descent %d 0 %d", (int) Math.floor(t.x), (int) Math.floor(t.z))); });
        waitFor(46, "descent started", mc -> anyDescending());
        view(800, "descentcrown");
        snap(880, "burst_pre");
        waitFor(881, "shatter", mc -> !DescentFx.shatters().isEmpty());
        for (double sec : new double[]{0.05, 0.2, 0.4, 0.7, 1.0, 1.5, 2.2, 3.5})
            snap(882 + (int) Math.round(sec * 20), String.format(java.util.Locale.ROOT, "burst_%.2fs", sec));
        done(960);
    }

    /** 文字提示：死亡提示、缓降 / 清场 / 封禁的提示打到聊天栏，打开聊天框截图（中文一张、英文一张）。 */
    private static void textScenario() {
        at(30, mc -> { cmd(mc, "tp @s 49.5 100 29.5"); cmd(mc, "time set 6000"); mc.options.hideGui = false;
            mc.options.chatHeightFocused().set(1.0); mc.options.chatLineSpacing().set(0.0); });
        for (int k = 0; k < 2; k++) {
            String lang = k == 0 ? "zh_cn" : "en_us";
            int t = 40 + k * 160;
            at(t, mc -> {
                mc.options.languageCode = lang;
                mc.getLanguageManager().setSelected(lang);
                mc.reloadResourcePacks();
            });
            // 等语言包重新加载完（加载时有一层遮罩）
            waitFor(t + 2, "language " + lang, mc -> mc.getOverlay() == null && lang.equals(mc.getLanguageManager().getSelected()));
            at(t + 40, mc -> { mc.gui.getChat().clearMessages(false); cmd(mc, "celestianail testtext"); });
            at(t + 80, mc -> mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen("")));
            at(t + 110, mc -> shot(mc, "texttest_" + lang));
            at(t + 115, mc -> mc.setScreen(null));
        }
        at(380, mc -> { mc.options.languageCode = "zh_cn"; mc.getLanguageManager().setSelected("zh_cn"); mc.reloadResourcePacks(); });
        done(460);
    }

    /** 日志：每个灾变此刻的大小（天气半径、地表改造范围、龙卷风直径和高度）。 */
    private static void logZones(int t, String what) {
        at(t, mc -> {
            if (mc.level == null) return;
            for (dev.celestianail.disaster.Disaster.Zone z : DisasterClient.zones(mc.level, 0))
                CelestiaNailMod.LOG.info("AUTOTEST zones {}: type {} weather r={} terrain range={} tornado diameter={} height={}", what, z.type(),
                        Math.round(z.radius()), Math.round(z.terrainRange()), Math.round(2 * dev.celestianail.disaster.Tornado.radius(z, 0.0)),
                        Math.round(dev.celestianail.disaster.Tornado.top(z)));
        });
    }

    /** 龙卷风的粗细和高度：默认（直径 110、高 400）→ 调大（220、600）→ 调小（55、220），同一个远景机位各拍一张；顺带看沙漠化范围的日志。 */
    private static void tornadoSizeScenario() {
        String px = "tornadosize_";
        at(29, mc -> { config(mc, "disaster.tornadoDiameter", 110); config(mc, "disaster.tornadoHeight", 400); config(mc, "disaster.desertRange", 300); });
        stormSetup("tornado", 900, true);
        view(302, "stormnear");
        view(430, "stormfar");
        // 机位真的挪到远处了再拍（服务器开头卡的时候指令会晚好几秒才执行）
        waitFor(431, "camera far", mc -> {
            for (dev.celestianail.strike.NailRegistry.Entry e : ClientNails.all())
                if (Math.hypot(mc.player.getX() - e.x(), mc.player.getZ() - e.z()) > 600) return true;
            return false;
        });
        logZones(505, "default");
        snap(510, px + "a_default");
        at(515, mc -> { config(mc, "disaster.tornadoDiameter", 220); config(mc, "disaster.tornadoHeight", 600); config(mc, "disaster.desertRange", 600); });
        waitFor(516, "big applied", mc -> dev.celestianail.client.config.ClientConfigView.tuning().tornadoDiameter() == 220);
        logZones(595, "big");
        snap(600, px + "b_big");
        at(605, mc -> { config(mc, "disaster.tornadoDiameter", 55); config(mc, "disaster.tornadoHeight", 220); config(mc, "disaster.desertRange", 150); });
        waitFor(606, "small applied", mc -> dev.celestianail.client.config.ClientConfigView.tuning().tornadoDiameter() == 55);
        logZones(685, "small");
        snap(690, px + "c_small");
        at(695, mc -> { config(mc, "disaster.tornadoDiameter", 110); config(mc, "disaster.tornadoHeight", 400); config(mc, "disaster.desertRange", 300); });
        waitFor(696, "default applied", mc -> dev.celestianail.client.config.ClientConfigView.tuning().tornadoDiameter() == 110
                && dev.celestianail.client.config.ClientConfigView.tuning().desertRange() == 300);
        snap(780, px + "d_default_again");
        // 顺带重拍 Cloth Config 的"打击"页（滑条上只写数值，换算结果在提示里）
        at(785, mc -> { mc.options.hideGui = false; mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createAt(null, "strike")); });
        at(815, mc -> shot(mc, "tune_settings_cloth_strike2"));
        at(820, mc -> { mc.setScreen(null); mc.options.hideGui = true; });
        done(830);
    }

    /** 缓降打击的录像：斜上方一个机位录完整的 62 秒（出现、缓降、地面一圈圈炸开、停稳碎裂、碎片环），30 帧，run/recordings/descent_full.mp4。 */
    private static void descentReel() {
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            recSetup(mc);
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 13000");                      // 傍晚：天还亮着，光已经看得出来
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "celestianail settarget 49 200");
        });
        view(60, "descentoblique");
        at(140, mc -> cmd(mc, "celestianail descent 49 0 200"));
        at(150, mc -> { trackNail = nearestNail(mc); descentAim = 0.45; tracking = true; });
        rec(152, "descent_full");
        recStop(152 + 20 * 64);
        done(152 + 20 * 64 + 10);
    }

    /** 严打崩服机器：玩家 +Z 40 格处同一格堆 160 个矿车 → 立刻评估 → 认定、开始降临（自动测试里星芒只闪 8 秒）→ 动能打击 → 清场。看日志。 */
    private static void lagScenario() {
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "celestianail config machine.lagCrackdown true");
            cmd(mc, "celestianail config strike.mode DESCENT");      // 崩服机器不管设置一律动能打击
        });
        at(50, mc -> cmd(mc, "celestianail testlag carts 160"));
        at(70, mc -> cmd(mc, "celestianail attention evaluate"));
        at(80, mc -> shot(mc, "lag_a_notice"));
        at(90, mc -> cmd(mc, "celestianail attention"));
        at(200, mc -> cmd(mc, "celestianail attention"));
        at(400, mc -> cmd(mc, "celestianail attention"));
        at(420, mc -> shot(mc, "lag_b_after"));
        at(425, mc -> cmd(mc, "tp @s 349.5 120 29.5"));               // 换个远离第一个坑的地方摆"封区块"的箱子
        at(450, mc -> cmd(mc, "celestianail testlag books 1500"));
        at(460, mc -> cmd(mc, "celestianail attention evaluate"));
        at(470, mc -> shot(mc, "lag_c_books"));
        at(690, mc -> cmd(mc, "celestianail config strike.mode KINETIC"));
        done(700);
    }

    private static void done(int at) {
        at(at, mc -> {
            mc.options.hideGui = false;
            org.lwjgl.glfw.GLFW.glfwSetWindowAttrib(mc.getWindow().getWindow(), org.lwjgl.glfw.GLFW.GLFW_FLOATING, org.lwjgl.glfw.GLFW.GLFW_FALSE);
            CelestiaNailMod.LOG.info("AUTOTEST DONE");
        });
    }

    // ---- 《日月前事》石板（item/SunMoonSlateItem、client/SlateScreen） ----

    /** 拿在手上（快捷栏 + 手里的样子）、背包里的图标、右键打开后的几页。最后合上，服务器按读了多少掷一次骰（日志 "Sun-moon slate"）。 */
    private static void slateScenario() {
        at(40, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamemode survival");
            cmd(mc, "effect give @s minecraft:slow_falling 60 0 true");
            cmd(mc, "item replace entity @s hotbar.0 with celestianail:before_sun_and_moon");
            cmd(mc, "item replace entity @s hotbar.1 with minecraft:written_book");
            cmd(mc, "item replace entity @s hotbar.2 with minecraft:book");
        });
        at(70, mc -> { mc.player.getInventory().selected = 0; mc.player.setXRot(10f); });
        snap(90, "slate_hand");
        at(95, mc -> mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player)));
        snap(110, "slate_inventory");
        at(115, mc -> mc.setScreen(null));
        // 真的右键用一次（服务器那边记下打开的时间）
        at(125, mc -> mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND));
        snap(140, "slate_p1");
        int[] pages = {1, 2, 3, 6, 7, 8};
        for (int i = 0; i < pages.length; i++) {
            int pg = pages[i];
            at(150 + i * 30, mc -> {
                if (mc.screen instanceof SlateScreen sc) {
                    sc.turn(-100);
                    for (int k = 0; k < pg; k++) sc.turn(1);      // 一页页翻过去（服务器按最远翻到的页数算读了多少）
                    CelestiaNailMod.LOG.info("AUTOTEST slate page {} of {}", pg + 1, sc.pageCount());
                }
            });
            snap(165 + i * 30, "slate_p" + (pg + 1));
        }
        at(360, mc -> mc.setScreen(null));
        done(400);
    }

    /** 石板每一页都截一张（nail_slatepg_<语言>_<页>.png），检查排版。语言跟着 run/options.txt 的 lang 走。 */
    private static void slatePagesScenario() {
        at(40, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "tp @s 49.5 100 29.5");
            cmd(mc, "time set 6000");
            cmd(mc, "gamemode creative");
            cmd(mc, "item replace entity @s hotbar.0 with celestianail:before_sun_and_moon");
        });
        at(70, mc -> mc.player.getInventory().selected = 0);
        at(90, mc -> mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND));
        int max = 40;
        for (int i = 0; i < max; i++) {
            int pg = i;
            at(110 + i * 12, mc -> {
                if (mc.screen instanceof SlateScreen sc && pg < sc.pageCount()) {
                    sc.turn(-100);
                    for (int k = 0; k < pg; k++) sc.turn(1);
                    if (pg == 0) CelestiaNailMod.LOG.info("AUTOTEST slate {} pages, lang {}", sc.pageCount(), mc.options.languageCode);
                }
            });
            at(118 + i * 12, mc -> {
                if (mc.screen instanceof SlateScreen sc && pg < sc.pageCount())
                    shot(mc, "slatepg_" + mc.options.languageCode + "_" + String.format("%02d", pg + 1));
            });
        }
        at(120 + max * 12, mc -> mc.setScreen(null));
        done(140 + max * 12);
    }

    // ---- 展示录像：天钉是怎么被招来的（2026-11-21）：大型机器 / 读石板 / 聊天里念 ----
    //      镜头名 f*（机器）、g*（读）、h*（念），剪辑见 tools/dev/make_reel.py 的 summon 段落表。

    /**
     * 录像用的工地：测试世界里最平、没有水的一块（x 177, z 5，地面 y≈70，按模板的高度图挑的；原来的打击点 (49, 109) 夹在两个湖中间，
     * 平整出来的坡很假）清出半径 40 的空地，用 WorldEdit 把甘蔗塔（1000 个活塞，真实投影）贴在正中间。返回贴完的 tick。
     */
    private static final double SITE_X = 177.5, SITE_Z = 5.5;

    private static int machineSite(int t) {
        int[] seen = new int[1];
        at(t, mc -> { seen[0] = dev.celestianail.command.MachineCommand.built; cmd(mc, "celestianail testsite 177 5 40"); });
        waitFor(t + 1, "site built", mc -> dev.celestianail.command.MachineCommand.built != seen[0]);
        // 投影的最小角在玩家脚下（Offset 0）：甘蔗塔 36 × 33 × 37（最外一圈是空气），摆在 (159..194, -13..23)，中心在工地中心
        at(t + 4, mc -> cmd(mc, "tp @s 159 " + (dev.celestianail.command.MachineCommand.siteGround + 1) + " -13"));
        waitFor(t + 5, "at paste corner", mc -> Math.abs(mc.player.getX() - 159.5) < 1.5 && Math.abs(mc.player.getZ() + 12.5) < 1.5);
        at(t + 12, mc -> cmd(mc, "schem load cane_tower"));
        at(t + 22, mc -> cmd(mc, "/paste -e"));
        at(t + 45, mc -> {
            cmd(mc, "celestianail attention scan");
            cmd(mc, "gamerule randomTickSpeed 40");                 // 甘蔗长得快一点，活塞一直在推
        });
        return t + 50;
    }

    /** 相对工地中心 (SITE_X, 地面, SITE_Z) 摆机位：(dx, dy, dz) 处看向 (lx, ly, lz)。飞着（创造模式不飞会掉下去，2026-11-21 第一遍远景掉进了湖里）。 */
    private static void siteView(int t, double dx, double dy, double dz, double lx, double ly, double lz) {
        at(t, mc -> {
            lockRot = null; pan = null;
            int g = dev.celestianail.command.MachineCommand.siteGround;
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f facing %.1f %.1f %.1f",
                    SITE_X + dx, g + dy, SITE_Z + dz, SITE_X + lx, g + ly, SITE_Z + lz));
        });
        at(t + 6, mc -> lockRot = new float[]{mc.player.getYRot(), mc.player.getXRot()});
    }

    private static void lockHere(int t) {
        at(t, mc -> { pan = null; lockRot = new float[]{mc.player.getYRot(), mc.player.getXRot()}; });
    }

    /**
     * 大型生电机器招来天钉：运转中的甘蔗塔 → 30% 天穹注意到了（聊天栏里一行原因）→ 夜里工地上空一颗淡星 → 70% 以上白天也看得见、带放射光、嗡鸣
     * → 满了：星越闪越亮越闪越快 → 天钉从星里落下、砸在机器上 → 余波 → 坑。注视值用指令直接调（真实的甘蔗塔要连续运转一个多小时）。
     */
    private static void reelMachine() {
        at(30, mc -> {
            recSetup(mc);
            cmd(mc, "time set 1000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick true");
            cmd(mc, "gamerule doMobSpawning false");
            cmd(mc, "gamerule doTileDrops false");
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 177.5 140 -60.5");
        });
        // 工地一直加载着（镜头在远处时打击照常挖坑）；北边 200 格的远处机位周围 128 格也一开始就强制加载、提前生成：
        // 那里在测试世界没生成过，镜头到了才现生成的话近处一片空，超视距又不在近处画远景，会"露出地下"（见 voidTestScenario）
        at(36, mc -> {
            cmd(mc, "forceload add 97 -75 257 85");
            cmd(mc, "forceload add 49 -323 177 -67");
            cmd(mc, "forceload add 178 -323 305 -67");
        });
        int t = machineSite(60);
        // 1. 运转中的机器：斜上方远景慢慢转
        siteView(t + 10, 40, 34, -50, 0, 14, 0);
        at(t + 60, mc -> cmd(mc, "celestianail attention evaluate"));
        pan(t + 98, -1.2f, 0);
        rec(t + 100, "f01_machine");
        recStop(t + 260);
        // 2. 贴近：活塞把长高的甘蔗推断
        siteView(t + 262, 8, 13, -28, 2, 12, -18);
        pan(t + 288, 1.5f, 0);
        rec(t + 290, "f02_close");
        recStop(t + 410);
        at(t + 412, mc -> cmd(mc, "celestianail attention evaluate"));
        // 3. 注视 35%：天穹注意到了这里（聊天栏里一行原因，只说一次）
        siteView(t + 415, 40, 34, -50, 0, 14, 0);
        at(t + 425, mc -> { DevRecorder.hud = 5; mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.FULL); mc.gui.getChat().clearMessages(false); });
        rec(t + 440, "f03_notice");
        at(t + 460, mc -> cmd(mc, "celestianail attention set 0.35"));
        recStop(t + 560);
        at(t + 562, mc -> { DevRecorder.hud = 1; mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.HIDDEN); });
        // 4. 夜里：工地上空一颗淡星（30–70%）。从机器东边 110 格看着机器，镜头慢慢抬起来。
        //    镜头离机器不能超过 128 格：再远那几个区块就不随机刻了（强制加载也不刻），甘蔗不长、活塞不动，分数掉成 0
        //    （2026-11-21 第一遍：150 格外设的 85% 设到了旁边的空格子上，降临没触发）。
        //    机位在东边、朝西看：月亮和早上的太阳都在东边，在镜头背后（第二遍机位在北边，抬头时月亮挤进了画面角上）
        at(t + 565, mc -> { cmd(mc, "time set 14000"); cmd(mc, "celestianail attention set 0.5"); });
        siteView(t + 570, 110, 38, 0, 0, 14, 0);
        rec(t + 620, "f04_star_night");
        pan(t + 650, 0, -13f);
        lockHere(t + 760);
        recStop(t + 830);
        // 5. 70% 以上：白天也看得见、带放射光，160 格内嗡鸣
        at(t + 835, mc -> { cmd(mc, "time set 1000"); cmd(mc, "celestianail attention set 0.85"); });
        siteView(t + 840, 110, 38, 0, 0, 14, 0);
        rec(t + 890, "f05_star_day");
        pan(t + 920, 0, -13f);
        lockHere(t + 1030);
        recStop(t + 1100);
        // 6. 满了（在机器旁边设，理由同上）：同一个机位接着看，星越闪越亮、越闪越快（自动测试里 15 秒，平时 60 秒）
        at(t + 1102, mc -> cmd(mc, "celestianail attention set 1"));
        rec(t + 1104, "f06_flash");
        recStop(t + 1200);
        // 7. 换到北边 200 格、高 60 格的机位（陆地上方：farlow 在大湖正上方，命中那一两秒湖底的区块一片白），先平视几秒让近处的区块画出来，
        //    再对着闪烁的星，天钉从星里落下来，一路跟着它砸到机器上
        siteView(t + 1202, 0, 60, -200, 0, 20, 0);
        at(t + 1250, mc -> { lockRot = null; tracking = true; });
        rec(t + 1262, "f07_fall");
        waitFor(t + 1380, "machine strike start", mc -> !ClientStrikes.active().isEmpty());
        int s0 = t + 1381;
        at(s0, mc -> CelestiaNailMod.LOG.info("AUTOTEST reel machine strike start {}", mc.level.getGameTime()));
        recStop(s0 + 330);
        at(s0 + 331, mc -> tracking = false);
        // 8. 余波、9. 插在坑里的天钉（机器没了）
        shotClip(s0 + 334, "groundwide", "f08_aftermath", 6, 126, 0.8f);
        shotClip(s0 + 468, "crater", "f09_crater", 8, 110, 0f);
        at(s0 + 590, mc -> cmd(mc, "celestianail attention info"));
        done(s0 + 595);
    }

    /** 读 / 念招来的降临落在哪（星的位置，从客户端同步的降临数据取）。 */
    private static volatile double[] summonAt;

    /**
     * 复现"命中前镜头往下转时湖底一片白、岸边垂着一根根柱子，像露出了世界底下"（2026-11-21 机器那段 farlow 机位，用户也看到了）：
     * 湖面上方的机位平视 → 仰头 15 秒 → 一下转回平视，连拍几张，再真的打一次。
     * 原因：那个机位（177, -408）在测试世界还没生成过的地方，镜头传送过去以后服务器要现生成上千个区块，几十秒都补不完；
     * 超视距在镜头附近不画远景（overdraw prevention），近处原版区块还没来的地方就是一个洞，透过湖面看到天，
     * 远景地形被这个半径切开的侧壁就是那些"垂下来的柱子"。每帧强制原版重算可见区块、关掉智能剔除都没用（不是剔除的问题）。
     * voidtest 先把机位周围 128 格强制加载、等 60 秒生成完再拍：应该一点洞都没有；voidtestcold 不提前生成（对照）。
     */
    private static void voidTestScenario() {
        boolean pregen = !MODE.equals("voidtestcold");
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 1000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamemode creative");
            cmd(mc, "celestianail settarget 177 5");
            cmd(mc, "forceload add 129 -40 225 40");
            if (pregen) { cmd(mc, "forceload add 49 -536 177 -280"); cmd(mc, "forceload add 178 -536 305 -280"); }
        });
        int t0 = pregen ? 1230 : 60;            // 先在原地等 60 秒，让机位周围的区块生成完
        at(t0 - 24, mc -> cmd(mc, "celestianail strikeview farlow"));      // 和录像同一个机位（会一直飞着，不会掉进湖里）
        lockHere(t0 - 16);
        int t = t0 + 160;
        at(t, mc -> shot(mc, "void_0_horizon"));
        at(t + 2, mc -> lockRot = new float[]{lockRot[0], -80f});
        at(t + 300, mc -> lockRot = new float[]{lockRot[0], -6f});
        int[] after = {1, 3, 8, 15, 30, 50};
        for (int a : after) at(t + 300 + a, mc -> shot(mc, "void_1_after_" + String.format("%02d", a)));
        t += 380;
        // 真的打一次：镜头先平视，打击开始后跟着天钉（和录像一样），命中前后连拍
        at(t, mc -> { lockRot = new float[]{lockRot[0], -6f}; cmd(mc, "celestianail strike 177 0 5"); });
        at(t + 40, mc -> { lockRot = null; tracking = true; });
        int[] around = {150, 185, 196, 200, 203, 206, 210, 216, 225, 240, 270};
        for (int a : around) at(t + a, mc -> shot(mc, "void_2_strike_" + String.format("%03d", a)));
        at(t + 280, mc -> tracking = false);
        done(t + 290);
    }

    /** 把 lines 一个字一个字敲进聊天框再回车；forceLine = 回车前把"必中"打开的那一行（-1 = 不开）。 */
    private static List<String> typeQueue = List.of();
    private static int typeLine, typePos, typeWait, typeForce = -1;
    private static boolean typing;

    private static void typeTick(Minecraft mc) {
        if (!typing) return;
        if (typeWait > 0) { typeWait--; return; }
        if (typeLine >= typeQueue.size()) { typing = false; return; }
        String line = typeQueue.get(typeLine);
        if (!(mc.screen instanceof net.minecraft.client.gui.screens.ChatScreen)) {
            mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen(""));
            typePos = 0;
            typeWait = 8;
            return;
        }
        if (typePos < line.length()) {
            mc.screen.charTyped(line.charAt(typePos++), 0);
            if (typePos == line.length()) typeWait = 16;
            return;
        }
        if (typeLine == typeForce) dev.celestianail.sunmoon.SunMoonServer.forceHit = true;
        CelestiaNailMod.LOG.info("AUTOTEST chat send line {} ({} chars){}", typeLine + 1, line.length(), typeLine == typeForce ? " forced" : "");
        mc.screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0);
        typeLine++;
        typeWait = 30;
    }

    /** 《日月前事》开篇的头几句（从模组资源 / config 里玩家自己放的文本读，代码里不写原文）：按句号断开，太长的在逗号处再断。 */
    private static List<String> reciteLines(String lang, int n) {
        String text = dev.celestianail.sunmoon.SunMoonText.forLanguage(lang);
        List<String> out = new ArrayList<>();
        for (String raw : text.replace("\r", "").split("\n")) {
            String l = raw.strip();
            if (l.isEmpty() || l.startsWith("#") || l.equals("---") || (l.startsWith("【") && l.endsWith("】")) || l.length() < 8) continue;
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < l.length() && out.size() < n; i++) {
                char ch = l.charAt(i);
                cur.append(ch);
                boolean end = "。！？".indexOf(ch) >= 0 && !(i + 1 < l.length() && "”」』".indexOf(l.charAt(i + 1)) >= 0);
                end |= "”」』".indexOf(ch) >= 0 && i > 0 && "。！？".indexOf(l.charAt(i - 1)) >= 0;
                if (end || i == l.length() - 1) {
                    String sent = cur.toString().strip();
                    cur.setLength(0);
                    while (sent.length() > 60 && out.size() < n) {
                        int k = sent.lastIndexOf('，', 58);
                        if (k < 12) k = 58;
                        out.add(sent.substring(0, k + 1));
                        sent = sent.substring(k + 1);
                    }
                    if (!sent.isEmpty() && out.size() < n) out.add(sent);
                }
            }
            if (out.size() >= n) break;
        }
        return out;
    }

    /** 镜头从现在的朝向平滑转到天上那颗星（seconds 秒），然后一直对着它（星打下来以后对着下落的天钉）。 */
    private static void glideToSky(int t, float seconds) {
        at(t, mc -> {
            net.minecraft.world.phys.Vec3 aim = skyAim(mc, 1f);
            if (aim == null) { CelestiaNailMod.LOG.warn("AUTOTEST glideToSky: nothing in the sky"); tracking = true; return; }
            net.minecraft.world.phys.Vec3 d = aim.subtract(mc.player.getEyePosition());
            float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90.0);
            float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
            lockRot = null; pan = null; tracking = false;
            glideStart = 0;
            glide = new float[]{0, 0, yaw, pitch, seconds};
        });
        at(t + Math.round(seconds * 20) + 2, mc -> tracking = true);
    }

    /**
     * 读石板 / 聊天里念招来天钉：玩家自己的视角（手、快捷栏、聊天栏）。读：右键打开石板、翻几页、翻到最后、合上；
     * 念：在聊天框里一句句敲《日月前事》开篇（文本从资源读）。正常都是小概率，录像时最后一次判定强制命中（SunMoonServer.forceHit）。
     * 招来以后：聊天栏里一行提示 → 抬头，近处正上方亮起星芒、越闪越快 → 天钉落下来（镜头跟着）→ 南边 400 多格看它砸在玩家身边 → 坑。
     */
    private static void reelSummon(boolean chat) {
        String p = chat ? "h" : "g";
        at(30, mc -> {
            recSetup(mc);
            DevRecorder.hud = 4;
            mc.options.guiScale().set(4);              // 石板和聊天栏的字在 1080p 里大一点
            mc.resizeDisplay();
            mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.FULL);
            cmd(mc, chat ? "time set 12350" : "time set 2000");     // 念的那段放在傍晚
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick true");
            cmd(mc, "gamerule doMobSpawning false");
            cmd(mc, "gamerule doTileDrops false");
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 93.5 140 -60.5");
        });
        // 林间空地（x 93, z -25，测试世界里第二平的一块）一直加载着；北边 190 格的远处机位周围 128 格提前生成（理由同 reelMachine）
        at(36, mc -> {
            cmd(mc, "forceload add 13 -105 173 55");
            cmd(mc, "forceload add -35 -343 93 -87");
            cmd(mc, "forceload add 94 -343 221 -87");
        });
        int[] seen = new int[1];
        at(60, mc -> { seen[0] = dev.celestianail.command.MachineCommand.built; cmd(mc, "celestianail testsite 93 -25 10"); });
        waitFor(61, "glade built", mc -> dev.celestianail.command.MachineCommand.built != seen[0]);
        // 站在林间空地中间：读的那段朝南、念的那段朝西（夕阳）
        at(64, mc -> {
            int g = dev.celestianail.command.MachineCommand.siteGround;
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s 93.5 %d -24.5 %.1f %.1f", g + 1, chat ? 90f : 200f, chat ? -6f : 8f));
            cmd(mc, "clear @s");
            cmd(mc, "item replace entity @s hotbar.0 with celestianail:before_sun_and_moon");
            cmd(mc, "item replace entity @s hotbar.1 with minecraft:iron_pickaxe");
            cmd(mc, "item replace entity @s hotbar.2 with minecraft:torch 32");
            cmd(mc, "item replace entity @s hotbar.3 with minecraft:bread 12");
        });
        at(70, mc -> { mc.player.getAbilities().flying = false; mc.player.onUpdateAbilities(); mc.player.getInventory().selected = 0; });
        lockHere(76);
        at(80, mc -> cmd(mc, "celestianail sunmoon recite reset"));
        at(110, mc -> mc.gui.getChat().clearMessages(false));
        int tEnd;
        if (!chat) {
            rec(120, p + "01_read");
            at(150, mc -> mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND));
            // 慢慢读两页，再一页页翻到最后（服务器按最远翻到的页数和停留时间算读了多少）
            at(200, mc -> { if (mc.screen instanceof SlateScreen sc) sc.turn(1); });
            at(250, mc -> { if (mc.screen instanceof SlateScreen sc) sc.turn(1); });
            for (int i = 0; i < 40; i++) at(290 + i * 6, mc -> { if (mc.screen instanceof SlateScreen sc) sc.turn(1); });
            at(398, mc -> {
                if (mc.screen instanceof SlateScreen sc) CelestiaNailMod.LOG.info("AUTOTEST slate closing on page {} of {}", sc.pageCount(), sc.pageCount());
                dev.celestianail.sunmoon.SunMoonServer.forceHit = true;
            });
            at(400, mc -> mc.setScreen(null));
            tEnd = 400;
        } else {
            rec(120, p + "01_chat");
            at(130, mc -> {
                typeQueue = reciteLines(mc.options.languageCode, 4);
                for (String l : typeQueue) CelestiaNailMod.LOG.info("AUTOTEST recite line ({} chars)", l.length());
                typeLine = 0; typePos = 0; typeWait = 0; typeForce = typeQueue.size() - 1; typing = true;
            });
            waitFor(131, "typing done", mc -> !typing);
            tEnd = 132;
        }
        at(tEnd + 40, mc -> dev.celestianail.sunmoon.SunMoonServer.forceHit = false);
        // 招来了：记下打击点（strikeview 的机位都对着它）
        waitFor(tEnd + 2, "descent synced", mc -> ClientAttention.sites().stream().anyMatch(dev.celestianail.network.AttentionSyncPacket.Site::descending));
        at(tEnd + 4, mc -> {
            for (var st : ClientAttention.sites()) if (st.descending()) {
                summonAt = new double[]{st.x(), st.y(), st.z()};
                cmd(mc, "celestianail settarget " + (int) Math.floor(st.x()) + " " + (int) Math.floor(st.z()));
                CelestiaNailMod.LOG.info("AUTOTEST summon descent at {} {} {}", Math.round(st.x()), Math.round(st.y()), Math.round(st.z()));
            }
        });
        recStop(tEnd + 50);
        // 抬头看星：近处正上方，越闪越快 → 落下来，镜头跟着
        rec(tEnd + 52, p + "02_sky");
        glideToSky(tEnd + 60, 2.5f);
        waitFor(tEnd + 250, "summon strike start", mc -> !ClientStrikes.active().isEmpty());
        int s0 = tEnd + 251;
        at(s0, mc -> CelestiaNailMod.LOG.info("AUTOTEST reel summon strike start {}", mc.level.getGameTime()));
        // 命中前 1.5 秒切到北边 190 格、高 55 格的机位（高过丛林和竹子；farlow 太低，第一遍被岸边的竹林挡住半个坑）
        at(s0 + 170, mc -> {
            tracking = false;
            DevRecorder.hud = 1;
            double[] a = summonAt;
            if (a == null) { cmd(mc, "celestianail strikeview farlow"); return; }
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f facing %.1f %.1f %.1f", a[0], a[1] + 55, a[2] - 190, a[0], a[1] + 18, a[2]));
        });
        at(s0 + 176, mc -> lockRot = new float[]{mc.player.getYRot(), mc.player.getXRot()});
        recStop(s0 + 170);
        rec(s0 + 178, p + "03_impact");
        recStop(s0 + 335);
        shotClip(s0 + 336, "crater", p + "04_crater", 8, 110, 0f);
        done(s0 + 460);
    }

    // ---- 生电机器招来天钉（attention 包、StrikePlan） ----

    private static int machineBuilt;

    /** 切到测试机位（MachineCommand.view），4 tick 后把镜头朝向锁住（测试窗口浮在最前面，有人动鼠标镜头会跟着转）。 */
    private static void mview(int t, String view) {
        int[] seq = new int[1];
        at(t, mc -> { lockRot = null; seq[0] = dev.celestianail.command.MachineCommand.viewSeq; cmd(mc, "celestianail machineview " + view); });
        // 等传送真的到了再锁朝向：服务器卡的时候传送晚到，以前锁住的是上一个机位的朝向（2026-11-19 预警星那几张全拍成了往下看）
        waitFor(t + 1, "view " + view, mc -> dev.celestianail.command.MachineCommand.viewSeq != seq[0]
                && mc.player.position().distanceTo(dev.celestianail.command.MachineCommand.viewPos) < 1.5);
        at(t + 3, mc -> lockRot = new float[]{mc.player.getYRot(), mc.player.getXRot()});
    }

    private static void mshot(int s0, double seconds, String name) {
        at(s0 + (int) Math.round(seconds * 20), mc -> shot(mc, name));
    }

    /**
     * 深埋的机器：地下 70 多格的机器房间（连着一条矿道）→ 注视值 40%（夜里一颗很淡的星）→ 85%（夜里 / 白天）→ 满了，星芒越闪越亮 15 秒
     * → 打下去：地面上看贯穿孔、孔里喷出火光 → 往孔里看 → 空腔里面 → 矿道 → 看矿道里的尸壳还剩多少血 → 右键，天钉在空腔里升起悬浮、碎片环
     * → 用地原胚质 → 地面上看从孔里射出来的光柱和高空的十字星。日志里有打法、冲击波走了多远、天钉的状态（不该有灾变）。
     */
    private static void machineDeepScenario() {
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doMobSpawning false");
            machineBuilt = dev.celestianail.command.MachineCommand.built;
            cmd(mc, "celestianail testmachine deep");
        });
        waitFor(45, "machine built", mc -> dev.celestianail.command.MachineCommand.built > machineBuilt);
        mview(60, "machine");
        at(130, mc -> shot(mc, "machine_deep_a_room"));                     // 等周围区块画完（刚搭完机器时服务器卡过一下）
        at(133, mc -> cmd(mc, "celestianail machineprobe"));
        at(135, mc -> cmd(mc, "celestianail attention evaluate"));
        at(235, mc -> cmd(mc, "celestianail attention evaluate"));          // 5 秒的运转计数
        // 注视 40%：聊天栏里提示原因（这一张开着界面，先清掉别的消息）
        at(238, mc -> { mc.options.hideGui = false; mc.options.chatVisibility().set(net.minecraft.world.entity.player.ChatVisiblity.FULL);
            cmd(mc, "gamerule sendCommandFeedback false"); mc.gui.getChat().clearMessages(false); });
        at(240, mc -> cmd(mc, "celestianail attention set 0.4"));
        at(262, mc -> shot(mc, "machine_deep_a2_notice_chat"));
        at(265, mc -> { mc.options.hideGui = true; cmd(mc, "time set 18000"); });
        mview(268, "star");
        at(300, mc -> shot(mc, "machine_deep_b_notice_night"));
        at(305, mc -> cmd(mc, "celestianail attention set 0.85"));
        at(340, mc -> shot(mc, "machine_deep_c_lock_night"));
        at(345, mc -> cmd(mc, "time set 6000"));
        at(380, mc -> shot(mc, "machine_deep_d_lock_day"));
        at(385, mc -> cmd(mc, "time set 18000"));
        at(390, mc -> cmd(mc, "celestianail attention set 1"));             // 降临：星芒越闪越亮 15 秒
        at(450, mc -> shot(mc, "machine_deep_e_descent_3s"));
        at(610, mc -> shot(mc, "machine_deep_f_descent_11s"));
        waitFor(650, "strike start", mc -> !ClientStrikes.active().isEmpty());
        int s0 = 651;
        at(s0, mc -> cmd(mc, "time set 6000"));
        mview(s0 + 2, "side");
        mshot(s0, 8.6, "machine_deep_g_fall");
        mshot(s0, 10.05, "machine_deep_h_entry");
        mshot(s0, 10.9, "machine_deep_i_jet");
        mshot(s0, 12.0, "machine_deep_j_jet_12s");
        mshot(s0, 15.0, "machine_deep_k_after_15s");
        mview(s0 + 310, "hole");
        mshot(s0, 17.0, "machine_deep_l_hole");
        mview(s0 + 350, "cavity");
        mshot(s0, 19.5, "machine_deep_m_cavity");
        // 空腔里本来就黑（只有天钉的晶体和底下的岩浆块发光），再用夜视补一张看清形状
        at(s0 + 393, mc -> cmd(mc, "effect give @s night_vision 30 0 true"));
        mshot(s0, 19.85, "machine_deep_m2_cavity_nightvision");
        at(s0 + 399, mc -> cmd(mc, "effect clear @s"));
        mview(s0 + 400, "cavitylow");
        mshot(s0, 22.0, "machine_deep_n_cavity_low");
        mview(s0 + 450, "tunnel");
        mshot(s0, 24.5, "machine_deep_o_tunnel");
        at(s0 + 495, mc -> cmd(mc, "celestianail machineprobe"));
        at(s0 + 497, mc -> cmd(mc, "celestianail disaster info"));
        // 右键：天钉在空腔里升起、悬浮，碎片环
        mview(s0 + 500, "activate");
        at(s0 + 510, mc -> {
            dev.celestianail.entity.CelestiaNailEntity nail = nearestNail(mc);
            if (nail == null) { CelestiaNailMod.LOG.error("AUTOTEST no nail to activate"); return; }
            CelestiaNailMod.LOG.info("AUTOTEST interact result: {}", mc.gameMode.interact(mc.player, nail, net.minecraft.world.InteractionHand.MAIN_HAND));
        });
        int r0 = s0 + 511;
        mview(r0 + 30, "nail");
        mshot(r0, 6.0, "machine_deep_p_rise_6s");
        mshot(r0, 14.0, "machine_deep_q_rise_14s");
        mshot(r0, 23.0, "machine_deep_r_hover_ring");
        mview(r0 + 470, "cavity");
        mshot(r0, 25.0, "machine_deep_s_hover_wide");
        at(r0 + 502, mc -> cmd(mc, "effect give @s night_vision 30 0 true"));
        mshot(r0, 25.3, "machine_deep_s2_hover_nightvision");
        at(r0 + 508, mc -> cmd(mc, "effect clear @s"));
        at(r0 + 505, mc -> cmd(mc, "celestianail machineprobe"));
        // 地原胚质：贴近对准天钉用
        int h0 = r0 + 510;
        mview(h0, "nail");
        at(h0 + 8, mc -> cmd(mc, "item replace entity @s weapon.mainhand with celestianail:eitr"));
        at(h0 + 14, mc -> CelestiaNailMod.LOG.info("AUTOTEST eitr use: {}", mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND)));
        mshot(h0, 5.0, "machine_deep_t_anomaly_crack");
        mview(h0 + 160, "anomaly");
        mshot(h0, 12.0, "machine_deep_u_anomaly_ground");
        at(h0 + 245, mc -> cmd(mc, "time set 18000"));
        mshot(h0, 14.0, "machine_deep_v_anomaly_night");
        mview(h0 + 290, "anomalyfar");
        mshot(h0, 16.5, "machine_deep_w_anomaly_far");
        at(h0 + 335, mc -> cmd(mc, "celestianail machineprobe"));
        done(h0 + 345);
    }

    // ---- 校准注视值（2026-11-19）：把真实机器的投影贴进测试世界跑一会，日志里记分数 ----

    /**
     * 依次量这些机器的分数（同 attention.ServerCalib，那边在专用服务器上跑、不出图；这里在客户端跑，每台拍一张）。
     * 日志里 "AUTOTEST calib begin/end 名字" 之间的 "Attention calib:" 就是这台机器的分数（tools/calib_report.py 汇总）。
     */
    private static void machineCalibScenario(String which) {
        int X = 2000, Z = 29;
        List<dev.celestianail.attention.ServerCalib.Spec> run = dev.celestianail.attention.ServerCalib.select(which);
        at(30, mc -> cmd(mc, "tp @s " + X + " 150 " + Z));
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "gamemode creative");
            cmd(mc, "difficulty normal");
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doMobSpawning true");
            cmd(mc, "celestianail attention dry on");
        });
        int t = 60;
        for (dev.celestianail.attention.ServerCalib.Spec c : run) t = calibOne(t, c);
        at(t, mc -> cmd(mc, "celestianail attention dry off"));
        done(t + 5);
    }

    private static int calibOne(int t, dev.celestianail.attention.ServerCalib.Spec c) {
        at(t, mc -> {
            lockRot = null;
            CelestiaNailMod.LOG.info("AUTOTEST calib begin {}", c.label());
            cmd(mc, "gamerule randomTickSpeed " + c.tickSpeed());
            CelestiaNailMod.LOG.info("AUTOTEST calib tickspeed {}", c.tickSpeed());
            cmd(mc, "tp @s " + c.x() + " " + Math.max(c.y(), 100) + " " + c.z());
        });
        waitFor(t + 2, "calib arrive " + c.label(), mc -> Math.abs(mc.player.getX() - c.x()) < 2 && mc.level.hasChunkAt(mc.player.blockPosition()));
        int u = t + 40;
        if (c.testmachine() != null) {
            int[] seen = new int[1];
            at(u, mc -> {
                if (c.testmachine().equals("surface")) cmd(mc, "tp @s " + c.x() + " " + 100 + " " + c.z());
                else cmd(mc, "tp @s " + c.x() + " " + c.y() + " " + c.z());
            });
            at(u + 10, mc -> { seen[0] = dev.celestianail.command.MachineCommand.built; cmd(mc, "celestianail testmachine " + c.testmachine()); });
            waitFor(u + 11, "testmachine " + c.label(), mc -> dev.celestianail.command.MachineCommand.built != seen[0]);
            u += 20;
        } else {
            for (int i = 0; i < c.schems().length; i++) {
                int[] o = c.offsets()[i];
                String name = c.schems()[i];
                at(u, mc -> cmd(mc, "tp @s " + (c.x() + o[0]) + " " + (c.y() + o[1]) + " " + (c.z() + o[2])));
                at(u + 10, mc -> cmd(mc, "schem load " + name));
                at(u + 20, mc -> cmd(mc, "/paste -e"));
                u += 40;
            }
        }
        // 取景：斜上方看整台
        int[] sz = c.size();
        double cx = c.x() + sz[0] / 2.0, cy = c.y() + sz[1] / 2.0, cz = c.z() + sz[2] / 2.0;
        if (c.testmachine() != null && c.testmachine().equals("surface")) { cx = c.x() + 4; cz = c.z() + 80; cy = -1; }
        double dist = Math.max(Math.max(sz[0], sz[1]), sz[2]) * 0.9 + 14;
        final double fcx = cx, fcz = cz;
        final double[] fcy = {cy};
        at(u + 20, mc -> {
            double gy = fcy[0];
            if (gy < 0) {   // 地面上的测试机器：按玩家当前位置附近的地面
                gy = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) fcx, (int) fcz) + 3;
                fcy[0] = gy;
            }
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f facing %.1f %.1f %.1f", fcx - dist * 0.62, gy + dist * 0.42, fcz - dist * 0.72, fcx, gy, fcz));
        });
        at(u + 30, mc -> lockRot = new float[]{mc.player.getYRot(), mc.player.getXRot()});
        at(u + 32, mc -> cmd(mc, "celestianail attention scan"));
        if (c.start() != null) at(u + 40, mc -> cmd(mc, c.start()));
        at(u + 150, mc -> shot(mc, "calib_" + c.label()));
        // 先评估一次（清掉贴投影 / 搭机器时的方块变化计数），再去挂机点
        at(u + 160, mc -> cmd(mc, "celestianail attention evaluate"));
        double[] a = c.afk();
        at(u + 165, mc -> {
            lockRot = null;
            double ax = c.x() + a[0], ay = c.y() + a[1], az = c.z() + a[2];
            if (c.testmachine() != null && c.testmachine().equals("surface")) ay = fcy[0] + 6;
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f", ax, ay, az));
        });
        int end = u + 165 + c.seconds() * 20;
        at(end, mc -> cmd(mc, "celestianail attention evaluate"));
        at(end + 2, mc -> cmd(mc, "celestianail attention info"));
        at(end + 4, mc -> CelestiaNailMod.LOG.info("AUTOTEST calib end {}", c.label()));
        return end + 10;
    }

    /**
     * 另外两种打法：高空的机器（地面以上 72 格的玻璃平台）—— 天钉竖直穿过它，再在下面的地面成坑；
     * 浅埋的机器（地下 30 多格）—— 露天大坑一直挖到机器那层。都走注视值满了 → 降临这条路（重心由扫描算出来）。
     */
    private static void machineModesScenario() {
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doMobSpawning false");
            machineBuilt = dev.celestianail.command.MachineCommand.built;
            cmd(mc, "celestianail testmachine sky");
        });
        waitFor(45, "machine built", mc -> dev.celestianail.command.MachineCommand.built > machineBuilt);
        mview(60, "skyclose");
        at(140, mc -> shot(mc, "machine_sky_a_before"));                    // 等区块画完
        at(145, mc -> cmd(mc, "celestianail attention evaluate"));
        at(205, mc -> cmd(mc, "celestianail attention evaluate"));
        at(210, mc -> cmd(mc, "celestianail attention set 1"));
        waitFor(215, "sky strike start", mc -> !ClientStrikes.active().isEmpty());
        int s0 = 216;
        mview(s0 + 2, "side");
        mshot(s0, 9.75, "machine_sky_b_pass");
        mshot(s0, 10.3, "machine_sky_c_impact");
        mview(s0 + 240, "skyclose");
        mshot(s0, 16.0, "machine_sky_d_after");
        mview(s0 + 330, "far");
        mshot(s0, 20.0, "machine_sky_e_far");
        at(s0 + 405, mc -> cmd(mc, "celestianail disaster info"));
        // 浅埋：换个地方
        int t1 = s0 + 410;
        at(t1, mc -> { lockRot = null; cmd(mc, "tp @s 649.5 100 29.5"); });
        at(t1 + 20, mc -> { machineBuilt = dev.celestianail.command.MachineCommand.built; cmd(mc, "celestianail testmachine shallow"); });
        waitFor(t1 + 25, "machine built", mc -> dev.celestianail.command.MachineCommand.built > machineBuilt);
        mview(t1 + 40, "machine");
        at(t1 + 65, mc -> shot(mc, "machine_shallow_a_room"));
        at(t1 + 70, mc -> cmd(mc, "celestianail attention evaluate"));
        at(t1 + 130, mc -> cmd(mc, "celestianail attention evaluate"));
        at(t1 + 140, mc -> cmd(mc, "celestianail attention set 1"));
        waitFor(t1 + 145, "shallow strike start", mc -> !ClientStrikes.active().isEmpty());
        int s1 = t1 + 146;
        mview(s1 + 2, "far");
        mshot(s1, 10.4, "machine_shallow_b_impact");
        mview(s1 + 280, "crater");
        mshot(s1, 18.0, "machine_shallow_c_crater");
        mshot(s1, 34.0, "machine_shallow_d_crater_34s");
        at(s1 + 690, mc -> cmd(mc, "celestianail machineprobe"));
        done(s1 + 700);
    }

    /** 静态场景：服务器端摆好三根，这里只切镜头和截图。 */
    private static void sceneScenario() {
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "celestianail testscene");
        });
        String[] views = {"overview", "crowns", "tips", "side"};
        for (int i = 0; i < views.length; i++) {
            String v = views[i];
            int t0 = 60 + i * 90;
            at(t0, mc -> cmd(mc, "celestianail testview " + v));
            at(t0 + 80, mc -> shot(mc, v));
        }
        done(60 + views.length * 90 + 5);
    }

    /** 晶体发光：半夜看三根并排的天钉（远景 / 尖端 / 冠部），最后白天远景对比。 */
    private static void glowScenario() {
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 18000");
            cmd(mc, "weather clear");
            cmd(mc, "tp @s 49.5 100 29.5");   // 出生点在出生半径内随机，固定位置保证每次机位一样
        });
        at(44, mc -> cmd(mc, "celestianail testscene"));
        String[] views = {"glow", "tips", "crowns"};
        for (int i = 0; i < views.length; i++) {
            String v = views[i];
            int t0 = 60 + i * 90;
            at(t0, mc -> cmd(mc, "celestianail testview " + v));
            at(t0 + 80, mc -> shot(mc, "glow_night_" + v));
        }
        int d0 = 60 + views.length * 90;
        at(d0, mc -> { cmd(mc, "time set 6000"); cmd(mc, "celestianail testview glow"); });
        at(d0 + 60, mc -> shot(mc, "glow_day_glow"));
        at(d0 + 62, mc -> cmd(mc, "celestianail testview tips"));
        at(d0 + 120, mc -> shot(mc, "glow_day_tips"));
        done(d0 + 125);
    }

    /**
     * 望远镜：在目标南边 1100 格、仰角约 53° 望向 1550 m 高的天钉，镜头每帧对准天钉中部。
     * 1.25–8.4 s 举着望远镜（模拟一直按住右键）：天钉裹在一团强光里、勉强看得清（不做放大的特殊处理）；之后放下看下落和命中。
     */
    private static void zoomScenario(boolean night) {
        int s0 = 41;
        String px = night ? "zoomnight_" : "zoom_";
        at(30, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:spyglass");
            cmd(mc, "tp @s 49.5 100 29.5");   // 出生点随机，固定位置保证每次机位一样
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview zoomfar"));
        at(44, mc -> tracking = true);
        shotAt(s0, 1.0, px + "a_normal_1s");
        at(s0 + 25, mc -> mc.options.keyUse.setDown(true));
        shotAt(s0, 2.5, px + "b_scope_2.5s");
        shotAt(s0, 5.0, px + "c_scope_5s");
        shotAt(s0, 7.0, px + "d_scope_7s");
        shotAt(s0, 8.0, px + "e_scope_8s");
        at(s0 + 168, mc -> mc.options.keyUse.setDown(false));
        shotAt(s0, 8.9, px + "f_normal_8.9s");
        shotAt(s0, 9.6, px + "g_normal_9.6s");
        at(s0 + 199, mc -> tracking = false);
        done(s0 + 240);
    }

    /**
     * 天钉异象：打一次 → 右键升空 → 悬浮后拿地原胚质、准心对准天钉使用 → 300 格外看整个生长过程 → 远景 / 十字特写 / 坑边仰望。
     */
    private static void anomalyShaderScenario() {
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(60, mc -> cmd(mc, "celestianail testanomaly 30"));
        at(100, mc -> cmd(mc, "celestianail strikeview anomalycross"));
        snap(220, "anomaly_shader_cross");
        at(225, mc -> cmd(mc, "celestianail strikeview anomalywide"));
        snap(335, "anomaly_shader_wide");
        done(350);
    }

    private static void anomalyScenario(boolean night) {
        int s0 = 41;
        String px = night ? "anomalynight_" : "anomaly_";
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 + 240, mc -> cmd(mc, "celestianail strikeview crater"));
        at(s0 + 310, mc -> cmd(mc, "celestianail strikeview activate"));
        at(s0 + 316, mc -> {
            dev.celestianail.entity.CelestiaNailEntity nail = nearestNail(mc);
            if (nail == null) { CelestiaNailMod.LOG.error("AUTOTEST no nail to activate"); return; }
            CelestiaNailMod.LOG.info("AUTOTEST interact result: {}", mc.gameMode.interact(mc.player, nail, net.minecraft.world.InteractionHand.MAIN_HAND));
            trackNail = nail;
        });
        int r0 = s0 + 317;
        at(r0 + 80, mc -> cmd(mc, "celestianail strikeview ringwide"));
        int h0 = r0 + 430;                                   // 升空 20 s 之后已经悬浮
        at(h0, mc -> {
            cmd(mc, "item replace entity @s weapon.mainhand with celestianail:eitr");
            cmd(mc, "celestianail strikeview anomalyuse");     // 42 格外正对天钉腰部
        });
        int u0 = h0 + 30;
        at(u0, mc -> {
            trackNail = nearestNail(mc);
            var r = mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND);
            CelestiaNailMod.LOG.info("AUTOTEST eitr use result: {}", r);
        });
        at(u0 + 4, mc -> CelestiaNailMod.LOG.info("AUTOTEST anomaly={}", trackNail != null && trackNail.hasAnomaly()));
        String[][] near = {{"7", "a_orb_0.35s"}, {"26", "b_seal_1.3s"}, {"50", "c_fly_2.5s"}, {"60", "c2_fly_3.0s"}, {"64", "d_enter_3.2s"},
                {"92", "e_crack_4.6s"}, {"124", "f_crack_6.2s"}};
        for (String[] e : near) at(u0 + Integer.parseInt(e[0]), mc -> shot(mc, px + e[1]));
        at(u0 + 126, mc -> cmd(mc, "celestianail strikeview anomalycrack"));
        at(u0 + 146, mc -> shot(mc, px + "g_crack_close_7.3s"));
        at(u0 + 148, mc -> cmd(mc, "celestianail strikeview anomalymid"));
        String[][] mid = {{"166", "h_beam_8.3s"}, {"180", "i_bloom_9.0s"}, {"192", "j_bloom_9.6s"}, {"240", "k_full_12s"}};
        for (String[] e : mid) at(u0 + Integer.parseInt(e[0]), mc -> shot(mc, px + e[1]));
        at(u0 + 245, mc -> cmd(mc, "celestianail strikeview anomalywide"));
        at(u0 + 290, mc -> shot(mc, px + "l_wide"));
        at(u0 + 295, mc -> cmd(mc, "celestianail strikeview anomalycross"));
        at(u0 + 340, mc -> shot(mc, px + "m_cross"));
        at(u0 + 345, mc -> cmd(mc, "celestianail strikeview ringbelow"));
        at(u0 + 390, mc -> shot(mc, px + "n_below"));
        done(u0 + 400);
    }

    /**
     * 圣土化：先真打一次（有坑、树叶被吹光）→ 坑里那根直接变成悬浮 + 9 秒前触发的异象 → 看圣土块零星冒出来
     * → 快进到一块正要冒出来的时刻、站在旁边拍"代码错误式"的闪现 → 快进 2 / 5 / 12 个游戏日，俯视 + 平视看荒漠化
     * → 生存模式站在白色荒漠上（轻度圣土化）→ 站进一块圣土（透镜折射、白心、倒下）。
     */
    private static void sanctScenario(boolean night) {
        String px = night ? "sanctnight_" : "sanct_";
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamemode creative");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        int a0 = 360;
        at(a0, mc -> cmd(mc, "celestianail testanomaly 9"));
        at(a0 + 2, mc -> cmd(mc, "celestianail strikeview sanctwide"));
        // 在之后要站进去的那块圣土下面挖一个洞（地面以下 7–11 格），检查圣土是立体的：洞里也有光柱、也会被圣土化
        at(a0 + 6, mc -> {
            var p = pickEnterPatch(mc, false);
            if (p == null) { CelestiaNailMod.LOG.error("AUTOTEST no patch for cave"); return; }
            int[] c = centerCell(p);
            cmd(mc, "celestianail testcave " + c[0] + " " + c[1]);
            CelestiaNailMod.LOG.info("AUTOTEST cave under patch {} (appear {})", p.index, p.appear);
        });
        at(a0 + 40, mc -> shot(mc, px + "a_t11s"));
        at(a0 + 120, mc -> shot(mc, px + "b_t15s"));
        at(a0 + 330, mc -> shot(mc, px + "c_t25s"));
        // 闪现特写：找一块离天钉 25 格以外、够大的块，把时间拨到它出现前 0.6 秒，站在 14 格外看
        int g0 = a0 + 340;
        double[] gp = new double[3];
        at(g0, mc -> {
            var e = sanctNail(mc);
            if (e == null) return;
            SanctifiedZones.Patch pick = null;
            for (var p : SanctifiedZones.layout(e.id(), e.x(), e.z()).patches) {
                if (p.nailDist > 25 && p.nailDist < 120 && p.cells() > 100) { pick = p; break; }
            }
            if (pick == null) { CelestiaNailMod.LOG.error("AUTOTEST no patch for glitch"); return; }
            gp[0] = pick.cx; gp[1] = pick.cz; gp[2] = pick.appear;
            double dx = pick.cx - e.x(), dz = pick.cz - e.z(), len = Math.max(1e-3, Math.hypot(dx, dz));
            double ox = pick.cx + dx / len * (pick.reach() + 6), oz = pick.cz + dz / len * (pick.reach() + 6);
            int gy = dev.celestianail.client.render.SanctifiedZoneRenderer.ground(mc.level, (int) Math.floor(ox), (int) Math.floor(oz));
            float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + 180.0);
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %d %.2f %.1f 38", ox, gy + 11, oz, yaw));
            cmd(mc, String.format(java.util.Locale.ROOT, "celestianail sanctify set %.2f", pick.appear - 0.6));
            CelestiaNailMod.LOG.info("AUTOTEST glitch patch {} appear {} dist {}", pick.index, pick.appear, pick.nailDist);
        });
        int[] gshots = {14, 17, 20, 23, 26, 30, 36, 50, 80};
        for (int k = 0; k < gshots.length; k++) {
            String name = String.format("d_glitch_%02d", k);
            at(g0 + gshots[k], mc -> shot(mc, px + name));
        }
        // 快进：2 / 5 / 12 个游戏日。每次等 10 秒让附近区块处理完再拍（俯视在云层下面，关掉云）
        String[][] days = {{"2400", "e_day2"}, {"6000", "f_day5"}, {"14400", "g_day12"}};   // 自动测试时区块每 5 秒处理一遍，水每遍降 6 格
        int[] clouds = {0};
        int d0 = g0 + 100;
        for (int k = 0; k < days.length; k++) {
            String[] dd = days[k];
            int t0 = d0 + k * 420;
            at(t0, mc -> {
                if (k0(dd)) { clouds[0] = mc.options.cloudStatus().get().ordinal(); }
                mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
                cmd(mc, "celestianail sanctify set " + dd[0]);
                cmd(mc, "celestianail strikeview sanctmap");
            });
            at(t0 + 230, mc -> shot(mc, px + dd[1] + "_map"));
            at(t0 + 235, mc -> cmd(mc, "celestianail strikeview sanctground"));
            at(t0 + 300, mc -> shot(mc, px + dd[1] + "_ground"));
            at(t0 + 305, mc -> cmd(mc, "celestianail strikeview sanctouter"));     // 外圈：草木褪色
            at(t0 + 410, mc -> shot(mc, px + dd[1] + "_outer"));
        }
        int dw = d0 + days.length * 420;                              // 再等 20 秒（4 遍），看水退干、坑整理成阶梯
        at(dw, mc -> cmd(mc, "celestianail strikeview sanctground"));
        at(dw + 400, mc -> shot(mc, px + "g_day12_ground_later"));
        at(dw + 405, mc -> cmd(mc, "celestianail strikeview crater"));
        at(dw + 470, mc -> shot(mc, px + "g_day12_crater"));
        // 轻度圣土化：生存模式站在天钉附近的白色荒漠上（不在圣土块里）
        int w0 = dw + 480;
        int[] oldScale = {2};
        at(w0, mc -> {
            mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.values()[clouds[0]]);
            oldScale[0] = mc.options.guiScale().get();
            mc.options.guiScale().set(4);
            mc.resizeDisplay();
            mc.options.hideGui = false;
            var e = sanctNail(mc);
            if (e == null) return;
            var lay = SanctifiedZones.layout(e.id(), e.x(), e.z());
            double t = ClientNails.anomalySeconds(e, mc.level, 0);
            long seed = dev.celestianail.sanct.SanctifiedWorld.seed(e.id());
            int[] spot = null;
            for (int r = 70; r < 150 && spot == null; r += 3) {
                for (int a = 0; a < 24 && spot == null; a++) {
                    int x = (int) Math.floor(e.x() + r * Math.cos(a * Math.PI / 12)), z = (int) Math.floor(e.z() + r * Math.sin(a * Math.PI / 12));
                    boolean clear = true;
                    for (int dx = -5; dx <= 5 && clear; dx++) for (int dz = -5; dz <= 5 && clear; dz++) if (lay.at(x + dx, z + dz, t) != null) clear = false;
                    if (clear && dev.celestianail.sanct.SanctifiedWorld.stage(seed, x, z, Math.hypot(x - e.x(), z - e.z()), t) >= 3.7) spot = new int[]{x, z};
                }
            }
            if (spot == null) { CelestiaNailMod.LOG.error("AUTOTEST no wasteland spot"); return; }
            int gy = dev.celestianail.client.render.SanctifiedZoneRenderer.ground(mc.level, spot[0], spot[1]);
            float yaw = (float) Math.toDegrees(Math.atan2(-(e.x() - spot[0]), e.z() - spot[1])) + 150f;   // 大致背对天钉，看开阔的荒漠
            cmd(mc, "gamemode survival");
            cmd(mc, "effect give @s minecraft:fire_resistance 120 0 true");
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %d.5 %d %d.5 %.1f 4", spot[0], gy, spot[1], yaw));
        });
        at(w0 + 70, mc -> {
            shot(mc, px + "h_wasteland");
            if (mc.player != null) CelestiaNailMod.LOG.info("AUTOTEST wasteland health {} effects {}", mc.player.getHealth(), mc.player.getActiveEffects());
        });
        // 洞穴：站进挖好的洞里（圣土块正下方）
        at(w0 + 80, mc -> {
            cmd(mc, "effect clear @s minecraft:slowness");
            cmd(mc, "celestianail testcave tp");
        });
        at(w0 + 140, mc -> {
            shot(mc, px + "o_cave");
            if (mc.player != null) CelestiaNailMod.LOG.info("AUTOTEST cave health {} effect {}", mc.player.getHealth(), mc.player.getEffect(CelestiaNailMod.SANCTIFIED.get()));
        });
        // 站进一块圣土：坑外平地上、离天钉 60–220 格、够大的一块；站在块里靠外的一侧，面朝块中心（光柱在眼前）
        int e0 = w0 + 160;
        at(e0, mc -> {
            var e = sanctNail(mc);
            if (e == null) return;
            SanctifiedZones.Patch best = pickEnterPatch(mc, true);
            if (best == null) { CelestiaNailMod.LOG.error("AUTOTEST no patch to enter"); return; }
            double dx = best.cx - e.x(), dz = best.cz - e.z(), len = Math.max(1e-3, Math.hypot(dx, dz));
            int[] c = null;
            for (double k = best.reach() * 0.6; k >= 0 && c == null; k -= 1) {
                int x = (int) Math.floor(best.cx + dx / len * k), z = (int) Math.floor(best.cz + dz / len * k);
                if (best.contains(x, z)) c = new int[]{x, z};
            }
            if (c == null) c = centerCell(best);
            float yaw = (float) (Math.toDegrees(Math.atan2(-(best.cx - c[0]), best.cz - c[1])));
            int gy = dev.celestianail.client.render.SanctifiedZoneRenderer.ground(mc.level, c[0], c[1]);
            cmd(mc, "effect clear @s");                                   // 洞里中的圣土化清掉、回满血，进圣土块从 0 级算
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
            cmd(mc, "effect give @s minecraft:fire_resistance 120 0 true");
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %d.5 %d %d.5 %.1f 2", c[0], gy, c[1], yaw));
            // 前面放一头牛：在圣土里倒下时碎成白色小方块
            double fx = c[0] + 0.5 - Math.sin(Math.toRadians(yaw)) * 3.5, fz = c[1] + 0.5 + Math.cos(Math.toRadians(yaw)) * 3.5;
            cmd(mc, String.format(java.util.Locale.ROOT, "summon cow %.1f %d %.1f {NoAI:1b}", fx, gy, fz));
            CelestiaNailMod.LOG.info("AUTOTEST enter patch {} dist {} cells {}", best.index, best.nailDist, best.cells());
        });
        String[][] in = {{"8", "i_enter_0.3s"}, {"32", "j_in_1.5s"}, {"85", "k_in_4s"}, {"128", "l_in_6.4s"}, {"138", "l_in_6.9s"}, {"146", "l_in_7.3s"}, {"156", "l_in_7.8s"}, {"190", "m_in_9s"}, {"300", "n_dead"}};
        for (String[] e : in) at(e0 + Integer.parseInt(e[0]), mc -> {
            shot(mc, px + e[1]);
            if (mc.player != null) CelestiaNailMod.LOG.info("AUTOTEST health {} effect {}", mc.player.getHealth(),
                    mc.player.getEffect(CelestiaNailMod.SANCTIFIED.get()));
        });
        at(e0 + 310, mc -> { mc.options.guiScale().set(oldScale[0]); mc.resizeDisplay(); });
        done(e0 + 315);
    }

    /** 只看屏幕透镜：不放天钉，直接给自己挂圣土化状态（等级 1 → 3），界面 4 倍。 */
    private static void lensScenario() {
        int[] oldScale = {2};
        at(30, mc -> {
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "tp @s 49.5 100 29.5 0 10");
            cmd(mc, "gamemode creative");
        });
        at(60, mc -> {
            oldScale[0] = mc.options.guiScale().get();
            mc.options.guiScale().set(4);
            mc.resizeDisplay();
            mc.options.hideGui = false;
            cmd(mc, "effect give @s celestianail:sanctified 60 1 true");
        });
        at(70, mc -> shot(mc, "lens_a_0.5s"));
        at(110, mc -> shot(mc, "lens_b_2.5s"));
        at(112, mc -> cmd(mc, "effect give @s celestianail:sanctified 60 3 true"));
        at(190, mc -> shot(mc, "lens_c_strong"));
        at(195, mc -> { mc.options.guiScale().set(oldScale[0]); mc.resizeDisplay(); });
        done(200);
    }

    /** 坑外平地上、离天钉 60–220 格里最大的一块（requireAppeared：只挑已经出现的）。 */
    private static SanctifiedZones.Patch pickEnterPatch(Minecraft mc, boolean requireAppeared) {
        var e = sanctNail(mc);
        if (e == null) return null;
        double t = ClientNails.anomalySeconds(e, mc.level, 0);
        SanctifiedZones.Patch best = null;
        for (var p : SanctifiedZones.layout(e.id(), e.x(), e.z()).patches) {
            if (p.cells() < 180 || p.nailDist < 60 || p.nailDist > 220) continue;
            if (requireAppeared && p.appear + SanctifiedZones.GROW + 1 > t) continue;
            if (best == null || p.cells() > best.cells()) best = p;
        }
        return best;
    }

    private static boolean k0(String[] dd) { return dd[0].equals("2400"); }

    /**
     * 圣土块的样子（对照 2026-11-13、2026-11-14 用户给的录屏）：异象后快进 40 分钟，挑一块单独的、够大的块（环境变量 NAIL_SANCT_PATCH 可以指定序号），
     * 然后把时间设到这块冒出来后 15 秒 / 5 分钟 / 20 分钟 / 1 小时，从同一个机位（块外 20 格的地上）各拍一张，看它怎么长大；
     * 长足以后再拍近景（块外 6 格，每 1/20 秒连拍 40 张拼动图）、站在块里面平视（像录屏那样走进圣土），夜里远景和里面各一张。
     */
    private static void sanctFxScenario() {
        String px = "sanctfx_";
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamemode creative");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        waitFor(299, "nail embedded", mc -> {
            var server = mc.getSingleplayerServer();
            if (server == null) return true;
            try {
                for (net.minecraft.world.entity.Entity e : server.overworld().getAllEntities())
                    if (e instanceof dev.celestianail.entity.CelestiaNailEntity n && n.getState() == dev.celestianail.entity.CelestiaNailEntity.STATE_EMBEDDED)
                        return true;
            } catch (RuntimeException ex) {
                return false;
            }
            return false;
        });
        at(300, mc -> cmd(mc, "celestianail testanomaly 9"));
        at(306, mc -> cmd(mc, "celestianail sanctify set 2400"));
        waitFor(308, "anomaly synced", mc -> sanctNail(mc) != null);
        at(310, DevAutoTest::sanctFxPick);
        // 长大的四个阶段：同一个机位
        double[] ages = {15, 300, 1200, 3600};
        for (int k = 0; k < ages.length; k++) {
            int t0 = 320 + 70 * k;
            double age = ages[k];
            String name = px + "g" + k + "_" + (int) age + "s";
            at(t0, mc -> { if (fxPatch != null) cmd(mc, String.format(java.util.Locale.ROOT, "celestianail sanctify set %.1f", fxPatch.appear + age)); });
            at(t0 + 4, mc -> sanctFxGo(mc, FXP[2] + 12, -2f, false));
            at(t0 + 30, mc -> { dev.celestianail.client.render.SanctifiedZoneRenderer.debugNanos = 0; dev.celestianail.client.render.SanctifiedZoneRenderer.debugFrames = 0; dev.celestianail.client.render.SanctifiedZoneRenderer.debugBakes = 0; });
            sanctFxLog(t0 + 58);
            snap(t0 + 60, name);
        }
        // 长足以后：近景连拍（拼动图）、站在里面、夜里
        at(600, mc -> sanctFxGo(mc, FXP[2] + 6, -6f, false));
        sanctFxLog(658);
        for (int k = 0; k < 40; k++) snap(660 + k, px + "n_near_" + String.format("%02d", k));
        at(705, mc -> sanctFxGo(mc, FXP[2] * 0.8, -4f, true));
        sanctFxLog(763);
        for (int k = 0; k < 20; k++) snap(765 + k * 2, px + "i_inside_" + String.format("%02d", k));
        at(808, mc -> cmd(mc, "time set 18000"));
        at(810, mc -> sanctFxGo(mc, FXP[2] + 12, -2f, false));
        snap(870, px + "x_night_far");
        at(875, mc -> sanctFxGo(mc, FXP[2] * 0.8, -4f, true));
        snap(935, px + "x_night_inside");
        at(939, mc -> lockRot = null);
        done(940);
    }

    private static void sanctFxLog(int t) {
        at(t, mc -> {
            var e = sanctNail(mc);
            if (e == null || fxPatch == null || mc.player == null) return;
            double tc = ClientNails.anomalySeconds(e, mc.level, 0f);
            var R = dev.celestianail.client.render.SanctifiedZoneRenderer.class;
            CelestiaNailMod.LOG.info("AUTOTEST sanctfx render vis {} box {} thin {} | target verts {} gy {}..{} missing {}",
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugVis, dev.celestianail.client.render.SanctifiedZoneRenderer.debugBox,
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugThin, dev.celestianail.client.render.SanctifiedZoneRenderer.debugPatchVerts,
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugGyMin, dev.celestianail.client.render.SanctifiedZoneRenderer.debugGyMax,
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugGyMissing);
            var ZR = dev.celestianail.client.render.SanctifiedZoneRenderer.class;
            long fr = Math.max(1, dev.celestianail.client.render.SanctifiedZoneRenderer.debugFrames);
            CelestiaNailMod.LOG.info("AUTOTEST sanctfx perf {} ms/frame over {} frames (bake {} ms/frame), bakes {}", String.format("%.2f",
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugNanos / 1e6 / fr), fr,
                    String.format("%.2f", dev.celestianail.client.render.SanctifiedZoneRenderer.debugBakeNanos / 1e6 / fr),
                    dev.celestianail.client.render.SanctifiedZoneRenderer.debugBakes);
            dev.celestianail.client.render.SanctifiedZoneRenderer.debugBakeNanos = 0;
            long[] sgm = dev.celestianail.client.render.SanctifiedZoneRenderer.debugSeg;
            StringBuilder sb = new StringBuilder();
            for (int q = 0; q < sgm.length; q++) { sb.append(String.format(" %d:%.2f", q, sgm[q] / 1e6 / fr)); sgm[q] = 0; }
            CelestiaNailMod.LOG.info("AUTOTEST sanctfx perf segments (ms/frame){}", sb);
            dev.celestianail.client.render.SanctifiedZoneRenderer.debugNanos = 0;
            dev.celestianail.client.render.SanctifiedZoneRenderer.debugFrames = 0;
            dev.celestianail.client.render.SanctifiedZoneRenderer.debugBakes = 0;
            CelestiaNailMod.LOG.info("AUTOTEST sanctfx client t {} age {} grow {} patch appear {} cam {} {} {} dist {} fps {}", String.format("%.1f", tc),
                    String.format("%.0f", tc - fxPatch.appear), String.format("%.2f", fxPatch.grow(tc)), String.format("%.1f", fxPatch.appear),
                    String.format("%.1f", mc.player.getX()), String.format("%.1f", mc.player.getY()),
                    String.format("%.1f", mc.player.getZ()), String.format("%.1f", Math.hypot(mc.player.getX() - FXP[0], mc.player.getZ() - FXP[1])),
                    mc.getFps());
        });
    }

    /** sanctFxScenario 选中的块：中心 x、z，半径，侧面方向 x、z。 */
    private static final double[] FXP = new double[6];
    private static SanctifiedZones.Patch fxPatch;

    private static void sanctFxPick(Minecraft mc) {
        var e = sanctNail(mc);
        if (e == null) { CelestiaNailMod.LOG.error("AUTOTEST sanctfx no nail"); return; }
        // 像录屏那样单独的一簇：离天钉 150–500 格（那里块稀），镜头站的地方（块外 35 格，试 16 个方向）和视线上都不能有别的块
        var patches = SanctifiedZones.layout(e.id(), e.x(), e.z()).patches;
        SanctifiedZones.Patch pick = null;
        double bestDx = 0, bestDz = 0;
        String forced = System.getenv("NAIL_SANCT_PATCH");
        if (forced != null) {
            int fi = Integer.parseInt(forced.trim().split(":")[0]);
            for (var p : patches) if (p.index == fi) pick = p;
            // 方向：默认从 +z 那边看（和 2026-11-14 改之前那组截图一样），"序号:角度" 可以指定
            double ang = forced.contains(":") ? Math.toRadians(Double.parseDouble(forced.split(":")[1])) : Math.PI / 2;
            bestDx = Math.cos(ang); bestDz = Math.sin(ang);
        }
        search:
        for (int pass = 0; pass < 2 && pick == null; pass++) {
            for (var p : patches) {
                if (p.appear > 2300 || p.nailDist < 280 || p.nailDist > 1200 || p.cells() < (pass == 0 ? 120 : 60)) continue;
                for (int a = 0; a < 16; a++) {
                    double ang = a * Math.PI / 8, ux = Math.cos(ang), uz = Math.sin(ang);
                    boolean clear = true;
                    for (var q : patches) {
                        if (q == p || q.appear > p.appear + 3700) continue;
                        // 镜头到块中心这段线上每隔 3 格查一次
                        for (double s = p.reach() + 2; s <= p.reach() + 14 && clear; s += 3) {
                            double x = p.cx + ux * s, z = p.cz + uz * s;
                            if (Math.hypot(x - q.cx, z - q.cz) < q.reach() + 4) clear = false;
                        }
                        if (!clear) break;
                    }
                    if (clear && openView(mc, p.cx, p.cz, p.cx + ux * (p.reach() + 12), p.cz + uz * (p.reach() + 12)) && flatZone(mc, p)) {
                        pick = p; bestDx = ux; bestDz = uz; break search;
                    }
                }
            }
        }
        if (pick == null) { CelestiaNailMod.LOG.error("AUTOTEST sanctfx no patch"); return; }
        // 对准光柱实际分布的中心（各格的平均位置），不是块的名义中心
        double sx = 0, sz = 0;
        int nm = 0;
        boolean[] mask = pick.mask();
        for (int q = 0; q < mask.length; q++) if (mask[q]) { sx += pick.minX() + q % pick.w() + 0.5; sz += pick.minZ() + q / pick.w() + 0.5; nm++; }
        // 对准主尖塔（块中心，见 SanctifiedZoneRenderer.spires）
        FXP[0] = pick.cx; FXP[1] = pick.cz; FXP[2] = pick.reach(); FXP[3] = bestDx; FXP[4] = bestDz;
        FXP[5] = pick.maxHeight;
        fxPatch = pick;
        dev.celestianail.client.render.SanctifiedZoneRenderer.debugPatch = pick.index;
        CelestiaNailMod.LOG.info("AUTOTEST sanctfx patch {} at {} {} reach {} cells {} maxH {} dist {}", pick.index,
                String.format("%.1f", pick.cx), String.format("%.1f", pick.cz), String.format("%.1f", pick.reach()), pick.cells(),
                String.format("%.1f", pick.maxHeight), String.format("%.1f", pick.nailDist));
    }

    /**
     * 能不能从 (cx, cz)（地面上方 6 格）看到块中心 (tx, tz)：块中心是陆地，视线上（往块中心地面上方 4 格看）每隔 1.5 格查一次没有方块和树叶挡着。
     * 问本地服务器（没生成的区块让它生成），客户端线程等它算完。
     */
    private static boolean openView(Minecraft mc, double tx, double tz, double cx, double cz) {
        var server = mc.getSingleplayerServer();
        if (server == null) return true;
        try {
            return server.submit(() -> {
                var level = server.overworld();
                var H = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
                int tbx = (int) Math.floor(tx), tbz = (int) Math.floor(tz), cbx = (int) Math.floor(cx), cbz = (int) Math.floor(cz);
                level.getChunk(tbx >> 4, tbz >> 4);
                level.getChunk(cbx >> 4, cbz >> 4);
                int ty = level.getHeight(H, tbx, tbz), cy = level.getHeight(H, cbx, cbz);
                if (!level.getFluidState(new net.minecraft.core.BlockPos(tbx, ty - 1, tbz)).isEmpty()) return false;
                // 只要没有树林的地方（新生成的区块，树是之后邻居区块生成时才长进来的，提前查方块查不准）
                for (var bp : new net.minecraft.core.BlockPos[]{new net.minecraft.core.BlockPos(tbx, ty, tbz), new net.minecraft.core.BlockPos(cbx, cy, cbz)}) {
                    String bn = level.getBiome(bp).unwrapKey().map(k -> k.location().getPath()).orElse("");
                    if (!(bn.equals("plains") || bn.equals("sunflower_plains") || bn.equals("snowy_plains") || bn.equals("desert") || bn.equals("beach")
                            || bn.equals("meadow") || bn.equals("savanna"))) return false;
                }
                if (Math.abs(cy - ty) > 3) return false;                    // 平地：镜头和塔的地面差不多高
                double ex = cx, ey = cy + 6 + 1.62, ez = cz, gx = tx, gy = ty + 4, gz = tz;
                double len = Math.hypot(gx - ex, gz - ez);
                net.minecraft.core.BlockPos.MutableBlockPos q = new net.minecraft.core.BlockPos.MutableBlockPos();
                for (double d = 0; d < len - 8; d += 1.5) {
                    double f = d / len;
                    q.set(Math.floor(ex + (gx - ex) * f), Math.floor(ey + (gy - ey) * f), Math.floor(ez + (gz - ez) * f));
                    level.getChunk(q.getX() >> 4, q.getZ() >> 4);
                    if (!level.getBlockState(q).isAir()) return false;
                }
                return true;
            }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            return false;
        }
    }

    /** 整块是平地：块中心和离中心 0.35 / 0.7 个半径的 8 个点地面高低差不超过 3 格、都不是水（像录屏那样平地上的一片）。 */
    private static boolean flatZone(Minecraft mc, SanctifiedZones.Patch p) {
        var server = mc.getSingleplayerServer();
        if (server == null) return true;
        try {
            return server.submit(() -> {
                var level = server.overworld();
                var H = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
                int mn = Integer.MAX_VALUE, mx = Integer.MIN_VALUE;
                for (int k = 0; k <= 8; k++) {
                    double r = k == 0 ? 0 : (k % 2 == 1 ? 0.35 : 0.7) * p.reach(), a = k * Math.PI / 4;
                    int bx = (int) Math.floor(p.cx + Math.cos(a) * r), bz = (int) Math.floor(p.cz + Math.sin(a) * r);
                    level.getChunk(bx >> 4, bz >> 4);
                    int y = level.getHeight(H, bx, bz);
                    if (!level.getFluidState(new net.minecraft.core.BlockPos(bx, y - 1, bz)).isEmpty()) return false;
                    mn = Math.min(mn, y); mx = Math.max(mx, y);
                }
                return mx - mn <= 3;
            }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            return false;
        }
    }

    /** (x, z) 的地面不是水（问本地服务器，没生成的区块让它生成；客户端线程等它算完）。 */
    private static boolean onLand(Minecraft mc, double x, double z) {
        var server = mc.getSingleplayerServer();
        if (server == null) return true;
        try {
            return server.submit(() -> {
                var level = server.overworld();
                int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
                level.getChunk(bx >> 4, bz >> 4);
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                return level.getFluidState(new net.minecraft.core.BlockPos(bx, y - 1, bz)).isEmpty();
            }).get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 站到选中那块的侧面、离块中心 off 格的地方，看向块中心（pitch 是在"对准块中心上方 0.45 H"的基础上再加的角度，正数往下看）。
     * standing：站在地上（块里面平视，像录屏那样）；否则浮在视线上树冠和地形的最高处之上 2 格。
     */
    private static void sanctFxGo(Minecraft mc, double off, float pitch, boolean standing) {
        var server = mc.getSingleplayerServer();
        if (server == null || server.getPlayerList().getPlayers().isEmpty()) return;
        var sp = server.getPlayerList().getPlayers().get(0);
        server.execute(() -> {
            var level = server.overworld();
            double ox = FXP[0] + FXP[3] * off, oz = FXP[1] + FXP[4] * off;
            var MB = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING;              // 含树叶
            var NL = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
            double top = -1e9;
            level.getChunk((int) Math.floor(ox) >> 4, (int) Math.floor(oz) >> 4);
            int oy = level.getHeight(NL, (int) Math.floor(ox), (int) Math.floor(oz));
            if (!standing) {
                // 视线上（镜头到块外缘）树冠和地形的最高点：镜头放在它上面 2 格，从上面看过去，不会被挡
                for (double f = 0; f <= 1.0; f += 0.04) {
                    double px2 = ox + (FXP[0] - ox) * f, pz2 = oz + (FXP[1] - oz) * f;
                    if (Math.hypot(px2 - FXP[0], pz2 - FXP[1]) < FXP[2]) break;
                    level.getChunk((int) Math.floor(px2) >> 4, (int) Math.floor(pz2) >> 4);
                    top = Math.max(top, level.getHeight(MB, (int) Math.floor(px2), (int) Math.floor(pz2)));
                }
            }
            level.getChunk((int) Math.floor(FXP[0]) >> 4, (int) Math.floor(FXP[1]) >> 4);
            int ty = level.getHeight(NL, (int) Math.floor(FXP[0]), (int) Math.floor(FXP[1]));
            // 站在里面：像录屏的第三人称镜头那样离地 2.6 格、平视（pitch 直接是俯仰角）
            double eye = standing ? oy + 2.6 : Math.max(top + 2, ty + 3), aim = ty + FXP[5] * 0.45, hd = Math.hypot(FXP[0] - ox, FXP[1] - oz);
            float yaw = (float) Math.toDegrees(Math.atan2(-(FXP[0] - ox), FXP[1] - oz));
            float pt = standing ? pitch : (float) Math.toDegrees(Math.atan2(eye - aim, hd)) + pitch * 0.25f;
            sp.getAbilities().flying = !standing;
            sp.onUpdateAbilities();
            sp.teleportTo(level, ox, eye - 1.62, oz, yaw, pt);
            lockRot = new float[]{yaw, pt};
            CelestiaNailMod.LOG.info("AUTOTEST sanctfx view {} {} {} yaw {} pitch {} (block top {} ground {})", String.format("%.1f", ox),
                    String.format("%.1f", eye), String.format("%.1f", oz), String.format("%.0f", yaw), String.format("%.0f", pt), top, ty);
        });
    }

    private static dev.celestianail.strike.NailRegistry.Entry sanctNail(Minecraft mc) {
        for (var e : ClientNails.all()) if (e.hasAnomaly()) return e;
        return null;
    }

    /** 离天钉最近、又够大（至少 120 列）、已经出现了的一块。 */
    private static SanctifiedZones.Patch biggestNearPatch(Minecraft mc) {
        var e = sanctNail(mc);
        if (e == null) return null;
        double t = ClientNails.anomalySeconds(e, mc.level, 0);
        SanctifiedZones.Patch best = null;
        for (var p : SanctifiedZones.layout(e.id(), e.x(), e.z()).patches) {
            if (p.appear + SanctifiedZones.GROW + 1 > t || p.cells() < 120 || p.nailDist < 15) continue;
            if (best == null || p.nailDist < best.nailDist) best = p;
        }
        return best;
    }

    /** 块里离中心最近的一列。 */
    private static int[] centerCell(SanctifiedZones.Patch p) {
        int bx = (int) Math.floor(p.cx), bz = (int) Math.floor(p.cz);
        int[] best = {bx, bz};
        double bd = Double.MAX_VALUE;
        for (int j = 0; j < p.h(); j++) for (int i = 0; i < p.w(); i++) {
            if (!p.mask()[j * p.w() + i]) continue;
            double d = Math.hypot(p.minX() + i + 0.5 - p.cx, p.minZ() + j + 0.5 - p.cz);
            if (d < bd) { bd = d; best = new int[]{p.minX() + i, p.minZ() + j}; }
        }
        return best;
    }

    /** 一次完整打击：打击在第 41 tick 开始，t 秒对应 41 + 20t tick。机位在目标南边 320 格。 */
    private static void strikeScenario() {
        int s0 = 41;
        at(30, mc -> cmd(mc, "tp @s 49.5 100 29.5"));   // 出生点随机，固定位置保证每次机位一样
        at(40, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "celestianail teststrike");
        });
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        shotAt(s0, 1.5, "a_flash_1.5s");
        shotAt(s0, 5.0, "b_flash_5s");
        // 7.5 s 起换到云层上方的跟拍机位，每帧对准下落中的天钉
        at(s0 + 150, mc -> cmd(mc, "celestianail strikeview track"));
        at(s0 + 152, mc -> tracking = true);
        shotAt(s0, 7.6, "c0_track_7.6s");
        shotAt(s0, 7.9, "c_flash_peak_7.9s");
        shotAt(s0, 8.1, "c2_breakout_8.1s");
        shotAt(s0, 8.3, "d_reveal_8.3s");
        shotAt(s0, 8.7, "e_mach_8.7s");
        shotAt(s0, 9.2, "f_plunge_9.2s");
        shotAt(s0, 9.6, "g_plunge_9.6s");
        shotAt(s0, 9.9, "g2_ground_glow_9.9s");
        at(s0 + 199, mc -> tracking = false);
        shotAt(s0, 10.05, "h_impact_frame1");
        shotAt(s0, 10.15, "i_impact_frame2");
        shotAt(s0, 10.25, "j_impact_frame3");
        shotAt(s0, 10.6, "k_white_fade");
        shotAt(s0, 12.0, "l_dust_12s");
        at(s0 + 300, mc -> cmd(mc, "celestianail strikeview crater"));
        shotAt(s0, 18.0, "m_crater_18s");
        at(s0 + 364, mc -> cmd(mc, "celestianail strikeview near"));
        shotAt(s0, 21.0, "n_nail_21s");
        done(s0 + 425);
    }

    /**
     * 录像：游戏窗口浮在最上层，由外部的 macOS screencapture 实时录制窗口区域（逐帧截图太慢，会拍到同一帧）。
     * 进世界后先等 10 秒让录屏启动；0–7.5 s 远处仰望高空星芒；7.5–10 s 云层上方跟拍下落；命中后停在原处看冲击和尘土；13 s 起俯视坑。
     */
    private static void videoScenario() {
        int s0 = 201;
        at(150, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "time set 6000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
        });
        at(160, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 - 1, mc -> {
            cmd(mc, "celestianail teststrike");
            CelestiaNailMod.LOG.info("AUTOTEST video strike start");
        });
        at(s0 + 1, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 + 150, mc -> cmd(mc, "celestianail strikeview track"));
        at(s0 + 152, mc -> tracking = true);
        at(s0 + 199, mc -> tracking = false);
        at(s0 + 260, mc -> cmd(mc, "celestianail strikeview crater"));
        done(s0 + 340);
    }

    /**
     * 升空：打一次 → 坑底的碎片 → 飞到天钉旁边模拟右键（走真实的交互路径）→ 远处跟拍 20 秒升空 → 悬浮后拍碎片环特写。
     * video=true 时不截图，配合外部录屏，并且先等 10 秒让录屏启动。
     */
    private static void riseScenario(boolean video) {
        riseScenario(video, false);
    }

    private static void riseScenario(boolean video, boolean night) {
        int s0 = video ? 201 : 41;
        String px = night ? "night_" : "";
        at(s0 - 41 + 40, mc -> {
            mc.options.hideGui = !video;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
        });
        at(s0 - 1, mc -> {
            cmd(mc, "celestianail teststrike");
            CelestiaNailMod.LOG.info("AUTOTEST rise strike start");
        });
        at(s0 + 1, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 + 240, mc -> cmd(mc, "celestianail strikeview crater"));
        if (!video) at(s0 + 300, mc -> shot(mc, px + "rise_0_crater_fragments"));
        at(s0 + 310, mc -> cmd(mc, "celestianail strikeview activate"));
        at(s0 + 316, mc -> {
            dev.celestianail.entity.CelestiaNailEntity nail = nearestNail(mc);
            if (nail == null) { CelestiaNailMod.LOG.error("AUTOTEST no nail to activate"); return; }
            var r = mc.gameMode.interact(mc.player, nail, net.minecraft.world.InteractionHand.MAIN_HAND);
            CelestiaNailMod.LOG.info("AUTOTEST interact result: {}", r);
            trackNail = nail;
        });
        int r0 = s0 + 317;
        at(s0 + 318, mc -> cmd(mc, "celestianail strikeview shake"));          // 近处看 4 秒挣脱时的震动
        at(r0 + 80, mc -> cmd(mc, "celestianail strikeview rise"));
        at(r0 + 82, mc -> tracking = true);
        if (!video) {
            double[] ts = {1.5, 4, 7, 10, 13, 16, 19, 23};
            for (double t : ts) at(r0 + (int) Math.round(t * 20), mc -> shot(mc, px + String.format("rise_%04.1fs", t)));
        }
        at(r0 + 470, mc -> tracking = false);
        at(r0 + 475, mc -> cmd(mc, "celestianail strikeview ringwide"));
        if (!video) at(r0 + 530, mc -> shot(mc, px + "rise_ring_wide"));
        at(r0 + 540, mc -> cmd(mc, "celestianail strikeview ringbelow"));
        if (!video) at(r0 + 590, mc -> shot(mc, px + "rise_ring_below"));
        if (!video) {
            // 回看坑底：天钉升走后光源要跟着走，坑里不能留下亮斑
            at(r0 + 595, mc -> cmd(mc, "celestianail strikeview crater"));
            at(r0 + 645, mc -> shot(mc, px + "rise_crater_after"));
        }
        done(r0 + 655);
    }

    /**
     * 白天：远处低角度看冲击波穹顶、凝结云、尘烟，然后高空俯瞰剥掉的树叶和零星火点。
     * 夜间：从落点南边 110 格看地面被星芒、等离子光、火球依次照亮，最后看火点。
     */
    private static void impactScenario(boolean night) {
        int s0 = 41;
        at(40, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick true");
            cmd(mc, "celestianail teststrike");
        });
        if (night) {
            at(42, mc -> cmd(mc, "celestianail strikeview groundwide"));
            shotAt(s0, 0.5, "night_a_before");
            shotAt(s0, 4.0, "night_b_star_4s");
            shotAt(s0, 7.95, "night_c_cover_8s");
            shotAt(s0, 9.6, "night_d_plasma_9.6s");
            shotAt(s0, 10.8, "night_e_impact_light");
            shotAt(s0, 12.5, "night_f_glow_12.5s");
            shotAt(s0, 18.0, "night_g_fires_18s");
            at(s0 + 362, mc -> cmd(mc, "celestianail strikeview overview"));
            shotAt(s0, 21.0, "night_h_overview_21s");
            done(s0 + 430);
        } else {
            at(42, mc -> cmd(mc, "celestianail strikeview farlow"));
            for (double t : new double[]{10.35, 10.5, 10.65, 10.85, 11.2, 12.0, 14.0})
                shotAt(s0, t, String.format("impact_%05.2fs", t));
            at(s0 + 300, mc -> cmd(mc, "celestianail strikeview overview"));
            shotAt(s0, 17.5, "impact_overview_17.5s");
            at(s0 + 352, mc -> cmd(mc, "celestianail strikeview groundwide"));
            shotAt(s0, 20.0, "impact_ground_20s");
            done(s0 + 410);
        }
    }

    /**
     * 展示录像（配合外部录屏）：进世界后等 10 秒让录屏启动。
     * 0–7.5 s 远处仰望星芒（1.6–6.6 s 举望远镜）→ 7.5–9.95 s 云上跟拍下落 → 命中时切到远处低角度看冲击波穹顶
     * → 13 s 近处看尘烟、火点、吹光的树 → 17 s 右键天钉 → 跟拍 20 s 升空 → 碎片环 → 用地原胚质 → 裂开剥落 → 光柱和十字星展开。
     */
    private static void showcase(boolean night) {
        int s0 = 201;
        at(150, mc -> {
            mc.options.hideGui = false;
            cmd(mc, "time set " + (night ? 18000 : 6000));
            cmd(mc, "weather clear");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick true");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:spyglass");
        });
        at(160, mc -> cmd(mc, "celestianail strikeview far"));
        at(s0 - 1, mc -> {
            cmd(mc, "celestianail teststrike");
            CelestiaNailMod.LOG.info("AUTOTEST showcase strike start {}", mc.level.getGameTime());
        });
        at(s0 + 1, mc -> cmd(mc, "celestianail strikeview far"));
        // 1.6–6.6 s 举起望远镜：光团正中勉强看得清天钉
        at(s0 + 3, mc -> tracking = true);
        at(s0 + 32, mc -> mc.options.keyUse.setDown(true));
        at(s0 + 132, mc -> mc.options.keyUse.setDown(false));
        at(s0 + 150, mc -> cmd(mc, "celestianail strikeview track"));
        at(s0 + 198, mc -> { tracking = false; cmd(mc, "celestianail strikeview farlow"); });
        at(s0 + 260, mc -> cmd(mc, "celestianail strikeview groundwide"));
        at(s0 + 335, mc -> cmd(mc, "celestianail strikeview activate"));
        at(s0 + 341, mc -> {
            dev.celestianail.entity.CelestiaNailEntity nail = nearestNail(mc);
            if (nail == null) { CelestiaNailMod.LOG.error("AUTOTEST no nail to activate"); return; }
            CelestiaNailMod.LOG.info("AUTOTEST interact result: {}", mc.gameMode.interact(mc.player, nail, net.minecraft.world.InteractionHand.MAIN_HAND));
            trackNail = nail;
        });
        at(s0 + 345, mc -> cmd(mc, "celestianail strikeview rise"));
        at(s0 + 347, mc -> tracking = true);
        at(s0 + 745, mc -> { tracking = false; cmd(mc, "celestianail strikeview riseclose"); });
        // 悬浮之后：拿出地原胚质，正对天钉腰部使用 → 封印散开、金球飞入、裂开剥落 → 远处看光柱上冲、十字星展开
        at(s0 + 800, mc -> {
            mc.options.hideGui = true;                       // 隐藏手和界面：光球出现在右手前方，别被手里的道具挡住
            cmd(mc, "item replace entity @s weapon.mainhand with celestianail:eitr");
            cmd(mc, "celestianail strikeview anomalyuse");
        });
        int u0 = s0 + 830;
        at(u0, mc -> {
            trackNail = nearestNail(mc);
            CelestiaNailMod.LOG.info("AUTOTEST eitr use result: {}", mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND));
        });
        at(u0 + 86, mc -> cmd(mc, "celestianail strikeview anomalycrack"));
        at(u0 + 128, mc -> cmd(mc, "celestianail strikeview anomalymid"));
        at(u0 + 250, mc -> cmd(mc, "celestianail strikeview anomalycross"));
        at(u0 + 350, mc -> cmd(mc, "celestianail strikeview anomalywide"));
        at(u0 + 410, mc -> CelestiaNailMod.LOG.info("AUTOTEST showcase end"));
        done(u0 + 412);
    }

    // ---- 灾变（极端天气） ----

    private static void stormSetup(String type, double seconds, boolean hover) {
        at(30, mc -> {
            mc.options.hideGui = true;
            cmd(mc, "time set 6000");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "weather clear");
            cmd(mc, "gamemode creative");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "tp @s 49.5 100 29.5");
        });
        at(40, mc -> cmd(mc, "celestianail teststrike"));
        at(42, mc -> cmd(mc, "celestianail strikeview far"));
        // 服务器刚启动时会卡（生成区块），天钉不一定在 300 tick 前落地；没落地就设灾变的话 testdisaster 找不到坑里那根，
        // 会在别处另放一根，结果出现两根天钉、两种灾变（2026-11-13 踩过）。所以先等看到插在坑里的天钉
        // 远景机位离天钉 320 格，客户端看不到这个实体，所以直接问本地服务器（另一个线程，读的时候撞上改动就下一 tick 再看）
        waitFor(299, "nail embedded", mc -> {
            var server = mc.getSingleplayerServer();
            if (server == null) return true;
            try {
                for (net.minecraft.world.entity.Entity e : server.overworld().getAllEntities())
                    if (e instanceof dev.celestianail.entity.CelestiaNailEntity n && n.getState() == dev.celestianail.entity.CelestiaNailEntity.STATE_EMBEDDED)
                        return true;
            } catch (RuntimeException ex) {
                return false;
            }
            return false;
        });
        at(300, mc -> cmd(mc, String.format(java.util.Locale.ROOT, "celestianail testdisaster %s %.0f%s", type, seconds, hover ? " hover" : "")));
        // 真实流程里灾变在落地一个游戏日后才开始，砸出来的火早灭了；测试是马上开始，先把残火灭掉，免得龙卷风一上来就被点着
        // 2026-11-15：找火范围放大到 120 格以后，砸坑点着的丛林大火（几百处火）会真的把龙卷风点成火龙卷（大火点得着是对的），
        // 测试要先拍没着火的样子：关掉火的蔓延再灭（关了以后剩下的火不灭也不蔓延，灭一次就干净），火龙卷那段用 burn / ignite 自己点
        if (type.equals("tornado")) at(301, mc -> { cmd(mc, "gamerule doFireTick false"); cmd(mc, "celestianail disaster extinguish"); });
        // 301 时镜头还在 320 格外，天钉附近的区块不一定加载着，灭不干净（2026-11-15 对比图那次就被剩下的几百处火点成了火龙卷）；镜头挪近以后再灭一次
        if (type.equals("tornado")) at(336, mc -> cmd(mc, "celestianail disaster extinguish"));
    }

    private static void view(int t, String v) {
        at(t, mc -> cmd(mc, "celestianail strikeview " + v));
    }

    private static void snap(int t, String name) {
        at(t, mc -> shot(mc, name));
    }

    private static void logPlayer(int t, String what) {
        at(t, mc -> {
            if (mc.player == null) return;
            CelestiaNailMod.LOG.info("AUTOTEST {} pos {} {} {} health {} frozen {} fire {} dayTime {} rain {}", what,
                    String.format("%.1f", mc.player.getX()), String.format("%.1f", mc.player.getY()), String.format("%.1f", mc.player.getZ()),
                    mc.player.getHealth(), mc.player.getTicksFrozen(), mc.player.isOnFire(), mc.level.getDayTime() % 24000, mc.level.getRainLevel(1f));
        });
    }

    /**
     * 龙卷风 + 沙尘暴：打一次 → 坑里那根变成悬浮 → 灾变刚开始（只有乌云）→ 漏斗往下伸 → 完全成形（远 / 中 / 近 / 沙尘暴里 / 风眼里）
     * → 快进到第 3、6 个游戏日看沙漠化和龙卷风的颜色 → 点着（火龙卷，白天 + 夜里）→ 生存模式站到风墙上被卷起来。
     */
    private static void tornadoScenario() {
        String px = "tornado_";
        stormSetup("tornado", 200, true);
        view(302, "stormnear");                              // 先靠近一下：加载附近的区块、取到地表的颜色
        view(340, "stormmid");
        snap(410, px + "a_t200_mid");
        at(415, mc -> cmd(mc, "celestianail disaster at 450"));
        snap(480, px + "b_t450_mid");
        at(485, mc -> cmd(mc, "celestianail disaster at 900"));
        view(487, "stormnear");
        snap(610, px + "c_t900_near");
        view(615, "stormfar");
        snap(690, px + "c_t900_far");
        view(695, "stormmid");
        snap(760, px + "c_t900_mid");
        view(765, "stormground");
        snap(890, px + "c_t900_ground");
        view(895, "stormeye");
        snap(970, px + "c_t900_eye");
        at(975, mc -> cmd(mc, "celestianail disaster at 3600"));
        view(977, "stormtop");
        at(1150, mc -> DisasterClient.debugClear = true);    // 俯视地表：关掉雾和云团，只看地形被改成了什么样
        snap(1190, px + "d_day3_top");
        view(1192, "stormmap");
        snap(1235, px + "d_day3_terrain");
        at(1238, mc -> DisasterClient.debugClear = false);
        view(1245, "stormfield");
        snap(1340, px + "d_day3_field");
        view(1345, "stormnear");
        snap(1430, px + "d_day3_near");
        view(1435, "stormmid");
        snap(1505, px + "d_day3_mid");
        at(1510, mc -> cmd(mc, "celestianail disaster at 7200"));
        view(1512, "stormtop");
        at(1690, mc -> DisasterClient.debugClear = true);
        snap(1722, px + "e_day6_top");
        view(1724, "stormmap");
        snap(1762, px + "e_day6_terrain");
        at(1765, mc -> DisasterClient.debugClear = false);
        view(1767, "stormfield");
        snap(1812, px + "e_day6_field");
        view(1815, "stormnear");
        snap(1860, px + "e_day6_near");
        // 火龙卷要大火（2026-11-15）：风墙边上点一小堆火（9 处）等 10 秒，应该点不着；再铺一大片（144 处，像一片林子烧起来），应该很快点着
        at(1862, mc -> cmd(mc, "celestianail disaster burn 9"));
        snap(1950, px + "f_small_fire");
        logTornadoFire(2062, "small-fire");
        at(2065, mc -> cmd(mc, "celestianail disaster burn 144"));
        logTornadoFire(2245, "big-fire-9s");
        logTornadoFire(2365, "big-fire-15s");
        snap(2370, px + "f_fire_natural");
        at(2375, mc -> cmd(mc, "celestianail disaster ignite"));          // 万一没点着也接着拍火龙卷（日志里看得出自然点着了没有）
        view(2380, "stormmid");
        snap(2445, px + "f_fire_mid");
        at(2450, mc -> cmd(mc, "time set 18000"));
        snap(2520, px + "f_fire_night_mid");
        view(2525, "stormnear");
        snap(2595, px + "f_fire_night_near");
        // 生存模式站到风墙上
        at(2600, mc -> {
            cmd(mc, "time set 6000");
            cmd(mc, "celestianail disaster extinguish");
            cmd(mc, "gamemode survival");
            cmd(mc, "effect give @s minecraft:fire_resistance 60 0 true");
            mc.options.hideGui = false;
        });
        view(2605, "stormwall");
        for (int k = 0; k < 10; k++) logPlayer(2610 + k * 20, "wall");
        snap(2660, px + "g_wall_3s");
        snap(2740, px + "g_wall_7s");
        done(2820);
    }

    /** 改前改后的对比：成形的龙卷风（t = 900 秒）从 2026-11-15 以前的远 / 中 / 近机位各拍一张，和旧截图 nail_tornado_c_t900_* 并排看。 */
    private static void tornadoCmpScenario() {
        String px = "tornadocmp_";
        stormSetup("tornado", 900, true);
        view(302, "stormnear");                              // 先靠近一下：加载附近的区块、取到地表的颜色
        view(430, "stormfar0");
        snap(510, px + "far0");
        view(515, "stormmid0");
        snap(590, px + "mid0");
        view(595, "stormnear0");
        snap(680, px + "near0");
        view(685, "stormfar");                               // 新的远景机位（云层抬高以后重拍）
        snap(765, px + "far_new");
        done(775);
    }

    /** 日志：每根龙卷风此刻烧没烧着。 */
    private static void logTornadoFire(int t, String what) {
        at(t, mc -> {
            if (mc.level == null) return;
            for (dev.celestianail.disaster.Disaster.Zone z : DisasterClient.zones(mc.level, 0))
                if (z.type() == dev.celestianail.disaster.Disaster.TORNADO)
                    CelestiaNailMod.LOG.info("AUTOTEST tornado {} burning {} fireLeft {}", what, z.burning(), String.format("%.0f", z.fireLeft()));
        });
    }

    /**
     * 暴风雪：刚开始下 → 第 1 天（俯视 / 地面 / 湖面开始从岸边结冰）→ 第 2 天湖面 → 第 3 天的积雪（俯视 / 平视 / 特写 / 湖面 / 远景）
     * → 生存模式露天站到冻僵。看湖面的几张关掉雾和雪（DisasterClient.debugClear），只看地形。
     */
    /**
     * 调积雪用：直接快进到第 6 天，把天钉东边 70×71 格（坑、坑沿抛出物、到湖边）每一列的地面和积雪打到日志里（SNOWDBG），
     * 再从正上方拍一张。几张图：K 地面类型（# 实心 n 不实心 W 水源 w 流动的水 I 冰 O 冰上雪块 L 光太亮），
     * S 积雪（每半格一个数），G 地面高度、T 雪面高度（相对参考高度，0–9 往上、a–i 往下）。
     */
    private static void snowDebugScenario() {
        stormSetup("blizzard", 300, false);
        at(305, mc -> {
            cmd(mc, "celestianail disaster at 7200");
            mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
            DisasterClient.debugClear = true;
        });
        view(307, "stormlakeup");
        snap(600, "snowdbg_lakeup");
        at(605, DevAutoTest::dumpSnow);
        snap(700, "snowdbg_top");
        done(710);
    }

    private static void dumpSnow(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        net.minecraft.server.level.ServerPlayer sp = server.getPlayerList().getPlayers().isEmpty() ? null : server.getPlayerList().getPlayers().get(0);
        server.execute(() -> {
            var level = server.overworld();
            dev.celestianail.entity.CelestiaNailEntity nail = null;
            for (net.minecraft.world.entity.Entity e : level.getAllEntities())
                if (e instanceof dev.celestianail.entity.CelestiaNailEntity n) { nail = n; break; }
            if (nail == null) { CelestiaNailMod.LOG.info("SNOWDBG no nail"); return; }
            int cx = (int) Math.floor(nail.getX()), cz = (int) Math.floor(nail.getZ());
            int ref = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR, cx + 60, cz);
            CelestiaNailMod.LOG.info("SNOWDBG nail {} {} ref y {} area x {}..{} z {}..{}", cx, cz, ref, cx - 10, cx + 60, cz - 35, cz + 35);
            net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos();
            StringBuilder[] maps = new StringBuilder[4];
            String[] names = {"K", "S", "G", "T"};
            for (int z = cz - 35; z <= cz + 35; z++) {
                for (int m = 0; m < 4; m++) maps[m] = new StringBuilder();
                for (int x = cx - 10; x <= cx + 60; x++) {
                    int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
                    int snow = 0;
                    net.minecraft.world.level.block.state.BlockState s = null;
                    for (; y > level.getMinBuildHeight(); y--) {
                        s = level.getBlockState(p.set(x, y, z));
                        if (s.isAir() || s.is(net.minecraft.world.level.block.Blocks.LIGHT)) continue;
                        if (s.is(net.minecraft.world.level.block.Blocks.SNOW)) { snow += s.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS); continue; }
                        if ((s.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW))
                                && !level.getFluidState(p.set(x, y - 1, z)).is(net.minecraft.tags.FluidTags.WATER)) { snow += 8; continue; }
                        if (dev.celestianail.disaster.DisasterTerrain.isPlant(s) && s.getFluidState().isEmpty()) continue;
                        break;
                    }
                    p.set(x, y, z);
                    char k;
                    if (s == null) k = '?';
                    else if (s.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) k = s.getFluidState().isSource() ? 'W' : 'w';
                    else if (s.is(net.minecraft.tags.BlockTags.ICE)) k = 'I';
                    else if (s.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK)) k = 'O';
                    else k = s.isFaceSturdy(level, p, net.minecraft.core.Direction.UP) ? '#' : 'n';
                    if (level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, p.set(x, y + 1, z)) > 11) k = 'L';
                    maps[0].append(k);
                    maps[1].append(snow == 0 ? '.' : (char) ('0' + Math.min(9, (snow + 3) / 4)));
                    maps[2].append(rel(y - ref));
                    maps[3].append(rel((int) Math.round(y + snow / 8.0) - ref));
                }
                for (int m = 0; m < 4; m++) CelestiaNailMod.LOG.info("SNOWDBG {} {} {}", names[m], String.format("%4d", z), maps[m]);
            }
            // 两行的每一列从上往下的方块（看清坑沿那片到底是什么）
            for (int z : new int[]{cz - 15, cz}) {
                for (int x = cx + 26; x <= cx + 50; x++) {
                    StringBuilder sb = new StringBuilder();
                    int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
                    for (int y = top; y >= ref - 4; y--) {
                        var s = level.getBlockState(p.set(x, y, z));
                        String n = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
                        if (s.is(net.minecraft.world.level.block.Blocks.SNOW)) n += s.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS);
                        if (!s.getFluidState().isEmpty() && !s.is(net.minecraft.world.level.block.Blocks.WATER)) n += "~";
                        sb.append(y).append(':').append(n).append(' ');
                    }
                    CelestiaNailMod.LOG.info("SNOWDBG COL {} {} {}", x, z, sb);
                }
            }
            if (sp != null) sp.teleportTo(level, cx + 25.5, ref + 48, cz + 0.5, 0f, 90f);
        });
    }

    private static char rel(int d) {
        if (d >= 0) return d > 9 ? '+' : (char) ('0' + d);
        return d < -9 ? '-' : (char) ('a' - 1 - d);
    }

    private static void blizzardScenario() {
        String px = "blizzard_";
        stormSetup("blizzard", 300, false);
        view(302, "stormnear");
        snap(390, px + "a_t300_near");
        view(395, "stormfar");
        snap(465, px + "a_t300_far");
        at(470, mc -> cmd(mc, "celestianail disaster at 1200"));
        view(472, "stormmap");
        at(473, mc -> mc.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF));
        snap(735, px + "b_day1_map");
        view(740, "stormground");
        snap(840, px + "b_day1_ground");
        view(845, "stormlakeup");
        at(846, mc -> DisasterClient.debugClear = true);
        snap(900, px + "b_day1_lake");
        at(905, mc -> cmd(mc, "celestianail disaster at 2400"));
        view(907, "stormlakeup");
        snap(1060, px + "b_day2_lake");
        at(1065, mc -> { DisasterClient.debugClear = false; cmd(mc, "celestianail disaster at 3600"); });
        view(1067, "stormmap");
        snap(1300, px + "c_day3_map");
        view(1305, "stormground");
        snap(1400, px + "c_day3_ground");
        view(1405, "stormclose");
        snap(1490, px + "c_day3_close");
        view(1495, "stormlakeup");
        at(1496, mc -> DisasterClient.debugClear = true);
        snap(1560, px + "c_day3_lake");
        view(1565, "stormlake");
        snap(1610, px + "c_day3_lake_low");
        at(1612, mc -> DisasterClient.debugClear = false);
        view(1665, "stormnear");
        snap(1740, px + "c_day3_near");
        view(1745, "stormfar");
        snap(1810, px + "c_day3_far");
        at(1815, mc -> {
            cmd(mc, "gamemode survival");
            mc.options.hideGui = false;
        });
        view(1820, "stormstand");
        for (int k = 0; k < 10; k++) logPlayer(1830 + k * 100, "freeze");
        snap(1990, px + "d_stand_8s");
        snap(2790, px + "d_stand_48s");
        // 第 6 天：湖面整片冻上
        at(2795, mc -> { cmd(mc, "gamemode creative"); mc.options.hideGui = true; cmd(mc, "celestianail disaster at 7200"); });
        view(2797, "stormlakeup");
        at(2798, mc -> DisasterClient.debugClear = true);
        snap(2960, px + "e_day6_lake");
        view(2962, "stormlake");
        snap(3010, px + "e_day6_lake_low");
        at(3012, mc -> DisasterClient.debugClear = false);
        done(3020);
    }

    /**
     * 大雾 + 时空错乱（2026-11-15 重做，见 disaster/Rift）：雾海的远景 / 俯视 / 中景（白天、夜里）→ 风眼里仰望（时间飞转，隔 1 秒拍三张）
     * → 四种时间碎片各拍泡外 / 泡里（测试碎片固定在天钉东南，雷雨泡打闪时另拍一张）
     * → 鬼打墙：背对天钉走向浓雾边界（拍前方的天钉影子）→ 被绕回来（拍那一下和之后，带提示文字）→ 面朝天钉倒退着走出去（日志确认出去了）。
     */
    private static void riftScenario() {
        String px = "rift_";
        stormSetup("rift", 3600, true);
        view(302, "stormfar");
        snap(400, px + "a_far");
        view(405, "stormmap");
        snap(480, px + "a_map");
        view(485, "stormmid");
        snap(560, px + "a_mid");
        at(562, mc -> cmd(mc, "time set 18000"));
        snap(640, px + "a_mid_night");
        at(642, mc -> cmd(mc, "time set 6000"));
        // 风眼里时间飞转（24 秒一昼夜）：隔 6 秒拍一张，正好一圈
        view(645, "rifteye");
        for (int k = 0; k < 4; k++) {
            snap(720 + k * 120, px + "b_eye_" + k);
            logRift(720 + k * 120, "eye" + k);
        }
        String[] kinds = {"opposite", "dusk", "storm", "race"};
        int t = 1200;
        for (String kind : kinds) {
            at(t, mc -> cmd(mc, "celestianail disaster bubble " + kind));
            view(t + 2, "riftbubble");
            snap(t + 70, px + "c_" + kind + "_out");
            logRift(t + 70, kind + "-out");
            view(t + 75, "riftinside");
            if (kind.equals("storm")) at(t + 100, mc -> flashWatch = true);
            snap(t + 150, px + "c_" + kind + "_in");
            logRift(t + 150, kind + "-in");
            if (kind.equals("race")) { snap(t + 175, px + "c_race_in2"); logRift(t + 175, "race-in2"); }
            t += 185;
        }
        int tOff = t;
        at(tOff, mc -> { cmd(mc, "celestianail disaster bubble off"); flashWatch = false; });
        // 鬼打墙：背对天钉往外走 → 被绕回来 → 面朝天钉倒退着出去
        int w0 = t + 5;
        view(w0, "riftedge");
        at(w0 + 30, mc -> { cmd(mc, "gamemode survival"); riftWatch = true; mc.options.keyUp.setDown(true); });
        snap(w0 + 72, px + "d_ghost");
        logRift(w0 + 72, "ghost");
        for (int k = 0; k < 8; k++) logPlayer(w0 + 40 + k * 15, "walk-out");
        at(w0 + 170, mc -> mc.options.keyUp.setDown(false));
        logPlayer(w0 + 172, "before-backout");
        at(w0 + 180, mc -> mc.options.keyDown.setDown(true));
        for (int k = 0; k < 6; k++) logPlayer(w0 + 200 + k * 25, "back-out");
        at(w0 + 345, mc -> mc.options.keyDown.setDown(false));
        at(w0 + 350, mc -> CelestiaNailMod.LOG.info("AUTOTEST rift wraps {}", RiftEffects.debugWraps()));
        done(w0 + 360);
    }

    private static void logRift(int t, String what) {
        at(t, mc -> {
            if (mc.level == null) return;
            CelestiaNailMod.LOG.info("AUTOTEST rift {} {} dayTime {} rain {}", what, RiftEffects.debugState(), mc.level.getDayTime() % 24000,
                    String.format("%.2f", mc.level.getRainLevel(1f)));
        });
    }

    private static boolean riftWatch, flashWatch;
    private static int riftSeen, riftSince = -1;

    private static void riftWatchTick(Minecraft mc) {
        if (flashWatch && RiftEffects.flash(0f) > 0.5f) {
            flashWatch = false;
            shot(mc, "rift_c_storm_flash");
            CelestiaNailMod.LOG.info("AUTOTEST rift storm flash");
        }
        if (!riftWatch) return;
        int c = RiftEffects.debugWraps();
        if (c != riftSeen) { riftSeen = c; riftSince = 0; }
        if (riftSince < 0) return;
        if (riftSince == 4) shot(mc, "rift_d_wrap_pulse");
        if (riftSince == 30) mc.options.hideGui = false;
        if (riftSince == 34) {
            shot(mc, "rift_d_wrap_after");
            CelestiaNailMod.LOG.info("AUTOTEST rift after-wrap {}", RiftEffects.debugState());
        }
        if (riftSince == 36) mc.options.hideGui = true;
        riftSince++;
    }

    private static dev.celestianail.entity.CelestiaNailEntity trackNail;

    private static dev.celestianail.entity.CelestiaNailEntity nearestNail(Minecraft mc) {
        dev.celestianail.entity.CelestiaNailEntity best = null;
        for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof dev.celestianail.entity.CelestiaNailEntity n
                    && (best == null || n.distanceToSqr(mc.player) < best.distanceToSqr(mc.player))) best = n;
        }
        return best;
    }

    private static void shotAt(int s0, double seconds, String name) {
        at(s0 + (int) Math.round(seconds * 20), mc -> shot(mc, "strike_" + name));
    }

    /** 跟拍：每帧把镜头对准下落中天钉的中部。 */
    private static boolean tracking;

    /** 测试窗口放到副屏的右下角（没有副屏就放主屏的右下角），尽量不挡用户干活。 */
    private static void placeTestWindow(long win) {
        long primary = org.lwjgl.glfw.GLFW.glfwGetPrimaryMonitor(), target = primary;
        org.lwjgl.PointerBuffer mons = org.lwjgl.glfw.GLFW.glfwGetMonitors();
        if (mons != null) for (int i = 0; i < mons.limit(); i++) if (mons.get(i) != primary) { target = mons.get(i); break; }
        if (target == 0) return;
        int[] mx = new int[1], my = new int[1], mw = new int[1], mh = new int[1], ww = new int[1], wh = new int[1];
        org.lwjgl.glfw.GLFW.glfwGetMonitorWorkarea(target, mx, my, mw, mh);
        org.lwjgl.glfw.GLFW.glfwGetWindowSize(win, ww, wh);
        org.lwjgl.glfw.GLFW.glfwSetWindowPos(win, mx[0] + Math.max(0, mw[0] - ww[0] - 10), my[0] + Math.max(0, mh[0] - wh[0] - 10));
    }

    /** 镜头平滑转向：{起始 yaw, 起始 pitch, 目标 yaw, 目标 pitch, 秒}（起始朝向在第一帧取）。 */
    private static volatile float[] glide;
    private static long glideStart;

    /** 跟拍缓降的天钉时对准天钉和地面之间的哪里（0 = 地面，1 = 天钉中部；负数 = 不用）：天钉和地面上的爆炸都在画面里。 */
    private static double descentAim = -1;

    /** 跟拍对准哪里：下落中的天钉（中部）；还没打下来就对着正在降临的那颗星；都没有返回 null。 */
    private static net.minecraft.world.phys.Vec3 skyAim(Minecraft mc, float pt) {
        if (trackNail != null && !trackNail.isRemoved() && descentAim >= 0 && trackNail.isDescended()) {
            double tip = dev.celestianail.client.render.CelestiaNailRenderer.tipY(trackNail, pt) + 18 * dev.celestianail.NailScale.S;
            double g = trackNail.getGroundY();
            return new net.minecraft.world.phys.Vec3(trackNail.getX(), g + (tip - g) * descentAim, trackNail.getZ());
        }
        if (trackNail != null && !trackNail.isRemoved())
            return new net.minecraft.world.phys.Vec3(trackNail.getX(),
                    dev.celestianail.client.render.CelestiaNailRenderer.tipY(trackNail, pt) + 18 * dev.celestianail.NailScale.S, trackNail.getZ());
        var it = ClientStrikes.active().iterator();
        if (it.hasNext()) {
            ClientStrikes.Strike s = it.next();
            double t = s.seconds(pt);
            return s.target().add(0, dev.celestianail.strike.StrikeTimeline.altitude(t) + 18 * dev.celestianail.NailScale.S, 0);
        }
        for (var st : ClientAttention.sites()) if (st.descending()) return ClientAttention.starPos(mc.level, st);
        return null;
    }

    /** 不为空时每帧把镜头锁在这个朝向（{yaw, pitch}）：测试窗口浮在最前面，有人动鼠标镜头就会跟着转。 */
    private static volatile float[] lockRot;

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        float[] pn = pan;
        if (pn != null) {
            long now = System.nanoTime();
            if (panStart == 0) { panStart = now; panYaw0 = mc.player.getYRot(); panPitch0 = mc.player.getXRot(); }
            float sec = (now - panStart) / 1e9f;
            float py = panYaw0 + pn[0] * sec, pp = panPitch0 + pn[1] * sec;
            mc.player.setYRot(py); mc.player.yRotO = py;
            mc.player.setXRot(pp); mc.player.xRotO = pp;
            return;
        }
        float[] gl = glide;
        if (gl != null) {
            long now = System.nanoTime();
            if (glideStart == 0) { glideStart = now; gl[0] = mc.player.getYRot(); gl[1] = mc.player.getXRot(); }
            float u = Math.min(1f, (now - glideStart) / 1e9f / gl[4]);
            float sm = u * u * (3 - 2 * u);
            float yaw = gl[0] + net.minecraft.util.Mth.wrapDegrees(gl[2] - gl[0]) * sm, pitch = gl[1] + (gl[3] - gl[1]) * sm;
            mc.player.setYRot(yaw); mc.player.yRotO = yaw;
            mc.player.setXRot(pitch); mc.player.xRotO = pitch;
            if (u >= 1f) glide = null;
            return;
        }
        float[] lr = lockRot;
        if (lr != null) {
            mc.player.setYRot(lr[0]); mc.player.yRotO = lr[0];
            mc.player.setXRot(lr[1]); mc.player.xRotO = lr[1];
            return;
        }
        if (!tracking) return;
        net.minecraft.world.phys.Vec3 aim = skyAim(mc, event.renderTickTime);
        if (aim == null) return;
        net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition(event.renderTickTime);
        net.minecraft.world.phys.Vec3 d = aim.subtract(eye);
        float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        mc.player.setYRot(yaw); mc.player.yRotO = yaw;
        mc.player.setXRot(pitch); mc.player.xRotO = pitch;
    }

    private static void strike73Scenario() {
        at(20, mc -> {
            cmd(mc, "celestianail clear");
            cmd(mc, "gamemode creative");
            cmd(mc, "time set 14000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "celestianail config strike.mode STRIKE_73");
            dev.celestianail.NailConfig.PLAY_ANIMATION.set(true);
        });
        at(38, mc -> mc.setScreen(dev.celestianail.client.config.NailConfigScreen.createAt(null, "strike")));
        at(46, mc -> shot(mc, "s73_settings"));
        at(50, mc -> {
            mc.setScreen(null);
            cmd(mc, "tp @s 0.5 72 0.5 0 0");
            cmd(mc, "fill -18 62 -18 18 110 78 minecraft:air replace minecraft:bamboo");
            cmd(mc, "fill -18 62 -18 18 110 78 minecraft:air replace minecraft:bamboo_sapling");
        });
        at(60, mc -> cmd(mc, "celestianail strike73 0.5 64 60.5"));
        waitFor(61, "s73_start", mc -> !ClientStrike73.active().isEmpty());
        waitFor(62, "s73_launch", mc -> ClientStrike73.active().stream().anyMatch(s -> s.seconds(0) >= 0.25));
        at(63, mc -> shot(mc, "s73_01_launch"));
        waitFor(64, "s73_burst", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 0.12));
        at(65, mc -> shot(mc, "s73_02_portal_burst"));
        waitFor(66, "s73_vortex", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 1.80));
        at(67, mc -> shot(mc, "s73_03_vortex"));
        waitFor(68, "s73_fall", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 3.22));
        at(69, mc -> shot(mc, "s73_04_fall"));
        waitFor(70, "s73_impact", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 3.55));
        at(71, mc -> shot(mc, "s73_05_impact_frame"));
        waitFor(72, "s73_pillars", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 4.28));
        at(73, mc -> shot(mc, "s73_06_pillars"));
        waitFor(74, "s73_vanished", mc -> ClientStrike73.active().stream().anyMatch(s -> s.portalSeconds(0) >= 5.60));
        at(75, mc -> {
            shot(mc, "s73_07_vanished");
            int nails = 0;
            if (mc.level != null) {
                for (var e : mc.level.entitiesForRendering()) {
                    if (e instanceof dev.celestianail.entity.CelestiaNailEntity) nails++;
                }
            }
            CelestiaNailMod.LOG.info("AUTOTEST strike73 check: nailEntities={}, countdownActive={}",
                    nails, !ClientStrikes.active().isEmpty());
        });
        at(85, mc -> {
            CelestiaNailMod.LOG.info("AUTOTEST DONE");
            mc.stop();
        });
    }

    private static void reelStrike73Scenario(boolean day) {
        net.minecraft.world.phys.Vec3[] t1 = new net.minecraft.world.phys.Vec3[1];
        net.minecraft.world.phys.Vec3[] t2 = new net.minecraft.world.phys.Vec3[1];
        net.minecraft.world.phys.Vec3[] t3 = new net.minecraft.world.phys.Vec3[1];

        at(20, mc -> {
            recSetup(mc);
            cmd(mc, "celestianail clear");
            cmd(mc, "gamemode creative");
            cmd(mc, day ? "time set 6000" : "time set 18000");
            cmd(mc, "weather clear");
            cmd(mc, "gamerule doDaylightCycle false");
            cmd(mc, "gamerule doWeatherCycle false");
            cmd(mc, "gamerule mobGriefing true");
            cmd(mc, "gamerule doFireTick false");
            cmd(mc, "celestianail config strike.mode STRIKE_73");
            cmd(mc, "celestianail config strike.kineticPower 100");
            dev.celestianail.NailConfig.PLAY_ANIMATION.set(true);
            cmd(mc, "item replace entity @s weapon.mainhand with celestianail:nail_caller");
        });

        // 片段一：s73_cinematic（必死范围近景实时运镜视角）
        at(25, mc -> {
            flying(mc, true);
            cmd(mc, "tp @s 49.5 110 60.5");
            cmd(mc, "celestianail findland 49 109");
        });
        waitFor(45, "s73_c1_ready", mc -> mc.level != null
                && (day ? Math.abs(mc.level.getDayTime() % 24000 - 6000) < 1000
                        : mc.level.getDayTime() % 24000 >= 17000)
                && dev.celestianail.command.NailCommand.lastTarget() != null
                && mc.level.hasChunk(3, 3) && mc.level.hasChunk(3, 6));
        at(50, mc -> {
            var last = dev.celestianail.command.NailCommand.lastTarget();
            double tx = last != null ? last.x : 49.5;
            double ty = last != null ? last.y : 70.0;
            double tz = last != null ? last.z : 109.5;
            t1[0] = new net.minecraft.world.phys.Vec3(tx, ty, tz);
            double px = tx, pz = tz - 48.0;
            int gx = (int) Math.floor(px), gz = (int) Math.floor(pz);
            int surfY = (int) Math.round(ty);
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                var sl = srv.overworld();
                int h1 = sl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, gx, gz);
                int h2 = sl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, gx, gz);
                surfY = Math.max(h1, h2);
            } else if (mc.level != null) {
                int h1 = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, gx, gz);
                int h2 = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, gx, gz);
                surfY = Math.max(h1, h2);
            }
            cmd(mc, String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", gx - 1, surfY - 1, gz - 1, gx + 1, surfY - 1, gz + 1));
            cmd(mc, String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d minecraft:air replace #minecraft:leaves", gx - 6, surfY, gz - 6, gx + 6, surfY + 12, gz + 6));
            cmd(mc, String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d minecraft:air replace #minecraft:logs", gx - 6, surfY, gz - 6, gx + 6, surfY + 12, gz + 6));
            cmd(mc, String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d minecraft:air replace minecraft:bamboo", gx - 6, surfY, gz - 6, gx + 6, surfY + 12, gz + 6));
            flying(mc, false);
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f facing %.2f %.2f %.2f", px, surfY + 0.2, pz, tx, ty + 8.0, tz));
        });
        rec(90, "s73_cinematic");
        at(100, mc -> {
            var p = t1[0];
            cmd(mc, String.format(java.util.Locale.ROOT, "celestianail strike73 %.2f %.2f %.2f", p.x, p.y, p.z));
        });
        recStop(270);
        at(271, mc -> {
            int nails = 0;
            if (mc.level != null) {
                for (var e : mc.level.entitiesForRendering()) {
                    if (e instanceof dev.celestianail.entity.CelestiaNailEntity) nails++;
                }
            }
            CelestiaNailMod.LOG.info("AUTOTEST strike73 check: nailEntities={}, countdownActive={}",
                    nails, !ClientStrikes.active().isEmpty());
            var server = mc.getSingleplayerServer();
            if (server != null && t1[0] != null) {
                var site = net.minecraft.core.BlockPos.containing(t1[0]);
                var level = server.overworld();
                var type = net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
                int center = level.getHeight(type, site.getX(), site.getZ());
                int shoulder = level.getHeight(type, site.getX() + 15, site.getZ());
                CelestiaNailMod.LOG.info("AUTOTEST strike73 shaft: targetY={}, centerY={}, shoulderY={}",
                        site.getY(), center, shoulder);
            }
        });

        // 片段二：s73_mid_angle（中距 ~72 格侧面低仰角旁观视角）
        at(280, mc -> {
            dev.celestianail.NailConfig.PLAY_ANIMATION.set(false);
            cmd(mc, "gamemode spectator");
            cmd(mc, "tp @s 49.5 115 200");
            cmd(mc, "celestianail findland 49 260");
        });
        waitFor(300, "s73_c2_ready", mc -> mc.level != null
                && dev.celestianail.command.NailCommand.lastTarget() != null
                && t1[0] != null
                && dev.celestianail.command.NailCommand.lastTarget().distanceToSqr(t1[0]) > 400.0);
        at(305, mc -> {
            var last = dev.celestianail.command.NailCommand.lastTarget();
            double tx = last != null ? last.x : 49.5;
            double ty = last != null ? last.y : 70.0;
            double tz = last != null ? last.z : 260.5;
            t2[0] = new net.minecraft.world.phys.Vec3(tx, ty, tz);
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                    tx + 62.0, ty + 14.0, tz - 36.0, tx, ty + 14.0, tz));
        });
        rec(345, "s73_mid_angle");
        at(355, mc -> {
            var p = t2[0];
            cmd(mc, String.format(java.util.Locale.ROOT, "celestianail strike73 nohand %.2f %.2f %.2f", p.x, p.y, p.z));
        });
        recStop(515);

        // 片段三：高空旁观，留出从地表到冲天光柱顶部的构图空间。
        at(525, mc -> {
            cmd(mc, "tp @s 220.5 130 60");
            cmd(mc, "celestianail findland 220 120");
        });
        waitFor(545, "s73_c3_ready", mc -> mc.level != null
                && dev.celestianail.command.NailCommand.lastTarget() != null
                && t2[0] != null
                && dev.celestianail.command.NailCommand.lastTarget().distanceToSqr(t2[0]) > 400.0);
        at(550, mc -> {
            var last = dev.celestianail.command.NailCommand.lastTarget();
            double tx = last != null ? last.x : 220.5;
            double ty = last != null ? last.y : 70.0;
            double tz = last != null ? last.z : 120.5;
            t3[0] = new net.minecraft.world.phys.Vec3(tx, ty, tz);
            cmd(mc, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f 0 -24", tx, ty + 65.0, tz - 205.0));
        });
        rec(590, "s73_observer");
        at(600, mc -> {
            var p = t3[0];
            cmd(mc, String.format(java.util.Locale.ROOT, "celestianail strike73 %.2f %.2f %.2f", p.x, p.y, p.z));
        });
        at(658, mc -> {
            lockRot = null; pan = null; tracking = false;
            glideStart = 0;
            glide = new float[]{0f, 0f, 0f, 6f, 0.85f};
        });
        at(690, mc -> {
            glideStart = 0;
            glide = new float[]{0f, 0f, 0f, -16f, 0.43f};
        });
        at(725, mc -> {
            glideStart = 0;
            glide = new float[]{0f, 0f, 0f, 11f, 0.56f};
        });
        recStop(770);
        at(780, mc -> {
            dev.celestianail.NailConfig.PLAY_ANIMATION.set(true);
            CelestiaNailMod.LOG.info("AUTOTEST DONE");
            mc.stop();
        });
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.player.connection == null) return;
        // 等服务器把 OP 权限和指令表都发过来再开始计时，否则头几条指令会报"未知命令"
        if (tick < 0 && (!mc.player.hasPermissions(2) || mc.player.connection.getCommands().getRoot().getChild("celestianail") == null)
                && ++permWait < 400) return;
        typeTick(mc);       // 敲字不受"等待"影响（等的就是敲完）
        if (gate != null) {
            boolean ok = gate.test(mc);
            if (!ok && ++gateWait < 1200) return;
            CelestiaNailMod.LOG.info("AUTOTEST wait {}: {} after {} ticks", gateName, ok ? "ok" : "TIMEOUT", gateWait);
            gate = null;
        }
        tick++;
        if (tick == 0) {
            // 步骤按时间排好（稳定排序，同一时刻的保持登记顺序）：以前是按登记顺序执行，先登记了晚的步骤、后登记早的，
            // 早的那步要等晚的到点才执行（2026-11-14 录像时"开始录"排在一串记录步骤后面，刚开始就结束了）
            STEPS.sort(java.util.Comparator.comparingInt(Step::at));
            // 窗口被别的窗口挡住时 macOS 会暂停刷新画面，截图会全是同一帧；所以测试期间让窗口浮在最上层。
            // 但不抢焦点（用户在用电脑：以前每次都切到最前面、抓住鼠标，2026-11-13 用户提出来），放到副屏右下角（没有副屏就放主屏右下角）
            long win = mc.getWindow().getWindow();
            org.lwjgl.glfw.GLFW.glfwSetWindowAttrib(win, org.lwjgl.glfw.GLFW.GLFW_FOCUS_ON_SHOW, org.lwjgl.glfw.GLFW.GLFW_FALSE);
            org.lwjgl.glfw.GLFW.glfwSetWindowAttrib(win, org.lwjgl.glfw.GLFW.GLFW_FLOATING, org.lwjgl.glfw.GLFW.GLFW_TRUE);
            placeTestWindow(win);
            int[] x = new int[1], y = new int[1], w = new int[1], h = new int[1];
            org.lwjgl.glfw.GLFW.glfwGetWindowPos(win, x, y);
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(win, w, h);
            // 录像模式下外部的 screencapture 按这一行的坐标录制窗口区域
            CelestiaNailMod.LOG.info("AUTOTEST window {} {} {} {}", x[0], y[0], w[0], h[0]);
        }
        if (riftWatch || flashWatch) riftWatchTick(mc);
        while (next < STEPS.size() && STEPS.get(next).at() <= tick) {
            try {
                STEPS.get(next).action().accept(mc);
            } catch (Exception ex) {
                CelestiaNailMod.LOG.error("AUTOTEST step failed", ex);
            }
            next++;
        }
    }
}

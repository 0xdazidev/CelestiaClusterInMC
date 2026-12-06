package dev.celestianail.sunmoon;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.attention.AttentionServer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 《日月前事》石板招来天钉（只在主世界）。都是小概率：
 * <ul>
 * <li>读石板：合上时按读了多少算——从头读到尾一次 {@link #READ_CHANCE}，读一半只有四分之一（f²）。
 *     "读了多少"取翻到的页数和停留时间（每页至少 {@link #SECONDS_PER_PAGE} 秒，按服务器时间算）里小的那个，快速翻一遍不算读完。
 *     同一个人两次判定至少隔 {@link #READ_COOLDOWN_TICKS}，期间读了不算。</li>
 * <li>聊天里念《日月前事》：每条消息按"这条新念到了多少、累计念得多全"算——
 *     p = {@link #CHAT_FULL} × 新覆盖 × (1 + 3 × 累计覆盖) / 2.5，单条最多 {@link #CHAT_CAP}。
 *     这样把全文从头到尾完整念一遍，累计下来大约 CHAT_FULL（10%）；随口一句十来个字只有万分之几；同一句反复念不加分。
 *     {@link #RECITE_WINDOW_TICKS} 内没再念就从头算。</li>
 * </ul>
 * 招来以后：石板 / 念诵的人头顶亮起星芒（和生电机器招来的降临同一套，AttentionServer.summonAt），60 秒后打下去，落点在那人附近 6~20 格；
 * 在地下就按深度贯穿下去（StrikePlan.forMachine）。同一时间只有一处降临；招来过一次，这个人 {@link #AFTER_SUMMON_TICKS} 内不会再招来。
 * 不提示概率和倒计时（和生电机器一样，预警只用世界里的星）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class SunMoonServer {
    public static final double READ_CHANCE = 0.025;
    public static final double SECONDS_PER_PAGE = 2.0;
    public static final int READ_COOLDOWN_TICKS = 10 * 60 * 20;
    public static final double CHAT_FULL = 0.10, CHAT_CAP = 0.02;
    public static final int RECITE_WINDOW_TICKS = 30 * 60 * 20;
    public static final int AFTER_SUMMON_TICKS = 30 * 60 * 20;
    /** 测试用：-Dcelestianail.sunmoon.always=true 时每次判定都按命中算（只在开发环境用）。 */
    public static volatile boolean forceHit = Boolean.getBoolean("celestianail.sunmoon.always");

    private static volatile SunMoonMatcher matcher;
    private static final Map<UUID, SunMoonMatcher.Progress> PROGRESS = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> OPENED = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_READ_ROLL = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> QUIET_UNTIL = new ConcurrentHashMap<>();

    private SunMoonServer() { }

    public static synchronized SunMoonMatcher matcher() {
        if (matcher == null) reload();
        return matcher;
    }

    /** 重新读参考文本（config 里加了原文以后：/celestianail sunmoon reload）。各人的念诵进度清零。 */
    public static synchronized void reload() {
        SunMoonText.ensureConfigDir();
        matcher = new SunMoonMatcher(SunMoonText.referenceTexts(), SunMoonText.keywordGroups());
        PROGRESS.clear();
        CelestiaNailMod.LOG.info("Sun-moon slate: {} reference text(s) {}, {} keyword group(s)", matcher.refCount(), matcher.refNames(), matcher.groupCount());
    }

    @SubscribeEvent
    public static void onServerStarting(ServerStartingEvent event) {
        reload();
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID u = event.getEntity().getUUID();
        PROGRESS.remove(u);
        OPENED.remove(u);
    }

    private static int now(ServerPlayer p) {
        return p.getServer().getTickCount();
    }

    // ---- 读石板 ----

    /** 右键打开石板（服务器这边记下时间，合上时按停留时间算读了多少）。 */
    public static void onOpened(ServerPlayer p) {
        OPENED.put(p.getUUID(), now(p));
    }

    /** 客户端合上石板时发来：最远翻到第几页、一共几页。 */
    public static void onClosed(ServerPlayer p, int pagesSeen, int totalPages) {
        Integer open = OPENED.remove(p.getUUID());
        if (open == null || totalPages <= 0) return;
        double secs = (now(p) - open) / 20.0;
        double f = Math.min(Math.min(1.0, (double) pagesSeen / totalPages), secs / (SECONDS_PER_PAGE * totalPages));
        f = Math.max(0, f);
        double chance = READ_CHANCE * f * f;
        String skip = quietReason(p);
        Integer last = LAST_READ_ROLL.get(p.getUUID());
        if (skip == null && last != null && now(p) - last < READ_COOLDOWN_TICKS) skip = "read cooldown";
        if (skip == null && chance <= 0) skip = "nothing read";
        if (skip != null) {
            CelestiaNailMod.LOG.info("Sun-moon slate: {} closed the slate ({}/{} pages, {} s): no roll ({})", p.getGameProfile().getName(),
                    pagesSeen, totalPages, String.format("%.0f", secs), skip);
            return;
        }
        LAST_READ_ROLL.put(p.getUUID(), now(p));
        double r = p.getRandom().nextDouble();
        boolean hit = forceHit || r < chance;
        CelestiaNailMod.LOG.info("Sun-moon slate: {} read {}/{} pages in {} s -> read {}%, chance {}%, roll {} {}", p.getGameProfile().getName(),
                pagesSeen, totalPages, String.format("%.0f", secs), Math.round(f * 100), String.format("%.3f", chance * 100), String.format("%.4f", r),
                hit ? "HIT" : "miss");
        if (hit) summon(p, "read");
    }

    // ---- 聊天里念 ----

    /** p = CHAT_FULL × 新覆盖 × (1 + 3 × 累计覆盖) / 2.5，单条最多 CHAT_CAP。 */
    public static double chance(double newCov, double cov) {
        return Math.min(CHAT_CAP, CHAT_FULL * newCov * (1 + 3 * cov) / 2.5);
    }

    @SubscribeEvent
    public static void onChat(ServerChatEvent event) {
        ServerPlayer p = event.getPlayer();
        if (p == null || p.level().dimension() != Level.OVERWORLD) return;
        recite(p, event.getRawText(), true);
    }

    /** 记下这条消息念到的部分；roll = 真的掷骰（聊天），false = 只算不掷（测试指令）。 */
    public static SunMoonMatcher.Result recite(ServerPlayer p, String text, boolean roll) {
        SunMoonMatcher m = matcher();
        SunMoonMatcher.Result res;
        SunMoonMatcher.Progress pr = PROGRESS.computeIfAbsent(p.getUUID(), u -> m.newProgress());
        synchronized (pr) {
            if (pr.lastTick != 0 && now(p) - pr.lastTick > RECITE_WINDOW_TICKS) {
                pr = m.newProgress();
                PROGRESS.put(p.getUUID(), pr);
            }
            res = m.recite(pr, text, SunMoonServer::chance);
            if (res.matched() > 0) pr.lastTick = now(p);
        }
        if (res.newCov() <= 0) return res;
        double chance = chance(res.newCov(), res.cov());
        String skip = roll ? quietReason(p) : "dry";
        if (skip != null) {
            CelestiaNailMod.LOG.info("Sun-moon slate: {} recited [{}] matched {} new {}% total {}% -> chance {}%, no roll ({})", p.getGameProfile().getName(),
                    res.best(), String.format("%.1f", res.matched()), String.format("%.2f", res.newCov() * 100), String.format("%.1f", res.cov() * 100),
                    String.format("%.4f", chance * 100), skip);
            return res;
        }
        double r = p.getRandom().nextDouble();
        boolean hit = forceHit || r < chance;
        CelestiaNailMod.LOG.info("Sun-moon slate: {} recited [{}] matched {} new {}% total {}% -> chance {}%, roll {} {}", p.getGameProfile().getName(),
                res.best(), String.format("%.1f", res.matched()), String.format("%.2f", res.newCov() * 100), String.format("%.1f", res.cov() * 100),
                String.format("%.4f", chance * 100), String.format("%.4f", r), hit ? "HIT" : "miss");
        if (hit) p.getServer().execute(() -> summon(p, "chat"));
        return res;
    }

    /** 清掉一个人的念诵进度（测试指令）。 */
    public static void resetProgress(ServerPlayer p) {
        PROGRESS.remove(p.getUUID());
        QUIET_UNTIL.remove(p.getUUID());
        LAST_READ_ROLL.remove(p.getUUID());
    }

    // ---- 招来天钉 ----

    private static String quietReason(ServerPlayer p) {
        if (p.level().dimension() != Level.OVERWORLD) return "not in overworld";
        Integer q = QUIET_UNTIL.get(p.getUUID());
        if (q != null && now(p) < q) return "summoned recently";
        if (AttentionServer.descentActive(p.serverLevel())) return "a descent is already under way";
        return null;
    }

    /**
     * 在这个人附近 6~20 格招来一次降临。成功返回 true。
     * 人在地下（比自己脚下的天然地表低一个坑深以上，例如在远古城市里读）就按他的深度贯穿下去；否则一律打那一列的地表——
     * 不能直接拿人的高度去选打法：落点那一列可能是湖、海（天然地表在水底），人站在岸边也会被当成"高空机器"（2026-11-20 自测碰到）。
     */
    public static boolean summon(ServerPlayer p, String cause) {
        if (p.isRemoved() || p.level().dimension() != Level.OVERWORLD) return false;
        if (!dev.celestianail.NailConfig.slateEnabled()) return false;                // 设置里关掉了石板招来天钉
        ServerLevel level = p.serverLevel();
        double a = p.getRandom().nextDouble() * Math.PI * 2, d = 6 + p.getRandom().nextDouble() * 14;
        double ax = p.getX() + Math.cos(a) * d, az = p.getZ() + Math.sin(a) * d;
        double myGround = dev.celestianail.strike.StrikePlan.naturalGround(level, (int) Math.floor(p.getX()), (int) Math.floor(p.getZ())) + 1;
        boolean underground = p.getY() < myGround - dev.celestianail.strike.StrikeTimeline.SHALLOW_MIN;
        double y = underground ? p.getY() : dev.celestianail.strike.StrikePlan.naturalGround(level, (int) Math.floor(ax), (int) Math.floor(az)) + 1;
        Vec3 at = new Vec3(ax, y, az);
        if (!AttentionServer.summonAt(level, at, "sun-moon slate (" + cause + ", " + p.getGameProfile().getName() + ")")) return false;
        QUIET_UNTIL.put(p.getUUID(), now(p) + AFTER_SUMMON_TICKS);
        PROGRESS.remove(p.getUUID());
        p.sendSystemMessage(Component.translatable("message.celestianail.sunmoon." + (cause.equals("chat") ? "chat" : "read"))
                .withStyle(ChatFormatting.DARK_AQUA, ChatFormatting.ITALIC));
        return true;
    }
}

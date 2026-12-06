package dev.celestianail.disaster;

import dev.celestianail.sanct.SanctifiedZones;
import dev.celestianail.strike.NailRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 天钉灾变：天钉落地（不管还插在坑里，还是已经升空悬浮）一个游戏日以后，周围慢慢出现三种极端天气里的一种——
 * <ol>
 *   <li><b>龙卷风 + 沙尘暴</b>（TORNADO）：一根把天钉包在里面的巨型龙卷风，周围刮沙尘暴，地面慢慢变成普通的沙漠（原版沙子，不是圣土沙）。
 *       龙卷风和沙尘的颜色取自它卷起来的地表方块，所以一开始是当地群系的颜色，沙漠化以后自然变成土黄色；</li>
 *   <li><b>暴风雪</b>（BLIZZARD）：大雪、白茫茫一片，地面积雪越来越厚（最深 3 格，大部分是能站人的雪块，少数几处是会陷进去的细雪），
 *       草方块覆雪，花草被埋，树叶一点点掉光，水面结冰，露天待久了会冻伤；</li>
 *   <li><b>大雾 + 时空错乱</b>（RIFT）：浓雾里时间和空间都乱了——走着走着被拉回十几秒前站的地方（还能看见"刚才的自己"走进雾里）、
 *       想走出去却从另一头走了回来（鬼打墙）、日夜飞快交替或者停在白昼 / 黑夜、天气说变就变。</li>
 * </ol>
 * 这和天钉异象之后的圣土化是两回事：灾变从<b>落地</b>算起，不需要触发异象；之后触发了异象，圣土化照常蔓延（范围比灾变大得多），
 * 但不会抹掉这里的极端天气（比如暴风雪的积雪不会被圣土化的干旱化掉）。
 * <p>
 * 时间一律是"灾变开始后的秒数" t =（现在 − 落地时刻）− DELAY，1 个游戏日 = 1200 秒；快进指令（/celestianail disaster）直接把落地时刻往前挪。
 * 所有量只由 (天钉, 位置, t) 决定，服务器和客户端各算各的、结果一样，不用额外同步也不用存进度。
 */
public final class Disaster {
    private Disaster() { }

    public static final int NONE = -1, TORNADO = 0, BLIZZARD = 1, RIFT = 2;
    public static final String[] NAMES = {"tornado", "blizzard", "rift"};

    public static final double DAY = 1200.0;
    /** 落地后多久开始出现（秒）：一个游戏日。 */
    public static final double DELAY = DAY;
    /** 天气从刚露头到完全成形用的时间。 */
    public static final double ONSET = 0.75 * DAY;
    /** 天气覆盖的半径：刚开始 R0，三个游戏日后长到 RMAX（圣土化能蔓延到 3000 格，比这大得多）。 */
    public static final double R0 = 130.0, RMAX = 380.0, GROW = 3.0 * DAY;
    /** 地表改造（沙漠化 / 积雪）的前沿：四个游戏日推到 TERRAIN_RANGE；前沿到达后越近变得越快（强度随距离指数衰减）。 */
    public static final double TERRAIN_RANGE = 300.0, TERRAIN_SPREAD = 4.0 * DAY, FRONT_POW = 0.7, FALLOFF = 240.0;

    public static String name(int type) {
        return type >= 0 && type < NAMES.length ? NAMES[type] : "none";
    }

    public static int byName(String name) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(name)) return i;
        return NONE;
    }

    /** 地表改造的前沿是歪的：距离最少按这个系数算（见 Zone.progress），所以实际最远能到 frontRadius / WARP_MIN。 */
    public static final double WARP_MIN = 0.68;

    public static double frontRadius(double t) {
        return t <= 0 ? 0 : TERRAIN_RANGE * Math.pow(Math.min(1.0, t / TERRAIN_SPREAD), FRONT_POW);
    }

    public static double arrival(double d) {
        return TERRAIN_SPREAD * Math.pow(Math.min(1.0, d / TERRAIN_RANGE), 1.0 / FRONT_POW);
    }

    /**
     * 一根天钉此刻的灾变。t = 灾变开始后的秒数（> 0）。
     * ws / ts = 天气半径 / 地表改造范围的倍数，tw / th = 龙卷风粗细 / 高度的倍数（设置里的范围，见 NailConfig.Tuning；
     * 服务器和客户端各算各的，用的是同一份值：服务器的设置，客户端是服务器同步过来的）。
     */
    public record Zone(UUID id, int type, double x, double z, double groundY, boolean crater, double t, long seed, double fireLeft,
                       double ws, double ts, double tw, double th) {
        /** 龙卷风正烧着（火龙卷）。fireLeft = 还要烧多少秒。 */
        public boolean burning() {
            return type == TORNADO && fireLeft > 0;
        }

        /** 天气的整体强度 0→1（刚开始很弱，0.75 个游戏日后完全成形）。 */
        public double intensity() {
            return smooth(t / ONSET);
        }

        /** 天气覆盖的半径（格）。 */
        public double radius() {
            return (R0 + (RMAX - R0) * smooth(t / GROW)) * ws;
        }

        /** 地表改造最远到多远（格）。 */
        public double terrainRange() {
            return TERRAIN_RANGE * ts;
        }

        /** 地表改造的前沿此刻推到多远（没扭过的圆）。 */
        public double frontRadius() {
            return t <= 0 ? 0 : terrainRange() * Math.pow(Math.min(1.0, t / TERRAIN_SPREAD), FRONT_POW);
        }

        /** 前沿到达距离 d 的时刻（推到最远用的时间不变，范围大了推得快）。 */
        public double arrival(double d) {
            return TERRAIN_SPREAD * Math.pow(Math.min(1.0, d / terrainRange()), 1.0 / FRONT_POW);
        }

        /** 离天钉轴线 d 格处的天气强度 0–1：中间一大片是满的，外面 45% 的半径慢慢减弱到 0。 */
        public double strengthAt(double d) {
            double r = radius();
            if (d >= r) return 0;
            return intensity() * (1.0 - smooth((d - 0.55 * r) / (0.45 * r)));
        }

        public double strength(double px, double pz) {
            return strengthAt(Math.hypot(px - x, pz - z));
        }

        public double front() {
            return Math.min(terrainRange(), frontRadius() / WARP_MIN);      // 前沿是歪的，最远的舌头能伸到这么远
        }

        /**
         * (bx, bz) 这一列的地表改造进度，单位大约是"天钉正下方过了几个游戏日"：前沿没到是 0；到了以后按时间累积，越远越慢（exp(−d/FALLOFF)）。
         * <p>
         * 前沿不是正圆：到天钉的距离先乘一个随地方变的系数（WARP_MIN–1.32，60 格 / 24 格两层大尺度噪声），
         * 所以是一条条往外伸的舌头、中间留着一块块还没变的岛，而不是一圈圈整齐的带子；每一列再乘 ±30% 的小尺度噪声。
         * 靠近 TERRAIN_RANGE 的最后一段收到 0，免得被范围切出一道直边。
         */
        public double progress(int bx, int bz) {
            double d = Math.hypot(bx + 0.5 - x, bz + 0.5 - z);
            double range = terrainRange();
            if (d > range) return 0;
            double warp = WARP_MIN + (1.32 - WARP_MIN) * (0.62 * SanctifiedZones.valueNoise(seed ^ 0x3A7F1L, bx / 61.0, bz / 61.0)
                    + 0.38 * SanctifiedZones.valueNoise(seed ^ 0x77C2DL, bx / 24.0, bz / 24.0));
            double dw = d * warp;
            double a = t - arrival(dw);
            if (a <= 0) return 0;
            double jitter = 0.7 + 0.6 * (0.7 * SanctifiedZones.valueNoise(seed, bx / 13.0, bz / 13.0)
                    + 0.3 * SanctifiedZones.valueNoise(seed ^ 0x51ED270BL, bx / 3.5, bz / 3.5));
            double rim = 1 - smooth((d - 0.82 * range) / (0.18 * range));
            return a / DAY * Math.exp(-dw / (FALLOFF * ts)) * jitter * rim;
        }
    }

    /** 登记表里的一根天钉此刻的灾变；还没开始（或者没有）返回 null。nowTicks 可以带帧间插值；tuning = 设置里的范围。 */
    public static Zone zone(NailRegistry.Entry e, double nowTicks, dev.celestianail.NailConfig.Tuning tuning) {
        if (!e.hasDisaster()) return null;
        double t = (nowTicks - e.landTime()) / 20.0 - DELAY;
        if (t <= 0) return null;
        long seed = SanctifiedZones.mix(e.id().getLeastSignificantBits() ^ 0xD15A57E2L) ^ e.id().getMostSignificantBits();
        double fire = e.fireUntil() == Long.MIN_VALUE ? 0 : (e.fireUntil() - nowTicks) / 20.0;
        int type = e.disasterType();
        return new Zone(e.id(), type, e.x(), e.z(), e.groundY(), e.crater(), t, seed, fire,
                tuning.weather(type), tuning.terrain(type), tuning.tornadoWidth(), tuning.tornadoTall());
    }

    public static List<Zone> zones(Collection<NailRegistry.Entry> entries, double nowTicks, dev.celestianail.NailConfig.Tuning tuning) {
        List<Zone> out = null;
        for (NailRegistry.Entry e : entries) {
            Zone z = zone(e, nowTicks, tuning);
            if (z == null) continue;
            if (out == null) out = new ArrayList<>(2);
            out.add(z);
        }
        return out == null ? List.of() : out;
    }

    /** (px, pz) 处天气最强的那个灾变（强度 > 0）；没有返回 null。 */
    public static Zone strongest(List<Zone> zones, double px, double pz) {
        Zone best = null;
        double bs = 1e-4;
        for (Zone z : zones) {
            double s = z.strength(px, pz);
            if (s > bs) { bs = s; best = z; }
        }
        return best;
    }

    /** (bx, bz) 这一列地表改造进度最大的灾变；没有返回 null。 */
    public static Zone terrainZone(List<Zone> zones, int bx, int bz) {
        Zone best = null;
        double bp = 1e-6;
        for (Zone z : zones) {
            double p = z.progress(bx, bz);
            if (p > bp) { bp = p; best = z; }
        }
        return best;
    }

    public static double clamp01(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }
    public static double smooth(double x) { x = clamp01(x); return x * x * (3 - 2 * x); }
    public static double lerp(double a, double b, double k) { return a + (b - a) * k; }
}

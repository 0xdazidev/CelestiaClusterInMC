package dev.celestianail.disaster;

import dev.celestianail.sanct.SanctifiedZones;

/**
 * 大雾 + 时空错乱（2026-11-15 重做）：天钉把这里的时间打碎了，碎成一块块看得见的"时间碎片"。纯计算，服务器和客户端都用。
 * <p>
 * 旧版是雾里随机地把人往回拉、整片天突然变黑变亮、天气说变就变、冒出一个"自己"——全都没有来由，用户觉得莫名其妙。
 * 新版的原则：<b>每一种错乱都看得见在哪、为什么</b>，走进去才发生，走出来就恢复。
 * <ul>
 *   <li><b>时间碎片</b>：雾里漂着一个个半球形的泡（半径 15–27 格），每个泡里停着另一个时刻，从外面看是雾里一团颜色不一样的光：
 *       <ul>
 *         <li>反相（OPPOSITE）：外面白天它是半夜（深蓝的一团、里面有星星），外面夜里它是正午（暖白的一团光）——永昼 / 永夜；</li>
 *         <li>黄昏（DUSK）：橙红的夕照（外面是夜里就是日出）；</li>
 *         <li>雷雨（STORM）：暗灰的一团，里面下着雨、打着闪；</li>
 *         <li>飞逝（RACE）：日夜飞快地转（24 秒一昼夜，有的倒着转），从外面看一明一暗地闪。</li>
 *       </ul>
 *       走过泡的边界时，几步之内太阳划过天空、雾的颜色和浓淡跟着变（泡里雾薄一些，抬头看得见那个时刻的天）。
 *       每个泡活 4–8 分钟：慢慢鼓起来、绕着天钉慢慢漂（约 0.22 格 / 秒）、再缩回去消失，别处又冒出新的；</li>
 *   <li><b>风眼</b>：天钉周围一圈（半径 30 格起，随范围变大）的时间一直在飞转，雾也最薄——站在天钉底下抬头，日月飞快地从天上划过；</li>
 *   <li><b>鬼打墙</b>：浓雾的边界（0.62 × 半径）是个环。背对天钉往外走，快到边界时前方雾里会浮现出天钉的影子，跨过去就从对面走了回来
 *       （面朝的方向不变，所以眼前正是真的天钉）；<b>面朝天钉、倒退着走</b>才出得去（第一次被绕回来时快捷栏上方会提示）。</li>
 * </ul>
 * 所有量只由（天钉, 时间）决定，同在雾里的人看到的是同一批碎片；只改客户端看到的时刻和天气，服务器上的时间、天气照常。
 */
public final class Rift {
    private Rift() { }

    public static final int OPPOSITE = 0, DUSK = 1, STORM = 2, RACE = 3;
    public static final String[] TYPE_NAMES = {"opposite", "dusk", "storm", "race"};
    /** 鬼打墙的环在 WRAP × 天气半径处（浓雾的边上）。 */
    public static final double WRAP = 0.62;
    /** 飞逝的速度：每秒走多少 tick 的时刻（1000 → 24 秒一昼夜）。 */
    public static final double RACE_SPEED = 1000;
    public static final int MAX_BUBBLES = 22;
    private static final double TAU = Math.PI * 2;

    /**
     * 一个碎片：中心 (x, z)（高度由各端自己按地面算）、半径、鼓起程度 fade（0 → 1 → 0，刚冒出来和快消失时小、淡）、
     * 飞逝的泡是不是倒着转、key（这一代泡自己的随机数种子：闪电、起始时刻都用它）。
     */
    public record Bubble(int slot, int epoch, int type, double x, double z, double radius, double fade, boolean reverse, long key) { }

    public static int byName(String name) {
        for (int i = 0; i < TYPE_NAMES.length; i++) if (TYPE_NAMES[i].equals(name)) return i;
        return -1;
    }

    public static double wrapRadius(Disaster.Zone z) {
        return WRAP * z.radius();
    }

    /** 风眼（时间飞转、雾最薄）的半径。 */
    public static double eyeRadius(Disaster.Zone z) {
        return Math.max(30.0, 0.14 * z.radius());
    }

    /** 现在有几个碎片：刚开始 6 个，范围长满（3 个游戏日）以后 22 个。 */
    public static int count(Disaster.Zone z) {
        return (int) Math.round(6 + (MAX_BUBBLES - 6) * Disaster.smooth(z.t() / Disaster.GROW));
    }

    private static double h(long seed, int i, int k) {
        return SanctifiedZones.hash01(seed, i, k);
    }

    /**
     * 测试用（指令 /celestianail disaster bubble &lt;种类|off&gt;）：把 0 号碎片换成指定种类、固定在天钉旁边 (debugDX, debugDZ) 处、半径 22、鼓满。
     * 位置由指令挑一块干的、开阔的地方（第一次固定在 +62, −62，结果在湖里，截图全是水下）。
     * 单人游戏里服务器和客户端是同一个进程，改一个静态量两边都生效；多人服务器上只是测试工具，不同步。
     */
    public static volatile int debugType = -1;
    public static volatile double debugDX = 62, debugDZ = -62;
    public static final double DEBUG_R = 22;

    /** 第 slot 个碎片此刻的样子。 */
    public static Bubble bubble(Disaster.Zone z, int slot) {
        if (debugType >= 0) {
            // 测试时只留这一个泡：别的泡是随机漂的，会漂到测试机位上（2026-11-15 有一次"泡外"的镜头正好站在一个天然的黑夜泡里）
            return slot == 0 ? new Bubble(0, -1, debugType, z.x() + debugDX, z.z() + debugDZ, DEBUG_R, 1.0, false, 0x5EED00L + debugType)
                    : new Bubble(slot, -1, OPPOSITE, z.x(), z.z(), 1, 0, false, 0);
        }
        double t = z.t();
        long s = z.seed() ^ 0xB0BB1EL;
        double life = 260 + 220 * h(s, slot, 0);
        double u = t / life + h(s, slot, 1);
        int epoch = (int) Math.floor(u);
        double f = u - epoch;
        double fade = Disaster.smooth(f / 0.10) * Disaster.smooth((1 - f) / 0.10) * Disaster.smooth((z.intensity() - 0.3) / 0.4);
        long ks = SanctifiedZones.mix(s ^ (slot * 0x9E3779B97F4A7C15L));
        double rMax = 15 + 12 * h(ks, epoch, 4);
        double eye = eyeRadius(z);
        double inner = eye + rMax + 8, outer = Math.max(inner, wrapRadius(z) - rMax - 6);
        double rho = inner + (outer - inner) * Math.sqrt(h(ks, epoch, 2));
        double dir = h(ks, epoch, 6) < 0.5 ? 1 : -1;
        double th = h(ks, epoch, 3) * TAU + dir * (f * life) * 0.22 / rho;
        double pick = h(ks, epoch, 5);
        int type = pick < 0.40 ? OPPOSITE : pick < 0.62 ? DUSK : pick < 0.82 ? STORM : RACE;
        return new Bubble(slot, epoch, type, z.x() + Math.cos(th) * rho, z.z() + Math.sin(th) * rho,
                rMax * (0.3 + 0.7 * fade), fade, h(ks, epoch, 7) < 0.35, ks ^ (epoch * 0x632BE59BD9B4E019L));
    }

    public static boolean isNight(double dayTime) {
        double d = ((dayTime % 24000) + 24000) % 24000;
        return d > 12600 && d < 23400;
    }

    /** 飞逝的时刻。secs = 连续的游戏秒数。 */
    public static double race(double secs, boolean reverse, long key) {
        double p = h(key, 1, 9) * 24000 + secs * RACE_SPEED * (reverse ? -1 : 1);
        return ((p % 24000) + 24000) % 24000;
    }

    /** 碎片里的时刻（0–24000）。real = 外面真实的时刻。 */
    public static double time(Bubble b, double real, double secs) {
        return switch (b.type()) {
            case OPPOSITE -> isNight(real) ? 6000 : 18000;
            case DUSK -> isNight(real) ? 23700 : 12200;
            case STORM -> real;
            default -> race(secs, b.reverse(), b.key());
        };
    }

    /** 风眼里的时刻：一直往前飞转。 */
    public static double eyeTime(Disaster.Zone z, double secs) {
        return race(secs, false, z.seed() ^ 0xE7EL);
    }

    /** 碎片里的雨、雷（0–1）。只有雷雨的泡下雨；别的泡里是晴天（雾也薄）。 */
    public static float rain(Bubble b) {
        return b.type() == STORM ? 1f : 0f;
    }

    /**
     * 雷雨泡里这一刻有没有打闪：每 0.5 秒一格，约 4% 的格子打一次（平均十几秒一次）。返回这一格的序号，不打闪返回 Long.MIN_VALUE。
     * 客户端在泡里时据此闪白、放雷声、劈一道闪电；从外面看泡也同时一亮。
     */
    public static long strike(Bubble b, double secs) {
        if (b.type() != STORM || b.fade() < 0.5) return Long.MIN_VALUE;
        long k = (long) Math.floor(secs * 2);
        return h(b.key(), (int) k, 13) < (b.epoch() < 0 ? 0.12 : 0.04) ? k : Long.MIN_VALUE;     // 测试泡（epoch −1）打得勤一些
    }

    /** 闪电劈在泡里的哪儿：[dx, dz]（相对泡中心，半径的 0–0.7 倍内）。 */
    public static double[] strikeAt(Bubble b, long k) {
        double a = h(b.key(), (int) k, 14) * TAU, r = b.radius() * 0.7 * Math.sqrt(h(b.key(), (int) k, 15));
        return new double[]{Math.cos(a) * r, Math.sin(a) * r};
    }
}

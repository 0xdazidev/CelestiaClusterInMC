package dev.celestianail.strike;

/**
 * 缓降打击的时间线（2026-11-22，服务器和客户端共用，时间单位：秒，t = 0 为天钉出现在高空）。
 * <p>
 * 和动能打击不同：完整的天钉从目标正上方 START_HEIGHT 格处出现，裹着一圈光（看得清天钉，夜里更显眼），
 * 用 SECONDS 秒缓缓降到悬浮高度（和升空后的天钉一样，原地面以上 NailMotion.HOVER_HEIGHT），不撞地、不留坑。
 * 降的过程中以尖端正下方为圆心，地面一路爆炸、起火，爆炸的范围一圈圈往外扩（frontRadius），越往下越猛（intensity）。
 * 停稳的那一刻闪一下、来一次大爆炸，天钉碎裂：变成破损版，七块碎片从冠部炸开、飞成碎片环（没有外圈的方块团），之后和普通悬浮的天钉一样。
 * <p>
 * 被生电机器招来、机器不在地表时（2026-11-22 第二批，见 {@link Geometry}）：
 * <ul>
 * <li>高空机器（SKY）：小爆炸从机器那一层往外扩（只炸有方块的地方），尖端穿过机器时在机器那里来一次大爆炸；
 *     天钉一路往下，经过的地方（冠部那么粗的一根柱子）全部清掉，照常停在悬浮高度；</li>
 * <li>地下机器（SHALLOW / DEEP）：天钉在地上钻个洞穿下去，一直降到机器那层的空腔里停住（和贯穿打击一样在地下悬浮、不带灾变）；
 *     钻进地面以后，小爆炸在机器那层往外扩，停稳时大爆炸、炸出空腔。</li>
 * </ul>
 * 威力（设置"缓降打击威力"，能量倍数 P）：爆炸范围、每次爆炸的威力 ∝ P^(1/3)，爆炸的次数 ∝ 面积 ∝ P^(2/3)（有上限）。
 */
public final class DescentTimeline {
    private DescentTimeline() { }

    /** 出现时尖端离原地面的高度（格）。 */
    public static final double START_HEIGHT = 520.0;
    /** 从出现到停稳的时间（秒）。 */
    public static final double SECONDS = 50.0;
    public static final int TICKS = (int) Math.round(SECONDS * 20);
    /** 地面爆炸范围的最大半径（格）。 */
    public static final double FRONT_MAX = 90.0;
    /** 高空机器：小爆炸从尖端到达机器那一层之前多少秒开始。 */
    public static final double SKY_LEAD = 16.0;
    /** 碎裂后碎片炸开、飞到环上的时间（秒）。 */
    public static final double BURST_SECONDS = 3.2;

    /** 下降进度 0 → 1：开始慢、中间快、最后几秒慢慢停住（三次缓入缓出，中间最快约 13 格/秒）。 */
    public static double progress(double t) {
        double x = StrikeTimeline.clamp01(t / SECONDS);
        return x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
    }

    public static double tipY(double fromY, double hoverY, double t) {
        return fromY + (hoverY - fromY) * progress(t);
    }

    /** 地面爆炸的猛烈程度 0 → 1：天钉越低越猛（按下降进度），开头几秒就有零星的爆炸。 */
    public static double intensity(double t) {
        if (t < 0) return 0;
        return Math.max(0.05 * StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 3.0)), progress(t));
    }

    /** 爆炸范围的外沿（格）：以尖端正下方为圆心，按时间匀速往外扩。 */
    public static double frontRadius(double t) {
        return 6 + (FRONT_MAX - 6) * Math.pow(StrikeTimeline.clamp01(t / SECONDS), 0.9);
    }

    /** 每 tick 平均几次爆炸。 */
    public static double explosionsPerTick(double t) {
        return 0.05 + 0.7 * Math.pow(intensity(t), 1.4);
    }

    /** 能量倍数 → 长度倍数（爆炸范围、每次爆炸的威力）。 */
    public static double scale(double power) {
        return Math.cbrt(Math.max(0.01, power));
    }

    /** 每 tick 平均几次爆炸（按威力换算，范围大了次数跟着面积涨，上限每 tick 2 次，免得服务器卡）。 */
    public static double explosionsPerTick(double t, double scale) {
        return Math.min(2.0, explosionsPerTick(t) * scale * scale);
    }

    /** 下降进度 p 对应的时刻（progress 的反函数）。 */
    public static double timeAtProgress(double p) {
        if (p <= 0) return 0;
        if (p >= 1) return SECONDS;
        double lo = 0, hi = SECONDS;
        for (int i = 0; i < 40; i++) {
            double mid = (lo + hi) * 0.5;
            if (progress(mid) < p) lo = mid; else hi = mid;
        }
        return (lo + hi) * 0.5;
    }

    /**
     * 一次缓降打击的几何（服务器和客户端都按它算爆炸外沿，客户端用来画地上的光环）：
     *
     * @param fromY   出现时尖端的高度
     * @param hoverY  停稳时尖端的高度（地下的天钉停在空腔里）
     * @param groundY 原地面
     * @param planeY  小爆炸往外扩的那一层（地表 = groundY；高空机器 = 机器的高度；地下 = 空腔中心）
     * @param reach   爆炸外沿最远扩到多远
     * @param burrow  钻到地下（尖端进了地面才开始在机器那层爆炸）
     */
    public record Geometry(double fromY, double hoverY, double groundY, double planeY, double reach, boolean burrow) {
        /** 高空机器（小爆炸在半空那一层）。 */
        public boolean sky() {
            return !burrow && planeY > groundY + 4;
        }

        /**
         * 小爆炸集中在哪一段时间里往外扩、变猛：
         * 地表 = 整个 50 秒；钻地 = 尖端进了地面到停稳；高空机器 = 尖端到达机器那一层之前的 SKY_LEAD 秒（越近越猛，平台中间留给天钉自己撞穿），
         * 机器比悬浮的尖端还低的话就是停稳之前的 SKY_LEAD 秒。
         */
        public double frontStart() {
            if (sky()) return Math.max(0, frontEnd() - SKY_LEAD);
            if (!burrow || fromY <= hoverY) return 0;
            return timeAtProgress((fromY - groundY) / (fromY - hoverY));
        }

        public double frontEnd() {
            if (sky() && planeY > hoverY && fromY > hoverY) return timeAtProgress((fromY - planeY) / (fromY - hoverY));
            return SECONDS;
        }

        /** t 时刻爆炸的外沿（还没开始是 0）。 */
        public double front(double t) {
            double t0 = frontStart(), t1 = frontEnd();
            if (t < t0) return 0;
            double x = StrikeTimeline.clamp01((t - t0) / Math.max(1, t1 - t0));
            return 6 + (reach - 6) * Math.pow(x, 0.9);
        }

        /** 爆炸的猛烈程度：地表的按下降进度；钻地和高空机器在自己那一段里 0 → 1。 */
        public double intensity(double t) {
            if (!burrow && !sky()) return DescentTimeline.intensity(t);
            double t0 = frontStart(), t1 = frontEnd();
            if (t < t0) return 0;
            return Math.max(0.15, StrikeTimeline.clamp01((t - t0) / Math.max(1, t1 - t0)));
        }

        /** 尖端在 t 时刻的高度。 */
        public double tip(double t) {
            return tipY(fromY, hoverY, t);
        }
    }

    /** 包着天钉的那圈光的亮度 0 → 1：出现时 1.5 秒亮起，降的过程中慢慢变强，停稳后 1 秒内收掉（碎裂的闪光接上）。 */
    public static double wrap(double t) {
        if (t < 0) return 0;
        double in = StrikeTimeline.smooth(StrikeTimeline.clamp01(t / 1.5));
        return in * (0.7 + 0.3 * progress(t));
    }
}

package dev.celestianail.strike;

/**
 * 一次打击的时间线（服务器和客户端共用，时间单位：秒，t=0 为按下召唤）。
 * 物理见 docs/PLAN.md：1550 m 释放，10 s 命中，越落越快（加加速度恒定，C 型）。
 */
public final class StrikeTimeline {
    public static final double RELEASE_ALTITUDE = 1550.0;   // 目标上方，米 = 格
    public static final double COUNTDOWN = 10.0;            // 秒
    public static final int COUNTDOWN_TICKS = (int) Math.round(COUNTDOWN * 20);
    /** 加加速度：s(t) = J t³ / 6，10 s 落完 1550 m。 */
    public static final double JERK = 6.0 * RELEASE_ALTITUDE / (COUNTDOWN * COUNTDOWN * COUNTDOWN);
    public static final double SOUND_SPEED = 343.0;
    /** 突破音障的时刻：v = J t² / 2 = 343。 */
    public static final double MACH_TIME = Math.sqrt(2 * SOUND_SPEED / JERK);
    /**
     * 天钉冲出光团、开始猛扎的时刻（高度约 756 m）：星芒和光团收缩，等离子光、尾迹、甩出的晶块接上。
     * 天钉本体从打击一开始就画出来（远处用挪近缩小的替身），这一刻不再"刷出"模型。
     */
    public static final double BREAKOUT_TIME = 8.0;
    public static final int BREAKOUT_TICKS = (int) Math.round(BREAKOUT_TIME * 20);
    /** 广播范围（水平距离）。超出服务器视距的玩家也要看到高空闪光和下落。 */
    public static final double BROADCAST_RANGE = 4096.0;

    // 撞击（C 型，真实物理，见 docs/PLAN.md）。天钉大小见 NailScale：原模型 1 单位 = 1 米时（S = 1）体积约 600 m³、
    // 质量约 1600 t；放大 S 倍后体积、质量 ∝ S³。撞击速度由下落曲线定死（465 m/s），所以动能 ∝ S³。
    private static final double S = dev.celestianail.NailScale.S;
    /** 撞击速度（m/s）。 */
    public static final double IMPACT_SPEED = 0.5 * JERK * COUNTDOWN * COUNTDOWN;
    /** 质量（kg）：600 m³ × 2700 kg/m³ × S³。 */
    public static final double MASS = 1.6e6 * S * S * S;
    /** 撞击动能（J），S = 1.3 时约 3.8×10¹¹ J ≈ 91 t TNT。 */
    public static final double IMPACT_ENERGY = 0.5 * MASS * IMPACT_SPEED * IMPACT_SPEED;

    /** 撞击坑半径 / 深度（S = 1 时 37 / 15 格；∝ S^0.83，见 NailScale.CRATER）。S = 1.3 → 46 / 18.6 格。 */
    public static final double CRATER_RADIUS = 37.0 * dev.celestianail.NailScale.CRATER;
    public static final double CRATER_DEPTH = 15.0 * dev.celestianail.NailScale.CRATER;
    /**
     * 爆炸超压到达某个值的距离 ∝ 能量的立方根（霍普金森—克兰兹比例律）∝ S：
     * 直接击杀（约 200 kPa）100 → 130 格，冲击波伤害（约 35 kPa）250 → 325 格，震屏 / 声音（约 7 kPa）690 → 897 格。
     */
    public static final double KILL_RADIUS = 100.0 * S;
    public static final double SHOCK_RADIUS = 250.0 * S;
    public static final double SHAKE_RADIUS = 690.0 * S;
    /** 破损版尖端埋进坑底的深度。 */
    public static final double EMBED_DEPTH = 6.0 * S;
    /** 下落路径伤害半径。 */
    public static final double PATH_RADIUS = 8.0 * S;
    /** 天钉长度（尖端到冠顶）。 */
    public static final double NAIL_LENGTH = 36.5 * S;

    // ---- 打到机器那一层（生电机器招来天钉，见 docs/PLAN.md「生存：大型生电机器招来天钉」）----
    /**
     * 地下空腔（椭球）的水平 / 竖直半轴：按"装得下在里面悬浮的天钉和缩小的碎片环"定，不按真实物理（真实的地下爆炸空腔小得多）。
     * S = 1.3 时约 40 / 35 格（80 宽、70 高）。
     */
    public static final double CAVE_RX = 31.0 * S;
    public static final double CAVE_RY = 27.0 * S;
    /** 空腔外面一圈碎裂带的外沿（按空腔半径的倍数）。 */
    public static final double CAVE_SHELL = 1.22;
    /** 空腔顶上至少留这么厚的岩顶，不够厚就改成露天的浅埋爆炸。 */
    public static final double CAVE_ROOF = 10.0;
    /** 在空腔里悬浮时，尖端离空腔底的高度（冠部那圈碎片刚好不碰顶）。 */
    public static final double CAVE_HOVER_CLEAR = 5.0;
    /** 贯穿孔的半径（孔口一圈漏斗更宽）。 */
    public static final double SHAFT_RADIUS = 4.5;
    public static final double SHAFT_RIM_RADIUS = 14.0;
    /** 机器重心比原地面低这么多以上才用"浅埋爆炸"（再浅的话地表的坑本来就够深）。 */
    public static final double SHALLOW_MIN = CRATER_DEPTH;
    /** 机器重心比原地面低这么多以上才用"贯穿打击 + 地下空腔"：空腔上半高 + 岩顶。 */
    public static final double DEEP_MIN = CAVE_RY + CAVE_ROOF;
    /** 机器重心比下面的天然地面高出这么多以上算"高空机器"（刷怪塔平台之类）：天钉竖直穿过它，再在下面的地面成坑。 */
    public static final double SKY_MIN = 24.0;
    /** 钻地：天钉从碰到地表到停在机器那层，按匀减速算（465 m/s → 0），深 d 格用时 2d / v 秒。 */
    public static double penetrationSeconds(double depth) {
        return 2.0 * Math.max(0, depth) / IMPACT_SPEED;
    }

    // 冲击波：地面撞击 → 半球形爆炸波。强激波阶段按泰勒—冯·诺依曼—谢多夫解 r = K t^0.4，
    // K = (2E/ρ)^(1/5)（地面爆炸能量只往上半空间走，等效能量翻倍）；波速降到声速后按 343 m/s 匀速传播。
    public static final double BLAST_ENERGY = IMPACT_ENERGY;      // J
    private static final double ST_K = Math.pow(2 * BLAST_ENERGY / 1.2, 0.2);                 // S=1.3 时 ≈ 229
    private static final double ST_T = Math.pow(SOUND_SPEED / (0.4 * ST_K), -1 / 0.6);        // ≈ 0.11 s
    private static final double ST_R = ST_K * Math.pow(ST_T, 0.4);                             // ≈ 95 m
    /** 剥光树叶 / 部分剥落的半径（超压约 70 kPa / 35 kPa），∝ S。 */
    public static final double LEAF_STRIP_FULL = 150.0 * S;
    public static final double LEAF_STRIP_MAX = SHOCK_RADIUS;
    /** 零星起火的范围（热辐射点燃），外沿 ∝ S^1.23。 */
    public static final double FIRE_MIN = CRATER_RADIUS + 2;
    public static final double FIRE_MAX = 120.0 * dev.celestianail.NailScale.THERMAL;

    private StrikeTimeline() { }

    /** 命中后 t 秒冲击波前沿的半径。 */
    public static double shockRadius(double t) {
        if (t <= 0) return 0;
        return t < ST_T ? ST_K * Math.pow(t, 0.4) : ST_R + SOUND_SPEED * (t - ST_T);
    }

    /** 冲击波到达距离 r 处的时刻（秒）。 */
    public static double shockTime(double r) {
        return r <= ST_R ? Math.pow(Math.max(r, 0) / ST_K, 2.5) : ST_T + (r - ST_R) / SOUND_SPEED;
    }

    /** 尖端离目标的高度。 */
    public static double altitude(double t) {
        if (t <= 0) return RELEASE_ALTITUDE;
        if (t >= COUNTDOWN) return 0;
        return RELEASE_ALTITUDE - JERK * t * t * t / 6.0;
    }

    /**
     * 高速才有的效果（尖端等离子光、尾迹、地面光斑）的强度 0→1：按速度渐渐出现，不在某一刻突然冒出来。
     * 约 5.5 s（139 m/s）开始，约 8 s（298 m/s）满。
     */
    public static double plasma(double t) {
        double vf = speed(t) / speed(COUNTDOWN);
        return smooth(clamp01((vf - 0.3) / 0.34));
    }

    public static double speed(double t) {
        if (t <= 0) return 0;
        return 0.5 * JERK * Math.min(t, COUNTDOWN) * Math.min(t, COUNTDOWN);
    }

    /**
     * 包裹天钉的光团在 t 时刻的状态（中心在天钉中部）。尺寸是世界里的米数（半边长）。
     * veil 是盖在天钉前面的一层白光（普通混合，不是加色，veilSize 是高斯淡出的 σ）：天钉被强光裹着，放大看也只能勉强看清轮廓。
     */
    public record Flash(float starAlpha, double starSize, float starRot,
                        float glowAlpha, double glowSize,
                        float raysAlpha, double raysSize, float raysRot,
                        float veilAlpha, double veilSize) {
        public static final Flash NONE = new Flash(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /**
     * 0–0.35 s 弹出；之后慢慢变大变亮并呼吸闪烁；7–8 s 再涨一点（猛扎之前蓄力）；8–8.8 s 星芒和光团收缩、天钉冲出来。
     * 天钉一直裹在光团正中（从一开始就画出来），没有外圈的大光环；望远镜放大不做特殊处理，眩光和天钉一起放大，
     * 所以光团只比天钉大几倍：放大时是一团强光包着天钉，天钉勉强看得清。
     */
    public static Flash flash(double t) {
        if (t < 0 || t > COUNTDOWN) return Flash.NONE;
        double pop = t < 0.35 ? easeOutBack(t / 0.35) : 1.0;
        double grow = 1.0 + 0.5 * smooth(clamp01((t - 0.35) / 6.65)) + 0.4 * smooth(clamp01((t - 7.0) / 1.0));
        double pulse = 1.0 + 0.08 * Math.sin(t * Math.PI * 4.0) + 0.04 * Math.sin(t * Math.PI * 9.0);
        double reveal = smooth(clamp01((t - BREAKOUT_TIME) / 0.8));          // 0 → 1：收缩，天钉冲出来
        double bright = 0.75 + 0.25 * smooth(clamp01(t / 7.0));
        double ramp = t < 0.08 ? t / 0.08 : 1.0;

        double star = 160.0 * S * pop * grow * pulse * (1 - 0.95 * reveal);
        float starA = (float) clamp01(bright * ramp * (1 - 0.9 * reveal));
        float rot = (float) (0.035 * Math.sin(t * 1.7));
        double glow = 75.0 * S * grow * pulse * (1 - 0.9 * reveal);
        float glowA = (float) (0.95 * bright * (1 - 0.8 * reveal));
        float raysA = (float) (0.4 * smooth(clamp01((t - 0.15) / 1.2)) * (1 - reveal));
        double rays = 130.0 * S * grow;
        double veil = 30.0 * S * pop * pulse * Math.sqrt(grow) * (1 - 0.9 * reveal);   // 高斯的 σ：天钉两端（±18 m × S）约 0.75 倍中心浓度
        float veilA = (float) (0.62 * bright * ramp * (1 - reveal));
        return new Flash(starA, star, rot, glowA, glow, raysA, rays, (float) (t * 0.12), veilA, veil);
    }

    public static double clamp01(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }
    public static double smooth(double x) { return x * x * (3 - 2 * x); }
    static double easeOutBack(double x) {
        double c1 = 1.70158, c3 = c1 + 1;
        return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
    }
}

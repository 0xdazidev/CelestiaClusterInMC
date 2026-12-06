package dev.celestianail.sanct;

/**
 * 环境的圣土化（星球变得不宜居）：以天钉正下方为圆心慢慢往外推进，越近越快、越严重。
 * <p>
 * 每一列地面有一个"受害程度"（stage，连续值 0–4），由离天钉的距离 d 和异象开始后的时间 t 决定（服务器和客户端算出来一样）：
 * <ol>
 *   <li>0→1 枯萎：花草枯死（变枯灌木或消失），一部分草方块露出泥土；</li>
 *   <li>1→2 干旱：草方块都成了泥土 / 砂土，树叶掉光，积雪化掉，浅水开始干涸；</li>
 *   <li>2→3 沙漠化：表层的土、砾石变成沙子，水越退越深直到干涸；</li>
 *   <li>3→4 白色荒漠：沙子和表层岩石变成白色的圣土沙（SanctifiedSandBlock），枯树、枯灌木也没了，彻底贫瘠。</li>
 * </ol>
 * 推进：前沿约 15 个游戏日推到 RANGE；前沿到达后按"剂量" = 经过的时间 × 强度累积，强度随距离指数衰减（越远越慢、越轻），
 * 所以远处可能一直停在枯萎 / 干旱，只有天钉附近会变成白色荒漠。每一列的阈值再乘一点噪声，边界是斑驳的、不是整齐的圆。
 * 站在沙漠化（≥ 2.8）以上的地面上，即使不在圣土块里也会被挂上轻度的「圣土化」（见 SanctifiedServer）。
 */
public final class SanctifiedWorld {
    private SanctifiedWorld() { }

    /** 最远推进到多远（格）。 */
    public static final double RANGE = 3000.0;
    /** 环境变化从异象开始后多少秒开始（圣土块先冒出来一会儿）。 */
    public static final double START = 60.0;
    /** 前沿推到 RANGE 用的时间（秒）：15 个游戏日。 */
    public static final double SPREAD = 18000.0, FRONT_POW = 0.75;
    /** 强度的衰减长度（格）。 */
    public static final double FALLOFF = 900.0;
    /**
     * 到达各阶段需要的剂量（强度 1 时的秒数，1 个游戏日 = 1200 秒）：开始枯萎 6 分钟、干旱 2 天、沙漠 5 天、白色荒漠 10 天。
     * 加上每列 ±15% 的快慢，天钉附近约第 8.7 天开始出现白色荒漠，约第 12 天整片变白。
     */
    public static final double[] DOSE = {0, 360, 2400, 6000, 12000};
    /** 站在这个程度以上的地面上会被挂轻度的圣土化。 */
    public static final double AURA_STAGE = 2.8;

    /** 环境变化的前沿此刻推到多远（范围倍数 k，见 NailConfig.Tuning.sanct；按范围拉伸：调用 stage / dose 时距离要先除以 k）。 */
    public static double frontRadius(double t, double k) {
        return frontRadius(t) * k;
    }

    public static double frontRadius(double t) {
        if (t <= START) return 0;
        double u = Math.min(1.0, (t - START) / SPREAD);
        return RANGE * Math.pow(u, FRONT_POW);
    }

    public static double arrival(double d) {
        return START + SPREAD * Math.pow(Math.min(1.0, d / RANGE), 1.0 / FRONT_POW);
    }

    /** 强度 1 下的剂量（秒）。 */
    public static double dose(double d, double t) {
        if (d > RANGE) return 0;
        double a = t - arrival(d);
        return a <= 0 ? 0 : a * Math.exp(-d / FALLOFF);
    }

    /**
     * (x, z) 这一列的受害程度 0–4。seed 用天钉的种子；d 是到天钉轴线的水平距离；t 是异象开始后的秒数。
     * 噪声让同一距离上的进度有快有慢（±15%），一块一块地先变。
     */
    public static double stage(long seed, int x, int z, double d, double t) {
        double D = dose(d, t);
        if (D <= 0) return 0;
        double jitter = 0.85 + 0.3 * (0.7 * SanctifiedZones.valueNoise(seed, x / 11.0, z / 11.0) + 0.3 * SanctifiedZones.valueNoise(seed ^ 0x3C6EF372L, x / 3.0, z / 3.0));
        D *= jitter;
        for (int s = 1; s < DOSE.length; s++) {
            if (D < DOSE[s]) return (s - 1) + (D - DOSE[s - 1]) / (DOSE[s] - DOSE[s - 1]);
        }
        return 4.0;
    }

    public static long seed(java.util.UUID id) {
        return SanctifiedZones.mix(id.getLeastSignificantBits() ^ 0x5A17C7L) ^ id.getMostSignificantBits();
    }
}

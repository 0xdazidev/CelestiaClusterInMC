package dev.celestianail.disaster;

/**
 * 龙卷风的形状和风场（纯计算，服务器算风力、客户端画漏斗云都用它）。
 * <p>
 * 龙卷风以天钉轴线为中心、不移动：天钉悬浮时尖端在原地面以上约 94 格、冠顶约 141 格，碎片环内圈半径约 30–40 格，
 * 所以漏斗是一根又高又粗的"楔形"龙卷风——地面处风墙半径约 55 格（直径 110），往上慢慢变粗，天钉那个高度约 64–70 格，
 * 顶上（原地面以上 400 格，云底）一下子张开（半径约 275）接进云盘。天钉在风眼里，风眼里是平静的。
 * （2026-11-15 用户嫌直径和高度都小：从地面半径 30、高 250 放大到现在的 55、400，风场、卷东西的范围、云盘、沙尘、找火的范围跟着放大。）
 * 刚出现时又细又淡，从云底往下伸，随强度长到完整大小。
 * （2026-11-22 粗细和高度可以在设置里调：直径 40–300 格、高度 150–700 格，形状的比例不变，风场、卷东西的范围、云盘、找火的范围跟着变。）
 */
public final class Tornado {
    private Tornado() { }

    /** 漏斗顶（云底）在原地面以上多高。 */
    public static final double TOP = 400.0;
    /** 云盘的半径。 */
    public static final double DECK_RADIUS = 650.0;
    /** 玩家最多被卷到离漏斗底多高（再高风就托不住了，被甩出去）。 */
    public static final double PLAYER_LIFT = 15.0;

    /** 漏斗底的高度：有坑的话漏斗扎在坑里（半径 30 格处坑深约 10 格）。 */
    public static double baseY(Disaster.Zone z) {
        return z.groundY() - (z.crater() ? 11.0 : 1.0);
    }

    /** 漏斗顶（云底）离原地面多高（按设置）。 */
    public static double top(Disaster.Zone z) {
        return TOP * z.th();
    }

    public static double height(Disaster.Zone z) {
        return z.groundY() + top(z) - baseY(z);
    }

    /** 云盘的半径（随粗细变）。 */
    public static double deckRadius(Disaster.Zone z) {
        return DECK_RADIUS * z.tw();
    }

    /** 高度比例 hn 处风墙中心的半径（按这个灾变的强度和粗细）。 */
    public static double radius(Disaster.Zone z, double hn) {
        return radius(hn, z.intensity(), z.tw());
    }

    /** 高度比例 hn（0 = 漏斗底，1 = 云底）处风墙中心的半径（格），I = 灾变强度，w = 粗细倍数（地面直径 110 格 = 1）。 */
    public static double radius(double hn, double intensity, double w) {
        hn = Disaster.clamp01(hn);
        double flare = Disaster.smooth((hn - 0.84) / 0.16);
        double r = 55.0 + 55.0 * Math.pow(hn, 1.3) + 165.0 * flare * flare;
        return r * (0.5 + 0.5 * intensity) * w;
    }

    /** 风的加速度（格 / tick²）：[ax, ay, az, 在风墙里的程度 0–1]。 */
    public static double[] wind(Disaster.Zone z, double px, double py, double pz, boolean player) {
        double[] out = new double[4];
        double I = z.intensity();
        if (I < 0.25) return out;
        double base = baseY(z), H = height(z);
        double h = py - base;
        if (h < -6 || h > H) return out;
        double dx = px - z.x(), dz = pz - z.z();
        double rho = Math.hypot(dx, dz);
        double wallR = radius(h / H, I, z.tw());
        if (rho > wallR * 3.2 || rho < 1e-3) return out;
        double k = Disaster.smooth((I - 0.25) / 0.5);
        double rx = dx / rho, rz = dz / rho;          // 径向（朝外）
        double tx = -rz, tz = rx;                      // 切向（逆时针）
        double u = rho / wallR;
        // 风墙：u ≈ 1 最强；风眼里（u < 0.55）几乎没有风；墙外是越来越弱的入流
        double wall = u < 1 ? Disaster.smooth((u - 0.55) / 0.4) : Math.exp(-(u - 1) * (u - 1) / 0.18);
        double inflow = u <= 1 ? 0 : Disaster.clamp01((3.2 - u) / 2.2) * (1 - wall * 0.5);
        double tang = 0.085 * wall + 0.022 * inflow;
        double radial = -0.030 * inflow;                // 墙外往里吸
        double lift = 0;
        double cap = player ? PLAYER_LIFT : H * 0.8;
        if (wall > 0.25 && h < cap) lift = 0.105 * wall;
        // 卷到高处以后往外甩
        if (h > (player ? PLAYER_LIFT * 0.6 : 60) && wall > 0.3) radial += 0.035 * wall;
        out[0] = (tx * tang + rx * radial) * k;
        out[1] = lift * k;
        out[2] = (tz * tang + rz * radial) * k;
        out[3] = wall * k;
        return out;
    }
}

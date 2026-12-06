package dev.celestianail.entity;

/** 升空 / 悬浮的运动曲线（服务器和客户端共用，时间单位：秒）。 */
public final class NailMotion {
    /** 悬浮时尖端离原地面的高度：原定 72 格（PLAN：70–80 格）是按原模型大小定的，随天钉一起放大（NailScale）。 */
    public static final double HOVER_HEIGHT = 72.0 * dev.celestianail.NailScale.S;
    public static final double RISE_SECONDS = 20.0;
    /** 前几秒原地震动、挣脱。 */
    public static final double BREAK_FREE = 3.0;

    private NailMotion() { }

    /** 升空进度 0→1：前 3 秒只挪动一点点，之后先加速后减速。 */
    public static double riseProgress(double t) {
        if (t <= 0) return 0;
        if (t >= RISE_SECONDS) return 1;
        if (t < BREAK_FREE) return 0.012 * (t / BREAK_FREE);
        double x = (t - BREAK_FREE) / (RISE_SECONDS - BREAK_FREE);
        double e = x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
        return 0.012 + 0.988 * e;
    }

    public static double riseY(double fromY, double toY, double t) {
        return fromY + (toY - fromY) * riseProgress(t);
    }

    /**
     * 挣脱时的震动强度 0→1→0：前 3 秒越来越强（快拔出来时最强），拔出后 1 秒内平息。
     * 只做小幅高频的震动，不做大幅摇晃。
     */
    public static double shakeStrength(double t) {
        if (t <= 0 || t > BREAK_FREE + 1.0) return 0;
        return t < BREAK_FREE ? 0.35 + 0.65 * (t / BREAK_FREE) : 1 - (t - BREAK_FREE);
    }

    /** 震动位移（格），axis 用来让 x / z 两个方向错开。幅度约 0.06 格，几种不成倍数的高频叠加，看起来是抖而不是摆。 */
    public static double shakeOffset(double t, int axis) {
        double s = shakeStrength(t);
        if (s <= 0) return 0;
        double p = axis * 1.7;
        return 0.06 * s * (Math.sin(t * 157.0 + p) * 0.5 + Math.sin(t * 233.0 + 2.1 * p) * 0.3 + Math.sin(t * 97.0 + 0.6 * p) * 0.2);
    }

    /** 悬浮时的上下浮动（格）。 */
    public static double hoverBob(double seconds) {
        return 0.6 * dev.celestianail.NailScale.S * Math.sin(seconds * Math.PI * 2 / 8.0);
    }
}

package dev.celestianail.strike;

import dev.celestianail.NailScale;

/**
 * 7.3 新打击模式时间线（服务器与客户端共用）。
 * <p>
 * 时间约定：
 * <ul>
 *   <li>{@code t} = 自触发以来经过的秒数；</li>
 *   <li>{@code launchDur} = {@code hasCaster ? LAUNCH_SECONDS : 0.0}；</li>
 *   <li>{@code portalT = t - launchDur}：破云、旋转星环、极速下坠、冲击帧、光柱消散全部按 {@code portalT} 统一编排。</li>
 * </ul>
 */
public final class Strike73Timeline {
    public static final double LAUNCH_SECONDS = 0.85;
    public static final double PORTAL_BURST_END = 0.55;
    public static final double FALL_START_T = 3.05;
    public static final double FALL_DURATION = 0.40;
    public static final double IMPACT_PORTAL_T = 3.45;       // FALL_START_T + FALL_DURATION
    // 原片约 15.40 s 触地，16.20 s 先出细光，16.55 s 主柱吞没钉冠。
    public static final double IMPACT_FRAMES_END = IMPACT_PORTAL_T + 0.35;
    public static final double PILLAR_START = IMPACT_PORTAL_T + 0.78;
    public static final double PILLAR_PEAK = IMPACT_PORTAL_T + 1.19;
    public static final double PENETRATION_END = IMPACT_PORTAL_T + 1.26;
    public static final double FX_FADE_END_T = IMPACT_PORTAL_T + 2.40;
    public static final double CINEMATIC_END_T = IMPACT_PORTAL_T + 2.00;

    /** 云涡高度（地表上方米数，高于 ClientFlashLight.CLOUD_HEIGHT = 260）。 */
    public static final double PORTAL_ALTITUDE = 320.0;
    /** 生存模式玩家疾跑跳最高逃离速度（m/s）。 */
    public static final double MAX_ESCAPE_SPEED = 7.13;

    private Strike73Timeline() { }

    public static double launchDuration(boolean hasCaster) {
        return hasCaster ? LAUNCH_SECONDS : 0.0;
    }

    public static double impactSeconds(boolean hasCaster) {
        return launchDuration(hasCaster) + IMPACT_PORTAL_T;
    }

    public static int impactTicks(boolean hasCaster) {
        return (int) Math.round(impactSeconds(hasCaster) * 20.0);
    }

    /** 尖端在 portalT 时刻离目标地面的高度。 */
    public static double altitude(double portalT) {
        if (portalT <= FALL_START_T) return PORTAL_ALTITUDE;
        if (portalT >= IMPACT_PORTAL_T) return 0.0;
        double u = (portalT - FALL_START_T) / FALL_DURATION;
        return PORTAL_ALTITUDE * (1.0 - (0.35 * u + 0.65 * u * u * u));
    }

    /**
     * 100% 必死范围（米）：即使玩家在触发瞬间立即以生存疾跑跳（7.13 m/s）全力逃跑，
     * 到冲击波到达必死半径时也绝无可能跑出杀伤圈的范围。
     */
    public static double guaranteedKillRadius(StrikePower pw, boolean hasCaster) {
        double kr = pw.killRadius();
        double escape = MAX_ESCAPE_SPEED * (impactSeconds(hasCaster) + pw.shockTime(kr));
        return Math.min(kr, Math.max(16.0, kr - escape));
    }

    /** 接触地面后继续下沉，直到全高约 43.36 × S 的钉身完全沉入地表。 */
    public static double penetrationDepth(double portalT) {
        double dt = portalT - IMPACT_PORTAL_T;
        // 先急停，钉冠在飞石中短暂停留，最后一段随主光柱下沉。
        double entry = 1.0 - Math.pow(1.0 - clamp01(dt / 0.50), 3.0);
        double settle = smooth(dt / 1.10);
        double sink = smooth((portalT - PILLAR_START - 0.23) / (PENETRATION_END - PILLAR_START - 0.23));
        return NailScale.S * (18.5 * entry + 2.5 * settle + 25.0 * sink);
    }

    public static double shaftWidthScale(StrikePower power) {
        return 1.30 * Math.max(0.68, Math.min(2.0, power.crater()));
    }

    public static double clamp01(double x) {
        return x < 0 ? 0 : (x > 1 ? 1 : x);
    }

    public static double smooth(double x) {
        x = clamp01(x);
        return x * x * (3.0 - 2.0 * x);
    }
}

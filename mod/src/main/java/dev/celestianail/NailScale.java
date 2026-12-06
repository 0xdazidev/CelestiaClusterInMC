package dev.celestianail;

/**
 * 天钉在模组里的大小：相对原游戏模型（解包出来 1 单位 = 1 米，柱身直径 4.2 m、尖端到冠顶 36.5 m）的放大倍数。
 * <p>
 * 依据：用户在游戏里实测，天钉柱身的直径大约是成年女性角色（火神玛薇卡）走 7–8 步的距离。
 * 解包的火神身体网格（含头发）高 1.715 m；走路循环 1.333 s 两步，按人体比例一步约 0.43 × 身高 ≈ 0.74 m，
 * 7.5 步 ≈ 5.5 m → 5.5 / 4.2 ≈ 1.3。如果指的是跑步（默认的移动），一步约 1.2–1.3 m，直径会到 9–10 m，倍数约 2.2。
 * <p>
 * 和尺寸有关的量都从这里推出来（见 StrikeTimeline、NailMotion、NailGlow、NailAnomaly），改这一个数就能整体换算：
 * 质量、动能 ∝ S³；爆炸超压的各个半径 ∝ 能量的立方根 ∝ S；撞击坑 ∝ S^0.83；热辐射点燃半径 ∝ S^1.23；其余长度 ∝ S。
 */
public final class NailScale {
    private NailScale() { }

    public static final double S = 1.3;
    public static final float SF = (float) S;

    /**
     * 撞击坑尺寸的倍数：Schmidt–Holsapple 重力区，坑直径 D ≈ K·a·(g·a/U²)^(-β) ∝ a^(1-β)·U^(2β)。
     * 撞击速度不变（下落曲线按时间定死），只有弹体半径 a ∝ S，β ≈ 0.17（松散岩土）→ D ∝ S^0.83。
     */
    public static final double CRATER = Math.pow(S, 0.83);

    /** 热辐射点燃半径的倍数：火球的热通量到达某个阈值的距离 ∝ E^0.41（核爆经验律），E ∝ S³ → S^1.23。 */
    public static final double THERMAL = Math.pow(S, 1.23);

    public static double s(double v) {
        return v * S;
    }
}

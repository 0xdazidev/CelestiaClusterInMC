package dev.celestianail.strike;

/**
 * 动能打击的威力（2026-11-22 加的设置"动能打击威力"，见 NailConfig.KINETIC_POWER）：撞击能量 = 默认的 p 倍，其余全按物理比例换算。
 * <p>
 * 天钉的大小和下落曲线不变（还是 10 秒从 1550 m 砸下来），改的只是"这一下有多大能量"，所以：
 * <ul>
 * <li>爆炸超压到达某个值的距离 ∝ E^(1/3)（霍普金森—克兰兹比例律）：直接击杀、冲击波伤害、剥光树叶、震屏 / 声音的范围；</li>
 * <li>撞击 / 爆炸坑在重力区的尺寸 ∝ E^0.29（坑直径 ∝ W^(1/3.4)，大当量地面爆炸的经验律）：坑的半径和深度一起变；</li>
 * <li>热辐射点燃的半径 ∝ E^0.41（核爆经验律，见 NailScale.THERMAL）：零星起火的范围；</li>
 * <li>冲击波前沿：强激波阶段 r = K t^0.4、K ∝ E^0.2（泰勒—冯·诺依曼—谢多夫），之后按声速走——能量大的冲击波开头冲得更远。</li>
 * </ul>
 * 服务器在打击开始时按设置定下 p（StrikePlan.power），命中时随 StrikeImpactPacket 发给客户端，画面和伤害用同一个 p。
 */
public record StrikePower(double p) {
    public static final StrikePower DEFAULT = new StrikePower(1.0);
    private static final double ST_K0 = Math.pow(2 * StrikeTimeline.BLAST_ENERGY / 1.2, 0.2);

    public static StrikePower of(double p) {
        return Math.abs(p - 1) < 1e-6 ? DEFAULT : new StrikePower(Math.max(0.01, p));
    }

    /** 按服务器的设置。 */
    public static StrikePower configured() {
        return of(dev.celestianail.NailConfig.tuning().kinetic());
    }

    /** 超压半径的倍数 ∝ E^(1/3)。 */
    public double blast() { return Math.cbrt(p); }
    /** 坑尺寸的倍数 ∝ E^0.29。 */
    public double crater() { return Math.pow(p, 0.29); }
    /** 热辐射点燃半径的倍数 ∝ E^0.41。 */
    public double thermal() { return Math.pow(p, 0.41); }

    public double energy() { return StrikeTimeline.IMPACT_ENERGY * p; }
    /** TNT 当量（吨）。 */
    public double tntTons() { return energy() / 4.184e9; }

    public double craterRadius() { return StrikeTimeline.CRATER_RADIUS * crater(); }
    public double craterDepth() { return StrikeTimeline.CRATER_DEPTH * crater(); }
    public double killRadius() { return StrikeTimeline.KILL_RADIUS * blast(); }
    public double shockRadius() { return StrikeTimeline.SHOCK_RADIUS * blast(); }
    public double shakeRadius() { return StrikeTimeline.SHAKE_RADIUS * blast(); }
    public double leafStripFull() { return StrikeTimeline.LEAF_STRIP_FULL * blast(); }
    public double leafStripMax() { return shockRadius(); }
    public double fireMin() { return craterRadius() + 2; }
    public double fireMax() { return Math.max(fireMin() + 8, StrikeTimeline.FIRE_MAX * thermal()); }

    private double k() { return ST_K0 * Math.pow(p, 0.2); }
    private double tSonic() { return Math.pow(StrikeTimeline.SOUND_SPEED / (0.4 * k()), -1 / 0.6); }

    /** 命中后 t 秒冲击波前沿的半径。 */
    public double shockRadius(double t) {
        if (t <= 0) return 0;
        double K = k(), T = tSonic();
        return t < T ? K * Math.pow(t, 0.4) : K * Math.pow(T, 0.4) + StrikeTimeline.SOUND_SPEED * (t - T);
    }

    /** 冲击波到达距离 r 处的时刻（秒）。 */
    public double shockTime(double r) {
        double K = k(), T = tSonic(), R = K * Math.pow(T, 0.4);
        return r <= R ? Math.pow(Math.max(r, 0) / K, 2.5) : T + (r - R) / StrikeTimeline.SOUND_SPEED;
    }
}

package dev.celestianail.entity;

/**
 * 天钉异象（7.1「异变」里各地天钉上空的十字光柱）：天钉升空悬浮后，用「地原胚质」对它使用触发，之后一直存在。
 * <p>
 * 参考 7.1 过场动画「遗赠」（docs/reference/pv71/）：
 * 0:51–0:54 地原胚质是金白色的光核，外面一层淡紫色半透明光球、缠着紫色和蓝色丝带（封印）；
 * 0:55–0:58 紫色封印散去，只剩一颗带透明外壳的金色光球；1:00 金球没入天钉，金色爆闪加一圈金色光点；
 * 1:04–1:10 天钉表面裂纹越来越多、有的透出青光；1:12–1:16 碎块剥落往下掉，扬起烟尘。
 * 光柱参考玩家拍的各地天钉异象：一根很高的细长光针；交叉处是空心的四角星（只有轮廓亮、中心暗），
 * 下尖刺的两条亮边延伸进光柱、往下才汇成一条；两侧短横臂上一串 ✦ 星点，一道很淡的水平长光痕；
 * 下段光柱白芯蓝晕，一侧一列细小光点，周围飘着几个暖白色光球。
 * 时间单位：秒，从使用地原胚质那一刻算起。长度单位：格（米），光柱从冠顶（尖端 + 36.5）往上量。
 */
public final class NailAnomaly {
    private NailAnomaly() { }

    /** 光柱的尺寸都按原模型大小定，再随天钉放大（NailScale）。 */
    public static final double S = dev.celestianail.NailScale.S;
    /** 十字交叉点在冠顶以上多高。 */
    public static final double CROSS_HEIGHT = 170.0 * S;
    /** 交叉点以上光针的长度。 */
    public static final double NEEDLE_LENGTH = 95.0 * S;
    /** 横臂半长。 */
    public static final double ARM_LENGTH = 23.0 * S;
    /** 水平长光痕半长。 */
    public static final double STREAK_LENGTH = 120.0 * S;
    /** 十字星贴片的半宽 / 半高（下尖刺长度约等于半高 × 0.95）。 */
    public static final double STAR_W = 20.0 * S, STAR_H = 27.0 * S;

    /** 0–0.5 s：被紫色封印缠住的金色光球在使用者手前出现。 */
    public static final double SUMMON_END = 0.5;
    /** 0.7–1.9 s：紫色封印散开、消失，金球变亮。 */
    public static final double SEAL_START = 0.7, SEAL_END = 1.9;
    /** 1.9–3.1 s：金球飞向天钉（先慢后快）。 */
    public static final double FLY_START = 1.9, FLY_END = 3.1;
    /** 3.1 s：没入天钉——金色爆闪、一圈金色光点；之后天钉上留一团慢慢消散的金光。 */
    public static final double ENTER = 3.1;
    /** 3.2–7.2 s：天钉表面裂纹从腰部往上下扩散（贴图分 CRACK_STAGES 级显现）；3.6–9 s 碎块剥落往下掉。 */
    public static final double CRACK_START = 3.2, CRACK_END = 7.2;
    public static final int CRACK_STAGES = 6;
    public static final double DEBRIS_START = 3.6, DEBRIS_END = 9.0;
    /** 6.8–8.8 s：光柱从冠顶往上冲到十字星的下尖刺（先快后慢）。 */
    public static final double BEAM_START = 6.8, BEAM_END = 8.8;
    /** 8.8 s：十字星绽开（先冲到 1.3 倍再回落），横臂 0.8 s 内伸出，星点依次亮起，光针往上长。 */
    public static final double BLOOM = 8.8;
    /** 9.5–11 s：光点、光球、长光痕淡入，之后一直循环闪烁。 */
    public static final double DECOR_START = 9.5, DECOR_END = 11.0;

    /** 裂纹的整体进度 0→1。 */
    public static double crackProgress(double t) {
        return smooth((t - CRACK_START) / (CRACK_END - CRACK_START));
    }

    public static double clamp01(double x) { return x < 0 ? 0 : (x > 1 ? 1 : x); }
    public static double smooth(double x) { x = clamp01(x); return x * x * (3 - 2 * x); }
    public static double easeOut(double x) { x = clamp01(x); return 1 - (1 - x) * (1 - x) * (1 - x); }
    public static double easeIn(double x) { x = clamp01(x); return x * x * x; }
}

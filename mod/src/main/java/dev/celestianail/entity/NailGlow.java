package dev.celestianail.entity;

/**
 * 蓝色晶体的发光位置，服务器（光源方块）和客户端（辉光）共用。
 * 坐标：以尖端为原点沿天钉轴线向上（格）。按导出模型的发光贴图统计（两版几乎一样）：
 * 尖端晶体 0–5.8、柱身蓝色细纹 6–21、腰部晶带 21.8–28.8、冠杯 31.8–35，完整版冠口还有一块晶体 35–36.5。
 */
public final class NailGlow {
    private NailGlow() { }

    /** 光源方块放在轴线上，每隔约 6 格一个，整根都是 15 级（和萤石一样），外壳表面约 13 级，往外 14 格衰减完。 */
    private static final double S = dev.celestianail.NailScale.S;
    /** 按原模型大小写的位置，乘上 NailScale.S。 */
    public static final double[] LIGHT_Y = {1.5 * S, 4.5 * S, 10.0 * S, 16.0 * S, 22.5 * S, 27.5 * S, 33.5 * S};
    public static final int LIGHT_LEVEL = 15;

    /**
     * 辉光贴片：y、横向 / 竖向半边长（格）、不透明度、往镜头反方向挪多少（格）、是否只有完整版有。
     * 贴片竖轴对齐天钉轴线（从正下方 / 正上方看时退化成圆）。贴片挪到天钉背后（比那一段的半径远一点），
     * 靠天钉自己的深度挡住中间，只露出轮廓外的一圈光晕：不会叠在晶体上把蓝色推成青色，也不会和弯角相交切出硬边。
     * 半径：尖端晶体 ≤2.1，柱身 2.1，腰部晶带 2.2–2.9，冠杯约 3.7，弯角伸出约 7.6。
     */
    public record Halo(double y, double sizeX, double sizeY, float alpha, double back, boolean completeOnly) { }

    public static final Halo[] HALOS = {
            new Halo(2.8 * S, 4.4 * S, 5.6 * S, 0.90f, 2.6 * S, false),     // 尖端晶体：核心
            new Halo(2.6 * S, 10.0 * S, 11.0 * S, 0.40f, 2.6 * S, false),   //           外圈
            new Halo(13.0 * S, 4.4 * S, 9.0 * S, 0.45f, 2.6 * S, false),    // 柱身细纹（沿柱身拉长）
            new Halo(25.3 * S, 6.6 * S, 7.5 * S, 1.00f, 3.4 * S, false),    // 腰部晶带
            new Halo(33.4 * S, 7.0 * S, 5.0 * S, 0.60f, 8.0 * S, false),    // 冠杯（扁；挪到弯角后面）
            new Halo(35.8 * S, 4.6 * S, 4.0 * S, 0.75f, 8.0 * S, true),     // 完整版冠口晶体
    };
}

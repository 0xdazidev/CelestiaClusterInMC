package dev.celestianail.sanct;

import dev.celestianail.entity.NailAnomaly;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 圣土化区域（会让人倒下的那一块块"圣土"，地面上立满白色光柱）。
 * <p>
 * 异象触发后不是一下子全冒出来，而是随时间慢慢蔓延：最先在天钉附近零星冒几块，之后越来越多、越来越远，
 * 约 5 个游戏日（100 分钟）后前沿蔓延到 RANGE（3000 格）。越远越稀、块越小、光柱越矮、伤害越轻（severity）；
 * 天钉正下方反而稀（不会一大团一大团挤在天钉底下）。
 * <p>
 * 布局完全由天钉的 UUID 决定（种子随机），服务器（判定）和客户端（渲染）各算各的、结果一样，不用同步也不用存档。
 * 每一块是几个圆的"融球"再加噪声扰动边缘，按方块列离散成格子（MC 式的锯齿边）；格子表要用到才算（远处的块不占内存）。
 * 每一列有自己的出现时刻，像代码出错一样闪几下再定住（见 SanctifiedZoneRenderer）。
 * <p>
 * <b>每一块会慢慢长大</b>（2026-11-14 用户看了新录屏："随着时间、影响程度会变大，大小是动态的"）：刚冒出来只是中间一小簇
 * （最终大小的 START_FRAC，几个圆心各一小团，GROW 秒内陆续闪现），之后边缘往外蔓延——前沿是被噪声扭过的不规则形状，一团一团地往外拱，
 * 先快后慢，growTime 秒（每块 25–50 分钟 = 1.25–2.5 个游戏日）长到最终大小；最终大小是 2026-11-13 版的 SIZE 倍。
 * 每一格的出现时刻由"这一格在最终大小的几分之几处"反推（grow() 的反函数），所以服务器的伤害范围和客户端看到的一起长。
 * 圣土块是立体的：从地面往上到光柱上限、往下 depth 格（24–52 格）都算在里面，地面下的洞穴里也有光柱、也会被圣土化。
 * 时间一律是"异象开始后的秒数"，快进指令（/celestianail sanctify）直接把异象开始时间往前挪。
 */
public final class SanctifiedZones {
    private SanctifiedZones() { }

    /** 最远蔓延到离天钉轴线多远（格）。 */
    public static final double RANGE = 3000.0;
    /** 前沿从 0 蔓延到 RANGE 用的时间（秒，游戏时间）：5 个游戏日。前沿半径 ∝ 时间^FRONT_POW（先快后慢）。 */
    public static final double SPREAD = 6000.0, FRONT_POW = 0.75;
    /** 面密度的衰减长度：每远 FALLOFF 格，块的密度降到 1/e。 */
    public static final double FALLOFF = 450.0;
    /** 总块数（绝大多数在 1500 格以内，越远越稀）。 */
    public static final int COUNT = 1000;
    /** 第一块冒出来的时刻（异象开始后多少秒）：十字星绽开、装饰亮起之后。 */
    public static final double START = NailAnomaly.DECOR_START;
    /** 一块里各列陆续闪现用的时间；每列闪烁多久。 */
    public static final double GROW = 2.0, GLITCH = 0.35;
    /** 刚冒出来时只有最终半径的几分之几；长到最终大小用的时间 = GROW_TIME + GROW_TIME_VAR·随机（秒）。 */
    public static final double START_FRAC = 0.32, GROW_TIME = 1500, GROW_TIME_VAR = 1500;
    /** 最终大小是 2026-11-13 版（半径 4–11 格）的几倍。 */
    public static final double SIZE = 1.8;
    /** 空间索引的格子边长。 */
    private static final int CELL = 64;

    /** 圣土前沿此刻到了多远（范围倍数 k = 设置的范围 / 3000 格，见 NailConfig.Tuning.sanct）。 */
    public static double frontRadius(double t, double k) {
        return frontRadius(t) * k;
    }

    /** 圣土前沿此刻到了多远（默认范围）。 */
    public static double frontRadius(double t) {
        if (t <= START) return 0;
        double u = Math.min(1.0, (t - START) / SPREAD);
        return RANGE * Math.pow(u, FRONT_POW);
    }

    /** 前沿到达距离 r 的时刻。 */
    public static double arrival(double r) {
        return START + SPREAD * Math.pow(Math.min(1.0, r / RANGE), 1.0 / FRONT_POW);
    }

    /** 一块圣土。格子表（mask、每列出现的延迟）第一次用到时才算。 */
    public static final class Patch {
        public final int index;
        public final double cx, cz, rb, appear, maxHeight, nailDist, severity;
        /** 往地下伸多深（格）：圣土块是立体的，地面下的洞穴里也算（越靠近天钉越深）。 */
        public final double depth;
        /** 从刚冒出来长到最终大小用多少秒。 */
        public final double growTime;
        public final long seed;
        private final double[] bx, bz, br;
        private final long noiseSeed;
        /** 包围圆半径（格），用来粗筛。 */
        public final double bound;

        private volatile boolean built;
        private int minX, minZ, w, h, cells;
        private boolean[] mask;
        private float[] delay, rel;
        private double reach;

        Patch(int index, double cx, double cz, double rb, double appear, double maxHeight, double nailDist, double severity, long seed,
              double[] bx, double[] bz, double[] br, long noiseSeed) {
            this.index = index; this.cx = cx; this.cz = cz; this.rb = rb; this.appear = appear; this.maxHeight = maxHeight;
            this.nailDist = nailDist; this.severity = severity; this.seed = seed; this.bx = bx; this.bz = bz; this.br = br;
            this.noiseSeed = noiseSeed;
            this.bound = rb * 1.6 + 2;
            this.depth = 24 + 28 * severity;
            this.growTime = GROW_TIME + GROW_TIME_VAR * hash01(seed, 3, 9);
        }

        /** 此刻的半径是最终的几分之几（START_FRAC → 1，先快后慢：1 − (1 − x)²）。 */
        public double grow(double t) {
            double x = (t - appear - GROW) / growTime;
            if (x <= 0) return START_FRAC;
            if (x >= 1) return 1;
            return START_FRAC + (1 - START_FRAC) * (1 - (1 - x) * (1 - x));
        }

        /** 长大的进度：刚冒出来 0，长足 1。 */
        public double growth(double t) {
            return (grow(t) - START_FRAC) / (1 - START_FRAC);
        }

        /** 长足了（最外圈的格子也都出现、定住了）。 */
        public boolean grown(double t) {
            return t >= appear + GROW + growTime * 1.12 + GLITCH + 0.3;
        }

        /** 长到进度 g（0–1）的时刻。 */
        public double timeAtGrowth(double g) {
            return appear + GROW + growTime * (1 - Math.sqrt(Math.max(0, 1 - Math.min(1, g))));
        }

        private synchronized void build() {
            if (built) return;
            int x0 = (int) Math.floor(cx - bound), z0 = (int) Math.floor(cz - bound);
            int ww = (int) Math.ceil(cx + bound) - x0 + 1, hh = (int) Math.ceil(cz + bound) - z0 + 1;
            boolean[] m = new boolean[ww * hh];
            float[] dl = new float[ww * hh], rl = new float[ww * hh];
            int n = 0;
            double maxD = 1e-3;
            for (int j = 0; j < hh; j++) {
                for (int k = 0; k < ww; k++) {
                    double px = x0 + k + 0.5, pz = z0 + j + 0.5;
                    double f = 0;
                    for (int b = 0; b < bx.length; b++) {
                        double dx = px - bx[b], dz = pz - bz[b];
                        f += br[b] * br[b] / Math.max(0.25, dx * dx + dz * dz);
                    }
                    // 边缘的扰动：块变大以后再加一层和块一样大的低频噪声，前沿才会有舌头和凹口（不然大块是一个圆加细锯齿）
                    double nz = 0.40 * valueNoise(noiseSeed ^ 0x2545F491L, px / (0.55 * rb), pz / (0.55 * rb))
                            + 0.38 * valueNoise(noiseSeed, px / 4.0, pz / 4.0) + 0.22 * valueNoise(noiseSeed ^ 0x5DEECE66DL, px / 1.7, pz / 1.7);
                    f *= 0.72 + 0.56 * nz;
                    if (f >= 1.0) {
                        m[j * ww + k] = true;
                        n++;
                        maxD = Math.max(maxD, Math.hypot(px - cx, pz - cz));
                        int gx = x0 + k, gz = z0 + j;
                        // 这一格在最终大小的几分之几处：融球场值 f ∝ (半径 / 距离)²，边界在 f = 1，所以长到半径比 s 时 f ≥ 1/s² 的格子在里面
                        double s = 1.0 / Math.sqrt(f);
                        rl[j * ww + k] = (float) s;
                        double a = hash01(seed, gx >> 2, gz >> 2), b = hash01(seed ^ 0x77L, gx, gz);
                        if (s <= START_FRAC) {
                            // 刚冒出来的那一小簇：GROW 秒内陆续闪现，按小块（4×4）错开，看起来是一簇一簇跳出来的
                            dl[j * ww + k] = (float) (GROW * (0.75 * a + 0.25 * b));
                        } else {
                            // 往外长：grow() 的反函数；再按一片片（约 3 格）的噪声早晚错开一点，前沿一团一团地往外拱
                            double u = (s - START_FRAC) / (1 - START_FRAC);
                            double x = 1 - Math.sqrt(Math.max(0, 1 - u));
                            double jit = 0.86 + 0.28 * valueNoise(seed ^ 0x6A09E667L, gx / 3.0, gz / 3.0);
                            dl[j * ww + k] = (float) (GROW + growTime * Math.min(1.1, x * jit) + 0.4 * b);
                        }
                    }
                }
            }
            minX = x0; minZ = z0; w = ww; h = hh; mask = m; delay = dl; rel = rl; cells = n; reach = maxD;
            built = true;
        }

        public int minX() { build(); return minX; }
        public int minZ() { build(); return minZ; }
        public int w() { build(); return w; }
        public int h() { build(); return h; }
        public int cells() { build(); return cells; }
        public boolean[] mask() { build(); return mask; }
        /** 每一列在这块出现之后多少秒闪现。 */
        public float[] delay() { build(); return delay; }
        /** 每一格在最终大小的几分之几处（0 = 圆心，1 = 最终边缘；只对 mask 里的格子有意义）。 */
        public float[] rel() { build(); return rel; }
        /** 实际最远的格子离中心多远（长足以后）。 */
        public double reach() { build(); return reach; }
        /** 这块是几个圆叠起来的（第 0 个在中心）：个数、各自的圆心和半径。 */
        public int blobs() { return bx.length; }
        public double blobX(int b) { return bx[b]; }
        public double blobZ(int b) { return bz[b]; }
        public double blobR(int b) { return br[b]; }

        public boolean contains(int x, int z) {
            build();
            int i = x - minX, j = z - minZ;
            return i >= 0 && j >= 0 && i < w && j < h && mask[j * w + i];
        }

        /** 这一列此刻已经出现了（闪现完以后才算数：伤害从定住那一刻开始）。 */
        public boolean active(int x, int z, double t) {
            if (t < appear) return false;
            build();
            int i = x - minX, j = z - minZ;
            if (i < 0 || j < 0 || i >= w || j >= h) return false;
            int k = j * w + i;
            return mask[k] && t >= appear + delay[k] + GLITCH;
        }

        /** 刚冒出来的那一小簇都闪现完、定住了（之后还会慢慢往外长，见 grown）。 */
        public boolean settled(double t) {
            return t >= appear + GROW + GLITCH + 0.05;
        }
    }

    /** 一根天钉的全部圣土块（按出现时刻排好）和空间索引。 */
    public static final class Layout {
        public final List<Patch> patches;
        private final Map<Long, int[]> grid;

        Layout(List<Patch> patches) {
            this.patches = patches;
            Map<Long, List<Integer>> g = new HashMap<>();
            for (int i = 0; i < patches.size(); i++) {
                Patch p = patches.get(i);
                int c0 = Math.floorDiv((int) Math.floor(p.cx - p.bound), CELL), c1 = Math.floorDiv((int) Math.ceil(p.cx + p.bound), CELL);
                int d0 = Math.floorDiv((int) Math.floor(p.cz - p.bound), CELL), d1 = Math.floorDiv((int) Math.ceil(p.cz + p.bound), CELL);
                for (int a = c0; a <= c1; a++) for (int b = d0; b <= d1; b++) g.computeIfAbsent(key(a, b), k -> new ArrayList<>()).add(i);
            }
            Map<Long, int[]> out = new HashMap<>();
            for (var e : g.entrySet()) out.put(e.getKey(), e.getValue().stream().mapToInt(Integer::intValue).toArray());
            this.grid = out;
        }

        private static long key(int a, int b) { return ((long) a << 32) ^ (b & 0xffffffffL); }

        /** (x, z) 这一列此刻属于哪一块已经出现的圣土；不在就 null。 */
        public Patch at(int x, int z, double t) {
            int[] list = grid.get(key(Math.floorDiv(x, CELL), Math.floorDiv(z, CELL)));
            if (list == null) return null;
            for (int i : list) {
                Patch p = patches.get(i);
                if (t >= p.appear && Math.abs(x + 0.5 - p.cx) <= p.bound && Math.abs(z + 0.5 - p.cz) <= p.bound && p.active(x, z, t)) return p;
            }
            return null;
        }

        /** 中心离 (x, z) 不超过 radius（再加上块自己的大小）的块，按出现时刻排序。 */
        public List<Patch> near(double x, double z, double radius) {
            List<Patch> out = new ArrayList<>();
            int c0 = Math.floorDiv((int) Math.floor(x - radius), CELL), c1 = Math.floorDiv((int) Math.ceil(x + radius), CELL);
            int d0 = Math.floorDiv((int) Math.floor(z - radius), CELL), d1 = Math.floorDiv((int) Math.ceil(z + radius), CELL);
            boolean[] seen = new boolean[patches.size()];
            for (int a = c0; a <= c1; a++) for (int b = d0; b <= d1; b++) {
                int[] list = grid.get(key(a, b));
                if (list == null) continue;
                for (int i : list) {
                    if (seen[i]) continue;
                    seen[i] = true;
                    Patch p = patches.get(i);
                    if (Math.hypot(p.cx - x, p.cz - z) <= radius + p.bound) out.add(p);
                }
            }
            out.sort((p, q) -> Double.compare(p.appear, q.appear));
            return out;
        }
    }

    private record Key(UUID id, long x, long z, long k) { }

    private static final Map<Key, Layout> CACHE = new ConcurrentHashMap<>();

    /** 这根天钉的圣土布局（默认范围）。 */
    public static Layout layout(UUID id, double x, double z) {
        return layout(id, x, z, 1.0);
    }

    /**
     * 这根天钉的圣土布局（缓存）。x / z 是天钉轴线的位置；k = 范围倍数（设置"圣土化范围" / 3000 格）。
     * 范围变了布局整个重算：块离天钉的距离按 k 拉伸，块数按面积 k² 跟着变（近处的密度不变），块本身的大小不变。
     */
    public static Layout layout(UUID id, double x, double z, double k) {
        Key key = new Key(id, Math.round(x * 16), Math.round(z * 16), Math.round(k * 1000));
        return CACHE.computeIfAbsent(key, kk -> new Layout(generate(id, x, z, k)));
    }

    /** 天钉没了（指令清除等）时丢掉缓存。 */
    public static void forget(UUID id) {
        CACHE.keySet().removeIf(k -> k.id().equals(id));
    }

    private static double smoothstep(double e0, double e1, double x) {
        double t = Math.max(0, Math.min(1, (x - e0) / (e1 - e0)));
        return t * t * (3 - 2 * t);
    }

    private static List<Patch> generate(UUID id, double nx, double nz, double k) {
        long seed = id.getMostSignificantBits() * 0x9E3779B97F4A7C15L ^ id.getLeastSignificantBits();
        Random rnd = new Random(seed);
        int count = (int) Math.max(120, Math.min(6000, Math.round(COUNT * k * k)));
        List<Patch> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            // 离天钉的距离：面密度 ∝ exp(−r/F) → 圆盘上 r 的分布是 r·exp(−r/F)；天钉正下方再压稀一些
            double r;
            do {
                r = -FALLOFF * k * Math.log(Math.max(1e-9, rnd.nextDouble()) * Math.max(1e-9, rnd.nextDouble()));
            } while (r > RANGE * k || rnd.nextDouble() > 0.12 + 0.88 * smoothstep(12, 60, r));
            double rn = r / k;                                           // 换算回默认范围下的距离（越远越稀、越小、越矮、越轻都按它）
            double ang = rnd.nextDouble() * Math.PI * 2;
            double cx = nx + Math.cos(ang) * r, cz = nz + Math.sin(ang) * r;
            double near = Math.exp(-rn / 500.0);                         // 1 = 紧挨天钉，越远越接近 0
            double rb = SIZE * (4.0 + 7.0 * Math.pow(rnd.nextDouble(), 0.85)) * (0.75 + 0.45 * near);
            int nb = 2 + rnd.nextInt(4);
            double[] bx = new double[nb], bz = new double[nb], br = new double[nb];
            bx[0] = cx; bz[0] = cz; br[0] = rb * (0.72 + 0.12 * rnd.nextDouble());
            for (int b = 1; b < nb; b++) {
                double a = rnd.nextDouble() * Math.PI * 2, d = rb * (0.35 + 0.45 * rnd.nextDouble());
                bx[b] = cx + Math.cos(a) * d; bz[b] = cz + Math.sin(a) * d;
                br[b] = rb * (0.42 + 0.30 * rnd.nextDouble());
            }
            // 出现时刻：前沿到达之后，再随机晚一阵（越往后越多地"补"进来，所以近处也是慢慢变密的）
            double arr = arrival(rn);
            double appear = arr + Math.pow(rnd.nextDouble(), 2.0) * (0.6 * (arr - START) + 120.0);
            double maxH = (6.0 + 15.0 * Math.exp(-rn / 600.0)) * (0.8 + 0.4 * rnd.nextDouble());
            double severity = 0.3 + 0.7 * Math.exp(-rn / 1000.0);
            out.add(new Patch(i, cx, cz, rb, appear, maxH, r, severity, rnd.nextLong(), bx, bz, br, rnd.nextLong()));
        }
        out.sort((a, b) -> Double.compare(a.appear, b.appear));
        return out;
    }

    // ---- 确定性的哈希和值噪声（服务器和客户端算出来一样） ----

    public static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static double hash01(long seed, int x, int z) {
        long h = mix(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL));
        return (h >>> 11) * 0x1.0p-53;
    }

    public static double valueNoise(long seed, double x, double z) {
        int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
        double fx = x - x0, fz = z - z0;
        fx = fx * fx * (3 - 2 * fx); fz = fz * fz * (3 - 2 * fz);
        double a = hash01(seed, x0, z0), b = hash01(seed, x0 + 1, z0), c = hash01(seed, x0, z0 + 1), d = hash01(seed, x0 + 1, z0 + 1);
        return (a * (1 - fx) + b * fx) * (1 - fz) + (c * (1 - fx) + d * fx) * fz;
    }
}

package dev.celestianail.entity;

import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * 碎片环的布局和运动（纯计算，服务器和客户端各算各的，种子来自天钉的 UUID，所以每个玩家看到的完全一样）。
 * 内圈：天钉自己的 7 块碎片（"完整版 − 破损版"），插在坑里时躺在坑底，升空后飞起来围着冠部转。
 * 外圈：升空时从地里拔出来的方块（2026-11-23 用户："坑里残留着巨大的方块……升空之前地上不应该有那些方块，
 * 应该是升空以后从地底下拿出来，类似凋灵风暴的那种效果"）。
 * <p>
 * 以前外圈是 34 团放大到 2–3.4 倍的方块（远处看得清），插在坑里时就摆在坑底。现在：
 * <ul>
 * <li>升空那一刻服务器在坑底、坑壁上挑露在外面的方块，一块或几块连着的一团（{@link #encode}），记进天钉的 palette 字段（同步、存档）；</li>
 * <li>方块都是原大小（1 格），从升空第 3.2 秒起由近到远一块块离地：先在原地抖一下松动（{@link #LOOSEN}），服务器同时把世界里的那几格挖掉；
 *     然后像被吸上去一样，越飞越快、打着旋绕天钉盘上去，翻滚着进到环上的位置，之后跟着环慢慢转；</li>
 * <li>没升空之前外圈什么都不画；坑底留下被拔走的坑洼。</li>
 * </ul>
 * 旧存档里已经升空的天钉（palette 还是"几种方块的名字"）：照旧按名字随机拼一些原大小的方块，从坑底的取样点飞起来（不挖世界）。
 */
public final class NailRing {
    public static final double FLY_SECONDS = 7.0;
    /** 天钉自己的碎片块数（assets/models/fragments → fragments.json）。 */
    public static final int NAIL_FRAGMENTS = 7;
    /** 从地里拔多少团（地表坑 / 地下空腔 / 指令刷出来、没有坑的）。 */
    public static final int DEBRIS_CRATER = 300, DEBRIS_CAVE = 110, DEBRIS_FLAT = 160;
    /** 第一团离地的时刻、全部离地要多久（秒，从升空开始算；挣脱是前 3 秒）。 */
    public static final double DEBRIS_START = 3.2, DEBRIS_SPAN = 10.5;
    /** 离地前在原地抖着松动多久。 */
    public static final double LOOSEN = 0.5;
    /** palette 字段里存的是拔出来的方块（而不是旧的"几种方块的名字"）。 */
    public static final String DEBRIS_PREFIX = "d1|";
    private static final int[][][] LEGACY_SHAPES = {
            {{0, 0, 0}},
            {{0, 0, 0}, {1, 0, 0}},
            {{0, 0, 0}, {1, 0, 0}, {0, 1, 0}},
            {{0, 0, 0}, {0, 0, 1}},
    };

    public static final class Slot {
        public final boolean nailFragment;
        public final int fragIndex;
        /** 在环里的序号（方块团从 0 数起），旧存档的地下空腔里只画偶数号的方块团。 */
        int index;
        public final BlockState[] blocks;
        /** 方块团里每格相对第一格的偏移（格）。 */
        public final int[][] offsets;
        /** 方块团的中心相对第一格的最小角（= 偏移的平均 + 0.5），转动绕它转。 */
        public final float cx, cy, cz;
        /** 从地里拔出来的（有原来的位置）；false = 旧存档按方块名字拼的。 */
        public final boolean torn;
        /** 拔出来的：第一格原来的位置，相对 (floor 天钉 x, floor 原地面, floor 天钉 z)。 */
        public final int ox, oy, oz;
        final double startDx, startDz;
        final double angle, radius, height, omega, phase;
        public final double liftAt;
        /** 方块飞上去用多久、路上多绕几圈（整数圈，飞到时正好接上环的转动）。 */
        final double fly;
        final int turns;
        final float yaw0, pitch0, roll0, spinX, spinY, spinZ;

        Slot(boolean nailFragment, int fragIndex, BlockState[] blocks, int[][] offsets, boolean torn, int ox, int oy, int oz,
             double startDx, double startDz, double angle, double radius, double height, double omega, double phase, double liftAt,
             double fly, int turns, RandomSource r) {
            this.nailFragment = nailFragment; this.fragIndex = fragIndex; this.blocks = blocks; this.offsets = offsets;
            this.torn = torn; this.ox = ox; this.oy = oy; this.oz = oz;
            this.startDx = startDx; this.startDz = startDz; this.angle = angle; this.radius = radius; this.height = height;
            this.omega = omega; this.phase = phase; this.liftAt = liftAt; this.fly = fly; this.turns = turns;
            this.yaw0 = r.nextFloat() * 360; this.pitch0 = (r.nextFloat() - 0.5f) * 60; this.roll0 = (r.nextFloat() - 0.5f) * 60;
            this.spinX = (r.nextFloat() - 0.5f) * 90; this.spinY = (r.nextFloat() - 0.5f) * 120; this.spinZ = (r.nextFloat() - 0.5f) * 90;
            r.nextFloat();   // 以前的 blockScale：照样取一次数，已经升空的旧天钉的七块碎片位置不变
            float sx = 0, sy = 0, sz = 0;
            if (offsets != null) {
                for (int[] o : offsets) { sx += o[0]; sy += o[1]; sz += o[2]; }
                sx /= offsets.length; sy /= offsets.length; sz /= offsets.length;
            }
            this.cx = sx + 0.5f; this.cy = sy + 0.5f; this.cz = sz + 0.5f;
        }

        /** 拔出来的方块团第 k 格在世界里的位置。 */
        public BlockPos blockPos(double nx, double groundY, double nz, int k) {
            return new BlockPos(Mth.floor(nx) + ox + offsets[k][0], Mth.floor(groundY) + oy + offsets[k][1], Mth.floor(nz) + oz + offsets[k][2]);
        }
    }

    /** 某一时刻的位置和朝向（度）；visible = false 时这一块现在不画（方块还没离地）。 */
    public record Pose(Vec3 pos, float yaw, float pitch, float roll, double progress, boolean visible) { }

    private static final Pose HIDDEN = new Pose(Vec3.ZERO, 0, 0, 0, 0, false);

    private NailRing() { }

    public static boolean isDebris(String palette) {
        return palette != null && palette.startsWith(DEBRIS_PREFIX);
    }

    public static List<BlockState> parsePalette(String palette) {
        List<BlockState> out = new ArrayList<>();
        for (String id : palette.split(",")) {
            ResourceLocation rl = ResourceLocation.tryParse(id.trim());
            if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) continue;
            out.add(BuiltInRegistries.BLOCK.get(rl).defaultBlockState());
        }
        if (out.isEmpty()) out.add(Blocks.STONE.defaultBlockState());
        return out;
    }

    /** 一团拔出来的方块：各格的位置（相对 floor 天钉 x / 原地面 / 天钉 z）和方块。 */
    public record Piece(List<int[]> cells, List<BlockState> states) { }

    /** 编码成 palette 字段：d1|方块1;方块2;…|团/团/…，团 = "dx,dy,dz,方块序号 dx,dy,dz,方块序号"。 */
    public static String encode(List<Piece> pieces) {
        List<BlockState> table = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        for (Piece p : pieces) {
            if (body.length() > 0) body.append('/');
            for (int k = 0; k < p.cells().size(); k++) {
                BlockState s = p.states().get(k);
                int si = table.indexOf(s);
                if (si < 0) { si = table.size(); table.add(s); }
                int[] c = p.cells().get(k);
                if (k > 0) body.append(' ');
                body.append(c[0]).append(',').append(c[1]).append(',').append(c[2]).append(',').append(si);
            }
        }
        StringBuilder sb = new StringBuilder(DEBRIS_PREFIX);
        for (int i = 0; i < table.size(); i++) {
            if (i > 0) sb.append(';');
            sb.append(BlockStateParser.serialize(table.get(i)));
        }
        return sb.append('|').append(body).toString();
    }

    public static List<Piece> decode(String palette) {
        List<Piece> out = new ArrayList<>();
        if (!isDebris(palette)) return out;
        String[] parts = palette.substring(DEBRIS_PREFIX.length()).split("\\|", -1);
        if (parts.length < 2 || parts[1].isEmpty()) return out;
        List<BlockState> table = new ArrayList<>();
        for (String s : parts[0].split(";")) {
            BlockState st = Blocks.STONE.defaultBlockState();
            try {
                st = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), s, false).blockState();
            } catch (Exception ignored) { }
            table.add(st);
        }
        for (String ps : parts[1].split("/")) {
            List<int[]> cells = new ArrayList<>();
            List<BlockState> states = new ArrayList<>();
            for (String cs : ps.trim().split(" ")) {
                String[] f = cs.split(",");
                if (f.length < 4) continue;
                try {
                    cells.add(new int[]{Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2])});
                    int si = Integer.parseInt(f[3]);
                    states.add(si >= 0 && si < table.size() ? table.get(si) : Blocks.STONE.defaultBlockState());
                } catch (NumberFormatException ignored) { }
            }
            if (!cells.isEmpty()) out.add(new Piece(cells, states));
        }
        return out;
    }

    /** 环的半径、高度随天钉放大（NailScale）；坑底的起点随坑放大。 */
    private static final double S = dev.celestianail.NailScale.S, C = dev.celestianail.NailScale.CRATER;

    /** 方块团在环上的位置、离地时刻、飞行（随机数顺序固定，服务器挖方块和客户端画用同一份）。 */
    private static Slot debrisSlot(int j, BlockState[] states, int[][] offsets, boolean torn, int ox, int oy, int oz,
                                   double startDx, double startDz, double liftAt, RandomSource r) {
        double angle = r.nextDouble() * Math.PI * 2;
        double radius = (32 + r.nextDouble() * 40) * S, height = (-20 + r.nextDouble() * 46) * S;
        double phase = r.nextDouble() * 6.28;
        double fly = 6.0 + r.nextDouble() * 2.5;
        int turns = r.nextDouble() < 0.35 ? 1 : 0;
        Slot s = new Slot(false, -1, states, offsets, torn, ox, oy, oz, startDx, startDz, angle, radius, height,
                Math.PI * 2 / 150.0, phase, liftAt, fly, turns, r);
        s.index = j;
        return s;
    }

    public static List<Slot> build(long seed, int fragCount, String palette) {
        RandomSource r = RandomSource.create(seed);
        List<Slot> slots = new ArrayList<>();
        for (int i = 0; i < fragCount; i++) {
            double a0 = r.nextDouble() * Math.PI * 2, r0 = (4 + r.nextDouble() * 7) * C;
            slots.add(new Slot(true, i, null, null, false, 0, 0, 0, Math.cos(a0) * r0, Math.sin(a0) * r0,
                    i * Math.PI * 2 / fragCount + (r.nextDouble() - 0.5) * 0.4, (10 + r.nextDouble() * 5) * S, (-4 + r.nextDouble() * 10) * S,
                    Math.PI * 2 / 70.0, r.nextDouble() * 6.28, 3.0 + i * 0.45 + r.nextDouble() * 0.3, FLY_SECONDS, 0, r));
        }
        if (isDebris(palette)) {
            List<Piece> pieces = decode(palette);
            int n = pieces.size();
            // 由近到远离地（离天钉越近越早被吸起来），带一点随机
            Integer[] order = new Integer[n];
            double[] dist = new double[n];
            for (int j = 0; j < n; j++) {
                int[] c = pieces.get(j).cells().get(0);
                dist[j] = Math.hypot(c[0], c[2]);
                order[j] = j;
            }
            java.util.Arrays.sort(order, (a, b) -> Double.compare(dist[a], dist[b]));
            int[] rank = new int[n];
            for (int k = 0; k < n; k++) rank[order[k]] = k;
            for (int j = 0; j < n; j++) {
                Piece p = pieces.get(j);
                int[] c0 = p.cells().get(0);
                int[][] offs = new int[p.cells().size()][];
                for (int k = 0; k < offs.length; k++) {
                    int[] c = p.cells().get(k);
                    offs[k] = new int[]{c[0] - c0[0], c[1] - c0[1], c[2] - c0[2]};
                }
                double lift = DEBRIS_START + DEBRIS_SPAN * rank[j] / Math.max(1, n - 1) + (r.nextDouble() - 0.5) * 0.8;
                slots.add(debrisSlot(j, p.states().toArray(new BlockState[0]), offs, true, c0[0], c0[1], c0[2], 0, 0,
                        Math.max(DEBRIS_START - 0.3, lift), r));
            }
        } else {
            List<BlockState> pal = parsePalette(palette == null ? "" : palette);
            for (int j = 0; j < DEBRIS_CRATER; j++) {
                int[][] shape = LEGACY_SHAPES[r.nextInt(LEGACY_SHAPES.length)];
                BlockState[] states = new BlockState[shape.length];
                for (int k = 0; k < shape.length; k++) states[k] = pal.get(r.nextInt(pal.size()));
                double a0 = r.nextDouble() * Math.PI * 2, r0 = (8 + r.nextDouble() * 28) * C;
                double lift = DEBRIS_START + DEBRIS_SPAN * j / (DEBRIS_CRATER - 1.0) + (r.nextDouble() - 0.5) * 0.8;
                slots.add(debrisSlot(j, states, shape, false, 0, 0, 0, Math.cos(a0) * r0, Math.sin(a0) * r0, lift, r));
            }
        }
        return slots;
    }

    /**
     * 碎片环所在的地方：有没有坑、坑多大（浅埋爆炸的坑比地表的大），是不是在地下空腔里（caveFloor = 空腔底的高度，NaN = 不是）。
     * 地下空腔里地方小：碎片躺在空腔底；外圈的方块团半径缩到 18–27 格、上下压扁，保证不碰壁。
     */
    public record Site(boolean crater, double pitRadius, double pitDepth, double caveFloor, boolean descended) {
        public static final Site NONE = new Site(false, StrikeTimeline.CRATER_RADIUS, StrikeTimeline.CRATER_DEPTH, Double.NaN, false);

        /**
         * pitRadius / pitDepth 为 NaN 时用默认的地表坑；caveY 是空腔中心（NaN = 不在地下）；
         * descended = 缓降下来的天钉（没有坑、没有方块团，七块碎片在碎裂时从冠部炸开飞上环）。
         */
        public static Site of(boolean crater, double pitRadius, double pitDepth, double caveY, boolean descended) {
            return new Site(crater && !descended, Double.isNaN(pitRadius) ? StrikeTimeline.CRATER_RADIUS : pitRadius,
                    Double.isNaN(pitDepth) ? StrikeTimeline.CRATER_DEPTH : pitDepth,
                    Double.isNaN(caveY) ? Double.NaN : caveY - StrikeTimeline.CAVE_RY, descended);
        }

        public boolean cave() { return !Double.isNaN(caveFloor); }
    }

    /** 这一块画不画：缓降下来的天钉只有自己的碎片（没有方块团）；旧存档的地下空腔里外圈方块团只留一半。 */
    public static boolean shown(Slot s, Site site) {
        if (site.descended()) return s.nailFragment;
        return !site.cave() || s.nailFragment || s.torn || (s.index & 1) == 0;
    }

    /**
     * 缓降下来的天钉：碎裂的那一刻（breakT = 0）七块碎片从冠部（尖端以上约 44 × S 格）往外炸开，
     * 先快后慢地飞到环上的位置（DescentTimeline.BURST_SECONDS），翻滚着停下来，之后和普通的碎片环一样慢慢转。
     */
    private static Pose burstPose(Slot s, double nx, double nz, double tipY, double breakT, double globalSec) {
        double a = s.angle + s.omega * globalSec;
        double center = tipY + 28 * S;
        double bob = 0.8 * S * Math.sin(globalSec * Math.PI * 2 / 6.0 + s.phase);
        Vec3 slot = new Vec3(nx + Math.cos(a) * s.radius, center + s.height + bob, nz + Math.sin(a) * s.radius);
        double delay = s.fragIndex * 0.03;
        double x = Mth.clamp((breakT - delay) / dev.celestianail.strike.DescentTimeline.BURST_SECONDS, 0, 1);
        double p = 1 - Math.pow(1 - x, 3);                                   // 炸开：一开始最快，越飞越慢
        Vec3 start = new Vec3(nx + Math.cos(a) * 2.5 * S, tipY + 44 * S, nz + Math.sin(a) * 2.5 * S);
        Vec3 pos = start.lerp(slot, p).add(0, 6 * S * Math.sin(Math.PI * p) * (1 - p), 0);
        double tumble = Math.max(0, breakT - delay) < dev.celestianail.strike.DescentTimeline.BURST_SECONDS
                ? 2.2 * (p - 0.5 * p * p) * dev.celestianail.strike.DescentTimeline.BURST_SECONDS
                : 1.1 * dev.celestianail.strike.DescentTimeline.BURST_SECONDS;
        double slow = 0.08 * globalSec * p;
        return new Pose(pos,
                (float) (s.yaw0 + s.spinY * (tumble + slow)),
                (float) (s.pitch0 + s.spinX * (tumble + slow)),
                (float) (s.roll0 + s.spinZ * (tumble + slow)), p, true);
    }

    /** 坑底 / 空腔底 / 地面上（没有坑时）离中心 (dx, dz) 处的高度（天钉碎片躺的地方、旧存档方块团的起点）。 */
    private static double floorY(double dx, double dz, double groundY, Site site, boolean shrinkInCave) {
        if (site.cave()) {
            double sdx = shrinkInCave ? dx * 0.6 : dx, sdz = shrinkInCave ? dz * 0.6 : dz;
            double kr = Math.min(0.95, Math.sqrt(sdx * sdx + sdz * sdz) / StrikeTimeline.CAVE_RX);
            return site.caveFloor() + StrikeTimeline.CAVE_RY * (1 - Math.sqrt(1 - kr * kr)) + 0.6;
        }
        double k = Math.min(1, Math.sqrt(dx * dx + dz * dz) / site.pitRadius());
        return site.crater() ? groundY - site.pitDepth() * (1 - k * k) + 0.6 : groundY - 2.5;
    }

    /**
     * @param riseT     升空开始以来的秒数（缓降下来的天钉：碎裂以来的秒数）；还没升空时传负数（天钉碎片躺在坑底，方块团不画）
     * @param globalSec 全局时间（秒），用于环的旋转和浮动，保证悬浮后连续
     * @param site      有坑时碎片躺在坑底；没有坑（指令刷出）时从地下冒出来；在地下空腔里时躺在空腔底
     */
    public static Pose pose(Slot s, double nx, double nz, double groundY, double tipY, double riseT, double globalSec, Site site) {
        if (site.descended()) return burstPose(s, nx, nz, tipY, riseT, globalSec);
        if (!s.nailFragment) return debrisPose(s, nx, nz, groundY, tipY, riseT, globalSec, site);
        double sdx = s.startDx, sdz = s.startDz;
        if (site.cave()) { sdx *= 0.6; sdz *= 0.6; }
        Vec3 start = new Vec3(nx + sdx, floorY(s.startDx, s.startDz, groundY, site, true), nz + sdz);
        double center = tipY + 28 * S;
        double a = s.angle + s.omega * globalSec;
        double bob = 0.8 * S * Math.sin(globalSec * Math.PI * 2 / 6.0 + s.phase);
        Vec3 slot = new Vec3(nx + Math.cos(a) * s.radius, center + s.height + bob, nz + Math.sin(a) * s.radius);
        double x = riseT < s.liftAt ? 0 : Mth.clamp((riseT - s.liftAt) / FLY_SECONDS, 0, 1);
        double p = x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
        Vec3 pos = start.lerp(slot, p).add(0, 10 * S * Math.sin(Math.PI * p), 0);
        double tumble = Mth.clamp(riseT - s.liftAt, 0, FLY_SECONDS);
        double slow = 0.08 * globalSec * p;
        return new Pose(pos,
                (float) (s.yaw0 + s.spinY * (tumble + slow)),
                (float) (s.pitch0 + s.spinX * (tumble + slow)),
                (float) (s.roll0 + s.spinZ * (tumble + slow)), p, true);
    }

    /** 方块团离地那一刻的位置（中心）：拔出来的就是它原来在世界里的位置。 */
    public static Vec3 debrisOrigin(Slot s, double nx, double nz, double groundY, Site site) {
        if (s.torn) return new Vec3(Mth.floor(nx) + s.ox + s.cx, Mth.floor(groundY) + s.oy + s.cy, Mth.floor(nz) + s.oz + s.cz);
        return new Vec3(nx + s.startDx, floorY(s.startDx, s.startDz, groundY, site, false) + 0.5, nz + s.startDz);
    }

    /**
     * 方块团：离地前不画（方块还在世界里）；离地时先在原地抖着松动、微微抬起（{@link #LOOSEN} 秒，朝向和世界里的方块一样，接得上），
     * 然后被"吸"上去——竖直方向先慢后快再慢，水平方向绕天钉打着旋往环上的半径挪（转过的角度到飞到时正好接上环的转动），
     * 翻滚先加快后减慢；到位以后跟着环慢慢转、上下浮动，自己慢慢翻。
     */
    private static Pose debrisPose(Slot s, double nx, double nz, double groundY, double tipY, double riseT, double globalSec, Site site) {
        double tau = riseT - s.liftAt;
        if (riseT < 0 || tau < 0) return HIDDEN;
        Vec3 o = debrisOrigin(s, nx, nz, groundY, site);
        if (tau < LOOSEN) {
            double q = tau / LOOSEN;
            double j = 0.07 * Math.sin(Math.PI * q);
            Vec3 pos = o.add(j * Math.sin(tau * 90 + s.phase), 0.3 * q * q, j * Math.sin(tau * 77 + 2 * s.phase));
            float w = (float) (4 * Math.sin(Math.PI * q) * Math.sin(tau * 60));
            return new Pose(pos, w, w * 0.7f, -w * 0.5f, 0, true);
        }
        double radius = s.radius, height = s.height;
        if (site.cave()) {
            radius = 18 + (s.radius / S - 32) / 40.0 * 9;
            height = s.height * 0.4;
        }
        double flown = tau - LOOSEN;
        double x = Mth.clamp(flown / s.fly, 0, 1);
        double ey = x < 0.5 ? 4 * x * x * x : 1 - Math.pow(-2 * x + 2, 3) / 2;
        double ea = x * x * (3 - 2 * x);
        double r0 = Math.hypot(o.x - nx, o.z - nz), th0 = Math.atan2(o.z - nz, o.x - nx);
        double gLift = globalSec - flown;                         // 开始飞的那一刻的全局时间
        double a1 = s.angle + s.omega * gLift;                    // 那一刻环上的目标角度
        double sweep = Mth.positiveModulo(a1 - th0, Math.PI * 2) + s.turns * Math.PI * 2;
        double phi = th0 + (sweep + s.omega * flown) * ea;        // x = 1 时正好 = s.angle + ω·globalSec（加整数圈）
        double rr = r0 + (radius - r0) * ea;
        double bob = 0.8 * S * Math.sin(globalSec * Math.PI * 2 / 6.0 + s.phase);
        double y0 = o.y + 0.3, y1 = tipY + 18 * S + height + bob;
        double y = y0 + (y1 - y0) * ey;
        Vec3 pos = new Vec3(nx + Math.cos(phi) * rr, y, nz + Math.sin(phi) * rr);
        double tum = s.fly * (x - Math.sin(2 * Math.PI * x) / (2 * Math.PI)) * 0.55 + 0.09 * Math.max(0, flown - s.fly);
        return new Pose(pos, (float) (s.spinY * tum), (float) (s.spinX * tum), (float) (s.spinZ * tum), x, true);
    }
}

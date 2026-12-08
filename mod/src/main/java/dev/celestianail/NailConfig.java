package dev.celestianail;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 模组的设置（2026-11-22 加，设置面板见 client/config/NailConfigScreen）。
 * <ul>
 * <li>COMMON（config/celestianail-common.toml）：玩法相关的，以服务器为准。单人游戏直接改本地的；联机时面板显示服务器同步过来的值，
 *     OP 改了发给服务器（network/ConfigSetPacket），服务器存盘后再同步给所有人。</li>
 * <li>CLIENT（config/celestianail-client.toml）：只影响自己画面的（天钉模型风格）。</li>
 * </ul>
 * 每一项都登记成一个 {@link Option}（按名字读写字符串），面板、网络包、指令都按这张表来，不用各写一遍。
 */
public final class NailConfig {
    private NailConfig() { }

    /** 打击方式：动能打击（1550 m 高空 10 秒砸下来）/ 缓降（从天上缓缓降下，地面一路爆炸，停在悬浮高度碎裂）/ 7.3新打击模式（极速动能打击，打击后不留天钉）。 */
    public enum StrikeMode { KINETIC, DESCENT, STRIKE_73 }

    /** 天钉模型：精细（原模型）/ 方块风格（体素化、16 像素一格的贴图，和 MC 的画风一致）。 */
    public enum NailStyle { DETAILED, BLOCKY }

    // ---- COMMON：玩法 ----
    public static final ForgeConfigSpec COMMON_SPEC;
    public static final ForgeConfigSpec.EnumValue<StrikeMode> STRIKE_MODE;
    public static final ForgeConfigSpec.IntValue KINETIC_POWER;
    public static final ForgeConfigSpec.IntValue DESCENT_POWER;
    public static final ForgeConfigSpec.BooleanValue MACHINE_ENABLED;
    public static final ForgeConfigSpec.IntValue MACHINE_STRICTNESS;
    public static final ForgeConfigSpec.BooleanValue LAG_CRACKDOWN;
    public static final ForgeConfigSpec.BooleanValue LAG_BAN;
    public static final ForgeConfigSpec.BooleanValue SLATE_ENABLED;
    public static final ForgeConfigSpec.BooleanValue DISASTER_ENABLED;
    public static final ForgeConfigSpec.IntValue BLIZZARD_RANGE;
    public static final ForgeConfigSpec.IntValue FOG_RANGE;
    public static final ForgeConfigSpec.IntValue DESERT_RANGE;
    public static final ForgeConfigSpec.IntValue TORNADO_DIAMETER;
    public static final ForgeConfigSpec.IntValue TORNADO_HEIGHT;
    public static final ForgeConfigSpec.IntValue SANCT_RANGE;

    // ---- CLIENT：画面 ----
    public static final ForgeConfigSpec CLIENT_SPEC;
    public static final ForgeConfigSpec.EnumValue<NailStyle> NAIL_STYLE;
    public static final ForgeConfigSpec.BooleanValue PLAY_ANIMATION;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("strike");
        STRIKE_MODE = b.comment("打击方式 / Strike mode: KINETIC = 动能打击（高空砸下）, DESCENT = 缓降（缓缓降下、地面爆炸、停在悬浮高度碎裂）, STRIKE_73 = 7.3新打击模式（极速动能打击，不留天钉）")
                .defineEnum("mode", StrikeMode.KINETIC);
        KINETIC_POWER = b.comment("动能打击的威力（撞击能量的百分比，100 = 约 91 吨 TNT）。坑的大小、冲击波 / 击杀 / 剥树叶 / 起火的范围、震屏都按物理比例跟着变。",
                        "Kinetic strike power in percent of the impact energy; crater, blast radii, fires and shake all scale physically")
                .defineInRange("kineticPower", 100, 10, 1000);
        DESCENT_POWER = b.comment("缓降打击的威力（百分比）：地面爆炸的范围、每一次爆炸的威力和密度、停稳时的大爆炸都跟着变。",
                        "Descent strike power in percent: blast front radius, explosion power and density, the final blast")
                .defineInRange("descentPower", 100, 10, 1000);
        b.pop();
        b.push("machine");
        MACHINE_ENABLED = b.comment("大型生电机器会招来天钉 / Big redstone machines attract the nail")
                .define("enabled", true);
        MACHINE_STRICTNESS = b.comment("判定严格度（百分比）：100 = 校准过的标准；越大越严（更小的机器也会被注意到、涨得更快），越小越宽松。",
                        "Machine judgement strictness in percent: 100 = calibrated default, higher = stricter, lower = looser")
                .defineInRange("strictness", 100, 25, 400);
        LAG_CRACKDOWN = b.comment("严打崩服 / 卡服机器：单独识别空转的红石循环、灯光闪烁、实体堆积、刷实体、成书封区块这类专门拖垮服务器的机器，",
                        "比普通机器涨得快得多、预警短、放机器的人不在线也照样降临，打击后清掉周围堆积的实体。",
                        "Crack down on lag / crash machines (2b2t-style): detected separately and punished much harder")
                .define("lagCrackdown", true);
        LAG_BAN = b.comment("严打崩服时封禁放机器的人：打击之后，给崩服机器放过零件的玩家被封禁（理由：因试图破坏世界的运行规则，被永久从地脉中抹除）。",
                        "管理员和单人游戏的房主不会被封禁；不知道是谁放的（实体堆之类）就不封。解封用 /pardon。",
                        "Ban the builders of a lag machine after it is struck (operators and the singleplayer host are never banned; /pardon to undo)")
                .define("lagBan", true);
        b.pop();
        b.push("summon");
        SLATE_ENABLED = b.comment("读《日月前事》石板、在聊天里念它有小概率招来天钉 / The Sun-Moon slate can summon the nail")
                .define("slate", true);
        b.pop();
        b.push("disaster");
        DISASTER_ENABLED = b.comment("天钉落地一个游戏日后周围出现灾变（龙卷风 / 暴风雪 / 大雾）/ Disasters around landed nails")
                .define("enabled", true);
        BLIZZARD_RANGE = b.comment("暴风雪的范围（格）：天气长足后的半径，积雪的范围按比例跟着变。/ Blizzard radius in blocks (snow cover scales with it)")
                .defineInRange("blizzardRange", 380, 100, 1500);
        FOG_RANGE = b.comment("大雾（时空错乱）的范围（格）：雾长足后的半径，鬼打墙的边界、时间碎片的分布跟着变。/ Fog (rift) radius in blocks")
                .defineInRange("fogRange", 380, 100, 1500);
        DESERT_RANGE = b.comment("沙漠化的范围（格）：地面变成沙漠的最远距离，沙尘暴的范围按比例跟着变。/ Desertification range in blocks (the sandstorm scales with it)")
                .defineInRange("desertRange", 300, 100, 1500);
        TORNADO_DIAMETER = b.comment("龙卷风的直径（格，地面处风墙的直径）。往上变粗、顶上张开的比例不变，风力范围、云盘跟着变。/ Tornado diameter at the ground in blocks")
                .defineInRange("tornadoDiameter", 110, 40, 300);
        TORNADO_HEIGHT = b.comment("龙卷风的高度（格，从地面到云底）。/ Tornado height from the ground to the cloud base in blocks")
                .defineInRange("tornadoHeight", 400, 150, 700);
        b.pop();
        b.push("sanct");
        SANCT_RANGE = b.comment("圣土化的范围（格）：圣土块和环境变化（枯萎 → 干旱 → 沙漠 → 白色荒漠）最远蔓延到多远；蔓延用的时间不变，近处的密度不变。",
                        "Sanctification range in blocks (patches and environment change); spreading time and density near the nail stay the same")
                .defineInRange("range", 3000, 300, 9000);
        b.pop();
        COMMON_SPEC = b.build();

        ForgeConfigSpec.Builder c = new ForgeConfigSpec.Builder();
        c.push("render");
        NAIL_STYLE = c.comment("天钉模型 / Nail model: DETAILED = 精细（原模型）, BLOCKY = 方块风格（和我的世界的画风一致）")
                .defineEnum("nailStyle", NailStyle.DETAILED);
        c.pop();
        c.push("strike");
        PLAY_ANIMATION = c.comment("播放打击动画 / Play strike animation: 在7.3新打击模式的100%必死范围内，以实时多机位运镜观看整个打击过程")
                .define("playAnimation", true);
        c.pop();
        CLIENT_SPEC = c.build();
    }

    // ---- 读值（配置还没加载时用默认值，免得早期调用抛异常）----

    public static StrikeMode strikeMode() { return get(STRIKE_MODE, StrikeMode.KINETIC); }
    public static boolean machineEnabled() { return get(MACHINE_ENABLED, true); }
    /** 判定严格度的倍数（1.0 = 标准）。 */
    public static double machineStrictness() { return get(MACHINE_STRICTNESS, 100) / 100.0; }
    public static boolean lagCrackdown() { return get(LAG_CRACKDOWN, true); }
    public static boolean lagBan() { return get(LAG_BAN, true); }
    public static boolean slateEnabled() { return get(SLATE_ENABLED, true); }
    public static boolean disasterEnabled() { return get(DISASTER_ENABLED, true); }
    public static NailStyle nailStyle() { return get(NAIL_STYLE, NailStyle.DETAILED); }
    public static boolean playAnimation() { return get(PLAY_ANIMATION, true); }

    /** 服务器这边的威力和范围设置（服务器上的判定、伤害、地形改造用；客户端画面用 ClientConfigView.tuning()，那是服务器同步过来的值）。 */
    public static Tuning tuning() {
        return new Tuning(get(KINETIC_POWER, 100), get(DESCENT_POWER, 100), get(SANCT_RANGE, 3000), get(BLIZZARD_RANGE, 380),
                get(FOG_RANGE, 380), get(DESERT_RANGE, 300), get(TORNADO_DIAMETER, 110), get(TORNADO_HEIGHT, 400));
    }

    /**
     * 威力和范围的设置（原样的整数：百分比或格数），换算成各处用的倍数。
     * 服务器和客户端各算各的东西（灾变的天气范围、地面改造、圣土块的布局……）一定要用同一份值，所以这里只放数，不读配置：
     * 服务器用 NailConfig.tuning()，客户端用 ClientConfigView.tuning()（单人游戏两边一样，联机时客户端用服务器同步过来的）。
     */
    public record Tuning(int kineticPower, int descentPower, int sanctRange, int blizzardRange, int fogRange, int desertRange,
                         int tornadoDiameter, int tornadoHeight) {
        public static final Tuning DEFAULT = new Tuning(100, 100, 3000, 380, 380, 300, 110, 400);

        /** 动能打击的能量倍数。 */
        public double kinetic() { return kineticPower / 100.0; }
        /** 缓降打击的能量倍数。 */
        public double descent() { return descentPower / 100.0; }
        /** 圣土化范围的倍数（3000 格 = 1）。 */
        public double sanct() { return sanctRange / 3000.0; }
        /** 灾变天气半径的倍数（按种类：龙卷风的沙尘暴跟沙漠化走）。 */
        public double weather(int type) {
            return switch (type) {
                case 0 -> desertRange / 300.0;
                case 1 -> blizzardRange / 380.0;
                case 2 -> fogRange / 380.0;
                default -> 1.0;
            };
        }
        /** 灾变地面改造（沙漠化 / 积雪）范围的倍数。 */
        public double terrain(int type) {
            return switch (type) {
                case 0 -> desertRange / 300.0;
                case 1 -> blizzardRange / 380.0;
                default -> 1.0;
            };
        }
        /** 龙卷风粗细 / 高度的倍数。 */
        public double tornadoWidth() { return tornadoDiameter / 110.0; }
        public double tornadoTall() { return tornadoHeight / 400.0; }
    }

    private static <T> T get(ForgeConfigSpec.ConfigValue<T> v, T fallback) {
        try {
            return v.get();
        } catch (IllegalStateException notLoaded) {
            return fallback;
        }
    }

    // ---- 选项表 ----

    public enum Kind { BOOL, INT, ENUM }

    /** 整数项的单位（面板上显示成 "120%" 还是 "380 格"）。 */
    public enum Unit { PERCENT, BLOCKS }

    /** 一个设置项：按名字（"strike.mode"）读写字符串。server = 以服务器为准（COMMON），否则只影响本机（CLIENT）。 */
    public static final class Option {
        public final String key;
        public final Kind kind;
        public final boolean server;
        public final int min, max;
        /** 整数项：单位、滑条一档多少。 */
        public Unit unit = Unit.PERCENT;
        public int step = 5;
        public final Enum<?>[] values;
        final ForgeConfigSpec.ConfigValue<?> value;
        final Object def;

        private Option(String key, Kind kind, boolean server, ForgeConfigSpec.ConfigValue<?> value, Object def, int min, int max, Enum<?>[] values) {
            this.key = key; this.kind = kind; this.server = server; this.value = value; this.def = def; this.min = min; this.max = max; this.values = values;
        }

        /** 翻译键：config.celestianail.<key>，说明是 .tooltip，枚举值是 .<值的小写>。 */
        public String langKey() { return "config.celestianail." + key; }

        public String get() {
            Object o;
            try { o = value.get(); } catch (IllegalStateException e) { o = def; }
            return o instanceof Enum<?> en ? en.name() : String.valueOf(o);
        }

        public String defaultValue() {
            return def instanceof Enum<?> en ? en.name() : String.valueOf(def);
        }

        /** 检查并写入（存盘）。值不合法返回 false，什么都不改。 */
        @SuppressWarnings({"unchecked", "rawtypes"})
        public boolean set(String s) {
            try {
                switch (kind) {
                    case BOOL -> {
                        if (!s.equalsIgnoreCase("true") && !s.equalsIgnoreCase("false")) return false;
                        ((ForgeConfigSpec.BooleanValue) value).set(Boolean.parseBoolean(s));
                    }
                    case INT -> {
                        int i = Integer.parseInt(s.trim());
                        if (i < min || i > max) return false;
                        ((ForgeConfigSpec.IntValue) value).set(i);
                    }
                    case ENUM -> {
                        Enum<?> hit = null;
                        for (Enum<?> e : values) if (e.name().equalsIgnoreCase(s.trim())) hit = e;
                        if (hit == null) return false;
                        ((ForgeConfigSpec.EnumValue) value).set(hit);
                    }
                }
                value.save();
                return true;
            } catch (RuntimeException e) {
                CelestiaNailMod.LOG.warn("Config {} = {} rejected: {}", key, s, e.toString());
                return false;
            }
        }
    }

    public static final List<Option> OPTIONS = new ArrayList<>();

    private static Option add(Option o) { OPTIONS.add(o); return o; }

    private static Option intOpt(String key, ForgeConfigSpec.IntValue v, int def, int min, int max, Unit unit, int step) {
        Option o = add(new Option(key, Kind.INT, true, v, def, min, max, null));
        o.unit = unit;
        o.step = step;
        return o;
    }

    static {
        add(new Option("render.nailStyle", Kind.ENUM, false, NAIL_STYLE, NailStyle.DETAILED, 0, 0, NailStyle.values()));
        add(new Option("strike.mode", Kind.ENUM, true, STRIKE_MODE, StrikeMode.KINETIC, 0, 0, StrikeMode.values()));
        add(new Option("strike.playAnimation", Kind.BOOL, false, PLAY_ANIMATION, true, 0, 0, null));
        intOpt("strike.kineticPower", KINETIC_POWER, 100, 10, 1000, Unit.PERCENT, 5);
        intOpt("strike.descentPower", DESCENT_POWER, 100, 10, 1000, Unit.PERCENT, 5);
        add(new Option("machine.enabled", Kind.BOOL, true, MACHINE_ENABLED, true, 0, 0, null));
        intOpt("machine.strictness", MACHINE_STRICTNESS, 100, 25, 400, Unit.PERCENT, 5);
        add(new Option("machine.lagCrackdown", Kind.BOOL, true, LAG_CRACKDOWN, true, 0, 0, null));
        add(new Option("machine.lagBan", Kind.BOOL, true, LAG_BAN, true, 0, 0, null));
        add(new Option("summon.slate", Kind.BOOL, true, SLATE_ENABLED, true, 0, 0, null));
        add(new Option("disaster.enabled", Kind.BOOL, true, DISASTER_ENABLED, true, 0, 0, null));
        intOpt("disaster.blizzardRange", BLIZZARD_RANGE, 380, 100, 1500, Unit.BLOCKS, 10);
        intOpt("disaster.fogRange", FOG_RANGE, 380, 100, 1500, Unit.BLOCKS, 10);
        intOpt("disaster.desertRange", DESERT_RANGE, 300, 100, 1500, Unit.BLOCKS, 10);
        intOpt("disaster.tornadoDiameter", TORNADO_DIAMETER, 110, 40, 300, Unit.BLOCKS, 5);
        intOpt("disaster.tornadoHeight", TORNADO_HEIGHT, 400, 150, 700, Unit.BLOCKS, 10);
        intOpt("sanct.range", SANCT_RANGE, 3000, 300, 9000, Unit.BLOCKS, 100);
    }

    public static Option option(String key) {
        for (Option o : OPTIONS) if (o.key.equals(key)) return o;
        return null;
    }

    public static String lower(Enum<?> e) {
        return e.name().toLowerCase(Locale.ROOT);
    }
}

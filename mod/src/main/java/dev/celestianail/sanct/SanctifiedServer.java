package dev.celestianail.sanct;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.MobSpawnEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * 服务器端的圣土化判定（每 5 tick 一遍，遍历出现了异象的天钉附近的生物）：
 * <ul>
 *   <li><b>在圣土块里</b>（所在方块列属于已经出现的圣土块，脚在那一列地面以下 depth 格（24–52 格，洞穴里也算）到光柱上限之间）：附加「圣土化」，
 *       在里面连续待 0–3 / 3–7 / 7–12 / 12 秒以上分别是 0–3 级，每秒扣 1–4 点血（再乘这块的 severity：越远的块越轻），不能回血；</li>
 *   <li><b>在沙漠化以上的地方</b>（SanctifiedWorld 的程度 ≥ 2.8，天钉附近圣土化很久以后才有；只看水平位置，地下也算）：即使不在圣土块里也挂上轻度的圣土化，
 *       缓慢扣血（每 6 秒 1 点，白色荒漠里每 3 秒 1 点）、减速，白色荒漠里再加虚弱；可以回血。</li>
 * </ul>
 * 离开后状态还留 2.5 秒；再进圣土块从 0 级重新算。创造 / 旁观模式的玩家不受影响（和天钉打击一样）。
 * 另外：荒漠化越严重，自然生成的生物越少（程度 3 以上完全不生成）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class SanctifiedServer {
    private SanctifiedServer() { }

    private static final String EXPOSURE = "celestianail_sanct", ZONE = "celestianail_sanct_zone";
    private static final int PERIOD = 5;
    /** 离开后状态还留多久（tick）。 */
    public static final int LINGER = 50;

    /** 一根出现了异象的天钉此刻的圣土化参数。 */
    public record Nail(UUID id, double x, double z, double t, long seed, SanctifiedZones.Layout layout, double patchFront, double envFront,
                       double groundY, boolean crater, double k) {
        /** 环境的受害程度（距离按范围倍数 k 换算）。 */
        public double stage(int x, int z, double d) {
            return SanctifiedWorld.stage(seed, x, z, d / k, t);
        }
    }

    public static List<Nail> nails(ServerLevel level) {
        List<Nail> out = new ArrayList<>();
        long now = level.getGameTime();
        double k = dev.celestianail.NailConfig.tuning().sanct();
        for (NailRegistry.Entry e : NailRegistry.entries(level)) {
            if (!e.hasAnomaly()) continue;
            double t = (now - e.anomalyStart()) / 20.0;
            if (t < SanctifiedZones.START) continue;
            out.add(new Nail(e.id(), e.x(), e.z(), t, SanctifiedWorld.seed(e.id()), SanctifiedZones.layout(e.id(), e.x(), e.z(), k),
                    SanctifiedZones.frontRadius(t, k), SanctifiedWorld.frontRadius(t, k), e.groundY(), e.crater(), k));
        }
        return out;
    }

    /** (x, z) 这一列的荒漠化程度（几根天钉取最重的）。 */
    public static double stageAt(List<Nail> nails, int x, int z) {
        double v = 0;
        for (Nail n : nails) {
            double d = Math.hypot(x + 0.5 - n.x(), z + 0.5 - n.z());
            if (d > n.envFront()) continue;
            v = Math.max(v, n.stage(x, z, d));
        }
        return v;
    }

    /**
     * 每个维度的天钉快照（服务器线程每 5 tick 更新一次）。刷怪判定可能在世界生成线程里跑（区块生成时放的动物），
     * 那里不能碰登记表和主世界的随机数，只读这份快照。
     */
    private static final Map<ResourceKey<Level>, List<Nail>> SNAPSHOT = new ConcurrentHashMap<>();

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        if (now % PERIOD != 0) return;
        List<Nail> nails = nails(level);
        SNAPSHOT.put(level.dimension(), List.copyOf(nails));
        if (nails.isEmpty()) return;
        MobEffect effect = CelestiaNailMod.SANCTIFIED.get();
        boolean second = now % 20 == 0;
        for (Entity ent : level.getAllEntities()) {
            if (!(ent instanceof LivingEntity le) || !le.isAlive()) continue;
            if (le instanceof Player p && (p.isCreative() || p.isSpectator())) continue;
            int bx = le.getBlockX(), bz = le.getBlockZ();
            SanctifiedZones.Patch patch = null;
            double stage = 0;
            for (Nail n : nails) {
                double d = Math.hypot(le.getX() - n.x(), le.getZ() - n.z());
                if (d > SanctifiedZones.RANGE * n.k() + 40) continue;
                if (patch == null && d <= n.patchFront() + 40) {
                    SanctifiedZones.Patch p = n.layout().at(bx, bz, n.t());
                    if (p != null) {
                        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                        if (le.getY() >= ground - p.depth && le.getY() <= ground + p.maxHeight) patch = p;   // 立体：地下的洞穴里也算
                    }
                }
                if (d <= n.envFront()) stage = Math.max(stage, n.stage(bx, bz, d));
            }
            if (patch != null) inPatch(le, effect, patch, second);
            else if (stage >= SanctifiedWorld.AURA_STAGE) inWasteland(le, effect, stage, now);
        }
    }

    private static void inPatch(LivingEntity le, MobEffect effect, SanctifiedZones.Patch patch, boolean second) {
        CompoundTag data = le.getPersistentData();
        boolean continuing = le.hasEffect(effect) && data.getByte(ZONE) == 1;
        int exposure = continuing ? Math.min(20 * 60, data.getInt(EXPOSURE) + PERIOD) : PERIOD;
        data.putInt(EXPOSURE, exposure);
        data.putByte(ZONE, (byte) 1);
        int amp = exposure < 60 ? 0 : exposure < 140 ? 1 : exposure < 240 ? 2 : 3;
        // 玩家身上不冒状态粒子：第一人称时原版的旋涡粒子就贴在镜头前；动物身上照常冒白色旋涡
        le.addEffect(new MobEffectInstance(effect, LINGER, amp, false, !(le instanceof Player), true));
        if (second) le.hurt(SanctifiedEffect.source(le), (float) Math.max(0.5, (1 + amp) * patch.severity));
    }

    private static void inWasteland(LivingEntity le, MobEffect effect, double stage, long now) {
        le.getPersistentData().putByte(ZONE, (byte) 2);
        boolean white = stage >= 3.6;
        le.addEffect(new MobEffectInstance(effect, LINGER, 0, false, !(le instanceof Player), true));
        le.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, LINGER, white ? 1 : 0, true, false, true));
        if (white) le.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, LINGER, 0, true, false, true));
        if (now % (white ? 60 : 120) == 0) le.hurt(SanctifiedEffect.source(le), 1.0f);
    }

    /** 因圣土化倒下的生物碎成一堆白色小方块（像被删除），再冒几点白光。 */
    @SubscribeEvent
    public static void onDeath(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
        LivingEntity e = event.getEntity();
        if (!(e.level() instanceof ServerLevel level) || !event.getSource().is(SanctifiedEffect.DAMAGE)) return;
        double w = e.getBbWidth(), h = e.getBbHeight();
        int n = (int) (30 + 40 * w * h);
        level.sendParticles(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK,
                CelestiaNailMod.SANCTIFIED_STONE.get().defaultBlockState()), e.getX(), e.getY() + h / 2, e.getZ(), n, w / 2, h / 2, w / 2, 0.15);
        level.sendParticles(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK,
                CelestiaNailMod.SANCTIFIED_SAND.get().defaultBlockState()), e.getX(), e.getY() + h / 2, e.getZ(), n / 2, w / 2, h / 2, w / 2, 0.15);
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD, e.getX(), e.getY() + h / 2, e.getZ(), 10, w / 2, h / 2, w / 2, 0.04);
    }

    /** 站在圣土块上（不是轻度的荒漠）的时候不能回血：不然饱食度满时自然回血几乎抵掉前几秒的伤害。 */
    @SubscribeEvent
    public static void onHeal(LivingHealEvent event) {
        LivingEntity e = event.getEntity();
        if (e.hasEffect(CelestiaNailMod.SANCTIFIED.get()) && e.getPersistentData().getByte(ZONE) == 1) event.setCanceled(true);
    }

    /** 荒漠化的地方少刷怪 / 动物：程度 0 → 3 线性地越来越少，3 以上完全不生成。 */
    @SubscribeEvent
    public static void onFinalizeSpawn(MobSpawnEvent.FinalizeSpawn event) {
        MobSpawnType type = event.getSpawnType();
        if (type != MobSpawnType.NATURAL && type != MobSpawnType.CHUNK_GENERATION && type != MobSpawnType.PATROL) return;
        List<Nail> nails = SNAPSHOT.get(event.getLevel().getLevel().dimension());
        if (nails == null || nails.isEmpty()) return;
        double v = stageAt(nails, (int) Math.floor(event.getX()), (int) Math.floor(event.getZ()));
        if (v <= 0.02) return;
        // 用事件自己的世界取随机数（区块生成时是生成区域自己的，不是主世界的）
        if (event.getLevel().getRandom().nextDouble() < Math.min(1.0, v / 3.0)) event.setSpawnCancelled(true);
    }
}

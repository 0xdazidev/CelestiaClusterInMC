package dev.celestianail.disaster;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.network.RiftSlipPacket;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务器端的灾变结算：
 * <ul>
 *   <li><b>龙卷风</b>（固定以天钉为中心，不移动）：风墙附近的东西被卷着转、往上托、再甩出去（掉落物、动物、怪物每 tick 加速度；
 *       玩家的横向风力在客户端自己算，这里只给一个短的「飘浮」把人托起来——最多托到离漏斗底 15 格，再高就被甩出去），风墙里的碎屑每半秒打 2 点血。
 *       风眼里（天钉周围）是平静的；头顶有遮挡（地下、屋里）不受影响。
 *       <br>对环境：只有风墙扫过的那一圈地面会被破坏，而且只动"风吹得动"的东西——树叶被撕掉，树干、木板、玻璃、羊毛这类轻的方块被掀起来、
 *       卷上天再甩到别处落下（方块还在，只是换了地方）；凸出地面的松土、沙子被削平；石头、砖这些吹不动。不会无限往下挖。
 *       <br>火龙卷：要一场<b>大火</b>才点得着（现实里火旋风要大面积的山火供热，点一小堆火、一个营火只会被风吹灭）——
 *       风墙附近的明火（火方块、点着的营火；岩浆不算）加起来够多（大约一片林子烧起来）才有概率把整根龙卷风点着，火越大越快；
 *       烧着以后往周围甩火星、点着能烧的东西，风墙里的生物会着火；周围的火小下去了再烧 15 秒就熄；</li>
 *   <li><b>暴风雪</b>：露天、身边没有火把之类的热源、也没穿皮革的玩家会慢慢冻僵（原版的冻伤：屏幕结霜、发抖、每 2 秒 1 点血），
 *       雪越大冻得越快（最强时大约 40 秒冻透），躲进屋里或者洞里就会缓过来；</li>
 *   <li><b>时空错乱</b>（见 Rift）：服务器只管鬼打墙——背对天钉走出浓雾的边界会从对面走回来，面朝天钉倒退着走才出得去
 *       （第一次被绕回来时提示）。相对传送，朝向和速度不变，所以脚下不会顿一下；正在飞的（创造 / 鞘翅）、骑着东西的和旁观者不受影响。
 *       时间碎片只改客户端的画面，不在这里。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class DisasterServer {
    private DisasterServer() { }

    public static final ResourceKey<DamageType> TORNADO_DAMAGE = ResourceKey.create(Registries.DAMAGE_TYPE, CelestiaNailMod.id("tornado"));

    /** 每个维度此刻的灾变（服务器线程每 tick 更新；地表改造、圣土化的"别融雪"判定都读它）。 */
    private static final Map<ResourceKey<Level>, List<Disaster.Zone>> SNAPSHOT = new ConcurrentHashMap<>();

    public static List<Disaster.Zone> zones(ServerLevel level) {
        if (!dev.celestianail.NailConfig.disasterEnabled()) return List.of();      // 设置里关掉了灾变（已经开始的也停下）
        return Disaster.zones(NailRegistry.entries(level), level.getGameTime(), dev.celestianail.NailConfig.tuning());
    }

    /** 最近一次 tick 算好的灾变（任何线程都能读）。 */
    public static List<Disaster.Zone> snapshot(ResourceKey<Level> dim) {
        return SNAPSHOT.getOrDefault(dim, List.of());
    }

    /**
     * 这根天钉带来哪一种灾变：三种随机，按落点的群系稍微偏一点（冰天雪地里更容易是暴风雪，干热的地方更容易是龙卷风和沙尘暴），
     * 但哪种群系都可能出现任何一种。
     */
    public static int pickType(Level level, BlockPos pos, RandomSource random) {
        double[] w = {1, 1, 1};
        try {
            Holder<Biome> biome = level.getBiome(pos);
            if (biome.value().coldEnoughToSnow(pos)) w[Disaster.BLIZZARD] = 2;
            else if (biome.is(BiomeTags.HAS_DESERT_PYRAMID) || biome.is(BiomeTags.IS_BADLANDS) || biome.is(BiomeTags.IS_SAVANNA)) w[Disaster.TORNADO] = 2;
        } catch (RuntimeException ignored) { }
        double r = random.nextDouble() * (w[0] + w[1] + w[2]);
        return r < w[0] ? Disaster.TORNADO : r < w[0] + w[1] ? Disaster.BLIZZARD : Disaster.RIFT;
    }

    // ---- 每个玩家的临时状态（不存档） ----

    private static final class Track {
        ResourceKey<Level> dim;
        double lastDist = Double.NaN;
        UUID lastZone;
        int wraps;
        long lastWrap = Long.MIN_VALUE / 2, lastWarn = Long.MIN_VALUE / 2;
        int warnedType = -2;
        double freeze;
    }

    private static final Map<UUID, Track> TRACKS = new HashMap<>();

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        TRACKS.remove(event.getEntity().getUUID());
    }

    private static boolean exposed(Level level, Entity e) {
        BlockPos p = BlockPos.containing(e.getX(), e.getEyeY(), e.getZ());
        return level.getBrightness(LightLayer.SKY, p) >= 10;
    }

    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel level)) return;
        List<Disaster.Zone> zones = zones(level);
        if (zones.isEmpty()) {
            if (SNAPSHOT.remove(level.dimension()) != null) DisasterTerrain.forget(level);
            return;
        }
        SNAPSHOT.put(level.dimension(), List.copyOf(zones));
        long now = level.getGameTime();
        for (Disaster.Zone z : zones) {
            if (z.type() != Disaster.TORNADO || z.intensity() < 0.25) continue;
            boolean near = false;
            for (ServerPlayer p : level.players()) if (Math.hypot(p.getX() - z.x(), p.getZ() - z.z()) < 450) { near = true; break; }
            if (!near) continue;
            tornadoEntities(level, z, now);
            tornadoEnvironment(level, z, now);
        }
        if (now % 200 == 0) STORMS.keySet().removeIf(id -> zones.stream().noneMatch(z -> z.id().equals(id)));
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator() || !p.isAlive()) continue;
            Track tr = TRACKS.computeIfAbsent(p.getUUID(), k -> new Track());
            if (tr.dim != level.dimension()) { tr.dim = level.dimension(); tr.lastDist = Double.NaN; }
            Disaster.Zone z = Disaster.strongest(zones, p.getX(), p.getZ());
            if (z == null) { tr.lastDist = Double.NaN; tr.lastZone = null; continue; }
            double s = z.strength(p.getX(), p.getZ());
            warn(p, tr, z, s, now);
            switch (z.type()) {
                case Disaster.TORNADO -> tornadoPlayer(level, p, z, now);
                case Disaster.BLIZZARD -> blizzardPlayer(level, p, tr, s, now);
                case Disaster.RIFT -> riftPlayer(level, p, tr, z, now);
                default -> { }
            }
        }
    }

    /** 走进灾变范围时在快捷栏上方提示一次（同一种灾变 5 分钟内不重复）。 */
    private static void warn(ServerPlayer p, Track tr, Disaster.Zone z, double s, long now) {
        if (s < 0.3) return;
        if (tr.warnedType == z.type() && now - tr.lastWarn < 6000) { tr.lastWarn = now; return; }
        tr.warnedType = z.type();
        tr.lastWarn = now;
        p.displayClientMessage(Component.translatable("hud.celestianail.disaster_" + Disaster.name(z.type())), true);
    }

    // ---- 龙卷风 ----

    /** 一根龙卷风的临时状态：扫火的进度、这一遍看到了多少火、天上有多少被卷起来的方块。 */
    private static final class Storm {
        int sweep;
        double fire;
        int flying;
        long lastFireLog = Long.MIN_VALUE / 2;
    }

    private static final Map<UUID, Storm> STORMS = new HashMap<>();
    /** 找火的范围（格）和每 tick 扫多少列（约 36 tick 扫完一遍）。 */
    private static final int FIRE_RANGE = 120, FIRE_COLUMNS = 1600;
    /**
     * 火龙卷要多大的火：每扫一遍把火加起来（风墙附近的一处火算 1，越远越轻，最远的算 0.15）。
     * 到 FIRE_IGNITE（大约一片林子烧起来：几十处火）才有可能点着，火越大越快；点着以后低于 FIRE_KEEP 就不再续烧，15 秒后熄。
     * 一小堆火、一个营火、几棵草烧起来都远远不够（用户 2026-11-15："一点小火不会让整个龙卷风变成火龙卷"）。
     */
    static final double FIRE_IGNITE = 60, FIRE_KEEP = 25;
    /** 天上最多同时有多少被卷起来的方块。 */
    private static final int MAX_FLYING = 72;

    private static void tornadoEntities(ServerLevel level, Disaster.Zone z, long now) {
        double I = z.intensity();
        Storm st = STORMS.computeIfAbsent(z.id(), k -> new Storm());
        int flying = 0;
        boolean burning = z.burning();
        double base = Tornado.baseY(z), H = Tornado.height(z);
        double R = Tornado.radius(z, 0.55) * 3.2;
        AABB box = new AABB(z.x() - R, base - 6, z.z() - R, z.x() + R, base + H * 0.85, z.z() + R);
        for (Entity e : level.getEntities((Entity) null, box, e -> !(e instanceof CelestiaNailEntity) && !(e instanceof Player) && !e.noPhysics && !e.isPassenger())) {
            if (!(e instanceof LivingEntity) && !(e instanceof ItemEntity) && !(e instanceof net.minecraft.world.entity.item.FallingBlockEntity)
                    && !(e instanceof net.minecraft.world.entity.projectile.Projectile) && !(e instanceof net.minecraft.world.entity.vehicle.Boat)
                    && !(e instanceof net.minecraft.world.entity.ExperienceOrb)) continue;
            if (e instanceof net.minecraft.world.entity.item.FallingBlockEntity) flying++;
            if (!exposed(level, e)) continue;
            double[] w = Tornado.wind(z, e.getX(), e.getY(), e.getZ(), false);
            if (w[3] <= 0.01 && w[0] == 0 && w[2] == 0) continue;
            Vec3 v = e.getDeltaMovement();
            // 限速：横向不超过 1.6 格 / tick，往上不超过 0.9
            double vx = v.x + w[0], vy = Math.min(0.9, v.y + w[1]), vz = v.z + w[2];
            double hs = Math.hypot(vx, vz);
            if (hs > 1.6) { vx *= 1.6 / hs; vz *= 1.6 / hs; }
            e.setDeltaMovement(vx, vy, vz);
            e.hasImpulse = true;
            if (e instanceof LivingEntity le && w[3] > 0.5 && now % 10 == 0) le.hurt(tornadoSource(level), 2.0f);
            if (burning && w[3] > 0.4 && e.getY() - base < H * 0.5 && !e.fireImmune() && !(e instanceof net.minecraft.world.entity.item.FallingBlockEntity)) e.setSecondsOnFire(5);
        }
        st.flying = flying;
    }

    /**
     * 龙卷风和环境：1) 一列一列地扫周围 70 格内的地表找火，扫完一遍决定点不点着 / 续不续烧；2) 烧着的时候往周围甩火星；
     * 3) 风墙扫过的那一圈，把吹得动的东西掀起来。都要 mobGriefing 开着（和天钉砸坑一样）。
     */
    private static void tornadoEnvironment(ServerLevel level, Disaster.Zone z, long now) {
        if (!level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_MOBGRIEFING)) return;
        Storm st = STORMS.computeIfAbsent(z.id(), k -> new Storm());
        RandomSource rnd = level.random;
        double I = z.intensity();
        double wallR = Tornado.radius(z, 0.04);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int cx = (int) Math.floor(z.x()), cz = (int) Math.floor(z.z());
        // 1. 找火（龙卷风调粗了，找火的范围跟着变大：至少到风墙外 50 格）
        final int FIRE_RANGE = (int) Math.max(DisasterServer.FIRE_RANGE, Math.ceil(Tornado.radius(0.04, 1.0, z.tw()) * 1.3 + 50));
        int side = 2 * FIRE_RANGE + 1, total = side * side;
        for (int k = 0; k < FIRE_COLUMNS; k++) {
            int i = st.sweep++;
            if (i >= total) {
                CelestiaNailEntity nail = level.getEntity(z.id()) instanceof CelestiaNailEntity n ? n : null;
                if (nail != null) {
                    if (z.burning()) {
                        if (st.fire >= FIRE_KEEP && nail.fireTicksLeft() < 300) nail.setFireTicks(300);
                    } else if (st.fire >= FIRE_IGNITE && rnd.nextDouble() < Math.min(0.6, (st.fire - 0.7 * FIRE_IGNITE) / 200.0)) {
                        nail.setFireTicks(400);
                        CelestiaNailMod.LOG.info("Tornado {} caught fire (fire weight {})", z.id(), String.format("%.1f", st.fire));
                    }
                    if (st.fire > 0 && now - st.lastFireLog > 200) {
                        st.lastFireLog = now;
                        CelestiaNailMod.LOG.info("Tornado {} fire weight {} (ignite at {}), burning {}", z.id(), String.format("%.1f", st.fire), FIRE_IGNITE, z.burning());
                    }
                }
                st.sweep = 0;
                st.fire = 0;
                break;
            }
            int dx = i % side - FIRE_RANGE, dz = i / side - FIRE_RANGE;
            double d = Math.hypot(dx, dz);
            if (d > FIRE_RANGE) continue;
            int x = cx + dx, zz = cz + dz;
            if (level.getChunkSource().getChunkNow(x >> 4, zz >> 4) == null) continue;
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, zz);
            BlockState s = level.getBlockState(pos.set(x, top - 1, zz));
            // 只认明火（火方块、点着的营火）；岩浆不算，不然岩浆湖边的龙卷风永远是火龙卷
            boolean fire = s.is(net.minecraft.tags.BlockTags.FIRE)
                    || (s.getBlock() instanceof net.minecraft.world.level.block.CampfireBlock && s.getValue(net.minecraft.world.level.block.CampfireBlock.LIT));
            // 越靠近风墙的火越容易被吸进去
            if (fire) st.fire += d <= wallR * 1.3 ? 1.0 : Math.max(0.15, 1.0 - (d - wallR * 1.3) / (FIRE_RANGE - wallR * 1.3));
        }
        // 2. 火龙卷甩火星：点着周围能烧的东西（doFireTick 关了就不点）
        if (z.burning() && now % 8 == 0 && level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOFIRETICK)) {
            double a = rnd.nextDouble() * Math.PI * 2, r = wallR * (0.6 + 1.2 * rnd.nextDouble());
            int x = (int) Math.floor(z.x() + Math.cos(a) * r), zz = (int) Math.floor(z.z() + Math.sin(a) * r);
            if (level.getChunkSource().getChunkNow(x >> 4, zz >> 4) != null) {
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, zz);
                BlockState below = level.getBlockState(pos.set(x, top - 1, zz));
                if (below.isFlammable(level, pos, net.minecraft.core.Direction.UP) && level.getBlockState(pos.set(x, top, zz)).isAir())
                    level.setBlockAndUpdate(pos, net.minecraft.world.level.block.BaseFireBlock.getState(level, pos));
            }
        }
        // 3. 风墙扫过的那一圈：掀东西（风够大、天上的方块还不多的时候）
        if (I < 0.7 || st.flying >= MAX_FLYING) return;
        for (int k = 0; k < 8; k++) {
            double a = rnd.nextDouble() * Math.PI * 2, r = wallR * (0.62 + 0.9 * rnd.nextDouble());
            int x = (int) Math.floor(z.x() + Math.cos(a) * r), zz = (int) Math.floor(z.z() + Math.sin(a) * r);
            if (level.getChunkSource().getChunkNow(x >> 4, zz >> 4) == null) continue;
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, zz);
            BlockState s = level.getBlockState(pos.set(x, top - 1, zz));
            if (s.isAir() || s.hasBlockEntity() || !s.getFluidState().isEmpty()) continue;
            if (DisasterTerrain.isPlant(s) || s.is(net.minecraft.world.level.block.Blocks.SNOW)) {
                level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                continue;
            }
            boolean leaves = s.is(net.minecraft.tags.BlockTags.LEAVES);
            if (leaves && rnd.nextFloat() < 0.7f) {       // 大部分树叶直接撕碎
                level.levelEvent(2001, pos, net.minecraft.world.level.block.Block.getId(s));
                level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                continue;
            }
            boolean light = leaves || liftable(s);
            boolean loose = !light && looseGround(s) && protruding(level, x, top, zz) && rnd.nextFloat() < 0.5f;
            if (!light && !loose) continue;
            if (!s.isCollisionShapeFullBlock(level, pos) && !leaves) {      // 栅栏、玻璃板、门这些不成块的：直接吹掉（掉落物也会被卷走）
                level.destroyBlock(pos.immutable(), true);
                continue;
            }
            var fb = net.minecraft.world.entity.item.FallingBlockEntity.fall(level, pos.immutable(), s);
            fb.setHurtsEntities(2.0f, 20);
            fb.setDeltaMovement(-Math.sin(a) * 0.5, 0.45 + rnd.nextDouble() * 0.3, Math.cos(a) * 0.5);
            fb.hasImpulse = true;
            st.flying++;
        }
    }

    /** 风掀得动的轻东西：木头、树叶、玻璃、羊毛、干草、南瓜西瓜、竹子、蘑菇块…… */
    private static boolean liftable(BlockState s) {
        return s.is(net.minecraft.tags.BlockTags.LOGS) || s.is(net.minecraft.tags.BlockTags.PLANKS) || s.is(net.minecraft.tags.BlockTags.WOODEN_SLABS)
                || s.is(net.minecraft.tags.BlockTags.WOODEN_STAIRS) || s.is(net.minecraft.tags.BlockTags.WOODEN_FENCES) || s.is(net.minecraft.tags.BlockTags.FENCE_GATES)
                || s.is(net.minecraft.tags.BlockTags.WOODEN_DOORS) || s.is(net.minecraft.tags.BlockTags.WOODEN_TRAPDOORS) || s.is(net.minecraft.tags.BlockTags.WOOL)
                || s.is(net.minecraft.tags.BlockTags.WOOL_CARPETS) || s.is(net.minecraftforge.common.Tags.Blocks.GLASS) || s.is(net.minecraftforge.common.Tags.Blocks.GLASS_PANES)
                || s.is(net.minecraft.world.level.block.Blocks.HAY_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.PUMPKIN) || s.is(net.minecraft.world.level.block.Blocks.MELON)
                || s.is(net.minecraft.world.level.block.Blocks.BAMBOO_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.BROWN_MUSHROOM_BLOCK)
                || s.is(net.minecraft.world.level.block.Blocks.RED_MUSHROOM_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.MUSHROOM_STEM)
                || s.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK) || s.is(net.minecraft.world.level.block.Blocks.BEE_NEST);
    }

    private static boolean looseGround(BlockState s) {
        return s.is(net.minecraft.tags.BlockTags.SAND) || s.is(net.minecraft.tags.BlockTags.DIRT) || s.is(net.minecraft.world.level.block.Blocks.GRAVEL);
    }

    /** 比四周都高的一格（凸出来的土包、沙堆）：只削这种，所以地面只会被削平，不会被挖出坑。 */
    private static boolean protruding(ServerLevel level, int x, int top, int z) {
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL)
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE, x + d.getStepX(), z + d.getStepZ()) >= top) return false;
        return true;
    }

    private static DamageSource tornadoSource(ServerLevel level) {
        return new DamageSource(level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(TORNADO_DAMAGE));
    }

    private static void tornadoPlayer(ServerLevel level, ServerPlayer p, Disaster.Zone z, long now) {
        if (p.getAbilities().flying || p.isPassenger() || !exposed(level, p)) return;
        double[] w = Tornado.wind(z, p.getX(), p.getY(), p.getZ(), true);
        if (w[3] < 0.25) return;
        // 往上托：短的飘浮（客户端自己平滑地升；有飘浮状态时服务器也不会因为"浮空"踢人）
        if (w[1] > 0) p.addEffect(new MobEffectInstance(MobEffects.LEVITATION, 6, 2 + (int) Math.round(4 * w[3]), true, false, false));
        if (w[3] > 0.5 && now % 10 == 0 && !p.isCreative()) p.hurt(tornadoSource(level), 2.0f);     // 每秒 4 点：比自然回血快
        if (z.burning() && w[3] > 0.4 && !p.isCreative() && p.getY() - Tornado.baseY(z) < Tornado.height(z) * 0.5) p.setSecondsOnFire(5);
    }

    // ---- 暴风雪 ----

    /**
     * 在暴风雪里冻伤：原版的冻伤（"冻死了"）换成天钉暴风雪自己的伤害，死亡提示是"意外死亡"（三种灾变都是）。伤害量不变。
     */
    @SubscribeEvent
    public static void onAttack(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
        if (!event.getSource().is(net.minecraft.world.damagesource.DamageTypes.FREEZE)) return;
        if (!(event.getEntity().level() instanceof ServerLevel level)) return;
        net.minecraft.world.entity.LivingEntity e = event.getEntity();
        Disaster.Zone z = Disaster.strongest(snapshot(level.dimension()), e.getX(), e.getZ());
        if (z == null || z.type() != Disaster.BLIZZARD) return;
        event.setCanceled(true);
        e.hurt(dev.celestianail.strike.NailDamage.source(level, dev.celestianail.strike.NailDamage.FROST), event.getAmount());
    }

    private static void blizzardPlayer(ServerLevel level, ServerPlayer p, Track tr, double s, long now) {
        if (now % 5 != 0) return;
        if (p.isCreative() || s < 0.35 || !p.canFreeze() || !exposed(level, p)) { tr.freeze = 0; return; }
        // 身边有热源（火把、营火、岩浆……方块光 ≥ 11）就不会冻
        if (level.getBrightness(LightLayer.BLOCK, p.blockPosition()) >= 11) { tr.freeze = 0; return; }
        // 原版每 tick 解冻 2 点；这里每 5 tick 补回 10 点，再按雪的大小净增一点：最强时约 40 秒冻透（140 点），冻透以后原版每 2 秒扣 1 点血
        tr.freeze += 0.9 * (s - 0.2) / 0.8;
        int gain = (int) tr.freeze;
        tr.freeze -= gain;
        int max = p.getTicksRequiredToFreeze() + 20;
        p.setTicksFrozen(Math.min(max, p.getTicksFrozen() + 10 + gain));
    }

    // ---- 时空错乱 ----

    /**
     * 鬼打墙：从里往外跨过浓雾的边界（Rift.wrapRadius）时，背对天钉（或侧着）走的人从对面（关于天钉对称的位置）走回来，
     * 朝向不变，所以眼前正是天钉；面朝天钉倒退着走的人放出去。规则是固定的，玩家能摸索出来（第一次绕回来时提示）。
     */
    private static void riftPlayer(ServerLevel level, ServerPlayer p, Track tr, Disaster.Zone z, long now) {
        double dist = Math.hypot(p.getX() - z.x(), p.getZ() - z.z());
        boolean free = p.getAbilities().flying || p.isFallFlying() || p.isPassenger() || p.isSleeping();
        if (!z.id().equals(tr.lastZone)) { tr.lastZone = z.id(); tr.lastDist = Double.NaN; }
        double wrapR = Rift.wrapRadius(z);
        if (!free && z.intensity() > 0.6 && !Double.isNaN(tr.lastDist) && tr.lastDist < wrapR && dist >= wrapR && dist < wrapR + 6) {
            if (now - tr.lastWrap > 3600) tr.wraps = 0;
            if (facingNail(p, z) < 0.35) {
                if (wrap(level, p, z, wrapR - 5)) {
                    tr.wraps++;
                    tr.lastWrap = now;
                    tr.lastDist = Math.hypot(p.getX() - z.x(), p.getZ() - z.z());
                    p.displayClientMessage(Component.translatable(tr.wraps == 1 ? "hud.celestianail.rift_loop" : "hud.celestianail.rift_loop_hint"), true);
                    CelestiaNailMod.LOG.info("Rift wrap {} for {} (facing {})", tr.wraps, p.getScoreboardName(), String.format("%.2f", facingNail(p, z)));
                    return;
                }
            } else {
                CelestiaNailMod.LOG.info("Rift pass for {} (facing the nail {})", p.getScoreboardName(), String.format("%.2f", facingNail(p, z)));
                tr.wraps = 0;
            }
        }
        tr.lastDist = dist;
    }

    /** 玩家的视线（水平方向）和"朝着天钉"之间夹角的余弦：1 = 正对天钉，−1 = 背对。 */
    private static double facingNail(ServerPlayer p, Disaster.Zone z) {
        Vec3 look = p.getLookAngle();
        double lx = look.x, lz = look.z, ll = Math.hypot(lx, lz);
        double tx = z.x() - p.getX(), tz = z.z() - p.getZ(), tl = Math.hypot(tx, tz);
        if (ll < 1e-4 || tl < 1e-4) return 0;
        return (lx * tx + lz * tz) / (ll * tl);
    }

    /** 指令 / 测试：把龙卷风周围 130 格地表的明火都灭掉，火龙卷也跟着熄。返回灭了多少处。 */
    public static int extinguish(ServerLevel level) {
        int n = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Disaster.Zone z : zones(level)) {
            if (z.type() != Disaster.TORNADO) continue;
            int cx = (int) Math.floor(z.x()), cz = (int) Math.floor(z.z());
            for (int dx = -130; dx <= 130; dx++) for (int dz = -130; dz <= 130; dz++) {
                if (level.getChunkSource().getChunkNow((cx + dx) >> 4, (cz + dz) >> 4) == null) continue;
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, cx + dx, cz + dz);
                for (int y = top; y > top - 24; y--) {
                    if (level.getBlockState(pos.set(cx + dx, y, cz + dz)).is(net.minecraft.tags.BlockTags.FIRE)) {
                        level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                        n++;
                    }
                }
            }
            if (level.getEntity(z.id()) instanceof CelestiaNailEntity nail) nail.setFireTicks(0);
            Storm st = STORMS.get(z.id());
            if (st != null) { st.fire = 0; st.sweep = 0; }
        }
        return n;
    }

    /** 测试：在龙卷风风墙外侧（天钉正北 1.1 倍风墙半径处）铺一块 n 处的火，下面垫地狱岩（一直烧）。返回放了多少处。 */
    public static int debugBurn(ServerLevel level, int n) {
        int placed = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Disaster.Zone z : zones(level)) {
            if (z.type() != Disaster.TORNADO) continue;
            double wallR = Tornado.radius(z, 0.04);
            int side = (int) Math.ceil(Math.sqrt(n));
            int cx = (int) Math.floor(z.x()), cz = (int) Math.floor(z.z() - wallR * 1.1);
            for (int i = 0; i < n; i++) {
                int x = cx + i % side - side / 2, zz = cz + i / side - side / 2;
                level.getChunk(x >> 4, zz >> 4);
                int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, zz);
                level.setBlock(pos.set(x, top - 1, zz), net.minecraft.world.level.block.Blocks.NETHERRACK.defaultBlockState(), 3);
                pos.set(x, top, zz);
                if (!level.getBlockState(pos).isAir()) level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                level.setBlockAndUpdate(pos, net.minecraft.world.level.block.BaseFireBlock.getState(level, pos));
                placed++;
            }
        }
        return placed;
    }

    /** 测试：马上来一次鬼打墙（挪到关于天钉对称的位置）。 */
    public static boolean debugWrap(ServerPlayer p) {
        ServerLevel level = p.serverLevel();
        for (Disaster.Zone z : zones(level)) {
            if (z.type() != Disaster.RIFT) continue;
            double d = Math.hypot(p.getX() - z.x(), p.getZ() - z.z());
            return wrap(level, p, z, Math.max(20, Math.min(d, Rift.wrapRadius(z) - 5)));
        }
        return false;
    }

    /** 把玩家挪到关于天钉对称的位置（半径 r 处）；那里是水、岩浆或者站不下就往两边偏一点再试，都不行返回 false。 */
    private static boolean wrap(ServerLevel level, ServerPlayer p, Disaster.Zone z, double r) {
        double ang = Math.atan2(p.getZ() - z.z(), p.getX() - z.x()) + Math.PI;
        double[] tries = {0, 0.12, -0.12, 0.26, -0.26, 0.45, -0.45};
        for (double da : tries) {
            double x = z.x() + Math.cos(ang + da) * r, zz = z.z() + Math.sin(ang + da) * r;
            int bx = (int) Math.floor(x), bz = (int) Math.floor(zz);
            level.getChunk(bx >> 4, bz >> 4);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
            BlockPos ground = new BlockPos(bx, y - 1, bz);
            BlockState gs = level.getBlockState(ground);
            if (!gs.getFluidState().isEmpty() || gs.getFluidState().is(FluidTags.LAVA) || !gs.blocksMotion()) continue;
            double dx = bx + 0.5 - p.getX(), dy = y + 0.1 - p.getY(), dz = bz + 0.5 - p.getZ();
            if (!level.noCollision(p, p.getBoundingBox().move(dx, dy, dz))) continue;
            NailNetwork.sendTo(p, new RiftSlipPacket(RiftSlipPacket.WRAP, 0));
            relativeTeleport(level, p, bx + 0.5, y + 0.1, bz + 0.5);
            return true;
        }
        return false;
    }

    /** 相对传送：朝向、速度都不变（客户端只是整体平移），脚下不顿。 */
    private static void relativeTeleport(ServerLevel level, ServerPlayer p, double x, double y, double z) {
        level.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, new ChunkPos(BlockPos.containing(x, y, z)), 1, p.getId());
        p.connection.teleport(x, y, z, p.getYRot(), p.getXRot(), EnumSet.allOf(RelativeMovement.class));
        p.resetFallDistance();
    }
}

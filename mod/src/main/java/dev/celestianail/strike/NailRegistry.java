package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.network.NailNetwork;
import dev.celestianail.network.NailSyncPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 天钉登记表（每个维度一份，存进世界存档）。
 * <p>
 * 实体只同步给视距内的玩家（单人默认约 240 格），离远了客户端就不知道那里有天钉；可天钉有 47 格高、悬浮时冠顶离地 140 格，
 * 十字光柱更高，几百上千格外都应该看得见。所以每根天钉的位置、朝向、形态、状态（以及开始时间，升空 / 悬浮的位置能按曲线算出来）、
 * 碎片环用的方块、异象开始时间单独登记，登录 / 换维度 / 变化 / 删除时同步给客户端；
 * 实体不在客户端（或没被画出来）时，客户端按登记表画替身（FarNailRenderer）和十字光柱（NailAnomalyRenderer）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID)
public final class NailRegistry extends SavedData {
    private static final String NAME = "celestianail_nails";
    public static final long NO_ANOMALY = Long.MIN_VALUE;
    /** 没有落地时刻（指令刷出来的天钉）：不会有灾变。 */
    public static final long NO_LAND = Long.MIN_VALUE;

    /**
     * @param y          静止 / 插地时尖端的高度；升空 / 悬浮时按曲线算，这里记 0（免得每 tick 都算"变了"）
     * @param stateStart 进入当前状态时的 gameTime
     * @param groundY    原地面高度（悬浮高度从这里算）；crater = 有没有坑
     * @param landTime   落地时的 gameTime（灾变从这里算起，见 disaster.Disaster）；disasterType = 哪一种灾变
     * @param fireUntil  火龙卷烧到什么时候（gameTime；没着火是 Long.MIN_VALUE）
     * @param caveY      打到深埋的机器、在地下空腔里的天钉：空腔中心的高度（NaN = 不在地下）
     * @param pitRadius  坑的半径 / 深度（浅埋爆炸的坑比地表的大；NaN = 默认的地表坑）
     * @param descended  缓降下来的天钉（碎片环没有方块团，见 DescentTimeline）；升空 / 悬浮 / 缓降时 y 记 0，位置按曲线算
     * @param descentScale / descentPlaneY / descentReach 缓降打击的形状（见 CelestiaNailEntity.setDescentShape）
     */
    public record Entry(UUID id, double x, double y, double z, float yaw, int form, int state, long stateStart,
                        double fromY, double groundY, boolean crater, String palette, long anomalyStart,
                        long landTime, int disasterType, long fireUntil, double caveY, double pitRadius, double pitDepth, boolean descended,
                        double descentScale, double descentPlaneY, double descentReach) {
        public boolean hasAnomaly() { return anomalyStart != NO_ANOMALY; }
        public boolean hasDisaster() { return landTime != NO_LAND && disasterType >= 0; }
        public boolean underground() { return !Double.isNaN(caveY); }
        /** 碎片环和坑的几何（坑多大、是不是地下空腔）。 */
        public dev.celestianail.entity.NailRing.Site site() { return dev.celestianail.entity.NailRing.Site.of(crater, pitRadius, pitDepth, caveY, descended); }
        /** 缓降打击的几何（客户端画地上的光环用）。 */
        public DescentTimeline.Geometry descentGeometry() {
            return CelestiaNailEntity.descentGeometry(fromY, CelestiaNailEntity.hoverY(groundY, caveY), groundY, caveY, descentScale, descentPlaneY, descentReach);
        }
    }

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();

    public static NailRegistry get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(NailRegistry::load, NailRegistry::new, NAME);
    }

    /** 当前维度登记的所有天钉（圣土化判定按它找出现了异象的天钉）。 */
    public static java.util.Collection<Entry> entries(ServerLevel level) {
        return get(level).entries.values();
    }

    /** 天钉的状态有变化时更新登记（没变就什么都不做，可以随便调）。 */
    public static void sync(ServerLevel level, CelestiaNailEntity nail) {
        Entry e = nail.toRegistryEntry();
        NailRegistry r = get(level);
        if (e.equals(r.entries.get(e.id()))) return;
        r.entries.put(e.id(), e);
        r.setDirty();
        for (ServerPlayer p : level.players()) NailNetwork.sendTo(p, NailSyncPacket.add(e));
    }

    /** 天钉被删掉（指令清除、/kill）时撤销。只是随区块卸载时不撤销，远处照样看得见。 */
    public static void remove(ServerLevel level, UUID id) {
        NailRegistry r = get(level);
        if (r.entries.remove(id) == null) return;
        dev.celestianail.sanct.SanctifiedZones.forget(id);
        r.setDirty();
        for (ServerPlayer p : level.players()) NailNetwork.sendTo(p, NailSyncPacket.remove(id));
    }

    private static void resync(ServerPlayer player) {
        NailNetwork.sendTo(player, NailSyncPacket.clear());
        for (Entry e : get(player.serverLevel()).entries.values()) NailNetwork.sendTo(player, NailSyncPacket.add(e));
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) resync(sp);
    }

    @SubscribeEvent
    public static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) resync(sp);
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) resync(sp);
    }

    // ---- 存档 ----

    private static NailRegistry load(CompoundTag tag) {
        NailRegistry r = new NailRegistry();
        for (Tag t : tag.getList("Nails", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            Entry e = new Entry(c.getUUID("Id"), c.getDouble("X"), c.getDouble("Y"), c.getDouble("Z"), c.getFloat("Yaw"),
                    c.getInt("Form"), c.getInt("State"), c.getLong("StateStart"), c.getDouble("FromY"), c.getDouble("GroundY"),
                    c.getBoolean("Crater"), c.getString("Palette"), c.contains("AnomalyStart") ? c.getLong("AnomalyStart") : NO_ANOMALY,
                    c.contains("LandTime") ? c.getLong("LandTime") : NO_LAND, c.contains("Disaster") ? c.getInt("Disaster") : -1,
                    c.contains("FireUntil") ? c.getLong("FireUntil") : Long.MIN_VALUE,
                    c.contains("CaveY") ? c.getDouble("CaveY") : Double.NaN,
                    c.contains("PitRadius") ? c.getDouble("PitRadius") : Double.NaN,
                    c.contains("PitDepth") ? c.getDouble("PitDepth") : Double.NaN,
                    c.getBoolean("Descended"),
                    c.contains("DescentScale") ? c.getDouble("DescentScale") : 1.0,
                    c.contains("DescentPlaneY") ? c.getDouble("DescentPlaneY") : Double.NaN,
                    c.contains("DescentReach") ? c.getDouble("DescentReach") : Double.NaN);
            r.entries.put(e.id(), e);
        }
        return r;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Entry e : entries.values()) {
            CompoundTag c = new CompoundTag();
            c.putUUID("Id", e.id());
            c.putDouble("X", e.x()); c.putDouble("Y", e.y()); c.putDouble("Z", e.z()); c.putFloat("Yaw", e.yaw());
            c.putInt("Form", e.form()); c.putInt("State", e.state()); c.putLong("StateStart", e.stateStart());
            c.putDouble("FromY", e.fromY()); c.putDouble("GroundY", e.groundY()); c.putBoolean("Crater", e.crater());
            c.putString("Palette", e.palette());
            if (e.hasAnomaly()) c.putLong("AnomalyStart", e.anomalyStart());
            if (e.landTime() != NO_LAND) { c.putLong("LandTime", e.landTime()); c.putInt("Disaster", e.disasterType()); }
            if (e.fireUntil() != Long.MIN_VALUE) c.putLong("FireUntil", e.fireUntil());
            if (!Double.isNaN(e.caveY())) c.putDouble("CaveY", e.caveY());
            if (!Double.isNaN(e.pitRadius())) { c.putDouble("PitRadius", e.pitRadius()); c.putDouble("PitDepth", e.pitDepth()); }
            if (e.descended()) {
                c.putBoolean("Descended", true);
                c.putDouble("DescentScale", e.descentScale());
                if (!Double.isNaN(e.descentPlaneY())) c.putDouble("DescentPlaneY", e.descentPlaneY());
                if (!Double.isNaN(e.descentReach())) c.putDouble("DescentReach", e.descentReach());
            }
            list.add(c);
        }
        tag.put("Nails", list);
        return tag;
    }
}

package dev.celestianail.entity;

import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 天钉。
 * 形态 FORM：完整版 / 破损版 / 破损版 + 碎片放回原位（拼回检查用）。
 * 状态 STATE：静止（指令刷出）→ 插地（命中后）→ 升空（玩家右键，20 s）→ 悬浮（尖端在原地面以上 72 格，碎片环绕）。
 * 缓降打击（2026-11-22，见 strike.DescentTimeline）：完整版从高空缓降（STATE_DESCENDING）→ 停稳时碎裂，直接进入悬浮，没有插地和升空。
 * 升空和悬浮的位置由服务器按曲线设置；客户端每帧按同一条曲线算，画面平滑。碎片环完全由客户端画。
 */
public class CelestiaNailEntity extends Entity {
    public static final int FORM_COMPLETE = 0;
    public static final int FORM_BROKEN = 1;
    public static final int FORM_REASSEMBLED = 2;

    public static final int STATE_STATIC = 0;
    public static final int STATE_EMBEDDED = 1;
    public static final int STATE_RISING = 2;
    public static final int STATE_HOVERING = 3;
    /** 缓降打击：完整版从高空缓缓降到悬浮高度，到了就碎裂、直接悬浮。 */
    public static final int STATE_DESCENDING = 4;

    /** 没有坑里的方块数据时，碎片环用的方块。 */
    public static final String DEFAULT_PALETTE = "minecraft:stone,minecraft:dirt,minecraft:deepslate,minecraft:cobblestone,minecraft:andesite";

    private static final EntityDataAccessor<Integer> FORM = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> STATE = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    /** 进入当前状态时的 gameTime（低 32 位，做差时自然处理回绕）。 */
    private static final EntityDataAccessor<Integer> STATE_TIME = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> GROUND_Y = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> FROM_Y = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<String> PALETTE = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.STRING);
    /** 天钉异象开始的 gameTime（低 32 位）；NO_ANOMALY = 还没有。见 NailAnomaly。 */
    private static final EntityDataAccessor<Integer> ANOMALY_TIME = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    public static final int NO_ANOMALY = Integer.MIN_VALUE;
    /** 使用地原胚质时光球出现的位置（使用者手前），客户端从这里画光球飞向天钉。 */
    private static final EntityDataAccessor<org.joml.Vector3f> ANOMALY_ORIGIN = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.VECTOR3);

    /** 落地时的 gameTime（低 32 位）；NO_LAND = 没有（指令刷出来的）。灾变（disaster 包）从落地算起，一个游戏日后开始。 */
    private static final EntityDataAccessor<Integer> LAND_TIME = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    public static final int NO_LAND = Integer.MIN_VALUE;
    /** 这根天钉带来哪一种灾变（Disaster.TORNADO / BLIZZARD / RIFT；-1 = 没有）。 */
    private static final EntityDataAccessor<Integer> DISASTER_TYPE = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    /** 火龙卷烧到什么时候（gameTime 低 32 位；NO_LAND = 没着火）。 */
    private static final EntityDataAccessor<Integer> FIRE_UNTIL = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.INT);
    /** 打到深埋的机器、停在地下空腔里：空腔中心的高度（NaN = 不在地下）。在地下的天钉就在空腔里悬浮，不带灾变。 */
    private static final EntityDataAccessor<Float> CAVE_Y = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.FLOAT);
    /** 坑的半径 / 深度（浅埋爆炸的坑比地表的大；NaN = 默认的地表坑），碎片环躺在坑底时用。 */
    private static final EntityDataAccessor<Float> PIT_R = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> PIT_D = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.FLOAT);
    /** 是缓降下来的天钉：碎片环只有天钉自己的七块碎片（没有外圈的方块团），碎片从冠部炸开飞上环。 */
    private static final EntityDataAccessor<Boolean> DESCENDED = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.BOOLEAN);
    /** 缓降打击的形状：x = 长度倍数（威力），y = 小爆炸往外扩的那一层（NaN = 地面 / 空腔），z = 爆炸外沿最远扩到多远（NaN = 默认）。 */
    private static final EntityDataAccessor<org.joml.Vector3f> DESCENT_SHAPE = SynchedEntityData.defineId(CelestiaNailEntity.class, EntityDataSerializers.VECTOR3);

    /** 尖端到冠顶的高度。 */
    public static final double NAIL_HEIGHT = 36.5 * dev.celestianail.NailScale.S;
    private static final double SC = dev.celestianail.NailScale.S;

    /** 客户端：升空开始时的震屏只加一次。 */
    public boolean clientRiseFxStarted;

    public CelestiaNailEntity(EntityType<? extends CelestiaNailEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        NailPart[] ps = new NailPart[NailPart.BOXES.length];
        for (int i = 0; i < ps.length; i++) ps[i] = new NailPart(this, NailPart.BOXES[i][4], NailPart.BOXES[i][3] - NailPart.BOXES[i][2]);
        this.parts = ps;
        // 部件的编号紧跟在天钉后面（和末影龙一样先占好），两边一致
        this.setId(ENTITY_COUNTER.getAndAdd(ps.length + 1) + 1);
    }

    // ---- 碰撞体积（见 NailPart）----

    /** 碰撞盒子（Forge 的多部件实体）。 */
    private NailPart[] parts;
    /** 上一次摆碰撞盒子时尖端的高度（天钉上下动时把站在上面的东西一起带着走）。 */
    private double lastPartTip = Double.NaN;

    @Override
    public void setId(int id) {
        super.setId(id);
        if (parts != null) for (int i = 0; i < parts.length; i++) parts[i].setId(id + i + 1);
    }

    @Override
    public boolean isMultipartEntity() {
        return true;
    }

    @Override
    public net.minecraftforge.entity.PartEntity<?>[] getParts() {
        return parts;
    }

    /** 尖端此刻的高度（不含帧间插值）：升空 / 悬浮 / 缓降按曲线算，和画面用的同一条（CelestiaNailRenderer.tipY）。 */
    public double tipNow() {
        double t = secondsInState(0);
        return switch (getState()) {
            case STATE_RISING -> NailMotion.riseY(getFromY(), hoverY(), t);
            case STATE_HOVERING -> hoverY() + NailMotion.hoverBob((level().getGameTime() % 2_400_000L) / 20.0);
            case STATE_DESCENDING -> dev.celestianail.strike.DescentTimeline.tipY(getFromY(), hoverY(), t);
            default -> getY();
        };
    }

    /** 每 tick 按尖端和朝向摆碰撞盒子；天钉上下动了，就把站在盒子顶上的东西一起带上去 / 下来。 */
    private void updateParts() {
        double tip = tipNow();
        if (!Double.isNaN(lastPartTip) && Math.abs(tip - lastPartTip) > 1e-5) carryRiders(tip - lastPartTip);
        lastPartTip = tip;
        int mask = getForm() == FORM_BROKEN ? 1 : 2;
        double ry = Math.toRadians(-getYRot());                 // 和画天钉时一样：绕 Y 转 -yaw
        double cos = Math.cos(ry), sin = Math.sin(ry);
        for (int i = 0; i < parts.length; i++) {
            float[] b = NailPart.BOXES[i];
            parts[i].active = (((int) b[5]) & mask) != 0;
            double wx = b[0] * cos + b[1] * sin, wz = -b[0] * sin + b[1] * cos;
            parts[i].setPos(getX() + wx, tip + b[2], getZ() + wz);
        }
    }

    /** 站在某个碰撞盒子顶上（脚在盒顶以下 0.35 到以上 0.25 之间、水平方向压在盒子上）：返回那个盒顶的高度，没有返回 NaN。 */
    public static double standingTop(AABB eb, NailPart[] parts) {
        double top = Double.NaN;
        for (NailPart p : parts) {
            if (!p.active) continue;
            AABB b = p.getBoundingBox();
            if (eb.maxX <= b.minX || eb.minX >= b.maxX || eb.maxZ <= b.minZ || eb.minZ >= b.maxZ) continue;
            if (eb.minY >= b.maxY - 0.35 && eb.minY <= b.maxY + 0.25 && !(top >= b.maxY)) top = b.maxY;
        }
        return top;
    }

    /**
     * 天钉动了 dy：站在上面的跟着动（往上时直接放到新的盒顶上——不然盒子顶进脚里，原版的碰撞会忽略已经重叠的盒子，人就掉下去了）。
     * 本地玩家由客户端自己挪（玩家的位置以客户端为准），生物、掉落物由服务器挪。
     */
    private void carryRiders(double dy) {
        if (level().isClientSide) {
            NailPart[] ps = parts;
            runClient(() -> dev.celestianail.client.NailRideClient.carry(ps, dy));
            return;
        }
        AABB union = null;
        for (NailPart p : parts) if (p.active) union = union == null ? p.getBoundingBox() : union.minmax(p.getBoundingBox());
        if (union == null) return;
        for (Entity e : level().getEntities(this, union.inflate(0.5, 1.0, 0.5),
                e -> !(e instanceof Player) && !(e instanceof net.minecraftforge.entity.PartEntity) && !(e instanceof CelestiaNailEntity)
                        && !e.isPassenger() && !e.noPhysics)) {
            double top = standingTop(e.getBoundingBox(), parts);
            if (Double.isNaN(top)) continue;
            e.setPos(e.getX(), dy > 0 ? Math.max(e.getY() + dy, top + dy) : e.getY() + dy, e.getZ());
            e.fallDistance = 0;
        }
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(FORM, FORM_COMPLETE);
        this.entityData.define(STATE, STATE_STATIC);
        this.entityData.define(STATE_TIME, 0);
        this.entityData.define(GROUND_Y, Float.NaN);
        this.entityData.define(FROM_Y, 0f);
        this.entityData.define(PALETTE, DEFAULT_PALETTE);
        this.entityData.define(ANOMALY_TIME, NO_ANOMALY);
        this.entityData.define(ANOMALY_ORIGIN, new org.joml.Vector3f());
        this.entityData.define(LAND_TIME, NO_LAND);
        this.entityData.define(DISASTER_TYPE, -1);
        this.entityData.define(FIRE_UNTIL, NO_LAND);
        this.entityData.define(CAVE_Y, Float.NaN);
        this.entityData.define(PIT_R, Float.NaN);
        this.entityData.define(PIT_D, Float.NaN);
        this.entityData.define(DESCENDED, false);
        this.entityData.define(DESCENT_SHAPE, new org.joml.Vector3f(1f, Float.NaN, Float.NaN));
    }

    // ---- 缓降打击（strike.DescentTimeline / DescentStrike）----

    public boolean isDescended() { return this.entityData.get(DESCENDED); }

    /** 开始缓降：完整版出现在原地面 groundY 以上 DescentTimeline.START_HEIGHT 处（实体坐标先 moveTo 到目标的 x、z）。 */
    public void startDescent(double groundY) {
        setForm(FORM_COMPLETE);
        this.entityData.set(GROUND_Y, (float) groundY);
        this.entityData.set(DESCENDED, true);
        double from = groundY + dev.celestianail.strike.DescentTimeline.START_HEIGHT;
        this.entityData.set(FROM_Y, (float) from);
        setPos(getX(), from, getZ());
        setState(STATE_DESCENDING);
    }

    /**
     * 缓降打击的形状（威力换算出的长度倍数、小爆炸在哪一层往外扩、最远扩到多远），在 startDescent / setCave 之后调。
     * planeY = NaN：地表的打击在地面那一层，钻地的在空腔中心那一层；reach = NaN：按威力的默认范围。
     */
    public void setDescentShape(double scale, double planeY, double reach) {
        this.entityData.set(DESCENT_SHAPE, new org.joml.Vector3f((float) scale, (float) planeY, (float) reach));
        syncRegistry();
    }

    public double descentScale() { return this.entityData.get(DESCENT_SHAPE).x(); }
    public double descentPlaneY() { return this.entityData.get(DESCENT_SHAPE).y(); }
    public double descentReach() { return this.entityData.get(DESCENT_SHAPE).z(); }

    /** 这次缓降的几何（爆炸外沿怎么扩）。 */
    public dev.celestianail.strike.DescentTimeline.Geometry descentGeometry() {
        return descentGeometry(getFromY(), hoverY(), getGroundY(), caveY(), descentScale(), descentPlaneY(), descentReach());
    }

    public static dev.celestianail.strike.DescentTimeline.Geometry descentGeometry(double fromY, double hoverY, double groundY, double caveY,
                                                                                  double scale, double planeY, double reach) {
        boolean burrow = !Double.isNaN(caveY);
        double plane = !Double.isNaN(planeY) ? planeY : burrow ? caveY : groundY;
        double r = !Double.isNaN(reach) ? reach : dev.celestianail.strike.DescentTimeline.FRONT_MAX * scale;
        return new dev.celestianail.strike.DescentTimeline.Geometry(fromY, hoverY, groundY, plane, r, burrow);
    }

    /** 缓降开始以来的秒数（含帧间插值）；碎裂之后接着往下数（碎片炸开的动画用）；不是缓降的天钉返回 -1。 */
    public double descentSeconds(float partialTick) {
        if (!isDescended()) return -1;
        int s = getState();
        if (s == STATE_DESCENDING) return secondsInState(partialTick);
        if (s == STATE_HOVERING) return dev.celestianail.strike.DescentTimeline.SECONDS + secondsInState(partialTick);
        return -1;
    }

    /** 停稳：碎裂成破损版，直接悬浮（碎片环、灾变、异象都和普通悬浮的天钉一样）。 */
    private void shatter() {
        setForm(FORM_BROKEN);
        setPos(getX(), hoverY(), getZ());
        markLanded();
        setState(STATE_HOVERING);
    }

    // ---- 打到机器那一层：地下空腔里的天钉、浅埋爆炸的大坑（见 strike.StrikePlan）----

    public boolean isUnderground() { return !Float.isNaN(this.entityData.get(CAVE_Y)); }
    /** 空腔中心的高度（NaN = 不在地下）。 */
    public double caveY() { return this.entityData.get(CAVE_Y); }
    public double pitRadius() { return this.entityData.get(PIT_R); }
    public double pitDepth() { return this.entityData.get(PIT_D); }

    /** 碎片环和坑的几何。 */
    public NailRing.Site site() { return NailRing.Site.of(hasCrater(), pitRadius(), pitDepth(), caveY(), isDescended()); }

    /** 浅埋爆炸：坑比地表的大。 */
    public void setPit(double radius, double depth) {
        this.entityData.set(PIT_R, (float) radius);
        this.entityData.set(PIT_D, (float) depth);
        syncRegistry();
    }

    /** 停在地下空腔里（空腔中心 caveY）：在空腔里悬浮，不带灾变（圣土化照常）。 */
    public void setCave(double caveY) {
        this.entityData.set(CAVE_Y, (float) caveY);
        this.entityData.set(DISASTER_TYPE, -1);
        syncRegistry();
    }

    /**
     * 异象的十字星和光柱交叉点从哪个"冠顶高度"往上算：地上的天钉就是它自己的冠顶；
     * 地下的天钉按"如果正常悬浮在地面以上"的冠顶算，十字星悬在地面以上的高空，光柱从地下的冠顶沿贯穿孔射上去。
     */
    public static double crossCrown(double tip, double groundY, boolean underground, double bob) {
        return underground ? groundY + NailMotion.HOVER_HEIGHT + bob + NAIL_HEIGHT : tip + NAIL_HEIGHT;
    }

    /** 火龙卷还要烧多少 tick（≤ 0 = 没着火）。 */
    public long fireTicksLeft() {
        int f = this.entityData.get(FIRE_UNTIL);
        return f == NO_LAND ? 0 : (long) (f - (int) level().getGameTime());
    }

    /** 龙卷风把火卷了进去：烧 ticks 那么久（已经在烧就顺延）；0 = 熄掉。 */
    public void setFireTicks(long ticks) {
        if (ticks <= 0) { if (this.entityData.get(FIRE_UNTIL) != NO_LAND) { this.entityData.set(FIRE_UNTIL, NO_LAND); syncRegistry(); } return; }
        int t = (int) (level().getGameTime() + ticks);
        this.entityData.set(FIRE_UNTIL, t == NO_LAND ? t + 1 : t);
        syncRegistry();
    }

    // ---- 灾变（极端天气）：落地一个游戏日后开始，见 disaster.Disaster ----

    public boolean hasLanded() {
        return this.entityData.get(LAND_TIME) != NO_LAND;
    }

    public int getDisasterType() {
        return this.entityData.get(DISASTER_TYPE);
    }

    /** 灾变开始以来的秒数（落地后 DELAY 秒才开始，之前是负数）；没落地过返回 NaN。 */
    public double disasterSeconds() {
        int t0 = this.entityData.get(LAND_TIME);
        if (t0 == NO_LAND) return Double.NaN;
        return ((int) level().getGameTime() - t0) / 20.0 - dev.celestianail.disaster.Disaster.DELAY;
    }

    /** 记下落地时刻、抽一种灾变（已经记过就不动）。 */
    private void markLanded() {
        if (hasLanded()) return;
        int t = (int) level().getGameTime();
        this.entityData.set(LAND_TIME, t == NO_LAND ? t + 1 : t);
        if (getDisasterType() < 0 && !isUnderground()) this.entityData.set(DISASTER_TYPE, dev.celestianail.disaster.DisasterServer.pickType(level(), blockPosition(), this.random));
    }

    /** 指令 / 测试：换一种灾变（-1 = 这根天钉不带灾变）。 */
    public void setDisasterType(int type) {
        this.entityData.set(DISASTER_TYPE, type);
        syncRegistry();
    }

    /** 指令 / 测试：把灾变设成"已经开始了 seconds 秒"（负数 = 还要等这么久才开始）。 */
    public void setDisasterSeconds(double seconds) {
        long land = level().getGameTime() - Math.round((seconds + dev.celestianail.disaster.Disaster.DELAY) * 20);
        int t = (int) land;
        this.entityData.set(LAND_TIME, t == NO_LAND ? t + 1 : t);
        syncRegistry();
    }

    public net.minecraft.world.phys.Vec3 anomalyOrigin() {
        org.joml.Vector3f o = this.entityData.get(ANOMALY_ORIGIN);
        return new net.minecraft.world.phys.Vec3(o.x(), o.y(), o.z());
    }

    // ---- 天钉异象（十字光柱）：悬浮后用地原胚质触发 ----

    public boolean hasAnomaly() {
        return this.entityData.get(ANOMALY_TIME) != NO_ANOMALY;
    }

    /** 异象开始以来的秒数（含帧间插值）；没有异象返回 -1。 */
    public double anomalySeconds(float partialTick) {
        int t0 = this.entityData.get(ANOMALY_TIME);
        if (t0 == NO_ANOMALY) return -1;
        return ((int) level().getGameTime() - t0 + partialTick) / 20.0;
    }

    /** 只有升空悬浮的破损版、而且还没触发过，才能用地原胚质。 */
    public boolean canTriggerAnomaly() {
        return getForm() == FORM_BROKEN && getState() == STATE_HOVERING && !hasAnomaly();
    }

    public boolean triggerAnomaly(net.minecraft.world.phys.Vec3 origin) {
        if (!canTriggerAnomaly()) return false;
        this.entityData.set(ANOMALY_ORIGIN, new org.joml.Vector3f((float) origin.x, (float) origin.y, (float) origin.z));
        long now = level().getGameTime();
        int t = (int) now;
        this.entityData.set(ANOMALY_TIME, t == NO_ANOMALY ? t + 1 : t);
        syncRegistry();
        return true;
    }

    /** 快进圣土化：把异象开始的时间往前挪 ticks（/celestianail sanctify）。没有异象返回 false。 */
    public boolean shiftAnomaly(long ticks) {
        if (!hasAnomaly()) return false;
        long t = this.entityData.get(ANOMALY_TIME) - ticks;
        int ti = (int) t;
        this.entityData.set(ANOMALY_TIME, ti == NO_ANOMALY ? ti - 1 : ti);
        syncRegistry();
        return true;
    }

    /**
     * 测试用：直接变成"已经升空悬浮"的破损版（原地面 = groundY），异象在 anomalySecondsAgo 秒前触发（< 0 = 不触发）。
     * 省掉打击 + 20 秒升空，用来调圣土化区域。
     */
    public void debugHover(double groundY, double anomalySecondsAgo) {
        setForm(FORM_BROKEN);
        this.entityData.set(GROUND_Y, (float) groundY);
        this.entityData.set(FROM_Y, (float) groundY);
        setPos(getX(), hoverY(groundY, caveY()), getZ());
        this.entityData.set(STATE, STATE_HOVERING);
        this.entityData.set(STATE_TIME, (int) level().getGameTime() - 20 * 30);
        ensureDebris();
        if (anomalySecondsAgo >= 0) {
            int t = (int) (level().getGameTime() - Math.round(anomalySecondsAgo * 20));
            this.entityData.set(ANOMALY_TIME, t == NO_ANOMALY ? t + 1 : t);
            this.entityData.set(ANOMALY_ORIGIN, new org.joml.Vector3f((float) getX(), (float) groundY, (float) getZ()));
        }
        syncRegistry();
    }

    // ---- 天钉登记表：远处（实体不同步的距离）的玩家按它画替身和十字光柱，见 NailRegistry ----

    /** 服务器：把当前状态写进登记表（没变就什么都不做）。 */
    private void syncRegistry() {
        if (level() instanceof net.minecraft.server.level.ServerLevel sl && !isRemoved()) dev.celestianail.strike.NailRegistry.sync(sl, this);
    }

    /** 这根天钉在登记表里的样子。entityData 里的时间只存了 gameTime 的低 32 位，按差值还原成完整的 gameTime。 */
    public dev.celestianail.strike.NailRegistry.Entry toRegistryEntry() {
        long now = level().getGameTime();
        int state = getState();
        boolean moving = state == STATE_RISING || state == STATE_HOVERING || state == STATE_DESCENDING;
        long stateStart = now - ((int) now - this.entityData.get(STATE_TIME));
        long anomaly = hasAnomaly() ? now - ((int) now - this.entityData.get(ANOMALY_TIME)) : dev.celestianail.strike.NailRegistry.NO_ANOMALY;
        long land = hasLanded() ? now - ((int) now - this.entityData.get(LAND_TIME)) : dev.celestianail.strike.NailRegistry.NO_LAND;
        return new dev.celestianail.strike.NailRegistry.Entry(getUUID(), getX(), moving ? 0 : getY(), getZ(), getYRot(), getForm(), state,
                moving ? stateStart : 0, moving ? getFromY() : 0, getGroundY(), hasCrater(), getPalette(), anomaly, land, getDisasterType(),
                fireTicksLeft() > 0 ? now + fireTicksLeft() : Long.MIN_VALUE, caveY(), pitRadius(), pitDepth(), isDescended(),
                descentScale(), descentPlaneY(), descentReach());
    }

    public int getForm() { return this.entityData.get(FORM); }
    public void setForm(int form) { this.entityData.set(FORM, form); }
    public int getState() { return this.entityData.get(STATE); }
    public float getFromY() { return this.entityData.get(FROM_Y); }
    public String getPalette() { return this.entityData.get(PALETTE); }

    /** 原地面高度（命中点）。指令刷出的天钉没有坑，就用它自己的位置。 */
    public double getGroundY() {
        float g = this.entityData.get(GROUND_Y);
        return Float.isNaN(g) ? getY() : g;
    }

    public boolean hasCrater() {
        return !Float.isNaN(this.entityData.get(GROUND_Y));
    }

    public double hoverY() {
        return hoverY(getGroundY(), caveY());
    }

    /** 悬浮时尖端的高度：地面以上 HOVER_HEIGHT；在地下空腔里时离空腔底 CAVE_HOVER_CLEAR。 */
    public static double hoverY(double groundY, double caveY) {
        if (!Double.isNaN(caveY)) return caveY - StrikeTimeline.CAVE_RY + StrikeTimeline.CAVE_HOVER_CLEAR;
        return groundY + NailMotion.HOVER_HEIGHT;
    }

    /** 命中后插进坑底。 */
    public void embed(double groundY, String palette) {
        this.entityData.set(GROUND_Y, (float) groundY);
        if (palette != null && !palette.isEmpty()) this.entityData.set(PALETTE, palette);
        markLanded();
        setState(STATE_EMBEDDED);
    }

    private void setState(int state) {
        this.entityData.set(STATE, state);
        this.entityData.set(STATE_TIME, (int) level().getGameTime());
        if (state == STATE_RISING || state == STATE_HOVERING) ensureDebris();
        syncRegistry();
    }

    // ---- 碎片环外圈：升空时从地里拔出来的方块（见 NailRing、NailDebris）----

    /** 服务器：已经挖到"升空后第几秒离地"的方块团了（存档，重进世界不重复挖）。 */
    private double debrisT = -1;
    private String serverSlotsFor;
    private List<NailRing.Slot> serverSlots;

    /** 升空（或直接悬浮）的那一刻挑好要拔的方块，记进 palette 字段；缓降下来的没有方块团；已经挑过的不再挑。 */
    private void ensureDebris() {
        if (!(level() instanceof net.minecraft.server.level.ServerLevel sl) || isDescended() || getForm() != FORM_BROKEN
                || NailRing.isDebris(getPalette())) return;
        String d = NailDebris.collect(sl, this);
        if (d == null) return;
        this.entityData.set(PALETTE, d);
        debrisT = -1;
    }

    /** 服务器：到了离地时刻的方块团，把世界里的那几格挖掉。 */
    private void debrisTick() {
        if (!(level() instanceof net.minecraft.server.level.ServerLevel sl) || !NailRing.isDebris(getPalette())) return;
        int st = getState();
        double riseT = st == STATE_RISING ? secondsInState(0) : (isDescended() ? 0 : NailMotion.RISE_SECONDS) + secondsInState(0);
        if (riseT <= debrisT || debrisT > NailRing.DEBRIS_START + NailRing.DEBRIS_SPAN + 2) return;
        String pal = getPalette();
        if (!pal.equals(serverSlotsFor)) {
            serverSlots = NailRing.build(getUUID().getLeastSignificantBits(), NailRing.NAIL_FRAGMENTS, pal);
            serverSlotsFor = pal;
        }
        NailDebris.removeDue(sl, this, serverSlots, debrisT, riseT);
        debrisT = riseT;
    }

    /** 进入当前状态以来的秒数（含帧间插值）。 */
    public double secondsInState(float partialTick) {
        int now = (int) level().getGameTime();
        return (now - this.entityData.get(STATE_TIME) + partialTick) / 20.0;
    }

    public boolean canActivate() {
        int s = getState();
        return getForm() != FORM_COMPLETE && (s == STATE_STATIC || s == STATE_EMBEDDED);
    }

    /** 让破损版升空。 */
    public boolean activate() {
        if (!canActivate()) return false;
        if (!hasCrater()) this.entityData.set(GROUND_Y, (float) getY());
        this.entityData.set(FROM_Y, (float) getY());
        setState(STATE_RISING);   // 升空的声音由客户端看到状态变化后播放，跟着天钉移动
        return true;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        net.minecraft.world.item.ItemStack held = player.getItemInHand(hand);
        if (held.getItem() instanceof dev.celestianail.item.EitrItem) {
            // 拿着地原胚质右键悬浮的天钉：触发异象（远距离对准天钉使用也行，见 EitrItem.use）
            if (!canTriggerAnomaly()) return InteractionResult.PASS;
            if (!level().isClientSide) dev.celestianail.item.EitrItem.apply(this, player, held);
            return InteractionResult.sidedSuccess(level().isClientSide);
        }
        if (!canActivate()) return InteractionResult.PASS;
        if (!level().isClientSide) activate();
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            clientTick();
            updateParts();
            return;
        }
        int state = getState();
        // 以前的存档里已经落地的天钉没有记落地时刻：从现在算起（一个游戏日后开始灾变）
        if (state != STATE_STATIC && state != STATE_DESCENDING && !hasLanded() && hasCrater()) { markLanded(); syncRegistry(); }
        if (state == STATE_DESCENDING) {
            double t = secondsInState(0);
            setPos(getX(), dev.celestianail.strike.DescentTimeline.tipY(getFromY(), hoverY(), t), getZ());
            if (t >= dev.celestianail.strike.DescentTimeline.SECONDS) shatter();
        }
        if (state == STATE_RISING) {
            double t = secondsInState(0);
            setPos(getX(), NailMotion.riseY(getFromY(), hoverY(), t), getZ());
            if (t >= NailMotion.RISE_SECONDS) {
                setPos(getX(), hoverY(), getZ());
                setState(STATE_HOVERING);
            }
        }
        int st = getState();
        if (st == STATE_RISING || st == STATE_HOVERING) debrisTick();
        updateParts();
        lightTick();
    }

    // ---- 晶体光源：沿轴线放隐形的光源方块（原版 minecraft:light，15 级），天钉移动时跟着挪 ----

    /** 写光源方块：通知客户端，不触发邻居的形状更新。 */
    private static final int LIGHT_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    /** 锚点所在格被方块占住时，在附近 2 格内找空位（由近到远）。 */
    private static final List<BlockPos> LIGHT_SEARCH = new ArrayList<>();
    static {
        for (int dx = -2; dx <= 2; dx++)
            for (int dy = -2; dy <= 2; dy++)
                for (int dz = -2; dz <= 2; dz++)
                    if (dx * dx + dy * dy + dz * dz <= 6) LIGHT_SEARCH.add(new BlockPos(dx, dy, dz));
        LIGHT_SEARCH.sort((a, b) -> Integer.compare(a.getX() * a.getX() + a.getY() * a.getY() + a.getZ() * a.getZ(),
                b.getX() * b.getX() + b.getY() * b.getY() + b.getZ() * b.getZ()));
    }

    /** 当前放在世界里的光源方块（存档，区块卸载再加载后还能找回来删掉）。 */
    private Set<Long> lightBlocks = new HashSet<>();
    private double lastLightY = Double.NaN;
    private int lightCheck;

    /** 移动超过 1 格就重放；不动时每 2 秒检查一次，把被挖坑、爆炸或玩家冲掉的光源补回来。 */
    private void lightTick() {
        double y = getY();
        boolean moved = Double.isNaN(lastLightY) || Math.abs(y - lastLightY) >= 1.0;
        if (!moved && --lightCheck > 0) return;
        lightCheck = 40;
        lastLightY = y;
        syncRegistry();
        Set<Long> want = new HashSet<>();
        for (double ay : NailGlow.LIGHT_Y) {
            BlockPos p = lightSpot(BlockPos.containing(getX(), y + ay, getZ()));
            if (p != null) want.add(p.asLong());
        }
        for (long l : lightBlocks) if (!want.contains(l)) removeLight(BlockPos.of(l));
        for (long l : want) placeLight(BlockPos.of(l));
        lightBlocks = want;
    }

    private BlockPos lightSpot(BlockPos center) {
        for (BlockPos o : LIGHT_SEARCH) {
            BlockPos p = center.offset(o);
            if (canHoldLight(p)) return p;
        }
        return null;
    }

    private boolean canHoldLight(BlockPos p) {
        Level lvl = level();
        if (lvl.isOutsideBuildHeight(p) || !lvl.isLoaded(p)) return false;
        BlockState s = lvl.getBlockState(p);
        return s.isAir() || s.is(Blocks.LIGHT) || (s.is(Blocks.WATER) && s.getFluidState().isSource());
    }

    private void placeLight(BlockPos p) {
        Level lvl = level();
        if (!lvl.isLoaded(p)) return;
        BlockState s = lvl.getBlockState(p);
        if (s.is(Blocks.LIGHT) && s.getValue(LightBlock.LEVEL) == NailGlow.LIGHT_LEVEL) return;
        boolean water = s.is(Blocks.WATER) || (s.is(Blocks.LIGHT) && s.getValue(BlockStateProperties.WATERLOGGED));
        if (!s.isAir() && !water && !s.is(Blocks.LIGHT)) return;
        lvl.setBlock(p, Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, NailGlow.LIGHT_LEVEL)
                .setValue(BlockStateProperties.WATERLOGGED, water), LIGHT_FLAGS);
    }

    private void removeLight(BlockPos p) {
        Level lvl = level();
        if (!lvl.isLoaded(p)) return;
        BlockState s = lvl.getBlockState(p);
        if (!s.is(Blocks.LIGHT)) return;
        boolean water = s.getValue(BlockStateProperties.WATERLOGGED);
        lvl.setBlock(p, water ? Fluids.WATER.defaultFluidState().createLegacyBlock() : Blocks.AIR.defaultBlockState(), LIGHT_FLAGS);
    }

    private void clearLights() {
        for (long l : lightBlocks) removeLight(BlockPos.of(l));
        lightBlocks.clear();
    }

    /** 被删掉（指令清除、/kill、换维度）时收走光源；只是随区块卸载时保留，下次加载接着管。 */
    @Override
    public void remove(RemovalReason reason) {
        if (!level().isClientSide && reason != RemovalReason.UNLOADED_TO_CHUNK && reason != RemovalReason.UNLOADED_WITH_PLAYER) {
            clearLights();
            if (level() instanceof net.minecraft.server.level.ServerLevel sl) dev.celestianail.strike.NailRegistry.remove(sl, getUUID());
        }
        super.remove(reason);
    }

    /** 客户端碎片环布局缓存（只用来在碎片起飞时撒粉尘）。 */
    private java.util.List<NailRing.Slot> clientSlots;
    private String clientSlotsFor;
    private double lastRiseT = -1;

    /** 客户端：升空时的震屏、粉尘、碎屑、晶光；碎片起飞时坑底扬一团土。 */
    private int clientLastState = -1;

    private void clientTick() {
        int s = getState();
        if (s != clientLastState) {
            boolean fresh = secondsInState(0) < 1.0;
            if (s == STATE_RISING && fresh) runClient(() -> dev.celestianail.client.NailSoundPlayer.playRise(this));
            if (s == STATE_HOVERING) runClient(() -> dev.celestianail.client.NailSoundPlayer.startHover(this));
            clientLastState = s;
        }
        anomalyClientTick();
        net.minecraft.util.RandomSource r = this.random;
        Level lvl = level();
        if (s == STATE_RISING) {
            double t = secondsInState(0);
            if (!clientRiseFxStarted && t < 1.5) {
                clientRiseFxStarted = true;
                net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                        () -> () -> dev.celestianail.client.ClientShake.addNear(position(), 2.5, 160, 5.5, 0.5));
            }
            double tip = NailMotion.riseY(getFromY(), hoverY(), t);
            if (t < NailMotion.BREAK_FREE + 2.5) {
                for (int i = 0; i < 8; i++) {
                    double a = r.nextDouble() * Math.PI * 2, rr = 3 + r.nextDouble() * 9;
                    lvl.addAlwaysVisibleParticle(i % 2 == 0 ? net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE : net.minecraft.core.particles.ParticleTypes.CLOUD, true,
                            getX() + Math.cos(a) * rr, tip + 0.5 + r.nextDouble() * 2, getZ() + Math.sin(a) * rr,
                            Math.cos(a) * 0.15, 0.05 + r.nextDouble() * 0.1, Math.sin(a) * 0.15);
                }
                for (int i = 0; i < 4; i++) {
                    lvl.addAlwaysVisibleParticle(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK,
                                    net.minecraft.world.level.block.Blocks.BLACKSTONE.defaultBlockState()), true,
                            getX() + r.nextGaussian() * 2, tip + r.nextDouble() * 6, getZ() + r.nextGaussian() * 2, 0, -0.2, 0);
                }
            }
            for (int i = 0; i < 3; i++) {
                lvl.addAlwaysVisibleParticle(net.minecraft.core.particles.ParticleTypes.END_ROD, true,
                        getX() + r.nextGaussian() * 2.5, tip + r.nextDouble() * 34, getZ() + r.nextGaussian() * 2.5,
                        r.nextGaussian() * 0.03, 0.05 + r.nextDouble() * 0.1, r.nextGaussian() * 0.03);
            }
            if (clientSlots == null || !getPalette().equals(clientSlotsFor)) {
                clientSlots = NailRing.build(getUUID().getLeastSignificantBits(), NailRing.NAIL_FRAGMENTS, getPalette());
                clientSlotsFor = getPalette();
            }
            for (NailRing.Slot slot : clientSlots) {
                if (lastRiseT < slot.liftAt && t >= slot.liftAt) {
                    if (!NailRing.shown(slot, site())) continue;
                    NailRing.Pose p = NailRing.pose(slot, getX(), getZ(), getGroundY(), tip, slot.liftAt, 0, site());
                    net.minecraft.world.level.block.state.BlockState bs = slot.nailFragment
                            ? net.minecraft.world.level.block.Blocks.BLACKSTONE.defaultBlockState() : slot.blocks[0];
                    // 天钉碎片从坑底飞起扬一团土；拔出来的方块在原地崩出碎屑和一点灰，伴着方块碎裂的声音
                    boolean block = !slot.nailFragment;
                    for (int i = 0; i < 12; i++) {
                        boolean dust = block ? i < 3 : i < 7;
                        double spread = block ? 0.6 : 1.5;
                        lvl.addAlwaysVisibleParticle(dust ? net.minecraft.core.particles.ParticleTypes.CLOUD
                                        : new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK, bs), true,
                                p.pos().x + r.nextGaussian() * spread, p.pos().y, p.pos().z + r.nextGaussian() * spread,
                                r.nextGaussian() * 0.1, 0.15 + r.nextDouble() * 0.3, r.nextGaussian() * 0.1);
                    }
                    if (block && (slot.blocks.length > 1 || r.nextInt(2) == 0))
                        lvl.playLocalSound(p.pos().x, p.pos().y, p.pos().z, bs.getSoundType().getBreakSound(), net.minecraft.sounds.SoundSource.BLOCKS,
                                0.55f, 0.75f + r.nextFloat() * 0.2f, false);
                }
            }
            lastRiseT = t;
        } else if (s == STATE_HOVERING) {
            double tip = hoverY();
            if (r.nextInt(2) == 0) {
                lvl.addAlwaysVisibleParticle(net.minecraft.core.particles.ParticleTypes.END_ROD, true,
                        getX() + r.nextGaussian() * 2.5, tip + r.nextDouble() * 34, getZ() + r.nextGaussian() * 2.5,
                        r.nextGaussian() * 0.02, -0.03, r.nextGaussian() * 0.02);
            }
        }
    }

    /**
     * 客户端：异象过程的声音、震屏和粒子（中途进入视距的玩家不补播声音）。
     * 光球出现（星芒声）→ 封印散开（积蓄声）→ 没入天钉（现身声 + 小震）→ 裂开（升空时那种碎裂轰鸣）→ 十字星绽开（星芒 + 现身声）。
     * 裂开期间：裂纹处冒烟尘、往下掉石屑和粉尘；没入时一圈金色火花。
     */
    private double lastAnomalyT = -1;

    private boolean crossed(double at, double t) {
        return lastAnomalyT >= 0 && lastAnomalyT < at && t >= at && t < at + 1;
    }

    private void anomalyClientTick() {
        double t = anomalySeconds(0);
        if (t < 0) { lastAnomalyT = -1; return; }
        var origin = anomalyOrigin();
        if (lastAnomalyT < 0 && t < 0.5) {
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAtPos(origin, dev.celestianail.NailSounds.STAR_APPEAR.get(), 0.8f, 1.3f));
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAtPos(origin, dev.celestianail.NailSounds.CHARGE.get(), 0.9f, 1.15f));
        }
        if (crossed(NailAnomaly.ENTER, t)) {
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAt(this, dev.celestianail.NailSounds.REVEAL.get(), 1.0f, 1.2f));
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAt(this, dev.celestianail.NailSounds.RISE.get(), 0.9f, 0.85f));
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> dev.celestianail.client.ClientShake.addNear(position().add(0, 90, 0), 1.0, 60, 4.5, 0.6));
        }
        if (crossed(NailAnomaly.BLOOM, t)) {
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAt(this, dev.celestianail.NailSounds.STAR_APPEAR.get(), 1.0f, 0.8f));
            runClient(() -> dev.celestianail.client.NailSoundPlayer.playAt(this, dev.celestianail.NailSounds.REVEAL.get(), 1.0f, 1.0f));
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> dev.celestianail.client.ClientShake.addNear(position(), 1.2, 30, 3.0, 0.4));
        }
        lastAnomalyT = t;
        if (t < NailAnomaly.ENTER || t > NailAnomaly.DEBRIS_END + 1) return;
        net.minecraft.util.RandomSource r = this.random;
        Level lvl = level();
        double tip = hoverY();                               // 异象只会出现在悬浮的天钉上
        // 没入那一刻：一圈金色火花
        if (t < NailAnomaly.ENTER + 0.06) {
            var dir = origin.subtract(getX(), tip + 17.8 * SC, getZ()).multiply(1, 0, 1).normalize();
            var hit = new net.minecraft.world.phys.Vec3(getX(), tip + 17.8 * SC, getZ()).add(dir.scale(2.4 * SC));
            for (int i = 0; i < 40; i++) {
                double a = r.nextDouble() * Math.PI * 2, sp = 0.25 + r.nextDouble() * 0.35;
                lvl.addAlwaysVisibleParticle(net.minecraft.core.particles.ParticleTypes.WAX_ON, true, hit.x, hit.y, hit.z,
                        Math.cos(a) * sp, Math.sin(a) * sp * 0.8, r.nextGaussian() * 0.1);
            }
        }
        // 裂开、剥落：裂纹扩散到哪个高度，就从那个高度附近的外壳上冒烟尘、掉石屑
        double crack = NailAnomaly.crackProgress(t);
        double reach = (3 + 18 * crack) * SC;                // 离腰部（尖端以上约 17.8 × S 格）的距离
        int n = t < NailAnomaly.DEBRIS_END ? 6 : 1;
        for (int i = 0; i < n; i++) {
            double h = 17.8 * SC + (r.nextDouble() * 2 - 1) * reach;
            if (h < 1 || h > NAIL_HEIGHT - 1) continue;
            double a = r.nextDouble() * Math.PI * 2, rad = (2.3 + r.nextDouble() * 0.4) * SC;
            double px = getX() + Math.cos(a) * rad, py = tip + h, pz = getZ() + Math.sin(a) * rad;
            var calcite = net.minecraft.world.level.block.Blocks.CALCITE.defaultBlockState();
            lvl.addAlwaysVisibleParticle(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.FALLING_DUST, calcite), true,
                    px, py, pz, 0, 0, 0);
            lvl.addAlwaysVisibleParticle(new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK, calcite), true,
                    px, py, pz, Math.cos(a) * 0.1, -0.1, Math.sin(a) * 0.1);
            if (i % 3 == 0) lvl.addAlwaysVisibleParticle(net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                    px, py, pz, Math.cos(a) * 0.03, 0.01, Math.sin(a) * 0.03);
        }
    }

    private static void runClient(Runnable r) {
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> r);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        setForm(tag.getInt("Form"));
        this.entityData.set(STATE, tag.getInt("State"));
        this.entityData.set(STATE_TIME, tag.getInt("StateTime"));
        if (tag.contains("GroundY")) this.entityData.set(GROUND_Y, tag.getFloat("GroundY"));
        this.entityData.set(FROM_Y, tag.getFloat("FromY"));
        if (tag.contains("Palette")) this.entityData.set(PALETTE, tag.getString("Palette"));
        this.entityData.set(ANOMALY_TIME, tag.contains("AnomalyTime") ? tag.getInt("AnomalyTime") : NO_ANOMALY);
        if (tag.contains("AnomalyOrigin")) {
            var o = tag.getList("AnomalyOrigin", net.minecraft.nbt.Tag.TAG_FLOAT);
            this.entityData.set(ANOMALY_ORIGIN, new org.joml.Vector3f(o.getFloat(0), o.getFloat(1), o.getFloat(2)));
        }
        this.entityData.set(LAND_TIME, tag.contains("LandTime") ? tag.getInt("LandTime") : NO_LAND);
        this.entityData.set(DISASTER_TYPE, tag.contains("Disaster") ? tag.getInt("Disaster") : -1);
        this.entityData.set(FIRE_UNTIL, tag.contains("FireUntil") ? tag.getInt("FireUntil") : NO_LAND);
        this.entityData.set(CAVE_Y, tag.contains("CaveY") ? tag.getFloat("CaveY") : Float.NaN);
        this.entityData.set(PIT_R, tag.contains("PitRadius") ? tag.getFloat("PitRadius") : Float.NaN);
        this.entityData.set(PIT_D, tag.contains("PitDepth") ? tag.getFloat("PitDepth") : Float.NaN);
        this.entityData.set(DESCENDED, tag.getBoolean("Descended"));
        if (tag.contains("DescentShape")) {
            var d = tag.getList("DescentShape", net.minecraft.nbt.Tag.TAG_FLOAT);
            this.entityData.set(DESCENT_SHAPE, new org.joml.Vector3f(d.getFloat(0), d.getFloat(1), d.getFloat(2)));
        }
        lightBlocks = new HashSet<>();
        for (long l : tag.getLongArray("LightBlocks")) lightBlocks.add(l);
        debrisT = tag.contains("DebrisT") ? tag.getDouble("DebrisT") : -1;
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Form", getForm());
        tag.putInt("State", getState());
        tag.putInt("StateTime", this.entityData.get(STATE_TIME));
        if (hasCrater()) tag.putFloat("GroundY", this.entityData.get(GROUND_Y));
        tag.putFloat("FromY", getFromY());
        tag.putString("Palette", getPalette());
        if (hasAnomaly()) {
            tag.putInt("AnomalyTime", this.entityData.get(ANOMALY_TIME));
            org.joml.Vector3f o = this.entityData.get(ANOMALY_ORIGIN);
            net.minecraft.nbt.ListTag l = new net.minecraft.nbt.ListTag();
            l.add(net.minecraft.nbt.FloatTag.valueOf(o.x())); l.add(net.minecraft.nbt.FloatTag.valueOf(o.y())); l.add(net.minecraft.nbt.FloatTag.valueOf(o.z()));
            tag.put("AnomalyOrigin", l);
        }
        if (hasLanded()) {
            tag.putInt("LandTime", this.entityData.get(LAND_TIME));
            tag.putInt("Disaster", getDisasterType());
        }
        if (fireTicksLeft() > 0) tag.putInt("FireUntil", this.entityData.get(FIRE_UNTIL));
        if (isUnderground()) tag.putFloat("CaveY", this.entityData.get(CAVE_Y));
        if (!Float.isNaN(this.entityData.get(PIT_R))) { tag.putFloat("PitRadius", this.entityData.get(PIT_R)); tag.putFloat("PitDepth", this.entityData.get(PIT_D)); }
        if (isDescended()) {
            tag.putBoolean("Descended", true);
            org.joml.Vector3f d = this.entityData.get(DESCENT_SHAPE);
            net.minecraft.nbt.ListTag l = new net.minecraft.nbt.ListTag();
            l.add(net.minecraft.nbt.FloatTag.valueOf(d.x())); l.add(net.minecraft.nbt.FloatTag.valueOf(d.y())); l.add(net.minecraft.nbt.FloatTag.valueOf(d.z()));
            tag.put("DescentShape", l);
        }
        tag.putLongArray("LightBlocks", lightBlocks.stream().mapToLong(Long::longValue).toArray());
        tag.putDouble("DebrisT", debrisT);
    }

    /** 剔除包围盒：弯角伸出约 7.6 × S 格；升空 / 悬浮时还要把碎片环和坑底起飞的碎片包进去。 */
    @Override
    public AABB getBoundingBoxForCulling() {
        int s = getState();
        if (s == STATE_DESCENDING) {
            double w = 30 * SC;
            return new AABB(getX() - w, getY() - 10, getZ() - w, getX() + w, getY() + NAIL_HEIGHT + 20, getZ() + w);
        }
        if (s == STATE_RISING || s == STATE_HOVERING || s == STATE_EMBEDDED) {
            double g = getGroundY();
            double bottom = Math.min(getY() - 2, g - site().pitDepth() - 8);
            double top = Math.max(getY(), hoverY()) + 60 * SC;
            if (hasAnomaly()) {
                // 十字光柱：冠顶以上 170 + 95 格，水平光痕左右各 120 格（地下的天钉按地面以上的冠顶算，见 crossCrown）
                double crown = crossCrown(hoverY(), g, isUnderground(), 0);
                return new AABB(getX() - NailAnomaly.STREAK_LENGTH, bottom, getZ() - NailAnomaly.STREAK_LENGTH,
                        getX() + NailAnomaly.STREAK_LENGTH, crown + NailAnomaly.CROSS_HEIGHT + NailAnomaly.NEEDLE_LENGTH + 20, getZ() + NailAnomaly.STREAK_LENGTH);
            }
            double ring = 85 * SC;
            return new AABB(getX() - ring, bottom, getZ() - ring, getX() + ring, top + 20, getZ() + ring);
        }
        double w = 8.5 * SC;
        return new AABB(getX() - w, getY() - 1, getZ() - w, getX() + w, getY() + NAIL_HEIGHT + 2, getZ() + w);
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distSqr) {
        return distSqr < 1024.0 * 1024.0 || getState() == STATE_DESCENDING;
    }

    @Override
    public boolean isPickable() {
        return !this.isRemoved();
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return new ClientboundAddEntityPacket(this);
    }
}

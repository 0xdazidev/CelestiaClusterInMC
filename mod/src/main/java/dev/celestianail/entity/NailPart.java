package dev.celestianail.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;

/**
 * 天钉的碰撞体积（2026-11-23 用户："这个钉子你似乎没有做碰撞体积"，人能直接穿过去）。
 * <p>
 * 原版实体只有一个碰撞盒，而且按实体所在的区块段找：天钉的坐标在尖端，47 格高，查冠部附近的碰撞时根本找不到它。
 * Forge 的多部件实体（末影龙那套，{@code isMultipartEntity / getParts}）不受这个限制：部件登记在维度的部件表里，
 * 查碰撞时按包围盒逐个比（Level.getEntities 里的 getPartEntities）。所以天钉拆成十来个竖着叠的方盒子，
 * 按模型的剖面量的（尖端两节、柱身、喇叭口两节、箍环、冠部、两根弯角各两块），盒子都是方的、跟着天钉的朝向摆。
 * 这些部件只用来挡人、挡生物和掉落物：不能被选中（右键 / 攻击还是对着天钉本体）、不受伤、不存档、不同步（两边各自按天钉的位置摆）。
 */
public class NailPart extends net.minecraftforge.entity.PartEntity<CelestiaNailEntity> {
    /**
     * 每个盒子：{模型里的 x, z（转朝向前）, 尖端以上的底、顶, 边长, 哪些形态有（1 = 破损版, 2 = 完整版）}，单位都是格（已经按 NailScale 放大）。
     * 量法见 docs/DEV.md「碰撞体积」：柱身半径 2.84、箍环 4.8、冠杯 3.5–4.5、冠顶中间 45.1 / 杯沿 46.2、弯角伸到 x = ±9.8、最高 47.4。
     */
    static final float[][] BOXES = {
            {0, 0, 0.0f, 2.0f, 2.0f, 3},          // 尖端
            {0, 0, 2.0f, 4.0f, 4.2f, 3},
            {0, 0, 4.0f, 28.0f, 5.0f, 3},         // 柱身
            {0, 0, 28.0f, 34.0f, 5.4f, 3},        // 喇叭口
            {0, 0, 34.0f, 38.0f, 6.2f, 3},
            {0, 0, 38.0f, 42.5f, 8.4f, 3},        // 箍环
            {0, 0, 42.5f, 45.6f, 7.6f, 1},        // 冠部（破损版：冠顶是断面碎岩，矮一点）
            {0, 0, 42.5f, 46.2f, 7.6f, 2},        // 冠部（完整版）
            {-6.3f, 0, 43.5f, 46.6f, 3.2f, 3},    // −x 那根弯角（两版都有）
            {-8.6f, 0, 45.8f, 47.4f, 2.8f, 3},
            {6.3f, 0, 43.5f, 46.6f, 3.2f, 2},     // +x 那根（只有完整版）
            {8.6f, 0, 45.8f, 47.4f, 2.8f, 2},
    };

    private final EntityDimensions size;
    /** 当前形态有没有这一块（破损版没有 +x 的弯角）。 */
    boolean active = true;

    public NailPart(CelestiaNailEntity parent, float width, float height) {
        super(parent);
        this.size = EntityDimensions.fixed(width, height);
        this.refreshDimensions();
    }

    @Override
    protected void defineSynchedData() { }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) { }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) { }

    @Override
    public EntityDimensions getDimensions(Pose pose) {
        return size;
    }

    @Override
    public boolean canBeCollidedWith() {
        return active && !getParent().isRemoved();
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public boolean is(Entity entity) {
        return this == entity || getParent() == entity;
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        throw new UnsupportedOperationException();
    }
}

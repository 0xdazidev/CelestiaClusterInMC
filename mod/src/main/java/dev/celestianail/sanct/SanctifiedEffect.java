package dev.celestianail.sanct;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.LivingEntity;

/**
 * 「圣土化」状态：站在圣土块上（或者圣土化很久以后天钉附近的荒漠上）的人和动物身上会被附加（SanctifiedServer 每 5 tick 刷新一次，离开后还留 2.5 秒）。
 * 圣土块里每秒扣一次血，待得越久等级越高、扣得越多（1 → 4 点），期间不能回血；20 点血大约 10 秒倒下，死亡信息是「因「圣土化」而倒下」。
 * 荒漠上是轻度的：缓慢扣血 + 减速（扣血、减速都在 SanctifiedServer 里结算）。
 * 伤害无视护甲和盾牌（圣土化不是物理伤害）。玩家的爱心变成白色、中间一个凯尔特三角，屏幕四周泛起白雾（客户端 SanctifiedOverlay）。
 * 状态颜色是白色，原版的状态粒子（身上冒的小旋涡）也就是白色的，动物身上一样看得出来。
 */
public class SanctifiedEffect extends MobEffect {
    public static final ResourceKey<DamageType> DAMAGE = ResourceKey.create(Registries.DAMAGE_TYPE, CelestiaNailMod.id("sanctified"));

    public SanctifiedEffect() {
        super(MobEffectCategory.HARMFUL, 0xF2F6FF);
    }

    /** 伤害由 SanctifiedServer 按所在的地方（圣土块 / 荒漠）结算，状态本身每 tick 不做事。 */
    @Override
    public boolean isDurationEffectTick(int duration, int amplifier) {
        return false;
    }

    public static DamageSource source(LivingEntity entity) {
        return new DamageSource(entity.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(DAMAGE));
    }
}

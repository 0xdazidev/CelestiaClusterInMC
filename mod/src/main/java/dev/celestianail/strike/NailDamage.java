package dev.celestianail.strike;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.level.Level;

/**
 * 天钉打击的伤害种类（2026-11-22，用户："被钉子砸死的时候要有符合语境的提示，比如被高天夺去生命"）。
 * 每一种在 data/celestianail/damage_type/ 里登记。死亡提示只有两种（11-23 用户："不用写这么细"）：
 * 被天钉直接处死的共用 death.attack.celestianail.heaven（"被高天夺去了生命"），
 * 三种灾变（龙卷风、暴风雪的冻伤）共用 death.attack.celestianail.accident（"意外死亡"）。分开几种只是为了下面的护甲 / 爆炸保护；
 * 爆炸类的进了 minecraft:is_explosion（爆炸保护照样减伤），直接砸中 / 碾压的进了 minecraft:bypasses_armor。
 */
public final class NailDamage {
    private NailDamage() { }

    /** 被天钉直接砸中、在撞击点附近被瞬间抹掉（动能打击的坑里 / 下落路径上 / 直接击杀范围内）。 */
    public static final ResourceKey<DamageType> IMPACT = key("nail_impact");
    /** 动能打击落地的冲击波（直接击杀范围以外）。 */
    public static final ResourceKey<DamageType> SHOCKWAVE = key("nail_shockwave");
    /** 被缓缓降下的天钉身子碾过。 */
    public static final ResourceKey<DamageType> CRUSH = key("nail_crush");
    /** 缓降打击时地面一路的爆炸、停稳时的大爆炸和冲击。 */
    public static final ResourceKey<DamageType> DESCENT_BLAST = key("descent_blast");
    /** 打到地下机器时炸出的空腔、顺着矿道冲出去的冲击波。 */
    public static final ResourceKey<DamageType> BURST = key("nail_burst");
    /** 在天钉召来的暴风雪里冻死（原版的冻伤在暴风雪范围里换成这个）。 */
    public static final ResourceKey<DamageType> FROST = key("blizzard_frost");
    /** 严打崩服机器的那一次打击（"高天的审判"）。 */
    public static final ResourceKey<DamageType> JUDGEMENT = key("nail_judgement");

    private static ResourceKey<DamageType> key(String name) {
        return ResourceKey.create(Registries.DAMAGE_TYPE, CelestiaNailMod.id(name));
    }

    public static DamageSource source(Level level, ResourceKey<DamageType> key) {
        return new DamageSource(level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(key));
    }
}

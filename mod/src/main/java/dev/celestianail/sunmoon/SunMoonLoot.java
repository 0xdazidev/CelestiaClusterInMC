package dev.celestianail.sunmoon;

import com.google.common.base.Suppliers;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.celestianail.CelestiaNailMod;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraftforge.common.loot.IGlobalLootModifier;
import net.minecraftforge.common.loot.LootModifier;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.Map;
import java.util.function.Supplier;

/**
 * 战利品箱里按表随机多放一件东西（《日月前事》石板）：data/celestianail/loot_modifiers/sun_moon_slate.json 里写每张战利品表的概率，
 * 生成箱子内容时查表、掷一次骰。用 Forge 的全局战利品修改器，不覆盖原版的表（和别的模组改同一张表也不冲突）。
 */
public final class SunMoonLoot extends LootModifier {
    public static final DeferredRegister<Codec<? extends IGlobalLootModifier>> SERIALIZERS =
            DeferredRegister.create(ForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS, CelestiaNailMod.MODID);

    public static final Supplier<Codec<SunMoonLoot>> CODEC = Suppliers.memoize(() -> RecordCodecBuilder.create(inst -> codecStart(inst)
            .and(ForgeRegistries.ITEMS.getCodec().fieldOf("item").forGetter(m -> m.item))
            .and(Codec.unboundedMap(ResourceLocation.CODEC, Codec.DOUBLE).fieldOf("chances").forGetter(m -> m.chances))
            .apply(inst, SunMoonLoot::new)));

    public static final RegistryObject<Codec<SunMoonLoot>> CHANCE_BY_TABLE = SERIALIZERS.register("chance_by_table", CODEC);

    /** 最近一次读进来的配置（测试指令列表用）。 */
    private static volatile SunMoonLoot last;

    private final Item item;
    private final Map<ResourceLocation, Double> chances;

    public SunMoonLoot(LootItemCondition[] conditions, Item item, Map<ResourceLocation, Double> chances) {
        super(conditions);
        this.item = item;
        this.chances = Map.copyOf(chances);
        last = this;
    }

    public static Map<ResourceLocation, Double> currentChances() {
        SunMoonLoot l = last;
        return l == null ? Map.of() : l.chances;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> loot, LootContext context) {
        ResourceLocation table = context.getQueriedLootTableId();
        Double c = table == null ? null : chances.get(table);
        if (c != null && context.getRandom().nextDouble() < c) loot.add(new ItemStack(item));
        return loot;
    }

    @Override
    public Codec<? extends IGlobalLootModifier> codec() {
        return CODEC.get();
    }
}

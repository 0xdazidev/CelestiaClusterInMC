package dev.celestianail;

import com.mojang.logging.LogUtils;
import dev.celestianail.command.NailCommand;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.item.NailCallerItem;
import dev.celestianail.network.NailNetwork;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;

@Mod(CelestiaNailMod.MODID)
public class CelestiaNailMod {
    public static final String MODID = "celestianail";
    public static final Logger LOG = LogUtils.getLogger();

    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, MODID);
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<net.minecraft.world.level.block.Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);

    /** 圣土沙：白色荒漠（圣土化的最后阶段）的方块。 */
    public static final RegistryObject<net.minecraft.world.level.block.Block> SANCTIFIED_SAND = BLOCKS.register("sanctified_sand",
            () -> new dev.celestianail.sanct.SanctifiedSandBlock(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                    .mapColor(net.minecraft.world.level.material.MapColor.SNOW)
                    .instrument(net.minecraft.world.level.block.state.properties.NoteBlockInstrument.SNARE)
                    .strength(0.5f).sound(net.minecraft.world.level.block.SoundType.SAND)));
    public static final RegistryObject<Item> SANCTIFIED_SAND_ITEM = ITEMS.register("sanctified_sand",
            () -> new net.minecraft.world.item.BlockItem(SANCTIFIED_SAND.get(), new Item.Properties()));

    /** 圣土石：白色荒漠里表层岩石变成的白色方块（淡蓝方格纹、缺像素）。 */
    public static final RegistryObject<net.minecraft.world.level.block.Block> SANCTIFIED_STONE = BLOCKS.register("sanctified_stone",
            () -> new net.minecraft.world.level.block.Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                    .mapColor(net.minecraft.world.level.material.MapColor.SNOW).requiresCorrectToolForDrops().strength(1.5f, 6f)
                    .sound(net.minecraft.world.level.block.SoundType.CALCITE)));
    /** 白骨木：树叶掉光以后，树干被圣土化成的白色石质树干（保留原来的树形和朝向）。 */
    public static final RegistryObject<net.minecraft.world.level.block.Block> SANCTIFIED_LOG = BLOCKS.register("sanctified_log",
            () -> new net.minecraft.world.level.block.RotatedPillarBlock(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                    .mapColor(net.minecraft.world.level.material.MapColor.QUARTZ).strength(2f).sound(net.minecraft.world.level.block.SoundType.BONE_BLOCK)));
    /** 盐壳：水干涸以后湖底、河床上那层带龟裂纹的白色硬壳。 */
    public static final RegistryObject<net.minecraft.world.level.block.Block> SANCTIFIED_SALT = BLOCKS.register("sanctified_salt",
            () -> new net.minecraft.world.level.block.Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                    .mapColor(net.minecraft.world.level.material.MapColor.QUARTZ).strength(0.6f).sound(net.minecraft.world.level.block.SoundType.TUFF)));
    public static final RegistryObject<Item> SANCTIFIED_STONE_ITEM = ITEMS.register("sanctified_stone", () -> new net.minecraft.world.item.BlockItem(SANCTIFIED_STONE.get(), new Item.Properties()));
    public static final RegistryObject<Item> SANCTIFIED_LOG_ITEM = ITEMS.register("sanctified_log", () -> new net.minecraft.world.item.BlockItem(SANCTIFIED_LOG.get(), new Item.Properties()));
    public static final RegistryObject<Item> SANCTIFIED_SALT_ITEM = ITEMS.register("sanctified_salt", () -> new net.minecraft.world.item.BlockItem(SANCTIFIED_SALT.get(), new Item.Properties()));

    public static final DeferredRegister<net.minecraft.world.effect.MobEffect> EFFECTS =
            DeferredRegister.create(ForgeRegistries.MOB_EFFECTS, MODID);

    /** 「圣土化」：站在天钉异象之后出现的圣土上会被附加，持续扣血（见 sanct 包）。 */
    public static final RegistryObject<dev.celestianail.sanct.SanctifiedEffect> SANCTIFIED =
            EFFECTS.register("sanctified", dev.celestianail.sanct.SanctifiedEffect::new);

    /** 天钉实体。实体坐标 = 尖端（模型最低点），碰撞盒从尖端往上 36.6 × NailScale.S 格。 */
    public static final RegistryObject<EntityType<CelestiaNailEntity>> CELESTIA_NAIL = ENTITIES.register("celestia_nail",
            () -> EntityType.Builder.<CelestiaNailEntity>of(CelestiaNailEntity::new, MobCategory.MISC)
                    .sized(4.4f * NailScale.SF, 36.6f * NailScale.SF)
                    .clientTrackingRange(32)
                    .updateInterval(1)
                    .fireImmune()
                    .build("celestia_nail"));

    /** 天钉引导器：只放在创造模式的"战斗用品"栏里，没有合成配方。 */
    public static final RegistryObject<Item> NAIL_CALLER = ITEMS.register("nail_caller",
            () -> new NailCallerItem(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC)));

    /** 地原胚质：对升空悬浮的天钉使用，触发天钉异象（十字光柱）。也只放在创造模式的"战斗用品"栏里。 */
    public static final RegistryObject<Item> EITR = ITEMS.register("eitr",
            () -> new dev.celestianail.item.EitrItem(new Item.Properties().stacksTo(16).rarity(Rarity.EPIC)));

    /** 《日月前事》：渊下宫的石板书，只在战利品箱里随机出现（sunmoon 包）。读它、在聊天里念它，有小概率招来天钉。 */
    public static final RegistryObject<Item> SUN_MOON_SLATE = ITEMS.register("before_sun_and_moon",
            () -> new dev.celestianail.item.SunMoonSlateItem(new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));

    @SuppressWarnings("removal")
    public CelestiaNailMod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        ENTITIES.register(modBus);
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        EFFECTS.register(modBus);
        NailSounds.SOUNDS.register(modBus);
        dev.celestianail.sunmoon.SunMoonLoot.SERIALIZERS.register(modBus);
        modBus.addListener(this::commonSetup);
        modBus.addListener(this::buildCreativeTabs);
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        // 设置（2026-11-22）：玩法设置 COMMON（以服务器为准），画面设置 CLIENT；客户端在模组列表里登记"配置"按钮
        net.minecraftforge.fml.ModLoadingContext.get().registerConfig(net.minecraftforge.fml.config.ModConfig.Type.COMMON, NailConfig.COMMON_SPEC);
        net.minecraftforge.fml.ModLoadingContext.get().registerConfig(net.minecraftforge.fml.config.ModConfig.Type.CLIENT, NailConfig.CLIENT_SPEC);
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                () -> dev.celestianail.client.config.NailConfigScreen::registerConfigButton);
        LOG.info("Celestia Nail loading");
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(NailNetwork::register);
    }

    private void buildCreativeTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.COMBAT) {
            event.accept(NAIL_CALLER);
            event.accept(EITR);
        }
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(SUN_MOON_SLATE);
        }
        if (event.getTabKey() == CreativeModeTabs.NATURAL_BLOCKS) {
            event.accept(SANCTIFIED_SAND_ITEM);
            event.accept(SANCTIFIED_STONE_ITEM);
            event.accept(SANCTIFIED_SALT_ITEM);
            event.accept(SANCTIFIED_LOG_ITEM);
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        NailCommand.register(event.getDispatcher());
        dev.celestianail.command.MachineCommand.register(event.getDispatcher());
        dev.celestianail.command.SunMoonCommand.register(event.getDispatcher());
    }

    @SuppressWarnings("removal")
    public static ResourceLocation id(String path) {
        return new ResourceLocation(MODID, path);
    }
}

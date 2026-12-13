package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.render.CelestiaNailRenderer;
import dev.celestianail.client.render.NailModels;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() { }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CelestiaNailMod.CELESTIA_NAIL.get(), CelestiaNailRenderer::new);
    }

    @SubscribeEvent
    public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(NailModels.INSTANCE);
    }

    /** 替换主世界的光照效果（和原版一样，只多了闪光照明，见 ClientFlashLight）。 */
    @SubscribeEvent
    public static void registerDimensionEffects(net.minecraftforge.client.event.RegisterDimensionSpecialEffectsEvent event) {
        event.register(net.minecraft.world.level.dimension.BuiltinDimensionTypes.OVERWORLD_EFFECTS, new ClientFlashLight.OverworldWithFlash());
    }

    /** 圣土化外圈的草、树叶褪色（替换原版的草 / 树叶染色，见 SanctifiedAmbience）。 */
    @SubscribeEvent
    public static void registerBlockColors(net.minecraftforge.client.event.RegisterColorHandlersEvent.Block event) {
        SanctifiedAmbience.registerColors(event);
    }

    /** 圣土化的透镜着色器（assets/celestianail/shaders/core/sanct_lens.*）。 */
    @SubscribeEvent
    public static void registerShaders(net.minecraftforge.client.event.RegisterShadersEvent event) throws java.io.IOException {
        dev.celestianail.client.render.Strike73Effects.registerShaders(event);
        event.registerShader(new net.minecraft.client.renderer.ShaderInstance(event.getResourceProvider(), CelestiaNailMod.id("sanct_lens"),
                com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX), s -> SanctifiedOverlay.lensShader = s);
        // 灾变的烟尘着色器（storm.*）：龙卷风的漏斗云、云盘、沙尘 / 雪幕 / 雾海
        event.registerShader(new net.minecraft.client.renderer.ShaderInstance(event.getResourceProvider(), CelestiaNailMod.id("storm"),
                com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX_COLOR), s -> DisasterClient.stormShader = s);
        // 云团贴片的着色器（storm_puff.*）：龙卷风的漏斗、云盖、沙尘、雪雾、雾团
        event.registerShader(new net.minecraft.client.renderer.ShaderInstance(event.getResourceProvider(), CelestiaNailMod.id("storm_puff"),
                com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX_COLOR), s -> DisasterClient.puffShader = s);
    }

    /** 装了超视距模组（Distant Horizons）时接上兼容（DhCompat 引用了 DH 的类，没装时不能碰）。 */
    @SubscribeEvent
    public static void clientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        if (net.minecraftforge.fml.ModList.get().isLoaded("distanthorizons"))
            event.enqueueWork(dev.celestianail.client.compat.DhCompat::init);
    }

    @SubscribeEvent
    public static void registerOverlays(RegisterGuiOverlaysEvent event) {
        event.registerAboveAll("strike_countdown", CountdownOverlay.OVERLAY);
        event.registerAboveAll("strike_impact", ClientImpactFx.OVERLAY);
        event.registerAboveAll("strike73_impact", ClientStrike73.OVERLAY);
        event.registerAboveAll("descent_shatter", DescentFx.OVERLAY);
        // 圣土化：透镜折射在所有界面之前（只扭曲世界画面）；彩虹弧、闪光、提示在原版暗角之上、快捷栏和血条之下
        event.registerBelowAll("sanctified_lens", SanctifiedOverlay.LENS);
        event.registerAbove(net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.VIGNETTE.id(), "sanctified", SanctifiedOverlay.OVERLAY);
    }
}

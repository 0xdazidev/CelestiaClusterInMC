package dev.celestianail.client.compat;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiFogFalloff;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeFogRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiMutableFogRenderParam;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.DisasterClient;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;

/**
 * 超视距模组（Distant Horizons）兼容（2026-11-14）。这个类直接引用 DH 的类，只在装了 DH 时由 ClientSetup 调用。
 * <ul>
 * <li>灾变的雾（大雾能见度 21 格、暴风雪 34 格、沙尘暴）原本只作用于原版区块，DH 画的远景地形不吃原版雾，会在浓雾里清清楚楚地露出来；
 *     这里在 DH 画远景之前把它的雾改成和我们一样的起止距离和颜色。</li>
 * <li>DH 默认在 FogRenderer.setupFog 返回时把原版雾推到无穷远（让近处区块和远景无缝衔接），这会把我们在 RenderFog 事件里设的雾冲掉；
 *     所以镜头在灾变的雾里时临时让 DH 保留原版雾（直接改它的配置项、不写回配置文件），出来以后还原。</li>
 * </ul>
 */
public final class DhCompat {
    private static boolean vanillaFogForced;

    private DhCompat() { }

    public static void init() {
        DhApi.events.bind(DhApiBeforeFogRenderEvent.class, new DhApiBeforeFogRenderEvent() {
            @Override
            public void beforeRender(DhApiCancelableEventParam<DhApiBeforeFogRenderEvent.EventParam> event) {
                if (!DisasterClient.dhFogActive) return;
                float vd = Math.max(16f, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16f);
                float[] c = DisasterClient.fogColor;
                DhApiMutableFogRenderParam p = event.value.getFogRenderParam();
                p.setFogColor(new java.awt.Color(clamp(c[0]), clamp(c[1]), clamp(c[2])));
                p.setFarFogFalloff(EDhApiFogFalloff.LINEAR);
                p.setFarFogStartPercent(DisasterClient.dhFogNear / vd);
                p.setFarFogEndPercent(DisasterClient.dhFogFar / vd);
                p.setFarFogMinThickness(0f);
                p.setFarFogMaxThickness(1f);
                p.setFarFogDensity(1f);
            }
        });
        MinecraftForge.EVENT_BUS.addListener(DhCompat::onClientTick);
        CelestiaNailMod.LOG.info("Distant Horizons compat enabled (fog bridge)");
    }

    private static float clamp(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }

    /** 进雾前 DH 自己的"原版雾"设置，出雾后还原。 */
    private static Boolean savedVanillaFog;

    /**
     * DH 的 enableVanillaFog 不接受 API 覆盖（API 调用会记下值，但 get() 不用它，2026-11-14 实测雾照样被关掉），
     * 所以直接改它的配置项，用 setWithoutSaving 不写回配置文件。
     */
    private static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        boolean want = DisasterClient.dhFogActive;
        if (want == vanillaFogForced) return;
        try {
            var entry = com.seibel.distanthorizons.core.config.Config.Client.Advanced.Graphics.Fog.enableVanillaFog;
            if (want) {
                if (savedVanillaFog == null) savedVanillaFog = entry.get();
                entry.setWithoutSaving(true);
            } else if (savedVanillaFog != null) {
                entry.setWithoutSaving(savedVanillaFog);
                savedVanillaFog = null;
            }
            vanillaFogForced = want;
            CelestiaNailMod.LOG.info("DH vanilla fog {} (now {})", want ? "kept on for disaster fog" : "restored", entry.get());
        } catch (RuntimeException | LinkageError ex) {
            CelestiaNailMod.LOG.warn("DH fog override failed", ex);
            vanillaFogForced = want;
        }
    }
}

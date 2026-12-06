package dev.celestianail.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientAttention;
import dev.celestianail.network.AttentionSyncPacket;
import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 天理注视着的工地上方的星（预警只用世界里看得见的东西，不加 Boss 栏、不提示还剩多久）：
 * 挂在工地正上方、天钉释放的高度（地表 + 1550），画法和打击时的星芒一样（StrikeFxRenderer.renderFlash），只是小得多、淡得多。
 * <ul>
 * <li>注视（30%–70%）：很淡的一颗，只有夜里看得见，慢慢变亮一点；</li>
 * <li>锁定（70%–100%）：亮起来，白天也看得见，带一点放射光；</li>
 * <li>降临（最后 60 秒）：越闪越亮、越闪越快，越来越大，接上打击开始时弹出来的星芒。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class AttentionRenderer {
    private static final double SC = dev.celestianail.NailScale.S;

    private AttentionRenderer() { }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || ClientAttention.sites().isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || level.dimension() != Level.OVERWORLD) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        PoseStack ps = event.getPoseStack();
        float pt = event.getPartialTick();
        double now = level.getGameTime() + pt;
        double night = StrikeTimeline.clamp01((1.0 - level.getSkyDarken(pt)) / 0.8);
        StrikeFxRenderer.beginAdditive();
        for (AttentionSyncPacket.Site s : ClientAttention.sites()) {
            StrikeTimeline.Flash f = flash(s, now, night);
            if (f != null) StrikeFxRenderer.renderFlash(ps, cam, cp, ClientAttention.starPos(level, s), f);
        }
        StrikeFxRenderer.endAdditive();
    }

    /** 这颗星此刻的样子；看不见返回 null。尺寸以打击开始时的星芒（160 × S）为 1。 */
    static StrikeTimeline.Flash flash(AttentionSyncPacket.Site s, double now, double night) {
        double base = 160.0 * SC, glowBase = 75.0 * SC, raysBase = 130.0 * SC;
        double sec = now / 20.0;
        double phase = (Double.doubleToLongBits(s.x() * 31 + s.z()) & 0xffff) / 1000.0;
        double twinkle = 1 + 0.06 * Math.sin(sec * 1.3 + phase) + 0.04 * Math.sin(sec * 3.1 + phase * 2);
        float rot = (float) (0.04 * Math.sin(sec * 0.4 + phase));
        double star, size, glow, rays;
        if (s.descending()) {
            double q = StrikeTimeline.clamp01((now - s.start()) / Math.max(1.0, s.fireAt() - s.start()));
            double hz = 0.4 + 3.6 * q * q;                                              // 越闪越快
            double flick = 0.5 + 0.5 * Math.sin(2 * Math.PI * hz * (now - s.start()) / 20.0);
            star = (0.55 + 0.35 * q) * (0.7 + 0.3 * flick);
            size = (0.5 + 0.4 * q) * (0.94 + 0.1 * flick);
            glow = (0.4 + 0.45 * q) * (0.75 + 0.25 * flick);
            rays = 0.15 + 0.25 * q;
        } else if (s.attention() >= 0.7f) {
            double p = StrikeTimeline.clamp01((s.attention() - 0.7) / 0.3);
            double vis = 0.55 + 0.45 * night;
            star = vis * (0.4 + 0.25 * p) * twinkle;
            size = (0.38 + 0.1 * p) * twinkle;
            glow = vis * (0.28 + 0.2 * p);
            rays = vis * (0.08 + 0.1 * p);
        } else {
            if (night <= 0.02) return null;
            double p = StrikeTimeline.clamp01((s.attention() - 0.3) / 0.4);
            star = night * (0.2 + 0.18 * p) * twinkle;
            size = (0.26 + 0.08 * p) * twinkle;
            glow = night * (0.1 + 0.1 * p);
            rays = 0;
        }
        return new StrikeTimeline.Flash((float) star, base * size, rot, (float) glow, glowBase * size,
                (float) rays, raysBase * size, (float) (sec * 0.05), 0f, 0);
    }
}

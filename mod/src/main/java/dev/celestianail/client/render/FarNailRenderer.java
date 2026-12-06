package dev.celestianail.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientNails;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 远处的天钉替身：实体没被画出来（离得太远，服务器没同步给这个玩家；或者超出渲染距离）时，按天钉登记表（ClientNails）画。
 * <p>
 * 画法和实体一样（同一套模型、裂纹、碎片环，位置按同一条升空 / 悬浮曲线算），另外：
 * 离得比远裁剪面还远时整组挪近、同比缩小（屏幕上大小不变）；换掉原版地形雾，按真实距离给一点大气雾；
 * 那边的区块客户端没加载、查不到光照，所以光照固定为露天（天空光 15），外壳的方块光和近处一样封顶 9。
 * 在实体画完之后、异象的深度备份之前画（优先级 HIGH）：替身也会挡住十字光柱的下段，和近处一致。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class FarNailRenderer {
    private FarNailRenderer() { }

    /** 这一帧实体渲染器已经画过的天钉（不再画替身）。 */
    private static final Set<UUID> RENDERED = new HashSet<>();

    static void markRendered(UUID id) {
        RENDERED.add(id);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null || ClientNails.all().isEmpty()) return;
            Vec3 cp = event.getCamera().getPosition();
            float pt = event.getPartialTick();
            for (NailRegistry.Entry e : ClientNails.all()) {
                // 埋在地下空腔里的天钉远处不画替身：替身不做深度遮挡，隔着地形也会被看见（十字光柱照样按登记表画）
                if (e.underground()) continue;
                if (!RENDERED.contains(e.id())) render(mc, level, event.getPoseStack(), cp, pt, e);
            }
        } finally {
            RENDERED.clear();
        }
    }

    private static void render(Minecraft mc, ClientLevel level, PoseStack ps, Vec3 cp, float pt, NailRegistry.Entry e) {
        double tip = ClientNails.tipY(e, level, pt);
        double riseT = ClientNails.riseSeconds(e, level, pt);
        boolean active = e.state() == CelestiaNailEntity.STATE_RISING || e.state() == CelestiaNailEntity.STATE_HOVERING;
        Vec3 d = new Vec3(e.x(), tip, e.z()).subtract(cp);
        Vec3 center = d.add(0, 18 * dev.celestianail.NailScale.S, 0);
        NailModels models = NailModels.atDistance(center.length());
        if (!models.ready()) return;
        double maxD = Math.max(64.0, mc.gameRenderer.getDepthFar() * 0.4);
        double k = Math.min(1.0, maxD / Math.max(1e-3, center.length()));
        float[] fog = StrikeFxRenderer.pushHaze(center, k);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        int shellLight = LightTexture.pack(CelestiaNailRenderer.SHELL_BLOCK_LIGHT_MAX, 15);

        ps.pushPose();
        ps.translate(d.x * k, d.y * k, d.z * k);
        ps.scale((float) k, (float) k, (float) k);

        ps.pushPose();
        ps.mulPose(Axis.YP.rotationDegrees(-e.yaw()));
        CelestiaNailRenderer.toModelSpace(ps);
        switch (e.form()) {
            case CelestiaNailEntity.FORM_BROKEN -> {
                models.broken().render(ps, buffers, shellLight);
                if (active) models.broken().renderGlow(ps, buffers, (float) Math.min(0.6, Math.max(0, riseT) / 5.0));
                if (e.hasAnomaly()) CelestiaNailRenderer.renderCracks(models.broken(), ps, buffers, ClientNails.anomalySeconds(e, level, pt), shellLight);
            }
            case CelestiaNailEntity.FORM_REASSEMBLED -> {
                models.broken().render(ps, buffers, shellLight);
                for (NailModels.Part frag : models.fragments()) {
                    ps.pushPose();
                    ps.translate(frag.home().x(), frag.home().y(), frag.home().z());
                    frag.render(ps, buffers, shellLight);
                    ps.popPose();
                }
            }
            default -> models.complete().render(ps, buffers, shellLight);
        }
        ps.popPose();

        if (e.form() == CelestiaNailEntity.FORM_BROKEN && (active || e.crater())) {
            double global = (level.getGameTime() % 2_400_000L + pt) / 20.0;
            CelestiaNailRenderer.renderRing(e.id(), e.palette(), level, e.groundY(), e.site(), models, ps, buffers,
                    global, e.x(), tip, e.z(), tip, riseT, LightTexture.pack(0, 15), e.yaw());
        }
        ps.popPose();
        buffers.endBatch();
        StrikeFxRenderer.popHaze(fog);
    }
}

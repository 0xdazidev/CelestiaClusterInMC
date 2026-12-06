package dev.celestianail.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailGlow;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 晶体辉光：在蓝色晶体处叠几层面向镜头的蓝色柔光（加色混合），让晶体看起来在向外发光。
 * <p>
 * 贴片挪到天钉背后，在云和天气都画完之后画：天钉自己的深度挡住中间，只从轮廓周围透出光晕，
 * 不会叠在晶体上（叠上去蓝色通道先饱和、绿色继续涨，晶体就发青了），也不会和弯角相交切出硬边；
 * 后画的云、水面也不会把辉光盖掉一块。
 * 夜里最明显，白天压低；埋在土里的那段（坑底的尖端）不画；轻微的呼吸起伏；升空时随晶体一起变亮。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class NailGlowRenderer {
    /**
     * 长尾的柔光（tools/textures/make_crystal_glow.py）。亮度预乘在灰度里、alpha 恒为 1：
     * 原版着色器会丢弃 alpha < 0.1 的像素，柔光外圈放在 alpha 里会被切出一道硬边。所以强度乘进顶点颜色，顶点 alpha 给 1。
     */
    private static final ResourceLocation GLOW = CelestiaNailMod.id("textures/fx/crystal_glow.png");
    /** 系统蓝 #007AFF 的辉光色（稍微提一点红绿，避免看起来发紫）。 */
    private static final float R = 0.10f, G = 0.48f, B = 1.0f;

    private NailGlowRenderer() { }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        // 原版画云和天气之前已经把镜头旋转乘进了 RenderSystem 的模型视图矩阵，这一阶段再用事件给的 PoseStack 会转两次，
        // 所以用单位矩阵，顶点只减去镜头位置
        PoseStack ps = new PoseStack();
        float pt = event.getPartialTick();
        boolean begun = false;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof CelestiaNailEntity nail)) continue;
            if (!dispatcher.shouldRender(nail, event.getFrustum(), cp.x, cp.y, cp.z)) continue;
            if (!begun) {
                StrikeFxRenderer.beginAdditive();
                begun = true;
            }
            render(ps, cam, cp, level, nail, pt);
        }
        if (begun) StrikeFxRenderer.endAdditive();
    }

    /**
     * 竖轴对齐天钉轴线的贴片：横轴垂直于视线、竖轴是世界竖直方向在屏幕平面上的投影。
     * 视线越接近竖直（从正下方看悬浮的天钉），竖向越短，最后退化成半径为 sizeX 的圆。
     */
    private static void axisBillboard(PoseStack ps, Vec3 cp, Vec3 world, double sx, double sy, float a) {
        Vec3 d = world.subtract(cp);
        double dist = d.length();
        if (dist < 1e-3) return;
        Vec3 v = d.scale(1 / dist);
        Vec3 up = new Vec3(0, 1, 0).subtract(v.scale(v.y));     // 竖直方向去掉沿视线的分量
        double len = up.length();
        Vec3 side;
        if (len < 1e-3) {
            up = new Vec3(0, 0, 1);
            side = new Vec3(1, 0, 0);
        } else {
            up = up.scale(1 / len);
            side = up.cross(v).normalize();
        }
        double syEff = sx + (sy - sx) * len;
        org.joml.Vector3f ax = new org.joml.Vector3f((float) (side.x * sx), (float) (side.y * sx), (float) (side.z * sx));
        org.joml.Vector3f ay = new org.joml.Vector3f((float) (up.x * syEff), (float) (up.y * syEff), (float) (up.z * syEff));
        StrikeFxRenderer.quad(ps, GLOW, (float) d.x, (float) d.y, (float) d.z, ax, ay, R * a, G * a, B * a, 1f);
    }

    private static void render(PoseStack ps, Camera cam, Vec3 cp, ClientLevel level, CelestiaNailEntity nail, float pt) {
        double x = Mth.lerp(pt, nail.xo, nail.getX()), z = Mth.lerp(pt, nail.zo, nail.getZ());
        double tip = CelestiaNailRenderer.tipY(nail, pt);
        int state = nail.getState();
        boolean active = state == CelestiaNailEntity.STATE_RISING || state == CelestiaNailEntity.STATE_HOVERING;
        double riseT = CelestiaNailRenderer.riseSeconds(nail, pt);
        float strength = 1f + (active ? (float) Math.min(0.6, Math.max(0, riseT) / 5.0) : 0f);   // 和晶体的 renderGlow 同步
        boolean complete = nail.getForm() == CelestiaNailEntity.FORM_COMPLETE;
        // 白天 0、夜里 1：白天辉光压到 35%，夜里全开
        float night = Mth.clamp((1f - level.getSkyDarken(pt)) / 0.8f, 0f, 1f);
        float dayK = 0.35f + 0.65f * night;
        double seconds = (level.getGameTime() % 2_400_000L + pt) / 20.0;
        double phase = (nail.getUUID().getLeastSignificantBits() & 0xffff) / 10000.0;
        float breathe = (float) (0.9 + 0.1 * Math.sin(seconds * Math.PI * 2 / 3.6 + phase));
        for (NailGlow.Halo h : NailGlow.HALOS) {
            if (h.completeOnly() && !complete) continue;
            Vec3 c = new Vec3(x, tip + h.y(), z);
            BlockPos bp = BlockPos.containing(c);
            if (level.getBlockState(bp).isSolidRender(level, bp)) continue;   // 埋在土里
            Vec3 toCam = cp.subtract(c);
            double dist = toCam.length();
            if (dist < 1e-3) continue;
            // 挪到天钉背后；挪远了屏幕上会变小，按距离比放大回来
            Vec3 at = c.subtract(toCam.scale(h.back() / dist));
            double k = (dist + h.back()) / dist;
            // 远处淡出（加色贴片不受雾影响，太远了会显得比天钉本身还亮）
            float far = (float) Mth.clamp(1 - (dist - 160) / 240, 0, 1);
            float a = Math.min(1f, h.alpha() * strength * dayK * breathe * far);
            if (a > 0.002f) axisBillboard(ps, cp, at, h.sizeX() * k, h.sizeY() * k, a);
        }
    }
}

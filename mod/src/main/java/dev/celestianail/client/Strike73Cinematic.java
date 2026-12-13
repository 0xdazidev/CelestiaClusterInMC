package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import dev.celestianail.strike.Strike73Timeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 7.3 新打击模式实时多机位运镜系统（仅在客户端玩家处于 100% 必死范围内且开启「播放打击动画」时启用）。
 * <p>
 * 纯 Forge 事件 + {@link ObfuscationReflectionHelper} 操作 {@link Camera} 位姿，零 Mixin 风险。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class Strike73Cinematic {
    private static final double IMPACT_DISTANCE = 42.0;
    private static final Method CAM_SET_POS;
    private static final Method CAM_SET_ROT;
    private static final Field CAM_DETACHED;

    static {
        Method sp = null, sr = null;
        Field det = null;
        try {
            sp = ObfuscationReflectionHelper.findMethod(Camera.class, "m_90584_", double.class, double.class, double.class);
            sr = ObfuscationReflectionHelper.findMethod(Camera.class, "m_90572_", float.class, float.class);
            det = ObfuscationReflectionHelper.findField(Camera.class, "f_90560_");
        } catch (Throwable t) {
            CelestiaNailMod.LOG.error("Failed to reflect Camera methods for 7.3 cinematic", t);
        }
        CAM_SET_POS = sp;
        CAM_SET_ROT = sr;
        CAM_DETACHED = det;
    }

    private static ClientStrike73.Strike activeStrike;
    private static Vec3 heroOrigin = Vec3.ZERO;
    private static float heroAzimuth;
    private static float bestAzimuth;
    private static double impactCameraY;
    private static double currentFov = 70.0;

    private Strike73Cinematic() { }

    public static boolean isActive() {
        return activeStrike != null;
    }

    public static void start(ClientStrike73.Strike s) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || CAM_SET_POS == null) return;
        activeStrike = s;
        heroOrigin = mc.player.position();
        Vec3 toTarget = s.target().subtract(heroOrigin).multiply(1, 0, 1);
        if (toTarget.lengthSqr() > 1.0) {
            heroAzimuth = (float) Math.atan2(toTarget.z, toTarget.x);
        } else {
            heroAzimuth = (float) Math.toRadians(mc.player.getYRot() + 90.0);
        }
        bestAzimuth = pickBestAzimuth(mc.level, s, heroAzimuth + 2.55f);
        impactCameraY = clearImpactY(mc.level, s.target(), bestAzimuth);
    }

    private static float pickBestAzimuth(ClientLevel level, ClientStrike73.Strike s, float baseAngle) {
        if (level == null) return baseAngle;
        Vec3 target = s.target();
        double pitR = s.power().craterRadius();
        double r1 = pitR * 0.95 + 12.0;
        double r2 = pitR * 1.45 + 30.0;
        float chosen = baseAngle;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < 12; i++) {
            float offset = (float) (i * (Math.PI / 6.0));
            float ang = baseAngle + offset;
            double dx = Math.cos(ang), dz = Math.sin(ang);
            double h1 = groundY(level, target.x + dx * r1, target.z + dz * r1, target.y, Heightmap.Types.MOTION_BLOCKING) - target.y;
            double h2 = groundY(level, target.x + dx * r2, target.z + dz * r2, target.y, Heightmap.Types.MOTION_BLOCKING) - target.y;
            double hm = groundY(level, target.x + dx * (r1 * 0.5), target.z + dz * (r1 * 0.5), target.y, Heightmap.Types.MOTION_BLOCKING) - target.y;
            double angleBias = Math.abs(Math.atan2(Math.sin(ang - baseAngle), Math.cos(ang - baseAngle))) * 0.4;
            double sightlineRise = clearImpactY(level, target, ang) - target.y - 4.5;
            double score = Math.max(0.0, h1) + Math.max(0.0, h2) * 0.8 + Math.max(0.0, hm) * 1.4
                    + sightlineRise * 2.0 + angleBias;
            if (score < bestScore) {
                bestScore = score;
                chosen = ang;
            }
        }
        return chosen;
    }

    public static void stop() {
        activeStrike = null;
    }

    /** 电影宽银幕黑边透明度 0..1。 */
    public static float letterboxAlpha(float pt) {
        if (activeStrike == null) return 0f;
        double portalT = activeStrike.portalSeconds(pt);
        double total = activeStrike.seconds(pt);
        double in = Strike73Timeline.clamp01(total / 0.25);
        double out = 1.0 - Strike73Timeline.clamp01((portalT - (Strike73Timeline.CINEMATIC_END_T - 0.35)) / 0.35);
        return (float) (in * out);
    }

    private static double groundY(ClientLevel level, double x, double z, double fallback, Heightmap.Types type) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) return fallback;
        int h = level.getHeight(type, bx, bz);
        return h > level.getMinBuildHeight() + 1 ? h : fallback;
    }

    private static Vec3 safeCamPos(ClientLevel level, double x, double desiredY, double z, double fallbackGround,
                                   Heightmap.Types type, double clearance) {
        double g = groundY(level, x, z, fallbackGround, type);
        double y = Math.max(desiredY, g + clearance);
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (level.hasChunk(bx >> 4, bz >> 4)) {
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 24; i++) {
                int by = (int) Math.floor(y);
                var st0 = level.getBlockState(pos.set(bx, by, bz));
                var st1 = level.getBlockState(pos.set(bx, by + 1, bz));
                if (!st0.blocksMotion() && !st1.blocksMotion()
                        && !st0.is(net.minecraft.tags.BlockTags.LEAVES) && !st1.is(net.minecraft.tags.BlockTags.LEAVES)) {
                    break;
                }
                y += 1.0;
            }
        }
        return new Vec3(x, y, z);
    }

    private static double clearImpactY(ClientLevel level, Vec3 target, double azimuth) {
        double y = target.y + 4.5;
        if (level == null) return y;
        double dx = Math.cos(azimuth) * IMPACT_DISTANCE;
        double dz = Math.sin(azimuth) * IMPACT_DISTANCE;
        double contactY = target.y + 10.0;
        // 提前量出落点前方的树冠高度，挖坑时保持视线稳定，不依赖区块网格重建的进度。
        for (int sample = 9; sample <= 24; sample++) {
            double fraction = sample / 24.0;
            double top = groundY(level, target.x + dx * fraction, target.z + dz * fraction, target.y,
                    Heightmap.Types.MOTION_BLOCKING);
            y = Math.max(y, contactY + (top + 2.0 - contactY) / fraction);
        }
        return y;
    }

    private record Shot(Vec3 pos, float yaw, float pitch, float roll, double fov) { }

    private static Shot computeShot(ClientLevel level, ClientStrike73.Strike s, float pt) {
        Minecraft mc = Minecraft.getInstance();
        double t = s.seconds(pt);
        double portalT = s.portalSeconds(pt);
        Vec3 target = s.target();
        Vec3 portal = target.add(0, Strike73Timeline.PORTAL_ALTITUDE, 0);
        double pitR = s.power().craterRadius();

        double dirX = Math.cos(bestAzimuth), dirZ = Math.sin(bestAzimuth);

        // 机位 1：本地玩家就是施法者时，前 0.85s 展示抬手召唤与光矛冲天
        boolean isCaster = s.hasCaster() && mc.player != null && mc.player.getUUID().equals(s.casterUuid());
        if (isCaster && t < Strike73Timeline.LAUNCH_SECONDS) {
            double u = Strike73Timeline.clamp01(t / Strike73Timeline.LAUNCH_SECONDS);
            double yawRad = Math.toRadians(s.castYaw() + 90.0);
            double camA = yawRad + 0.62;
            Vec3 cPos = s.castPos().add(Math.cos(camA) * 3.6, -0.45 + 0.35 * u, Math.sin(camA) * 3.6);
            cPos = safeCamPos(level, cPos.x, cPos.y, cPos.z, mc.player.getY(), Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 1.1);
            Vec3 handFocus = s.castPos().add(0, 0.35, 0);
            Vec3 lookAt;
            if (u < 0.38) {
                lookAt = handFocus;
            } else {
                double spearT = Strike73Timeline.clamp01((t - 0.10) / (Strike73Timeline.LAUNCH_SECONDS - 0.10));
                Vec3 spearHead = s.castPos().lerp(portal, Math.pow(spearT, 0.72));
                double upTrack = Strike73Timeline.smooth((u - 0.38) / 0.62);
                lookAt = handFocus.lerp(spearHead, upTrack * 0.62);
            }
            return aimAt(cPos, lookAt, -3.0f * (float) (1.0 - u), 66.0 - 6.0 * u);
        }

        // 蓄势后半段一镜下摇，云洞沿画面上移，露出地平线。
        double skyRadius = pitR * 0.95 + 34.0;
        double tilt = Strike73Timeline.smooth((portalT - 1.23) / 1.82);
        double fallProgress = Strike73Timeline.clamp01((portalT - Strike73Timeline.FALL_START_T) / Strike73Timeline.FALL_DURATION);
        double advance = Strike73Timeline.smooth((fallProgress - 0.91) / 0.09);
        double after = Math.max(0.0, portalT - Strike73Timeline.IMPACT_PORTAL_T);
        double reveal = Strike73Timeline.smooth((after - 1.17) / 0.81);
        double range = Mth.lerp(advance, skyRadius + 56.0 * tilt - 14.0 * fallProgress, IMPACT_DISTANCE) + 27.0 * reveal;
        double shock = Math.sin(after * 54.0) * Math.exp(-after * 5.8);
        double cameraY = Mth.lerp(advance, target.y + 16.0, impactCameraY) + 17.0 * reveal + shock * 0.38;
        Vec3 cPos = safeCamPos(level, target.x + dirX * range, cameraY,
                target.z + dirZ * range, target.y, Heightmap.Types.MOTION_BLOCKING, 1.7);

        double groundAngle = Math.atan2(target.y - cPos.y, range);
        double skyAngle = Math.atan2(portal.y - cPos.y, range);
        double tipAngle = Math.atan2(target.y + Strike73Timeline.altitude(portalT) + 14.0 - cPos.y, range);
        double closeAngle = Math.atan2(target.y + 14.0 + 8.0 * reveal - cPos.y, range);
        // 穿云时保持地平线，触地才切低机位，避免镜头一直追着尖端。
        double middle = Mth.lerp(tilt, skyAngle - 0.11, (skyAngle + groundAngle) * 0.5);
        double angle = Mth.lerp(advance, middle, closeAngle);
        double half = (skyAngle - groundAngle) * 0.5 + 0.068;
        double wide = Math.toDegrees(2.0 * Math.atan(Math.tan(half) / 0.83));
        double fov = Mth.lerp(advance, Mth.lerp(tilt, 57.0, Mth.clamp(wide, 60.0, 105.0)), 60.0);
        angle = Math.max(angle, tipAngle - Math.atan(0.78 * Math.tan(Math.toRadians(fov * 0.5))));
        Vec3 lookAt = target.add(0, cPos.y - target.y + range * Math.tan(angle), 0);
        return aimAt(cPos, lookAt, (float) (shock * 0.90), fov + 6.0 * reveal);
    }

    private static Shot aimAt(Vec3 from, Vec3 to, float roll, double fov) {
        Vec3 d = to.subtract(from);
        double horiz = Math.hypot(d.x, d.z);
        float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(d.y, Math.max(1e-4, horiz))));
        return new Shot(from, yaw, pitch, roll, fov);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (activeStrike == null) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || activeStrike.portalSeconds((float) event.getPartialTick()) >= Strike73Timeline.CINEMATIC_END_T) {
            stop();
            return;
        }
        Shot shot = computeShot(level, activeStrike, (float) event.getPartialTick());
        currentFov = shot.fov();
        try {
            if (CAM_DETACHED != null) CAM_DETACHED.setBoolean(event.getCamera(), true);
            if (CAM_SET_POS != null) CAM_SET_POS.invoke(event.getCamera(), shot.pos().x, shot.pos().y, shot.pos().z);
            event.setYaw(shot.yaw());
            event.setPitch(shot.pitch());
            event.setRoll(shot.roll());
            if (CAM_SET_ROT != null) CAM_SET_ROT.invoke(event.getCamera(), shot.yaw(), shot.pitch());
        } catch (Throwable t) {
            CelestiaNailMod.LOG.error("7.3 cinematic camera failed", t);
            stop();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onCameraAnglesPost(ViewportEvent.ComputeCameraAngles event) {
        if (activeStrike == null || CAM_SET_ROT == null) return;
        try {
            CAM_SET_ROT.invoke(event.getCamera(), event.getYaw(), event.getPitch());
        } catch (Throwable ignored) { }
    }

    @SubscribeEvent
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        if (activeStrike != null) event.setFOV(currentFov);
    }

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        if (activeStrike != null) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onBlockScreenEffect(net.minecraftforge.client.event.RenderBlockScreenEffectEvent event) {
        if (activeStrike != null) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void onRenderOverlayPre(RenderGuiOverlayEvent.Pre event) {
        if (activeStrike == null) return;
        if (!event.getOverlay().id().getNamespace().equals(CelestiaNailMod.MODID)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (activeStrike == null) return;
        var in = event.getInput();
        in.forwardImpulse = 0f;
        in.leftImpulse = 0f;
        in.up = false;
        in.down = false;
        in.left = false;
        in.right = false;
        in.jumping = false;
        in.shiftKeyDown = false;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || activeStrike == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || activeStrike.portalSeconds(0) >= Strike73Timeline.CINEMATIC_END_T) {
            stop();
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        stop();
    }
}

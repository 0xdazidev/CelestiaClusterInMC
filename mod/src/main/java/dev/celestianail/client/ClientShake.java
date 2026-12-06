package dev.celestianail.client;

import dev.celestianail.CelestiaNailMod;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/** 震屏：多个来源叠加（命中冲击波、天钉升空），各自指数衰减。 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class ClientShake {
    private record Shake(long startGameTime, double amp, double duration, double decay) { }

    private static final List<Shake> ACTIVE = new ArrayList<>();

    private ClientShake() { }

    public static void add(double amp, double duration, double decay) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || amp < 0.01) return;
        ACTIVE.add(new Shake(mc.level.getGameTime(), amp, duration, decay));
    }

    /** 按相机到震源的距离衰减：range 之外不震。 */
    public static void addNear(Vec3 source, double maxAmp, double range, double duration, double decay) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        double d = mc.gameRenderer.getMainCamera().getPosition().distanceTo(source);
        add(maxAmp * Math.max(0, 1 - d / range), duration, decay);
    }

    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        double now = mc.level.getGameTime() + event.getPartialTick();
        double yaw = 0, pitch = 0, roll = 0;
        for (Shake s : ACTIVE) {
            double age = (now - s.startGameTime()) / 20.0;
            if (age < 0 || age > s.duration()) continue;
            double a = s.amp() * Math.exp(-age * s.decay()) * (1 - age / s.duration());
            yaw += a * (Math.sin(age * 41.0) * 0.6 + Math.sin(age * 23.0 + 1.3) * 0.4);
            pitch += a * (Math.sin(age * 37.0 + 0.7) * 0.6 + Math.sin(age * 19.0 + 2.1) * 0.4);
            roll += a * 0.5 * Math.sin(age * 29.0 + 0.4);
        }
        event.setYaw((float) (event.getYaw() + yaw));
        event.setPitch((float) (event.getPitch() + pitch));
        event.setRoll((float) (event.getRoll() + roll));
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) { ACTIVE.clear(); return; }
        long now = mc.level.getGameTime();
        ACTIVE.removeIf(s -> (now - s.startGameTime()) / 20.0 > s.duration());
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ACTIVE.clear();
    }
}

package dev.celestianail.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailSounds;
import dev.celestianail.client.render.SanctifiedZoneRenderer;
import dev.celestianail.disaster.Disaster;
import dev.celestianail.disaster.Tornado;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * 灾变在镜头这边的样子（客户端）：站在极端天气里看到、听到、感觉到的东西。远处看到的龙卷风、云盘、雪幕、雾海在 StormRenderer。
 * <ul>
 *   <li><b>雾和天色</b>：按镜头处的天气强度（再乘"露天程度"：进了洞、进了屋就淡下去）把雾拉近、换成天气的颜色——沙尘暴是卷起来的土 / 沙的颜色，
 *       暴风雪是灰白，大雾是偏冷的灰；天空也蒙上同样颜色的一层（大雾留一点缝，能隐约看见日月在天上乱转）；露天的地面整体暗一些；</li>
 *   <li><b>满天的颗粒</b>：镜头周围一个随镜头走的盒子里，沙尘暴是顺着风横着飞的沙粒，暴风雪是斜着砸下来的雪片（拉成短线，像被风扯着），
 *       都顺着风的方向飘、头顶有遮挡的地方没有；再叠几十团很淡的、跟着风跑的絮状烟尘 / 雪雾 / 雾气，让雾有远近层次；</li>
 *   <li><b>声音</b>：大风（暴风雪音调高一些）、靠近龙卷风时的隆隆轰鸣、浓雾里的低鸣；</li>
 *   <li><b>风推人</b>：龙卷风的横向风力在这里加到玩家自己的速度上（移动是客户端说了算，这样最顺），往上托的力是服务器给的「飘浮」；</li>
 *   <li><b>卷起来的土色</b>：每 2 秒在龙卷风脚下取 48 个地面方块，按"能被风卷起来多少"加权平均出尘土的颜色——沙子最容易卷（土黄）、
 *       红沙（橙红）、雪（白）、水（白色水雾）、泥土（褐色，草方块也算泥土：卷起来的是土不是草）、石头几乎卷不起来。
 *       所以草原上是灰白的漏斗云、底下一圈褐色的土，沙漠化以后慢慢变成土黄色。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class DisasterClient {
    private DisasterClient() { }

    /** 烟尘着色器（assets/celestianail/shaders/core/storm.*）和噪声贴图。 */
    public static ShaderInstance stormShader;
    public static final ResourceLocation NOISE = CelestiaNailMod.id("textures/fx/storm_noise.png");
    /** 云团贴片的着色器（storm_puff.*）和贴图（2×2 四种云团）：StormRenderer 用它们叠出漏斗、云盖、尘土、雾团。 */
    public static ShaderInstance puffShader;
    public static final ResourceLocation PUFF = CelestiaNailMod.id("textures/fx/storm_puff.png");

    // ---- 每 tick 更新的状态 ----

    private static Disaster.Zone camZone;
    private static float strength, strengthO, exposure = 1f, exposureO = 1f;
    /** 天气的底色（还没乘昼夜亮度）。 */
    private static final float[] stormColor = {0.7f, 0.7f, 0.7f};
    /** 这一帧最后用的雾色和雾的远端（StormRenderer 画远处的东西时按它雾化）。 */
    public static final float[] fogColor = {0.7f, 0.8f, 1f};
    public static float fogFar = 512f;
    /** 这一帧灾变的雾生效了没有、起止距离（格）：DhCompat 拿去设超视距远景的雾。 */
    public static volatile boolean dhFogActive;
    public static volatile float dhFogNear, dhFogFar;
    /** 每根龙卷风卷起来的尘土：r, g, b, 多少（0–1）。 */
    private static final Map<UUID, float[]> DUST = new HashMap<>();
    /** 每根龙卷风烧得多旺（0–1，平滑）。 */
    private static final Map<UUID, float[]> FIRE = new HashMap<>();
    private static final float[] DEFAULT_DUST = {0.46f, 0.40f, 0.33f, 0.45f};

    public static List<Disaster.Zone> zones(ClientLevel level, float pt) {
        if (!dev.celestianail.client.config.ClientConfigView.getBool(dev.celestianail.NailConfig.option("disaster.enabled"))) return java.util.List.of();
        return Disaster.zones(ClientNails.all(), level.getGameTime() + (double) pt, dev.celestianail.client.config.ClientConfigView.tuning());
    }

    public static float[] dust(UUID id) {
        return DUST.getOrDefault(id, DEFAULT_DUST);
    }

    public static float fire(UUID id) {
        float[] f = FIRE.get(id);
        return f == null ? 0f : f[0];
    }

    /** 地上能被卷起来的沙土有多少：石头地 0，泥土 / 草地约 0.4，沙地 1。沙尘暴有多浓看它。 */
    public static float loose(UUID id) {
        return Mth.clamp((dust(id)[3] - 0.2f) / 0.7f, 0f, 1f);
    }

    /** 调试（自动测试俯视地表用）：不画雾、天空的罩子、云团和颗粒，只看地形被改成了什么样。 */
    public static boolean debugClear;

    private static float cloudLift, cloudLiftO;

    /** 原版云层要抬高多少：龙卷风的漏斗比云层高，白色的云片会横穿漏斗，所以龙卷风成形时把附近的云慢慢抬到它的云盖上面去。 */
    public static float cloudLift(float pt) {
        return Mth.lerp(pt, cloudLiftO, cloudLift);
    }

    /** 镜头处的灾变（没有就是 null）和有效强度（天气强度 × 露天程度）。 */
    public static Disaster.Zone cameraZone() {
        return camZone;
    }

    public static float weight(float pt) {
        if (camZone == null) return 0f;
        float s = Mth.lerp(pt, strengthO, strength), e = Mth.lerp(pt, exposureO, exposure);
        return s * (camZone.type() == Disaster.RIFT ? 0.45f + 0.55f * e : e);
    }

    public static float rawStrength() {
        return strength;
    }

    /** 昼夜亮度 0.1（半夜）–1（白天）。时空错乱改了客户端的时间，这里自然跟着变。 */
    public static float daylight(ClientLevel level, float pt) {
        return 0.10f + 0.90f * Mth.clamp((level.getSkyDarken(pt) - 0.2f) / 0.8f, 0f, 1f);
    }

    /** 任意时刻、雨量下的昼夜亮度（和 daylight 同一个算法：原版 getSkyDarken）。StormRenderer 画"另一个时刻"的碎片用。 */
    public static float daylightAt(double dayTime, float rain, float thunder) {
        double d0 = Mth.frac(dayTime / 24000.0 - 0.25);
        double d1 = 0.5 - Math.cos(d0 * Math.PI) / 2.0;
        float f = (float) (d0 * 2.0 + d1) / 3.0f;
        float f1 = 1.0f - (Mth.cos(f * ((float) Math.PI * 2f)) * 2.0f + 0.2f);
        f1 = 1.0f - Mth.clamp(f1, 0f, 1f);
        f1 *= 1.0f - rain * 5.0f / 16.0f;
        f1 *= 1.0f - thunder * 5.0f / 16.0f;
        float darken = f1 * 0.8f + 0.2f;
        return 0.10f + 0.90f * Mth.clamp((darken - 0.2f) / 0.8f, 0f, 1f);
    }

    /** 大雾在某个昼夜亮度下的雾色（夜里不全黑：留一层发蓝的暗灰）。 */
    public static void riftFog(float day, float[] out) {
        float dim = 0.24f + 0.76f * day, night = 1f - day;
        out[0] = 0.70f * dim * (1f - 0.22f * night);
        out[1] = 0.73f * dim * (1f - 0.10f * night);
        out[2] = 0.77f * dim * (1f + 0.10f * night);
    }

    /** 沙尘暴 / 漏斗云下半截的颜色：灰色的底，掺上卷起来的尘土。 */
    public static void dustColor(UUID id, float mixBoost, float[] out) {
        float[] d = dust(id);
        float k = Mth.clamp(d[3] * mixBoost, 0f, 1f);
        out[0] = Mth.lerp(k, 0.63f, d[0]); out[1] = Mth.lerp(k, 0.62f, d[1]); out[2] = Mth.lerp(k, 0.60f, d[2]);
    }

    // ---- tick ----

    private static int dustTimer;
    private static final Random RND = new Random();

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null) {
            camZone = null; strength = strengthO = 0; DUST.clear(); FIRE.clear();
            cloudLift = cloudLiftO = 0;
            stopSounds();
            return;
        }
        if (mc.isPaused()) return;
        List<Disaster.Zone> zones = zones(level, 0);
        Vec3 cp = mc.gameRenderer.getMainCamera().getPosition();
        Disaster.Zone z = Disaster.strongest(zones, cp.x, cp.z);
        strengthO = strength; exposureO = exposure;
        float target = z == null ? 0f : (float) z.strength(cp.x, cp.z);
        if (z != null) camZone = z;
        strength += (target - strength) * 0.08f;
        if (z == null && strength < 0.004f) { strength = 0; camZone = null; }
        int sky = level.getBrightness(LightLayer.SKY, BlockPos.containing(cp));
        exposure += (Mth.clamp((sky - 3) / 9f, 0f, 1f) - exposure) * 0.07f;
        // 天气的底色
        if (camZone != null) {
            float[] c = new float[3];
            switch (camZone.type()) {
                case Disaster.TORNADO -> dustColor(camZone.id(), 1.15f, c);
                case Disaster.BLIZZARD -> { c[0] = 0.78f; c[1] = 0.82f; c[2] = 0.89f; }      // 比雪片暗一点、发蓝：白雪片才看得出来
                default -> { c[0] = 0.70f; c[1] = 0.73f; c[2] = 0.77f; }
            }
            for (int i = 0; i < 3; i++) stormColor[i] += (c[i] - stormColor[i]) * 0.1f;
        }
        // 尘土取样、火势
        if (--dustTimer <= 0) {
            dustTimer = 40;
            DUST.keySet().removeIf(id -> zones.stream().noneMatch(q -> q.id().equals(id)));
            FIRE.keySet().removeIf(id -> zones.stream().noneMatch(q -> q.id().equals(id)));
            for (Disaster.Zone q : zones) if (q.type() == Disaster.TORNADO) sampleDust(level, q);
        }
        float lift = 0;
        for (Disaster.Zone q : zones) {
            if (q.type() != Disaster.TORNADO) continue;
            float[] f = FIRE.computeIfAbsent(q.id(), k -> new float[1]);
            f[0] += ((q.burning() ? 1f : 0f) - f[0]) * 0.035f;
            double qd = Math.hypot(q.x() - cp.x, q.z() - cp.z);
            double k = Disaster.smooth(q.intensity() / 0.2) * (1 - Disaster.smooth((qd - q.radius() - 500) / 700));
            // 抬到云盖最高的一层（外圈的云团和碎云能到云底以上 85 格）再往上 45 格：远看时原版的方块云不会插在云盖前面
            lift = Math.max(lift, (float) (k * Math.max(0, q.groundY() + Tornado.top(q) + 130 - ClientFlashLight.CLOUD_HEIGHT)));
        }
        cloudLiftO = cloudLift;
        cloudLift += (lift - cloudLift) * 0.03f;
        windOnPlayer(player, zones);
        tickSounds(mc, level, zones, cp);
    }

    private static void sampleDust(ClientLevel level, Disaster.Zone z) {
        double r = 0, g = 0, b = 0, loft = 0;
        int n = 0;
        for (int i = 0; i < 48; i++) {
            double a = RND.nextDouble() * Math.PI * 2, d = 20 + 230 * Math.sqrt(RND.nextDouble());
            int x = Mth.floor(z.x() + Math.cos(a) * d), zz = Mth.floor(z.z() + Math.sin(a) * d);
            int gy = SanctifiedZoneRenderer.ground(level, x, zz);
            if (gy == Integer.MIN_VALUE) continue;
            BlockState s = level.getBlockState(new BlockPos(x, gy - 1, zz));
            float cr, cg, cb, l;
            if (s.is(Blocks.RED_SAND) || s.is(Blocks.RED_SANDSTONE)) { cr = 0.74f; cg = 0.42f; cb = 0.20f; l = 0.95f; }
            else if (s.is(BlockTags.TERRACOTTA)) { cr = 0.66f; cg = 0.40f; cb = 0.26f; l = 0.5f; }
            else if (s.is(BlockTags.SAND) || s.is(Blocks.SANDSTONE)) { cr = 0.87f; cg = 0.77f; cb = 0.50f; l = 1.0f; }
            else if (s.is(CelestiaNailMod.SANCTIFIED_SAND.get()) || s.is(CelestiaNailMod.SANCTIFIED_SALT.get()) || s.is(CelestiaNailMod.SANCTIFIED_STONE.get())) { cr = 0.95f; cg = 0.96f; cb = 1.0f; l = 0.9f; }
            else if (s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.POWDER_SNOW) || s.is(BlockTags.ICE)) { cr = 0.94f; cg = 0.96f; cb = 0.99f; l = 0.8f; }
            else if (s.getFluidState().is(FluidTags.WATER)) { cr = 0.82f; cg = 0.87f; cb = 0.92f; l = 0.55f; }
            else if (s.is(BlockTags.DIRT) || s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.CLAY)) { cr = 0.45f; cg = 0.35f; cb = 0.26f; l = 0.5f; }
            else if (s.is(Blocks.GRAVEL)) { cr = 0.52f; cg = 0.50f; cb = 0.48f; l = 0.4f; }
            else { cr = 0.50f; cg = 0.50f; cb = 0.50f; l = 0.2f; }
            // 按"能卷起来多少"的平方加权：沙子多的地方，尘土就是沙子的颜色（石头、水几乎不掺进来）
            r += cr * l * l; g += cg * l * l; b += cb * l * l; loft += l * l; n++;
        }
        if (n < 8 || loft < 1e-3) return;
        float[] t = {(float) (r / loft), (float) (g / loft), (float) (b / loft), (float) Math.sqrt(loft / n)};
        float[] cur = DUST.get(z.id());
        if (cur == null) { DUST.put(z.id(), t); return; }
        for (int i = 0; i < 4; i++) cur[i] += (t[i] - cur[i]) * 0.12f;
    }

    /** 龙卷风的横向风力（往上托的是服务器给的飘浮）。飞行中、旁观、头顶有遮挡时不受影响。 */
    private static void windOnPlayer(LocalPlayer p, List<Disaster.Zone> zones) {
        if (p.isSpectator() || p.getAbilities().flying || p.isPassenger()) return;
        if (p.level().getBrightness(LightLayer.SKY, BlockPos.containing(p.getX(), p.getEyeY(), p.getZ())) < 10) return;
        for (Disaster.Zone z : zones) {
            if (z.type() != Disaster.TORNADO) continue;
            double[] w = Tornado.wind(z, p.getX(), p.getY(), p.getZ(), true);
            if (w[0] == 0 && w[2] == 0) continue;
            Vec3 v = p.getDeltaMovement();
            double vx = v.x + w[0], vz = v.z + w[2], hs = Math.hypot(vx, vz);
            if (hs > 1.3) { vx *= 1.3 / hs; vz *= 1.3 / hs; }
            p.setDeltaMovement(vx, v.y, vz);
        }
    }

    // ---- 雾和天色 ----

    private static void weatherColor(ClientLevel level, float pt, float[] out) {
        float day = daylight(level, pt);
        // 大雾在夜里不能全黑（能见度只有 20 格，再全黑就什么都看不见了）：留一层发蓝的暗灰，东西在里面是一个个黑影；
        // 时间碎片里的雾色跟着那个时刻变（客户端的时刻已经换成碎片里的了），黄昏的泡再偏橙红
        boolean rift = camZone != null && camZone.type() == Disaster.RIFT;
        if (rift) {
            riftFog(day, out);
            RiftEffects.tint(out);
        } else {
            for (int i = 0; i < 3; i++) out[i] = stormColor[i] * day;
        }
        float flash = Math.max(RiftEffects.flash(pt), rift ? 0.85f * RiftEffects.fogPulse(pt) : 0f);
        if (flash > 0) for (int i = 0; i < 3; i++) out[i] = Math.min(1f, Mth.lerp(flash, out[i], 0.93f));
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onFogColor(ViewportEvent.ComputeFogColor event) {
        ClientLevel level = Minecraft.getInstance().level;
        float pt = (float) event.getPartialTick();
        float w = weight(pt);
        if (level != null && w > 0.004f && !debugClear && event.getCamera().getFluidInCamera() == FogType.NONE) {
            float[] c = new float[3];
            weatherColor(level, pt, c);
            float k = (float) Math.pow(Math.min(1f, w), 0.55);
            event.setRed(Mth.lerp(k, event.getRed(), c[0]));
            event.setGreen(Mth.lerp(k, event.getGreen(), c[1]));
            event.setBlue(Mth.lerp(k, event.getBlue(), c[2]));
        }
        fogColor[0] = event.getRed(); fogColor[1] = event.getGreen(); fogColor[2] = event.getBlue();
    }

    /**
     * 天气最浓时能看多远（格）。暴风雪 34，大雾 21。
     * 沙尘暴看地上有多少能卷起来的沙土：草地 / 石头地上只是灰蒙蒙的（约 250），沙漠化以后才是黄沙漫天（约 105）——
     * 不能再浓了，不然站在里面连龙卷风都看不见；贴着风墙的那一圈最浓（42），风眼里反而清。
     */
    private static float visibility(Disaster.Zone z, Vec3 cp) {
        if (z.type() == Disaster.BLIZZARD) return 34f;
        // 大雾 21 格；时间碎片里雾薄一些（50 格，看得见那个时刻的天），风眼里最薄（75 格）
        if (z.type() != Disaster.TORNADO) return Math.max(Mth.lerp(RiftEffects.clear(), 21f, 50f), Mth.lerp(RiftEffects.eye(), 21f, 75f));
        float vis = Mth.lerp(loose(z.id()), 250f, 105f);
        double hn = (cp.y - Tornado.baseY(z)) / Tornado.height(z);
        if (hn > -0.05 && hn < 1.05) {
            double u = Math.hypot(cp.x - z.x(), cp.z - z.z()) / Math.max(1.0, Tornado.radius(z, hn));
            double k = Math.exp(-(u - 1) * (u - 1) / (u < 1 ? 0.10 : 0.9)) * Disaster.smooth((z.intensity() - 0.3) / 0.4);
            vis = Mth.lerp((float) k, vis, 42f);
        }
        return vis;
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onFog(ViewportEvent.RenderFog event) {
        if (event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) return;
        fogFar = event.getFarPlaneDistance();
        dhFogActive = false;
        if (camZone == null || debugClear || event.getType() != FogType.NONE) return;
        float w = Math.min(1f, weight((float) event.getPartialTick()));
        if (w <= 0.004f) return;
        float far = event.getFarPlaneDistance();
        float target = visibility(camZone, event.getCamera().getPosition());
        float pulse = RiftEffects.fogPulse((float) event.getPartialTick());
        if (pulse > 0) target = Mth.lerp(pulse, target, 5f);
        if (target >= far) {
            // 原版区块看不出雾，但超视距的远景在原版视距之外：照样给它加一层雾，免得沙尘暴里远处地形清清楚楚
            dhFogActive = true; dhFogNear = far * 0.6f; dhFogFar = Math.max(far * 1.2f, (float) (target * Math.pow(1.0 / w, 0.5)));
            return;
        }
        float nf = (float) (far * Math.pow(target / far, w));
        float near = Math.min(Mth.lerp(w, event.getNearPlaneDistance(), nf * 0.04f), nf * 0.5f);
        event.setFarPlaneDistance(nf);
        event.setNearPlaneDistance(near);
        event.setFogShape(FogShape.SPHERE);
        event.setCanceled(true);
        fogFar = nf;
        dhFogActive = true; dhFogNear = near; dhFogFar = nf;
    }

    /** 光照表：露天的地方（天空光高、方块光低）暗一些。ClientFlashLight 的光照效果里调用。 */
    static void gloom(float pt, int blockLevel, int skyLevel, Vector3f colors) {
        if (camZone == null) return;
        float w = Math.min(1f, weight(pt));
        if (w <= 0.01f) return;
        float g = camZone.type() == Disaster.TORNADO ? 0.36f : camZone.type() == Disaster.BLIZZARD ? 0.20f : 0.28f;
        float f = 1f - g * w * (skyLevel / 15f) * (1f - 0.8f * blockLevel / 15f);
        colors.mul(f);
    }

    // ---- 画：天空的罩子、镜头周围的颗粒和絮状烟尘 ----

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || camZone == null || debugClear) return;
        float pt = event.getPartialTick();
        float w = Math.min(1f, weight(pt));
        if (w <= 0.004f) return;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            veil(event.getPoseStack().last().pose(), w);
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER) {
            if (event.getCamera().getFluidInCamera() != FogType.NONE) return;
            // 这一阶段原版已经把镜头旋转乘进了模型视图矩阵（见 NailGlowRenderer），顶点只减镜头位置
            Matrix4f pose = new Matrix4f();
            double time = (level.getGameTime() % 2_400_000L + pt) / 20.0;
            advanceWind(camZone, event.getCamera().getPosition(), time);
            wisps(pose, event.getCamera(), level, w, time);
            flakes(pose, event.getCamera(), level, w, time);
        }
    }

    /** 天空蒙上一层雾色（日月星辰和蓝天都盖住；大雾在头顶留一点缝）。 */
    private static void veil(Matrix4f pose, float w) {
        float k = Math.min(1f, w * 1.7f);
        // 大雾在头顶留一点缝；时间碎片 / 风眼里雾散开，头顶基本是空的（看得见那个时刻的日月星辰）
        float zenith = camZone.type() == Disaster.RIFT ? Mth.lerp(RiftEffects.clear(), 0.74f, 0.12f) : 0.94f;
        if (camZone.type() == Disaster.RIFT) k *= 1f - 0.35f * RiftEffects.clear();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        final int NS = 20, NR = 10;
        final float R = 60f;
        for (int j = 0; j < NR; j++) {
            double e0 = -Math.PI / 2 + Math.PI * j / NR, e1 = -Math.PI / 2 + Math.PI * (j + 1) / NR;
            float a0 = k * veilAlpha(e0, zenith), a1 = k * veilAlpha(e1, zenith);
            float y0 = (float) (Math.sin(e0) * R), y1 = (float) (Math.sin(e1) * R), r0 = (float) (Math.cos(e0) * R), r1 = (float) (Math.cos(e1) * R);
            for (int i = 0; i < NS; i++) {
                double t0 = Math.PI * 2 * i / NS, t1 = Math.PI * 2 * (i + 1) / NS;
                float c0 = (float) Math.cos(t0), s0 = (float) Math.sin(t0), c1 = (float) Math.cos(t1), s1 = (float) Math.sin(t1);
                bb.vertex(pose, c0 * r0, y0, s0 * r0).color(fogColor[0], fogColor[1], fogColor[2], a0).endVertex();
                bb.vertex(pose, c1 * r0, y0, s1 * r0).color(fogColor[0], fogColor[1], fogColor[2], a0).endVertex();
                bb.vertex(pose, c1 * r1, y1, s1 * r1).color(fogColor[0], fogColor[1], fogColor[2], a1).endVertex();
                bb.vertex(pose, c0 * r1, y1, s0 * r1).color(fogColor[0], fogColor[1], fogColor[2], a1).endVertex();
            }
        }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    private static float veilAlpha(double elevation, float zenith) {
        float up = (float) Mth.clamp(elevation / (Math.PI / 2), 0, 1);
        return Mth.lerp(up * up, 1f, zenith);
    }

    // 风：镜头周围的颗粒都按"累计风程"平移，所以风向、风速可以随时变，颗粒的轨迹还是连续的
    private static double windX, windY, windZ, lastTime = Double.NaN;
    private static final double[] windVel = new double[3];

    private static void advanceWind(Disaster.Zone z, Vec3 cp, double time) {
        double dt = Double.isNaN(lastTime) ? 0 : Mth.clamp(time - lastTime, 0, 0.25);
        lastTime = time;
        double gust = 0.75 + 0.25 * Math.sin(time * 0.9) + 0.18 * Math.sin(time * 2.3 + 1.7);
        double vx, vy, vz;
        switch (z.type()) {
            case Disaster.TORNADO -> {
                // 绕着龙卷风转（逆时针），再带一点往里吸
                double dx = cp.x - z.x(), dz = cp.z - z.z(), d = Math.max(1, Math.hypot(dx, dz));
                double sp = 19 * gust;
                vx = (-dz / d * 0.95 - dx / d * 0.3) * sp; vz = (dx / d * 0.95 - dz / d * 0.3) * sp; vy = 0.6 * Math.sin(time * 0.7);
            }
            case Disaster.BLIZZARD -> {
                double a = (z.seed() & 1023) / 1023.0 * Math.PI * 2 + 0.5 * Math.sin(time / 31.0);
                double sp = 12.5 * gust;
                vx = Math.cos(a) * sp; vz = Math.sin(a) * sp; vy = -4.2;
            }
            default -> {
                double a = time / 47.0;
                vx = Math.cos(a) * 0.5; vz = Math.sin(a) * 0.5; vy = 0.05 * Math.sin(time / 5.0);
            }
        }
        windVel[0] = vx; windVel[1] = vy; windVel[2] = vz;
        windX += vx * dt; windY += vy * dt; windZ += vz * dt;
    }

    private static final int FLAKES = 3400;
    private static final float[] FX = new float[FLAKES], FY = new float[FLAKES], FZ = new float[FLAKES], FS = new float[FLAKES], FV = new float[FLAKES];
    private static final int WISPS = 72;
    private static final float[] WX = new float[WISPS], WY = new float[WISPS], WZ = new float[WISPS], WS = new float[WISPS], WU = new float[WISPS], WV = new float[WISPS];
    static {
        Random r = new Random(77);
        for (int i = 0; i < FLAKES; i++) { FX[i] = r.nextFloat(); FY[i] = r.nextFloat(); FZ[i] = r.nextFloat(); FS[i] = r.nextFloat(); FV[i] = 0.7f + 0.6f * r.nextFloat(); }
        for (int i = 0; i < WISPS; i++) { WX[i] = r.nextFloat(); WY[i] = r.nextFloat(); WZ[i] = r.nextFloat(); WS[i] = r.nextFloat(); WU[i] = r.nextFloat(); WV[i] = r.nextFloat(); }
    }

    private static double wrap(double v, double box) {
        v %= box;
        if (v < -box / 2) v += box; else if (v >= box / 2) v -= box;
        return v;
    }

    /**
     * 沙粒 / 雪片：柔边的小团（云团贴图的一格），顺着风拉长一点；在头顶有遮挡的地方（低于那一列最高的挡路方块）不画。
     * 之前是纯色的小方片，离镜头近的时候是一块块白色的硬边矩形，像撒纸片。
     */
    private static void flakes(Matrix4f pose, Camera cam, ClientLevel level, float w, double time) {
        int type = camZone.type();
        if (type == Disaster.RIFT || puffShader == null) return;
        boolean snow = type == Disaster.BLIZZARD;
        final double B = snow ? 30 : 36;
        int n = (int) (FLAKES * (snow ? 1.0 : 0.85 * (0.35 + 0.65 * loose(camZone.id()))) * w);
        if (n <= 0) return;
        Vec3 cp = cam.getPosition();
        float day = daylight(level, 0);
        float cr, cg, cb;
        if (snow) { cr = Math.min(1f, 0.98f * day + 0.04f); cg = Math.min(1f, 0.99f * day + 0.04f); cb = Math.min(1f, day + 0.05f); }
        else { cr = stormColor[0] * 0.80f * day; cg = stormColor[1] * 0.78f * day; cb = stormColor[2] * 0.74f * day; }      // 沙粒比雾色深
        Vector3f look = cam.getLookVector();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int count = 0;
        double blur = snow ? 0.020 : 0.010;
        for (int i = 0; i < n; i++) {
            double sv = FV[i];
            double x = wrap(FX[i] * B + windX * sv - cp.x, B), y = wrap(FY[i] * B + windY * sv - cp.y, B), z = wrap(FZ[i] * B + windZ * sv - cp.z, B);
            double dist = Math.sqrt(x * x + y * y + z * z);
            if (dist < (snow ? 0.8 : 1.3) || dist > B * 0.5) continue;
            // 只画朝向镜头前方的那一半多一点（背后的看不见）
            if (x * look.x() + y * look.y() + z * look.z() < -2) continue;
            int bx = Mth.floor(cp.x + x), bz = Mth.floor(cp.z + z);
            if (cp.y + y < level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz)) continue;
            float a = (float) ((snow ? 0.95 * Disaster.smooth((dist - 0.8) / 1.4) : 0.75 * Disaster.smooth((dist - 1.3) / 2.0))
                    * (1 - Disaster.smooth((dist - B * 0.32) / (B * 0.18))) * Math.min(1.0, w * 2.5));
            if (a < 0.02f) continue;
            double vx = windVel[0] * sv, vy = windVel[1] * sv + (snow ? -1.2 * FS[i] : (FS[i] - 0.5) * 1.5), vz = windVel[2] * sv;
            // 贴图里云团只占格子中间六成，所以方片要画得比看上去的颗粒大一圈
            double hw = snow ? 0.060 + 0.075 * FS[i] : 0.024 + 0.028 * FS[i];
            // 长轴沿速度方向（拖一点尾巴），宽度方向垂直于速度和视线
            double tx = vx * blur, ty = vy * blur, tz = vz * blur;
            double tl = Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (tl < 1e-6) continue;
            double sx = ty * z - tz * y, sy = tz * x - tx * z, sz = tx * y - ty * x;
            double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
            if (sl < 1e-6) continue;
            sx *= hw / sl; sy *= hw / sl; sz *= hw / sl;
            double hl = (tl * 0.5 + hw) / tl;
            tx *= hl; ty *= hl; tz *= hl;
            // 只用格子中间的 76%（云团的轮廓最大到 0.96，中间这块基本是满的）
            float u0 = (i & 1) * 0.5f + 0.06f, v0 = ((i >> 1) & 1) * 0.5f + 0.06f, u1 = u0 + 0.38f, v1 = v0 + 0.38f;
            bb.vertex(pose, (float) (x - tx - sx), (float) (y - ty - sy), (float) (z - tz - sz)).uv(u0, v0).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, (float) (x - tx + sx), (float) (y - ty + sy), (float) (z - tz + sz)).uv(u0, v1).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, (float) (x + tx + sx), (float) (y + ty + sy), (float) (z + tz + sz)).uv(u1, v1).color(cr, cg, cb, a).endVertex();
            bb.vertex(pose, (float) (x + tx - sx), (float) (y + ty - sy), (float) (z + tz - sz)).uv(u1, v0).color(cr, cg, cb, a).endVertex();
            count++;
        }
        if (count == 0) { bb.end().release(); return; }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, PUFF);
        RenderSystem.setShader(() -> puffShader);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        puffShader.safeGetUniform("HazeColor").set(fogColor[0], fogColor[1], fogColor[2], 0f);
        puffShader.safeGetUniform("HazeRange").set(0f, 1f);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    /** 一团团很淡的絮状烟尘 / 雪雾 / 雾气（八边形，中间浓、边上透明），跟着风慢慢飘，给雾加上远近层次。 */
    private static void wisps(Matrix4f pose, Camera cam, ClientLevel level, float w, double time) {
        if (stormShader == null) return;
        int type = camZone.type();
        final double BX = 70, BY = 26;
        Vec3 cp = cam.getPosition();
        Vector3f left = cam.getLeftVector(), up = cam.getUpVector();
        float lift = type == Disaster.RIFT ? 1.12f : 1.08f;
        float cr = Math.min(1f, fogColor[0] * lift + 0.02f), cg = Math.min(1f, fogColor[1] * lift + 0.02f), cb = Math.min(1f, fogColor[2] * lift + 0.02f);
        float base = (type == Disaster.RIFT ? 0.26f : type == Disaster.BLIZZARD ? 0.22f : 0.24f) * Math.min(1f, w * 1.6f);
        double drift = type == Disaster.RIFT ? 1.0 : 0.45;
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int count = 0;
        for (int i = 0; i < WISPS; i++) {
            double x = wrap(WX[i] * BX + windX * drift - cp.x, BX), z = wrap(WZ[i] * BX + windZ * drift - cp.z, BX);
            double y = wrap(WY[i] * BY + windY * 0.2 - cp.y, BY) + 2;
            double dist = Math.sqrt(x * x + y * y + z * z);
            if (dist < 3 || dist > BX * 0.5) continue;
            float a = (float) (base * Disaster.smooth((dist - 3) / 9.0) * (1 - Disaster.smooth((dist - BX * 0.3) / (BX * 0.2))));
            if (a < 0.01f) continue;
            float s = 6f + 9f * WS[i];
            float u0 = WU[i] * 3f, v0 = WV[i] * 3f, us = 0.22f + 0.2f * WS[i];
            float px = (float) x, py = (float) y, pz = (float) z;
            for (int k = 0; k < 8; k++) {
                double a0 = Math.PI * 2 * k / 8, a1 = Math.PI * 2 * (k + 1) / 8;
                float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0), c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
                float sy = s * 0.55f;      // 压扁一点：横向的絮
                bb.vertex(pose, px, py, pz).uv(u0, v0).color(cr, cg, cb, a).endVertex();
                bb.vertex(pose, px, py, pz).uv(u0, v0).color(cr, cg, cb, a).endVertex();
                bb.vertex(pose, px + (left.x() * c0 * s + up.x() * s0 * sy), py + (left.y() * c0 * s + up.y() * s0 * sy), pz + (left.z() * c0 * s + up.z() * s0 * sy))
                        .uv(u0 + c0 * us, v0 + s0 * us).color(cr, cg, cb, 0f).endVertex();
                bb.vertex(pose, px + (left.x() * c1 * s + up.x() * s1 * sy), py + (left.y() * c1 * s + up.y() * s1 * sy), pz + (left.z() * c1 * s + up.z() * s1 * sy))
                        .uv(u0 + c1 * us, v0 + s1 * us).color(cr, cg, cb, 0f).endVertex();
            }
            count++;
        }
        if (count == 0) { bb.end().release(); return; }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, NOISE);
        RenderSystem.setShader(() -> stormShader);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        stormShader.safeGetUniform("Scroll").set((float) (time * 0.013), (float) (time * 0.007), (float) (-time * 0.009), (float) (time * 0.011));
        stormShader.safeGetUniform("HazeColor").set(fogColor[0], fogColor[1], fogColor[2], 0f);
        stormShader.safeGetUniform("HazeRange").set(0f, 1f);
        stormShader.safeGetUniform("Soft").set(0.18f, 0.72f);
        stormShader.safeGetUniform("Glow").set(0f);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    // ---- 声音 ----

    private static final class Loop extends AbstractTickableSoundInstance {
        float target, targetPitch = 1f;

        Loop(SoundEvent sound, float pitch) {
            super(sound, SoundSource.WEATHER, SoundInstance.createUnseededRandom());
            this.pitch = pitch;
            this.looping = true;
            this.delay = 0;
            this.volume = 0.001f;
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
        }

        @Override
        public void tick() {
            volume += (target - volume) * 0.05f;
            pitch += (targetPitch - pitch) * 0.05f;
            if (target <= 0 && volume < 0.004f) stop();
        }
    }

    private static Loop wind, roar, drone;

    private static Loop drive(Minecraft mc, Loop loop, SoundEvent sound, float volume, float pitch) {
        if (loop != null && loop.isStopped()) loop = null;
        if (loop == null && volume > 0.01f) {
            loop = new Loop(sound, pitch);
            mc.getSoundManager().play(loop);
        }
        if (loop != null) { loop.target = volume; loop.targetPitch = pitch; }
        return loop;
    }

    private static void tickSounds(Minecraft mc, ClientLevel level, List<Disaster.Zone> zones, Vec3 cp) {
        float w = Math.min(1f, weight(1f));
        int type = camZone == null ? Disaster.NONE : camZone.type();
        float e = 0.3f + 0.7f * exposure;
        wind = drive(mc, wind, NailSounds.STORM_WIND.get(), type == Disaster.TORNADO || type == Disaster.BLIZZARD ? 0.95f * w * e : 0f,
                type == Disaster.BLIZZARD ? 1.18f : 0.9f);
        drone = drive(mc, drone, NailSounds.RIFT_DRONE.get(), type == Disaster.RIFT ? 0.55f * Math.min(1f, strength * 1.3f) : 0f, 1f);
        float rv = 0;
        for (Disaster.Zone z : zones) {
            if (z.type() != Disaster.TORNADO) continue;
            double d = Math.hypot(cp.x - z.x(), cp.z - z.z());
            double near = Mth.clamp(1 - (d - 80) / 520.0, 0, 1);
            rv = Math.max(rv, (float) (Disaster.smooth((z.intensity() - 0.2) / 0.5) * near * near));
        }
        roar = drive(mc, roar, NailSounds.TORNADO_ROAR.get(), rv * e, 1f);
    }

    private static void stopSounds() {
        if (wind != null) wind.target = 0;
        if (roar != null) roar.target = 0;
        if (drone != null) drone.target = 0;
    }
}

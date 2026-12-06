package dev.celestianail.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.NailSounds;
import dev.celestianail.sanct.SanctifiedWorld;
import dev.celestianail.sanct.SanctifiedZones;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.GrassColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterColorHandlersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 圣土化荒原的环境（客户端）：
 * <ul>
 *   <li><b>褪色</b>：草方块、草、蕨、藤蔓、甘蔗、睡莲、树叶的颜色按脚下的荒漠化程度往灰白 / 淡蓝褪（程度 0 → 1.6 褪到底），
 *       方块本身不变，所以荒漠化前沿还没到的外圈也能一眼看出被圣土化了。程度变化很慢，所以每 30 秒把玩家附近的区块慢慢重画一遍；
 *       快进时间（异象开始时刻变了）时马上重画；</li>
 *   <li><b>天空和雾发白</b>：越往里雾越白、越浓，地平线一片苍白；</li>
 *   <li><b>飘浮的白色像素颗粒</b>：沙漠化以后，空中常年飘着很淡的小白方块，慢慢往上、往天钉那边飘；</li>
 *   <li><b>风声</b>：荒漠化以后只剩一阵阵的风（动物也不刷了），越往里越响。</li>
 * </ul>
 * 染色函数在区块编译线程里调用，所以天钉信息用客户端 tick 里更新的只读快照（不碰 ClientNails 本身）。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class SanctifiedAmbience {
    private SanctifiedAmbience() { }

    private record Snap(long seed, double x, double z, double t, long anomalyStart, double k) { }

    /** 当前维度出现了异象的天钉（只读快照）。 */
    private static volatile List<Snap> SNAPS = List.of();

    /** (x, z) 这一列的荒漠化程度（几根天钉取最重的），任何线程都能调。 */
    public static double stageAt(double x, double z) {
        List<Snap> snaps = SNAPS;
        if (snaps.isEmpty()) return 0;
        double v = 0;
        for (Snap s : snaps) {
            double d = Math.hypot(x - s.x, z - s.z);
            if (d > SanctifiedWorld.RANGE * s.k) continue;
            v = Math.max(v, SanctifiedWorld.stage(s.seed, (int) Math.floor(x), (int) Math.floor(z), d / s.k, s.t));
        }
        return v;
    }

    // ---- 1. 褪色 ----

    private static final int PALE = 0xDCE4EC;

    private static int fade(int rgb, BlockPos pos) {
        if (pos == null || SNAPS.isEmpty()) return rgb;
        double v = stageAt(pos.getX() + 0.5, pos.getZ() + 0.5);
        if (v <= 0.01) return rgb;
        double f = Math.min(1.0, v / 1.6);
        f = f * f * (3 - 2 * f) * 0.88;
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        int pr = (PALE >> 16) & 255, pg = (PALE >> 8) & 255, pb = PALE & 255;
        // 先去饱和（灰度），再往淡蓝白靠
        int grey = (r * 30 + g * 59 + b * 11) / 100;
        double ds = Math.min(1.0, f * 1.3);
        double rr = r + (grey - r) * ds, gg = g + (grey - g) * ds, bb = b + (grey - b) * ds;
        rr += (pr - rr) * f; gg += (pg - gg) * f; bb += (pb - bb) * f;
        return ((int) rr << 16) | ((int) gg << 8) | (int) bb;
    }

    private static BlockPos lower(BlockState state, BlockPos pos) {
        return pos != null && state.hasProperty(DoublePlantBlock.HALF) && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER ? pos.below() : pos;
    }

    /** 替换原版的草 / 树叶染色（原版算法 + 按荒漠化程度褪色）。ClientSetup 在 RegisterColorHandlersEvent.Block 里调用。 */
    public static void registerColors(RegisterColorHandlersEvent.Block event) {
        BlockColor grass = (state, level, pos, tint) -> {
            BlockPos p = lower(state, pos);
            int base = level != null && p != null ? BiomeColors.getAverageGrassColor(level, p) : GrassColor.getDefaultColor();
            return fade(base, p);
        };
        event.register(grass, Blocks.GRASS_BLOCK, Blocks.GRASS, Blocks.FERN, Blocks.TALL_GRASS, Blocks.LARGE_FERN, Blocks.POTTED_FERN, Blocks.SUGAR_CANE);
        BlockColor foliage = (state, level, pos, tint) ->
                fade(level != null && pos != null ? BiomeColors.getAverageFoliageColor(level, pos) : FoliageColor.getDefaultColor(), pos);
        event.register(foliage, Blocks.OAK_LEAVES, Blocks.JUNGLE_LEAVES, Blocks.ACACIA_LEAVES, Blocks.DARK_OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.VINE);
        event.register((state, level, pos, tint) -> fade(FoliageColor.getEvergreenColor(), pos), Blocks.SPRUCE_LEAVES);
        event.register((state, level, pos, tint) -> fade(FoliageColor.getBirchColor(), pos), Blocks.BIRCH_LEAVES);
        event.register((state, level, pos, tint) -> pos != null ? fade(0x208030, pos) : 0x71C35C, Blocks.LILY_PAD);
    }

    // ---- 快照 + 区块重画 ----

    private static long lastRefresh = Long.MIN_VALUE;
    private static long lastStartsHash;
    private static final ArrayDeque<long[]> DIRTY = new ArrayDeque<>();

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            SNAPS = List.of();
            DIRTY.clear();
            stopWind();
            return;
        }
        List<Snap> snaps = new ArrayList<>();
        long hash = 0;
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (!e.hasAnomaly()) continue;
            snaps.add(new Snap(SanctifiedWorld.seed(e.id()), e.x(), e.z(), ClientNails.anomalySeconds(e, level, 0), e.anomalyStart(),
                    dev.celestianail.client.config.ClientConfigView.tuning().sanct()));
            hash = hash * 31 + e.anomalyStart() + e.id().getLeastSignificantBits();
        }
        SNAPS = List.copyOf(snaps);
        if (snaps.isEmpty()) {
            stopWind();
            lastStartsHash = 0;
            return;
        }
        // 每 30 秒（或者快进以后马上）把玩家附近、受到影响的区块排队重画，每 tick 重画 48 个
        long now = level.getGameTime();
        if (hash != lastStartsHash || now - lastRefresh > 600) {
            lastStartsHash = hash;
            lastRefresh = now;
            queueRefresh(mc);
        }
        for (int i = 0; i < 48 && !DIRTY.isEmpty(); i++) {
            long[] s = DIRTY.poll();
            mc.levelRenderer.setSectionDirty((int) s[0], (int) s[1], (int) s[2]);
        }
        tickWind(mc);
    }

    private static void queueRefresh(Minecraft mc) {
        DIRTY.clear();
        int r = mc.options.getEffectiveRenderDistance();
        int pcx = mc.player.chunkPosition().x, pcz = mc.player.chunkPosition().z;
        int minS = mc.level.getMinSection(), maxS = mc.level.getMaxSection();
        int pcy = mc.player.blockPosition().getY() >> 4;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int cx = pcx + dx, cz = pcz + dz;
                if (stageAt((cx << 4) + 8, (cz << 4) + 8) <= 0.01) continue;
                // 地表附近的几层就够了（草和树叶都在地表）
                for (int sy = Math.max(minS, pcy - 4); sy < Math.min(maxS, pcy + 5); sy++) DIRTY.add(new long[]{cx, sy, cz});
            }
        }
    }

    // ---- 2. 天空和雾发白 ----

    private static double cameraStage(Camera cam) {
        Vec3 p = cam.getPosition();
        return stageAt(p.x, p.z);
    }

    @SubscribeEvent
    public static void onFogColor(ViewportEvent.ComputeFogColor event) {
        if (SNAPS.isEmpty() || event.getCamera().getFluidInCamera() != FogType.NONE) return;
        double v = cameraStage(event.getCamera());
        if (v <= 0.01) return;
        float f = (float) (Math.min(1.0, v / 3.0) * 0.5);
        event.setRed(event.getRed() + (0.92f - event.getRed()) * f);
        event.setGreen(event.getGreen() + (0.94f - event.getGreen()) * f);
        event.setBlue(event.getBlue() + (0.97f - event.getBlue()) * f);
    }

    @SubscribeEvent
    public static void onFog(ViewportEvent.RenderFog event) {
        if (SNAPS.isEmpty() || event.getType() != FogType.NONE || event.getMode() != net.minecraft.client.renderer.FogRenderer.FogMode.FOG_TERRAIN) return;
        double v = cameraStage(event.getCamera());
        if (v <= 0.3) return;
        float f = (float) Math.min(1.0, (v - 0.3) / 3.0);
        event.setFarPlaneDistance(event.getFarPlaneDistance() * (1f - 0.18f * f));
        event.setNearPlaneDistance(event.getNearPlaneDistance() * (1f - 0.45f * f));
        event.setCanceled(true);
    }

    // ---- 3. 飘浮的白色像素颗粒 ----

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || SNAPS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        double v = stageAt(cp.x, cp.z);
        float dens = (float) Math.min(1.0, (v - 1.5) / 2.0);
        if (dens <= 0.01f) return;
        double time = (level.getGameTime() % 2_400_000L + event.getPartialTick()) / 20.0;
        Snap nail = SNAPS.get(0);
        double ndx = nail.x - cp.x, ndz = nail.z - cp.z, nl = Math.max(1e-3, Math.hypot(ndx, ndz));
        Matrix4f pose = event.getPoseStack().last().pose();
        Vector3f left = new Vector3f(cam.getLeftVector()), up = new Vector3f(cam.getUpVector());
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        final int CELL = 5, R = 30;
        int c0x = (int) Math.floor((cp.x - R) / CELL), c1x = (int) Math.floor((cp.x + R) / CELL);
        int c0z = (int) Math.floor((cp.z - R) / CELL), c1z = (int) Math.floor((cp.z + R) / CELL);
        int count = 0;
        for (int cx = c0x; cx <= c1x; cx++) {
            for (int cz = c0z; cz <= c1z; cz++) {
                for (int k = 0; k < 2; k++) {
                    long seed = ((long) cx * 73856093L) ^ ((long) cz * 19349663L) ^ (k * 83492791L);
                    if (SanctifiedZones.hash01(seed, 1, 0) > dens * 0.9) continue;
                    double speed = 0.35 + 0.5 * SanctifiedZones.hash01(seed, 2, 0), phase = SanctifiedZones.hash01(seed, 3, 0);
                    double life = 18.0;
                    double ph = (time * speed / life + phase) % 1.0;
                    double drift = ph * life * 0.25;                    // 慢慢往天钉那边飘
                    double x = cx * CELL + CELL * SanctifiedZones.hash01(seed, 4, 0) + ndx / nl * drift;
                    double z = cz * CELL + CELL * SanctifiedZones.hash01(seed, 5, 0) + ndz / nl * drift;
                    double y = cp.y - 10 + ph * life * speed * 1.6 + 6 * SanctifiedZones.hash01(seed, 6, 0);
                    double dist = Math.sqrt((x - cp.x) * (x - cp.x) + (y - cp.y) * (y - cp.y) + (z - cp.z) * (z - cp.z));
                    if (dist > R || dist < 0.8) continue;
                    float a = (float) (Math.sin(Math.PI * ph) * (1 - dist / R) * 0.75 * dens);
                    if (a < 0.02f) continue;
                    float s = (float) (0.05 + 0.07 * SanctifiedZones.hash01(seed, 7, 0));
                    float px = (float) (x - cp.x), py = (float) (y - cp.y), pz = (float) (z - cp.z);
                    Vector3f ax = new Vector3f(left).mul(s), ay = new Vector3f(up).mul(s);
                    bb.vertex(pose, px + ax.x + ay.x, py + ax.y + ay.y, pz + ax.z + ay.z).color(0.95f, 0.97f, 1f, a).endVertex();
                    bb.vertex(pose, px + ax.x - ay.x, py + ax.y - ay.y, pz + ax.z - ay.z).color(0.95f, 0.97f, 1f, a).endVertex();
                    bb.vertex(pose, px - ax.x - ay.x, py - ax.y - ay.y, pz - ax.z - ay.z).color(0.95f, 0.97f, 1f, a).endVertex();
                    bb.vertex(pose, px - ax.x + ay.x, py - ax.y + ay.y, pz - ax.z + ay.z).color(0.95f, 0.97f, 1f, a).endVertex();
                    count++;
                }
            }
        }
        if (count == 0) { bb.end().release(); return; }
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    // ---- 4. 风声 ----

    private static WindSound wind;

    private static final class WindSound extends AbstractTickableSoundInstance {
        float target;

        WindSound() {
            super(NailSounds.SANCT_WIND.get(), SoundSource.AMBIENT, SoundInstance.createUnseededRandom());
            this.looping = true;
            this.delay = 0;
            this.volume = 0.001f;
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
        }

        @Override
        public void tick() {
            volume += (target - volume) * 0.03f;
            if (target <= 0 && volume < 0.005f) stop();
        }
    }

    private static void tickWind(Minecraft mc) {
        Vec3 p = mc.player.position();
        double v = stageAt(p.x, p.z);
        float target = v < 1.0 ? 0f : (float) Math.min(0.75, 0.2 + 0.18 * (v - 1.0));
        if (wind != null && wind.isStopped()) wind = null;
        if (wind == null && target > 0.01f) {
            wind = new WindSound();
            mc.getSoundManager().play(wind);
        }
        if (wind != null) wind.target = target;
    }

    private static void stopWind() {
        if (wind != null) wind.target = 0;
    }
}

package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.client.ClientNails;
import dev.celestianail.sanct.SanctifiedZones;
import dev.celestianail.sanct.SanctifiedZones.Patch;
import dev.celestianail.strike.NailRegistry;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * 圣土块（布局见 SanctifiedZones）在世界里的样子，照参考视频：
 * <ul>
 *   <li>地面泛白：每一列地面顶上贴一层半透明的淡蓝白色"马赛克"（每格分成 2×2 小格、深浅随机），露出来的台阶侧面也贴；</li>
 *   <li>光柱（2026-11-13 照用户给的录屏重做，参考帧 docs/reference/sanct/rec3_*）：一大片竖直的条，宽窄悬殊——宽的是两三块宽窄不一、
 *       左右错开叠起来的扁长方块（顶上成阶梯），窄的是一根根细条；平涂的淡白 / 淡紫灰 / 淡蓝，边缘清楚，中间高、四周矮。
 *       <b>一直在往上流</b>：每根由一段段宽窄不一的小块叠成，小块像传送带一样匀速往上走、到顶淡掉，轮廓不变、没有跳变（镜头 90 格内现算，再远用烘好的静止版本）；</li>
 *   <li>一直往上窜的细线（有的头上挂青色小亮点），根部一圈时隐时现的白色短针和往上冒的碎亮点，
 *       大小悬殊的四角星（大的竖向更长）——离镜头 110 格内才画；</li>
 *   <li>圣土块是立体的：地面下 depth 格内的洞穴地面也泛白、也立着光柱（不超过洞顶）。</li>
 * </ul>
 * 出现方式像代码出错：每一列、每一根光柱各自在自己的时刻"呲呲"地闪几下（时有时无、左右错位、横向撕裂、忽白忽青），然后定住；
 * 不是从地里长出来。附近有块冒出来时播一声电流杂音。
 * 定住的块烘进顶点缓冲（每块地面一份、光柱一份），每帧只按距离淡出；还在闪的块每帧现算。
 * 在粒子之后画：半透明、不写深度，地形和实体会挡住它，它不挡后面的东西。整片发光（不受明暗影响），夜里也看得见。
 */
@Mod.EventBusSubscriber(modid = CelestiaNailMod.MODID, value = Dist.CLIENT)
public final class SanctifiedZoneRenderer {
    private static final ResourceLocation SPARKLE = CelestiaNailMod.id("textures/fx/sanct_sparkle.png");
    private static final ResourceLocation STREAK = CelestiaNailMod.id("textures/fx/sanct_streak.png");
    /** 光线和星点只画镜头附近的（2026-11-14 块变大、变多以后从 110 格收到 64 格，这一段原来最费时间）。 */
    private static final double FX_RANGE = 64;
    private static final double GLITCH = SanctifiedZones.GLITCH;

    private SanctifiedZoneRenderer() { }

    private static final class Mesh {
        VertexBuffer decal, prism, thin;
        double ox, oz;
        boolean complete;
        long builtTick, heightsTick;
        /** 烘的时候是异象后第几秒（块还在长大时，过了 5 秒就重烘）。 */
        double builtT;

        void close() {
            if (decal != null) decal.close();
            if (prism != null) prism.close();
            if (thin != null) thin.close();
            decal = prism = thin = null;
        }
    }

    private record MeshKey(UUID nail, int patch) { }

    private static final Map<MeshKey, Mesh> MESHES = new HashMap<>();
    private static final BufferBuilder B_DECAL = new BufferBuilder(1 << 16), B_PRISM = new BufferBuilder(1 << 16), B_THIN = new BufferBuilder(1 << 16),
            B_IMM_DECAL = new BufferBuilder(1 << 16), B_IMM_PRISM = new BufferBuilder(1 << 16), B_IMM_THIN = new BufferBuilder(1 << 16),
            B_STREAK = new BufferBuilder(1 << 14), B_SPARK = new BufferBuilder(1 << 14);

    private record Visible(NailRegistry.Entry nail, Patch patch, double t, float fade, double dist) { }

    /** 自动测试看的：上一帧画了几块、现算了多少顶点。 */
    public static int debugVis, debugBox, debugThin;
    /** 自动测试指定看哪一块（序号），记下它这一帧现算的顶点数和各列地面高度的范围。 */
    public static int debugPatch = -1, debugPatchVerts, debugGyMin, debugGyMax, debugGyMissing;

    /** 已经响过杂音的块（天钉 id 的低位 + 块序号）。 */
    private static final Set<Long> SOUNDED = new HashSet<>();

    /** 自动测试量性能用：累计在这里花了多少纳秒、多少帧、重烘了几次。 */
    public static long debugNanos, debugFrames, debugBakes, debugBakeNanos;
    /** 分段计时：0 收集可见块、1 地面、2 光柱现算、3 烘好的缓冲、4 像素、5 上传绘制、6 加色细节。 */
    public static final long[] debugSeg = new long[7];

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        long t0 = System.nanoTime();
        try {
            render(event);
        } finally {
            debugNanos += System.nanoTime() - t0;
            debugFrames++;
        }
    }

    private static void render(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        Camera cam = event.getCamera();
        Vec3 cp = cam.getPosition();
        float pt = event.getPartialTick();
        double view = mc.options.getEffectiveRenderDistance() * 16.0;

        Set<UUID> alive = new HashSet<>();
        List<Visible> vis = new ArrayList<>();
        for (NailRegistry.Entry e : ClientNails.all()) {
            if (!e.hasAnomaly()) continue;
            double t = ClientNails.anomalySeconds(e, level, pt);
            if (t < SanctifiedZones.START) continue;
            alive.add(e.id());
            double dn = Math.hypot(e.x() - cp.x, e.z() - cp.z);
            double k = dev.celestianail.client.config.ClientConfigView.tuning().sanct();
            if (dn > SanctifiedZones.frontRadius(t, k) + view + 40) continue;
            SanctifiedZones.Layout layout = SanctifiedZones.layout(e.id(), e.x(), e.z(), k);
            for (Patch p : layout.near(cp.x, cp.z, view)) {
                if (t < p.appear) break;                         // near() 按出现时刻排好了
                double d = Math.max(0, Math.hypot(p.cx - cp.x, p.cz - cp.z) - p.bound);
                if (d > view) continue;
                float fade = (float) (1 - smooth((d - view * 0.65) / (view * 0.35)));
                if (fade <= 0.01f) continue;
                vis.add(new Visible(e, p, t, fade, d));
                // 附近冒出一块：电流杂音
                if (t - p.appear < 1.0 && d < 56) {
                    long key = (e.id().getLeastSignificantBits() << 16) ^ p.index;
                    if (SOUNDED.add(key)) {
                        int gy = ground(level, (int) Math.floor(p.cx), (int) Math.floor(p.cz));
                        if (gy != Integer.MIN_VALUE) level.playLocalSound(p.cx, gy + 1.5, p.cz, dev.celestianail.NailSounds.SANCT_GLITCH.get(),
                                SoundSource.AMBIENT, 0.9f, 0.9f + 0.25f * (float) SanctifiedZones.hash01(p.seed, 1, 2), false);
                    }
                }
            }
        }
        if (!MESHES.isEmpty()) {
            for (Iterator<Map.Entry<MeshKey, Mesh>> it = MESHES.entrySet().iterator(); it.hasNext(); ) {
                var m = it.next();
                if (!alive.contains(m.getKey().nail())) { m.getValue().close(); it.remove(); }
            }
        }
        if (!HEIGHTS.isEmpty()) HEIGHTS.keySet().removeIf(k -> !alive.contains(k.nail()));
        if (alive.isEmpty()) SOUNDED.clear();
        if (vis.isEmpty()) { debugVis = debugBox = debugThin = 0; return; }

        long sg = System.nanoTime();
        PoseStack ps = event.getPoseStack();
        Matrix4f pose = ps.last().pose();
        {
            Vector3f look = cam.getLookVector();
            double hl = Math.hypot(look.x(), look.z());
            camX = cp.x; camZ = cp.z;
            camCull = hl > 0.5;                                    // 俯仰超过 60° 就不裁
            if (camCull) { camFx = look.x() / hl; camFz = look.z() / hl; }
        }
        Matrix4f proj = RenderSystem.getProjectionMatrix();
        long tick = level.getGameTime();

        // 定住的块：没有缓存（或缓存缺了没加载的区块、或者放了太久地形可能变了）就重新烘；块还在长大的，烘好的快照过了 5 秒（或者时间被快进了）也重烘。
        // 每帧最多烘两块，免得卡顿
        int builds = 0;
        for (Visible v : vis) {
            if (!v.patch().settled(v.t())) continue;
            MeshKey key = new MeshKey(v.nail().id(), v.patch().index);
            Mesh m = MESHES.get(key);
            boolean terrain = m == null || (!m.complete && tick - m.heightsTick > 40) || tick - m.heightsTick > 600;
            // 长大很慢（前沿每分钟不到 1 格），烘好的快照不用换得那么勤（光柱在镜头 40 格内是现算的，只有地面用快照）：40 格内 6 秒、100 格内 12 秒、220 格内 40 秒、再远 2 分钟
            double every = v.dist() < LIVE_RANGE ? 6.0 : v.dist() < 100 ? 12.0 : v.dist() < 220 ? 40.0 : 120.0;
            boolean growing = m != null && !v.patch().grown(m.builtT) && Math.abs(v.t() - m.builtT) > every;
            if ((terrain || growing) && builds < 2) {
                builds++;
                debugBakes++;
                if (m == null) { m = new Mesh(); MESHES.put(key, m); }
                if (terrain) { HEIGHTS.put(key, new Heights(v.patch())); m.heightsTick = tick; }     // 重新查地面高度
                long tb = System.nanoTime();
                bake(m, v.patch(), heights(v.nail().id(), v.patch()), level, tick, v.t());
                debugBakeNanos += System.nanoTime() - tb;
            }
        }

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        double gs = (tick % 2_400_000L + pt) / 20.0;

        debugSeg[0] += System.nanoTime() - sg; sg = System.nanoTime();
        // 1. 地面泛白（贴在地表上，稍微往镜头方向偏一点，免得和地面打架）
        RenderSystem.disableCull();
        RenderSystem.enablePolygonOffset();
        RenderSystem.polygonOffset(-1.0f, -8.0f);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        B_IMM_DECAL.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int imm = 0;
        for (Visible v : vis) {
            Mesh m = MESHES.get(new MeshKey(v.nail().id(), v.patch().index));
            // 长大中的块地面也用烘好的（每 12 秒重烘一次跟上边缘；每帧现算整块地面太费）
            boolean liveDecal = !v.patch().settled(v.t()) || m == null;
            if (!liveDecal) {
                if (m.decal != null) drawVbo(m.decal, pose, proj, m.ox - cp.x, -cp.y, m.oz - cp.z, v.fade());
            } else if (v.patch().settled(v.t()) && m == null && v.dist() >= LIVE_RANGE) {
                // 还没烘好的远处块：等下一帧
            } else {
                imm += decal(B_IMM_DECAL, pose, v.patch(), heights(v.nail().id(), v.patch()), level, v.t(), cp.x, cp.y, cp.z, v.fade(), null);
            }
        }
        if (imm > 0) BufferUploader.drawWithShader(B_IMM_DECAL.end()); else B_IMM_DECAL.end().release();
        RenderSystem.polygonOffset(0f, 0f);
        RenderSystem.disablePolygonOffset();
        debugSeg[1] += System.nanoTime() - sg; sg = System.nanoTime();

        // 2. 光柱：镜头附近的现算（细条朝镜头、一直在闪），远的用烘好的静止版本；宽的盒子剔除背面，细条不剔除
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        B_IMM_PRISM.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        B_IMM_THIN.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int immBox = 0, immThin = 0;
        List<Mesh> farThin = new ArrayList<>();
        List<Visible> farVis = new ArrayList<>();
        Vector3f camLeft = new Vector3f(cam.getLeftVector()), camUp = new Vector3f(cam.getUpVector());
        RenderSystem.enableCull();
        for (Visible v : vis) {
            Mesh m = MESHES.get(new MeshKey(v.nail().id(), v.patch().index));
            boolean settled = v.patch().settled(v.t());
            if (!settled || v.dist() < LIVE_RANGE || m == null) {
                if (settled && m == null && v.dist() >= LIVE_RANGE) continue;       // 还没烘好的远处块：等下一帧
                long sb = System.nanoTime();
                int[] n2 = bars(B_IMM_PRISM, B_IMM_THIN, pose, v.patch(), heights(v.nail().id(), v.patch()), level, v.t(), cp.x, cp.y, cp.z,
                        v.fade(), null, true, cp);
                debugSeg[2] += System.nanoTime() - sb;
                if (v.patch().index == debugPatch) {
                    debugPatchVerts = n2[0] + n2[1];
                    Heights dh = heights(v.nail().id(), v.patch());
                    int mn = Integer.MAX_VALUE, mx = Integer.MIN_VALUE, miss = 0;
                    boolean[] mk = v.patch().mask();
                    for (int q = 0; q < mk.length; q++) {
                        if (!mk[q]) continue;
                        int g = dh.get(level, v.patch().minX() + q % v.patch().w(), v.patch().minZ() + q / v.patch().w());
                        if (g == Integer.MIN_VALUE) { miss++; continue; }
                        mn = Math.min(mn, g); mx = Math.max(mx, g);
                    }
                    debugGyMin = mn; debugGyMax = mx; debugGyMissing = miss;
                }
                immBox += n2[0];
                immThin += n2[1];
            } else {
                long sb = System.nanoTime();
                if (m.prism != null) drawVbo(m.prism, pose, proj, m.ox - cp.x, -cp.y, m.oz - cp.z, v.fade());
                if (m.thin != null) { farThin.add(m); farVis.add(v); }
                debugSeg[3] += System.nanoTime() - sb;
            }
            // 漂在空中的像素小方块（只在镜头附近现算）
            if (v.dist() < PIX_RANGE) {
                long sb = System.nanoTime();
                immThin += pixels(B_IMM_THIN, pose, v.patch(), heights(v.nail().id(), v.patch()), level, v.t(), gs, cp, camLeft, camUp,
                        v.fade() * (float) (1 - smooth((v.dist() - PIX_RANGE * 0.6) / (PIX_RANGE * 0.4))));
                debugSeg[4] += System.nanoTime() - sb;
            }
        }
        debugVis = vis.size(); debugBox = immBox; debugThin = immThin;
        sg = System.nanoTime();
        if (immBox > 0) BufferUploader.drawWithShader(B_IMM_PRISM.end()); else B_IMM_PRISM.end().release();
        RenderSystem.disableCull();
        for (int i = 0; i < farThin.size(); i++) {
            Mesh m = farThin.get(i);
            drawVbo(m.thin, pose, proj, m.ox - cp.x, -cp.y, m.oz - cp.z, farVis.get(i).fade());
        }
        if (immThin > 0) BufferUploader.drawWithShader(B_IMM_THIN.end()); else B_IMM_THIN.end().release();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        debugSeg[5] += System.nanoTime() - sg; sg = System.nanoTime();

        // 3. 发丝线、根部的白针和碎亮点、四角星（加色）
        RenderSystem.disableCull();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        B_STREAK.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        B_SPARK.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        int nfx = 0;
        for (Visible v : vis) {
            if (v.dist() > FX_RANGE) continue;
            nfx += sparkleFx(pose, cam, cp, v.patch(), heights(v.nail().id(), v.patch()), level, v.t(), gs,
                    v.fade() * (float) (1 - smooth((v.dist() - FX_RANGE * 0.6) / (FX_RANGE * 0.4))));
        }
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        if (nfx > 0) {
            RenderSystem.setShaderTexture(0, STREAK);
            BufferUploader.drawWithShader(B_STREAK.end());
            RenderSystem.setShaderTexture(0, SPARKLE);
            BufferUploader.drawWithShader(B_SPARK.end());
        } else {
            B_STREAK.end().release();
            B_SPARK.end().release();
        }

        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        debugSeg[6] += System.nanoTime() - sg;
    }

    private static void drawVbo(VertexBuffer vb, Matrix4f pose, Matrix4f proj, double dx, double dy, double dz, float alpha) {
        Matrix4f mv = new Matrix4f(pose).translate((float) dx, (float) dy, (float) dz);
        RenderSystem.setShaderColor(1f, 1f, 1f, alpha);
        vb.bind();
        vb.drawWithShader(mv, proj, RenderSystem.getShader());
        VertexBuffer.unbind();
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    private static void bake(Mesh m, Patch p, Heights hs, ClientLevel level, long tick, double t) {
        m.close();
        m.ox = p.minX();
        m.oz = p.minZ();
        boolean[] complete = {true};
        B_DECAL.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int n = decal(B_DECAL, null, p, hs, level, t, m.ox, 0, m.oz, 1f, complete);
        var rd = B_DECAL.end();
        if (n > 0) { m.decal = new VertexBuffer(VertexBuffer.Usage.STATIC); m.decal.bind(); m.decal.upload(rd); VertexBuffer.unbind(); }
        else rd.release();
        B_PRISM.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        B_THIN.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int[] nb = bars(B_PRISM, B_THIN, null, p, hs, level, t, m.ox, 0, m.oz, 1f, complete, false, null);
        var rp = B_PRISM.end();
        if (nb[0] > 0) { m.prism = new VertexBuffer(VertexBuffer.Usage.STATIC); m.prism.bind(); m.prism.upload(rp); VertexBuffer.unbind(); }
        else rp.release();
        var rt = B_THIN.end();
        if (nb[1] > 0) { m.thin = new VertexBuffer(VertexBuffer.Usage.STATIC); m.thin.bind(); m.thin.upload(rt); VertexBuffer.unbind(); }
        else rt.release();
        m.complete = complete[0];
        m.builtTick = tick;
        m.builtT = t;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        for (Mesh m : MESHES.values()) m.close();
        MESHES.clear();
        HEIGHTS.clear();
        SOUNDED.clear();
        SPIRES.clear();
    }

    // ---- 地面高度 ----

    /**
     * 地表高度（地面顶面的 y，和服务器的 MOTION_BLOCKING_NO_LEAVES 一样：不算树叶）；区块没加载返回 MIN_VALUE。
     * 客户端没有"不含树叶"的高度图（服务器只同步 MOTION_BLOCKING 和 WORLD_SURFACE，直接查会得到世界最底层），
     * 所以从 MOTION_BLOCKING 往下扫，跳过树叶和不挡路的东西（花草、藤蔓等），找到第一个挡路的方块或液体。
     * 高度图还是空的（刚收到区块）也返回 MIN_VALUE。
     */
    public static int ground(ClientLevel level, int bx, int bz) {
        if (!level.hasChunk(bx >> 4, bz >> 4)) return Integer.MIN_VALUE;
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        int min = level.getMinBuildHeight();
        // 区块刚传过来的那一下高度图还是空的，读出来是世界最底层：当成"还不知道"，下次再查
        // （以前当真缓存下来，光柱被画到地底下，烘好的网格也错 30 秒——快速飞进新区域时整块圣土不见，2026-11-13 查到）
        if (y <= min + 1) return Integer.MIN_VALUE;
        net.minecraft.core.BlockPos.MutableBlockPos p = new net.minecraft.core.BlockPos.MutableBlockPos(bx, y - 1, bz);
        for (int i = 0; i < 96 && p.getY() >= min; i++) {
            net.minecraft.world.level.block.state.BlockState st = level.getBlockState(p);
            if (!st.is(net.minecraft.tags.BlockTags.LEAVES) && (st.blocksMotion() || !st.getFluidState().isEmpty())) break;
            p.move(0, -1, 0);
        }
        return p.getY() + 1;
    }

    /** 每块圣土各列地面高度的缓存（每帧现算的块、光线和星点都要查，不能每次都往下扫）。重新烘的时候清掉，地形变了能跟上。 */
    private static final class Heights {
        static final int UNKNOWN = Integer.MIN_VALUE + 1;
        final Patch p;
        final int[] h;

        Heights(Patch p) {
            this.p = p;
            this.h = new int[p.w() * p.h()];
            java.util.Arrays.fill(h, UNKNOWN);
        }

        int get(ClientLevel level, int bx, int bz) {
            int i = bx - p.minX(), j = bz - p.minZ();
            if (i < 0 || j < 0 || i >= p.w() || j >= p.h()) return ground(level, bx, bz);
            int k = j * p.w() + i;
            int v = h[k];
            if (v == UNKNOWN || v == Integer.MIN_VALUE) { v = ground(level, bx, bz); h[k] = v; }
            return v;
        }

        private int[][] cv;

        /** 这一列地面以下（depth 格内）的洞穴地面：[地面 y, 头顶空间, 地面 y, 头顶空间, …]，没有就是空数组。 */
        int[] caves(ClientLevel level, int bx, int bz, int gy) {
            int i = bx - p.minX(), j = bz - p.minZ();
            if (i < 0 || j < 0 || i >= p.w() || j >= p.h() || gy == Integer.MIN_VALUE) return NONE;
            if (cv == null) cv = new int[p.w() * p.h()][];
            int k = j * p.w() + i;
            if (cv[k] == null) cv[k] = scanCaves(level, bx, bz, gy, (int) p.depth);
            return cv[k];
        }
    }

    private static final int[] NONE = new int[0];

    private static boolean open(net.minecraft.world.level.block.state.BlockState st) {
        return !st.blocksMotion() && st.getFluidState().isEmpty();
    }

    /** 从地面往下 depth 格找洞穴的地面（下面是实心方块、上面至少 2 格空），最多 4 层。 */
    private static int[] scanCaves(ClientLevel level, int bx, int bz, int gy, int depth) {
        net.minecraft.core.BlockPos.MutableBlockPos mp = new net.minecraft.core.BlockPos.MutableBlockPos();
        int[] out = new int[8];
        int n = 0;
        int min = Math.max(level.getMinBuildHeight() + 1, gy - depth);
        for (int y = gy - 2; y >= min && n < 8; y--) {
            if (!open(level.getBlockState(mp.set(bx, y, bz)))) continue;
            if (open(level.getBlockState(mp.set(bx, y - 1, bz)))) continue;
            int head = 0;
            while (head < 16 && open(level.getBlockState(mp.set(bx, y + head, bz)))) head++;
            if (head >= 2) { out[n++] = y; out[n++] = head; }
            y -= 1;
        }
        return n == 0 ? NONE : java.util.Arrays.copyOf(out, n);
    }

    private static final Map<MeshKey, Heights> HEIGHTS = new HashMap<>();

    private static Heights heights(UUID nail, Patch p) {
        return HEIGHTS.computeIfAbsent(new MeshKey(nail, p.index), k -> new Heights(p));
    }

    // ---- 闪现 ----

    /** 闪现期间（u = 0→1）这一帧是不是看得见：前面大半时有时无，最后 20% 一直在。 */
    private static boolean glitchVisible(long seed, double t, double u) {
        if (u >= 0.8) return true;
        return SanctifiedZones.hash01(seed, (int) Math.floor(t * 30), 7) > 0.38;
    }

    private static final int[][] DIRS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    /**
     * 地面泛白：每列顶面 2×2 小格（深浅随机），往低处露出来的台阶侧面也贴一层。
     * t：异象开始后的秒数（烘的时候传 MAX_VALUE = 全部定住）。返回顶点数。
     */
    private static int decal(BufferBuilder b, Matrix4f pose, Patch p, Heights hs, ClientLevel level, double t,
                             double ox, double oy, double oz, float alphaMul, boolean[] complete) {
        int verts = 0;
        long seed = p.seed ^ 0xDECA1L;
        final float R = 0.84f, G = 0.92f, B = 1.0f;
        int w = p.w(), hh = p.h();
        boolean[] mask = p.mask();
        float[] delay = p.delay();
        for (int j = 0; j < hh; j++) {
            for (int i = 0; i < w; i++) {
                int idx = j * w + i;
                if (!mask[idx]) continue;
                int bx = p.minX() + i, bz = p.minZ() + j;
                double ta = p.appear + delay[idx];
                if (t < ta) continue;
                float flash = 1f;
                if (t < ta + GLITCH && complete == null) {          // 烘的时候（complete != null）不闪
                    if (t < ta) continue;
                    double u = (t - ta) / GLITCH;
                    if (!glitchVisible(seed ^ idx, t, u)) continue;
                    flash = u < 0.8 ? 1.6f : 1f;
                }
                int gy = hs.get(level, bx, bz);
                if (gy == Integer.MIN_VALUE) { if (complete != null) complete[0] = false; continue; }
                int inside = 0;
                for (int[] d : DIRS) if (p.contains(bx + d[0], bz + d[1])) inside++;
                float base = Math.min(0.9f, (inside == 4 ? 0.50f : 0.32f) * alphaMul * flash);
                if (base <= 0.004f) continue;
                float y = gy + 0.01f;
                for (int sz = 0; sz < 2; sz++) {
                    for (int sx = 0; sx < 2; sx++) {
                        float a = base * (float) (0.45 + 0.55 * SanctifiedZones.hash01(seed, bx * 2 + sx, bz * 2 + sz));
                        float x0 = (float) (bx + sx * 0.5 - ox), z0 = (float) (bz + sz * 0.5 - oz), yy = (float) (y - oy);
                        v(b, pose, x0, yy, z0).color(R, G, B, a).endVertex();
                        v(b, pose, x0, yy, z0 + 0.5f).color(R, G, B, a).endVertex();
                        v(b, pose, x0 + 0.5f, yy, z0 + 0.5f).color(R, G, B, a).endVertex();
                        v(b, pose, x0 + 0.5f, yy, z0).color(R, G, B, a).endVertex();
                        verts += 4;
                    }
                }
                // 地下洞穴的地面也泛白（圣土块是立体的）
                int[] cv = hs.caves(level, bx, bz, gy);
                for (int c = 0; c < cv.length; c += 2) {
                    float cy = (float) (cv[c] + 0.01 - oy);
                    for (int sz = 0; sz < 2; sz++) {
                        for (int sx = 0; sx < 2; sx++) {
                            float a = Math.min(0.9f, base * 1.2f) * (float) (0.45 + 0.55 * SanctifiedZones.hash01(seed ^ 0xCAFEL, bx * 2 + sx, bz * 2 + sz));
                            float x0 = (float) (bx + sx * 0.5 - ox), z0 = (float) (bz + sz * 0.5 - oz);
                            v(b, pose, x0, cy, z0).color(R, G, B, a).endVertex();
                            v(b, pose, x0, cy, z0 + 0.5f).color(R, G, B, a).endVertex();
                            v(b, pose, x0 + 0.5f, cy, z0 + 0.5f).color(R, G, B, a).endVertex();
                            v(b, pose, x0 + 0.5f, cy, z0).color(R, G, B, a).endVertex();
                            verts += 4;
                        }
                    }
                }
                // 台阶侧面
                for (int[] d : DIRS) {
                    int ny = hs.get(level, bx + d[0], bz + d[1]);
                    if (ny == Integer.MIN_VALUE || ny >= gy) continue;
                    float y0 = (float) (Math.max(ny, gy - 3) - oy), y1 = (float) (gy + 0.01 - oy);
                    float a = base * 0.75f;
                    float e = 0.01f;
                    float x0, x1, z0, z1;
                    if (d[0] != 0) {
                        x0 = x1 = (float) ((d[0] < 0 ? bx - e : bx + 1 + e) - ox);
                        z0 = (float) (bz - oz); z1 = z0 + 1;
                    } else {
                        z0 = z1 = (float) ((d[1] < 0 ? bz - e : bz + 1 + e) - oz);
                        x0 = (float) (bx - ox); x1 = x0 + 1;
                    }
                    v(b, pose, x0, y0, z0).color(R, G, B, a * 0.35f).endVertex();
                    v(b, pose, x1, y0, z1).color(R, G, B, a * 0.35f).endVertex();
                    v(b, pose, x1, y1, z1).color(R, G, B, a).endVertex();
                    v(b, pose, x0, y1, z0).color(R, G, B, a).endVertex();
                    verts += 4;
                }
            }
        }
        return verts;
    }

    // ---- 光柱（2026-11-13 照夜里远看一簇的录屏做成尖塔，2026-11-14 照走进圣土里的录屏改成整片光柱林，并且随时间长大） ----

    /** 宽的（错开叠起来的扁长方块，画成盒子）/ 窄的细条。 */
    private static final int WIDE = 0, THIN = 1;
    /** 平涂的几种颜色：淡白、淡紫灰、淡蓝、纯白，外加很少的粉、青（录屏里偶尔有一两根带颜色的）。 */
    private static final float[][] PAL = {{0.93f, 0.95f, 0.99f}, {0.80f, 0.81f, 0.91f}, {0.79f, 0.88f, 0.99f}, {1f, 1f, 1f},
            {1.0f, 0.80f, 0.90f}, {0.64f, 0.94f, 1.0f}, {0.60f, 0.69f, 0.83f}};
    /** 现算（细条朝镜头、一直闪、边缘在长）只在镜头这么近的块上做，再远用烘好的静止版本（长大的块每 5 秒重烘一次）。 */
    private static final double LIVE_RANGE = 40;
    /** 像素小方块只画镜头这么近的。 */
    private static final double PIX_RANGE = 48;
    /** 整片铺开的矮光柱有多高：光柱上限的几分之几（尖塔之间、外圈都是这一层）。 */
    private static final double CARPET = 0.17;
    /** 前沿提前多少秒先飘起一层像素小方块（再过这么久这一格才冒出光柱）。 */
    private static final double PREVIEW = 120;

    /*
     * 动态（对照用户 2026-11-13 的录屏；原视频 30 帧/秒。把光柱里的一条竖线逐帧排开拼成"时间切片图"来看运动）：
     *   - 宽光柱的上边缘是平缓的斜线：一段段宽窄不一的小块像传送带一样匀速往上走（约每秒 0.14 个光柱上限，用同样的切片图对过），走到顶上被压扁消失（顶是干脆的平顶，高度不变），
     *     下面一直接上新的；整簇的轮廓不变。没有一升一缩的跳变——第一版按"顶升一小段就跳回"做成周期性跳回，每根一秒抽两次，用户否了；
     *   - 细线一直往上窜：约 1 H/秒，长 15–25% H，从中下部窜到顶上消失（切片图里是一条条干净的斜线）；
     *   - 根部的白针不跳，只是慢慢明暗呼吸。
     */
    /** 小块往上走的速度：每秒多少个光柱上限（maxHeight）。 */
    private static final double FLOW = 0.14;
    /** 每一小块多高：多少个光柱上限。 */
    private static final double SEG = 0.12;

    /** 光柱高度随块长大：刚冒出来是最终的一半，长足是全高。 */
    private static double heightGrow(Patch p, double t) {
        return 0.5 + 0.5 * p.growth(t);
    }

    /**
     * 这块里的"尖塔"（长足以后的样子）：{x, z, 高 H, 底半径 R}。每个融球圆心一座，第 0 座在块中心最高，别的矮一些；
     * 底半径就是那个圆的半径（2026-11-13 版的尖塔是一个窄锥，块一长大就铺成一大片——中间高、往外慢慢矮下去，录屏里走进去就是这样：
     * 远处中间是一排排高高的宽柱子像城市天际线，脚边是齐腰到一人多高的矮条）。
     */
    private static double[][] spires(Patch p) {
        return SPIRES.computeIfAbsent(p.seed, key -> {
            Random r = new Random(p.seed ^ 0x5B1EL);
            int n = p.blobs();
            double[][] out = new double[n][];
            for (int b = 0; b < n; b++) {
                double H = b == 0 ? p.maxHeight * (0.85 + 0.15 * r.nextDouble())
                        : p.maxHeight * (0.45 + 0.35 * r.nextDouble()) * Math.min(1.0, 0.3 + p.blobR(b) / p.blobR(0));
                out[b] = new double[]{p.blobX(b), p.blobZ(b), H, p.blobR(b) * (b == 0 ? 1.05 : 0.95)};
            }
            return out;
        });
    }

    private static final Map<Long, double[][]> SPIRES = new java.util.concurrent.ConcurrentHashMap<>();

    /** 此刻的尖塔：高度和底半径都跟着块长大（底半径不小于 1.5 格）。 */
    private static double[][] spiresNow(Patch p, double t) {
        double[][] base = spires(p);
        double gf = p.grow(t), hg = heightGrow(p, t);
        double[][] out = new double[base.length][];
        for (int b = 0; b < base.length; b++) out[b] = new double[]{base[b][0], base[b][1], base[b][2] * hg, Math.max(1.5, base[b][3] * gf)};
        return out;
    }

    /** 每个随机量单独哈希（不按顺序抽随机数）：块长大、数量变多的时候，已经有的那些不会全部换位置。 */
    private static double h(long s, int k) {
        return SanctifiedZones.hash01(s, k, 0x51);
    }

    /**
     * 光柱：每一格（已经出现的）立 0–2 根，所以整块都铺满——尖塔范围里密而高（中间最高、往外一根比一根矮），外圈和尖塔之间是一层矮的；
     * 宽窄悬殊——宽的是一段段宽窄不一、左右错开叠起来的扁长方块（顶上成阶梯），窄的是一根根细条；平涂淡白 / 淡紫灰 / 淡蓝，边缘清楚。
     * <p>
     * 每根由一段段小块叠成；live（现算，镜头附近）时这些小块匀速往上走、到顶压扁消失（见上面的 FLOW），细条绕竖轴朝向镜头；
     * 不是 live（烘进缓冲）：细条画成十字交叉的两片，不动。宽的写进 boxes（剔除背面），窄的写进 thin（不剔除）。
     * 新长出来的格子（刚冒出来的那一下）乱跳、忽白忽青几下再定住。块长到一定程度以后还有几根大块的半透明光柱。返回 {boxes 顶点数, thin 顶点数}。
     */
    private static int[] bars(BufferBuilder boxes, BufferBuilder thin, Matrix4f pose, Patch p, Heights hs, ClientLevel level, double t,
                              double ox, double oy, double oz, float alphaMul, boolean[] complete, boolean live, Vec3 cam) {
        int[] out = new int[2];
        if (p.cells() == 0) return out;
        boolean[] mask = p.mask();
        float[] delay = p.delay(), rel = p.rel();
        double gf = p.grow(t), hg = heightGrow(p, t);
        double[][] sps = spiresNow(p, t);
        double carpet = p.maxHeight * CARPET * hg, peak = sps[0][2];
        double sev = 0.6 + 0.4 * p.severity;
        int w = p.w(), hh = p.h();
        for (int j = 0; j < hh; j++) {
            for (int i = 0; i < w; i++) {
                int idx = j * w + i;
                if (!mask[idx]) continue;
                double tc = p.appear + delay[idx];
                if (t < tc) continue;
                int bx = p.minX() + i, bz = p.minZ() + j;
                if (live && behind(bx + 0.5, bz + 0.5)) continue;
                // 这一格离"现在的边缘"多近（0 = 圆心，1 = 现在的边缘）、在不在尖塔里、这里光柱大概多高
                double dn = Math.min(1, rel[idx] / gf);
                double core = 0, hf = carpet * (1 - 0.55 * dn * dn * dn);
                for (double[] sp : sps) {
                    double d = Math.hypot(bx + 0.5 - sp[0], bz + 0.5 - sp[1]) / sp[3];
                    if (d < 1) { core = Math.max(core, 1 - d); hf = Math.max(hf, sp[2] * Math.pow(1 - d, 0.85)); }
                }
                long cs = p.seed ^ (idx * 0x9E3779B97F4A7C15L);
                int count = (int) Math.floor((0.50 + 1.0 * core) * sev + h(cs, 0));
                int gy = Integer.MIN_VALUE;
                for (int q = 0; q < count; q++) {
                    long bs = cs ^ ((q + 1) * 0x632BE59BD9B4E019L);
                    double cx = bx + 0.1 + 0.8 * h(bs, 1), cz = bz + 0.1 + 0.8 * h(bs, 2);
                    double hr = h(bs, 3), wr = h(bs, 4), colR = h(bs, 5), s1 = h(bs, 6), s2 = h(bs, 7), s3 = h(bs, 8), s4 = h(bs, 9);
                    boolean spike = core > 0.45 && s4 < 0.05;                         // 少数几根特别高的细条，从顶上冒出来
                    int kind = !spike && s1 < 0.22 + 0.46 * core ? WIDE : THIN;
                    double ta = tc + 0.25 * h(bs, 10);
                    if (t < ta) continue;
                    boolean appearing = live && t < ta + GLITCH;                      // 烘的时候不闪（快照里正在闪的当成已经定住）
                    double u = 1;
                    if (appearing) {
                        u = (t - ta) / GLITCH;
                        if (!glitchVisible(bs, t, u)) continue;
                    }
                    if (gy == Integer.MIN_VALUE) {
                        gy = hs.get(level, bx, bz);
                        if (gy == Integer.MIN_VALUE) { if (complete != null) complete[0] = false; break; }
                    }
                    double hgt = spike ? Math.max(hf, peak) * (0.85 + 0.3 * hr)
                            : hf * (core > 0 ? 0.42 + 0.58 * Math.pow(hr, 0.7) : 0.28 + 0.72 * Math.pow(hr, 0.8));
                    // 整片里散着一些很高的细线（录屏里脚边的矮条中间不时有一根细线一直伸到画面顶上）
                    boolean tallLine = kind == THIN && !spike && s4 > 0.9;
                    if (tallLine) hgt = Math.max(hgt, peak * (0.45 + 0.6 * hr));
                    hgt = Math.max(0.45, hgt);
                    // 录屏里天际线那一排宽柱子有白的、淡蓝的，也夹着一些深一点的灰蓝（看得出前后层次）
                    float[] col = PAL[colR < 0.26 ? 0 : colR < 0.52 ? 1 : colR < 0.78 ? 2 : colR < 0.84 ? 3 : colR < 0.96 ? (kind == WIDE ? 6 : 2) : colR < 0.98 ? 4 : 5];
                    float a = alphaMul * (kind == WIDE ? 0.70f : 0.78f) * (col == PAL[1] ? 0.88f : 1f);
                    double jit = 0;                                   // 刚冒出来闪现时，各段左右错开多少
                    boolean flash = appearing && u < 0.8;
                    if (flash) {
                        int frame = (int) Math.floor(t * 30);
                        double g1 = SanctifiedZones.hash01(bs, frame, 1), g2 = SanctifiedZones.hash01(bs, frame, 2);
                        hgt *= 0.35 + 0.9 * g1;
                        col = g2 > 0.6 ? PAL[3] : g2 > 0.25 ? new float[]{0.55f, 0.95f, 1f} : new float[]{0.85f, 0.75f, 1f};
                        jit = (SanctifiedZones.hash01(bs, frame, 3) - 0.5) * 0.9;
                        a = Math.min(1f, a * 1.2f);
                    }
                    double y0 = gy - 0.3, top = Math.max(gy + 0.4, gy + hgt);
                    // 横向的朝向：现算时朝镜头，烘的时候按随机数定（宽的盒子用 X / Z 轴向）
                    double rx = 1, rz = 0;
                    if (live && cam != null) {
                        double dx = cx - cam.x, dz = cz - cam.z, l = Math.hypot(dx, dz);
                        if (l > 1e-4) { rx = -dz / l; rz = dx / l; }
                    }
                    // 一段段小块：第 n 块在 [y0 + (n + sc)·L, y0 + (n + 1 + sc)·L]（截在 [y0, top] 里），sc 随时间匀速增大 = 整体往上走
                    double L = SEG * p.maxHeight * (0.75 + 0.5 * s4);
                    double sc = s2 * 13.7 + (live && !flash ? t * FLOW * p.maxHeight / L : 0);
                    int n0 = (int) Math.floor(-sc), n1 = (int) Math.floor((top - y0) / L - sc);
                    // 宽度按这里的光柱高度算（尖塔里粗、外圈细），夹在合理范围里
                    double ref = Math.max(2.5, hf);
                    double wd = clamp(ref * (0.05 + 0.08 * Math.pow(wr, 1.2)), 0.15, 2.0), dp = wd * (0.35 + 0.5 * s2);
                    double hw = tallLine ? 0.012 + 0.012 * wr : clamp(ref * (0.003 + 0.008 * wr), 0.015, 0.12);
                    boolean alongX = s3 < 0.5;
                    for (int n = n0; n <= n1; n++) {
                        double ya = Math.max(y0, y0 + (n + sc) * L), yb = Math.min(top, y0 + (n + 1 + sc) * L);
                        if (yb - ya < 0.02) continue;
                        long ns = bs ^ (n * 0x632BE59BD9B4E019L);
                        double g1 = SanctifiedZones.hash01(ns, 1, 1), g2 = SanctifiedZones.hash01(ns, 2, 1), g3 = SanctifiedZones.hash01(ns, 3, 1), g4 = SanctifiedZones.hash01(ns, 4, 1);
                        double hfr = (0.5 * (ya + yb) - y0) / (top - y0);      // 0 = 底，1 = 顶
                        float br = (float) (0.08 + 0.32 * g3 * hfr);           // 越往上越白
                        float[] cc = {col[0] + (1 - col[0]) * br, col[1] + (1 - col[1]) * br, col[2] + (1 - col[2]) * br};
                        if (kind == WIDE) {
                            double sw = wd * (0.45 + 0.55 * g1) * (1.1 - 0.45 * hfr), off = (g2 - 0.5) * 0.45 * wd + jit;
                            double bxc = cx + (alongX ? off : 0), bzc = cz + (alongX ? 0 : off);
                            double bw = alongX ? sw : dp, bd = alongX ? dp : sw;
                            if (live) {
                                // 现算时画成一片朝镜头的平面（宽 = 盒子在镜头横向上的投影宽度）：各面本来就是同一个颜色，看起来和盒子一样，
                                // 顶点只要 1/5（2026-11-14 块变大以后近处顶点太多掉帧）；最上面一段再加一个顶面（从上往下看时看得到）
                                double ext = bw * Math.abs(rx) + bd * Math.abs(rz);
                                out[1] += strip(thin, pose, bxc - ox, bzc - oz, 0, ext * 0.5, ya - oy, yb - oy, cc, a * (n == n0 ? 0.85f : 1f), a, true, rx, rz);
                                if (yb >= top - 1e-6) out[0] += topFace(boxes, pose, bxc - ox, bzc - oz, bw, bd, yb - oy, cc, a);
                            } else {
                                out[0] += flatBox(boxes, pose, bxc - ox, bzc - oz, bw, bd, ya - oy, yb - oy, cc, a * (n == n0 ? 0.85f : 1f), a);
                            }
                        } else {
                            if (g4 < 0.12 && n != n0) continue;               // 细条上偶尔有缺口（跟着一起往上走）
                            double sw = hw * (0.6 + 0.6 * g1) * (1.1 - 0.3 * hfr), off = (g2 - 0.5) * 0.12 + jit;
                            out[1] += strip(thin, pose, cx - ox, cz - oz, off, sw, ya - oy, yb - oy, cc, a, a, live, rx, rz);
                        }
                    }
                    // 地下洞穴里也立着光柱（不超过洞顶，不闪）
                    int[] cv = hs.caves(level, bx, bz, gy);
                    for (int ci = 0; ci < cv.length; ci += 2) {
                        double fy = cv[ci], hc = Math.min(hgt * 0.7, cv[ci + 1] - 0.25);
                        if (hc < 0.6) continue;
                        if (kind == WIDE) {
                            out[0] += flatBox(boxes, pose, cx - ox, cz - oz, wd, wd * 0.4, fy - 0.3 - oy, fy + hc - oy, col, a, a);
                        } else {
                            out[1] += strip(thin, pose, cx - ox, cz - oz, 0, hw, fy - 0.3 - oy, fy + hc - oy, col, a, a, live, rx, rz);
                        }
                    }
                }
            }
        }
        out[0] += bigColumns(boxes, pose, p, hs, level, t, ox, oy, oz, alphaMul, live, peak);
        return out;
    }

    private static final float[] BIG = {0.88f, 0.93f, 1.0f};

    /**
     * 大块的半透明光柱（录屏龙那一段：一两格宽、比别的光柱高出一截的乳白色半透明柱子，下面浓、往上越来越淡）。
     * 块越大越多（每 200 格一根，最多 6 根），而且要长到一定程度才一根根冒出来（"影响越大越明显"），冒出来时闪几下。写进 boxes，返回顶点数。
     */
    private static int bigColumns(BufferBuilder boxes, Matrix4f pose, Patch p, Heights hs, ClientLevel level, double t,
                                  double ox, double oy, double oz, float alphaMul, boolean live, double peak) {
        int n = (int) Math.min(6, Math.round(p.cells() / 200.0));
        if (n == 0) return 0;
        int verts = 0;
        double gr = p.growth(t), gf = p.grow(t);
        for (int k = 0; k < n; k++) {
            long s = p.seed ^ (0xB16C011L + k * 0x9E3779B97F4A7C15L);
            double need = 0.10 + 0.80 * (k + h(s, 1)) / n;                   // 长到这个进度才冒出来
            if (gr < need) continue;
            double tk = p.timeAtGrowth(need);
            double ang = Math.PI * 2 * h(s, 2), rr = 0.6 * p.blobR(0) * gf * Math.sqrt(h(s, 3));
            double cx = p.blobX(0) + Math.cos(ang) * rr, cz = p.blobZ(0) + Math.sin(ang) * rr;
            int bx = (int) Math.floor(cx), bz = (int) Math.floor(cz);
            if (!p.active(bx, bz, t)) continue;
            int gy = hs.get(level, bx, bz);
            if (gy == Integer.MIN_VALUE) continue;
            float a = alphaMul * 0.24f;
            double jit = 0;
            if (live && t < tk + GLITCH * 2) {
                double u = (t - tk) / (GLITCH * 2);
                if (!glitchVisible(s, t, u)) continue;
                if (u < 0.8) { jit = (SanctifiedZones.hash01(s, (int) Math.floor(t * 30), 3) - 0.5) * 1.2; a *= 1.5f; }
            }
            double W = 0.9 + 1.5 * h(s, 4), D = W * (0.6 + 0.4 * h(s, 5)), H = Math.max(4.0, peak * (1.2 + 0.7 * h(s, 6)));
            double x = cx + jit - ox, z = cz - oz, y0 = gy - 0.3 - oy, ym = gy + 0.55 * H - oy, y1 = gy + H - oy;
            verts += flatBox(boxes, pose, x, z, W, D, y0, ym, BIG, a, a * 0.7f);
            verts += flatBox(boxes, pose, x, z, W, D, ym, y1, BIG, a * 0.7f, 0f);
        }
        return verts;
    }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : Math.min(hi, v); }

    /** 这一帧镜头的水平位置和水平朝向（低头 / 抬头太厉害时不裁）。 */
    private static double camX, camZ, camFx, camFz;
    private static boolean camCull;

    /** (x, z) 这一列在镜头背后 4 格以外（现算的东西跳过它，省一半顶点）。 */
    private static boolean behind(double x, double z) {
        return camCull && (x - camX) * camFx + (z - camZ) * camFz < -4.0;
    }

    /** 平涂的盒子（四个侧面 + 顶，不画底），各面同一个颜色（参考里的条是平的，看不出明暗面），顶面稍亮。返回顶点数。 */
    private static int flatBox(BufferBuilder b, Matrix4f pose, double cx, double cz, double w, double d, double y0, double y1, float[] c, float a0, float a1) {
        float x0 = (float) (cx - w / 2), x1 = (float) (cx + w / 2), z0 = (float) (cz - d / 2), z1 = (float) (cz + d / 2);
        float fy0 = (float) y0, fy1 = (float) y1, r = c[0], g = c[1], bl = c[2];
        quadC(b, pose, x0, z0, x0, z1, fy0, fy1, r, g, bl, a0, a1);
        quadC(b, pose, x1, z1, x1, z0, fy0, fy1, r, g, bl, a0, a1);
        quadC(b, pose, x1, z0, x0, z0, fy0, fy1, r, g, bl, a0, a1);
        quadC(b, pose, x0, z1, x1, z1, fy0, fy1, r, g, bl, a0, a1);
        float tr = Math.min(1f, r * 1.04f), tg = Math.min(1f, g * 1.04f), tb = Math.min(1f, bl * 1.04f);
        v(b, pose, x0, fy1, z0).color(tr, tg, tb, a1).endVertex();
        v(b, pose, x0, fy1, z1).color(tr, tg, tb, a1).endVertex();
        v(b, pose, x1, fy1, z1).color(tr, tg, tb, a1).endVertex();
        v(b, pose, x1, fy1, z0).color(tr, tg, tb, a1).endVertex();
        return 20;
    }

    /** 盒子的顶面（朝上，剔除背面时从下面看不到）。返回顶点数。 */
    private static int topFace(BufferBuilder b, Matrix4f pose, double cx, double cz, double w, double d, double y, float[] c, float a) {
        float x0 = (float) (cx - w / 2), x1 = (float) (cx + w / 2), z0 = (float) (cz - d / 2), z1 = (float) (cz + d / 2), fy = (float) y;
        float tr = Math.min(1f, c[0] * 1.04f), tg = Math.min(1f, c[1] * 1.04f), tb = Math.min(1f, c[2] * 1.04f);
        v(b, pose, x0, fy, z0).color(tr, tg, tb, a).endVertex();
        v(b, pose, x0, fy, z1).color(tr, tg, tb, a).endVertex();
        v(b, pose, x1, fy, z1).color(tr, tg, tb, a).endVertex();
        v(b, pose, x1, fy, z0).color(tr, tg, tb, a).endVertex();
        return 4;
    }

    /** 竖直的面：从外面看 (xa, za) 在左、(xb, zb) 在右（逆时针 = 正面）；底边 a0、顶边 a1。 */
    private static void quadC(BufferBuilder b, Matrix4f pose, float xa, float za, float xb, float zb, float y0, float y1, float r, float g, float bl, float a0, float a1) {
        v(b, pose, xa, y0, za).color(r, g, bl, a0).endVertex();
        v(b, pose, xb, y0, zb).color(r, g, bl, a0).endVertex();
        v(b, pose, xb, y1, zb).color(r, g, bl, a1).endVertex();
        v(b, pose, xa, y1, za).color(r, g, bl, a1).endVertex();
    }

    /**
     * 细条：live 时一片朝镜头（横向 (rx, rz)，off 是沿横向的错位），否则十字交叉的两片（烘进缓冲，从哪边看都有）。不剔除背面。
     */
    private static int strip(BufferBuilder b, Matrix4f pose, double x, double z, double off, double hw, double y0, double y1,
                             float[] c, float a0, float a1, boolean live, double rx, double rz) {
        float r = c[0], g = c[1], bl = c[2], fy0 = (float) y0, fy1 = (float) y1;
        if (live) {
            double cx = x + rx * off, cz = z + rz * off;
            float xa = (float) (cx - rx * hw), za = (float) (cz - rz * hw), xb = (float) (cx + rx * hw), zb = (float) (cz + rz * hw);
            v(b, pose, xa, fy0, za).color(r, g, bl, a0).endVertex();
            v(b, pose, xb, fy0, zb).color(r, g, bl, a0).endVertex();
            v(b, pose, xb, fy1, zb).color(r, g, bl, a1).endVertex();
            v(b, pose, xa, fy1, za).color(r, g, bl, a1).endVertex();
            return 4;
        }
        float x0 = (float) (x + off - hw), x1 = (float) (x + off + hw), z0 = (float) (z - hw), z1 = (float) (z + hw), xc = (float) (x + off), zc = (float) z;
        v(b, pose, x0, fy0, zc).color(r, g, bl, a0).endVertex();
        v(b, pose, x1, fy0, zc).color(r, g, bl, a0).endVertex();
        v(b, pose, x1, fy1, zc).color(r, g, bl, a1).endVertex();
        v(b, pose, x0, fy1, zc).color(r, g, bl, a1).endVertex();
        v(b, pose, xc, fy0, z0).color(r, g, bl, a0).endVertex();
        v(b, pose, xc, fy0, z1).color(r, g, bl, a0).endVertex();
        v(b, pose, xc, fy1, z1).color(r, g, bl, a1).endVertex();
        v(b, pose, xc, fy1, z0).color(r, g, bl, a1).endVertex();
        return 8;
    }

    // ---- 漂在空中的像素小方块（2026-11-14 照走进圣土的录屏加的） ----

    private static final float[] PIX_WHITE = {0.97f, 0.98f, 1f}, PIX_ICE = {0.80f, 0.90f, 1f}, PIX_LILAC = {0.88f, 0.84f, 0.98f};

    /**
     * 录屏里圣土块的外圈飘着一大片大小不一的白色 / 淡蓝小方块（有的是竖着的小长条），悬在离地 0 到一人多高的空中，像光柱碎成了像素；
     * 块往外长的时候，前沿（再过 PREVIEW 秒就要冒出光柱的那一圈）先飘起一层，越临近越密。
     * 每个小方块慢慢往上飘一小段、淡入淡出（1.2–2.6 秒一轮），下一轮换一个地方——没有跳变。平涂、朝镜头，写进 thin。返回顶点数。
     */
    private static int pixels(BufferBuilder b, Matrix4f pose, Patch p, Heights hs, ClientLevel level, double t, double gs, Vec3 cp,
                              Vector3f left, Vector3f up, float alphaMul) {
        if (alphaMul <= 0.01f || p.cells() == 0) return 0;
        int verts = 0;
        boolean[] mask = p.mask();
        float[] delay = p.delay(), rel = p.rel();
        double gf = p.grow(t), hp = Math.max(1.8, p.maxHeight * CARPET * heightGrow(p, t) * 1.4);
        int w = p.w(), hh = p.h();
        for (int j = 0; j < hh; j++) {
            for (int i = 0; i < w; i++) {
                int idx = j * w + i;
                if (!mask[idx]) continue;
                double tc = p.appear + delay[idx], wgt;
                if (t < tc) {
                    if (tc - t > PREVIEW || t < p.appear) continue;
                    wgt = 0.85 * (1 - (tc - t) / PREVIEW);
                } else {
                    wgt = 0.06 + 0.70 * smooth((Math.min(1, rel[idx] / gf) - 0.6) / 0.38);
                }
                int bx = p.minX() + i, bz = p.minZ() + j;
                if (Math.abs(bx + 0.5 - cp.x) > PIX_RANGE || Math.abs(bz + 0.5 - cp.z) > PIX_RANGE || behind(bx + 0.5, bz + 0.5)) continue;
                long cs = p.seed ^ 0x9A1L ^ (idx * 0xC2B2AE3D27D4EB4FL);
                int count = (int) Math.floor(wgt + h(cs, 0));
                if (count == 0) continue;
                int gy = hs.get(level, bx, bz);
                if (gy == Integer.MIN_VALUE) continue;
                for (int q = 0; q < count; q++) {
                    long ps = cs ^ ((q + 1) * 0x632BE59BD9B4E019L);
                    double period = 1.2 + 1.4 * h(ps, 1), ph = gs / period + h(ps, 2);
                    double cyc = Math.floor(ph), u = ph - cyc;
                    long qs = ps ^ ((long) cyc * 0x9E3779B97F4A7C15L);
                    double x = bx + h(qs, 1) - cp.x, z = bz + h(qs, 2) - cp.z;
                    double y = gy + 0.2 + hp * Math.pow(h(qs, 3), 0.9) + u * (0.25 + 0.5 * h(qs, 4)) - cp.y;
                    double sx = 0.05 + 0.12 * Math.pow(h(qs, 5), 1.5), sy = h(qs, 6) < 0.3 ? sx * (1.8 + 1.4 * h(qs, 7)) : sx;
                    // 贴着镜头的不画（离得太近会变成一大块），2.5–5 格之间渐淡
                    double near = Math.sqrt(x * x + y * y + z * z);
                    float a = alphaMul * (float) (0.85 * Math.pow(Math.sin(Math.PI * u), 0.7) * smooth((near - 2.5) / 2.5));
                    if (a < 0.02f) continue;
                    double cr = h(qs, 8);
                    float[] c = cr < 0.55 ? PIX_WHITE : cr < 0.9 ? PIX_ICE : PIX_LILAC;
                    float lx = (float) (left.x * sx), ly = (float) (left.y * sx), lz = (float) (left.z * sx);
                    float ux = (float) (up.x * sy), uy = (float) (up.y * sy), uz = (float) (up.z * sy);
                    float px = (float) x, py = (float) y, pz = (float) z;
                    v(b, pose, px + lx + ux, py + ly + uy, pz + lz + uz).color(c[0], c[1], c[2], a).endVertex();
                    v(b, pose, px + lx - ux, py + ly - uy, pz + lz - uz).color(c[0], c[1], c[2], a).endVertex();
                    v(b, pose, px - lx - ux, py - ly - uy, pz - lz - uz).color(c[0], c[1], c[2], a).endVertex();
                    v(b, pose, px - lx + ux, py - ly + uy, pz - lz + uz).color(c[0], c[1], c[2], a).endVertex();
                    verts += 4;
                }
            }
        }
        return verts;
    }

    // ---- 加色的细节：发丝线、根部的白针和碎亮点、四角星、地面闪点（只在镜头附近、已经出现的格子上） ----

    private static final float[] WHITE = {1f, 1f, 1f}, ICE = {0.86f, 0.95f, 1f}, CYAN = {0.55f, 0.95f, 1f}, LILAC = {0.95f, 0.90f, 1f};

    /**
     * 照录屏：
     * <ul>
     *   <li>极细的发丝线：一直往上窜，有一部分头上挂一个青色小亮点；</li>
     *   <li>尖塔根部密密的白色短针（慢慢明暗呼吸），和贴着地面往上冒、一闪一闪的碎亮点；</li>
     *   <li>四角星：大多是小的，少数大的、竖向光芒更长，一闪一闪，有的带一点淡紫；</li>
     *   <li>地面上撒满一闪一闪的小亮点（2026-11-14 录屏里圣土的地面是淡蓝白、密密地闪着细碎的光点）。</li>
     * </ul>
     * 数量都跟着尖塔（块）长大变多；每一个的随机量单独哈希，变多的时候已有的不挪位置。返回画了多少个。
     */
    private static int sparkleFx(Matrix4f pose, Camera cam, Vec3 cp, Patch p, Heights hs, ClientLevel level, double t, double gs, float alpha) {
        if (alpha <= 0.01f) return 0;
        if (p.cells() == 0) return 0;
        int count = 0;
        Vector3f left = new Vector3f(cam.getLeftVector()), up = new Vector3f(cam.getUpVector());
        double[] pos = new double[3];
        double[][] sps = spiresNow(p, t);
        for (int b = 0; b < sps.length; b++) {
            double[] sp = sps[b];
            double SH = sp[2], rc = sp[3];
            long bseed = p.seed ^ 0x5157A5L ^ (b * 0x9E3779B97F4A7C15L);

            // 细线：一直往上窜（录屏实测约 1 H/秒，长 15–25% H），从中下部窜到顶上（约 1.25 H）消失；有的头上挂一个青色小亮点
            int nHair = (int) Math.round(rc * rc * 0.45) + 2;
            for (int k = 0; k < nHair; k++) {
                long s = bseed ^ (k * 0x632BE59BD9B4E019L + 1);
                double ang = h(s, 1) * Math.PI * 2, ur = h(s, 2), hr = h(s, 3), r1 = h(s, 4), r2 = h(s, 5), r3 = h(s, 6);
                double knot = h(s, 7), phase = h(s, 8), speedR = h(s, 9);
                if (!spot(p, hs, level, t, sp, ang, rc * 0.85 * Math.sqrt(ur), pos)) continue;
                double x = pos[0] - cp.x, z = pos[1] - cp.z, gy = pos[2];
                double top = SH * (0.70 + 0.55 * hr);                            // 窜到多高消失
                double start = top * (0.15 + 0.35 * r2);                         // 从多高冒出来
                double len = SH * (0.15 + 0.10 * r3), v = SH * (0.85 + 0.30 * speedR);
                double travel = top - start + len;
                double ph = frac(gs * v / travel + phase);
                double head = gy + start + ph * travel;
                double y0 = Math.max(gy + start, head - len), y1 = Math.min(gy + top, head);
                if (y1 - y0 < 0.05) continue;
                double hw = Math.max(0.012, SH * (0.0015 + 0.002 * r3));
                float a = alpha * 0.95f * (float) (1 - smooth((ph - 0.8) / 0.2));
                vribbon(B_STREAK, pose, x, y0 - cp.y, y1 - cp.y, z, hw, a, r1 < 0.75 ? WHITE : ICE);
                count++;
                if (knot < 0.2 && head <= gy + top) {
                    float sz = (float) (SH * (0.006 + 0.004 * r1));
                    star(pose, left, up, (float) x, (float) (head - cp.y), (float) z, sz, sz * 1.6f, CYAN, a);
                    count++;
                }
            }

            // 根部的白针：尖塔里密密的一片，不跳，只是慢慢明暗呼吸（周期 1.5–4 秒）
            int nNeedle = (int) Math.round(rc * rc * 1.1);
            for (int k = 0; k < nNeedle; k++) {
                long s = bseed ^ (k * 0x632BE59BD9B4E019L + 2);
                double ang = h(s, 1) * Math.PI * 2, ur = h(s, 2), hr = h(s, 3), rate = 3 + 6 * h(s, 4), fx = h(s, 5);
                if (!spot(p, hs, level, t, sp, ang, rc * 1.05 * Math.sqrt(ur), pos)) continue;
                float br = (float) (0.55 + 0.45 * Math.sin(Math.PI * 2 * (gs / (1.5 + rate * 0.3) + fx * 3.1)));
                double hn = Math.max(0.15, SH * (0.01 + 0.05 * hr * hr));
                vribbon(B_STREAK, pose, pos[0] - cp.x, pos[2] - 0.05 - cp.y, pos[2] + hn - cp.y, pos[1] - cp.z, 0.02, 0.9f * alpha * br, WHITE);
                count++;
            }

            // 贴着地面往上冒的碎亮点
            int nGlit = (int) Math.round(rc * rc * 0.7);
            for (int k = 0; k < nGlit; k++) {
                long s = bseed ^ (k * 0x632BE59BD9B4E019L + 3);
                double ang = h(s, 1) * Math.PI * 2, ur = h(s, 2), rise = SH * (0.04 + 0.10 * h(s, 3)), period = 1.0 + 1.6 * h(s, 4);
                double phase = h(s, 5), size = 0.035 + 0.05 * h(s, 6);
                if (!spot(p, hs, level, t, sp, ang, rc * Math.sqrt(ur), pos)) continue;
                double ph = frac(gs / period + phase);
                float a = (float) (Math.sin(Math.PI * ph) * (0.6 + 0.4 * Math.sin(gs * 6 + k))) * alpha;
                if (a <= 0.02f) continue;
                float sz = (float) size;
                star(pose, left, up, (float) (pos[0] - cp.x), (float) (pos[2] + 0.05 + ph * rise - cp.y), (float) (pos[1] - cp.z), sz, sz, WHITE, a);
                count++;
            }

            // 四角星：多数小、少数大（竖向更长），散在尖塔周围、地面到 1.1 H 的高度
            int nSpark = (int) Math.round(rc * 2.2) + 3;
            for (int k = 0; k < nSpark; k++) {
                long s = bseed ^ (k * 0x632BE59BD9B4E019L + 4);
                double ang = h(s, 1) * Math.PI * 2, ur = h(s, 2), hy = h(s, 3), period = 1.2 + 1.8 * h(s, 4);
                double phase = h(s, 5), big = h(s, 6), szr = h(s, 7), tint = h(s, 8);
                double tw = Math.sin(Math.PI * 2 * (gs / period + phase));
                if (tw <= 0) continue;
                if (!spot(p, hs, level, t, sp, ang, rc * 1.4 * Math.sqrt(ur), pos)) continue;
                tw = Math.pow(tw, 3);
                double y = pos[2] + 0.4 + hy * SH * 1.1;
                double size = big < 0.14 ? SH * (0.03 + 0.04 * szr) : SH * (0.007 + 0.013 * szr);
                size = Math.max(size, big < 0.14 ? 0.25 : 0.07);
                float sz = (float) (size * (0.55 + 0.45 * tw));
                star(pose, left, up, (float) (pos[0] - cp.x), (float) (y - cp.y), (float) (pos[1] - cp.z), sz, sz * (big < 0.14 ? 1.7f : 1.25f),
                        tint < 0.3 ? LILAC : WHITE, (float) tw * alpha);
                count++;
            }
        }

        // 地面闪点：镜头 32 格内、已经出现的格子上，每格 0–1 个，一闪一闪（不动）
        boolean[] mask = p.mask();
        float[] delay = p.delay();
        int w = p.w(), hh = p.h();
        for (int j = 0; j < hh; j++) {
            for (int i = 0; i < w; i++) {
                int idx = j * w + i;
                if (!mask[idx] || t < p.appear + delay[idx] + GLITCH) continue;
                int bx = p.minX() + i, bz = p.minZ() + j;
                double dx = bx + 0.5 - cp.x, dz = bz + 0.5 - cp.z;
                if (dx * dx + dz * dz > 32 * 32 || behind(bx + 0.5, bz + 0.5)) continue;
                long s = p.seed ^ 0x6C177E5L ^ (idx * 0xC2B2AE3D27D4EB4FL);
                if (h(s, 0) > 0.55) continue;
                double tw = Math.sin(Math.PI * 2 * (gs / (1.5 + 2.5 * h(s, 1)) + h(s, 2)));
                if (tw <= 0.05) continue;
                int gy = hs.get(level, bx, bz);
                if (gy == Integer.MIN_VALUE) continue;
                float sz = (float) (0.03 + 0.035 * h(s, 3));
                star(pose, left, up, (float) (bx + h(s, 4) - cp.x), (float) (gy + 0.04 - cp.y), (float) (bz + h(s, 5) - cp.z), sz, sz,
                        h(s, 6) < 0.7 ? WHITE : ICE, (float) (tw * tw * tw) * alpha * 0.9f);
                count++;
            }
        }
        return count;
    }

    /** 尖塔 sp 周围 (ang, rad) 处：在这块范围里、这一列已经出现了、地面高度已知，就把 {x, z, 地面 y} 填进 out。 */
    private static boolean spot(Patch p, Heights hs, ClientLevel level, double t, double[] sp, double ang, double rad, double[] out) {
        double x = sp[0] + Math.cos(ang) * rad, z = sp[1] + Math.sin(ang) * rad;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        int li = bx - p.minX(), lj = bz - p.minZ();
        if (li < 0 || lj < 0 || li >= p.w() || lj >= p.h()) return false;
        int idx = lj * p.w() + li;
        if (!p.mask()[idx] || t < p.appear + p.delay()[idx] + GLITCH) return false;
        int gy = hs.get(level, bx, bz);
        if (gy == Integer.MIN_VALUE) return false;
        out[0] = x; out[1] = z; out[2] = gy;
        return true;
    }

    /** 朝向镜头的四角星（sx 横向半宽、sy 竖向半高，竖向可以更长）。坐标已经减过镜头位置。 */
    private static void star(Matrix4f pose, Vector3f left, Vector3f up, float px, float py, float pz, float sx, float sy, float[] c, float a) {
        float lx = left.x * sx, ly = left.y * sx, lz = left.z * sx, ux = up.x * sy, uy = up.y * sy, uz = up.z * sy;
        v(B_SPARK, pose, px + lx + ux, py + ly + uy, pz + lz + uz).uv(0, 0).color(c[0], c[1], c[2], a).endVertex();
        v(B_SPARK, pose, px + lx - ux, py + ly - uy, pz + lz - uz).uv(0, 1).color(c[0], c[1], c[2], a).endVertex();
        v(B_SPARK, pose, px - lx - ux, py - ly - uy, pz - lz - uz).uv(1, 1).color(c[0], c[1], c[2], a).endVertex();
        v(B_SPARK, pose, px - lx + ux, py - ly + uy, pz - lz + uz).uv(1, 0).color(c[0], c[1], c[2], a).endVertex();
    }

    /** 竖直的细光带，绕竖轴朝向镜头。坐标已经减过镜头位置。 */
    private static void vribbon(BufferBuilder b, Matrix4f pose, double x, double y0, double y1, double z, double hw, float a, float[] c) {
        double len = Math.hypot(x, z);
        double sx = len < 1e-4 ? hw : -z / len * hw, sz = len < 1e-4 ? 0 : x / len * hw;
        v(b, pose, (float) (x - sx), (float) y0, (float) (z - sz)).uv(0, 1).color(c[0], c[1], c[2], a).endVertex();
        v(b, pose, (float) (x + sx), (float) y0, (float) (z + sz)).uv(1, 1).color(c[0], c[1], c[2], a).endVertex();
        v(b, pose, (float) (x + sx), (float) y1, (float) (z + sz)).uv(1, 0).color(c[0], c[1], c[2], a).endVertex();
        v(b, pose, (float) (x - sx), (float) y1, (float) (z - sz)).uv(0, 0).color(c[0], c[1], c[2], a).endVertex();
    }

    private static com.mojang.blaze3d.vertex.VertexConsumer v(BufferBuilder b, Matrix4f pose, float x, float y, float z) {
        return pose != null ? b.vertex(pose, x, y, z) : b.vertex(x, y, z);
    }

    private static double frac(double x) { return x - Math.floor(x); }
    private static double smooth(double x) { x = Math.max(0, Math.min(1, x)); return x * x * (3 - 2 * x); }
}

package dev.celestianail.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.celestianail.CelestiaNailMod;
import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailMotion;
import dev.celestianail.entity.NailRing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Map;

public class CelestiaNailRenderer extends EntityRenderer<CelestiaNailEntity> {
    /** 模型原点是游戏里的枢轴，最低点（晶体尖）在原点下方 4.757 m；实体坐标定在尖端，所以整体上移（模型单位，放大前）。 */
    public static final float MODEL_Y_OFFSET = 4.7574f;
    private static final float SF = dev.celestianail.NailScale.SF;
    private static final double SC = dev.celestianail.NailScale.S;

    /** 从尖端把姿态挪到模型原点并放大到模组里的尺寸（NailScale）。下落中的完整版也用这个。 */
    public static void toModelSpace(PoseStack ps) {
        ps.translate(0, MODEL_Y_OFFSET * SF, 0);
        ps.scale(SF, SF, SF);
    }
    /**
     * 外壳受方块光的上限。天钉自己沿轴线放了 15 级光源，不设上限的话夜里整根石壳会被照得和白天一样亮，
     * 蓝色晶体反而不显眼；限到这一级，石壳只是被晶体微微照亮。
     */
    static final int SHELL_BLOCK_LIGHT_MAX = 9;

    private record RingCache(String palette, List<NailRing.Slot> slots) { }
    private static final Map<java.util.UUID, RingCache> RINGS = new java.util.HashMap<>();

    public CelestiaNailRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
        this.shadowRadius = 0f;
    }

    /** 天钉碎片环的布局（按 UUID 生成，调色板变了就重建）。实体和远处的替身共用，同一根天钉两边一样。 */
    public static List<NailRing.Slot> ring(java.util.UUID id, String palette) {
        RingCache c = RINGS.get(id);
        if (c == null || !c.palette().equals(palette)) {
            c = new RingCache(palette, NailRing.build(id.getLeastSignificantBits(), NailRing.NAIL_FRAGMENTS, palette));
            RINGS.put(id, c);
        }
        return c.slots();
    }

    /** 尖端此刻的高度（升空和悬浮按曲线算，保证每帧平滑）。 */
    public static double tipY(CelestiaNailEntity e, float pt) {
        double t = e.secondsInState(pt);
        return switch (e.getState()) {
            case CelestiaNailEntity.STATE_RISING -> NailMotion.riseY(e.getFromY(), e.hoverY(), t);
            case CelestiaNailEntity.STATE_HOVERING -> e.hoverY() + NailMotion.hoverBob(globalSeconds(e, pt));
            case CelestiaNailEntity.STATE_DESCENDING -> dev.celestianail.strike.DescentTimeline.tipY(e.getFromY(), e.hoverY(), t);
            default -> Mth.lerp(pt, e.yo, e.getY());
        };
    }

    /** 升空开始以来的秒数（缓降下来的天钉：碎裂以来的秒数，碎片环从这一刻炸开）；还没升空返回 -1。 */
    public static double riseSeconds(CelestiaNailEntity e, float pt) {
        return switch (e.getState()) {
            case CelestiaNailEntity.STATE_RISING -> e.secondsInState(pt);
            case CelestiaNailEntity.STATE_HOVERING -> (e.isDescended() ? 0 : NailMotion.RISE_SECONDS) + e.secondsInState(pt);
            default -> -1;
        };
    }

    static double globalSeconds(CelestiaNailEntity e, float pt) {
        return (e.level().getGameTime() % 2_400_000L + pt) / 20.0;
    }

    @Override
    public void render(CelestiaNailEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffers, int packedLight) {
        Vec3 camera = this.entityRenderDispatcher.camera.getPosition();
        NailModels models = NailModels.atDistance(camera.distanceTo(new Vec3(entity.getX(), tipY(entity, partialTick) + 18 * SC, entity.getZ())));
        // 缓降的天钉一开始在几百格高的天上：超出远裁剪面的部分会被裁掉，交给远处的替身画（挪近、同比缩小）
        if (entity.getState() == CelestiaNailEntity.STATE_DESCENDING) {
            net.minecraft.world.phys.Vec3 cam = this.entityRenderDispatcher.camera.getPosition();
            double dy = tipY(entity, partialTick) + 18 * SC - cam.y;
            double dist = Math.sqrt(dy * dy + Math.pow(entity.getX() - cam.x, 2) + Math.pow(entity.getZ() - cam.z, 2));
            if (dist > Math.max(64.0, Minecraft.getInstance().gameRenderer.getDepthFar() * 0.4)) return;
        }
        FarNailRenderer.markRendered(entity.getUUID());
        if (models.ready()) {
            double ex = Mth.lerp(partialTick, entity.xo, entity.getX());
            double ey = Mth.lerp(partialTick, entity.yo, entity.getY());
            double ez = Mth.lerp(partialTick, entity.zo, entity.getZ());
            double tip = tipY(entity, partialTick);
            int state = entity.getState();
            boolean active = state == CelestiaNailEntity.STATE_RISING || state == CelestiaNailEntity.STATE_HOVERING;
            double riseT = riseSeconds(entity, partialTick);
            int light = active ? LevelRenderer.getLightColor(entity.level(), BlockPos.containing(ex, tip + 18 * SC, ez)) : packedLight;
            light = LightTexture.pack(Math.min(LightTexture.block(light), SHELL_BLOCK_LIGHT_MAX), LightTexture.sky(light));

            poseStack.pushPose();
            poseStack.translate(0, tip - ey, 0);
            poseStack.mulPose(Axis.YP.rotationDegrees(-Mth.lerp(partialTick, entity.yRotO, entity.getYRot())));
            if (state == CelestiaNailEntity.STATE_RISING) {
                // 挣脱时小幅高频震动（约 0.06 格），外加不到 0.1° 的细微抖动
                poseStack.translate(NailMotion.shakeOffset(riseT, 0), 0, NailMotion.shakeOffset(riseT, 1));
                poseStack.mulPose(Axis.XP.rotationDegrees((float) (NailMotion.shakeOffset(riseT, 2) * 1.5)));
                poseStack.mulPose(Axis.ZP.rotationDegrees((float) (NailMotion.shakeOffset(riseT, 3) * 1.5)));
            }
            toModelSpace(poseStack);
            switch (entity.getForm()) {
                case CelestiaNailEntity.FORM_BROKEN -> {
                    models.broken().render(poseStack, buffers, light);
                    // 升空时晶体越来越亮，悬浮时保持
                    if (active) models.broken().renderGlow(poseStack, buffers, (float) Math.min(0.6, Math.max(0, riseT) / 5.0));
                    if (entity.hasAnomaly()) renderCracks(models.broken(), poseStack, buffers, entity.anomalySeconds(partialTick), light);
                }
                case CelestiaNailEntity.FORM_REASSEMBLED -> {
                    models.broken().render(poseStack, buffers, light);
                    for (NailModels.Part frag : models.fragments()) {
                        poseStack.pushPose();
                        poseStack.translate(frag.home().x(), frag.home().y(), frag.home().z());
                        frag.render(poseStack, buffers, light);
                        poseStack.popPose();
                    }
                }
                default -> models.complete().render(poseStack, buffers, light);
            }
            poseStack.popPose();

            // 晶体外面的蓝色辉光在 NailGlowRenderer 里画（要在天钉之前画）

            if (entity.hasAnomaly()) renderDebris(entity, poseStack, buffers, partialTick, ex, ey, ez, tip);

            // 碎片环：插在坑里时天钉碎片躺在坑底（外圈的方块还在地里，不画），升空后飞起聚环
            if (entity.getForm() == CelestiaNailEntity.FORM_BROKEN && (active || entity.hasCrater())) {
                renderRing(entity.getUUID(), entity.getPalette(), entity.level(), entity.getGroundY(), entity.site(), models, poseStack, buffers,
                        globalSeconds(entity, partialTick), ex, ey, ez, tip, riseT, -1, Mth.lerp(partialTick, entity.yRotO, entity.getYRot()));
            }
        }
        super.render(entity, entityYaw, partialTick, poseStack, buffers, packedLight);
    }

    // ---- 天钉异象：裂纹和剥落的碎块（参考「遗赠」1:04–1:16）----

    /**
     * 裂纹和墙皮剥落分 6 级贴图（tools/textures/make_crack_textures.py），每级只含这一级新出现的部分：前面的级全画，当前级按进度淡入。
     * 贴图 RGB 是要盖上去的颜色（裂缝黑；剥落处还是白色石头，只有断口一圈阴影和粗糙颗粒），A 是覆盖度；
     * 半透明层、和外壳一样受光照。不发光，不露青色，也不露灰色——天钉整体是白色石头镶蓝色晶体，不是刷了一层白漆。
     */
    static void renderCracks(NailModels.Part part, PoseStack ps, MultiBufferSource buffers, double t, int light) {
        List<NailModels.CrackLayer> cracks = part.cracks();
        double p = dev.celestianail.entity.NailAnomaly.crackProgress(t) * cracks.size();
        for (int i = 0; i < cracks.size() && i < p; i++) {
            NailModels.CrackLayer layer = cracks.get(i);
            if (layer.mesh().triangleCount() == 0) continue;
            float a = (float) Math.min(1, p - i);
            layer.mesh().render(ps.last(), buffers.getBuffer(RenderType.entityTranslucent(layer.texture())),
                    light, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, a);
        }
    }

    /** 剥落的白色墙皮。 */
    private static final net.minecraft.world.level.block.state.BlockState[] DEBRIS_BLOCKS = {
            net.minecraft.world.level.block.Blocks.CALCITE.defaultBlockState(),
            net.minecraft.world.level.block.Blocks.SMOOTH_QUARTZ.defaultBlockState(),
            net.minecraft.world.level.block.Blocks.WHITE_CONCRETE.defaultBlockState(),
            net.minecraft.world.level.block.Blocks.CALCITE.defaultBlockState()};
    private static final int DEBRIS_COUNT = 46;
    private static final double DEBRIS_GRAVITY = 26.0;          // 格/秒²

    /**
     * 剥落的墙皮：外壳上一片片白色的薄片，裂纹扩到哪个高度就从那里掉下来（出现时间和位置按天钉 UUID 固定），带一点向外的初速度、翻滚着落下，
     * 落到原地面以下就不画了。完全由时间算出来，每帧平滑。
     */
    private static void renderDebris(CelestiaNailEntity e, PoseStack ps, MultiBufferSource buffers, float pt,
                                     double ex, double ey, double ez, double tip) {
        double t = e.anomalySeconds(pt);
        if (t < dev.celestianail.entity.NailAnomaly.DEBRIS_START || t > dev.celestianail.entity.NailAnomaly.DEBRIS_END + 4) return;
        java.util.Random rnd = new java.util.Random(e.getUUID().getMostSignificantBits() ^ 0x5eed);
        BlockRenderDispatcher blocks = Minecraft.getInstance().getBlockRenderer();
        double ground = e.getGroundY();
        for (int i = 0; i < DEBRIS_COUNT; i++) {
            double frac = rnd.nextDouble();
            double t0 = dev.celestianail.entity.NailAnomaly.DEBRIS_START + frac * (dev.celestianail.entity.NailAnomaly.DEBRIS_END - dev.celestianail.entity.NailAnomaly.DEBRIS_START);
            double reach = (3 + 18 * frac) * SC;                                  // 越晚掉的离腰部越远（跟着裂纹走）
            double h = 17.8 * SC + (rnd.nextBoolean() ? 1 : -1) * rnd.nextDouble() * reach;
            h = Math.max(2 * SC, Math.min(34 * SC, h));
            double a = rnd.nextDouble() * Math.PI * 2;
            double sp = 1.0 + rnd.nextDouble() * 2.5, up = rnd.nextDouble() * 2.0;
            float size = (float) ((0.3 + 0.7 * rnd.nextDouble() * rnd.nextDouble()) * SC);
            int blk = rnd.nextInt(DEBRIS_BLOCKS.length);
            float spinX = (float) (rnd.nextGaussian() * 240), spinZ = (float) (rnd.nextGaussian() * 240);
            double dt = t - t0;
            if (dt < 0) continue;
            double y = tip + h + up * dt - 0.5 * DEBRIS_GRAVITY * dt * dt;
            if (y < ground - 2) continue;
            double r = 2.35 * SC + sp * dt;
            double x = ex + Math.cos(a) * r, z = ez + Math.sin(a) * r;
            int light = LevelRenderer.getLightColor(e.level(), BlockPos.containing(x, y, z));
            ps.pushPose();
            ps.translate(x - ex, y - ey, z - ez);
            ps.mulPose(Axis.XP.rotationDegrees((float) (spinX * dt)));
            ps.mulPose(Axis.ZP.rotationDegrees((float) (spinZ * dt)));
            ps.scale(size, size * (0.12f + 0.08f * (i % 3)), size * (0.6f + 0.3f * ((i * 7) % 4) / 3f));   // 薄片
            ps.translate(-0.5, -0.5, -0.5);
            blocks.renderSingleBlock(DEBRIS_BLOCKS[blk], ps, buffers, light, OverlayTexture.NO_OVERLAY);
            ps.popPose();
        }
    }

    /**
     * 碎片环。(ex, ey, ez) 是姿态栈当前的原点在世界里的位置（实体渲染时是实体坐标，替身时是挪近缩小前的尖端）。
     * fixedLight ≥ 0 时用它当光照（远处的替身：那边的区块客户端没加载，查不到光照），否则按每块所在位置查。
     */
    static void renderRing(java.util.UUID id, String palette, net.minecraft.world.level.Level level, double groundY, NailRing.Site site,
                           NailModels models, PoseStack ps, MultiBufferSource buffers,
                           double global, double ex, double ey, double ez, double tip, double riseT, int fixedLight, float nailYaw) {
        List<NailModels.Part> frags = models.fragments();
        List<NailRing.Slot> slots = ring(id, palette);
        BlockRenderDispatcher blocks = Minecraft.getInstance().getBlockRenderer();
        for (NailRing.Slot s : slots) {
            if (!NailRing.shown(s, site)) continue;
            NailRing.Pose pose = NailRing.pose(s, ex, ez, groundY, tip, riseT, global, site);
            if (!pose.visible()) continue;                                  // 方块团还没离地（还在世界里）
            Vec3 p = pose.pos();
            float yaw = pose.yaw(), pitch = pose.pitch(), roll = pose.roll();
            // 缓降下来的天钉碎裂：每块碎片从它在天钉上原来的位置、原来的朝向开始崩出去（破损版正好缺这几块，接得上），
            // 而不是七块挤在冠部一个点上冒出来（2026-11-22 用户看到"全都凝聚在一个点上"）
            if (site.descended() && s.nailFragment && s.fragIndex < frags.size() && riseT >= 0 && pose.progress() < 1) {
                double w = 1 - pose.progress();
                w = w * w * (3 - 2 * w);
                org.joml.Vector3f h = frags.get(s.fragIndex).home();
                double hx = h.x() * SC, hy = (h.y() + MODEL_Y_OFFSET) * SC, hz = h.z() * SC;
                double ry = Math.toRadians(-nailYaw);                       // 和画天钉本体时一样：绕 Y 转 -yaw
                double wx = hx * Math.cos(ry) + hz * Math.sin(ry), wz = -hx * Math.sin(ry) + hz * Math.cos(ry);
                Vec3 home = new Vec3(ex + wx, tip + hy, ez + wz);
                Vec3 start = NailRing.pose(s, ex, ez, groundY, tip, -1, global, site).pos();
                p = p.add(home.subtract(start).scale(w));
                yaw = (float) Mth.lerp(w, yaw, -nailYaw);
                pitch = (float) Mth.lerp(w, pitch, 0);
                roll = (float) Mth.lerp(w, roll, 0);
            }
            int light = fixedLight >= 0 ? fixedLight : LevelRenderer.getLightColor(level, BlockPos.containing(p));
            ps.pushPose();
            ps.translate(p.x - ex, p.y - ey, p.z - ez);
            ps.mulPose(Axis.YP.rotationDegrees(yaw));
            ps.mulPose(Axis.XP.rotationDegrees(pitch));
            ps.mulPose(Axis.ZP.rotationDegrees(roll));
            if (s.nailFragment) {
                ps.scale(SF, SF, SF);
                if (s.fragIndex < frags.size()) frags.get(s.fragIndex).render(ps, buffers, light);
            } else {
                // 原大小的方块（以前放大到 2–3.4 倍，2026-11-23 用户嫌"巨大、不正常"）；绕这一团的中心转
                for (int k = 0; k < s.blocks.length; k++) {
                    ps.pushPose();
                    ps.translate(s.offsets[k][0] - s.cx, s.offsets[k][1] - s.cy, s.offsets[k][2] - s.cz);
                    blocks.renderSingleBlock(s.blocks[k], ps, buffers, light, OverlayTexture.NO_OVERLAY);
                    ps.popPose();
                }
            }
            ps.popPose();
        }
    }

    @Override
    public ResourceLocation getTextureLocation(CelestiaNailEntity entity) {
        return CelestiaNailMod.id("textures/entity/celestia_nail_complete.png");
    }
}

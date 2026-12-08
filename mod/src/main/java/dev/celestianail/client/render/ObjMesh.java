package dev.celestianail.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 轻量 OBJ 网格：只认 v / vt / vn / f，面是三角形（精细模型，Blender 导出时已三角化）或四边形（方块风格的模型）。
 * 实体渲染类型都是 QUADS 模式：四边形直接画，三角形按"最后一个顶点重复一次"画成退化四边形。
 * 内部统一存成四个顶点一组。
 */
public final class ObjMesh {
    private static final int FLOATS_PER_VERTEX = 8;
    private static final int FLOATS_PER_FACE = 4 * FLOATS_PER_VERTEX;
    private final float[] data;   // 每个顶点 8 个 float：x y z u v nx ny nz（四个顶点一组，三角形的第四个顶点重复第三个）
    private final int triangles;

    private ObjMesh(float[] data, int triangles) {
        this.data = data;
        this.triangles = triangles;
    }

    /** 三角形数（四边形算两个）。 */
    public int triangleCount() {
        return triangles;
    }

    public static ObjMesh load(ResourceLocation location) throws IOException {
        return load(Minecraft.getInstance().getResourceManager(), location);
    }

    public static ObjMesh load(ResourceManager manager, ResourceLocation location) throws IOException {
        Resource resource = manager.getResourceOrThrow(location);
        List<float[]> v = new ArrayList<>();
        List<float[]> vt = new ArrayList<>();
        List<float[]> vn = new ArrayList<>();
        float[] buf = new float[1 << 16];
        int len = 0;
        int tris = 0;
        try (BufferedReader reader = resource.openAsReader()) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                String[] p = line.trim().split("\\s+");
                switch (p[0]) {
                    case "v" -> v.add(new float[]{f(p[1]), f(p[2]), f(p[3])});
                    case "vt" -> vt.add(new float[]{f(p[1]), 1.0f - f(p[2])});  // OBJ 的 v 从下往上，MC 贴图从上往下
                    case "vn" -> vn.add(new float[]{f(p[1]), f(p[2]), f(p[3])});
                    case "f" -> {
                        if (p.length != 4 && p.length != 5) throw new IOException("face is not a triangle or quad in " + location + ": " + line);
                        tris += p.length - 3;
                        if (len + FLOATS_PER_FACE > buf.length) {
                            buf = Arrays.copyOf(buf, buf.length << 1);
                        }
                        for (int k = 1; k <= 4; k++) {
                            String[] idx = p[Math.min(k, p.length - 1)].split("/");
                            float[] pos = v.get(index(idx[0], v.size()));
                            float[] uv = idx.length > 1 && !idx[1].isEmpty() ? vt.get(index(idx[1], vt.size())) : new float[]{0, 0};
                            float[] n = idx.length > 2 ? vn.get(index(idx[2], vn.size())) : new float[]{0, 1, 0};
                            buf[len++] = pos[0]; buf[len++] = pos[1]; buf[len++] = pos[2];
                            buf[len++] = uv[0]; buf[len++] = uv[1];
                            buf[len++] = n[0]; buf[len++] = n[1]; buf[len++] = n[2];
                        }
                    }
                    default -> { }
                }
            }
        }
        return new ObjMesh(Arrays.copyOf(buf, len), tris);
    }

    private static float f(String s) {
        return Float.parseFloat(s);
    }

    private static int index(String s, int size) {
        int i = Integer.parseInt(s);
        return i > 0 ? i - 1 : size + i;
    }

    /** 裂纹层只提交 UV 范围里有非透明像素的面，保留原来的面顺序。 */
    ObjMesh withVisibleFaces(NativeImage texture) {
        int width = texture.getWidth(), height = texture.getHeight();
        int stride = width + 1;
        int[] alpha = new int[stride * (height + 1)];
        for (int y = 0; y < height; y++) {
            int row = (y + 1) * stride;
            int count = 0;
            for (int x = 0; x < width; x++) {
                if ((texture.getPixelRGBA(x, y) >>> 24) != 0) count++;
                alpha[row + x + 1] = alpha[row - stride + x + 1] + count;
            }
        }

        float[] visible = new float[data.length];
        int length = 0, tris = 0;
        for (int face = 0; face < data.length; face += FLOATS_PER_FACE) {
            float uMin = data[face + 3], uMax = uMin;
            float vMin = data[face + 4], vMax = vMin;
            for (int i = face + FLOATS_PER_VERTEX; i < face + FLOATS_PER_FACE; i += FLOATS_PER_VERTEX) {
                uMin = Math.min(uMin, data[i + 3]);
                uMax = Math.max(uMax, data[i + 3]);
                vMin = Math.min(vMin, data[i + 4]);
                vMax = Math.max(vMax, data[i + 4]);
            }
            // 向外多查一像素，涵盖双线性采样。靠近贴图边缘时保留该面，以支持重复采样。
            int x0 = (int) Math.floor(uMin * width) - 1, x1 = (int) Math.ceil(uMax * width) + 1;
            int y0 = (int) Math.floor(vMin * height) - 1, y1 = (int) Math.ceil(vMax * height) + 1;
            if (x0 >= 0 && y0 >= 0 && x1 <= width && y1 <= height
                    && alpha[y1 * stride + x1] - alpha[y0 * stride + x1]
                    - alpha[y1 * stride + x0] + alpha[y0 * stride + x0] == 0) continue;
            System.arraycopy(data, face, visible, length, FLOATS_PER_FACE);
            length += FLOATS_PER_FACE;
            int third = face + 2 * FLOATS_PER_VERTEX;
            int fourth = third + FLOATS_PER_VERTEX;
            tris += Arrays.equals(data, third, fourth, data, fourth, fourth + FLOATS_PER_VERTEX) ? 1 : 2;
        }
        return length == data.length ? this : new ObjMesh(Arrays.copyOf(visible, length), tris);
    }

    public void render(PoseStack.Pose pose, VertexConsumer consumer, int packedLight, int packedOverlay,
                       float r, float g, float b, float a) {
        Matrix4f m = pose.pose();
        Matrix3f n = pose.normal();
        Vector4f position = new Vector4f();
        Vector3f normal = new Vector3f();
        for (int i = 0; i < data.length; i += FLOATS_PER_VERTEX) {
            m.transform(position.set(data[i], data[i + 1], data[i + 2], 1f));
            n.transform(normal.set(data[i + 5], data[i + 6], data[i + 7]));
            consumer.vertex(position.x, position.y, position.z, r, g, b, a, data[i + 3], data[i + 4],
                    packedOverlay, packedLight, normal.x, normal.y, normal.z);
        }
    }

    /** 实时 3D 纯色剪影（POSITION_COLOR，用于黑白/紫黄错位高反差冲击帧）。 */
    public void renderSolid(PoseStack.Pose pose, float r, float g, float b, float a) {
        if (a <= 0.002f) return;
        Matrix4f m = pose.pose();
        Vector4f p = new Vector4f();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < data.length; i += FLOATS_PER_VERTEX) {
            m.transform(p.set(data[i], data[i + 1], data[i + 2], 1f));
            bb.vertex(p.x, p.y, p.z).color(r, g, b, a).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
    }

    /** 实时 3D 菲涅尔轮廓描边（用于动漫二值化线稿轮廓与落地金色逆光描边）。 */
    public void renderRim(PoseStack.Pose pose,
                          float coreR, float coreG, float coreB, float coreA,
                          float rimR, float rimG, float rimB, float rimA,
                          float rimPower, boolean sharpStep, float stepThreshold) {
        Matrix4f m = pose.pose();
        Matrix3f nm = pose.normal();
        Vector4f p = new Vector4f();
        Vector3f norm = new Vector3f();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < data.length; i += FLOATS_PER_VERTEX) {
            m.transform(p.set(data[i], data[i + 1], data[i + 2], 1f));
            nm.transform(norm.set(data[i + 5], data[i + 6], data[i + 7]));
            float lenV = (float) Math.sqrt(p.x * p.x + p.y * p.y + p.z * p.z) + 1e-6f;
            float lenN = norm.length() + 1e-6f;
            float dot = Math.abs((norm.x * (-p.x) + norm.y * (-p.y) + norm.z * (-p.z)) / (lenV * lenN));
            float rim = Math.max(0f, Math.min(1f, 1.0f - dot));
            float f;
            if (sharpStep) {
                f = (rim - stepThreshold) / 0.14f;
                f = f < 0f ? 0f : (f > 1f ? 1f : f);
                f = f * f * (3f - 2f * f);
            } else {
                f = (float) Math.pow(rim, rimPower);
            }
            float cr = coreR + (rimR - coreR) * f;
            float cg = coreG + (rimG - coreG) * f;
            float cb = coreB + (rimB - coreB) * f;
            float ca = coreA + (rimA - coreA) * f;
            bb.vertex(p.x, p.y, p.z).color(cr, cg, cb, ca).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
    }
}

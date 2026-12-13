package dev.celestianail.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.celestianail.CelestiaNailMod;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RegisterShadersEvent;
import org.joml.Matrix4f;

import java.io.IOException;

/** The light primitives use analytic shape coordinates, and clouds sample a 3D density field. */
public final class Strike73Effects {
    static final int FLARE = 0, STAR = 1, BEAM = 2, TRIQUETRA = 3, PRISM_RING = 4, CRACKS = 5, GLOW = 6;
    private static final double PROJECTION_LIMIT = 300.0;
    private static ShaderInstance lightShader;
    private static ShaderInstance volumeShader;

    private Strike73Effects() { }

    public static void registerShaders(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(), CelestiaNailMod.id("strike73_light"),
                DefaultVertexFormat.POSITION_TEX_COLOR), shader -> lightShader = shader);
        event.registerShader(new ShaderInstance(event.getResourceProvider(), CelestiaNailMod.id("strike73_volume"),
                DefaultVertexFormat.POSITION_TEX_COLOR), shader -> volumeShader = shader);
    }

    static void billboard(PoseStack ps, Camera cam, Vec3 eye, Vec3 center, int shape, double width, double height,
                          double rotation, float r, float g, float b, float opacity, float param, float accent) {
        if (opacity <= 0.003f) return;
        Vec3 relative = center.subtract(eye);
        double scale = projectionScale(relative);
        Vec3 left = new Vec3(cam.getLeftVector());
        Vec3 up = new Vec3(cam.getUpVector());
        double sin = Math.sin(rotation), cos = Math.cos(rotation);
        Vec3 x = left.scale(cos).add(up.scale(sin)).scale(width * scale);
        Vec3 y = up.scale(cos).subtract(left.scale(sin)).scale(height * scale);
        panel(ps, relative.scale(scale), x, y, shape, r, g, b, opacity, param, accent);
    }

    static void horizontal(PoseStack ps, Vec3 eye, Vec3 center, int shape, double radius, double rotation,
                           float r, float g, float b, float opacity, float param) {
        if (opacity <= 0.003f) return;
        Vec3 relative = center.subtract(eye);
        double scale = projectionScale(relative);
        double sin = Math.sin(rotation) * radius * scale;
        double cos = Math.cos(rotation) * radius * scale;
        panel(ps, relative.scale(scale), new Vec3(cos, 0, sin), new Vec3(-sin, 0, cos),
                shape, r, g, b, opacity, param, 0f);
    }

    static void beam(PoseStack ps, Vec3 eye, Vec3 root, Vec3 front, double rootWidth, double frontWidth,
                     float r, float g, float b, float opacity, float core, float head, float time, float progress) {
        if (lightShader == null || opacity <= 0.003f || root.distanceToSqr(front) < 0.002) return;
        Vec3 middle = root.lerp(front, 0.5);
        double scale = projectionScale(middle.subtract(eye));
        Vec3 axis = front.subtract(root).normalize();
        Vec3 side = axis.cross(eye.subtract(middle)).normalize();
        if (side.lengthSqr() < 1e-5) side = axis.cross(new Vec3(1, 0, 0)).normalize();
        if (side.lengthSqr() < 1e-5) side = new Vec3(0, 0, 1);
        Vec3 a = root.subtract(eye).scale(scale);
        Vec3 d = front.subtract(eye).scale(scale);
        Vec3 aw = side.scale(rootWidth * scale), dw = side.scale(frontWidth * scale);

        setLight(BEAM, core, head, time, progress);
        Matrix4f transform = ps.last().pose();
        BufferBuilder buffer = begin();
        vertex(buffer, transform, a.subtract(aw), 0, 0, r, g, b, opacity);
        vertex(buffer, transform, a.add(aw), 1, 0, r, g, b, opacity);
        vertex(buffer, transform, d.add(dw), 1, 1, r, g, b, opacity);
        vertex(buffer, transform, d.subtract(dw), 0, 1, r, g, b, opacity);
        BufferUploader.drawWithShader(buffer.end());
    }

    static void volume(PoseStack ps, Vec3 eye, Vec3 center, Vec3 light, double radius, double height,
                       float time, float energy, float dust, float seed, float r, float g, float b, float opacity) {
        if (volumeShader == null || opacity <= 0.003f) return;
        Vec3 original = center.subtract(eye);
        double scale = projectionScale(original);
        Vec3 offset = original.scale(scale);
        float x = (float) (radius * scale), y = (float) (height * scale);
        Vec3 source = light.subtract(center);
        volumeShader.safeGetUniform("Center").set((float) offset.x, (float) offset.y, (float) offset.z);
        volumeShader.safeGetUniform("Extent").set(x, y, x);
        volumeShader.safeGetUniform("Source").set((float) (source.x / radius), (float) (source.y / height), (float) (source.z / radius));
        volumeShader.safeGetUniform("Effect").set(time, energy, dust, seed);
        RenderSystem.setShader(() -> volumeShader);

        Matrix4f transform = ps.last().pose();
        Vec3 bx = new Vec3(x, 0, 0), by = new Vec3(0, y, 0), bz = new Vec3(0, 0, x);
        boolean inside = Math.abs(offset.x) < x && Math.abs(offset.y) < y && Math.abs(offset.z) < x;
        BufferBuilder buffer = begin();
        for (int side = -1; side <= 1; side += 2) {
            // Only the visible faces of the proxy box emit rays. From inside, each ray leaves through one face.
            if (inside || side * offset.x <= -x) face(buffer, transform, offset.add(bx.scale(side)), by, bz, r, g, b, opacity);
            if (inside || side * offset.y <= -y) face(buffer, transform, offset.add(by.scale(side)), bx, bz, r, g, b, opacity);
            if (inside || side * offset.z <= -x) face(buffer, transform, offset.add(bz.scale(side)), bx, by, r, g, b, opacity);
        }
        BufferUploader.drawWithShader(buffer.end());
    }

    private static void panel(PoseStack ps, Vec3 center, Vec3 x, Vec3 y, int shape,
                              float r, float g, float b, float opacity, float param, float accent) {
        if (lightShader == null) return;
        setLight(shape, param, accent, 0f, 0f);
        BufferBuilder buffer = begin();
        face(buffer, ps.last().pose(), center, x, y, r, g, b, opacity);
        BufferUploader.drawWithShader(buffer.end());
    }

    private static void setLight(int shape, float a, float b, float c, float d) {
        lightShader.safeGetUniform("Profile").set(shape);
        lightShader.safeGetUniform("Effect").set(a, b, c, d);
        RenderSystem.setShader(() -> lightShader);
    }

    private static BufferBuilder begin() {
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        return buffer;
    }

    private static void face(BufferBuilder buffer, Matrix4f transform, Vec3 c, Vec3 x, Vec3 y,
                             float r, float g, float b, float opacity) {
        vertex(buffer, transform, c.subtract(x).subtract(y), 0, 0, r, g, b, opacity);
        vertex(buffer, transform, c.add(x).subtract(y), 1, 0, r, g, b, opacity);
        vertex(buffer, transform, c.add(x).add(y), 1, 1, r, g, b, opacity);
        vertex(buffer, transform, c.subtract(x).add(y), 0, 1, r, g, b, opacity);
    }

    private static void vertex(BufferBuilder buffer, Matrix4f transform, Vec3 position, float u, float v,
                               float r, float g, float b, float opacity) {
        buffer.vertex(transform, (float) position.x, (float) position.y, (float) position.z)
                .uv(u, v).color(r, g, b, opacity).endVertex();
    }

    private static double projectionScale(Vec3 relative) {
        return Math.min(1.0, PROJECTION_LIMIT / Math.max(1.0, relative.length()));
    }
}

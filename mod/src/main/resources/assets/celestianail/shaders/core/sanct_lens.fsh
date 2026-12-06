#version 150

// 圣土化的屏幕效果（参考视频）：像隔着一层起伏的水波 / 融化的冰看出去——
// 中间清楚；边缘的画面被平滑地扭曲（水波纹似的折射，没有锐利的碎片棱角），三原色错开一点；
// 上面浮着几道平滑弯曲的细亮光线（像水面反光的焦散），偶尔一段沿大弧线的彩虹；整个边缘蒙着一层不规则的、偏暖的乳白强光。
// 全都慢慢流动。Sampler0：这一帧世界画面的拷贝（界面画之前）。Intensity 0→1：清楚的范围越来越小，扭曲越来越大、越来越白。

uniform sampler2D Sampler0;
uniform vec2 ScreenSize;
uniform float Intensity;
uniform float LensTime;

in vec2 texCoord0;
out vec4 fragColor;

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);       // 五次插值：曲线更圆滑
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}

// 水面的"高度"：两层很低频的噪声慢慢流动
float waveH(vec2 q, float t) {
    return 0.62 * noise(q * 1.05 + vec2(t * 0.045, -t * 0.030)) + 0.38 * noise(q * 2.2 + vec2(-t * 0.035, t * 0.055) + 4.7);
}

vec3 hsv2rgb(vec3 c) {
    vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
    return c.z * mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y);
}

float aspect;

vec2 toUv(vec2 p) { return clamp(vec2(p.x / aspect, p.y) * 0.5 + 0.5, vec2(0.001), vec2(0.999)); }

vec3 tap(vec2 p) { return texture(Sampler0, toUv(p)).rgb; }

// 平滑的亮线：噪声等于 0.5 的那条等值线（低频噪声的等值线是圆滑的曲线），中间一条细亮芯 + 一点光晕
float smoothLine(float n, float width) {
    float d = abs(n - 0.5);
    return exp(-pow(d / width, 2.0)) + 0.18 * exp(-pow(d / (width * 5.0), 2.0));
}

void main() {
    aspect = ScreenSize.x / max(ScreenSize.y, 1.0);
    float I = clamp(Intensity, 0.0, 1.0);
    vec2 p = (texCoord0 - 0.5) * 2.0;
    p.x *= aspect;
    float r = length(p / vec2(1.18, 1.0));
    float t = LensTime;
    // 边缘区域：边界也是平滑起伏的，强度越大越往里
    float R0 = mix(1.30, 0.62, I);
    float wob = noise(p * 1.2 + vec2(t * 0.03, -t * 0.02)) - 0.5;
    float e = smoothstep(R0, R0 + mix(0.50, 0.75, I), r + 0.30 * wob);
    if (e <= 0.0005) {
        fragColor = vec4(tap(p), 1.0);
        return;
    }
    // 折射：按水面高度的坡度把画面推开（平滑、连续，像水波纹）；再叠一点从中心往外慢慢走的同心波
    float h0 = waveH(p, t);
    float hx = waveH(p + vec2(0.015, 0.0), t), hy = waveH(p + vec2(0.0, 0.015), t);
    vec2 grad = vec2(hx - h0, hy - h0) / 0.015;
    vec2 radial = p / max(length(p), 0.001);
    float ring = sin(r * 10.0 - t * 1.1 + h0 * 3.0);
    vec2 off = (grad * (0.045 + 0.070 * I) + radial * ring * (0.010 + 0.014 * I)) * e;
    // 色散：三原色推开的程度不一样
    float ca = 0.22 + 0.30 * I;
    vec3 col;
    col.r = tap(p + off * (1.0 + ca)).r;
    col.g = tap(p + off).g;
    col.b = tap(p + off * (1.0 - ca)).b;
    // 一点朦胧（越靠边越糊）
    float rad = e * (0.004 + 0.008 * I);
    vec3 soft = (tap(p + off + vec2(rad, 0.0)) + tap(p + off - vec2(rad, 0.0)) + tap(p + off + vec2(0.0, rad)) + tap(p + off - vec2(0.0, rad))) * 0.25;
    col = mix(col, soft, 0.5 * e);

    // 乳白强光：偏暖，平滑起伏
    vec3 warm = vec3(1.0, 0.965, 0.915);
    float milk = e * (0.30 + 0.48 * I) * (0.70 + 0.55 * noise(p * 1.6 - vec2(t * 0.05, t * 0.02) + 9.1));
    col = mix(col, warm, clamp(milk * 0.75, 0.0, 0.9));
    col += milk * 0.16 * warm;
    float edgeGlare = pow(e, 2.2) * (0.18 + 0.38 * I) * (0.7 + 0.6 * noise(p * 2.6 + t * 0.04));
    col = mix(col, warm, clamp(edgeGlare, 0.0, 0.85));

    // 平滑弯曲的细亮光线（焦散）：两层低频噪声的等值线，跟着水波一起流动、明暗起伏
    vec2 q = p + grad * 0.12;
    float n1 = noise(q * 1.5 + vec2(t * 0.040, t * 0.025));
    float n2 = noise(q * 0.85 + vec2(-t * 0.030, t * 0.045) + 7.3);
    float lines = smoothLine(n1, 0.010) * 0.85 + smoothLine(n2, 0.008) * 0.65;
    lines *= smoothstep(0.08, 0.6, e) * (0.55 + 0.45 * I) * (0.55 + 0.45 * sin(t * 1.6 + n2 * 9.0));
    col += lines * vec3(1.0, 0.99, 0.97);
    // 一段沿大弧线的彩虹：另一层噪声的等值线两侧按距离上色，只在一部分弧段上出现
    float n3 = noise(q * 0.65 + vec2(t * 0.020, -t * 0.030) + 3.1);
    float s = (n3 - 0.5) / 0.028;
    float band = exp(-s * s * 1.1) * smoothstep(0.2, 0.75, e) * smoothstep(0.42, 0.72, noise(q * 0.7 + vec2(11.0, t * 0.02)));
    col += hsv2rgb(vec3(clamp((s + 1.0) * 0.5, 0.0, 1.0) * 0.78, 0.55, 1.0)) * band * (0.40 + 0.40 * I);
    fragColor = vec4(min(col, vec3(1.0)), 1.0);
}

#version 150

// 灾变的烟尘 / 云 / 雾（龙卷风的漏斗云、云盘、沙尘穹顶、雾团）。
// 噪声贴图的三个通道按不同的速度滚动后叠在一起，得到不断翻涌的烟尘；顶点颜色给色调和整体的透明度，
// 噪声决定哪里浓哪里淡（Soft 是淡到浓的阈值，所以边缘是絮状的，没有原版着色器 alpha < 0.1 就丢弃切出来的硬边）。
// 原版的地形雾在渲染距离处就把东西雾没了，几百格外的龙卷风会消失，所以这里不用原版的雾，
// 自己按距离往 HazeColor 混（HazeRange = 开始 / 结束的距离，HazeColor.a = 最多混多少）。
// Glow > 0：发光的（火龙卷的火焰），颜色按噪声提亮、不受雾影响那么多。

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform vec4 Scroll;
uniform vec4 HazeColor;
uniform vec2 HazeRange;
uniform vec2 Soft;
uniform float Glow;

in vec2 texCoord0;
in vec4 vertexColor;
in float vertexDistance;

out vec4 fragColor;

void main() {
    float a = texture(Sampler0, texCoord0 + Scroll.xy).r;
    float b = texture(Sampler0, texCoord0 * vec2(1.9, 1.7) + Scroll.zw).g;
    float s = texture(Sampler0, texCoord0 * vec2(0.5, 1.0) + Scroll.xy * 1.6).b;
    float n = a * 0.48 + b * 0.24 + s * 0.28;
    float alpha = vertexColor.a * smoothstep(Soft.x, Soft.y, n);
    vec3 col = vertexColor.rgb * (0.70 + 0.60 * n);
    col = mix(col, vertexColor.rgb * (0.6 + 1.9 * n * n) + vec3(0.35, 0.18, 0.02) * n * n, clamp(Glow, 0.0, 1.0));
    float haze = clamp((vertexDistance - HazeRange.x) / max(1.0, HazeRange.y - HazeRange.x), 0.0, 1.0);
    haze = haze * haze * (3.0 - 2.0 * haze) * HazeColor.a * (1.0 - 0.5 * clamp(Glow, 0.0, 1.0));
    col = mix(col, HazeColor.rgb, haze);
    vec4 c = vec4(col, alpha) * ColorModulator;
    if (c.a < 0.004) discard;
    fragColor = c;
}

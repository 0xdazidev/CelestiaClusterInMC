#version 150

// 云团贴片（龙卷风的漏斗 / 云盖 / 尘土，雪雾，雾团）：贴图的颜色和透明度直接乘顶点颜色。
// 和原版的 position_tex_color 的区别：不丢弃 alpha < 0.1 的像素（云团的柔边全在低 alpha 里，丢了就是一圈硬边），
// 不用原版的地形雾（渲染距离外就全雾没了），自己按距离往 HazeColor 混（HazeRange = 开始 / 结束，HazeColor.a = 最多混多少）。

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform vec4 HazeColor;
uniform vec2 HazeRange;

in vec2 texCoord0;
in vec4 vertexColor;
in float vertexDistance;

out vec4 fragColor;

void main() {
    vec4 t = texture(Sampler0, texCoord0);
    float alpha = vertexColor.a * t.a;
    if (alpha < 0.004) discard;
    vec3 col = vertexColor.rgb * t.rgb;
    float haze = clamp((vertexDistance - HazeRange.x) / max(1.0, HazeRange.y - HazeRange.x), 0.0, 1.0);
    haze = haze * haze * (3.0 - 2.0 * haze) * HazeColor.a;
    col = mix(col, HazeColor.rgb, haze);
    fragColor = vec4(col, alpha) * ColorModulator;
}

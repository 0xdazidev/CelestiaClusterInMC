#version 150

in vec2 shapeCoord;
in vec4 vertexColor;

uniform int Profile;
uniform vec4 Effect;

out vec4 fragColor;

float gaussian(float x) {
    return exp(-x * x);
}

float lineGlow(float d, float width) {
    return gaussian(d / max(width, fwidth(d))) + 0.22 * gaussian(d / (width * 3.5));
}

float hash(float n) {
    return fract(sin(n * 118.59) * 16719.41);
}

void main() {
    vec2 p = shapeCoord * 2.0 - 1.0;
    float radius = length(p);
    float alpha = 0.0;
    vec3 color = vertexColor.rgb;

    if (Profile == 0) {
        // Horizontal flare, cut from analytic streaks.
        float horizontal = pow(max(0.0, 1.0 - abs(p.x)), 1.25);
        alpha = horizontal * (0.77 * gaussian(p.y / 0.095) + 0.20 * gaussian(p.y / 0.31));
        alpha += 0.44 * gaussian(p.x / 0.13) * gaussian(p.y / 0.40);
        float phase = p.x * 4.3 + 0.27;
        vec3 prism = 0.72 + 0.28 * cos(phase + vec3(0.0, 4.18879, 2.0944));
        color *= mix(vec3(1.0), prism, Effect.x * smoothstep(0.08, 0.55, abs(p.x)));
    } else if (Profile == 1) {
        // Corona or four-point star. Effect.x is the spoke count.
        float sector = atan(p.y, p.x) * Effect.x / 6.2831853;
        float spoke = abs(fract(sector + 0.5) - 0.5);
        float ray = gaussian(spoke / mix(0.109, 0.028, clamp(radius, 0.0, 1.0)));
        float reach = mix(0.64, 1.0, hash(floor(sector + 0.5)));
        alpha = ray * (1.0 - smoothstep(0.14, reach, radius)) + 0.97 * gaussian(radius / 0.20);
        alpha += Effect.y * lineGlow(radius - 0.25, 0.013);
    } else if (Profile == 2) {
        // Beam axis runs from source (0) to leading head (1).
        float y = shapeCoord.y;
        float core = 1.0 - smoothstep(Effect.x, 1.0, abs(p.x));
        float cap = smoothstep(0.0, 0.025, y) * (1.0 - smoothstep(0.85, 1.0, y));
        float front = gaussian((y - 0.79) / 0.10) * Effect.y;
        float flow = pow(0.5 + 0.5 * sin(32.0 * y * Effect.w - 28.0 * Effect.z + 6.0 * p.x), 6.0);
        alpha = core * cap * mix(0.94 - 0.43 * y, 0.55 + 0.55 * front + 0.18 * flow, Effect.y);
        color *= mix(vec3(1.0, 0.76, 0.40), vec3(1.0, 0.98, 0.92), gaussian(p.x / 0.62) + 0.15 * front);
    } else if (Profile == 3) {
        // One outer circle, three intersecting arcs.
        alpha = 0.94 * lineGlow(radius - 0.86, 0.0080) + 0.23 * gaussian((radius - 0.86) / 0.079);
        for (int i = 0; i < 3; ++i) {
            float angle = float(i) * 2.0943951;
            vec2 axis = vec2(cos(angle), sin(angle));
            vec2 q = p - axis * 0.284;
            float crescent = smoothstep(0.15, 0.95, dot(normalize(q + vec2(0.00001)), axis));
            alpha += (0.20 + 0.63 * crescent) * lineGlow(length(q) - 0.566, 0.006);
        }
    } else if (Profile == 4) {
        float angle = atan(p.y, p.x);
        float swirl = 0.03 * sin(9.0 * angle + Effect.x * 6.0) + 0.010 * sin(19.0 * angle);
        float edge = radius - 0.74 + swirl;
        float colorPhase = angle * 2.0 + edge * 14.0 + Effect.x * 3.0;
        vec3 rainbow = 0.55 + 0.43 * cos(colorPhase + vec3(0.0, 4.18879, 2.09440));
        float rim = gaussian(edge / 0.031);
        color *= mix(rainbow, vec3(1.0, 0.96, 0.84), rim * 0.88);
        float rays = 0.65 + 0.35 * sin(23.0 * angle + 2.0 * sin(12.0 * angle));
        alpha = 0.77 * rim + 0.62 * gaussian((edge + 0.05) / 0.115);
        alpha += 0.42 * rays * gaussian((edge + 0.19) / 0.21);
    } else if (Profile == 5) {
        // Branching cracks that thin toward their outer tips.
        float sector = atan(p.y, p.x) * 1.7507;
        float id = floor(sector + 0.5);
        float bend = 0.092 * sin(radius * 39.0 + id * 9.77) + 0.071 * sin(radius * 19.0 + id);
        float branch = 0.18 * smoothstep(0.16, 0.75, radius);
        float angle = abs(fract(sector + bend + 0.5) - 0.5);
        float width = mix(0.045, 0.004, clamp(radius, 0.0, 1.0));
        alpha = lineGlow(angle, width) + 0.49 * lineGlow(angle - branch, 0.57 * width);
        alpha *= smoothstep(0.03, 0.12, radius) * (1.0 - smoothstep(0.58 + hash(id) * 0.22, 0.99, radius));
    } else {
        alpha = gaussian(radius / 0.53) * (1.0 - smoothstep(0.79, 1.0, radius));
    }

    fragColor = vec4(color, clamp(alpha, 0.0, 1.0) * vertexColor.a);
}

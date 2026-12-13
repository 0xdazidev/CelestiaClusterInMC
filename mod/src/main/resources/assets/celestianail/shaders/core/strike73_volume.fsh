#version 150

in vec3 relativePosition;
in vec4 vertexColor;

// Coordinates are normalized to the ellipsoid. Source moves with the nail.
uniform vec3 Center;
uniform vec3 Extent;
uniform vec3 Source;
uniform vec4 Effect; // time, light energy, ground dust, seed

out vec4 fragColor;

vec4 hashCorners(vec4 p) {
    p = fract(p * 0.10311);
    p *= p + 33.33;
    return fract(p * (p + p));
}

float valueNoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n = dot(i, vec3(1.0, 53.0, 113.0));
    vec4 corners = n + vec4(0.0, 1.0, 53.0, 54.0);
    vec4 result = mix(hashCorners(corners), hashCorners(corners + 113.0), f.z);
    vec2 edges = mix(result.xz, result.yw, f.x);
    return mix(edges.x, edges.y, f.y);
}

float cloudDensity(vec3 p) {
    float radial = length(p.xz);
    // The sky cloud banks stay anchored; only the debris dust curls across the ground.
    float dustTime = Effect.x * Effect.z;
    float angle = 0.65 * radial - dustTime * 0.13;
    float s = sin(angle);
    float c = cos(angle);
    vec2 curled = mat2(c, -s, s, c) * p.xz;
    vec3 q = vec3(curled.x * 5.0, p.y * 2.65, curled.y * 5.0);
    q += vec3(Effect.w + dustTime * 0.10, Effect.x * 0.12 + dustTime * 0.11, 7.83);
    float coarse = valueNoise(q);
    float fine = valueNoise(2.55 * q + vec3(7.5, -3.8, 12.4));
    if (Effect.z > 0.5) {
        return max(0.0, 0.67 * coarse + 0.33 * fine - 0.48)
                * (1.0 - smoothstep(0.62, 1.0, length(p))) * 6.2;
    }

    float fray = valueNoise(5.6 * q + vec3(-5.1, 11.2, 3.4));
    float detail = 0.58 * coarse + 0.27 * fine + 0.15 * fray;
    float cavity = smoothstep(0.135, 0.218, radial + (coarse - 0.5) * 0.19);
    float edge = 1.0 - smoothstep(0.81, 1.0, length(p));
    return smoothstep(0.445, 0.547, detail) * cavity * edge;
}

vec3 cloudLighting(vec3 p, float density, vec3 aspect) {
    float inward = 1.0 - smoothstep(0.19, 0.71, length(p.xz));
    vec3 ambient = mix(vec3(0.041, 0.036, 0.076), vertexColor.rgb * (1.0 - 0.30 * density), inward);
    vec3 delta = Source - p;
    // Correct for the flattened cloud volume when measuring lighting distance.
    float distance = max(length(delta * aspect), 0.001);
    float reach = 1.0 - smoothstep(0.34, 0.71, distance);
    if (reach <= 0.0 || Effect.y <= 0.0) return ambient;

    vec3 lightDirection = delta / distance;
    float edgeDensity = cloudDensity(p + lightDirection * min(distance, 0.012));
    float occluder = cloudDensity(p + lightDirection * min(distance, 0.068));
    float rim = smoothstep(0.024, 0.25, density - edgeDensity);
    float lightThroughCloud = exp(-2.95 * (0.44 * edgeDensity + 0.56 * occluder));
    float falloff = reach / (1.0 + 25.0 * distance * distance);
    float scatter = (0.086 + 1.65 * rim) * lightThroughCloud * falloff * Effect.y;
    vec3 gold = mix(vec3(0.93, 0.72, 0.49), vec3(1.0, 0.92, 0.75),
            smoothstep(0.35, 1.65, scatter));
    // Compress exposure before applying the gold color so the rim keeps its hue at peak brightness.
    float exposure = 1.0 - exp(-1.18 * scatter);
    return mix(ambient, gold, exposure);
}

vec3 dustLighting(vec3 p, float density) {
    vec3 delta = Source - p;
    float distance = max(length(delta), 0.001);
    float toward = cloudDensity(p + delta * min(0.8, 0.16 / distance));
    float edge = clamp((density - toward) * 2.25 + 0.22, 0.0, 1.0);
    vec3 fall = delta * vec3(3.6, 0.96, 3.6);
    return vertexColor.rgb + vec3(1.0, 0.745, 0.46) * (Effect.y * edge / (1.0 + dot(fall, fall)));
}

void main() {
    vec3 eye = -Center / Extent;
    vec3 ray = normalize(relativePosition / Extent);
    float b = dot(eye, ray);
    float d = b * b - dot(eye, eye) + 1.0;
    if (d <= 0.0) discard;
    vec2 interval = vec2(max(0.0, -b - sqrt(d)), -b + sqrt(d));
    if (interval.y <= interval.x) discard;

    vec3 aspect = Extent / Extent.x;
    const int steps = 22;
    float stride = (interval.y - interval.x) / float(steps);
    float jitter = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    vec3 p = eye + (interval.x + stride * (0.23 + 0.57 * jitter)) * ray;
    vec3 stepRay = ray * stride;
    float transmission = 1.0;
    vec3 light = vec3(0.0);
    for (int i = 0; i < steps; ++i) {
        float density = cloudDensity(p);
        if (density > 0.008) {
            vec3 shade = Effect.z > 0.5 ? dustLighting(p, density) : cloudLighting(p, density, aspect);
            float extinction = exp(-density * stride * mix(13.0, 4.5, Effect.z));
            light += transmission * (1.0 - extinction) * shade;
            transmission *= extinction;
            if (transmission < 0.035) break;
        }
        p += stepRay;
    }
    float opacity = 1.0 - transmission;
    if (opacity < 0.003) discard;
    fragColor = vec4(light / opacity, opacity * vertexColor.a);
}

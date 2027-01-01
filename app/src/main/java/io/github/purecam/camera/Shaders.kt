package io.github.purecam.camera

/** OpenGL ES 3.0 programs for [GpuFinisher]. Same arithmetic as [Merged.clean] and [CpuFinisher]. */
internal object Shaders {
    const val VERTEX = """#version 300 es
void main() {
    // one triangle that covers the whole target
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    gl_Position = vec4(p, 0.0, 1.0);
}
"""

    private const val HEAD = """#version 300 es
precision highp float;
precision highp int;
precision highp isampler2D;
precision highp sampler2D;
uniform isampler2D uY;
uniform isampler2D uUV;
uniform sampler2D uRootN;
uniform float uSigmaY[16];
uniform float uSigmaC[16];
int bin(int v) { return clamp(v / 16, 0, 255) >> 4; }
"""

    private const val FILTER = """
uniform int uStep;
uniform float uShrink;
const ivec2 D[8] = ivec2[8](ivec2(-1,-1), ivec2(0,-1), ivec2(1,-1), ivec2(-1,0), ivec2(1,0), ivec2(-1,1), ivec2(0,1), ivec2(1,1));
const int GK[8] = int[8](1, 2, 1, 2, 2, 1, 2, 1);
int gauss(int e) { float t = float(e) / 256.0; return int(floor(256.0 * exp(-2.0 * t * t) + 0.5)); }
"""

    const val CHROMA = HEAD + FILTER + """
layout(location = 0) out ivec2 outUV;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uUV, 0);
    ivec2 c0 = texelFetch(uUV, p, 0).rg;
    int y0 = texelFetch(uY, p * 2, 0).r;
    int b = bin(y0);
    float n = texelFetch(uRootN, p, 0).r;
    float sc = uSigmaC[b] / n * uShrink;
    outUV = c0;
    if (sc < 0.12) return;
    float ic = 256.0 / (3.2 * sc * 16.0);
    float iy = 256.0 / ((4.5 * uSigmaY[b] / n + 3.0) * 16.0);
    int wt = 1024;
    ivec2 sum = c0 * wt;
    for (int k = 0; k < 8; k++) {
        ivec2 q = p + D[k] * uStep;
        if (q.x < 0 || q.y < 0 || q.x >= size.x || q.y >= size.y) continue;
        ivec2 c = texelFetch(uUV, q, 0).rg;
        ivec2 d = abs(c - c0);
        float f = float(d.x + d.y) * ic * 0.6 + float(abs(texelFetch(uY, q * 2, 0).r - y0)) * iy;
        if (f >= 1024.0) continue;
        int g = GK[k] * gauss(int(f));
        wt += g;
        sum += c * g;
    }
    outUV = (sum + wt / 2) / wt;
}
"""

    const val LUMA = HEAD + FILTER + """
uniform int uMix;
layout(location = 0) out int outY;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 size = textureSize(uY, 0);
    int y0 = texelFetch(uY, p, 0).r;
    float s = uSigmaY[bin(y0)] / texelFetch(uRootN, p / 2, 0).r * uShrink;
    outY = y0;
    if (s < 0.3 || p.x < uStep || p.y < uStep || p.x >= size.x - uStep || p.y >= size.y - uStep) return;
    int inv = int(65536.0 / (2.4 * s * 16.0));
    int wt = 1024;
    int sum = y0 * wt;
    for (int k = 0; k < 8; k++) {
        int q = texelFetch(uY, p + D[k] * uStep, 0).r;
        int e = (abs(q - y0) * inv) >> 8;
        if (e >= 1024) continue;
        int g = GK[k] * gauss(e);
        wt += g;
        sum += q * g;
    }
    int f = (sum + wt / 2) / wt;
    outY = y0 + (((f - y0) * uMix) >> 8);
}
"""

    const val FINISH = HEAD + """
uniform float uSharpen;
uniform float uToe;
uniform vec3 uMissing[16];
uniform bool uHdr;
uniform isampler2D uShortY;
uniform isampler2D uShortUV;
uniform sampler2D uGrid;
uniform float uPress;
uniform float uLift;
layout(location = 0) out vec4 outColor;
const float WHITE = 4080.0;

float sharpened(ivec2 p, int y0) {
    ivec2 size = textureSize(uY, 0);
    float v = float(y0);
    if (uSharpen <= 0.0 || p.x == 0 || p.y == 0 || p.x == size.x - 1 || p.y == size.y - 1) return v;
    #define S(x, y) texelFetch(uY, p + ivec2(x, y), 0).r
    float blur = float(4 * y0 + 2 * (S(-1, 0) + S(1, 0) + S(0, -1) + S(0, 1)) + S(-1, -1) + S(1, -1) + S(-1, 1) + S(1, 1)) / 16.0;
    float e = v - blur;
    float noise = uSigmaY[bin(y0)] / texelFetch(uRootN, p / 2, 0).r * 8.0;
    e = e > noise ? e - noise : (e < -noise ? e + noise : 0.0);
    return v + clamp(e * uSharpen, -224.0, 224.0);
}

vec3 colour(isampler2D uv, ivec2 p, float y) {
    ivec2 c = p / 2;
    ivec2 d = clamp(c + ivec2((p.x & 1) == 0 ? -1 : 1, (p.y & 1) == 0 ? -1 : 1), ivec2(0), textureSize(uv, 0) - 1);
    vec2 t = vec2(9 * texelFetch(uv, c, 0).rg + 3 * texelFetch(uv, ivec2(d.x, c.y), 0).rg
        + 3 * texelFetch(uv, ivec2(c.x, d.y), 0).rg + texelFetch(uv, d, 0).rg) / 16.0 - 2048.0;
    return vec3(y + 1.402 * t.y, y - 0.344136 * t.x - 0.714136 * t.y, y + 1.772 * t.x);
}

vec3 light(vec3 c) {
    vec3 x = clamp(c / WHITE, 0.0, 1.0);
    if (uToe == 0.0) return mix(x / 12.92, pow((x + 0.055) / 1.055, vec3(2.4)), vec3(greaterThan(x, vec3(0.04045))));
    float root = sqrt(uToe);
    vec3 v = max(min(c / WHITE, 1.0) * (sqrt(1.0 + uToe) - root) + root, 0.0);
    return max(v * v - uToe, 0.0);
}

vec3 screen(vec3 x) {
    x = max(x, 0.0);
    return mix(12.92 * x, 1.055 * pow(x, vec3(1.0 / 2.4)) - 0.055, vec3(greaterThan(x, vec3(0.0031308)))) * WHITE;
}

float smooth_(float lo, float hi, float x) { float t = clamp((x - lo) / (hi - lo), 0.0, 1.0); return t * t * (3.0 - 2.0 * t); }
float top(vec3 c) { return max(c.r, max(c.g, c.b)); }

float tone(float b) {
    float t = b;
    if (b > -2.0) t += uPress * (-2.0 + 1.75 * (1.0 - exp(-(b + 2.0) / 1.75)) - b);
    return t + uLift * smooth_(2.5, 4.5, -b) * (1.0 - smooth_(8.0, 11.0, -b));
}

float grid(ivec2 a, ivec2 b, vec2 f, ivec2 o) {
    return mix(mix(texelFetch(uGrid, a + o, 0).r, texelFetch(uGrid, ivec2(b.x, a.y) + o, 0).r, f.x),
        mix(texelFetch(uGrid, ivec2(a.x, b.y) + o, 0).r, texelFetch(uGrid, b + o, 0).r, f.x), f.y);
}

vec3 hdr(ivec2 p, vec3 was, vec3 c) {
    // one plain texture with six pictures side by side: a, b, the exposure ratio, and the light around in red, green and blue
    ivec2 part = ivec2(textureSize(uGrid, 0).x / 6, 0);
    ivec2 last = ivec2(part.x, textureSize(uGrid, 0).y) - 1;
    vec2 g = clamp((vec2(p) + 0.5) / 8.0 - 0.5, vec2(0.0), vec2(last));
    ivec2 g0 = ivec2(g);
    ivec2 g1 = min(g0 + 1, last);
    vec2 f = g - vec2(g0);
    vec3 t = vec3(smooth_(0.80, 0.96, was.r), smooth_(0.80, 0.96, was.g), smooth_(0.80, 0.96, was.b));
    int sy = texelFetch(uShortY, p, 0).r;
    if (top(t) > 0.0 && sy != -32768) {
        vec3 s = light(colour(uShortUV, p, float(sy))) * exp2(grid(g0, g1, f, 2 * part));
        float sure = smooth_(0.4, 0.65, top(s) / max(top(c), 1.0 / 4096.0));
        // the colours that aren't burnt out say exactly how the two pictures relate here
        float rest = 0.1 * top(s) + 1.0 / 4096.0;
        s *= clamp((dot(1.0 - t, c) + rest) / (dot(1.0 - t, s) + rest), 0.6, 1.6);
        vec3 around = vec3(grid(g0, g1, f, 3 * part), grid(g0, g1, f, 4 * part), grid(g0, g1, f, 5 * part));
        c += (s * sure + max(around, c) * (1.0 - sure) - c) * t;
    }
    float x = log2(max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 1.0 / 4096.0));
    float b = grid(g0, g1, f, ivec2(0)) * x + grid(g0, g1, f, part);
    c *= exp2(tone(b) - b);
    float m = top(c);
    if (m > 0.8) {
        float soft = 0.8 + 0.2 * (1.0 - exp(-(m - 0.8) / 0.2));
        float second = c.r + c.g + c.b - m - min(c.r, min(c.g, c.b));
        float fade = 0.25 * (1.0 - soft / m) * smooth_(0.3, 0.8, second / m);
        c *= soft / m;
        c += (soft - c) * fade;
    }
    return screen(c);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    int y0 = texelFetch(uY, p, 0).r;
    vec3 c = colour(uUV, p, sharpened(p, y0));
    if (uHdr || uToe > 0.0) {
        vec3 was = c / WHITE;
        c = light(c) + uMissing[bin(y0)];
        c = uHdr ? hdr(p, was, c) : screen(c);
    }
    vec3 o = clamp(floor(c / 16.0 + 0.5), 0.0, 255.0) / 255.0;
    // read back as little-endian ARGB, which is what Bitmap.setPixels takes
    outColor = vec4(o.b, o.g, o.r, 1.0);
}
"""
}

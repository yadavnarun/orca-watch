package dev.orcawatch.critter

import android.opengl.GLES30.*

internal class Program(vertex: String, fragment: String) {
    val id: Int = glCreateProgram()
    private val places = HashMap<String, Int>()

    init {
        check(id != 0) { "program: glCreateProgram failed" }
        val shaders = ArrayList<Int>(2)
        try {
            for ((kind, source) in listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment)) {
                val shader = glCreateShader(kind)
                check(shader != 0) { "shader: glCreateShader failed" }
                shaders += shader
                glShaderSource(shader, "#version 300 es\n$source")
                glCompileShader(shader)
                val ok = IntArray(1)
                glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "shader: " + glGetShaderInfoLog(shader) }
                glAttachShader(id, shader)
            }
            glLinkProgram(id)
            val linked = IntArray(1)
            glGetProgramiv(id, GL_LINK_STATUS, linked, 0)
            check(linked[0] != 0) { "program: " + glGetProgramInfoLog(id) }
        } catch (t: Throwable) {
            glDeleteProgram(id)
            throw t
        } finally {
            for (shader in shaders) {
                glDeleteShader(shader)
            }
        }
    }

    fun at(name: String): Int = places.getOrPut(name) { glGetUniformLocation(id, name) }
}

/** Fur drawn as a stack of thin shells, each showing only the strands that reach its height. One draw call a part. */
internal const val FUR_VERTEX = """
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in vec2 aUv;
uniform mat4 uMvp;
uniform mat4 uModel;
uniform float uLength;
uniform float uShells;
uniform vec3 uPull;
uniform float uDense;
out highp vec2 vUv;
out mediump vec3 vAt;
out mediump float vHeight;
out mediump vec2 vLight;
out mediump float vShine;
void main() {
  float h = uShells < 1.5 ? 0.0 : float(gl_InstanceID) / (uShells - 1.0);
  vec3 p = aPos + aNormal * (uLength * h) + uPull * (h * h * uLength);
  gl_Position = uMvp * vec4(p, 1.0);
  vec3 n = normalize(mat3(uModel) * aNormal);
  float key = dot(n, normalize(vec3(-0.45, 0.75, 0.62))) * 0.5 + 0.5;
  float edge = 1.0 - max(n.z, 0.0);
  vLight = vec2(key, edge * edge * edge);
  vec3 half_ = normalize(vec3(-0.45, 0.75, 1.62));
  vShine = pow(max(dot(n, half_), 1e-5), 40.0);
  vUv = aUv * uDense;
  vAt = aPos;
  vHeight = h;
}
"""

internal const val FUR_FRAGMENT = """
precision mediump float;
in highp vec2 vUv;
in vec3 vAt;
in float vHeight;
in vec2 vLight;
in float vShine;
uniform sampler2D uStrands;
uniform vec3 uMain;
uniform vec3 uSecond;
uniform float uPattern;
uniform float uFurry;
uniform float uGloss;
uniform vec3 uGlow;
out vec4 colour;
float oval(vec2 p, vec2 c, vec2 r) { vec2 d = (p - c) / r; return dot(d, d); }
void main() {
  vec3 base = uMain;
  float alpha = 1.0;
  float shade = 1.0;
  if (uFurry > 0.5) {
    vec2 clump = texture(uStrands, vUv * 0.5).ba - 0.5;
    vec4 strand = texture(uStrands, vUv + clump * vHeight * 0.16);
    alpha = vHeight < 0.01 ? 1.0 : smoothstep(vHeight * 0.92 - 0.10, vHeight * 0.92 + 0.14, strand.r + clump.x * 0.35 * vHeight);
    if (alpha < 0.12) discard;
    if (uPattern > 0.5) {
      // An orca's white front, and the white patch over each eye.
      vec2 p = vAt.xy + clump * 0.10;
      float white = smoothstep(1.08, 0.94, oval(p, vec2(0.0, -0.62), vec2(0.74, 0.70)));
      vec2 q = vec2(abs(p.x) - 0.60, p.y - 0.42);
      q = vec2(q.x * 0.82 + q.y * 0.57, q.y * 0.82 - q.x * 0.57);
      white = max(white, smoothstep(1.12, 0.9, oval(q, vec2(0.0), vec2(0.15, 0.225))));
      base = mix(uMain, uSecond, white * step(0.0, vAt.z));
    }
    // Dark between the strands, bright at their tips.
    shade = mix(0.50, 1.10, vHeight) * (0.86 + 0.28 * strand.g);
  }
  // Shadows keep the fur's own colour rather than going grey.
  vec3 deep = base * base * 0.55 + base * 0.12;
  vec3 lit = mix(deep, base * 1.12 + 0.03, smoothstep(0.12, 0.92, vLight.x)) * shade;
  lit += uGlow * vLight.y * (0.30 + 0.5 * vHeight);
  lit += vShine * uGloss;
  colour = vec4(lit * alpha, alpha);
}
"""

internal const val FACE_VERTEX = """
layout(location=0) in vec3 aPos;
layout(location=2) in vec2 aUv;
uniform mat4 uMvp;
out highp vec2 vAt;
void main() { 
  gl_Position = uMvp * vec4(aPos, 1.0);
  gl_Position.z -= 0.035 * gl_Position.w; // over any strand that sticks out
  vAt = aUv;
}
"""

/** The whole face, colours already multiplied by alpha like the rest, a few numbers,
 * so any two expressions melt into each other. */
internal const val FACE_FRAGMENT = """
precision highp float;
in vec2 vAt;
uniform vec4 uLid;      // open left, open right, tilt, lower lid
uniform vec4 uLook;     // x, y, pupil size, kind of eye
uniform vec4 uMouth;    // width, open, smile, roundness
uniform vec4 uBrow;     // height, tilt, strength, blush
uniform vec3 uIris;
uniform vec3 uBrowColour;
uniform float uTime;
uniform float uWink;
out vec4 colour;
const vec3 INK = vec3(0.045, 0.04, 0.085);
const float S = 0.011;
float fill(float d) { return smoothstep(S, -S, d); }
vec4 over(vec4 a, vec3 c, float k) { return vec4(mix(a.rgb, c, k), a.a + (1.0 - a.a) * k); }
float capsule(vec2 p, vec2 a, vec2 b, float r) { vec2 q = p - a, d = b - a; return length(q - d * clamp(dot(q, d) / dot(d, d), 0.0, 1.0)) - r; }
float heart(vec2 p) {
  p.x = abs(p.x);
  if (p.y + p.x > 1.0) return length(p - vec2(0.25, 0.75)) - 0.3535534;
  vec2 q = p - vec2(0.0, 1.0); float m = 0.5 * max(p.x + p.y, 0.0); vec2 r = p - m;
  return sqrt(min(dot(q, q), dot(r, r))) * (p.x <= p.y ? -1.0 : 1.0);
}
float star(vec2 p) {
  float a = dot(p, p) < 1e-6 ? 0.0 : atan(p.x, p.y); float k = 6.2831853 / 5.0;
  a = abs(mod(a + k * 0.5, k) - k * 0.5);
  vec2 q = length(p) * vec2(sin(a), cos(a));
  vec2 tip = vec2(0.0, 1.0), notch = 0.52 * vec2(sin(k * 0.5), cos(k * 0.5));
  vec2 e = notch - tip, n = normalize(vec2(-e.y, e.x));
  return dot(q - tip, n) * (n.y > 0.0 ? 1.0 : -1.0) - 0.06;
}
vec4 eye(vec4 c, float side) {
  vec2 p = vAt - vec2(0.375 * side, -0.005);
  if (abs(p.x) > 0.27 || abs(p.y) > 0.30) return c;
  float open = side < 0.0 ? uLid.x : uLid.y;
  float kind = uLook.w;
  if (uWink > 0.5 && side > 0.0) kind = 1.0;
  if (kind > 0.5) {
    float d; vec3 tint = INK;
    if (kind < 1.5) { vec2 q = p + vec2(0.0, 0.075); d = q.y < 0.0 ? length(vec2(abs(q.x) - 0.145, q.y)) - 0.027 : abs(length(q * vec2(1.0, 0.95)) - 0.145) - 0.027; }
    else if (kind < 2.5) { vec2 q = p - vec2(0.0, 0.03); d = q.y > 0.0 ? length(vec2(abs(q.x) - 0.135, q.y)) - 0.022 : abs(length(q * vec2(1.0, 1.45)) - 0.135) - 0.022; }
    else if (kind < 3.5) { float beat = 1.0 + 0.10 * sin(uTime * 7.0); d = heart((p + vec2(0.0, 0.19)) / (0.36 * beat)) * 0.36; tint = vec3(1.0, 0.27, 0.42); }
    else if (kind < 4.5) { d = star(p / 0.21) * 0.2; tint = vec3(1.0, 0.80, 0.25); }
    else { float r = length(p); float a = dot(p, p) < 1e-6 ? 0.0 : atan(p.y, p.x * side); d = max(abs(fract((a / 6.2831853) + r * 13.0 - uTime * 0.7) - 0.5) * 0.075 - 0.019, r - 0.175); }
    float k = fill(d);
    c = over(c, tint, k);
    if (kind > 2.5 && kind < 4.5) c = over(c, vec3(1.0), fill(length(p - vec2(-0.07, 0.07)) - 0.03) * 0.85);
    return c;
  }
  vec2 r = vec2(0.180, 0.222);
  float shape = (length(p / r) - 1.0) * 0.19;
  float upper = mix(-0.18, 0.26, open) + uLid.z * p.x * side + mix(3.2, -1.6, open) * p.x * p.x;
  float lower = -0.255 + 0.30 * uLid.w - 1.8 * p.x * p.x * uLid.w;
  float lids = max(p.y - upper, lower - p.y);
  float k = fill(max(shape, lids));
  vec2 q = p - uLook.xy * 0.5;
  // Deep at the top, lit from below like a marble.
  float low = smoothstep(0.10, -0.20, q.y);
  vec3 ball = mix(INK, uIris, low * 0.95);
  float pupil = length((q + vec2(0.0, 0.01)) / vec2(0.104, 0.130) / uLook.z) - 1.0;
  ball = mix(INK, ball, smoothstep(-0.10, 0.22, pupil));
  ball += uIris * 0.55 * smoothstep(0.045, 0.0, abs(length(q / vec2(0.84, 1.0) + vec2(0.0, 0.015)) - 0.162)) * low;
  ball = mix(ball, INK, smoothstep(-0.040, -0.016, shape));
  c = over(c, ball, k);
  vec2 g = p - uLook.xy * 0.25;
  float twinkle = 1.0 + 0.05 * sin(uTime * 3.1);
  c = over(c, vec3(1.0), k * fill(length((g - vec2(-0.058, 0.092)) / vec2(1.0, 1.15)) - 0.062 * twinkle));
  c = over(c, vec3(1.0), k * fill(length(g - vec2(0.068, -0.082)) - 0.030));
  c = over(c, vec3(1.0), k * 0.8 * fill(length(g - vec2(0.036, 0.140)) - 0.015));
  // The edge of a lowered lid.
  c = over(c, INK, fill(max(max(abs(p.y - upper) - 0.017, shape - 0.02), lower - p.y)) * smoothstep(0.98, 0.86, open));
  return c;
}
void main() {
  vec4 c = vec4(0.0);
  vec2 m = vec2(abs(vAt.x), vAt.y);
  float blush = smoothstep(1.0, 0.0, length((m - vec2(0.640, -0.235)) / vec2(0.170, 0.115)));
  c = over(c, vec3(1.0, 0.42, 0.47), blush * uBrow.w);
  c = eye(c, -1.0);
  c = eye(c, 1.0);
  float lean = uBrow.y;
  vec2 b = vec2(m.x - 0.375, vAt.y - 0.295 - uBrow.x);
  c = over(c, uBrowColour, uBrow.z * fill(capsule(b, vec2(-0.062, 0.062 * lean), vec2(0.062, -0.062 * lean), 0.024)));
  vec2 p = vAt - vec2(uLook.x * 0.25, -0.235 + uLook.y * 0.2);
  float w = max(uMouth.x, 0.001);
  if (uMouth.y > 0.06) {
    float bow = sqrt(max(1.0 - (p.x * p.x) / (w * w), 0.0));
    float drop = 0.30 * uMouth.y * bow;
    float top = drop * uMouth.w * 0.8 + 0.022 * uMouth.z * (1.0 - bow);
    float d = max(max(p.y - top, -drop - p.y), abs(p.x) - w);
    float k = fill(d * 0.9);
    c = over(c, vec3(0.33, 0.07, 0.13), k);
    c = over(c, vec3(1.0, 0.50, 0.53), k * fill(length((p - vec2(0.0, -0.30 * uMouth.y - 0.015)) / vec2(1.25, 1.0)) - 0.080));
    c = over(c, INK, fill(abs(d) - 0.010));
  } else {
    // Two little curves, up at the ends when pleased and down when not.
    float x = clamp(abs(p.x) / w, 0.0, 1.0);
    float y = -uMouth.z * 0.062 * sin(3.1415927 * x) + 0.03 * uMouth.z * x;
    float d = length(vec2(max(abs(p.x) - w, 0.0), (p.y - y) * (1.0 - 0.25 * abs(uMouth.z)))) - 0.0165;
    c = over(c, INK, fill(d));
  }
  if (c.a < 0.01) discard;
  colour = c;
}
"""

internal const val FLAT_VERTEX = """
layout(location=0) in vec3 aPos;
layout(location=2) in vec2 aUv;
uniform vec4 uBox;
uniform vec4 uCell;
uniform float uTurn;
out highp vec2 vUv;
out highp vec2 vAt;
void main() {
  float c = cos(uTurn), s = sin(uTurn);
  gl_Position = vec4(uBox.xy + vec2(aPos.x * c - aPos.y * s, aPos.x * s + aPos.y * c) * uBox.zw, 0.0, 1.0);
  vUv = uCell.xy + aUv * uCell.zw;
  vAt = aPos.xy;
}
"""

/** Kind 0 is a soft glow, 1 a little picture, 2 the light along the watch's edge. */
internal const val FLAT_FRAGMENT = """
precision highp float;
in vec2 vUv;
in vec2 vAt;
uniform sampler2D uPictures;
uniform vec4 uTint;
uniform vec4 uEdge;   // kind, sweep position, width, sweep strength
out vec4 colour;
void main() {
  float a;
  if (uEdge.x < 0.5) { float d = max(1.0 - length(vAt), 0.0); a = d * d; }
  else if (uEdge.x < 1.5) a = texture(uPictures, vUv).a;
  else {
    float r = length(vAt);
    if (r < 0.80) discard;
    a = smoothstep(uEdge.z, 0.0, abs(r - 0.968)) * smoothstep(1.0, 0.985, r);
    float turn = fract(atan(vAt.y, vAt.x) / 3.1415927 + uEdge.y);
    a *= mix(1.0, turn * turn, uEdge.w);
  }
  colour = vec4(uTint.rgb * uTint.a * a, uTint.a * a);
}
"""

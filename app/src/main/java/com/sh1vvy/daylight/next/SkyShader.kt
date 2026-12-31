// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

/*
 * The sky's programs (OpenGL ES 3.0), drawn by SkyRenderer on its own thread.
 *
 * - BAKE: once, the cloud field. Domain-warped value noise that tiles in space and loops in time,
 *   written into the layers of a small texture array. Nothing else ever computes noise; the sky
 *   reads this field with a few texture fetches.
 * - SKY: the slow layer, at half the screen's resolution: the hour's gradient down to a hazy
 *   horizon, the sun (limb-darkened disc, glow, bloom, a 22° halo when high), the moon's glow,
 *   clouds shaded by how much cloud lies toward the light, silver linings, light shafts through
 *   the gaps, a storm's flashes inside the cloud, fog. Alpha keeps how much cloud is there, so the
 *   stars and the moon go behind it.
 * - COMPOSITE: the sky layer scaled up to the screen, with a touch of dither so nothing bands.
 * - STARS, MOON: sharp, at full resolution, behind the cloud.
 * - RAIN, SPLASH, SNOW: particles whose every position comes from time on the GPU. They fall at
 *   their depth's pace and land on the mini-player and the dock (the "ledges"), following the
 *   capsule's curve: rain splashes there, snow settles for a moment and melts.
 */

internal const val SKY_FULLSCREEN_VS =
  """#version 300 es
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

/** Writes one layer of the cloud field: [0, 1) of tile in x and y, `z` along the loop. */
internal const val SKY_BAKE_FS =
  """#version 300 es
precision highp float;
precision highp int;
uniform vec2 size;
uniform vec2 tile;
uniform float z;
uniform int loopCells;
layout(location = 0) out vec4 o;

uint hash(ivec3 c) {
  uvec3 q = uvec3(c);
  uint h = q.x * 1597334677u ^ q.y * 3812015801u ^ q.z * 2798796415u;
  h ^= h >> 16; h *= 2246822519u; h ^= h >> 13; h *= 3266489917u; h ^= h >> 16;
  return h;
}

float lattice(ivec3 c, ivec3 period) {
  c = ((c % period) + period) % period;
  return float(hash(c) & 65535u) / 65535.0;
}

// Value noise that repeats every `period` cells, so the field tiles and loops seamlessly.
float noise(vec3 p, ivec3 period) {
  ivec3 i = ivec3(floor(p));
  vec3 f = fract(p);
  vec3 u = f * f * (3.0 - 2.0 * f);
  float a = mix(lattice(i, period), lattice(i + ivec3(1, 0, 0), period), u.x);
  float b = mix(lattice(i + ivec3(0, 1, 0), period), lattice(i + ivec3(1, 1, 0), period), u.x);
  float c = mix(lattice(i + ivec3(0, 0, 1), period), lattice(i + ivec3(1, 0, 1), period), u.x);
  float d = mix(lattice(i + ivec3(0, 1, 1), period), lattice(i + ivec3(1, 1, 1), period), u.x);
  return mix(mix(a, b, u.y), mix(c, d, u.y), u.z);
}

float fbm(vec3 p, ivec3 period, int octaves) {
  float v = 0.0;
  float a = 0.5;
  for (int k = 0; k < 5; k++) {
    if (k >= octaves) break;
    v += a * noise(p, period);
    // Each octave doubles the lattice and its period, so every octave still tiles.
    p = p * 2.0 + vec3(3.1, 1.7, 0.0);
    period *= 2;
    a *= 0.5;
  }
  return v;
}

void main() {
  vec2 uv = gl_FragCoord.xy / size;
  ivec3 period = ivec3(int(tile.x), int(tile.y), loopCells);
  vec3 p = vec3(uv * tile, z);
  vec2 q = vec2(fbm(p, period, 3), fbm(p + vec3(5.2, 1.3, 1.9), period, 3));
  float n = fbm(p + vec3(1.7 * q, 0.0), period, 5);
  o = vec4(n, 0.0, 0.0, 1.0);
}
"""

internal const val SKY_FS =
  """#version 300 es
precision highp float;
precision mediump sampler2DArray;
uniform vec2 res;
uniform vec2 layer;
uniform float time;
uniform vec3 top;
uniform vec3 mid;
uniform vec3 hor;
uniform float horizon;
uniform vec2 sunPos;
uniform float sunRadius;
uniform vec3 sunColor;
uniform float sunGlow;
uniform float sunLow;
uniform vec2 moonPos;
uniform float moonRadius;
uniform float moonGlow;
uniform float moonPhase;
uniform float halo;
uniform float cover;
uniform vec3 cloudLit;
uniform vec3 cloudShade;
uniform float flash;
uniform vec2 flashPos;
uniform float fog;
uniform vec3 fogColor;
uniform sampler2DArray field;
uniform float frame;
uniform float frames;
uniform vec2 drift;
uniform vec2 tile;
layout(location = 0) out vec4 o;

float fieldAt(vec2 p, float f) {
  return texture(field, vec3((p + drift) / tile, f)).r;
}

void main() {
  // Screen pixels, y down, whatever the layer's own size.
  vec2 fc = vec2(gl_FragCoord.x, layer.y - gl_FragCoord.y) * (res / layer);
  vec2 uv = fc / res;
  float hz = horizon / res.y;

  // The sky down to the horizon; below it, the haze bank.
  vec3 col = mix(top, mid, smoothstep(0.0, hz * 0.55, uv.y));
  col = mix(col, hor, smoothstep(hz * 0.45, hz * 1.05, uv.y));
  float haze = smoothstep(hz - 0.12, hz + 0.02, uv.y);

  // Near the horizon the sun warms the sky around it (sunrise and sunset).
  float side = exp(-abs(fc.x - sunPos.x) / res.x * 2.4);
  float band = exp(-abs(uv.y - hz) * 7.0);
  col += sunColor * side * band * sunLow * 0.55;

  // The sun: bloom, glow and a limb-darkened disc, sinking into the haze at the horizon.
  float r = length(fc - sunPos) / res.x;
  float rs = sunRadius / res.x;
  float below = smoothstep(horizon - sunRadius * 0.2, horizon + sunRadius * 0.9, fc.y);
  float bloom = exp(-r * 4.2) * 0.38 + exp(-r * 12.0) * 0.5;
  col += sunColor * bloom * sunGlow * (1.0 - below * 0.7);
  float inside = 1.0 - smoothstep(rs * 0.72, rs * 1.04, r);
  float limb = 1.0 - 0.28 * (1.0 - sqrt(max(0.0, 1.0 - (r / rs) * (r / rs))));
  col = mix(col, sunColor * 1.08 * limb, inside * sunGlow * (1.0 - below));

  // When the sun is high and the air clear, a faint 22-degree halo rings it: reddish inside, bluish out.
  float hr = 0.44;
  float ring = exp(-pow((r - hr) / 0.022, 2.0));
  vec3 tint = mix(vec3(1.0, 0.78, 0.62), vec3(0.72, 0.82, 1.0), smoothstep(hr - 0.025, hr + 0.025, r));
  col += tint * ring * 0.11 * halo * (1.0 - below);

  // Clouds: the baked field, two neighbouring moments of its loop blended.
  vec2 p = fc / res.y * 2.3;
  float f0 = floor(frame);
  float f1 = mod(f0 + 1.0, frames);
  float density = 0.0;
  float threshold = 0.74 - cover * 0.44;
  if (cover > 0.001) {
    float n = mix(fieldAt(p, f0), fieldAt(p, f1), frame - f0);
    density = smoothstep(threshold, threshold + 0.3, n);
    density *= 1.0 - smoothstep(hz - 0.18, hz + 0.05, uv.y) * 0.85;
    // How much cloud lies toward the light: that side is lit, the far side in shadow.
    vec2 light = sunGlow > 0.05 ? sunPos : moonPos;
    vec2 toward = normalize(light - fc + vec2(0.0001));
    float ahead = smoothstep(threshold, threshold + 0.3, fieldAt(p + toward * 0.12, f0));
    float shadow = exp(-max(0.0, ahead - density * 0.5) * 2.2);
    vec3 cloud = mix(cloudShade, cloudLit, clamp(0.25 + 0.75 * shadow + 0.2 * (1.0 - uv.y), 0.0, 1.0));
    // Silver lining: thin cloud edges near the sun glow.
    cloud += sunColor * density * (1.0 - density) * 3.0 * exp(-r * 5.5) * sunGlow * (1.0 - below);
    // A storm's lightning, lighting the cloud from inside.
    cloud += vec3(0.78, 0.8, 0.95) * flash * (0.3 + 0.7 * density) * exp(-length(fc - flashPos) / res.x * 1.6);
    col = mix(col, cloud, density * 0.93);

    // Light shafts through the gaps, toward the sun.
    if (sunGlow > 0.05 && cover > 0.15) {
      float open = 0.0;
      for (int i = 0; i < 4; i++) {
        vec2 sp = mix(fc, sunPos, float(i) / 4.0) / res.y * 2.3;
        open += 1.0 - smoothstep(threshold, threshold + 0.3, fieldAt(sp, f0));
      }
      open /= 4.0;
      col += sunColor * pow(open, 3.0) * exp(-r * 2.2) * sunGlow * 0.22 * (1.0 - below) * (1.0 - haze * 0.6);
    }
  }
  col += vec3(0.6, 0.62, 0.72) * flash * 0.08;

  // The moon's glow, and a wider faint halo in the night air (its disc is drawn sharp over this).
  float md = length((fc - moonPos) / moonRadius);
  float moonBelow = smoothstep(horizon - moonRadius * 0.2, horizon + moonRadius, moonPos.y);
  float lit = 0.5 - 0.5 * cos(moonPhase * 6.2831853);
  col += vec3(0.8, 0.84, 0.95) * (exp(-md * 1.1) * 0.16 + exp(-md * 0.28) * 0.06) * (0.35 + 0.65 * lit) * moonGlow * (1.0 - moonBelow);

  // Fog: the air itself thickens, in slow banks, more of it low down.
  if (fog > 0.001) {
    float bank = smoothstep(0.3, 0.75, fieldAt(p * 0.45 + vec2(time * 0.012, 0.0), f0));
    float amount = fog * (0.45 + 0.35 * bank) * (0.55 + 0.45 * smoothstep(0.1, 0.9, uv.y));
    col = mix(col, fogColor, amount);
    density = max(density, amount);
  }
  o = vec4(col, density);
}
"""

internal const val SKY_COMPOSITE_FS =
  """#version 300 es
precision highp float;
uniform sampler2D sky;
uniform vec2 res;
uniform float time;
layout(location = 0) out vec4 o;

float hash(vec2 p) {
  p = fract(p * vec2(123.34, 456.21));
  p += dot(p, p + 45.32);
  return fract(p.x * p.y);
}

void main() {
  vec3 col = texture(sky, gl_FragCoord.xy / res).rgb;
  col += (hash(gl_FragCoord.xy + fract(time)) - 0.5) / 255.0;
  o = vec4(col, 1.0);
}
"""

/** Four random numbers per index, shared by every particle program. */
private const val PARTICLE_COMMON =
  """
vec4 random4(int i) {
  uint h = uint(i) * 747796405u + 2891336453u;
  vec4 r;
  for (int k = 0; k < 4; k++) {
    h ^= h >> 16; h *= 2246822519u; h ^= h >> 13; h *= 3266489917u; h ^= h >> 16;
    r[k] = float(h & 65535u) / 65535.0;
  }
  return r;
}

vec4 ndc(vec2 px) {
  return vec4(px.x / res.x * 2.0 - 1.0, 1.0 - px.y / res.y * 2.0, 0.0, 1.0);
}

// Where something falling at x meets a ledge (left, top, right, bottom; a capsule), or never.
float ledgeY(vec4 l, float x) {
  if (l.z <= l.x || x < l.x || x > l.z) return 1e9;
  float r = min((l.w - l.y) * 0.5, (l.z - l.x) * 0.5);
  float cx = clamp(x, l.x + r, l.z - r);
  float dx = x - cx;
  return l.y + r - sqrt(max(r * r - dx * dx, 0.0));
}

float groundAt(float x, float floorY) {
  return min(min(ledgeY(ledgeA, x), ledgeY(ledgeB, x)), floorY);
}
"""

internal const val SKY_STARS_VS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform float time;
uniform float dp;
uniform float horizon;
uniform float visible;
uniform sampler2D sky;
uniform vec4 ledgeA;
uniform vec4 ledgeB;
out float vAlpha;
""" + PARTICLE_COMMON + """
void main() {
  vec4 r = random4(gl_VertexID + 9000);
  vec2 at = vec2(r.x * res.x, r.y * 0.7 * horizon * 0.9);
  float twinkle = 0.35 + 0.5 * (0.5 + 0.5 * sin(time * (0.5 + r.z * 1.4) + r.x * 40.0));
  // Behind the cloud: a star shows only where the sky above it is clear.
  float cloud = texture(sky, vec2(at.x / res.x, 1.0 - at.y / res.y)).a;
  vAlpha = twinkle * visible * (1.0 - cloud);
  gl_PointSize = (0.5 + r.w * 1.1) * dp * 2.6;
  gl_Position = ndc(at);
}
"""

internal const val SKY_STARS_FS =
  """#version 300 es
precision mediump float;
in float vAlpha;
layout(location = 0) out vec4 o;
void main() {
  float d = length(gl_PointCoord * 2.0 - 1.0);
  float a = smoothstep(1.0, 0.3, d) * vAlpha;
  o = vec4(vec3(a), a);
}
"""

internal const val SKY_MOON_VS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform vec2 centre;
uniform float radius;
out vec2 vPx;
void main() {
  vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
  vPx = centre + corner * radius * 1.05;
  gl_Position = vec4(vPx.x / res.x * 2.0 - 1.0, 1.0 - vPx.y / res.y * 2.0, 0.0, 1.0);
}
"""

/** The moon's disc: a sphere lit for tonight's phase from the sun's side, wrapped with NASA's LROC colour map. */
internal const val SKY_MOON_FS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform vec2 centre;
uniform float radius;
uniform float phase;
uniform vec2 light;
uniform float strength;
uniform vec3 skyColor;
uniform sampler2D moonMap;
uniform sampler2D sky;
in vec2 vPx;
layout(location = 0) out vec4 o;
void main() {
  vec2 mp = (vPx - centre) / radius;
  float md = length(mp);
  if (md >= 1.0) discard;
  float z = sqrt(1.0 - md * md);
  float a = phase * 6.2831853;
  vec3 l = normalize(vec3(light.x * sin(a), light.y * sin(a), -cos(a)));
  float shade = smoothstep(-0.03, 0.14, dot(vec3(mp.x, mp.y, z), l));
  float lon = atan(mp.x, z);
  float lat = asin(clamp(-mp.y, -1.0, 1.0));
  vec3 surface = texture(moonMap, vec2(lon / 6.2831853 + 0.5, 0.5 - lat / 3.1415927)).rgb * 1.08 * (0.82 + 0.18 * z);
  vec3 col = mix(skyColor + vec3(0.015, 0.02, 0.03), surface, shade);
  float cloud = texture(sky, vec2(vPx.x / res.x, 1.0 - vPx.y / res.y)).a;
  float alpha = (1.0 - smoothstep(0.9, 1.0, md)) * strength * (1.0 - cloud * 0.9);
  o = vec4(col * alpha, alpha);
}
"""

internal const val SKY_RAIN_VS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform float time;
uniform float dp;
uniform float pace;
uniform float lengthScale;
uniform float widthScale;
uniform float alphaScale;
uniform float slant;
uniform vec4 ledgeA;
uniform vec4 ledgeB;
out vec2 vQ;
out float vAlpha;
""" + PARTICLE_COMMON + """
void main() {
  vec4 r = random4(gl_InstanceID);
  // Depth: far drops are short, thin, faint and slow; the nearest are wide and soft (out of focus).
  float depth = r.x;
  float near = smoothstep(0.82, 1.0, depth);
  float len = mix(9.0, 30.0, depth) * dp * lengthScale;
  float width = mix(0.9, 2.1, depth) * dp * widthScale * (1.0 + near * 1.4);
  float speed = res.y * mix(0.95, 1.75, depth) * pace;
  float s = slant + (r.w - 0.5) * 0.05;
  float travel = res.y + len;
  float head = fract(r.z + time * speed / travel) * travel;
  float x0 = mix(min(0.0, -s * res.y), max(res.x, res.x - s * res.y), r.y);
  float hx = x0 + s * head;
  // A drop ends where it meets a ledge: shortened as it arrives, gone once it has landed.
  float ground = groundAt(hx, res.y + len);
  float tail = head - len;
  float end = min(head, ground);
  float visible = step(tail, end - 0.5);
  vec2 dir = normalize(vec2(s, 1.0));
  vec2 from = vec2(x0 + s * tail, tail);
  vec2 to = vec2(x0 + s * end, end);
  float along = float(gl_VertexID >> 1);
  float across = float(gl_VertexID & 1) * 2.0 - 1.0;
  vec2 at = mix(from, to, along) + vec2(dir.y, -dir.x) * across * (width * 0.5 + 1.0);
  vQ = vec2(across * (width * 0.5 + 1.0) / max(width * 0.5, 0.5), along);
  vAlpha = mix(0.22, 0.62, depth) * (1.0 - near * 0.45) * alphaScale * visible;
  gl_Position = ndc(at);
}
"""

internal const val SKY_RAIN_FS =
  """#version 300 es
precision mediump float;
uniform vec3 tint;
in vec2 vQ;
in float vAlpha;
layout(location = 0) out vec4 o;
void main() {
  // Soft across its width, fading toward the tail.
  float a = vAlpha * smoothstep(1.0, 0.15, abs(vQ.x)) * vQ.y;
  o = vec4(tint * a, a);
}
"""

internal const val SKY_SPLASH_VS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform float time;
uniform float dp;
uniform float pace;
uniform float alphaScale;
uniform vec4 ledgeA;
uniform vec4 ledgeB;
out vec2 vQ;
out float vAlpha;
""" + PARTICLE_COMMON + """
void main() {
  vec4 r = random4(gl_InstanceID + 5000);
  float wa = max(ledgeA.z - ledgeA.x, 0.0);
  float wb = max(ledgeB.z - ledgeB.x, 0.0);
  vec4 l = r.x * (wa + wb) < wa ? ledgeA : ledgeB;
  float x = mix(l.x + 6.0 * dp, l.z - 6.0 * dp, r.y);
  float y = groundAt(x, 1e9);
  // Each splash is a short ring opening flat along the surface, then gone until its next drop.
  float period = mix(0.32, 0.8, r.z) / pace;
  float life = fract(r.w + time / period) / 0.3;
  float on = step(life, 1.0) * step(y, res.y) * step(1.0, wa + wb);
  float radius = mix(1.5, 6.5, min(life, 1.0)) * dp * (0.7 + 0.6 * r.x);
  vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
  vQ = corner * 1.2;
  vAlpha = (1.0 - min(life, 1.0)) * 0.5 * alphaScale * on;
  gl_Position = ndc(vec2(x, y) + corner * 1.2 * vec2(radius, radius * 0.32));
}
"""

internal const val SKY_SPLASH_FS =
  """#version 300 es
precision mediump float;
uniform vec3 tint;
in vec2 vQ;
in float vAlpha;
layout(location = 0) out vec4 o;
void main() {
  float d = length(vQ);
  float a = smoothstep(0.5, 0.85, d) * smoothstep(1.1, 0.85, d) * vAlpha;
  o = vec4(tint * a, a);
}
"""

internal const val SKY_SNOW_VS =
  """#version 300 es
precision highp float;
uniform vec2 res;
uniform float time;
uniform float dp;
uniform float alphaScale;
uniform vec4 ledgeA;
uniform vec4 ledgeB;
out vec2 vQ;
out float vAlpha;
out float vSoft;
""" + PARTICLE_COMMON + """
void main() {
  vec4 r = random4(gl_InstanceID + 2000);
  float depth = r.x;
  float near = smoothstep(0.78, 1.0, depth);
  float size = mix(1.6, 4.6, depth) * dp * (1.0 + near * 0.8);
  float speed = res.y * mix(0.045, 0.12, depth);
  float sway = mix(5.0, 16.0, depth) * dp;
  float rate = mix(0.6, 1.3, r.w);
  float x0 = r.y * res.x;
  // Falls to the ledge below it (or off the bottom), rests there a moment, melts, and falls again.
  float ground = groundAt(x0, res.y + size);
  float fall = (ground + size) / speed;
  float rest = ground < res.y ? 2.4 : 0.0;
  float period = fall + rest;
  float t = mod(time + r.z * period, period);
  float landed = step(fall, t);
  float swayAt = landed > 0.5 ? time - (t - fall) : time;
  float x = x0 + sin(swayAt * rate + r.z * 6.2831853) * sway;
  float y = landed > 0.5 ? groundAt(x, ground) - size * 0.4 : -size + t * speed;
  float melt = landed > 0.5 ? 1.0 - (t - fall) / max(rest, 0.001) : 1.0;
  vec2 corner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0;
  vQ = corner;
  vSoft = near;
  vAlpha = mix(0.5, 0.9, depth) * (1.0 - near * 0.35) * melt * alphaScale;
  gl_Position = ndc(vec2(x, y) + corner * size);
}
"""

internal const val SKY_SNOW_FS =
  """#version 300 es
precision mediump float;
in vec2 vQ;
in float vAlpha;
in float vSoft;
layout(location = 0) out vec4 o;
void main() {
  float a = smoothstep(1.0, 0.25 - vSoft * 0.6, length(vQ)) * vAlpha;
  o = vec4(vec3(a), a);
}
"""

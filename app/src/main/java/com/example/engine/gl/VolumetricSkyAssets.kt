package com.example.engine.gl

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Procedural 3D seamless Perlin-Worley volume texture generator + shared GLSL #version 300 es
 * Three.js-style atmospheric scattering (Rayleigh + Mie + twilight ozone), 24-hour celestial
 * cycle (stars, Milky Way, shaded lunar disc), wind-advected cloud shadow projection,
 * and volumetric multi-type cloud raymarcher (Cumulus, Storm Anvil, Cirrus, Stratus, Clear).
 */
object VolumetricSkyAssets {

    const val NOISE_SIZE = 32

    /**
     * Generates a seamless periodic 32x32x32 RGBA8 3D noise volume in pure Kotlin (~5ms on startup):
     * - R: Perlin-Worley base cloud lobe density (sculpted cauliflower cumulus tops)
     * - G: Medium-frequency periodic 3D Worley erosion noise
     * - B: High-frequency Worley/curl detail noise for wispy silhouette sculpting
     * - A: Anisotropic FBM sheet noise for high-altitude cirrus & stratus decks
     */
    fun generate3dCloudNoiseBuffer(): ByteBuffer {
        val n = NOISE_SIZE
        val buf = ByteBuffer.allocateDirect(n * n * n * 4).order(ByteOrder.nativeOrder())
        var ptr = 0
        val out = ByteArray(n * n * n * 4)

        for (z in 0 until n) {
            val fz = z.toFloat() / n
            for (y in 0 until n) {
                val fy = y.toFloat() / n
                for (x in 0 until n) {
                    val fx = x.toFloat() / n

                    // Low-frequency periodic 3D FBM + inverted cellular Worley billow
                    val pFbm = periodicFbm3(fx, fy, fz, basePeriod = 4, octaves = 3, seed = 11)
                    val w4 = 1f - periodicWorley3(fx, fy, fz, cells = 4, seed = 23)
                    val w6 = 1f - periodicWorley3(fx, fy, fz, cells = 6, seed = 41)
                    val perlinWorley = remap01(pFbm, 0.28f - w4 * 0.24f, 0.92f)
                        .coerceIn(0f, 1f) * 0.58f + (w4 * 0.62f + w6 * 0.38f) * 0.42f

                    // Medium Worley erosion
                    val w8 = 1f - periodicWorley3(fx, fy, fz, cells = 8, seed = 67)
                    val w12 = 1f - periodicWorley3(fx, fy, fz, cells = 12, seed = 89)
                    val erosionMed = (w8 * 0.65f + w12 * 0.35f).coerceIn(0f, 1f)

                    // High-frequency crisp cloud edge detail
                    val w16 = 1f - periodicWorley3(fx, fy, fz, cells = 16, seed = 113)
                    val fbmFine = periodicFbm3(fx, fy, fz, basePeriod = 8, octaves = 2, seed = 137)
                    val detailHi = (w16 * 0.62f + fbmFine * 0.38f).coerceIn(0f, 1f)

                    // Layered wispy noise for cirrus/stratus
                    val wisp = (periodicFbm3(fx, fy * 0.5f, fz, basePeriod = 6, octaves = 3, seed = 179) * 0.7f +
                        (1f - w6) * 0.3f).coerceIn(0f, 1f)

                    out[ptr++] = (perlinWorley.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
                    out[ptr++] = (erosionMed * 255f + 0.5f).toInt().toByte()
                    out[ptr++] = (detailHi * 255f + 0.5f).toInt().toByte()
                    out[ptr++] = (wisp * 255f + 0.5f).toInt().toByte()
                }
            }
        }
        buf.put(out)
        buf.position(0)
        return buf
    }

    /**
     * Allocates & uploads the seamless RGBA8 3D cloud texture (`GL_LINEAR` + `GL_REPEAT`).
     */
    fun create3dCloudNoiseTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return 0

        val data = generate3dCloudNoiseBuffer()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_REPEAT)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA8,
            NOISE_SIZE,
            NOISE_SIZE,
            NOISE_SIZE,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            data
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        return texId
    }

    private fun hashInt3(ix: Int, iy: Int, iz: Int, seed: Int): Float {
        var h = ix * 374761393 + iy * 668265263 + iz * 2147483647 + seed * 1597334677
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return ((h ushr 8) and 0xFFFFFF) / 16777216f
    }

    private fun wrapIdx(i: Int, period: Int): Int {
        val m = i % period
        return if (m < 0) m + period else m
    }

    private fun quintic(t: Float): Float = t * t * t * (t * (t * 6f - 15f) + 10f)

    private fun periodicValue3(fx: Float, fy: Float, fz: Float, period: Int, seed: Int): Float {
        val px = fx * period
        val py = fy * period
        val pz = fz * period
        val ix = floor(px).toInt()
        val iy = floor(py).toInt()
        val iz = floor(pz).toInt()
        val tx = quintic(px - ix)
        val ty = quintic(py - iy)
        val tz = quintic(pz - iz)

        val x0 = wrapIdx(ix, period)
        val x1 = wrapIdx(ix + 1, period)
        val y0 = wrapIdx(iy, period)
        val y1 = wrapIdx(iy + 1, period)
        val z0 = wrapIdx(iz, period)
        val z1 = wrapIdx(iz + 1, period)

        val c000 = hashInt3(x0, y0, z0, seed)
        val c100 = hashInt3(x1, y0, z0, seed)
        val c010 = hashInt3(x0, y1, z0, seed)
        val c110 = hashInt3(x1, y1, z0, seed)
        val c001 = hashInt3(x0, y0, z1, seed)
        val c101 = hashInt3(x1, y0, z1, seed)
        val c011 = hashInt3(x0, y1, z1, seed)
        val c111 = hashInt3(x1, y1, z1, seed)

        val x00 = c000 + (c100 - c000) * tx
        val x10 = c010 + (c110 - c010) * tx
        val x01 = c001 + (c101 - c001) * tx
        val x11 = c011 + (c111 - c011) * tx
        val y0v = x00 + (x10 - x00) * ty
        val y1v = x01 + (x11 - x01) * ty
        return y0v + (y1v - y0v) * tz
    }

    private fun periodicFbm3(fx: Float, fy: Float, fz: Float, basePeriod: Int, octaves: Int, seed: Int): Float {
        var sum = 0f
        var amp = 0.5f
        var norm = 0f
        var p = basePeriod
        for (o in 0 until octaves) {
            sum += amp * periodicValue3(fx, fy, fz, p, seed + o * 31)
            norm += amp
            amp *= 0.5f
            p *= 2
        }
        return sum / norm
    }

    private fun periodicWorley3(fx: Float, fy: Float, fz: Float, cells: Int, seed: Int): Float {
        val px = fx * cells
        val py = fy * cells
        val pz = fz * cells
        val ix = floor(px).toInt()
        val iy = floor(py).toInt()
        val iz = floor(pz).toInt()
        val lx = px - ix
        val ly = py - iy
        val lz = pz - iz

        var minDistSq = 4f
        for (dz in -1..1) {
            val cz = wrapIdx(iz + dz, cells)
            for (dy in -1..1) {
                val cy = wrapIdx(iy + dy, cells)
                for (dx in -1..1) {
                    val cx = wrapIdx(ix + dx, cells)
                    val jx = hashInt3(cx, cy, cz, seed)
                    val jy = hashInt3(cx, cy, cz, seed + 17)
                    val jz = hashInt3(cx, cy, cz, seed + 53)
                    val vx = dx + jx - lx
                    val vy = dy + jy - ly
                    val vz = dz + jz - lz
                    val d2 = vx * vx + vy * vy + vz * vz
                    if (d2 < minDistSq) minDistSq = d2
                }
            }
        }
        return min(sqrt(minDistSq), 1f)
    }

    private fun remap01(v: Float, lo: Float, hi: Float): Float {
        if (hi <= lo + 1e-4f) return 0f
        return ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
    }

    // =========================================================================
    // SHARED GLSL: PHYSICAL RAYLEIGH / MIE / 24-HOUR SKY + CLOUD SHADOWS
    // =========================================================================

    const val GLSL_ATMOS_COMMON = """
        const float CLOUD_WORLD_SCALE = 2800.0;

        vec3 computeMoonDir(vec3 sunDir) {
            // Counter-positioned lunar arc visible through dusk, midnight, and pre-dawn
            float ca = -0.88;
            float sa = 0.4749;
            vec2 xz = vec2(sunDir.x * ca - sunDir.z * sa, sunDir.x * sa + sunDir.z * ca);
            float xzLen = max(length(xz), 0.001);
            vec2 dirXZ = xz / xzLen;
            float moonElev = clamp(0.42 - sunDir.y * 0.55, 0.22, 0.72);
            float horiz = sqrt(max(1.0 - moonElev * moonElev, 0.01));
            return normalize(vec3(dirXZ.x * horiz, moonElev, dirXZ.y * horiz));
        }

        float getDayFactor(vec3 sunDir) {
            return smoothstep(-0.06, 0.14, sunDir.y);
        }

        float getNightFactor(vec3 sunDir) {
            return 1.0 - smoothstep(-0.18, 0.04, sunDir.y);
        }

        float getTwilightFactor(vec3 sunDir) {
            return smoothstep(-0.24, 0.02, sunDir.y) * (1.0 - smoothstep(0.05, 0.30, sunDir.y));
        }

        vec3 getCelestialLightDir(vec3 sunDir) {
            return (sunDir.y >= -0.05) ? normalize(sunDir) : computeMoonDir(sunDir);
        }

        vec3 getCelestialLightColor(vec3 sunDir, float stormFactor) {
            float dayF = getDayFactor(sunDir);
            float sunsetWarm = (1.0 - smoothstep(0.04, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - stormFactor * 0.75);
            vec3 sunDayCol = mix(vec3(1.0, 0.96, 0.88), vec3(1.0, 0.56, 0.24), sunsetWarm);
            sunDayCol = mix(sunDayCol, vec3(0.54, 0.60, 0.68), stormFactor);
            vec3 moonCol = mix(vec3(0.26, 0.34, 0.48), vec3(0.14, 0.17, 0.22), stormFactor);
            float sunStrength = smoothstep(-0.08, 0.06, sunDir.y);
            return mix(moonCol, sunDayCol, sunStrength);
        }

        vec3 getCelestialAmbient(vec3 sunDir, float stormFactor, float hemi) {
            float dayF = getDayFactor(sunDir);
            float twiF = getTwilightFactor(sunDir);
            vec3 dayAmb = mix(vec3(0.14, 0.25, 0.34), vec3(0.36, 0.50, 0.64), hemi);
            vec3 twiAmb = mix(vec3(0.10, 0.12, 0.20), vec3(0.24, 0.18, 0.28), hemi);
            vec3 nightAmb = mix(vec3(0.032, 0.052, 0.095), vec3(0.068, 0.098, 0.165), hemi);
            vec3 amb = mix(nightAmb, dayAmb, dayF);
            amb = mix(amb, twiAmb, twiF * 0.65);
            return amb * (1.0 - stormFactor * 0.38);
        }

        float hgPhase(float cosTheta, float g) {
            float g2 = g * g;
            float denom = max(1.0 + g2 - 2.0 * g * cosTheta, 0.02);
            return (1.0 - g2) / (4.0 * 3.14159265 * pow(denom, 1.5));
        }

        float starHash3(vec3 p) {
            p = fract(p * vec3(443.897, 441.423, 437.195));
            p += dot(p, p.yzx + 19.19);
            return fract((p.x + p.y) * p.z);
        }

        float starLayer(vec3 dir, float scale, float densityThresh, float t) {
            vec3 p = dir * scale;
            vec3 id = floor(p);
            vec3 f = fract(p) - 0.5;
            float h = starHash3(id);
            if (h < densityThresh) return 0.0;
            vec3 off = vec3(
                fract(h * 17.31) - 0.5,
                fract(h * 43.17) - 0.5,
                fract(h * 91.53) - 0.5
            ) * 0.52;
            float d = length(f - off);
            float rad = mix(0.05, 0.14, fract(h * 7.13));
            float core = 1.0 - smoothstep(0.0, max(rad, 0.001), d);
            float twinkle = 0.72 + 0.28 * sin(t * (2.2 + fract(h * 11.7) * 4.5) + h * 120.0);
            return core * twinkle;
        }

        // Physical Rayleigh + Mie + Twilight Ozone Scattering + 24h Stars & Shaded Moon
        vec3 computeAtmosphereSky(
            vec3 dir,
            vec3 sunDir,
            float stormFactor,
            float haze,
            float t,
            bool renderCelestials
        ) {
            float up = clamp(dir.y, 0.0002, 1.0);
            float dayF = getDayFactor(sunDir);
            float nightF = getNightFactor(sunDir);
            float twiF = getTwilightFactor(sunDir);
            float sunsetF = (1.0 - smoothstep(0.05, 0.36, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - stormFactor * 0.72);

            // Air-mass optical depth & Rayleigh wavelength scatter (blue-rich zenith, warm horizon extinction)
            float opticalAirMass = 1.0 / (up + 0.09);
            float rayleighDepth = clamp(1.0 - exp(-opticalAirMass * 0.36), 0.0, 1.0);

            vec3 dayZenith = vec3(0.055, 0.32, 0.84);
            vec3 twiZenith = vec3(0.035, 0.08, 0.24);
            vec3 nightZenith = vec3(0.009, 0.018, 0.048);

            vec3 dayHorizon = mix(vec3(0.46, 0.76, 0.98), vec3(0.58, 0.74, 0.88), haze * 0.45);
            vec3 goldenHorizon = vec3(1.02, 0.46, 0.20);
            vec3 twiHorizon = vec3(0.32, 0.16, 0.24);
            vec3 nightHorizon = vec3(0.025, 0.045, 0.095);

            vec3 clearZenith = mix(mix(nightZenith, twiZenith, smoothstep(-0.22, -0.02, sunDir.y)), dayZenith, dayF);
            clearZenith = mix(clearZenith, vec3(0.06, 0.14, 0.38), twiF * 0.55 * (1.0 - stormFactor * 0.7));

            vec3 clearHorizon = mix(nightHorizon, twiHorizon, smoothstep(-0.24, -0.05, sunDir.y));
            clearHorizon = mix(clearHorizon, goldenHorizon, sunsetF * smoothstep(-0.12, 0.04, sunDir.y));
            clearHorizon = mix(clearHorizon, dayHorizon, smoothstep(0.04, 0.34, sunDir.y));

            vec3 stormZenith = mix(vec3(0.02, 0.03, 0.05), vec3(0.08, 0.13, 0.19), 0.18 + 0.82 * dayF);
            vec3 stormHorizon = mix(vec3(0.04, 0.06, 0.09), vec3(0.24, 0.31, 0.39), 0.18 + 0.82 * dayF);

            vec3 zenith = mix(clearZenith, stormZenith, stormFactor);
            vec3 horizon = mix(clearHorizon, stormHorizon, stormFactor);

            // Rayleigh zenith-to-horizon scatter curve
            vec3 col = mix(zenith, horizon, pow(rayleighDepth, mix(1.55, 1.15, twiF)));

            // Atmospheric ozone twilight belt + low sunset directional Mie arch
            float sunDotRaw = dot(dir, normalize(sunDir));
            float sunDot = max(sunDotRaw, 0.0);
            if (twiF > 0.01 && stormFactor < 0.90) {
                float horizonBand = exp(-up * 5.8) * twiF * (1.0 - stormFactor * 0.82);
                float antiSolarGlow = pow(clamp(dot(dir.xz, -normalize(sunDir.xz + vec2(1e-4))), 0.0001, 1.0), 1.4);
                float forwardGlow = pow(max(sunDot, 0.0001), 2.0);
                // Solar amber-crimson glow + Earth's rose "Belt of Venus" opposite sunset
                col += vec3(0.56, 0.21, 0.08) * horizonBand * (0.45 + 0.85 * forwardGlow);
                col += vec3(0.18, 0.09, 0.19) * horizonBand * antiSolarGlow * 0.55;
            }

            // Directional Mie scattering (sun aureole; crisp solar disc rendered only in sky/Snell/glass passes)
            float sunVis = smoothstep(-0.07, 0.04, sunDir.y);
            if (sunVis > 0.005) {
                float mieG = 0.72 + haze * 0.14;
                float mieForward = hgPhase(sunDotRaw, mieG) * (0.14 + haze * 0.42);
                float halo = pow(max(sunDot, 0.0001), 16.0) * (0.34 + sunsetF * 0.56 + haze * 0.28);
                float disc = renderCelestials ? (smoothstep(0.9983, 0.9995, sunDotRaw) * (2.40 + sunsetF * 1.10)) : 0.0;
                vec3 sunTint = mix(vec3(1.0, 0.96, 0.88), vec3(1.0, 0.54, 0.20), sunsetF);
                col += sunTint * (mieForward + halo + disc) * sunVis * (1.0 - stormFactor * 0.84);
            }

            // Nocturnal starry sky, Milky Way dust band, and shaded lunar disc
            if (renderCelestials) {
                float skyFadeHorizon = smoothstep(0.02, 0.30, dir.y) * (1.0 - stormFactor * 0.92);
                if (nightF > 0.01 && skyFadeHorizon > 0.01) {
                    float s1 = starLayer(dir, 130.0, 0.962, t) * 1.15;
                    float s2 = starLayer(dir + vec3(0.37, 0.19, 0.71), 220.0, 0.954, t * 1.2) * 0.65;
                    float starTintSeed = starHash3(floor(dir * 130.0));
                    vec3 starCol = mix(vec3(0.76, 0.86, 1.0), vec3(1.0, 0.90, 0.74), starTintSeed);
                    col += starCol * (s1 + s2) * nightF * skyFadeHorizon;

                    // Faint Milky Way galactic band
                    float bandDist = abs(dot(dir, normalize(vec3(0.46, 0.64, -0.61))));
                    float milkyBand = exp(-bandDist * bandDist * 14.0) * (1.0 - stormFactor * 0.9);
                    col += vec3(0.032, 0.048, 0.088) * milkyBand * nightF * skyFadeHorizon;
                }

                // Lunar disc + silver Mie corona
                float moonVis = 1.0 - smoothstep(-0.10, 0.08, sunDir.y);
                if (moonVis > 0.01) {
                    vec3 M = computeMoonDir(sunDir);
                    float mDot = dot(dir, M);
                    float moonCorona = (pow(max(mDot, 0.0001), 22.0) * 0.18 + pow(max(mDot, 0.0001), 140.0) * 0.32) * (1.0 - stormFactor * 0.85);
                    col += vec3(0.42, 0.56, 0.84) * moonCorona * moonVis;

                    float moonDisc = smoothstep(0.9987, 0.9993, mDot) * (1.0 - stormFactor * 0.92);
                    if (moonDisc > 0.005) {
                        vec3 mRight = normalize(cross(vec3(0.0, 1.0, 0.0), M));
                        vec3 mUp = cross(M, mRight);
                        vec2 mUv = vec2(dot(dir, mRight), dot(dir, mUp)) * 28.0;
                        float maria = fract(sin(dot(floor(mUv * 4.5), vec2(12.98, 78.23))) * 43758.54) * 0.14;
                        float phaseShade = clamp(0.68 + dot(normalize(vec3(mUv, 0.6)), normalize(vec3(0.45, 0.25, 0.85))) * 0.38, 0.28, 1.08);
                        vec3 moonAlb = vec3(0.84, 0.90, 0.98) * (0.90 - maria) * phaseShade;
                        col = mix(col, moonAlb * 1.45, moonDisc * moonVis);
                    }
                }
            }

            // Soft horizon atmospheric haze veil (controlled by uAtmosphereHaze)
            float horizHaze = exp(-up * mix(8.5, 4.4, haze));
            col = mix(col, horizon * (1.02 + haze * 0.10), horizHaze * mix(0.22, 0.62, haze));
            return col;
        }

        // Backwards-compatible helper preserved for SSFR and default sky sampling
        vec3 computeSkyColor(vec3 dir, vec3 sunDir, float stormFactor) {
            return computeAtmosphereSky(dir, sunDir, stormFactor, 0.42, 0.0, true);
        }

        // Unified wind-advected cloud shadow transmittance across ocean, beach, palms & boats
        float sampleCloudShadow(
            vec3 worldPos,
            vec3 sunDir,
            int cloudType,
            float cover,
            float cloudAlt,
            vec2 windDir,
            float windSpeed,
            float t,
            float stormFactor,
            int shadowsEnabled,
            sampler3D cloudVolTex
        ) {
            if (shadowsEnabled == 0 || cloudType == 5) return 1.0;

            vec3 L = getCelestialLightDir(sunDir);
            if (L.y < 0.04) return 1.0;

            float effCover = clamp(mix(cover, 0.88, stormFactor * 0.65), 0.0, 0.98);
            if (cloudType == 2) effCover = max(effCover, 0.68);
            if (effCover < 0.05) return 1.0;

            float cloudBaseY = mix(680.0, 1550.0, cloudAlt);
            if (cloudType == 3) cloudBaseY += 950.0;

            vec2 projXZ = worldPos.xz + L.xz * ((cloudBaseY - worldPos.y) / max(L.y, 0.16));
            vec2 advect = windDir * (t * (0.008 + windSpeed * 0.0018));
            vec2 uvXZ = projXZ / CLOUD_WORLD_SCALE + advect;

            float n = textureLod(cloudVolTex, vec3(uvXZ, 0.25 + cloudAlt * 0.35), 0.0).r;
            float thresh = 0.72 - effCover * 0.44;
            if (cloudType == 3) thresh += 0.10; // Cirrus casts lighter dappled shadow
            if (cloudType == 4) thresh -= 0.08; // Stratus casts broad soft shadow

            float rawOcc = smoothstep(thresh - 0.04, thresh + 0.26, n);
            float strength = (cloudType == 3) ? 0.26 : ((cloudType == 4) ? 0.56 : 0.74);
            // Soften harsh shadow contrast near horizon & at night
            strength *= smoothstep(-0.04, 0.16, L.y) * (0.45 + 0.55 * getDayFactor(sunDir));
            return clamp(1.0 - rawOcc * strength, 0.24, 1.0);
        }
    """

    // =========================================================================
    // SHARED GLSL: 3D RAYMARCHED VOLUMETRIC CLOUDS (ALL 5 ACTIVE TYPES + AUTO)
    // =========================================================================

    const val GLSL_VOLUMETRIC_CLOUDS_COMMON = """
        float ignNoise(vec2 fragCoord) {
            return fract(52.9829189 * fract(dot(fragCoord, vec2(0.06711056, 0.00583715))));
        }

        // Solves distance to spherical shell radius r from origin (0, earthR + camH, 0)
        float intersectCloudSphere(float camH, float rdY, float radius) {
            float earthR = 55000.0;
            float roY = earthR + camH;
            float b = roY * rdY;
            float c = roY * roY - radius * radius;
            float disc = max(b * b - c, 0.0);
            return max(-b + sqrt(disc), 0.0);
        }

        float evalCloudDensity(
            vec3 samplePos,
            vec2 camXZ,
            int cloudType,
            float cover,
            float cloudAlt,
            float stormFactor,
            vec2 windDir,
            float windSpeed,
            float t,
            sampler3D cloudVolTex
        ) {
            float earthR = 55000.0;
            float cloudBottom = earthR + mix(680.0, 1550.0, cloudAlt);
            float thickness = 880.0;
            if (cloudType == 2 || (cloudType == 0 && stormFactor > 0.42)) {
                thickness = mix(1150.0, 1950.0, max(stormFactor, (cloudType == 2) ? 0.85 : 0.0));
            } else if (cloudType == 3) {
                cloudBottom += 950.0;
                thickness = 320.0;
            } else if (cloudType == 4) {
                thickness = 460.0;
            }

            float r = length(samplePos);
            float hFrac = (r - cloudBottom) / max(thickness, 1.0);
            if (hFrac <= 0.0 || hFrac >= 1.0) return 0.0;

            // Resolve active type mix (0=AUTO blends Cumulus/Cirrus -> Storm Anvil)
            float anvilMix = (cloudType == 2) ? 1.0 : ((cloudType == 0) ? smoothstep(0.32, 0.75, stormFactor) : 0.0);
            float cirrusMix = (cloudType == 3) ? 1.0 : ((cloudType == 0) ? (1.0 - stormFactor) * 0.25 * smoothstep(0.60, 0.92, hFrac) : 0.0);
            float stratusMix = (cloudType == 4) ? 1.0 : 0.0;

            // Vertical density profile per cloud morphology
            float cumulusProf = smoothstep(0.0, 0.18, hFrac) * (1.0 - smoothstep(0.55, 1.0, hFrac));
            float anvilFlare = 1.0 + smoothstep(0.64, 0.92, hFrac) * 0.65;
            float anvilProf = smoothstep(0.0, 0.14, hFrac) * (1.0 - smoothstep(0.76, 1.0, hFrac));
            float stratusProf = smoothstep(0.0, 0.24, hFrac) * (1.0 - smoothstep(0.65, 1.0, hFrac));
            float prof = mix(cumulusProf, anvilProf, anvilMix);
            prof = mix(prof, stratusProf, stratusMix);

            vec2 advect = windDir * (t * (0.008 + windSpeed * 0.0018));
            vec2 uvwXZ = (camXZ + samplePos.xz) / CLOUD_WORLD_SCALE + advect;
            vec3 uvw = vec3(uvwXZ, hFrac * 0.72 + cloudAlt * 0.22);

            if (cirrusMix > 0.5) {
                vec2 windPerp = vec2(-windDir.y, windDir.x);
                vec2 shearUv = vec2(dot(uvwXZ, windDir) * 0.65, dot(uvwXZ, windPerp) * 2.10) + vec2(t * 0.004, 0.0);
                vec4 cSample = textureLod(cloudVolTex, vec3(shearUv * 1.45, 0.42 + hFrac * 0.2), 0.0);
                float wisps = cSample.a * 0.62 + cSample.b * 0.38;
                float cThresh = clamp(0.74 - cover * 0.38, 0.28, 0.85);
                return smoothstep(cThresh - 0.02, cThresh + 0.28, wisps) * smoothstep(0.0, 0.35, hFrac) * (1.0 - smoothstep(0.65, 1.0, hFrac)) * 0.52;
            }

            vec4 tex = textureLod(cloudVolTex, uvw, 0.0);
            float baseShape = tex.r;
            float effCover = clamp(mix(cover, 0.88, stormFactor * 0.65), 0.0, 0.98);
            if (cloudType == 2) effCover = max(effCover, 0.64);
            if (cloudType == 4) effCover = max(effCover, 0.56);

            // Anvil expands radially near the tropopause canopy
            float coverBoost = effCover * mix(1.0, anvilFlare, anvilMix * 0.65);
            float shaped = clamp(baseShape * prof * (0.85 + 0.45 * anvilMix) + stratusMix * 0.18 * prof, 0.0, 1.0);
            float thresh = clamp(0.68 - coverBoost * 0.46, 0.14, 0.82);

            float d = smoothstep(thresh - 0.03, thresh + 0.34, shaped);
            if (d <= 0.001) return 0.0;

            // Carve realistic cauliflower edges using medium/high Worley detail
            vec4 detTex = textureLod(cloudVolTex, uvw * 2.35 + vec3(advect * 0.4, hFrac * 0.3), 0.0);
            float erosion = (1.0 - detTex.g) * 0.65 + (1.0 - detTex.b) * 0.35;
            float edgeWeight = mix(0.28, 0.12, stratusMix) * (1.0 - d * 0.55);
            return clamp(d - erosion * edgeWeight, 0.0, 1.0) * (1.0 - stratusMix * 0.28);
        }

        // Smooth jitter-free 2-layer 3D volume cloud projection for planar water reflections (zero stippling)
        vec4 evalSmoothReflectionClouds(
            vec3 dir,
            vec2 camXZ,
            vec3 sunDir,
            int cloudType,
            float cover,
            float cloudAlt,
            float haze,
            float stormFactor,
            vec2 windDir,
            float windSpeed,
            float t,
            sampler3D cloudVolTex
        ) {
            float effCover = clamp(mix(cover, 0.88, stormFactor * 0.65), 0.0, 0.98);
            if (cloudType == 2) effCover = max(effCover, 0.64);
            if (cloudType == 4) effCover = max(effCover, 0.56);
            if (effCover <= 0.02 && cloudType != 2) return vec4(0.0, 0.0, 0.0, 1.0);

            float earthR = 55000.0;
            float cloudBottom = earthR + mix(680.0, 1550.0, cloudAlt);
            float thickness = 880.0;
            if (cloudType == 2 || (cloudType == 0 && stormFactor > 0.42)) {
                thickness = mix(1150.0, 1950.0, max(stormFactor, (cloudType == 2) ? 0.85 : 0.0));
            } else if (cloudType == 3) {
                cloudBottom += 950.0;
                thickness = 320.0;
            } else if (cloudType == 4) {
                thickness = 460.0;
            }

            float camH = 12.0;
            float tLow = min(intersectCloudSphere(camH, dir.y, cloudBottom), 14500.0);
            float tMid = min(intersectCloudSphere(camH, dir.y, cloudBottom + thickness * 0.55), 14500.0);

            vec3 ro = vec3(0.0, earthR + camH, 0.0);
            vec3 pLow = ro + dir * tLow;
            vec3 pMid = ro + dir * tMid;

            vec2 advect = windDir * (t * (0.008 + windSpeed * 0.0018));
            float anvilMix = (cloudType == 2) ? 1.0 : ((cloudType == 0) ? smoothstep(0.32, 0.75, stormFactor) : 0.0);
            float stratusMix = (cloudType == 4) ? 1.0 : 0.0;
            float cirrusMask = (cloudType == 3) ? 1.0 : 0.0;

            float dLow = 0.0;
            float dMid = 0.0;
            if (cirrusMask > 0.5) {
                vec2 windPerp = vec2(-windDir.y, windDir.x);
                vec2 uvLow = (camXZ + pLow.xz) / CLOUD_WORLD_SCALE + advect;
                vec2 uvMid = (camXZ + pMid.xz) / CLOUD_WORLD_SCALE + advect;
                vec2 shLow = vec2(dot(uvLow, windDir) * 0.65, dot(uvLow, windPerp) * 2.10) + vec2(t * 0.004, 0.0);
                vec2 shMid = vec2(dot(uvMid, windDir) * 0.65, dot(uvMid, windPerp) * 2.10) + vec2(t * 0.004, 0.0);
                vec4 cL = textureLod(cloudVolTex, vec3(shLow * 1.45, 0.42), 0.0);
                vec4 cM = textureLod(cloudVolTex, vec3(shMid * 1.45, 0.56), 0.0);
                float cThresh = clamp(0.74 - cover * 0.38, 0.28, 0.85);
                dLow = smoothstep(cThresh - 0.02, cThresh + 0.28, cL.a * 0.62 + cL.b * 0.38) * 0.48;
                dMid = smoothstep(cThresh - 0.02, cThresh + 0.28, cM.a * 0.62 + cM.b * 0.38) * 0.42;
            } else {
                vec2 uvLow = (camXZ + pLow.xz) / CLOUD_WORLD_SCALE + advect;
                vec2 uvMid = (camXZ + pMid.xz) / CLOUD_WORLD_SCALE + advect;
                float nLow = textureLod(cloudVolTex, vec3(uvLow, 0.22 + cloudAlt * 0.22), 0.0).r;
                float nMid = textureLod(cloudVolTex, vec3(uvMid, 0.55 + cloudAlt * 0.22), 0.0).r;
                float thresh = clamp(0.68 - effCover * 0.46, 0.14, 0.82);
                dLow = smoothstep(thresh - 0.03, thresh + 0.34, clamp(nLow * (0.86 + 0.32 * anvilMix) + stratusMix * 0.14, 0.0, 1.0));
                dMid = smoothstep(thresh - 0.03, thresh + 0.34, clamp(nMid * (0.82 + 0.36 * anvilMix) + stratusMix * 0.14, 0.0, 1.0));
            }

            float combinedDens = clamp(dLow * 0.58 + dMid * 0.64, 0.0, 1.0);
            if (combinedDens <= 0.004) return vec4(0.0, 0.0, 0.0, 1.0);

            vec3 activeL = getCelestialLightDir(sunDir);
            vec3 lightCol = getCelestialLightColor(sunDir, stormFactor);
            float nightF = getNightFactor(sunDir);
            float sunsetWarm = (1.0 - smoothstep(0.04, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - stormFactor * 0.75);

            float cosTheta = dot(dir, activeL);
            float phase = mix(hgPhase(cosTheta, 0.72), hgPhase(cosTheta, -0.24), 0.28);
            float silverBoost = 1.0 + clamp(phase * 1.45, 0.0, 2.2) * (1.0 - stormFactor * 0.55);

            vec3 litTint = mix(vec3(1.0, 0.99, 0.96), vec3(1.0, 0.68, 0.42), sunsetWarm * 0.85);
            litTint = mix(litTint, vec3(0.40, 0.50, 0.68), nightF);
            litTint = mix(litTint, vec3(0.46, 0.52, 0.58), stormFactor * 0.78);

            vec3 shadowTint = mix(vec3(0.38, 0.52, 0.74), vec3(0.28, 0.24, 0.36), sunsetWarm);
            shadowTint = mix(shadowTint, vec3(0.035, 0.055, 0.11), nightF);
            shadowTint = mix(shadowTint, vec3(0.14, 0.18, 0.25), stormFactor * 0.85);

            vec2 lightUv = (camXZ + pMid.xz + activeL.xz * 260.0) / CLOUD_WORLD_SCALE + advect;
            float nSun = textureLod(cloudVolTex, vec3(lightUv, 0.62 + cloudAlt * 0.22), 0.0).r;
            float lightTrans = exp(-nSun * (1.25 + stormFactor * 0.55));
            float lightEnergy = clamp(lightTrans * (0.62 + 0.52 * (1.0 - exp(-combinedDens * 2.6))) * silverBoost, 0.12, 1.65);

            vec3 colLow = mix(shadowTint, litTint * (0.85 + 0.35 * lightCol), lightEnergy * 0.82) * 0.84;
            vec3 colMid = mix(shadowTint, litTint * (0.85 + 0.35 * lightCol), lightEnergy) * 1.08;
            vec3 sampleCol = mix(colLow, colMid, clamp(dMid / max(dLow + dMid, 0.001), 0.0, 1.0));

            float horizFade = smoothstep(0.002, 0.15, dir.y) * exp(-tLow * 0.000055);
            float cloudAlpha = clamp((1.0 - exp(-combinedDens * mix(1.55, 2.35, stormFactor))) * horizFade, 0.0, 0.96);
            vec3 accumLight = sampleCol * cloudAlpha;

            if (sunDir.y > -0.04 && haze > 0.05) {
                float gapBeam = pow(max(dot(dir, normalize(sunDir)), 0.0001), 12.0) * (1.0 - cloudAlpha * 0.72);
                accumLight += vec3(1.0, 0.84, 0.58) * gapBeam * haze * 0.20 * smoothstep(-0.04, 0.20, sunDir.y) * horizFade;
            }

            return vec4(accumLight, 1.0 - cloudAlpha);
        }

        vec4 evalVolumetricClouds(
            vec3 dir,
            vec2 camXZ,
            vec3 sunDir,
            int cloudType,
            float cover,
            float cloudAlt,
            float haze,
            float stormFactor,
            vec2 windDir,
            float windSpeed,
            float t,
            int steps,
            vec2 fragCoord,
            sampler3D cloudVolTex
        ) {
            if (cloudType == 5 || dir.y <= 0.002) return vec4(0.0, 0.0, 0.0, 1.0);
            if (steps <= 0) {
                return evalSmoothReflectionClouds(
                    dir, camXZ, sunDir, cloudType, cover, cloudAlt,
                    haze, stormFactor, windDir, windSpeed, t, cloudVolTex
                );
            }
            float effCover = clamp(mix(cover, 0.88, stormFactor * 0.65), 0.0, 0.98);
            if (effCover <= 0.02 && cloudType != 2) return vec4(0.0, 0.0, 0.0, 1.0);

            float earthR = 55000.0;
            float cloudBottom = earthR + mix(680.0, 1550.0, cloudAlt);
            float thickness = 880.0;
            if (cloudType == 2 || (cloudType == 0 && stormFactor > 0.42)) {
                thickness = mix(1150.0, 1950.0, max(stormFactor, (cloudType == 2) ? 0.85 : 0.0));
            } else if (cloudType == 3) {
                cloudBottom += 950.0;
                thickness = 320.0;
            } else if (cloudType == 4) {
                thickness = 460.0;
            }

            float camH = 12.0;
            float tStart = intersectCloudSphere(camH, dir.y, cloudBottom);
            float tEnd = intersectCloudSphere(camH, dir.y, cloudBottom + thickness);
            tEnd = min(tEnd, tStart + 14500.0);
            float rayLen = max(tEnd - tStart, 0.0);
            if (rayLen <= 10.0) return vec4(0.0, 0.0, 0.0, 1.0);

            int clampedSteps = clamp(steps, 4, 16);
            float stepSize = rayLen / float(clampedSteps);
            float jitter = 0.25 + 0.50 * ignNoise(fragCoord);

            vec3 activeL = getCelestialLightDir(sunDir);
            vec3 lightCol = getCelestialLightColor(sunDir, stormFactor);
            float dayF = getDayFactor(sunDir);
            float nightF = getNightFactor(sunDir);
            float sunsetWarm = (1.0 - smoothstep(0.04, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - stormFactor * 0.75);

            // Dual-lobe Henyey-Greenstein phase for bright silver linings
            float cosTheta = dot(dir, activeL);
            float phase = mix(hgPhase(cosTheta, 0.72), hgPhase(cosTheta, -0.24), 0.28);
            float silverBoost = 1.0 + clamp(phase * 1.45, 0.0, 2.2) * (1.0 - stormFactor * 0.55);

            vec3 litTint = mix(vec3(1.0, 0.99, 0.96), vec3(1.0, 0.68, 0.42), sunsetWarm * 0.85);
            litTint = mix(litTint, vec3(0.40, 0.50, 0.68), nightF);
            litTint = mix(litTint, vec3(0.46, 0.52, 0.58), stormFactor * 0.78);

            vec3 shadowTint = mix(vec3(0.38, 0.52, 0.74), vec3(0.28, 0.24, 0.36), sunsetWarm);
            shadowTint = mix(shadowTint, vec3(0.035, 0.055, 0.11), nightF);
            shadowTint = mix(shadowTint, vec3(0.14, 0.18, 0.25), stormFactor * 0.85);

            // Subtle intra-cloud storm sheet lightning inside Anvil thunderheads
            float flashPulse = 0.0;
            if ((cloudType == 2 || stormFactor > 0.55)) {
                float cycle = fract(t * 0.23);
                float strike = exp(-pow((cycle - 0.14) * 36.0, 2.0)) + 0.65 * exp(-pow((cycle - 0.19) * 44.0, 2.0));
                flashPulse = strike * (0.45 + 0.55 * stormFactor);
            }

            vec3 ro = vec3(0.0, earthR + camH, 0.0);
            float transmittance = 1.0;
            vec3 accumLight = vec3(0.0);
            float sigmaExt = mix(0.0022, 0.0034, stormFactor);
            if (cloudType == 3) sigmaExt *= 0.45;

            for (int i = 0; i < 16; i++) {
                if (i >= clampedSteps) break;
                float dist = tStart + (float(i) + jitter) * stepSize;
                vec3 p = ro + dir * dist;
                float dens = evalCloudDensity(p, camXZ, cloudType, cover, cloudAlt, stormFactor, windDir, windSpeed, t, cloudVolTex);
                float distFade = 1.0 - smoothstep(tStart + 11000.0, tStart + 14500.0, dist);
                dens *= distFade;
                if (dens > 0.008) {
                    // 2-tap directional self-shadow march toward sun/moon
                    float dLight1 = evalCloudDensity(p + activeL * 190.0, camXZ, cloudType, cover, cloudAlt, stormFactor, windDir, windSpeed, t, cloudVolTex);
                    float dLight2 = evalCloudDensity(p + activeL * 480.0, camXZ, cloudType, cover, cloudAlt, stormFactor, windDir, windSpeed, t, cloudVolTex);
                    float lightOpt = (dLight1 * 0.65 + dLight2 * 0.35) * 2.1;
                    float lightTrans = exp(-lightOpt * (0.75 + stormFactor * 0.45));
                    // Powder effect brightens turbulent cloud crests
                    float powder = 1.0 - exp(-dens * 3.4);
                    float lightEnergy = clamp(lightTrans * (0.58 + 0.62 * powder) * silverBoost, 0.08, 1.85);

                    float hNorm = clamp((length(p) - cloudBottom) / max(thickness, 1.0), 0.0, 1.0);
                    vec3 sampleCol = mix(shadowTint, litTint * (0.85 + 0.35 * lightCol), lightEnergy);
                    sampleCol *= mix(0.76, 1.12, hNorm);

                    if (flashPulse > 0.02) {
                        float cellGlow = fract(sin(floor(t * 0.23) * 19.7 + dot(floor(p.xz * 0.0005), vec2(12.3, 45.1))) * 4375.5);
                        if (cellGlow > 0.55) {
                            sampleCol += vec3(0.68, 0.82, 1.0) * flashPulse * (1.0 - hNorm * 0.65) * 1.45;
                        }
                    }

                    float stepAlpha = 1.0 - exp(-dens * stepSize * sigmaExt);
                    accumLight += transmittance * sampleCol * stepAlpha;
                    transmittance *= (1.0 - stepAlpha);
                    if (transmittance < 0.03) {
                        transmittance = 0.0;
                        break;
                    }
                }
            }

            // Soft atmospheric aerial perspective blend into distant horizon sky
            float horizFade = smoothstep(0.002, 0.15, dir.y) * exp(-tStart * 0.000055);
            float cloudAlpha = (1.0 - transmittance) * horizFade;
            // Subtle crepuscular scattering inside cloud gaps near sun
            if (sunDir.y > -0.04 && haze > 0.05) {
                float gapBeam = pow(max(dot(dir, normalize(sunDir)), 0.0001), 12.0) * (1.0 - cloudAlpha * 0.72);
                accumLight += vec3(1.0, 0.84, 0.58) * gapBeam * haze * 0.24 * smoothstep(-0.04, 0.20, sunDir.y);
            }

            return vec4(accumLight * horizFade, 1.0 - cloudAlpha);
        }
    """
}

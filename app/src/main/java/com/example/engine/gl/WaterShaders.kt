package com.example.engine.gl

import com.example.engine.gl.CommonShadowShaders.GLSL_BATHY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_NOISE_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SHADOW_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SKY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_TONEMAP_COMMON

/**
 * Multi-cascade 2D FFT spectral ocean surface shaders (vertex displacement + fragment optics).
 */
internal object WaterShaders {

    val WATER_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec4 aClip;
        layout(location = 1) in float aMorph;

        uniform mat4 uViewProj;
        uniform mat4 uReflViewProj;
        uniform float uTime;
        uniform int uMode;
        uniform vec3 uTileLengths; // (L0, L1, L2) in meters
        uniform float uTileMacro;  // Cascade M macro deep-ocean swell tile length (meters)
        uniform vec2 uClipOrigin;
        uniform vec2 uFarFade;
        uniform sampler2D uDispTex0;      // RGBA: Dx, H, Dz, Fold (Cascade 0)
        uniform sampler2D uNormTex1;      // RGBA: Sx, Sz, Fold, H (Cascade 1)
        uniform sampler2D uMacroDispTex;  // RGBA: H, Sx, Sz, SlopeMag (Cascade M 4th swell band)
        uniform sampler2D uCoastalTex;    // RGBA: SDF, refrDirX, refrDirZ, shelter
        uniform sampler2D uSwashTex;      // RGBA: swashElev, swashFoam, wetSand, breakerBore
        uniform int uHasCoastalSwash;
        uniform sampler2D uGpuHeightTex;  // RGBA16F: R cascade0 height, G cascade1 height
        uniform int uUseGpuHeight;
        uniform sampler2D uWakeTex;
        uniform vec2 uWakeOrigin;
        uniform float uWakeWorldSize;
        uniform int uUseWorldFields;

        out vec3 vWorldPos;
        out vec2 vBaseXZ;
        out float vDepth;
        out float vWaveElev;
        out float vShoalAtten;
        out float vFarFade;
        out vec4 vReflClip;

        $GLSL_NOISE_COMMON
        $GLSL_BATHY_COMMON

        void main() {
            vec2 local = mix(aClip.xy, aClip.zw, clamp(aMorph, 0.0, 1.0));
            vec2 baseXZ = local + uClipOrigin;
            float seabed = sampleCoastalBathy(baseXZ, uMode).r;
            float stillDepth = max(0.0, -seabed);

            // Smooth coastal shoaling dampens open-sea swells cleanly toward the beach without folding clipmap quads
            float shoalAtten = (uMode == 1) ? (0.06 + 0.94 * smoothstep(0.0, 2.8, stillDepth)) : 1.0;
            float farFade = 1.0 - smoothstep(uFarFade.x, max(uFarFade.y, uFarFade.x + 1.0), length(local));
            float nearMidFade = 1.0 - smoothstep(12.0, 24.0, length(local));

            // Cascade 0 smooth rolling ocean swell displacement (wavelengths 48m..6m)
            vec2 uv0 = baseXZ / uTileLengths.x;
            vec4 d0 = textureLod(uDispTex0, uv0, 0.0);
            float dx0 = (d0.r * 2.0 - 1.0) * 3.2;
            float h0 = (d0.g * 2.0 - 1.0) * 3.2;
            float dz0 = (d0.b * 2.0 - 1.0) * 3.2;

            // Cascade M (4th macro deep-ocean swell band) eliminates high-altitude aerial tiling
            vec2 uvM = baseXZ / max(uTileMacro, 48.0);
            float hM = (textureLod(uMacroDispTex, uvM, 0.0).r * 2.0 - 1.0) * 2.4;

            vec2 uv1 = baseXZ / uTileLengths.y;
            float h1Raw = (textureLod(uNormTex1, uv1, 0.0).a * 2.0 - 1.0) * 1.4;
            float h1 = h1Raw * nearMidFade * shoalAtten * 0.42;
            if (uUseGpuHeight == 1) {
                h0 = textureLod(uGpuHeightTex, uv0, 0.0).r;
                h1 = textureLod(uGpuHeightTex, uv1, 0.0).g * nearMidFade * shoalAtten * 0.42;
            }

            // Subtract soft-clamped Tessendorf horizontal chop so wave crests pinch smoothly without self-folding
            float swellScale = shoalAtten * farFade;
            float horizScale = (uMode == 1) ? (swellScale * smoothstep(0.0, 2.0, stillDepth)) : swellScale;
            vec2 rawChop = vec2(dx0, dz0) * horizScale;
            float chopLen = length(rawChop);
            float maxSafeChop = 1.15;
            vec2 safeChop = (chopLen > 0.0001) ? rawChop * (maxSafeChop / (maxSafeChop + chopLen)) : vec2(0.0);
            vec3 pos;
            pos.x = baseXZ.x - safeChop.x;
            pos.z = baseXZ.y - safeChop.y;
            pos.y = (h0 + hM * 0.36) * swellScale + h1;

            // Hybrid SDF-Refracted Peeling Shore Breakers & Thin Foreshore Swash Sheet
            if (uMode == 1 && uHasCoastalSwash == 1) {
                vec2 coastalUv = vec2((baseXZ.x + 96.0) / 192.0, (baseXZ.y + 80.0) / 136.0);
                if (coastalUv.x > 0.0 && coastalUv.x < 1.0 && coastalUv.y > 0.0 && coastalUv.y < 1.0) {
                    float coastalEdge = smoothstep(0.0, 0.28, coastalUv.x) * (1.0 - smoothstep(0.72, 1.0, coastalUv.x))
                                      * smoothstep(0.0, 0.28, coastalUv.y) * (1.0 - smoothstep(0.72, 1.0, coastalUv.y));
                    vec4 sw = textureLod(uSwashTex, coastalUv, 0.0);
                    float boreLift = sw.a * 0.26 * farFade * coastalEdge;
                    float swashLift = sw.r * 0.34 * farFade * coastalEdge * (1.0 - smoothstep(0.6, 3.2, stillDepth));
                    pos.y += boreLift + swashLift;
                }
            }

            // Physical 3D hull-slicing wake displacement (bow pressure mound, hull displacement trough & spreading Kelvin waves!)
            if (uUseWorldFields == 1) {
                vec2 wakeUv = (pos.xz - uWakeOrigin) / max(uWakeWorldSize, 1.0);
                float edgeX = smoothstep(0.0, 0.22, wakeUv.x) * (1.0 - smoothstep(0.78, 1.0, wakeUv.x));
                float edgeY = smoothstep(0.0, 0.22, wakeUv.y) * (1.0 - smoothstep(0.78, 1.0, wakeUv.y));
                if (edgeX * edgeY > 0.001) {
                    float wakeH = (textureLod(uWakeTex, clamp(wakeUv, 0.002, 0.998), 0.0).r - 0.5) * 2.0;
                    pos.y += wakeH * edgeX * edgeY * shoalAtten * farFade;
                }
            }

            float dynamicDepth = pos.y - seabed;

            vWorldPos = pos;
            vBaseXZ = baseXZ;
            vDepth = dynamicDepth;
            vWaveElev = pos.y;
            vShoalAtten = shoalAtten;
            vFarFade = farFade;
            vReflClip = uReflViewProj * vec4(pos.x, 0.0, pos.z, 1.0);

            gl_Position = uViewProj * vec4(pos, 1.0);
        }
    """

    val WATER_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DShadow;
        precision highp sampler3D;
        in vec3 vWorldPos;
        in vec2 vBaseXZ;
        in float vDepth;
        in float vWaveElev;
        in float vShoalAtten;
        in float vFarFade;
        in vec4 vReflClip;

        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uTime;
        uniform int uMode;
        uniform vec3 uTileLengths; // (L0=48.0, L1=13.7, L2=3.1)
        uniform float uStormFactor;
        uniform float uCloudCoverage;
        uniform float uFresnelStrength;
        uniform float uFoamThreshold;
        uniform float uSubsurfaceIntensity;
        uniform float uCausticIntensity;
        uniform float uWaterClarity;
        uniform float uSurfaceDetail;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;
        uniform float uWaveHeight;
        uniform float uRainIntensity;
        uniform vec4 uRipples[24];
        uniform int uHasActiveRipples;
        uniform vec4 uWakePoints[56];
        uniform vec4 uWakeDirs[56];
        uniform vec4 uWakeBounds; // minX, minZ, maxX, maxZ
        uniform sampler2D uFoamTex;
        uniform sampler2D uWakeTex;
        uniform vec2 uFoamOrigin;
        uniform vec2 uWakeOrigin;
        uniform float uFoamWorldSize;
        uniform float uWakeWorldSize;
        uniform float uWakeInvRes;
        uniform int uUseWorldFields;
        uniform int uColorMode;
        uniform vec3 uJerlovAbsorb;
        uniform int uSsrSteps;
        uniform mat4 uViewProj;

        uniform sampler2D uNormTex0;      // 64x64 mipmapped Cascade 0 slopes + temporal persistent foam
        uniform sampler2D uNormTex1;      // 64x64 mipmapped Cascade 1 mid-chop slopes + temporal foam
        uniform sampler2D uMicroTexA;     // 256x256 mipmapped 65,536-freq capillary normal + ridge A
        uniform sampler2D uMicroTexB;     // 256x256 mipmapped 65,536-freq capillary normal + ridge B
        uniform sampler2D uMacroDispTex;  // 64x64 4th macro swell band (H, Sx, Sz, slopeMag)
        uniform float uTileMacro;
        uniform sampler2D uCoastalTex;    // 256x256 baked coastal SDF, refracted surf dir, bay shelter
        uniform sampler2D uSwashTex;      // 128x128 dynamic swash sheet, swash foam, wet sand, breaker bore
        uniform int uHasCoastalSwash;

        // Water Pro v4.5 Screen-Space Refraction, 24-Bit Depth & Real-Time Planar Reflections
        uniform sampler2D uSceneColorTex;
        uniform sampler2D uSceneDepthTex;
        uniform int uHasSceneRefraction;
        uniform sampler2D uReflTex;
        uniform int uHasPlanarRefl;
        uniform vec2 uInvViewport;
        uniform vec2 uNearFar;
        uniform sampler3D uCloudVolTex;
        uniform int uCloudType;
        uniform float uCloudAltitude;
        uniform float uAtmosphereHaze;
        uniform int uCloudShadowsEnabled;

        $GLSL_TONEMAP_COMMON
        $GLSL_SHADOW_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_BATHY_COMMON
        $GLSL_SKY_COMMON

        float linearizeDepth(float d, float nearP, float farP) {
            return (nearP * farP) / max(farP - d * (farP - nearP), 0.0001);
        }

        // Synced atmospheric sky + 3D noise cloud reflection fallback for WATER_FRAG & Snell's window
        vec3 computeSkyWithClouds(vec3 worldOrigin, vec3 dir, vec3 sunDir, float stormFactor, float cover, float t, bool includeCelestials) {
            vec3 sky = computeAtmosphereSky(dir, sunDir, stormFactor, uAtmosphereHaze, t, includeCelestials);
            if (uCloudType == 5 || dir.y <= 0.02) return sky;

            float effCover = clamp(mix(cover, 0.88, stormFactor * 0.65), 0.0, 0.98);
            if (uCloudType == 2) effCover = max(effCover, 0.64);
            if (uCloudType == 4) effCover = max(effCover, 0.56);
            if (effCover <= 0.04) return sky;

            float cloudBaseY = mix(680.0, 1550.0, uCloudAltitude);
            if (uCloudType == 3) cloudBaseY += 950.0;
            vec2 hitXZ = worldOrigin.xz + dir.xz * ((cloudBaseY - worldOrigin.y) / max(dir.y, 0.06));
            vec2 windDir = (length(uWindDir) > 0.001) ? normalize(uWindDir) : vec2(0.0, 1.0);
            vec2 advect = windDir * (t * (0.008 + uWindSpeed * 0.0018));
            vec2 uv = hitXZ / CLOUD_WORLD_SCALE + advect;

            float n;
            if (uCloudType == 3) {
                vec2 windPerp = vec2(-windDir.y, windDir.x);
                vec2 shearUv = vec2(dot(uv, windDir) * 0.65, dot(uv, windPerp) * 2.10);
                n = textureLod(uCloudVolTex, vec3(shearUv * 1.45, 0.45), 0.0).a;
            } else {
                n = textureLod(uCloudVolTex, vec3(uv, 0.25 + uCloudAltitude * 0.35), 0.0).r;
            }
            float thresh = clamp(0.70 - effCover * 0.44, 0.14, 0.82);
            if (uCloudType == 3) thresh += 0.08;
            float mask = smoothstep(thresh, thresh + 0.26, n) * smoothstep(0.02, 0.22, dir.y);

            float sunsetWarm = (1.0 - smoothstep(0.04, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - stormFactor * 0.75);
            float nightF = getNightFactor(sunDir);
            vec3 cloudLit = mix(vec3(0.98, 0.98, 0.97), vec3(0.98, 0.66, 0.40), sunsetWarm * 0.8);
            cloudLit = mix(cloudLit, vec3(0.24, 0.32, 0.46), nightF);
            cloudLit = mix(cloudLit, vec3(0.28, 0.33, 0.40), stormFactor * 0.82);
            float alphaWeight = (uCloudType == 3) ? 0.34 : 0.72;
            return mix(sky, cloudLit, mask * alphaWeight);
        }

        // Golden-angle rotated domain-warped organic bubble lace (zero square lattice artifacts)
        float computeCellularBubbleLace(vec2 xz, vec2 flow1, vec2 flow2, float fineFade) {
            mat2 rot37 = mat2(0.80, -0.60, 0.60, 0.80);
            mat2 rot71 = mat2(0.32, -0.95, 0.95, 0.32);
            vec2 pA = (rot37 * xz) * 1.65 - flow1 * 0.62;
            vec2 warp = vec2(valueNoise(pA * 1.3 + vec2(3.1, 7.4)), valueNoise(pA * 1.3 + vec2(9.2, 2.8))) - 0.5;
            vec2 pW = pA + warp * 1.35;
            float nA = valueNoise(pW * 2.8);
            float nB = valueNoise((rot71 * (xz + warp * 0.85)) * 6.4 + flow2 * 0.95 + vec2(4.7, 2.3));
            float filA = pow(max(1.0 - smoothstep(0.0, 0.42, abs(nA - 0.5)), 0.0001), 1.5);
            float filB = pow(max(1.0 - smoothstep(0.0, 0.44, abs(nB - 0.5)), 0.0001), 1.45);
            float puffs = valueNoise(pW * 0.95) * 0.55 + valueNoise(pW * 11.5 - flow1 * 1.1) * 0.45 * fineFade + 0.20 * (1.0 - fineFade);
            return clamp(puffs * 0.34 + filA * 0.40 + filB * 0.26, 0.0, 1.0);
        }

        // Physically-based GGX (Trowbridge-Reitz) micro-facet specular distribution
        float distributionGGX(float NdotH, float alpha) {
            float a2 = alpha * alpha;
            float denom = NdotH * NdotH * (a2 - 1.0) + 1.0;
            return a2 / max(3.14159265 * denom * denom, 0.00008);
        }

        // Fast 2D hash for procedural multi-layer capillary raindrop ripples
        vec3 rainHash32(vec2 p) {
            vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
            p3 += dot(p3, p3.yxz + 33.33);
            return fract((p3.xxy + p3.yzz) * p3.zyx);
        }

        // Single hashed-grid octave of tiny, short-lived, foam-free capillary raindrop rings
        vec2 evalRainOctave(vec2 xz, float cellSize, float t, float speedScale) {
            vec2 gv = xz / cellSize;
            vec2 id = floor(gv);
            vec2 f = fract(gv);
            vec3 h = rainHash32(id);
            float cycleLen = 0.52 + h.z * 0.34;
            float phase = fract(t * speedScale / cycleLen + h.z);
            // Randomize drop center per cycle so consecutive drops never strike the exact same spot
            float cycleId = floor(t * speedScale / cycleLen + h.z);
            vec3 h2 = rainHash32(id + vec2(cycleId * 17.3, cycleId * 31.7));
            vec2 dropCenter = vec2(0.18, 0.18) + h2.xy * 0.64;
            vec2 diff = (f - dropCenter) * cellSize;
            float dist = length(diff);
            float maxRad = cellSize * 0.40;
            if (dist > maxRad || dist < 0.003) return vec2(0.0);

            float waveFront = phase * maxRad;
            float d = dist - waveFront;
            float env = exp(-d * d * 58.0) * pow(1.0 - phase, 1.65) * smoothstep(0.0, 0.07, phase);
            float slopeMag = env * sin(d * 38.0) * 0.24;
            return (diff / dist) * slopeMag;
        }

        vec2 computeCapillaryRainSlope(vec2 xz, float t, float intensity, float distFade) {
            if (intensity <= 0.01 || distFade <= 0.01) return vec2(0.0);
            float spd = 0.85 + intensity * 0.45;
            vec2 s = evalRainOctave(xz, 1.45, t, spd);
            s += evalRainOctave(xz + vec2(3.7, 5.1), 2.05, t + 0.31, spd * 0.92) * 0.85;
            if (intensity > 0.35) {
                s += evalRainOctave(xz - vec2(6.3, 2.9), 1.08, t + 0.67, spd * 1.12) * 0.72 * smoothstep(0.35, 0.85, intensity);
            }
            return s * clamp(intensity, 0.0, 1.0) * distFade;
        }

        void main() {
            // Pixel-exact coastal shoreline depth from precomputed LUT eliminates coarse 2.2m clipmap sawtooth edges
            float pixelDepth = vDepth;
            vec3 bathyInfo = vec3(-14.5, 0.0, 0.0);
            float pixelSeabed = -14.5;
            if (uMode == 1) {
                bathyInfo = sampleCoastalBathy(vWorldPos.xz, uMode);
                pixelSeabed = bathyInfo.r;
                pixelDepth = vWaveElev - pixelSeabed;
                if (pixelDepth < -0.04) discard;
            }

            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            float dayF = getDayFactor(sunDir);
            float cloudVis = sampleCloudShadow(
                vWorldPos, sunDir, uCloudType, uCloudCoverage, uCloudAltitude,
                uWindDir, uWindSpeed, uTime, uStormFactor, uCloudShadowsEnabled, uCloudVolTex
            );
            vec3 V = normalize(uCamPos - vWorldPos);
            float camDist = length(vWorldPos - uCamPos);
            float midFade = 1.0 - smoothstep(34.0, 136.0, camDist);
            float microFade = 1.0 - smoothstep(18.0, 92.0, camDist);
            float fineFade = 1.0 - smoothstep(10.0, 52.0, camDist);

            // 1. MULTI-CASCADE (4-BAND) JONSWAP 2D FFT NORMALS & HORIZON ANTI-TILING (Mipmapped!)
            float farSlopeFloor = mix(0.32, 1.0, vFarFade);
            vec4 n0 = texture(uNormTex0, vBaseXZ / uTileLengths.x);
            vec2 slope0 = (n0.rg * 2.0 - 1.0) * 1.95 * vShoalAtten * farSlopeFloor;
            float fold0 = n0.b * vShoalAtten * vFarFade;

            // Cascade M (4th macro swell band) keeps long non-repeating swells crisp even from 160m Sky Fly altitude
            vec4 nM = texture(uMacroDispTex, vBaseXZ / max(uTileMacro, 48.0));
            vec2 slopeM = (nM.gb * 2.0 - 1.0) * 1.40 * 0.36 * vShoalAtten;
            slope0 += slopeM;

            // Golden-ratio 37-degree rotated distant swell octave breaks open-ocean periodicity near horizon
            float farTileMix = smoothstep(24.0, 88.0, camDist);
            if (farTileMix > 0.01) {
                mat2 rotFar = mat2(0.7986, -0.6018, 0.6018, 0.7986);
                vec2 farUv = (rotFar * vBaseXZ) / (uTileLengths.x * 1.618);
                vec4 n0Far = texture(uNormTex0, farUv);
                vec2 farSlopeRaw = (n0Far.rg * 2.0 - 1.0) * 1.85;
                vec2 farSlopeWorld = vec2(
                    farSlopeRaw.x * 0.7986 + farSlopeRaw.y * 0.6018,
                    -farSlopeRaw.x * 0.6018 + farSlopeRaw.y * 0.7986
                ) * vShoalAtten * farSlopeFloor;
                slope0 = mix(slope0, (slope0 * 0.56 + farSlopeWorld * 0.60), farTileMix * 0.72);
                fold0 = mix(fold0, max(fold0, n0Far.b * vShoalAtten * vFarFade * 0.85), farTileMix * 0.55);
            }

            // Storm-bounded Cascade 1 mid-chop slopes keep swells glossy & liquid even at 25 m/s
            vec4 n1 = texture(uNormTex1, vWorldPos.xz / uTileLengths.y);
            float chopDamp = 1.0 / (1.0 + uStormFactor * 0.28);
            vec2 slope1 = (n1.rg * 2.0 - 1.0) * (1.92 * chopDamp) * (0.28 + 0.72 * vShoalAtten) * midFade;
            float fold1 = n1.b * vShoalAtten * midFade;

            // Cascade 2: Live Surface-Detail-scaled glossy capillary ripples (capped in storms)
            float detailScale = 0.14 + uSurfaceDetail * 0.92;
            float windCap = 0.56 + clamp(uWindSpeed / 22.0, 0.0, 0.54);
            vec2 windDriftA = uWindDir * (uTime * (0.13 + uWindSpeed * 0.011));
            vec2 perpWind = vec2(-uWindDir.y, uWindDir.x);
            vec2 windDriftB = (uWindDir * 0.74 + perpWind * 0.67) * (uTime * (0.18 + uWindSpeed * 0.014));

            vec2 microUvA = vWorldPos.xz / uTileLengths.z - windDriftA;
            mat2 rotMicro = mat2(0.82, -0.57, 0.57, 0.82);
            vec2 microUvB = (rotMicro * vWorldPos.xz) / (uTileLengths.z * 0.29) - windDriftB;

            // Layer C: same capillary map, ~3x the wavelength of A and ~1/3 the world drift.
            // A broad slow ripple stops the two fine scrolls from reading as one crawling sheet.
            mat2 rotBroad = mat2(0.31, -0.95, 0.95, 0.31);
            vec2 windDriftC = (uWindDir * 0.92 + perpWind * 0.28) * (uTime * (0.016 + uWindSpeed * 0.0014));
            vec2 microUvC = (rotBroad * vWorldPos.xz) / (uTileLengths.z * 2.85) - windDriftC;

            vec4 mA = texture(uMicroTexA, microUvA);
            vec4 mB = texture(uMicroTexB, microUvB);
            vec4 mC = texture(uMicroTexA, microUvC);
            vec2 slopeMicroA = (mA.rg * 2.0 - 1.0) * 1.65;
            vec2 slopeMicroB = (mB.rg * 2.0 - 1.0) * 1.65;
            vec2 slopeMicroC = (mC.rg * 2.0 - 1.0) * 1.65;
            vec2 slopeMicroBWorld = vec2(
                slopeMicroB.x * 0.82 + slopeMicroB.y * 0.57,
                -slopeMicroB.x * 0.57 + slopeMicroB.y * 0.82
            );
            vec2 slopeMicroCWorld = vec2(
                slopeMicroC.x * 0.31 + slopeMicroC.y * 0.95,
                -slopeMicroC.x * 0.95 + slopeMicroC.y * 0.31
            );
            float broadFade = 1.0 - smoothstep(48.0, 160.0, camDist);
            vec2 microSlope = (
                slopeMicroA * 0.34 * microFade +
                slopeMicroBWorld * 0.19 * fineFade +
                slopeMicroCWorld * 0.15 * broadFade
            ) * windCap * detailScale;

            // 2. Hybrid Path-Aligned Symmetric Kelvin V-Wake + Subtle Dispersive Ripple Slopes
            vec2 wakeSlope = vec2(0.0);
            float propWashFoam = 0.0;
            float kelvinCrestFoam = 0.0;
            if (uUseWorldFields == 1) {
                vec2 wakeUv = (vWorldPos.xz - uWakeOrigin) / max(uWakeWorldSize, 1.0);
                float wakeEdge = smoothstep(0.0, 0.22, wakeUv.x) * (1.0 - smoothstep(0.78, 1.0, wakeUv.x))
                               * smoothstep(0.0, 0.22, wakeUv.y) * (1.0 - smoothstep(0.78, 1.0, wakeUv.y));
                if (wakeEdge > 0.001) {
                    float texel = max(uWakeInvRes, 1.0 / 256.0);
                    float hC  = (texture(uWakeTex, wakeUv).r - 0.5) * 2.0;
                    float hXp = (texture(uWakeTex, wakeUv + vec2(texel, 0.0)).r - 0.5) * 2.0;
                    float hXm = (texture(uWakeTex, wakeUv - vec2(texel, 0.0)).r - 0.5) * 2.0;
                    float hZp = (texture(uWakeTex, wakeUv + vec2(0.0, texel)).r - 0.5) * 2.0;
                    float hZm = (texture(uWakeTex, wakeUv - vec2(0.0, texel)).r - 0.5) * 2.0;
                    float metersPerTexel = max(uWakeWorldSize * texel, 0.05);
                    // Physical 3D dispersive wake wave normals + surging bow/Kelvin crest foam
                    vec2 wGrad = vec2(hXp - hXm, hZp - hZm) / (2.0 * metersPerTexel);
                    wakeSlope += wGrad * (1.45 * wakeEdge);
                    float gradMag = length(wGrad);
                    propWashFoam = max(propWashFoam, (max(hC, 0.0) * 0.24 + smoothstep(0.16, 0.62, gradMag) * max(hC, 0.0) * 0.44) * wakeEdge);
                }
            }
            float seaDisperse = clamp(max(uWindSpeed - 2.2, 0.0) * 0.048 + uWaveHeight * 0.46 + uStormFactor * 0.36, 0.0, 1.55);
            float wakeAgeSum = 0.0;
            float wakeAgeWeight = 0.0;
            vec2 waveShear = (slope0 + slope1 * 0.55) * (0.48 + uWaveHeight * 0.35) + uWindDir * (vWaveElev * 0.42);
            if (camDist < 220.0 &&
                vWorldPos.x >= uWakeBounds.x && vWorldPos.x <= uWakeBounds.z &&
                vWorldPos.z >= uWakeBounds.y && vWorldPos.z <= uWakeBounds.w) {
                float baseMaxWakeAge = mix(6.8, 3.6, clamp(seaDisperse * 0.65, 0.0, 1.0));
                float wakeTurb = sin(vWorldPos.x * 2.9 + vWorldPos.z * 2.3 - uTime * 3.4) * 0.5
                    + cos(vWorldPos.x * 5.7 - vWorldPos.z * 4.1 + uTime * 2.1) * 0.5;
                float swirlTurb = sin(vWorldPos.x * 1.4 - vWorldPos.z * 1.7 + uTime * 1.8) * 0.55
                    + cos(vWorldPos.x * 3.8 + vWorldPos.z * 3.2 - uTime * 2.7) * 0.45;
                for (int i = 0; i < 56; i++) {
                    vec4 wp = uWakePoints[i];
                    float wScale = max(uWakeDirs[i].z, 0.50);
                    float persistScale = max(uWakeDirs[i].w, 0.65);
                    float maxWakeAge = baseMaxWakeAge * persistScale;
                    float age = uTime - wp.z;
                    if (age <= 0.002 || age > maxWakeAge || wp.w <= 0.05) continue;

                    vec2 delta = vWorldPos.xz - wp.xy;
                    float maxNodeRad = 9.0 * max(1.0, wScale * 0.95);
                    if (dot(delta, delta) > maxNodeRad * maxNodeRad) continue;

                    vec2 fwd = uWakeDirs[i].xy;
                    vec2 right = vec2(-fwd.y, fwd.x);
                    // Passing swells and wind shear bend & stretch older wake foam while calm water stays crisp
                    vec2 shearedDelta = delta - waveShear * (age * seaDisperse * 0.34);
                    float along = dot(shearedDelta, fwd);
                    float across = dot(shearedDelta, right);

                    float alongWidth = (0.52 * wScale * wScale + 0.72) + age * seaDisperse * 0.52;
                    float alongEnv = exp(-(along * along) / alongWidth);
                    if (alongEnv < 0.01) continue;

                    float rootW = sqrt(wScale);
                    float hullMassMix = smoothstep(0.55, 4.2, wScale);
                    float decayRate = (0.28 + seaDisperse * 0.24) / persistScale;
                    float speedBoost = clamp(wp.w, 0.25, 2.85);
                    float lifeFade = smoothstep(0.002, 0.024, age) * exp(-age * decayRate) * speedBoost;
                    float dilute = 1.0 / (1.0 + age * (0.18 + seaDisperse * 0.22));

                    // Organic swirling turbulence breaks stiff straight edges into frothy swirling ribbons
                    float turbShift = (wakeTurb * 0.65 + swirlTurb * 0.35) * (0.055 + age * (0.13 + seaDisperse * 0.15)) * rootW;
                    float acrossTurb = across + turbShift;

                    // Frothy swirling stern prop wash scaled proportionally by vessel beam, weight, and speed
                    float propWidth = (0.19 * wScale) + age * (0.095 * rootW + seaDisperse * 0.24);
                    propWidth *= (1.0 + wakeTurb * 0.20 + swirlTurb * 0.10);
                    float twinSplit = (0.085 * wScale) * exp(-age * 2.2);
                    float propDist = max(abs(acrossTurb) - twinSplit, 0.0);
                    float propMask = exp(-(propDist * propDist) / (propWidth * propWidth)) * alongEnv * lifeFade;
                    float propContrib = propMask * mix(0.68, 0.92, hullMassMix) * dilute;
                    propWashFoam = max(propWashFoam, propContrib);

                    // Guaranteed two-sided symmetric port & starboard Kelvin diverging V-arms scaled to vessel beam
                    float armOffset = (0.46 * wScale) + age * (0.78 * (0.65 + 0.35 * rootW)) * (0.65 + 0.35 * min(speedBoost, 1.8));
                    float armWidth = (0.21 * rootW) + age * (0.10 * rootW + seaDisperse * 0.28);
                    float sideDist = abs(acrossTurb) - armOffset;
                    float armEnv = exp(-(sideDist * sideDist) / (armWidth * armWidth)) * alongEnv * lifeFade;

                    float wavePhase = sideDist * (6.8 / rootW);
                    float slopeMag = armEnv * (-sin(wavePhase) * 0.36 - (sideDist / max(armWidth * armWidth, 0.05)) * cos(wavePhase) * 0.06);
                    float sideSign = (across >= 0.0) ? 1.0 : -1.0;
                    wakeSlope += right * (sideSign * slopeMag);
                    float armContrib = armEnv * (1.0 - smoothstep(0.18, max(maxWakeAge, 0.20), age)) * mix(0.56, 0.90, hullMassMix) * dilute;
                    kelvinCrestFoam = max(kelvinCrestFoam, armContrib);

                    float contrib = max(propContrib, armContrib);
                    if (contrib > 0.02) {
                        wakeAgeSum += age * contrib;
                        wakeAgeWeight += contrib;
                    }
                }
            }

            // 3. Macro interactive touch & prop splashdown ripples + high-frequency procedural capillary rain rings
            vec2 rippleSlope = vec2(0.0);
            float touchFoam = 0.0;
            if (uHasActiveRipples == 1 && camDist < 52.0) {
                for (int i = 0; i < 24; i++) {
                    vec4 r = uRipples[i];
                    float age = uTime - r.z;
                    if (age <= 0.0 || age > 2.8 || r.w <= 0.001) continue;
                    vec2 diff = vWorldPos.xz - r.xy;
                    float dist = length(diff) + 0.001;
                    float waveFront = age * 2.15;
                    float d = dist - waveFront;
                    if (abs(d) > 1.35) continue;
                    float env = exp(-d * d * 2.65) * exp(-age * 1.35) * r.w;
                    float arg = d * 8.2;
                    float slope = env * (cos(arg) * 2.1 - sin(arg) * 1.2 * d) / dist;
                    rippleSlope += diff * slope;
                    touchFoam = max(touchFoam, env * 0.44 * (1.0 - smoothstep(0.0, 0.95, age)));
                }
            }

            float rainDistFade = (1.0 - smoothstep(14.0, 48.0, camDist)) * smoothstep(0.02, 0.22, max(pixelDepth, 0.0));
            vec2 rainSlope = computeCapillaryRainSlope(vWorldPos.xz, uTime, uRainIntensity, rainDistFade);

            // Sample hybrid baked coastal SDF & dynamic swash/breaker bore if in coastal domain
            vec4 coastalData = vec4(1.0, 0.5, 0.0, 1.0);
            vec4 swashData = vec4(0.0);
            vec2 breakerSlope = vec2(0.0);
            if (uMode == 1 && uHasCoastalSwash == 1) {
                vec2 coastalUv = vec2((vWorldPos.x + 96.0) / 192.0, (vWorldPos.z + 80.0) / 136.0);
                if (coastalUv.x > 0.0 && coastalUv.x < 1.0 && coastalUv.y > 0.0 && coastalUv.y < 1.0) {
                    float coastalEdge = smoothstep(0.0, 0.28, coastalUv.x) * (1.0 - smoothstep(0.72, 1.0, coastalUv.x))
                                      * smoothstep(0.0, 0.28, coastalUv.y) * (1.0 - smoothstep(0.72, 1.0, coastalUv.y));
                    coastalData = texture(uCoastalTex, coastalUv);
                    swashData = texture(uSwashTex, coastalUv) * coastalEdge;
                    vec2 surfDir = normalize(coastalData.gb * 2.0 - 1.0 + vec2(1e-4, 0.0));
                    // Peeling shoreward breaker front tilts surface toward the beach for luminous sunlit curls
                    breakerSlope = surfDir * (swashData.a * 0.58);
                }
            }

            // Reconstruct smooth liquid per-pixel FFT surface normal
            vec2 totalSlope = slope0 + slope1 + microSlope + wakeSlope + rippleSlope + rainSlope + breakerSlope;
            vec3 N = normalize(vec3(-totalSlope.x, 1.0, -totalSlope.y));

            // 4. UNDERWATER UNDERSIDE PATH (Snell's Window + Total Internal Reflection)
            bool cameraBelowSurface = (uCamPos.y < vWorldPos.y - 0.01) && (dot(N, V) < 0.0);
            if (cameraBelowSurface) {
                vec3 Ndown = -N;
                float cosI = clamp(dot(Ndown, V), 0.0, 1.0);
                float eta = 1.3333;
                float sinT2 = eta * eta * (1.0 - cosI * cosI);
                float snellMask = 1.0 - smoothstep(0.86, 1.02, sinT2);

                vec3 refrRay = refract(-V, Ndown, eta);
                if (length(refrRay) < 0.01) refrRay = vec3(0.0, 1.0, 0.0);
                vec3 refrSky = computeSkyWithClouds(vWorldPos, normalize(vec3(refrRay.x, max(refrRay.y, 0.04), refrRay.z)), sunDir, uStormFactor, uCloudCoverage, uTime, true);
                refrSky *= vec3(0.82, 0.96, 1.06);

                vec3 tirCol = mix(vec3(0.008, 0.14, 0.25), vec3(0.03, 0.38, 0.48), clamp(cosI * 1.3, 0.0, 1.0)) * mix(0.24, 1.0, dayF);
                float underCaust = causticPattern(vWorldPos.xz * 0.65 + Ndown.xz * 0.8, uTime);
                tirCol += vec3(0.10, 0.46, 0.50) * underCaust * 0.14 * mix(0.04, 1.0, dayF * dayF) * cloudVis;

                float ringBand = smoothstep(0.75, 0.94, sinT2) * (1.0 - smoothstep(0.94, 1.06, sinT2));
                vec3 colUnder = mix(tirCol, refrSky, snellMask) + vec3(0.35, 0.84, 0.98) * ringBand * 0.34 * mix(0.28, 1.0, dayF);

                float uFog = 1.0 - exp(-camDist * (0.065 / max(uWaterClarity, 0.25)));
                vec3 deepUnderFog = vec3(0.008, 0.16, 0.28) * mix(0.24, 1.0, dayF);
                colUnder = mix(colUnder, deepUnderFog, clamp(uFog, 0.0, 0.92));
                fragColor = vec4(acesToneMap(colUnder * 1.15), 0.97);
                return;
            }

            // 5. ABOVE-WATER PATH: Physically-Based Schlick Fresnel & Vivid Sky Reflection
            float NdotV = max(dot(N, V), 0.0);
            float F0 = 0.020;
            float fresnel = clamp((F0 + (1.0 - F0) * pow(max(1.0 - NdotV, 0.0001), 4.6)) * uFresnelStrength, 0.0, 0.94);

            vec3 R = reflect(-V, N);
            R.y = max(R.y, 0.004);
            vec3 reflectedSky = computeSkyWithClouds(vWorldPos, normalize(R), sunDir, uStormFactor, uCloudCoverage, uTime, false);

            // Real-Time Optimized Planar Water Reflections of Island Cliffs, Swaying Palms, Rocks & Patrol Cruiser
            vec3 finalReflection = reflectedSky;
            float planarCoverage = 0.0;
            if (uHasPlanarRefl == 1 && vReflClip.w > 0.02) {
                vec2 baseReflUv = (vReflClip.xy / vReflClip.w) * 0.5 + 0.5;
                vec2 reflPerturb = totalSlope * (0.040 / (1.0 + camDist * 0.024));
                vec2 reflUv = baseReflUv + reflPerturb;
                float edgeMask = smoothstep(0.0, 0.07, reflUv.x) * (1.0 - smoothstep(0.93, 1.0, reflUv.x))
                    * smoothstep(0.0, 0.07, reflUv.y) * (1.0 - smoothstep(0.93, 1.0, reflUv.y));
                float distFade = 1.0 - smoothstep(45.0, 105.0, camDist);
                float planarWeight = edgeMask * distFade * (1.0 - uStormFactor * 0.35);
                if (planarWeight > 0.01) {
                    vec3 planarDisp = texture(uReflTex, clamp(reflUv, vec2(0.002), vec2(0.998))).rgb;
                    // Smooth inverse-ACES remap preserves sunlit vibrancy of palms, cliffs & boat without double-crushing
                    vec3 planarLinear = planarDisp / max(1.16 - planarDisp * 0.78, 0.22);
                    planarCoverage = clamp(planarWeight * 0.90, 0.0, 0.92);
                    finalReflection = mix(reflectedSky, planarLinear, planarCoverage);
                }
            }

            // 6. True Screen-Space Chromatic Snell Refraction & Physical Beer-Lambert RGB Depth Absorption
            float safeDepth = max(pixelDepth, 0.0);
            float NdotL = max(dot(N, L), 0.0);
            float waterSunShadowRaw = sampleSunShadowRaw(vWorldPos, N, L);
            float waterSunVis = cloudVis * mix(0.32, 1.0, waterSunShadowRaw);
            float lightBodyScale = mix(0.22, 1.0, dayF) * mix(0.54, 1.0, waterSunVis);
            vec3 shallowScatter = mix(vec3(0.014, 0.58, 0.66), vec3(0.05, 0.26, 0.34), uStormFactor) * lightBodyScale;
            vec3 deepScatter = mix(vec3(0.005, 0.065, 0.21), vec3(0.016, 0.055, 0.11), uStormFactor) * lightBodyScale;
            float clarity = max(uWaterClarity, 0.20);

            float rawWaterDist = safeDepth;
            float refrWaterDist = safeDepth;
            bool isSolidObstacle = false;
            vec3 waterBody;

            if (uHasSceneRefraction == 1) {
                vec2 screenUv = clamp(gl_FragCoord.xy * uInvViewport, vec2(0.001), vec2(0.999));
                float waterLinearZ = linearizeDepth(gl_FragCoord.z, uNearFar.x, uNearFar.y);
                float sceneLinearZ = linearizeDepth(texture(uSceneDepthTex, screenUv).r, uNearFar.x, uNearFar.y);
                rawWaterDist = max(sceneLinearZ - waterLinearZ, 0.0);
                bool noGround = sceneLinearZ > uNearFar.y * 0.90;
                isSolidObstacle = !noGround && ((uMode == 0) || (rawWaterDist < safeDepth - 0.14));

                if (noGround) {
                    float absorb = exp(-safeDepth * (0.34 / clarity));
                    waterBody = mix(deepScatter, shallowScatter, clamp(absorb, 0.0, 1.0));
                    waterBody *= (0.68 + 0.44 * NdotL);
                } else {

                // Snell refraction UV perturbation with above-water hull/rock/beach rejection (zero bleed!)
                float effectiveDist = isSolidObstacle ? rawWaterDist : safeDepth;
                float refrDistScale = clamp(effectiveDist * 0.18, 0.0, 1.0);
                vec2 refrOffset = N.xz * (0.030 * refrDistScale / max(1.0 + camDist * 0.032, 1.0));
                vec2 refrUv = clamp(screenUv + refrOffset, vec2(0.002), vec2(0.998));
                float refrSceneZ = linearizeDepth(texture(uSceneDepthTex, refrUv).r, uNearFar.x, uNearFar.y);
                if (refrSceneZ < waterLinearZ - 0.02) {
                    refrUv = screenUv;
                    refrSceneZ = sceneLinearZ;
                    refrOffset = vec2(0.0);
                }
                float sampleWaterDist = max(refrSceneZ - waterLinearZ, 0.0);
                bool refrIsObstacle = (uMode == 0) || (sampleWaterDist < safeDepth - 0.14);
                refrWaterDist = refrIsObstacle ? sampleWaterDist : safeDepth;

                // Shallow RGB chromatic Snell dispersion + accurate smooth inverse-ACES linear decode (no double-tonemapping washout!)
                vec2 dispVec = refrOffset * (0.14 * (1.0 - smoothstep(2.5, 9.0, refrWaterDist)));
                vec2 uvR = clamp(refrUv + dispVec, vec2(0.002), vec2(0.998));
                vec2 uvB = clamp(refrUv - dispVec, vec2(0.002), vec2(0.998));
                vec3 refrDisplay = vec3(
                    texture(uSceneColorTex, uvR).r,
                    texture(uSceneColorTex, refrUv).g,
                    texture(uSceneColorTex, uvB).b
                );
                vec3 refrLinear = refrDisplay / max(1.16 - refrDisplay * 0.78, 0.22);

                // Physical RGB Beer-Lambert. Jerlov types replace the artist clarity curve.
                vec3 absorptionCoeff = (uColorMode == 1)
                    ? uJerlovAbsorb
                    : (vec3(0.46, 0.14, 0.055) / clarity);
                vec3 transmittance = exp(-refrWaterDist * absorptionCoeff);
                float deepTurbidity = exp(-refrWaterDist * ((uMode == 0 ? 0.38 : 0.11) / clarity));

                float scatterMix = exp(-refrWaterDist * (0.28 / clarity));
                vec3 waterScatter = mix(deepScatter, shallowScatter, clamp(scatterMix, 0.0, 1.0));
                waterScatter *= (0.68 + 0.44 * NdotL);

                waterBody = mix(waterScatter, refrLinear * (0.94 + 0.12 * NdotL), transmittance * deepTurbidity);

                // Fixed & streamlined SSR: proper NDC [-1,1]->[0,1] depth remap, linear HDR decode, and planar early-out
                if (uSsrSteps > 0 && camDist < 85.0 && planarCoverage < 0.72) {
                    vec3 rd = normalize(R);
                    vec3 marchPos = vWorldPos + rd * 0.55;
                    float stepLen = 0.80;
                    for (int s = 0; s < 14; s++) {
                        if (s >= uSsrSteps) break;
                        marchPos += rd * stepLen;
                        stepLen *= 1.22;
                        vec4 clip = uViewProj * vec4(marchPos, 1.0);
                        if (clip.w <= 0.05) break;
                        vec2 suv = (clip.xy / clip.w) * 0.5 + 0.5;
                        if (suv.x < 0.0 || suv.x > 1.0 || suv.y < 0.0 || suv.y > 1.0) break;
                        float rayDepth01 = (clip.z / clip.w) * 0.5 + 0.5;
                        if (rayDepth01 <= 0.0 || rayDepth01 >= 0.9999) break;
                        float sceneZ = linearizeDepth(texture(uSceneDepthTex, suv).r, uNearFar.x, uNearFar.y);
                        float rayZ = linearizeDepth(rayDepth01, uNearFar.x, uNearFar.y);
                        float gap = rayZ - sceneZ;
                        if (sceneZ > waterLinearZ + 0.12 && sceneZ < uNearFar.y * 0.94 && gap > 0.0 && gap < stepLen * 1.85) {
                            vec3 hitDisp = texture(uSceneColorTex, suv).rgb;
                            vec3 hitLinear = hitDisp / max(1.16 - hitDisp * 0.78, 0.22);
                            float fade = 1.0 - float(s) / float(max(uSsrSteps, 1));
                            float edgeFade = smoothstep(0.0, 0.08, suv.x) * (1.0 - smoothstep(0.92, 1.0, suv.x))
                                * smoothstep(0.0, 0.08, suv.y) * (1.0 - smoothstep(0.92, 1.0, suv.y));
                            float roughFade = 1.0 - smoothstep(35.0, 85.0, camDist);
                            float ssrWeight = clamp(fade * edgeFade * roughFade * (1.0 - planarCoverage * 0.55), 0.0, 0.72);
                            finalReflection = mix(finalReflection, hitLinear, ssrWeight);
                            break;
                        }
                    }
                }
                float pastDisk = smoothstep(150.0, 185.0, length(vWorldPos.xz));
                if (pastDisk > 0.001) {
                    float absorb = exp(-safeDepth * (0.34 / clarity));
                    vec3 analyticBody = mix(deepScatter, shallowScatter, clamp(absorb, 0.0, 1.0));
                    analyticBody *= (0.68 + 0.44 * NdotL);
                    waterBody = mix(waterBody, analyticBody, pastDisk);
                }
                }
            } else {
                float absorb = exp(-safeDepth * (0.34 / clarity));
                waterBody = mix(deepScatter, shallowScatter, clamp(absorb, 0.0, 1.0));
                if (uColorMode == 1) {
                    float path = safeDepth / max(dot(V, vec3(0.0, 1.0, 0.0)), 0.22);
                    waterBody *= exp(-uJerlovAbsorb * path);
                }
                waterBody *= (0.68 + 0.44 * NdotL);
                if (uMode == 1 && safeDepth < 6.5) {
                    float cShimmer = causticPattern(vWorldPos.xz * 0.58 + N.xz * 0.42, uTime);
                    float distFade = 1.0 - smoothstep(50.0, 340.0, camDist);
                    waterBody += vec3(0.08, 0.44, 0.44) * cShimmer * absorb * uCausticIntensity * 0.14 * distFade * mix(0.04, 1.0, dayF * dayF);
                }
            }

            // 7. Luminous Jade-Emerald Backlit Subsurface Scattering (SSS) through wave crests & peeling shore breakers
            vec3 backLightDir = normalize(L + N * 0.46);
            float sssView = pow(clamp(dot(V, -backLightDir), 0.0001, 1.0), 2.6);
            float thinCrest = smoothstep(-0.06, 0.78, vWaveElev + 0.18 + fold0 * 0.32 + fold1 * 0.24 + swashData.a * 0.45);
            vec3 sssColor = mix(vec3(0.018, 0.80, 0.68), vec3(0.035, 0.46, 0.44), uStormFactor);
            waterBody += sssColor * (sssView * 0.94 + 0.24 * (1.0 - NdotV * 0.45)) * thinCrest * uSubsurfaceIntensity * (1.0 - uStormFactor * 0.20) * mix(0.18, 1.0, dayF) * waterSunVis * 0.62;

            vec3 color = mix(waterBody, finalReflection, fresnel);

            // 8. Slope-Variance (Toksvig) GGX Micro-Facet Sparkling Sun / Moon Glitter Path (occluded by clouds & sun shadow map!)
            vec3 H = normalize(L + V);
            float NdotH = max(dot(N, H), 0.0001);
            float slopeVar = clamp(dot(microSlope, microSlope) * 0.14, 0.0, 0.075);
            float distBroaden = (1.0 - microFade) * 0.048;
            float ggxSharpAlpha = clamp(mix(0.024, 0.088, uStormFactor) + distBroaden + slopeVar, 0.020, 0.18);
            float ggxBroadAlpha = clamp(mix(0.120, 0.24, uStormFactor) + distBroaden * 0.5, 0.10, 0.30);

            float sunsetWarmth = (1.0 - smoothstep(0.04, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - uStormFactor * 0.75);
            float sparkle = distributionGGX(NdotH, ggxSharpAlpha) * mix(0.016, 0.024, sunsetWarmth);
            float sheen = distributionGGX(NdotH, ggxBroadAlpha) * mix(0.020, 0.031, sunsetWarmth);
            float sunEnergy = (sparkle + sheen) * clamp(NdotL * 1.35 + 0.20, 0.0, 1.0) * (0.30 + 0.70 * fresnel + 0.24);
            float glitterFarTaper = smoothstep(0.0, 0.65, vFarFade) * (1.0 - smoothstep(140.0, 380.0, camDist));
            vec3 celestialTint = getCelestialLightColor(sunDir, uStormFactor);
            float glitterScale = mix(0.72, 1.0, dayF) * cloudVis * mix(0.08, 1.0, waterSunShadowRaw) * glitterFarTaper;
            color += celestialTint * min(sunEnergy, 5.8) * (1.0 - uStormFactor * 0.56) * glitterScale;

            // 9. Two-Layer Aerated Ocean Foam (Submerged Turquoise Bubble Apron + Sunlit Micro-Bumped Whitecap Froth)
            vec2 flow1 = uWindDir * (uTime * (0.26 + uWindSpeed * 0.022));
            vec2 flow2 = perpWind * (uTime * 0.18);
            float lace = computeCellularBubbleLace(vWorldPos.xz, flow1, flow2, fineFade);

            // Wind-stretched Langmuir foam streaks aligned downwind
            vec2 windSpace = vec2(dot(vWorldPos.xz, uWindDir), dot(vWorldPos.xz, perpWind));
            vec2 streakUv = vec2(windSpace.x * 0.42 - uTime * (0.18 + uWindSpeed * 0.016), windSpace.y * 1.90);
            float streakLace = valueNoise(streakUv * 2.05) * 0.58 + valueNoise(streakUv * 4.65 + vec2(3.7, 1.9)) * 0.42;
            float combinedLace = mix(lace, streakLace, 0.36);

            // Breaking crest whitecaps + wispy trailing lace (feathered cleanly into spectral fallback at boundaries)
            float temporalFold = max(fold0 * 0.94, fold1 * 0.86);
            float crestSignal = temporalFold + max(vWaveElev - 0.38, 0.0) * 0.055;
            float foamCore = smoothstep(uFoamThreshold + 0.12, uFoamThreshold + 0.42, crestSignal + (lace - 0.52) * 0.24);
            float foamTrail = smoothstep(uFoamThreshold - 0.05, uFoamThreshold + 0.26, crestSignal * 0.88 + (combinedLace - 0.46) * 0.32)
                * smoothstep(0.36, 0.70, combinedLace) * 0.58;
            float spectralCrest = clamp(max(foamCore, foamTrail), 0.0, 1.0);
            float crestFoam;
            if (uUseWorldFields == 1) {
                vec2 foamUv = (vWorldPos.xz - uFoamOrigin) / max(uFoamWorldSize, 1.0);
                float worldFoam = 0.0;
                float foamEdge = 0.0;
                if (foamUv.x > 0.0 && foamUv.x < 1.0 && foamUv.y > 0.0 && foamUv.y < 1.0) {
                    foamEdge = smoothstep(0.0, 0.22, foamUv.x) * (1.0 - smoothstep(0.78, 1.0, foamUv.x))
                             * smoothstep(0.0, 0.22, foamUv.y) * (1.0 - smoothstep(0.78, 1.0, foamUv.y));
                    worldFoam = texture(uFoamTex, foamUv).r * foamEdge;
                }
                float worldBreakup = clamp(seaDisperse * 0.42, 0.0, 0.65);
                float worldLace = mix(lace, combinedLace, clamp(0.32 + worldBreakup * 0.68, 0.0, 1.0));
                float erodedWorld = smoothstep(0.06 + worldBreakup * 0.14, 0.62, worldFoam * (0.42 + 0.95 * worldLace)) * 0.88;
                crestFoam = clamp(mix(spectralCrest, erodedWorld, foamEdge), 0.0, 1.0);
            } else {
                crestFoam = spectralCrest;
            }

            // Drifting symmetric Kelvin V-wake with frothy swirling breakup & natural cellular lace gaps
            float wakeAge = (wakeAgeWeight > 0.001) ? (wakeAgeSum / wakeAgeWeight) : 0.0;
            float disperseBreakup = clamp(wakeAge * (0.16 + seaDisperse * 0.24), 0.0, 0.90);
            float wakePattern = mix(lace, combinedLace, clamp(0.30 + disperseBreakup * 0.70, 0.0, 1.0));
            float propSat = propWashFoam / (0.65 + propWashFoam * 0.55);
            float armSat = kelvinCrestFoam / (0.65 + kelvinCrestFoam * 0.55);
            float propLace = smoothstep(0.16 + disperseBreakup * 0.18, 0.56 + disperseBreakup * 0.14, propSat * (0.12 + wakePattern * 1.28))
                * (0.94 - disperseBreakup * 0.22);
            float armLace = smoothstep(0.16 + disperseBreakup * 0.18, 0.54 + disperseBreakup * 0.14, armSat * (0.14 + wakePattern * 1.26))
                * (0.90 - disperseBreakup * 0.22);
            float rippleLace = smoothstep(0.24, 0.68, touchFoam * (0.50 + lace * 0.85)) * 0.50;
            float wakeFoam = clamp(max(propLace, max(armLace, rippleLace)), 0.0, 1.0);

            // Waterline contact foam strictly around solid obstacles (boats, pier pilings, rocks) — never shallow sand rings
            float contactFoam = 0.0;
            if (uHasSceneRefraction == 1 && isSolidObstacle) {
                float vertContactDepth = min(rawWaterDist, refrWaterDist) * clamp(V.y, 0.30, 1.0);
                float contactEnergy = clamp(0.24 + uWindSpeed * 0.032 + uWaveHeight * 0.38 + abs(vWaveElev) * 1.25 + uStormFactor * 0.38, 0.22, 1.0);
                float tightRing = (1.0 - smoothstep(0.0, 0.11, vertContactDepth)) * smoothstep(0.24, 0.74, lace);
                float laceHalo = (1.0 - smoothstep(0.02, 0.18, vertContactDepth)) * smoothstep(0.42, 0.78, lace);
                contactFoam = clamp(max(tightRing * 0.78, laceHalo * 0.45) * contactEnergy, 0.0, 0.78);
            }

            // Clear natural shallow water & wispy wind-broken shoreline lace (no concentric depth contour rings)
            float shoreFoam = 0.0;
            if (uMode == 1 && safeDepth < 3.5) {
                vec2 shoreOutward = normalize(-vec2(bathyInfo.y, bathyInfo.z) + vec2(1e-5, 0.0));
                float windFacing = dot(shoreOutward, -uWindDir);
                float windExposure = mix(0.28, 1.18, smoothstep(-0.65, 0.75, windFacing));
                vec2 bayVec = (vWorldPos.xz - vec2(0.0, -14.0)) / vec2(22.0, 14.0);
                float shelterFactor = 1.0 - exp(-dot(bayVec, bayVec)) * 0.52;
                float seaEnergy = clamp(uWaveHeight * 0.56 + uWindSpeed * 0.028 + uStormFactor * 0.42, 0.05, 1.35);
                float localSurfEnergy = clamp(seaEnergy * windExposure * shelterFactor, 0.04, 1.40);

                vec2 windFlow = uWindDir * (uTime * (0.14 + uWindSpeed * 0.015));
                float setGroupA = valueNoise(vWorldPos.xz * 0.12 - windFlow);
                float setGroupB = valueNoise(vWorldPos.xz * 0.27 + vec2(4.1, -2.7) - windFlow * 1.35);
                float setEnvelope = smoothstep(0.26, 0.78, setGroupA * 0.65 + setGroupB * 0.35);

                // Delicate intermittent organic meniscus lace right at the wet shoreline
                float meniscusReach = 0.04 + localSurfEnergy * 0.14;
                float meniscusWisp = (1.0 - smoothstep(0.0, meniscusReach, safeDepth))
                    * smoothstep(0.36, 0.80, lace * (0.55 + setEnvelope * 0.60))
                    * clamp(0.18 + localSurfEnergy * 0.68, 0.18, 0.82);

                shoreFoam = meniscusWisp;
                // Couple real-time SDF-refracted receding swash wisps & heavy-surf breaking rollers
                if (uHasCoastalSwash == 1) {
                    float dynSwashRibbon = swashData.g * smoothstep(0.26, 0.74, lace) * 0.88;
                    float heavySurf = smoothstep(0.85, 1.45, uWaveHeight);
                    float dynBoreCrest = swashData.a * heavySurf * (0.42 + 0.58 * lace) * 0.86;
                    shoreFoam = clamp(max(shoreFoam, max(dynSwashRibbon, dynBoreCrest)), 0.0, 1.0);
                }
                float outerShoreFade = 1.0 - smoothstep(1.8, 3.3, safeDepth);
                shoreFoam *= outerShoreFade;
            }

            float rawFoam = clamp(max(max(crestFoam, max(shoreFoam, contactFoam)), wakeFoam), 0.0, 1.0);

            // Layer 1: Submerged aerated turquoise bubble cloud apron surrounding every whitecap & wake
            float apronMask = smoothstep(0.08, 0.58, rawFoam) * (0.58 + 0.42 * lace);
            vec3 apronCol = mix(vec3(0.18, 0.72, 0.76), vec3(0.30, 0.48, 0.54), uStormFactor) * mix(0.22, 1.0, dayF);
            color = mix(color, apronCol * (0.72 + 0.34 * NdotL * waterSunVis), apronMask * 0.48);

            // Layer 2: Normal-Mapped 3D Sunlit Frothy Whitecap Core (bumped foam micro-relief + crevice self-shadow + sun shadow map)
            float foamCap = smoothstep(0.26, 0.84, rawFoam * (0.78 + 0.38 * lace));
            if (foamCap > 0.005) {
                // Finite-difference cellular lace gradient builds tactile 3D foam micro-normals
                float laceX = computeCellularBubbleLace(vWorldPos.xz + vec2(0.09, 0.0), flow1, flow2, fineFade);
                float laceZ = computeCellularBubbleLace(vWorldPos.xz + vec2(0.0, 0.09), flow1, flow2, fineFade);
                vec3 foamN = normalize(N + vec3((lace - laceX) * 2.8, 0.0, (lace - laceZ) * 2.8) * (0.35 + 0.65 * fineFade));
                float foamNdotL = max(dot(foamN, L), 0.0);
                float foamNdotH = max(dot(foamN, H), 0.0001);
                float foamCrevice = 0.80 + 0.22 * lace;
                vec3 foamSunCol = celestialTint * mix(0.95, 1.04, dayF);
                vec3 foamShadowCol = getCelestialAmbient(sunDir, uStormFactor, 0.75) * 1.42;
                vec3 foamShaded = mix(foamShadowCol, foamSunCol, clamp((0.28 + 0.78 * foamNdotL) * waterSunVis, 0.0, 1.0)) * foamCrevice;
                float foamSpec = pow(foamNdotH, 48.0) * 0.30 * (1.0 - uStormFactor * 0.65) * cloudVis * waterSunShadowRaw;
                color = mix(color, foamShaded + celestialTint * foamSpec, foamCap * 0.90);
            }

            float totalFoam = max(foamCap, apronMask * 0.42);

            // 10. Seamless Atmospheric Horizon Match with Soft Haze (matching SKY_FRAG at dir.y -> 0, scaled cleanly for Sky Fly altitude)
            vec3 viewToPixel = normalize(vWorldPos - uCamPos);
            vec3 horizDir = normalize(vec3(viewToPixel.x, max(viewToPixel.y, 0.0002), viewToPixel.z));
            float altFogLift = max(uCamPos.y - 18.0, 0.0) * 1.45;
            float fogDist = max(camDist - (40.0 + altFogLift), 0.0);
            float fogRate = mix(0.0040, 0.0058, clamp(uAtmosphereHaze, 0.0, 1.0)) * (1.0 + uStormFactor * 0.22);
            float distFog = 1.0 - exp(-pow(fogDist * fogRate, 1.80));
            float horizonLock = smoothstep(260.0 + altFogLift, 560.0 + altFogLift * 1.5, camDist);
            float rimLock = pow(clamp(1.0 - smoothstep(0.02, 0.62, vFarFade), 0.0, 1.0), 1.35);
            float fogAmt = clamp(max(distFog, max(horizonLock, rimLock)), 0.0, 1.0);
            vec3 horizonSky = computeAtmosphereSky(horizDir, sunDir, uStormFactor, uAtmosphereHaze, uTime, false);
            color = mix(color, horizonSky, fogAmt);

            // Seamless shoreline feathering when using screen-space refraction; full opaque refraction body
            float alpha = 1.0;
            if (uHasSceneRefraction == 1) {
                if (uMode == 1) {
                    float edgeDepth = isSolidObstacle ? min(rawWaterDist, safeDepth) : safeDepth;
                    float edgeFeather = smoothstep(0.0, 0.10, edgeDepth);
                    alpha = clamp(max(edgeFeather, totalFoam * 0.92), 0.0, 1.0);
                } else {
                    alpha = 1.0;
                }
            } else if (uMode == 1) {
                float edgeFeather = smoothstep(-0.02, 0.16, pixelDepth);
                float depthOpacity = 1.0 - exp(-safeDepth * (0.70 / max(uWaterClarity, 0.24)));
                float surfaceAlpha = max(depthOpacity, max(fresnel * 0.86, totalFoam * 0.96));
                alpha = clamp(edgeFeather * max(surfaceAlpha, 0.34), 0.0, 1.0);
            }

            float exposureScale = mix(1.16, 1.12, fogAmt);
            fragColor = vec4(acesToneMap(color * exposureScale), alpha);
        }
    """
}

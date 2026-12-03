package com.example.engine.gl

import com.example.engine.gl.CommonShadowShaders.GLSL_BATHY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_CLOUD_REFLECTION_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_NOISE_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SHADOW_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SKY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_TONEMAP_COMMON

/**
 * GLSL #version 300 es shaders for sky/volumetric clouds, seabed/island biomes,
 * and wind-swaying tropical coconut palms & dune grass.
 */
internal object EnvironmentShaders {

    const val SKY_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec2 aPos;
        out vec2 vNdc;
        void main() {
            vNdc = aPos;
            gl_Position = vec4(aPos, 0.9999, 1.0);
        }
    """

    val SKY_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler3D;
        in vec2 vNdc;
        out vec4 fragColor;

        uniform mat4 uInvViewProj;
        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uTime;
        uniform float uStormFactor;
        uniform float uCloudCoverage;
        uniform sampler3D uCloudVolTex;
        uniform int uCloudSteps;
        uniform int uCloudType;
        uniform float uCloudAltitude;
        uniform float uAtmosphereHaze;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;

        $GLSL_TONEMAP_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_SKY_COMMON
        ${VolumetricSkyAssets.GLSL_VOLUMETRIC_CLOUDS_COMMON}

        void main() {
            vec4 farClip = uInvViewProj * vec4(vNdc, 1.0, 1.0);
            vec3 worldFar = farClip.xyz / farClip.w;
            vec3 dir = normalize(worldFar - uCamPos);
            vec3 sunDir = normalize(uSunDir);
            vec2 windDir = (length(uWindDir) > 0.001) ? normalize(uWindDir) : vec2(0.0, 1.0);

            vec3 sky = computeAtmosphereSky(dir, sunDir, uStormFactor, uAtmosphereHaze, uTime, true);

            if (dir.y > 0.002) {
                vec4 cloudRes = evalVolumetricClouds(
                    dir,
                    uCamPos.xz,
                    sunDir,
                    uCloudType,
                    uCloudCoverage,
                    uCloudAltitude,
                    uAtmosphereHaze,
                    uStormFactor,
                    windDir,
                    uWindSpeed,
                    uTime,
                    uCloudSteps,
                    gl_FragCoord.xy,
                    uCloudVolTex
                );
                sky = sky * cloudRes.a + cloudRes.rgb;
            } else {
                vec3 abyss = mix(vec3(0.004, 0.012, 0.032), vec3(0.01, 0.06, 0.15), getDayFactor(sunDir));
                float abyssMix = 1.0 - smoothstep(-0.55, -0.28, dir.y);
                sky = mix(sky, abyss, abyssMix);
            }

            fragColor = vec4(acesToneMap(sky * 1.12), 1.0);
        }
    """

    const val SEABED_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNormal;

        uniform mat4 uViewProj;
        out vec3 vWorldPos;
        out vec3 vNormal;

        void main() {
            vWorldPos = aPos;
            vNormal = normalize(aNormal);
            gl_Position = uViewProj * vec4(aPos, 1.0);
        }
    """

    val SEABED_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DShadow;
        precision highp sampler3D;
        in vec3 vWorldPos;
        in vec3 vNormal;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uTime;
        uniform float uStormFactor;
        uniform float uCausticIntensity;
        uniform float uWaterClarity;
        uniform vec4 uShadowCasters[8];
        uniform int uShadowCount;
        uniform sampler2D uNormTex0;
        uniform sampler2D uNormTex1;
        uniform sampler2D uDispTex0;
        uniform sampler2D uSwashTex;
        uniform sampler2D uCoastalTex;
        uniform int uHasCoastalSwash;
        uniform float uTileL0;
        uniform float uTileL1;
        uniform float uWaveHeight;
        uniform int uClipMode;        // 1 = clip submerged geometry below y = -0.08 during planar reflection pass
        uniform int uCameraUnderwater;
        uniform sampler3D uCloudVolTex;
        uniform int uCloudType;
        uniform float uCloudCoverage;
        uniform float uCloudAltitude;
        uniform float uAtmosphereHaze;
        uniform int uCloudShadowsEnabled;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;

        $GLSL_TONEMAP_COMMON
        $GLSL_SHADOW_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_BATHY_COMMON
        $GLSL_SKY_COMMON
        $GLSL_CLOUD_REFLECTION_COMMON

        // Scattered beach stones. The lattice is warped and rotated so stones
        // don't sit in world-aligned rows, and each stone is an ellipse.
        vec3 evalBeachPebbles(vec2 xz, float scale) {
            vec2 warp = vec2(
                fbm2(xz * 0.33 + vec2(2.1, 8.4)),
                fbm2(xz * 0.33 + vec2(9.2, 1.7))
            ) - 0.5;
            mat2 rot = mat2(0.8910, -0.4540, 0.4540, 0.8910);
            vec2 p = rot * ((xz + warp * (1.35 / max(scale, 0.001))) * scale);
            vec2 n = floor(p);
            vec2 f = fract(p);
            float minDist = 8.0;
            float secondDist = 8.0;
            float cellId = 0.0;
            vec2 bestCell = n;
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    vec2 g = vec2(float(i), float(j));
                    vec2 cell = n + g;
                    float hA = hash21(cell);
                    float hB = hash21(cell + vec2(37.2, 19.7));
                    vec2 o = vec2(0.08, 0.08) + vec2(hA, hB) * 0.84;
                    vec2 r = g + o - f;
                    float ang = hash21(cell + vec2(4.2, 8.8)) * 6.2831853;
                    float cs = cos(ang);
                    float sn = sin(ang);
                    vec2 rr = vec2(r.x * cs + r.y * sn, -r.x * sn + r.y * cs);
                    float stretch = 0.55 + hash21(cell + vec2(1.3, 6.4)) * 0.9;
                    rr.x *= stretch;
                    float d = dot(rr, rr);
                    if (d < minDist) {
                        secondDist = minDist;
                        minDist = d;
                        cellId = hA;
                        bestCell = cell;
                    } else if (d < secondDist) {
                        secondDist = d;
                    }
                }
            }
            float edge = sqrt(secondDist) - sqrt(minDist);
            float presence = smoothstep(0.32, 0.68, hash21(bestCell + vec2(cellId * 11.3, 5.1)));
            float rad = 0.06 + hash21(bestCell + vec2(8.1, 2.4)) * 0.11;
            float pebbleMask = smoothstep(0.05, 0.14, edge) * (1.0 - smoothstep(rad, rad + 0.08, minDist)) * presence;
            float dome = clamp(1.0 - minDist * 3.2, 0.25, 1.0);
            return vec3(pebbleMask, cellId, dome);
        }

        void main() {
            if (uClipMode == 1 && vWorldPos.y < -0.08) discard;

            // Continuous analytical elevation & smooth foreshore normals eliminate flat-triangle facets on the beach
            vec3 sbInfo = sampleCoastalBathy(vWorldPos.xz, 1);
            float analyticY = sbInfo.r;
            vec2 beachGrad = sbInfo.gb;
            if (analyticY > -0.55 && analyticY < 2.25) {
                float eps = 0.22;
                float hx = getSeabedHeight(vWorldPos.xz + vec2(eps, 0.0), 1);
                float hz = getSeabedHeight(vWorldPos.xz + vec2(0.0, eps), 1);
                beachGrad = vec2((hx - analyticY) / eps, (hz - analyticY) / eps);
            }
            vec3 N = normalize(vec3(-beachGrad.x, 1.0, -beachGrad.y));
            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            vec2 windDir = (length(uWindDir) > 0.001) ? normalize(uWindDir) : vec2(0.0, 1.0);

            float grain = fbm2(vWorldPos.xz * 1.15);
            float detail = valueNoise(vWorldPos.xz * 4.5);
            float microDetail = valueNoise(vWorldPos.xz * 12.5);
            float rippleSand = sin(vWorldPos.x * 2.1 + vWorldPos.z * 1.55 + grain * 2.4) * 0.5 + 0.5;
            float windDriftSand = fbm2(vWorldPos.xz * vec2(0.45, 1.15));

            // Multi-biome tropical island: wind-rippled coral sand, shingle pebble bands, volcanic basalt outcrops & lush highland grass
            vec3 warmSand = mix(vec3(0.93, 0.84, 0.65), vec3(0.80, 0.69, 0.50), grain * 0.55 + rippleSand * 0.22 + windDriftSand * 0.23);
            warmSand *= (0.94 + 0.06 * microDetail);
            float strata = sin(vWorldPos.y * 8.5 + grain * 3.8) * 0.5 + 0.5;
            vec3 basaltCliff = mix(vec3(0.18, 0.20, 0.21), vec3(0.36, 0.35, 0.32), strata * 0.65 + detail * 0.35);
            basaltCliff *= (0.78 + 0.22 * microDetail);
            vec3 duneTurf = mix(vec3(0.24, 0.44, 0.19), vec3(0.14, 0.38, 0.15), smoothstep(1.8, 3.6, vWorldPos.y));
            vec3 tropicalGrass = mix(duneTurf, vec3(0.30, 0.56, 0.21), grain * 0.65 + detail * 0.35);

            float vegMask = smoothstep(1.38, 2.38, vWorldPos.y + (grain - 0.5) * 0.52) * smoothstep(0.62, 0.86, N.y);
            float rockMask = smoothstep(0.46, 0.74, 1.0 - N.y) * smoothstep(0.35, 1.35, vWorldPos.y);

            vec3 albedo = mix(warmSand, tropicalGrass, clamp(vegMask, 0.0, 1.0));
            albedo = mix(albedo, basaltCliff, clamp(rockMask, 0.0, 1.0));

            // Fine scattered coastal shingle & beach pebbles kept above the gleaming foreshore wash
            float pebblePresence = 0.0;
            float pebbleDome = 0.0;
            if (uClipMode == 0 && vWorldPos.y > 0.26 && vWorldPos.y < 2.25 && rockMask < 0.45) {
                float shingleCluster = smoothstep(0.46, 0.78, fbm2(vWorldPos.xz * 0.65 + vec2(3.4, -1.8)));
                float bandFade = smoothstep(0.28, 0.56, vWorldPos.y) * (1.0 - smoothstep(1.35, 2.25, vWorldPos.y));
                vec3 pMed = evalBeachPebbles(vWorldPos.xz, 7.5);
                vec3 pSmall = evalBeachPebbles(vWorldPos.xz + vec2(5.2, -3.1), 15.5);
                float pMask = max(pMed.x, pSmall.x * 0.85) * shingleCluster * bandFade * (1.0 - vegMask * 0.85);
                float pSeed = (pMed.x >= pSmall.x) ? pMed.y : pSmall.y;
                pebbleDome = (pMed.x >= pSmall.x) ? pMed.z : pSmall.z;
                vec3 pCol = mix(vec3(0.40, 0.38, 0.35), vec3(0.72, 0.65, 0.54), pSeed);
                pCol = mix(pCol, vec3(0.54, 0.44, 0.37), smoothstep(0.65, 0.92, pSeed));
                pCol *= (0.78 + 0.22 * pebbleDome);
                albedo = mix(albedo, pCol, clamp(pMask * 0.85, 0.0, 1.0));
                pebblePresence = clamp(pMask, 0.0, 1.0);
            }

            // Underwater coral reef clusters & dark seagrass beds visible through clear Snell refraction
            float depth = max(0.0, -analyticY);
            if (uClipMode == 0 && depth > 0.25) {
                float reefPatch = fbm2(vWorldPos.xz * 0.36 + vec2(4.2, -2.7));
                float coralHeads = smoothstep(0.56, 0.76, reefPatch) * smoothstep(0.32, 1.15, depth) * (1.0 - smoothstep(3.8, 6.2, depth));
                float coralVar = valueNoise(vWorldPos.xz * 3.2);
                vec3 coralCol = mix(vec3(0.58, 0.30, 0.22), vec3(0.66, 0.52, 0.24), coralVar);
                coralCol = mix(coralCol, vec3(0.26, 0.34, 0.22), smoothstep(0.62, 0.85, detail));

                float kelpPatch = fbm2(vWorldPos.xz * 0.28 - vec2(7.1, 3.4));
                float kelpMask = smoothstep(0.54, 0.74, kelpPatch) * smoothstep(0.75, 1.85, depth) * (1.0 - smoothstep(4.6, 7.5, depth));
                vec3 seagrassCol = mix(vec3(0.08, 0.24, 0.14), vec3(0.14, 0.32, 0.18), microDetail);

                albedo = mix(albedo, seagrassCol, clamp(kelpMask * 0.78, 0.0, 1.0));
                albedo = mix(albedo, coralCol, clamp(coralHeads * 0.82, 0.0, 1.0));
            }

            // Strictly Physics-Driven Two-Front Darcy Porous Wet Sand (ZERO fixed elevation cutoffs!)
            // Front 1 (surfaceFilm = sw.a): brief liquid drainage dielectric film on EXPOSED sand after a wave recedes.
            // Front 2 (poreWet = sw.b): slow-draining subsurface capillary pore saturation -> warm satin-damp sand.
            vec2 windFlow = windDir * (uTime * (0.08 + uWindSpeed * 0.008));
            float submerged = (1.0 - smoothstep(-0.22, 0.04, analyticY)) * (1.0 - vegMask);
            float poreWet = submerged;
            float surfaceFilm = submerged;
            float swashWisp = 0.0;
            // Continuous water-cover mask: air-water dielectric sheen lives on exposed sand and hands off
            // smoothly to the water surface Fresnel as liquid depth grows (eliminates hard seaward line).
            float waterCover = 1.0 - smoothstep(-0.14, 0.03, analyticY);

            if (uHasCoastalSwash == 1) {
                vec2 swashUv = vec2((vWorldPos.x + 96.0) / 192.0, (vWorldPos.z + 80.0) / 136.0);
                if (swashUv.x > 0.005 && swashUv.x < 0.995 && swashUv.y > 0.005 && swashUv.y < 0.995) {
                    float swashEdge = smoothstep(0.005, 0.06, swashUv.x) * (1.0 - smoothstep(0.94, 0.995, swashUv.x))
                                    * smoothstep(0.005, 0.06, swashUv.y) * (1.0 - smoothstep(0.94, 0.995, swashUv.y));
                    // 5-tap sub-texel diamond filter smoothly interpolates physical hydraulic heads (eta, eta_pore, eta_film)
                    vec2 swStep = vec2(0.85 / 160.0);
                    vec4 swC = texture(uSwashTex, swashUv);
                    vec4 sw = swC * 0.40
                        + texture(uSwashTex, clamp(swashUv + vec2(swStep.x, 0.0), vec2(0.003), vec2(0.997))) * 0.15
                        + texture(uSwashTex, clamp(swashUv - vec2(swStep.x, 0.0), vec2(0.003), vec2(0.997))) * 0.15
                        + texture(uSwashTex, clamp(swashUv + vec2(0.0, swStep.y), vec2(0.003), vec2(0.997))) * 0.15
                        + texture(uSwashTex, clamp(swashUv - vec2(0.0, swStep.y), vec2(0.003), vec2(0.997))) * 0.15;

                    // Decode exact hydraulic heads (meters) and evaluate against analytical elevation analyticY:
                    // automatically produces wide damp gradients on flat beaches and tight bands on steep island slopes!
                    float sweEta = mix(-0.60, 1.80, clamp(sw.r, 0.0, 1.0));
                    float poreEta = mix(-0.60, 1.80, clamp(sw.b, 0.0, 1.0));
                    float filmEta = mix(-0.60, 1.80, clamp(sw.a, 0.0, 1.0));
                    float sweDepth = max(0.0, sweEta - analyticY);

                    // Natural millimeter-scale coral sand capillary pore-size heterogeneity
                    float grainHeadJitter = (fbm2(vWorldPos.xz * 1.45) - 0.5) * 0.026
                                          + (fbm2(vWorldPos.xz * 4.35 + vec2(3.1, -1.7)) - 0.5) * 0.012;
                    float zAbovePore = max(0.0, (analyticY + grainHeadJitter) - poreEta);
                    float zAboveFilm = max(0.0, (analyticY + grainHeadJitter * 0.55) - filmEta);

                    // Textbook van Genuchten (1980) soil water-retention curves for medium-coarse tropical coral sand:
                    // h_c,pore = 0.110m (n = 2.55, m = 0.6078), h_c,film = 0.024m (n = 2.65, m = 0.6226)
                    float vgPore = pow(1.0 + pow(zAbovePore / 0.110, 2.55), -0.6078);
                    float vgFilm = pow(1.0 + pow(zAboveFilm / 0.024, 2.65), -0.6226);
                    float activeSheet = smoothstep(0.002, 0.048, sweDepth);

                    float dynPore = smoothstep(0.04, 0.92, max(vgPore, max(vgFilm, activeSheet))) * (1.0 - vegMask);
                    float dynFilm = smoothstep(0.06, 0.90, max(vgFilm, activeSheet)) * (1.0 - vegMask);

                    poreWet = clamp(mix(poreWet, max(submerged, dynPore), swashEdge), 0.0, 1.0);
                    surfaceFilm = clamp(mix(surfaceFilm, max(submerged, dynFilm), swashEdge), 0.0, 1.0);
                    swashWisp = sw.g * swashEdge * smoothstep(0.12, 0.65, dynFilm) * (1.0 - vegMask);

                    float sweCover = smoothstep(0.008, 0.075, sweDepth);
                    float deepCover = 1.0 - smoothstep(-0.18, -0.02, analyticY);
                    waterCover = mix(waterCover, max(sweCover, deepCover), swashEdge);
                }
            }
            float exposedMask = clamp(1.0 - waterCover, 0.0, 1.0) * (1.0 - vegMask) * (1.0 - rockMask * 0.65);
            float exposedFilm = surfaceFilm * exposedMask;
            float wetFactor = max(poreWet, surfaceFilm);

            // Analytical micro-normal perturbation: brief mirror film flattens sand ripples; satin-damp retains subtle grain
            float camDist = length(vWorldPos - uCamPos);
            float microBumpFade = 1.0 - smoothstep(18.0, 72.0, camDist);
            if (microBumpFade > 0.01) {
                float rippleFlatten = clamp(surfaceFilm * 0.86 + poreWet * 0.24, 0.0, 0.90);
                float rPhase = vWorldPos.x * 2.1 + vWorldPos.z * 1.55 + grain * 2.4;
                vec2 sandRippleN = vec2(cos(rPhase) * 2.1, cos(rPhase) * 1.55) * 0.042 * (1.0 - vegMask) * (1.0 - rockMask) * (1.0 - rippleFlatten);
                vec2 pebbleN = vec2(sin(vWorldPos.x * 28.0 + pebbleDome * 6.0), cos(vWorldPos.z * 28.0 - pebbleDome * 6.0)) * pebblePresence * 0.18;
                float rockStrataSlope = cos(vWorldPos.y * 8.5 + grain * 3.8) * 0.24 * rockMask;
                N = normalize(N + vec3(sandRippleN.x + pebbleN.x + rockStrataSlope * 0.5, 0.0, sandRippleN.y + pebbleN.y + rockStrataSlope * 0.4) * microBumpFade);
            }

            // Continuous Lekner-Dorf optical porosity darkening: warm golden-tan damp -> rich warm wet sand (zero abrupt step)
            float poreSat = smoothstep(0.02, 0.88, poreWet);
            float filmSat = smoothstep(0.03, 0.85, surfaceFilm);
            float totalSat = clamp(max(poreSat * 0.84, filmSat), 0.0, 1.0);
            vec3 leknerWet = pow(max(albedo, vec3(0.001)), vec3(1.24 + 0.10 * filmSat)) * mix(vec3(0.70, 0.63, 0.53), vec3(0.54, 0.49, 0.43), filmSat);
            albedo = mix(albedo, leknerWet, totalSat);

            float cloudVis = sampleCloudShadow(
                vWorldPos, sunDir, uCloudType, uCloudCoverage, uCloudAltitude,
                windDir, uWindSpeed, uTime, uStormFactor, uCloudShadowsEnabled, uCloudVolTex
            );
            // Smooth analytical normal + gentle foreshore shadow lift eliminates curved-triangle self-shadow acne on close-up sand
            vec3 shadowSamplePos = vWorldPos + N * (0.068 * smoothstep(-0.32, 0.24, analyticY) * (1.0 - smoothstep(1.2, 2.4, analyticY)));
            float sunShadowRaw = sampleSunShadowRaw(shadowSamplePos, N, L);
            float directSunVis = cloudVis * mix(0.24, 1.0, sunShadowRaw);
            float diff = max(dot(N, L), 0.0);
            vec3 ambient = getCelestialAmbient(sunDir, uStormFactor, clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
            vec3 sunColor = getCelestialLightColor(sunDir, uStormFactor);

            vec3 color = albedo * (ambient + sunColor * diff * 0.98 * directSunVis);

            // Continuous exposed-sand wet sheen: subtle natural dielectric reflection & satin highlights that fade
            // smoothly to zero both upward into dry sand and seaward under liquid water (zero analyticY cliff!).
            float exposedWet = max(poreSat * exposedMask, exposedFilm);
            if (exposedWet > 0.005) {
                float filmSheenEnv = smoothstep(0.04, 0.88, exposedFilm);
                if (swashWisp > 0.04 && filmSheenEnv > 0.02) {
                    float wispNoise = smoothstep(0.46, 0.82, fbm2(vWorldPos.xz * 2.5 - windFlow * 0.45));
                    float foamLace = swashWisp * wispNoise * smoothstep(0.05, 0.55, exposedFilm) * 0.28;
                    vec3 foamTint = mix(ambient * 1.12, sunColor * 0.85 + ambient * 0.65, directSunVis);
                    color = mix(color, foamTint, clamp(foamLace, 0.0, 0.30));
                }
                vec3 H = normalize(L + V);
                float NdotV = max(dot(N, V), 0.0);
                float NdotH = max(dot(N, H), 0.0001);

                // Subtle micro-rough dielectric sheen on exposed wet sand: warm rich sand with gentle sky luster
                if (filmSheenEnv > 0.005) {
                    vec3 R = reflect(-V, N);
                    R.y = max(R.y, 0.008);
                    float filmFresnel = 0.0204 + 0.42 * pow(max(1.0 - NdotV, 0.0001), 4.4);
                    float sheenWeight = filmSheenEnv * clamp(filmFresnel * 0.72, 0.0, 0.30) * (1.0 - uStormFactor * 0.30);
                    vec3 wetSky = computeSkyWithClouds(vWorldPos, normalize(R), sunDir, uStormFactor, uCloudCoverage, uTime, false);
                    color = mix(color, wetSky * 0.88, sheenWeight);
                }

                // Dual specular: subtle liquid glint on receding drainage film + soft warm satin sheen on damp sand
                float filmMicro = 0.92 + 0.08 * sin(vWorldPos.x * 4.2 - uTime * 0.85 + vWorldPos.z * 3.1);
                float specMirror = pow(NdotH, 128.0) * filmSheenEnv * 0.38 * filmMicro;
                float specSatin = pow(NdotH, 24.0) * poreSat * exposedMask * (1.0 - filmSheenEnv * 0.65) * 0.08;
                color += sunColor * (specMirror + specSatin) * (1.0 - uStormFactor * 0.48) * cloudVis * sunShadowRaw;
            }
            float drySparkleMask = smoothstep(-0.02, 0.14, analyticY) * (1.0 - vegMask) * (1.0 - wetFactor);
            if (drySparkleMask > 0.01) {
                float quartzSparkle = pow(valueNoise(vWorldPos.xz * 26.0), 7.0) * drySparkleMask;
                color += sunColor * quartzSparkle * diff * cloudVis * sunShadowRaw * 0.20;
            }

            // Underwater live 2-cascade FFT-warped cellular Voronoi chromatic caustics + directional sun shadow occlusion
            if (uClipMode == 0 && depth > 0.01) {
                float hullShadow = 1.0;
                for (int i = 0; i < 8; i++) {
                    if (i >= uShadowCount) break;
                    vec4 sc = uShadowCasters[i];
                    vec2 projected = sc.xy - L.xz * (depth / max(L.y, 0.25));
                    float d = length(vWorldPos.xz - projected);
                    float occ = smoothstep(sc.z * 0.35, sc.z * 1.35, d);
                    hullShadow = min(hullShadow, mix(0.26, 1.0, occ));
                }
                float totalUnderShadow = min(hullShadow, mix(0.12, 1.0, sunShadowRaw));

                // Warp Voronoi seafloor caustics with BOTH Cascade 0 swell & Cascade 1 mid-chop normals
                vec4 surfN0 = texture(uNormTex0, vWorldPos.xz / max(uTileL0, 1.0));
                vec4 surfN1 = texture(uNormTex1, vWorldPos.xz / max(uTileL1, 1.0));
                vec2 surfSlope = (surfN0.rg * 2.0 - 1.0) * 1.45 + (surfN1.rg * 2.0 - 1.0) * 0.55;
                vec2 caustUv = vWorldPos.xz * 0.58 + L.xz * depth * 0.26 + surfSlope * clamp(depth * 0.24, 0.04, 1.15);

                // Dual-scale RGB chromatic dispersion Voronoi caustics (sharp emerald/cyan/gold prism edges)
                vec2 dispOff = vec2(0.040, 0.020) * (1.0 + depth * 0.09);
                float cR = causticPattern(caustUv + dispOff, uTime * 1.05);
                float cG = causticPattern(caustUv, uTime * 1.05);
                float cB = causticPattern(caustUv - dispOff, uTime * 1.05);
                float cFine = causticPattern(caustUv * 1.85 - surfSlope * 0.25, uTime * 1.25) * (1.0 - smoothstep(0.3, 5.5, depth));
                vec3 caustics = vec3(cR, cG, cB) + vec3(0.85, 0.96, 1.05) * cFine * 0.36;

                float depthFade = exp(-depth * (0.19 / max(uWaterClarity, 0.2)));
                float shallowBoost = smoothstep(0.06, 0.36, depth);
                float caustDay = getDayFactor(sunDir);
                float caustVis = mix(0.04, 1.0, caustDay * caustDay) * (1.0 - smoothstep(60.0, 380.0, camDist));
                color += caustics * sunColor * uCausticIntensity * depthFade * shallowBoost * totalUnderShadow * cloudVis * 0.38 * caustVis;
                float underShadowFeather = smoothstep(0.01, 0.16, depth);
                color *= mix(1.0, mix(0.54, 1.0, hullShadow), underShadowFeather);
            }

            // Cohesive fog: Beer-Lambert exponential underwater depth fog when submerged, else horizon sky fog
            float dayF = getDayFactor(sunDir);
            float seabedExp = 1.15;
            if (uCameraUnderwater == 1) {
                float uFog = 1.0 - exp(-camDist * (0.072 / max(uWaterClarity, 0.24)));
                vec3 underFogCol = mix(vec3(0.008, 0.14, 0.26), vec3(0.015, 0.28, 0.38), clamp(uWaterClarity * 0.85, 0.0, 1.0)) * mix(0.24, 1.0, dayF);
                color = mix(color, underFogCol, clamp(uFog, 0.0, 0.95));
            } else {
                vec3 viewToPixel = normalize(vWorldPos - uCamPos);
                vec3 horizDir = normalize(vec3(viewToPixel.x, max(viewToPixel.y, 0.0002), viewToPixel.z));
                float altFogLift = max(uCamPos.y - 18.0, 0.0) * 1.35;
                float fogDist = max(camDist - (40.0 + altFogLift), 0.0);
                float fogRate = mix(0.0040, 0.0058, clamp(uAtmosphereHaze, 0.0, 1.0)) * (1.0 + uStormFactor * 0.22);
                float fogAmt = clamp(1.0 - exp(-pow(fogDist * fogRate, 1.80)), 0.0, 1.0);
                vec3 skyHorizon = computeAtmosphereSky(horizDir, sunDir, uStormFactor, uAtmosphereHaze, uTime, false);
                color = mix(color, skyHorizon, fogAmt);
                seabedExp = mix(1.15, 1.12, fogAmt);
            }

            fragColor = vec4(acesToneMap(color * seabedExp), 1.0);
        }
    """

    const val FOLIAGE_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNormal;

        uniform mat4 uModel;
        uniform mat4 uViewProj;
        uniform float uTime;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;
        uniform float uPhaseOffset;
        uniform float uSwayRefHeight;

        out vec3 vWorldPos;
        out vec3 vNormal;
        out float vHeight;

        void main() {
            vec3 local = aPos;
            float refH = max(uSwayRefHeight, 0.45);
            float heightFactor = clamp(local.y / refH, 0.0, 1.35);
            float ampScale = (refH < 1.2) ? 0.42 : 1.0;
            float swayAmt = heightFactor * heightFactor * (0.08 + uWindSpeed * 0.014) * ampScale;
            float gustSpeed = (refH < 1.2) ? (2.6 + uWindSpeed * 0.14) : (1.8 + uWindSpeed * 0.08);
            float gust = sin(uTime * gustSpeed + uPhaseOffset + local.x * 0.8)
                       + 0.35 * sin(uTime * (gustSpeed * 2.1) + local.z * 1.5 + uPhaseOffset);
            vec4 world = uModel * vec4(local, 1.0);
            world.x += uWindDir.x * swayAmt * (0.55 + gust * 0.45);
            world.z += uWindDir.y * swayAmt * (0.55 + gust * 0.45);
            world.y -= abs(swayAmt * gust) * 0.12;

            vWorldPos = world.xyz;
            vNormal = normalize(mat3(uModel) * aNormal);
            vHeight = local.y;
            gl_Position = uViewProj * world;
        }
    """

    val FOLIAGE_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DShadow;
        precision highp sampler3D;
        in vec3 vWorldPos;
        in vec3 vNormal;
        in float vHeight;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform vec3 uBaseColor;
        uniform vec3 uTipColor;
        uniform int uIsFrond; // 0 = palm trunk, 1 = palm fronds, 2 = coastal dune grass
        uniform float uStormFactor;
        uniform int uClipMode;
        uniform float uTime;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;
        uniform sampler3D uCloudVolTex;
        uniform int uCloudType;
        uniform float uCloudCoverage;
        uniform float uCloudAltitude;
        uniform float uAtmosphereHaze;
        uniform int uCloudShadowsEnabled;

        $GLSL_TONEMAP_COMMON
        $GLSL_SHADOW_COMMON
        $GLSL_SKY_COMMON

        void main() {
            if (uClipMode == 1 && vWorldPos.y < -0.08) discard;

            vec3 N = normalize(vNormal);
            if (!gl_FrontFacing) N = -N;
            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            vec2 windDir = (length(uWindDir) > 0.001) ? normalize(uWindDir) : vec2(0.0, 1.0);

            float grad;
            if (uIsFrond == 1) {
                grad = clamp((vHeight - 2.3) / 2.6, 0.0, 1.0);
            } else if (uIsFrond == 2) {
                grad = clamp(vHeight / 0.72, 0.0, 1.0);
            } else {
                grad = clamp(vHeight / 4.5, 0.0, 1.0);
            }
            vec3 albedo = mix(uBaseColor, uTipColor, grad);
            if (uIsFrond == 0) {
                float ring = 0.86 + 0.14 * sin(vHeight * 14.0);
                albedo *= ring;
            }

            float cloudVis = sampleCloudShadow(
                vWorldPos, sunDir, uCloudType, uCloudCoverage, uCloudAltitude,
                windDir, uWindSpeed, uTime, uStormFactor, uCloudShadowsEnabled, uCloudVolTex
            );
            float sunShadowVis = mix(0.32, 1.0, sampleSunShadowRaw(vWorldPos, N, L));
            float sunsetTint = (1.0 - smoothstep(0.06, 0.34, clamp(sunDir.y, -0.2, 1.0))) * (1.0 - uStormFactor * 0.75);
            float diff = max(dot(N, L), 0.0);
            vec3 ambient = getCelestialAmbient(sunDir, uStormFactor, 0.65);
            vec3 sunCol = getCelestialLightColor(sunDir, uStormFactor);
            vec3 col = albedo * (ambient + sunCol * diff * 0.96 * cloudVis * sunShadowVis);

            // Backlit leaf subsurface translucency on palm fronds & coastal grass blades
            if (uIsFrond >= 1) {
                float backlit = pow(clamp(dot(V, -L), 0.0001, 1.0), 2.6);
                vec3 leafSss = (uIsFrond == 2)
                    ? mix(vec3(0.36, 0.56, 0.18), vec3(0.84, 0.62, 0.22), sunsetTint)
                    : mix(vec3(0.28, 0.68, 0.16), vec3(0.86, 0.58, 0.16), sunsetTint);
                leafSss *= mix(0.18, 1.0, getDayFactor(sunDir));
                float sssStrength = (uIsFrond == 2) ? 0.34 : 0.56;
                col += leafSss * backlit * (1.0 - uStormFactor * 0.6) * cloudVis * sunShadowVis * sssStrength;
            }

            float camDist = length(vWorldPos - uCamPos);
            vec3 viewToPixel = normalize(vWorldPos - uCamPos);
            vec3 horizDir = normalize(vec3(viewToPixel.x, max(viewToPixel.y, 0.0002), viewToPixel.z));
            float altFogLift = max(uCamPos.y - 18.0, 0.0) * 1.35;
            float fogDist = max(camDist - (40.0 + altFogLift), 0.0);
            float fogRate = mix(0.0040, 0.0058, clamp(uAtmosphereHaze, 0.0, 1.0)) * (1.0 + uStormFactor * 0.22);
            float fogAmt = clamp(1.0 - exp(-pow(fogDist * fogRate, 1.80)), 0.0, 1.0);
            vec3 skyHorizon = computeAtmosphereSky(horizDir, sunDir, uStormFactor, uAtmosphereHaze, uTime, false);
            col = mix(col, skyHorizon, fogAmt);

            fragColor = vec4(acesToneMap(col * mix(1.15, 1.12, fogAmt)), 1.0);
        }
    """
}

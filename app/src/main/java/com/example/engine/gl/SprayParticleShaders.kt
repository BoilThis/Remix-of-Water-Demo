package com.example.engine.gl

import com.example.engine.gl.CommonShadowShaders.GLSL_NOISE_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SKY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_TONEMAP_COMMON

/**
 * Volumetric sea spray mist, rain streaks, instanced spray/bubble billboards,
 * and 3D curling hull spray sheet shaders.
 */
internal object SprayParticleShaders {

    const val PARTICLE_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec4 aPosSize; // xyz = pos, w = size
        layout(location = 1) in float aAlpha;

        uniform mat4 uViewProj;
        out float vAlpha;

        void main() {
            vAlpha = aAlpha;
            gl_Position = uViewProj * vec4(aPosSize.xyz, 1.0);
            float dist = max(gl_Position.w, 1.0);
            gl_PointSize = clamp(aPosSize.w * 210.0 / dist, 2.5, 34.0);
        }
    """

    val PARTICLE_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in float vAlpha;
        out vec4 fragColor;

        uniform vec3 uColor;
        uniform int uIsRain;

        $GLSL_NOISE_COMMON

        void main() {
            vec2 c = gl_PointCoord - vec2(0.5);
            if (uIsRain == 1) {
                // Fine, delicate raindrop streak with slight natural wind slant
                float sx = c.x + c.y * 0.14;
                float streak = exp(-sx * sx * 145.0) * (1.0 - smoothstep(0.14, 0.48, abs(c.y)));
                if (streak < 0.04) discard;
                fragColor = vec4(uColor, streak * vAlpha);
            } else {
                float r2 = dot(c, c);
                if (r2 > 0.25) discard;
                float puff = valueNoise(gl_PointCoord * 4.5 + vec2(vAlpha * 3.0));
                float radial = pow(max(1.0 - r2 * 4.0, 0.0001), 1.6);
                float soft = radial * (0.58 + puff * 0.55);
                fragColor = vec4(uColor, clamp(soft * vAlpha, 0.0, 0.85));
            }
        }
    """

    const val SPRAY_BILLBOARD_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec2 aQuadPos;      // [-1..1] billboard quad corners
        layout(location = 1) in vec4 aInstPosSize;  // xyz = world position, w = world radius (m)
        layout(location = 2) in vec4 aInstVelAlpha; // xyz = velocity, w = <0 bubble, 0..1.5 mist, >1.5 (2+alpha) droplet cluster

        uniform mat4 uViewProj;
        uniform vec3 uCamRight;
        uniform vec3 uCamUp;
        uniform float uTime;

        out vec2 vUv;
        out vec3 vWorldPos;
        out float vAlpha;
        out float vStyle; // -1.0 = bubble, 0.0 = billowing mist cloud, +1.0 = sunlit droplet cluster
        out float vSeed;

        void main() {
            vec3 center = aInstPosSize.xyz;
            float size = aInstPosSize.w;
            vec3 vel = aInstVelAlpha.xyz;
            float encoded = aInstVelAlpha.w;

            vec2 local = aQuadPos;
            float seed = fract(sin(dot(center.xz + vec2(size * 13.7, vel.y * 5.3), vec2(12.9898, 78.233))) * 43758.5453);
            vec3 worldPos;

            if (encoded < 0.0) {
                // Crisp spherical 3D rising underwater bubble
                vStyle = -1.0;
                vAlpha = -encoded;
                worldPos = center + (uCamRight * local.x + uCamUp * local.y) * size;
            } else if (encoded > 1.5) {
                // Fine velocity-stretched spray jet filaments & sunlit micro-droplets aligned along ballistic arc
                vStyle = 1.0;
                vAlpha = clamp(encoded - 2.0, 0.0, 1.0);
                vec2 velProj = vec2(dot(vel, uCamRight), dot(vel, uCamUp));
                float speed2D = length(velProj);
                vec2 dir2D = (speed2D > 0.20) ? (velProj / speed2D) : vec2(0.0, 1.0);
                vec2 perp2D = vec2(-dir2D.y, dir2D.x);
                float stretch = 1.0 + clamp(speed2D * 0.20, 0.0, 1.75);
                vec2 stretched = perp2D * (local.x * size * 0.82) + dir2D * (local.y * size * stretch);
                worldPos = center + uCamRight * stretched.x + uCamUp * stretched.y;
            } else {
                // Soft, randomly rotated billowing V-wing mist cloud (zero directional hair-comb streaks)
                vStyle = 0.0;
                vAlpha = encoded;
                float ang = seed * 6.28318 + uTime * (0.22 + seed * 0.28);
                float ca = cos(ang);
                float sa = sin(ang);
                vec2 rotLocal = vec2(local.x * ca - local.y * sa, local.x * sa + local.y * ca);
                worldPos = center + (uCamRight * rotLocal.x + uCamUp * rotLocal.y) * size;
            }

            vUv = local;
            vWorldPos = worldPos;
            vSeed = seed;
            gl_Position = uViewProj * vec4(worldPos, 1.0);
        }
    """

    val SPRAY_BILLBOARD_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler3D;
        in vec2 vUv;
        in vec3 vWorldPos;
        in float vAlpha;
        in float vStyle;
        in float vSeed;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uStormFactor;
        uniform float uTime;
        uniform sampler2D uSceneDepthTex;
        uniform int uHasDepth;
        uniform vec2 uInvViewport;
        uniform vec2 uNearFar;

        $GLSL_TONEMAP_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_SKY_COMMON

        float linearizeDepth(float d, float nearP, float farP) {
            return (nearP * farP) / max(farP - d * (farP - nearP), 0.0001);
        }

        void main() {
            float r2 = dot(vUv, vUv);
            if (r2 > 1.0) discard;

            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            float dayF = getDayFactor(sunDir);

            float softFade = 1.0;
            if (uHasDepth == 1) {
                vec2 screenUv = clamp(gl_FragCoord.xy * uInvViewport, vec2(0.001), vec2(0.999));
                float partZ = linearizeDepth(gl_FragCoord.z, uNearFar.x, uNearFar.y);
                float sceneZ = linearizeDepth(texture(uSceneDepthTex, screenUv).r, uNearFar.x, uNearFar.y);
                softFade = smoothstep(0.0, 0.16, max(sceneZ - partZ, 0.0));
            }

            if (vStyle < -0.5) {
                // 3D underwater buoyant bubble with crisp Fresnel turquoise rim & pinpoint glint
                float r = sqrt(r2);
                float rim = smoothstep(0.32, 0.92, r) * (1.0 - smoothstep(0.92, 1.0, r));
                float glint = 1.0 - smoothstep(0.02, 0.36, length(vUv - vec2(-0.30, 0.32)));
                vec3 bubCol = (vec3(0.42, 0.88, 0.96) * (0.55 + rim * 0.95) + vec3(0.96, 0.99, 1.0) * glint * 1.15) * mix(0.32, 1.0, dayF);
                float bubAlpha = clamp((rim * 0.65 + glint * 0.85 + 0.10) * vAlpha * softFade, 0.0, 0.88);
                fragColor = vec4(acesToneMap(bubCol), bubAlpha);
                return;
            }

            vec3 sunCol = getCelestialLightColor(sunDir, uStormFactor);

            if (vStyle > 0.5) {
                // Feathered atomized water-spray streak + pinpoint sunlit micro-droplet glints (no polka-dot blobs)
                vec2 anisoUv = vec2(vUv.x * 2.1, vUv.y * 0.95);
                float streakFlow = valueNoise(vec2(anisoUv.x * 2.2 + vSeed * 13.7, anisoUv.y * 1.4 - uTime * 2.4));
                float fineBreakup = valueNoise(vec2(anisoUv.x * 4.8 + vSeed * 7.1, anisoUv.y * 2.6 + streakFlow * 1.2));
                float radial = pow(max(1.0 - r2, 0.0001), 1.85);
                float wispMask = radial * smoothstep(0.24, 0.82, streakFlow * 0.58 + fineBreakup * 0.42 + radial * 0.28);

                float dropMask = 0.0;
                float glintMask = 0.0;
                for (int i = 0; i < 10; i++) {
                    float fi = float(i);
                    float a = fract(sin((vSeed * 43.1 + fi * 19.7) * 12.9898) * 43758.5453) * 6.28318;
                    float radDist = 0.10 + 0.68 * fract(sin((vSeed * 71.3 + fi * 31.1) * 78.233) * 19341.23);
                    vec2 center = vec2(cos(a) * 0.72, sin(a)) * radDist;
                    float beadR = 0.024 + 0.026 * fract(sin((vSeed * 29.5 + fi * 47.9) * 37.719) * 28411.7);
                    float d = length(vUv - center);
                    float bead = (1.0 - smoothstep(beadR * 0.35, beadR, d)) * radial;
                    float spec = 1.0 - smoothstep(beadR * 0.05, beadR * 0.45, length(vUv - (center + vec2(-0.18, 0.22) * beadR)));
                    dropMask = max(dropMask, bead);
                    glintMask = max(glintMask, spec * bead);
                }

                float totalMask = clamp(wispMask * 0.66 + dropMask * 0.72, 0.0, 1.0);
                if (totalMask < 0.02) discard;

                vec3 beadWater = mix(vec3(0.76, 0.93, 0.98) * mix(0.24, 1.0, dayF), sunCol, 0.68 + dropMask * 0.28);
                float backSparkle = pow(clamp(dot(-V, L), 0.0001, 1.0), 2.2) * (1.0 - uStormFactor * 0.45);
                vec3 col = beadWater + sunCol * (glintMask * 1.15 + backSparkle * 0.58);
                float alpha = clamp(totalMask * vAlpha * softFade * 0.76, 0.0, 0.72);
                fragColor = vec4(acesToneMap(col * 1.15), alpha);
                return;
            }

            // Isotropic domain-warped billowing sea-mist wisp (soft feathered edges without circular cutouts)
            vec2 p = vUv * 2.15 + vec2(vSeed * 17.3, vSeed * 11.9);
            mat2 rotA = mat2(0.80, -0.60, 0.60, 0.80);
            mat2 rotB = mat2(0.54, 0.84, -0.84, 0.54);
            vec2 warp = vec2(
                valueNoise(rotA * p * 1.05 + vec2(uTime * 0.35, 1.7)) - 0.5,
                valueNoise(rotB * p * 1.15 + vec2(4.2, -uTime * 0.30)) - 0.5
            );
            vec2 wp = p + warp * 0.84;
            float n1 = valueNoise(rotA * wp * 1.25);
            float n2 = valueNoise(rotB * wp * 2.55 + vec2(3.1, 6.4));
            float n3 = valueNoise(rotA * wp * 5.10 + vec2(n1 * 1.2, n2 * 1.2));
            float cloud = n1 * 0.48 + n2 * 0.34 + n3 * 0.18;

            float radial = pow(max(1.0 - r2, 0.0001), 1.85);
            float billow = smoothstep(0.30, 0.86, cloud + radial * 0.28);
            float frothPocket = smoothstep(0.54, 0.88, n2 * 0.55 + n3 * 0.45) * radial;
            float density = clamp(radial * billow * 0.64 + frothPocket * 0.26, 0.0, 1.0);
            if (density < 0.015) discard;

            vec3 mistShadow = getCelestialAmbient(sunDir, uStormFactor, 0.65) * 1.65;
            float topLit = clamp(vUv.y * 0.34 + 0.64 + frothPocket * 0.32, 0.0, 1.0);
            float backLight = pow(clamp(dot(-V, L), 0.0001, 1.0), 2.4) * (1.0 - radial * 0.38) * (1.0 - uStormFactor * 0.48);
            vec3 col = mix(mistShadow, sunCol, topLit) + sunCol * (backLight * 0.72 + frothPocket * 0.22);

            float alpha = clamp(density * vAlpha * softFade * 0.48, 0.0, 0.44);
            fragColor = vec4(acesToneMap(col * 1.12), alpha);
        }
    """

    const val SPRAY_SHEET_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec4 aSheetData;  // x = u (0=waterline root..1=outer lip), y = v (0=bow..1=stern), z = alpha, w = jetSpeed
        layout(location = 2) in vec2 aLayerSlope; // x = layerId (0=inner liquid curl, 1=outer frothy crest), y = curlSlope (-1..1)

        uniform mat4 uViewProj;

        out vec3 vWorldPos;
        out vec2 vUv;
        out float vAlpha;
        out float vJetSpeed;
        out float vLayerId;
        out float vCurlSlope;

        void main() {
            vWorldPos = aPos;
            vUv = aSheetData.xy;
            vAlpha = aSheetData.z;
            vJetSpeed = aSheetData.w;
            vLayerId = aLayerSlope.x;
            vCurlSlope = aLayerSlope.y;
            gl_Position = uViewProj * vec4(aPos, 1.0);
        }
    """

    val SPRAY_SHEET_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler3D;
        in vec3 vWorldPos;
        in vec2 vUv;
        in float vAlpha;
        in float vJetSpeed;
        in float vLayerId;
        in float vCurlSlope;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uStormFactor;
        uniform float uTime;
        uniform sampler2D uSceneDepthTex;
        uniform int uHasDepth;
        uniform vec2 uInvViewport;
        uniform vec2 uNearFar;

        $GLSL_TONEMAP_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_SKY_COMMON

        float linearizeDepthSheet(float d, float nearP, float farP) {
            return (nearP * farP) / max(farP - d * (farP - nearP), 0.0001);
        }

        void main() {
            if (vAlpha <= 0.01) discard;
            float u = clamp(vUv.x, 0.0, 1.0);
            float v = clamp(vUv.y, 0.0, 1.0);
            float isImpactCurtain = step(1.5, vLayerId);
            float isOuter = step(0.5, vLayerId) * (1.0 - isImpactCurtain);
            // For impact curtains (vLayerId >= 2.0), vCurlSlope carries normalized ballistic age [0..1]
            float impactAge = clamp(vCurlSlope, 0.0, 1.0) * isImpactCurtain;

            float softFade = 1.0;
            if (uHasDepth == 1) {
                vec2 screenUv = clamp(gl_FragCoord.xy * uInvViewport, vec2(0.001), vec2(0.999));
                float partZ = linearizeDepthSheet(gl_FragCoord.z, uNearFar.x, uNearFar.y);
                float sceneZ = linearizeDepthSheet(texture(uSceneDepthTex, screenUv).r, uNearFar.x, uNearFar.y);
                softFade = smoothstep(0.0, 0.22, max(sceneZ - partZ, 0.0));
            }

            // 2-stage turbulent curl domain warping: isotropic billowy foam clumps for impact bursts, sheared fingers for bow sheets
            float flow = uTime * (1.55 + vJetSpeed * 0.42 + isOuter * 0.35 + isImpactCurtain * 0.35);
            vec2 pBow = vec2(u * (2.6 + isOuter * 0.8) - flow, v * (6.8 + isOuter * 1.8) + isOuter * 4.3);
            vec2 pImpact = vec2(u * 3.1 - flow * 0.68, v * 3.8 + sin(u * 2.6 + v * 3.1) * 0.24);
            vec2 pBase = mix(pBow, pImpact, isImpactCurtain);
            mat2 rot1 = mat2(0.80, -0.60, 0.60, 0.80);
            mat2 rot2 = mat2(0.54, 0.84, -0.84, 0.54);
            float wX = valueNoise(rot1 * pBase * 1.15 + vec2(1.9, 4.3)) - 0.5;
            float wY = valueNoise(rot2 * pBase * 1.30 + vec2(7.1, 2.6)) - 0.5;
            vec2 warped = pBase + vec2(wX, wY) * (0.95 + u * 1.15 + impactAge * 0.72);

            float yAniso1 = mix(1.65, 1.08, isImpactCurtain);
            float yAniso2 = mix(2.85, 1.35, isImpactCurtain);
            float fLarge = valueNoise(rot1 * vec2(warped.x * 1.05, warped.y * yAniso1));
            float fMid = valueNoise(rot2 * vec2(warped.x * 2.15 - flow * 0.36, warped.y * yAniso2) + vec2(3.4, 1.8));
            float fFine = valueNoise(rot1 * (warped * 4.40 - vec2(flow * 0.72, 0.0)) + vec2(fLarge * 1.45, fMid * 1.45));
            float frothFingers = fLarge * 0.48 + fMid * 0.34 + fFine * 0.18;

            float edgeProfile = fLarge * 0.52 + fMid * 0.32 + fFine * 0.16;
            // Age-driven rim erosion dissolves rising/falling impact bursts into ragged whitewater clumps and droplets
            float erosion = impactAge * 0.38;
            float irregularReach = 1.0 - smoothstep(0.40 + edgeProfile * 0.44 - erosion, 0.72 + edgeProfile * 0.30 - erosion * 0.62, u);
            float tornCrest = smoothstep(
                mix(0.14, 0.08, isImpactCurtain) + u * (0.56 + isOuter * 0.10) + erosion * 0.48,
                0.88,
                frothFingers + (1.0 - u) * (mix(0.48, 0.62, isImpactCurtain) - isOuter * 0.12)
            );

            float rootBlend = smoothstep(0.0, mix(0.035, 0.10, max(isOuter, isImpactCurtain * 0.4)), u);
            float bowSternFade = smoothstep(0.0, mix(0.14, 0.18, isImpactCurtain), v) * (1.0 - smoothstep(mix(0.84, 0.80, isImpactCurtain), 1.0, v));

            float bowVeil = (1.0 - isOuter) * (1.0 - smoothstep(0.06, 0.62, u)) * (0.56 + 0.44 * fLarge);
            // Dense aerated whitewater burst body hugging the rock contact root before shredding at the airborne crest
            float impactCore = (1.0 - smoothstep(0.16, 0.78, u)) * (0.78 + 0.22 * fLarge) * (1.0 - impactAge * 0.42);
            float liquidVeil = mix(bowVeil, impactCore, isImpactCurtain);
            float frothyPlumes = smoothstep(mix(0.28, 0.22, isImpactCurtain) + isOuter * 0.08 + erosion * 0.30, 0.76, frothFingers + (1.0 - u) * mix(0.18, 0.30, isImpactCurtain)) * (0.48 + 0.52 * smoothstep(0.05, 0.42, u));
            float dropletFlecks = pow(clamp(fFine * fMid * 1.72, 0.0, 1.0), 2.8) * smoothstep(0.20, 0.80, u);
            float density = clamp(max(liquidVeil * mix(0.86, 0.98, isImpactCurtain), frothyPlumes * 0.98 + dropletFlecks * 0.68) * irregularReach * tornCrest * rootBlend * bowSternFade, 0.0, 1.0);
            if (density < 0.015) discard;

            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            float dayF = getDayFactor(sunDir);
            vec3 sunWhite = getCelestialLightColor(sunDir, uStormFactor);
            vec3 aquaBase = mix(vec3(0.24, 0.74, 0.82), vec3(0.38, 0.52, 0.62), uStormFactor) * mix(0.22, 1.0, dayF);
            vec3 curlShadow = getCelestialAmbient(sunDir, uStormFactor, 0.62) * 1.65;

            float slopeTerm = mix(vCurlSlope, 1.0 - u * 1.15, isImpactCurtain);
            float archLight = clamp(0.60 + slopeTerm * 0.30 + isOuter * 0.16 + isImpactCurtain * 0.12, 0.30, 1.0);
            float foamMix = clamp(
                smoothstep(0.04, 0.38, u) * 0.74 + frothyPlumes * 0.46 + isOuter * 0.30 + isImpactCurtain * 0.48 + impactAge * 0.36,
                0.0,
                1.0
            );
            vec3 shadedFoam = mix(curlShadow, sunWhite, archLight);
            float backLight = pow(clamp(dot(-V, L), 0.0001, 1.0), 2.2) * (1.0 - uStormFactor * 0.45);
            vec3 col = mix(aquaBase * (0.72 + 0.36 * archLight), shadedFoam, foamMix) +
                sunWhite * (backLight * (0.58 + isOuter * 0.35 + isImpactCurtain * 0.48) + dropletFlecks * 0.85);

            float maxLayerAlpha = mix(0.86, mix(0.74, 0.92, isImpactCurtain), max(isOuter, isImpactCurtain));
            float finalAlpha = clamp(density * vAlpha * softFade * mix(0.94, mix(0.82, 0.98, isImpactCurtain), max(isOuter, isImpactCurtain)), 0.0, maxLayerAlpha);
            fragColor = vec4(acesToneMap(col * 1.15), finalAlpha);
        }
    """
}

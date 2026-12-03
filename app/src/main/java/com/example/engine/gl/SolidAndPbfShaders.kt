package com.example.engine.gl

import com.example.engine.gl.CommonShadowShaders.GLSL_NOISE_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SHADOW_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_SKY_COMMON
import com.example.engine.gl.CommonShadowShaders.GLSL_TONEMAP_COMMON

/**
 * Multi-material PBR solid prop, vessel hull/glass, pier, fish, and instanced PBF sphere shaders.
 */
internal object SolidAndPbfShaders {

    const val SOLID_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNormal;

        uniform mat4 uModel;
        uniform mat4 uViewProj;

        out vec3 vWorldPos;
        out vec3 vNormal;
        out vec3 vLocalPos;

        void main() {
            vLocalPos = aPos;
            vec4 world = uModel * vec4(aPos, 1.0);
            vWorldPos = world.xyz;
            vNormal = normalize(mat3(uModel) * aNormal);
            gl_Position = uViewProj * world;
        }
    """

    val SOLID_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DShadow;
        precision highp sampler3D;
        in vec3 vWorldPos;
        in vec3 vNormal;
        in vec3 vLocalPos;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform vec4 uColor;
        uniform vec3 uAccentColor;
        uniform int uPatternType; // 0..14 vessels/props/glass, 15=weathered timber pier, 16=iridescent reef fish
        uniform float uTime;
        uniform float uStormFactor;
        uniform int uClipMode;
        uniform int uCameraUnderwater;
        uniform sampler2D uNormTex0;
        uniform float uTileL0;
        uniform float uCausticIntensity;
        uniform float uWaterClarity;
        uniform sampler3D uCloudVolTex;
        uniform int uCloudType;
        uniform float uCloudCoverage;
        uniform float uCloudAltitude;
        uniform float uAtmosphereHaze;
        uniform int uCloudShadowsEnabled;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;
        uniform sampler2D uSwashTex;
        uniform sampler2D uSwashFlowTex;
        uniform int uHasCoastalSwash;
        uniform sampler2D uDispTex0;

        $GLSL_TONEMAP_COMMON
        $GLSL_SHADOW_COMMON
        $GLSL_NOISE_COMMON
        $GLSL_SKY_COMMON

        vec4 sampleShoreSwash(vec2 xz, float worldY) {
            if (uHasCoastalSwash != 1) return vec4(0.0);
            vec2 uv = vec2((xz.x + 96.0) / 192.0, (xz.y + 80.0) / 136.0);
            if (uv.x < 0.01 || uv.x > 0.99 || uv.y < 0.01 || uv.y > 0.99) return vec4(0.0);
            float edge = smoothstep(0.01, 0.06, uv.x) * (1.0 - smoothstep(0.94, 0.99, uv.x))
                       * smoothstep(0.01, 0.06, uv.y) * (1.0 - smoothstep(0.94, 0.99, uv.y));
            vec4 raw = texture(uSwashTex, uv);
            float sweEta = mix(-0.60, 1.80, clamp(raw.r, 0.0, 1.0));
            float poreEta = mix(-0.60, 1.80, clamp(raw.b, 0.0, 1.0));
            float filmEta = mix(-0.60, 1.80, clamp(raw.a, 0.0, 1.0));
            float depth = max(0.0, sweEta - worldY) * edge;
            float poreSat = pow(1.0 + pow(max(0.0, worldY - poreEta) / 0.110, 2.55), -0.6078) * edge;
            float filmSat = pow(1.0 + pow(max(0.0, worldY - filmEta) / 0.024, 2.65), -0.6226) * edge;
            return vec4(depth, raw.g * edge, poreSat, filmSat);
        }

        vec4 sampleShoreFlow(vec2 xz) {
            if (uHasCoastalSwash != 1) return vec4(0.5, 0.5, 0.0, 0.0);
            vec2 uv = vec2((xz.x + 96.0) / 192.0, (xz.y + 80.0) / 136.0);
            if (uv.x < 0.02 || uv.x > 0.98 || uv.y < 0.02 || uv.y > 0.98) return vec4(0.5, 0.5, 0.0, 0.0);
            float edge = smoothstep(0.02, 0.08, uv.x) * (1.0 - smoothstep(0.92, 0.98, uv.x))
                       * smoothstep(0.02, 0.08, uv.y) * (1.0 - smoothstep(0.92, 0.98, uv.y));
            vec4 raw = texture(uSwashFlowTex, uv);
            return vec4(mix(vec2(0.5), raw.rg, edge), raw.b * edge, raw.a * edge);
        }

        void main() {
            if (uClipMode == 1 && vWorldPos.y < -0.08) discard;

            vec3 N = normalize(vNormal);
            if (uPatternType == 14 && !gl_FrontFacing) {
                N = -N;
            }
            vec3 sunDir = normalize(uSunDir);
            vec3 L = getCelestialLightDir(sunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            vec3 H = normalize(L + V);
            vec2 windDir = (length(uWindDir) > 0.001) ? normalize(uWindDir) : vec2(0.0, 1.0);

            if (uPatternType == 7) {
                fragColor = vec4(uColor.rgb, uColor.a);
                return;
            }

            vec3 base = uColor.rgb;
            float specPow = 36.0;
            float specStr = 0.38;

            if (uPatternType == 1) {
                float stripe = step(0.0, sin(vLocalPos.y * 10.5));
                base = mix(uColor.rgb, uAccentColor, stripe);
            } else if (uPatternType == 2) {
                float plank = smoothstep(0.04, 0.12, abs(fract(vLocalPos.y * 3.0 + 0.5) - 0.5));
                float border = step(0.41, max(abs(vLocalPos.x), abs(vLocalPos.z)));
                base = mix(uAccentColor, uColor.rgb * (0.82 + 0.18 * plank), 1.0 - border * 0.55);
            } else if (uPatternType == 3) {
                // Overhauled Patrol Cruiser hull: dark marine antifouling bottom + crisp navy boot-stripe + bright gelcoat white + planked teak cockpit/foredeck
                float bootStripe = smoothstep(0.02, 0.06, vLocalPos.y) * (1.0 - smoothstep(0.11, 0.15, vLocalPos.y));
                float sheerAccent = smoothstep(0.38, 0.42, vLocalPos.y) * (1.0 - smoothstep(0.45, 0.49, vLocalPos.y)) * (1.0 - smoothstep(0.65, 0.82, N.y));
                float teakMask = smoothstep(0.76, 0.92, N.y) * smoothstep(0.16, 0.23, vLocalPos.y);
                float plankSeam = smoothstep(0.06, 0.18, abs(fract(vLocalPos.x * 8.5 + 0.5) - 0.5));
                vec3 teakCol = mix(vec3(0.42, 0.28, 0.14), vec3(0.76, 0.57, 0.35), 0.35 + 0.65 * plankSeam);
                vec3 hullCol = mix(vec3(0.05, 0.13, 0.24), uColor.rgb, smoothstep(0.01, 0.06, vLocalPos.y));
                hullCol = mix(hullCol, uAccentColor, max(bootStripe, sheerAccent * 0.72));
                base = mix(hullCol, teakCol, teakMask * 0.90);
                specPow = mix(84.0, 28.0, teakMask);
                specStr = mix(0.62, 0.22, teakMask);
            } else if (uPatternType == 4) {
                float c1 = abs(sin(vWorldPos.x * 2.4 + uTime * 1.4) * cos(vWorldPos.z * 2.4 - uTime * 1.1));
                float c2 = abs(sin(vWorldPos.x * 3.1 - uTime * 1.1) * cos(vWorldPos.z * 2.9 + uTime * 1.6));
                float caust = pow(clamp(1.0 - c1 * c2, 0.0001, 1.0), 4.0);
                base = base + vec3(0.16, 0.46, 0.58) * caust * 0.65;
            } else if (uPatternType == 5) {
                // Glossy marine pilot cabin / fighter-jet canopy / bridge glazing with sky reflection
                float isFullGlassMesh = 1.0 - smoothstep(0.25, 0.45, uColor.r);
                float cabinWindowBand = smoothstep(0.22, 0.27, vLocalPos.y) * (1.0 - smoothstep(0.66, 0.72, vLocalPos.y)) * step(N.y, 0.68);
                float windowBand = max(cabinWindowBand, isFullGlassMesh);
                vec3 skyRefl = computeAtmosphereSky(reflect(-V, N), sunDir, uStormFactor, uAtmosphereHaze, uTime, true);
                vec3 glassCol = mix(vec3(0.04, 0.09, 0.16), skyRefl, 0.60);
                base = mix(uColor.rgb, glassCol, windowBand);
                specPow = mix(54.0, 165.0, windowBand);
                specStr = mix(0.42, 1.08, windowBand);
            } else if (uPatternType == 6) {
                // Stratified coastal volcanic basalt boulder with SWE overtopping cascades, gravity-projected rivulets & glossy wet splash zone
                float grain = fbm2(vWorldPos.xz * 2.1 + vec2(vWorldPos.y * 1.6));
                float strata = sin(vWorldPos.y * 11.0 + grain * 4.2) * 0.5 + 0.5;
                float crevice = valueNoise(vWorldPos.xz * 7.5 + vWorldPos.y * 5.0);
                vec4 sw = sampleShoreSwash(vWorldPos.xz, vWorldPos.y);
                vec4 fl = sampleShoreFlow(vWorldPos.xz);
                float sweDepth = sw.r;
                float overtopSheet = fl.b;
                float sheet = clamp(max(smoothstep(0.02, 0.25, sweDepth), max(sw.a, overtopSheet)), 0.0, 1.0);
                float drying = sw.b;
                float lowerFace = 1.0 - smoothstep(0.38, 0.85, N.y);
                float nearWater = 1.0 - smoothstep(-0.02, 0.85 + overtopSheet * 1.10, vWorldPos.y);
                float submerged = 1.0 - smoothstep(-0.40, 0.02, vWorldPos.y);
                float wetBase = clamp(max(submerged, max(overtopSheet * 1.15, max(sheet, drying) * lowerFace * (0.30 + 0.70 * nearWater))), 0.0, 1.0);
                float moss = smoothstep(0.58, 0.88, N.y) * smoothstep(0.45, 1.25, vWorldPos.y) * (1.0 - wetBase);
                vec3 basalt = mix(uColor.rgb * 0.62, uColor.rgb * 1.08, strata * 0.65 + crevice * 0.35);
                base = mix(basalt, uAccentColor, moss * 0.60);
                base *= mix(1.0, mix(0.56, 0.38, sheet), wetBase);

                // Gravity-projected downslope cascading water streams & foamy rivulets running off overtopped boulder domes
                float cascadeDrive = clamp(overtopSheet * 1.35 + sw.a * lowerFace * nearWater * 0.65, 0.0, 1.0);
                if (cascadeDrive > 0.02 && vWorldPos.y > -0.05) {
                    vec3 gParallel = normalize(vec3(0.0, -1.0, 0.0) - N * (-N.y) + vec3(0.0, -0.001, 0.0));
                    float slopeFlow = sqrt(max(1.0 - N.y * N.y, 0.0));
                    float downCoord = dot(vWorldPos, gParallel);
                    float azimuth = atan(N.z, N.x + 1e-4);
                    vec2 rivUv = vec2(azimuth * 2.8 + grain * 1.4, downCoord * 1.75 - uTime * (1.9 + overtopSheet * 2.6));
                    float rivWave = valueNoise(rivUv * vec2(2.6, 1.2)) * 0.60 + valueNoise(rivUv * vec2(5.8, 2.4) + vec2(3.1, 1.7)) * 0.40;
                    float rivulet = smoothstep(0.50, 0.80, rivWave) * cascadeDrive * (0.30 + 0.70 * slopeFlow);
                    float froth = smoothstep(0.64, 0.88, rivWave) * overtopSheet * (0.45 + 0.55 * slopeFlow);
                    base = mix(base, vec3(0.76, 0.88, 0.92), clamp(froth * 0.62 + rivulet * 0.16, 0.0, 0.72));
                    sheet = max(sheet, clamp(rivulet * 1.15 + overtopSheet * 0.85, 0.0, 1.0));
                    wetBase = max(wetBase, clamp(cascadeDrive * 0.95, 0.0, 1.0));
                }

                specPow = mix(24.0, mix(46.0, 148.0, sheet), wetBase);
                specStr = mix(0.16, mix(0.28, 0.84, sheet), wetBase);
            } else if (uPatternType == 8) {
                // Commercial 41.5m Container Freighter steel hull: copper-red antifouling, crisp white boot-stripe, deep navy freeboard, utility steel deck
                float aboveWaterline = smoothstep(0.36, 0.46, vLocalPos.y);
                float bootStripe = smoothstep(0.38, 0.44, vLocalPos.y) * (1.0 - smoothstep(0.54, 0.62, vLocalPos.y));
                float deckMask = smoothstep(0.76, 0.90, N.y) * smoothstep(2.68, 2.84, vLocalPos.y);
                float plateMod = 0.94 + 0.06 * sin(vLocalPos.z * 1.35);
                vec3 hullCol = mix(uAccentColor, uColor.rgb, aboveWaterline) * plateMod;
                hullCol = mix(hullCol, vec3(0.95, 0.96, 0.98), bootStripe);
                base = mix(hullCol, vec3(0.44, 0.47, 0.50), deckMask * 0.92);
                specPow = mix(34.0, 18.0, deckMask);
                specStr = mix(0.32, 0.16, deckMask);
            } else if (uPatternType == 9) {
                // 16.6m Luxury Superyacht pearl-white finish with dark mirrored ribbon glass on Tier 1/3 & open glazed Tier 2 Upper Bridge
                float hullBoot = smoothstep(0.20, 0.27, vLocalPos.y) * (1.0 - smoothstep(0.36, 0.43, vLocalPos.y));
                float hullWindows = smoothstep(0.84, 0.92, vLocalPos.y) * (1.0 - smoothstep(1.24, 1.32, vLocalPos.y)) *
                    smoothstep(-5.4, -4.2, vLocalPos.z) * (1.0 - smoothstep(4.0, 5.2, vLocalPos.z)) * step(N.y, 0.55);
                float mainGlass = smoothstep(1.94, 2.04, vLocalPos.y) * (1.0 - smoothstep(2.66, 2.76, vLocalPos.y)) * step(N.y, 0.58);
                float bridgeGlass = smoothstep(4.36, 4.44, vLocalPos.y) * (1.0 - smoothstep(4.84, 4.92, vLocalPos.y)) * step(N.y, 0.58);
                float glassBand = max(hullWindows * 0.92, max(mainGlass, bridgeGlass));
                float teakMask = smoothstep(0.78, 0.93, N.y) * (1.0 - smoothstep(1.88, 2.08, vLocalPos.y)) * smoothstep(0.52, 0.70, vLocalPos.y);
                float plankSeam = smoothstep(0.06, 0.18, abs(fract(vLocalPos.x * 4.5 + 0.5) - 0.5));
                vec3 teakCol = mix(vec3(0.46, 0.32, 0.18), vec3(0.78, 0.60, 0.38), 0.35 + 0.65 * plankSeam);
                vec3 skyRefl = computeAtmosphereSky(reflect(-V, N), sunDir, uStormFactor, uAtmosphereHaze, uTime, true);
                vec3 glassCol = mix(vec3(0.03, 0.06, 0.11), skyRefl, 0.62);
                vec3 pearlHull = mix(vec3(0.06, 0.14, 0.24), uColor.rgb, smoothstep(0.18, 0.28, vLocalPos.y));
                pearlHull = mix(pearlHull, uAccentColor, hullBoot);
                pearlHull = mix(pearlHull, teakCol, teakMask * 0.92);
                base = mix(pearlHull, glassCol, glassBand);
                specPow = mix(92.0, 180.0, glassBand);
                specStr = mix(0.68, 1.15, glassBand);
            } else if (uPatternType == 10) {
                // Corrugated 40-ft ISO steel shipping container ribs + structural corner frame seams
                float rib = 0.85 + 0.15 * sin(vLocalPos.z * 14.0 + vLocalPos.x * 14.0);
                float seamZ = smoothstep(0.025, 0.07, abs(fract(vLocalPos.z * 0.394) - 0.5));
                float seamY = smoothstep(0.025, 0.07, abs(fract(vLocalPos.y * 1.00) - 0.5));
                base = uColor.rgb * rib * (0.76 + 0.24 * seamZ * seamY);
                specPow = 26.0;
                specStr = 0.26;
            } else if (uPatternType == 11) {
                // Compact 3.1m Unlimited Racing Hydroplane glossy race livery + carbon-fiber inner tunnel & nose stripe
                float carbonUnder = (1.0 - smoothstep(0.015, 0.07, vLocalPos.y)) +
                    (1.0 - smoothstep(0.28, 0.37, abs(vLocalPos.x))) * (1.0 - smoothstep(0.07, 0.13, vLocalPos.y));
                float raceStripe = smoothstep(0.10, 0.13, abs(vLocalPos.x)) * (1.0 - smoothstep(0.20, 0.23, abs(vLocalPos.x))) *
                    smoothstep(0.13, 0.18, vLocalPos.y);
                vec3 bodyCol = mix(uColor.rgb, uAccentColor, raceStripe);
                base = mix(bodyCol, vec3(0.09, 0.10, 0.12), clamp(carbonUnder, 0.0, 1.0));
                specPow = 128.0;
                specStr = 0.86;
            } else if (uPatternType == 12) {
                // Backlit marine chartplotter / ECDIS / digital telemetry display inside helm console
                vec2 pUv = vLocalPos.xz * 7.5 + vec2(vLocalPos.y * 9.0, vLocalPos.x * 5.0);
                float grid = smoothstep(0.86, 0.96, max(abs(sin(pUv.x * 3.1416)), abs(sin(pUv.y * 3.1416))));
                float sweep = 0.5 + 0.5 * sin(uTime * 2.4 + vLocalPos.x * 16.0 - vLocalPos.y * 12.0);
                float bezel = step(0.88, max(abs(N.y), abs(N.x * 0.35)));
                vec3 screenCol = mix(uAccentColor * 0.24, uColor.rgb, grid * 0.58 + sweep * 0.34);
                screenCol = mix(screenCol, vec3(0.96, 0.68, 0.20), smoothstep(0.76, 0.96, sin(vLocalPos.x * 28.0 + 1.1)) * 0.42);
                vec3 litDisplay = mix(screenCol * 1.24, vec3(0.08, 0.10, 0.13), bezel * 0.72);
                fragColor = vec4(acesToneMap(litDisplay), 1.0);
                return;
            } else if (uPatternType == 13) {
                // Interior walnut/teak console trim & stitched marine upholstery
                float grain = sin(vLocalPos.z * 26.0 + fbm2(vLocalPos.xz * 8.0) * 3.5) * 0.5 + 0.5;
                base = mix(uColor.rgb * 0.86, uAccentColor * (0.90 + 0.16 * grain), 0.36);
                specPow = 32.0;
                specStr = 0.24;
            } else if (uPatternType == 14) {
                // Two-way transparent marine glazing: light sea-green tint + natural Fresnel sky/sun reflections
                float cosTheta = clamp(dot(N, V), 0.0, 1.0);
                float schlick = 0.04 + 0.96 * pow(1.0 - cosTheta, 3.6);
                vec3 skyRefl = computeAtmosphereSky(reflect(-V, N), sunDir, uStormFactor, uAtmosphereHaze, uTime, true);
                float cloudVisGlass = sampleCloudShadow(
                    vWorldPos, sunDir, uCloudType, uCloudCoverage, uCloudAltitude,
                    windDir, uWindSpeed, uTime, uStormFactor, uCloudShadowsEnabled, uCloudVolTex
                );
                vec3 sunColGlass = getCelestialLightColor(sunDir, uStormFactor);
                float glassSpec = pow(max(dot(N, H), 0.0001), 220.0) * 1.65 * cloudVisGlass;
                vec3 tintedGlass = uColor.rgb * (0.28 + 0.34 * getDayFactor(sunDir));
                vec3 glassCol = mix(tintedGlass, skyRefl, clamp(schlick * 1.18, 0.14, 0.92)) + sunColGlass * glassSpec;
                float glassAlpha = clamp(mix(uColor.a, 0.62, schlick) + glassSpec * 0.35, 0.12, 0.72);
                fragColor = vec4(acesToneMap(glassCol * 1.08), glassAlpha);
                return;
            } else if (uPatternType == 15) {
                // Weathered tropical timber pier planks & submerged barnacle-darkened pilings with draining wave run-down streams
                float grain = fbm2(vec2(vWorldPos.x * 4.5 + vWorldPos.y * 1.2, vWorldPos.z * 2.2));
                float woodFiber = sin(vWorldPos.x * 22.0 + grain * 5.0) * 0.5 + 0.5;
                vec3 dryWood = mix(uColor.rgb * 0.78, uAccentColor * 1.05, woodFiber * 0.55 + grain * 0.45);
                vec4 sw = sampleShoreSwash(vWorldPos.xz, vWorldPos.y);
                vec4 fl = sampleShoreFlow(vWorldPos.xz);
                float sweDepth = sw.r;
                float overtopSheet = fl.b;
                float sheet = clamp(max(smoothstep(0.02, 0.25, sweDepth), max(sw.a, overtopSheet)), 0.0, 1.0);
                float drying = sw.b;
                float piling = 1.0 - smoothstep(0.42, 0.80, N.y);
                float deck = smoothstep(0.72, 0.92, N.y);
                float submerged = 1.0 - smoothstep(-0.55, 0.02, vWorldPos.y);
                float splash = (1.0 - smoothstep(0.02, 0.55 + overtopSheet * 0.75, vWorldPos.y)) * piling;
                // Keep swash moisture on the wet splash/run-down zone of the pilings while keeping top deck dry
                float recede = max(sheet, drying) * (1.0 - smoothstep(0.14, 0.85 + overtopSheet * 0.65, vWorldPos.y)) * piling;
                float pilingWet = clamp(max(max(submerged, splash), recede), 0.0, 1.0);
                float deckSplash = sheet * (1.0 - deck) * (1.0 - smoothstep(0.20, 0.85, vWorldPos.y));
                float wetWaterline = clamp(max(pilingWet, deckSplash), 0.0, 1.0);
                float barnacleBand = (1.0 - smoothstep(-0.85, 0.15, vWorldPos.y)) * smoothstep(0.45, 0.78, valueNoise(vWorldPos.xz * 14.0 + vWorldPos.y * 8.0));
                base = mix(dryWood, dryWood * vec3(0.40, 0.44, 0.40), wetWaterline * mix(0.55, 0.88, max(sheet, submerged)));
                base = mix(base, vec3(0.22, 0.28, 0.20), barnacleBand * 0.55);

                // Gravity-projected vertical run-down streams on splashed pier pilings
                float pilingCascade = piling * clamp(overtopSheet * 1.25 + sw.a * 0.55, 0.0, 1.0) * (1.0 - smoothstep(0.05, 1.15, vWorldPos.y));
                if (pilingCascade > 0.02 && vWorldPos.y > -0.05) {
                    vec3 gParallel = normalize(vec3(0.0, -1.0, 0.0) - N * (-N.y) + vec3(0.0, -0.001, 0.0));
                    float downCoord = dot(vWorldPos, gParallel);
                    float azimuth = atan(N.z, N.x + 1e-4);
                    float drip = valueNoise(vec2(azimuth * 3.5, downCoord * 2.1 - uTime * 2.4));
                    float dripStreak = smoothstep(0.54, 0.84, drip) * pilingCascade;
                    base = mix(base, vec3(0.76, 0.86, 0.90), dripStreak * 0.38);
                    sheet = max(sheet, dripStreak);
                }

                specPow = mix(22.0, mix(42.0, 132.0, max(sheet, submerged)), wetWaterline);
                specStr = mix(0.16, mix(0.26, 0.72, max(sheet, submerged)), wetWaterline);
            } else if (uPatternType == 16) {
                // Iridescent schooling tropical reef fish scales with bright dorsal stripe
                float scaleShimmer = 0.86 + 0.14 * sin(vLocalPos.z * 34.0 + vLocalPos.y * 18.0);
                float belly = 1.0 - smoothstep(-0.08, 0.12, vLocalPos.y);
                base = mix(uColor.rgb * scaleShimmer, vec3(0.92, 0.96, 0.98), belly * 0.48);
                specPow = 110.0;
                specStr = 0.72;
            }

            // Dark waterline stain on hull paint. Not a wet-hull shader.
            if (uPatternType == 3 || uPatternType == 8 || uPatternType == 9 || uPatternType == 11) {
                float seaY = (textureLod(uDispTex0, vWorldPos.xz / max(uTileL0, 1.0), 0.0).g * 2.0 - 1.0) * 3.2;
                float above = vWorldPos.y - seaY;
                float stain = smoothstep(-0.16, 0.02, above) * (1.0 - smoothstep(0.06, 0.34, above));
                stain *= 1.0 - smoothstep(0.58, 0.86, N.y);
                base = mix(base, base * vec3(0.42, 0.50, 0.48), stain * 0.82);
                specPow = mix(specPow, 110.0, stain * 0.45);
                specStr = mix(specStr, max(specStr, 0.62), stain * 0.5);
            }

            float cloudVis = sampleCloudShadow(
                vWorldPos, sunDir, uCloudType, uCloudCoverage, uCloudAltitude,
                windDir, uWindSpeed, uTime, uStormFactor, uCloudShadowsEnabled, uCloudVolTex
            );
            float sunShadowRaw = sampleSunShadowRaw(vWorldPos, N, L);
            float directSunVis = cloudVis * mix(0.26, 1.0, sunShadowRaw);
            vec3 sunLightCol = getCelestialLightColor(sunDir, uStormFactor);
            float NdotL = max(dot(N, L), 0.0);
            float NdotV = max(dot(N, V), 0.001);
            float NdotH = max(dot(N, H), 0.0);
            float VdotH = max(dot(V, H), 0.0);
            float hemi = N.y * 0.5 + 0.5;
            vec3 ambient = getCelestialAmbient(sunDir, uStormFactor, hemi);

            // Cook-Torrance GGX PBR microfacet shading (derived seamlessly from per-material gloss & specStr)
            float roughness = clamp(sqrt(2.0 / (specPow + 2.0)), 0.10, 0.88);
            float a = roughness * roughness;
            float a2 = a * a;
            float dDenom = NdotH * NdotH * (a2 - 1.0) + 1.0;
            float ggxD = a2 / max(3.14159265 * dDenom * dDenom, 0.0002);
            float k = (roughness + 1.0) * (roughness + 1.0) * 0.125;
            float gV = NdotV / max(NdotV * (1.0 - k) + k, 0.001);
            float gL = NdotL / max(NdotL * (1.0 - k) + k, 0.001);
            float f0Val = clamp(0.03 + specStr * 0.06, 0.03, 0.16);
            float fresnelH = f0Val + (1.0 - f0Val) * pow(max(1.0 - VdotH, 0.0001), 5.0);
            float ggxSpec = clamp((ggxD * gV * gL * fresnelH) / max(4.0 * NdotV * max(NdotL, 0.001), 0.01), 0.0, 4.5);
            float fresnel = pow(max(1.0 - NdotV, 0.0001), 3.4);

            // Subtle grazing sky IBL reflection on glossy hulls, wet rock, and reef fish
            vec3 envRefl = computeAtmosphereSky(reflect(-V, N), sunDir, uStormFactor, uAtmosphereHaze, uTime, false);
            float envWeight = fresnel * (1.0 - roughness * 0.85) * specStr * 0.34;
            vec3 col = base * (ambient + sunLightCol * NdotL * 0.94 * directSunVis)
                + sunLightCol * ggxSpec * NdotL * cloudVis * sunShadowRaw * (0.75 + specStr * 0.65)
                + envRefl * envWeight;

            // Live 3D FFT-warped RGB Chromatic Voronoi Caustics projected onto submerged hulls, pier pilings, boulders, buoys & fish!
            if (uPatternType != 4 && vWorldPos.y < 0.04) {
                float subDepth = max(0.0, -vWorldPos.y);
                if (uCausticIntensity > 0.01) {
                    vec4 surfN = texture(uNormTex0, vWorldPos.xz / max(uTileL0, 1.0));
                    vec2 surfSlope = (surfN.rg * 2.0 - 1.0) * 1.45;
                    vec2 caustUv = vWorldPos.xz * 0.62 + vWorldPos.y * 0.18 + L.xz * subDepth * 0.28 + surfSlope * clamp(subDepth * 0.22, 0.05, 0.95);
                    vec2 disp = vec2(0.034, 0.017);
                    vec3 cRgb = vec3(
                        causticPattern(caustUv + disp, uTime * 1.08),
                        causticPattern(caustUv, uTime * 1.08),
                        causticPattern(caustUv - disp, uTime * 1.08)
                    );
                    float topFacing = clamp(N.y * 0.55 + 0.55, 0.15, 1.0);
                    float depthFade = exp(-subDepth * (0.28 / max(uWaterClarity, 0.22)));
                    float caustDay = getDayFactor(sunDir);
                    float caustVis = mix(0.04, 1.0, caustDay * caustDay) * (1.0 - smoothstep(30.0, 180.0, length(vWorldPos - uCamPos)));
                    col += cRgb * sunLightCol * uCausticIntensity * depthFade * topFacing * cloudVis * mix(0.18, 1.0, sunShadowRaw) * 0.32 * caustVis;
                }

                // Underwater Beer-Lambert body tint (gentler when camera itself is submerged so underwater hulls & fish shine!)
                float attenRate = (uCameraUnderwater == 1) ? 0.38 : 1.50;
                float subAtten = exp(-subDepth * attenRate);
                col = mix(vec3(0.008, 0.12, 0.24) * mix(0.24, 1.0, getDayFactor(sunDir)), col, clamp(subAtten, 0.0, 1.0));
            }

            if (uCameraUnderwater == 1 && uPatternType != 4) {
                float camDist = length(vWorldPos - uCamPos);
                float uFog = 1.0 - exp(-camDist * (0.072 / max(uWaterClarity, 0.24)));
                vec3 underFogCol = mix(vec3(0.008, 0.14, 0.26), vec3(0.015, 0.28, 0.38), clamp(uWaterClarity * 0.85, 0.0, 1.0));
                col = mix(col, underFogCol, clamp(uFog, 0.0, 0.95));
            }

            if (uColor.a < 0.95) {
                col += vec3(0.45, 0.80, 0.98) * fresnel * 0.65;
            }
            fragColor = vec4(acesToneMap(col * 1.12), uColor.a);
        }
    """

    const val PBF_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNormal;
        layout(location = 2) in vec4 aInstancePosFoam;

        uniform mat4 uViewProj;
        uniform float uParticleRadius;

        out vec3 vWorldPos;
        out vec3 vNormal;
        out float vFoam;
        out float vHeight;

        void main() {
            float r = uParticleRadius * (1.0 + aInstancePosFoam.w * 0.14);
            vec3 world = aInstancePosFoam.xyz + aPos * r;
            vWorldPos = world;
            vNormal = normalize(aNormal);
            vFoam = aInstancePosFoam.w;
            vHeight = aInstancePosFoam.y;
            gl_Position = uViewProj * vec4(world, 1.0);
        }
    """

    const val PBF_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec3 vWorldPos;
        in vec3 vNormal;
        in float vFoam;
        in float vHeight;
        out vec4 fragColor;

        uniform vec3 uCamPos;
        uniform vec3 uSunDir;

        void main() {
            vec3 N = normalize(vNormal);
            vec3 L = normalize(uSunDir);
            vec3 V = normalize(uCamPos - vWorldPos);
            vec3 H = normalize(L + V);

            float diff = max(dot(N, L), 0.0);
            float fresnel = pow(max(1.0 - max(dot(N, V), 0.0), 0.0001), 3.0);
            float spec = pow(max(dot(N, H), 0.0001), 64.0);

            vec3 deepAqua = vec3(0.03, 0.34, 0.64);
            vec3 shallowCyan = vec3(0.16, 0.78, 0.88);
            vec3 fluidBase = mix(deepAqua, shallowCyan, clamp(vHeight / 2.6, 0.0, 1.0));
            vec3 foamWhite = vec3(0.92, 0.98, 1.0);

            vec3 albedo = mix(fluidBase, foamWhite, smoothstep(0.18, 0.82, vFoam));
            vec3 col = albedo * (0.42 + 0.65 * diff) + vec3(0.55, 0.90, 1.0) * fresnel * 0.42 + vec3(1.0) * spec * 0.85;
            fragColor = vec4(col, 0.90);
        }
    """
}

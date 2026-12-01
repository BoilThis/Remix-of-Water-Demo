package com.example.engine.gl

/**
 * Modular GLSL #version 300 es shader suite for underwater volumetric god rays & lens droplets
 * and Screen-Space Fluid Rendering (SSFR) for the 3D Particle Tank.
 *
 * Every shader explicitly declares `precision highp float; precision highp int;`
 * for strict Adreno/Mali GPU portability.
 */
object FluidPostShaders {

    fun allShaderSources(): List<Pair<String, String>> = listOf(
        "POST_QUAD_VERT" to POST_QUAD_VERT,
        "SCENE_COPY_FRAG" to SCENE_COPY_FRAG,
        "BLOOM_EXTRACT_FRAG" to BLOOM_EXTRACT_FRAG,
        "BLOOM_BLUR_FRAG" to BLOOM_BLUR_FRAG,
        "BLOOM_COMPOSITE_FRAG" to BLOOM_COMPOSITE_FRAG,
        "CREPUSCULAR_RAYS_FRAG" to CREPUSCULAR_RAYS_FRAG,
        "CREPUSCULAR_ADD_FRAG" to CREPUSCULAR_ADD_FRAG,
        "UNDERWATER_POST_FRAG" to UNDERWATER_POST_FRAG,
        "SSFR_DEPTH_VERT" to SSFR_DEPTH_VERT,
        "SSFR_DEPTH_FRAG" to SSFR_DEPTH_FRAG,
        "SSFR_BLUR_FRAG" to SSFR_BLUR_FRAG,
        "SSFR_COMPOSITE_FRAG" to SSFR_COMPOSITE_FRAG
    )

    const val POST_QUAD_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec2 aPos;
        out vec2 vUv;
        void main() {
            vUv = aPos * 0.5 + 0.5;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """

    /**
     * Copies the full-resolution Scene Refraction FBO color + exact 24-bit hardware depth
     * into the default display framebuffer without depth-stencil format blit conflicts.
     */
    const val SCENE_COPY_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uSceneColorTex;
        uniform sampler2D uSceneDepthTex;

        void main() {
            gl_FragDepth = texture(uSceneDepthTex, vUv).r;
            fragColor = vec4(texture(uSceneColorTex, vUv).rgb, 1.0);
        }
    """

    /**
     * Quarter-resolution bright-pass threshold isolating radiant GGX sun-path sparkles,
     * golden horizon sun glare, and sunlit volumetric spray highlights for cinematic HDR bloom.
     */
    const val BLOOM_EXTRACT_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uMainColorTex;
        uniform float uThreshold;
        uniform vec2 uTexelSize;

        void main() {
            // 4-tap box downsample eliminates single-pixel sparkle flicker while preserving crisp sun glint
            vec3 c0 = texture(uMainColorTex, vUv + vec2(-0.5, -0.5) * uTexelSize).rgb;
            vec3 c1 = texture(uMainColorTex, vUv + vec2( 0.5, -0.5) * uTexelSize).rgb;
            vec3 c2 = texture(uMainColorTex, vUv + vec2(-0.5,  0.5) * uTexelSize).rgb;
            vec3 c3 = texture(uMainColorTex, vUv + vec2( 0.5,  0.5) * uTexelSize).rgb;
            vec3 col = (c0 + c1 + c2 + c3) * 0.25;

            float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
            float soft = smoothstep(uThreshold - 0.14, uThreshold + 0.16, lum);
            // Boost peak luminance slightly so dazzling sun glitter blooms into a silky halo
            vec3 bright = col * soft * (0.65 + 0.95 * max(lum - uThreshold, 0.0));
            fragColor = vec4(bright, 1.0);
        }
    """

    /**
     * 9-tap separable Gaussian bloom blur at quarter resolution.
     */
    const val BLOOM_BLUR_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uSourceTex;
        uniform vec2 uBlurStep;

        void main() {
            vec3 sum = texture(uSourceTex, vUv).rgb * 0.227027;
            sum += texture(uSourceTex, vUv + uBlurStep * 1.384615).rgb * 0.316216;
            sum += texture(uSourceTex, vUv - uBlurStep * 1.384615).rgb * 0.316216;
            sum += texture(uSourceTex, vUv + uBlurStep * 3.230769).rgb * 0.070270;
            sum += texture(uSourceTex, vUv - uBlurStep * 3.230769).rgb * 0.070270;
            fragColor = vec4(sum, 1.0);
        }
    """

    /**
     * Final display composite blending the main rendered scene with soft HDR sun-glitter bloom.
     */
    const val BLOOM_COMPOSITE_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uMainColorTex;
        uniform sampler2D uBloomTex;
        uniform float uBloomIntensity;
        uniform vec3 uBloomTint;

        void main() {
            vec3 base = texture(uMainColorTex, vUv).rgb;
            vec3 bloom = texture(uBloomTex, vUv).rgb * uBloomTint * uBloomIntensity;
            // Soft screen-like rolloff preserves crisp whites without harsh clipping
            vec3 outCol = base + bloom * (1.0 - base * 0.42);
            fragColor = vec4(clamp(outCol, 0.0, 1.0), 1.0);
        }
    """

    /**
     * Quarter-resolution screen-space radial volumetric crepuscular sunbeams (god rays)
     * streaming through cloud gaps and behind coastal cliffs, palms, and vessel hulls.
     */
    const val CREPUSCULAR_RAYS_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uMainColorTex;
        uniform sampler2D uSceneDepthTex;
        uniform int uHasDepth;
        uniform vec2 uSunScreenPos;
        uniform float uSunInFront;
        uniform float uSunElev;
        uniform float uHaze;
        uniform float uCloudCoverage;
        uniform float uStormFactor;
        uniform vec3 uRayTint;

        void main() {
            float elevVis = smoothstep(-0.08, 0.14, uSunElev);
            float stormFade = 1.0 - uStormFactor * 0.72;
            float baseWeight = uSunInFront * elevVis * stormFade * clamp(uHaze, 0.0, 1.0);
            if (baseWeight <= 0.01) {
                fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }

            vec2 toPixel = vUv - uSunScreenPos;
            float sunDist = length(toPixel);
            vec2 deltaUv = toPixel * (0.90 / 20.0);
            float dither = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
            vec2 coord = vUv - deltaUv * (0.25 + 0.50 * dither);

            float decay = 1.0;
            vec3 accum = vec3(0.0);
            for (int i = 0; i < 20; i++) {
                coord -= deltaUv;
                float edgeW = smoothstep(0.0, 0.04, coord.x) * (1.0 - smoothstep(0.96, 1.0, coord.x))
                    * smoothstep(0.0, 0.04, coord.y) * (1.0 - smoothstep(0.96, 1.0, coord.y));
                vec2 safeCoord = clamp(coord, vec2(0.001), vec2(0.999));
                vec3 sampleCol = texture(uMainColorTex, safeCoord).rgb;
                float lum = dot(sampleCol, vec3(0.2126, 0.7152, 0.0722));
                float skyOcc = 1.0;
                if (uHasDepth == 1) {
                    float depthVal = texture(uSceneDepthTex, safeCoord).r;
                    skyOcc = smoothstep(0.995, 0.9996, depthVal);
                }
                // Highlight bright sunlit sky breaks while blocking dense cloud undersides & terrain
                float emitter = smoothstep(0.50, 0.94, lum) * skyOcc * edgeW;
                accum += sampleCol * emitter * decay;
                decay *= 0.92;
            }

            float radialFalloff = exp(-sunDist * 1.55);
            float cloudBeamFocus = 0.30 + 0.70 * smoothstep(0.08, 0.55, uCloudCoverage);
            vec3 shafts = (accum / 20.0) * uRayTint * baseWeight * radialFalloff * cloudBeamFocus * 0.52;
            fragColor = vec4(clamp(shafts, 0.0, 0.85), 1.0);
        }
    """

    /**
     * Additive pass compositing quarter-res crepuscular god rays into targets.mainFbo.
     */
    const val CREPUSCULAR_ADD_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uSourceTex;
        uniform float uIntensity;

        void main() {
            vec3 rays = texture(uSourceTex, vUv).rgb * uIntensity;
            fragColor = vec4(rays, 1.0);
        }
    """

    /**
     * Fullscreen underwater post-processing pass:
     * - Volumetric animated sun shafts (god rays) when submerged
     * - Deep turquoise underwater depth tint & floating marine motes
     * - Organic lens waterline meniscus in Split Waterline mode
     * - Refracting dripping water droplets sliding down the lens after surfacing
     */
    val UNDERWATER_POST_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2DShadow;
        in vec2 vUv;
        out vec4 fragColor;

        uniform float uTime;
        uniform float uSubmergedAmount;   // 0 = dry, 1 = fully underwater
        uniform float uSplitLineY;        // [0..1] screen-space waterline height when in split view
        uniform float uSplitActive;       // 1 = split waterline view active
        uniform float uLensWetness;       // 1 -> 0 decaying after surfacing
        uniform float uGodRaysIntensity;
        uniform float uWaterClarity;
        uniform float uStormFactor;
        uniform vec2 uSunScreenPos;
        uniform mat4 uInvViewProj;
        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform sampler2D uNormTex0;
        uniform float uTileL0;
        uniform sampler2DShadow uShadowMap;
        uniform mat4 uLightViewProj;
        uniform int uHasShadowMap;
        uniform int uRaySteps;

        ${ShaderLibrary.GLSL_NOISE_COMMON}

        float evalShadowPoint(vec3 worldPos) {
            if (uHasShadowMap == 0) return 1.0;
            vec4 lc = uLightViewProj * vec4(worldPos, 1.0);
            vec3 proj = (lc.xyz / max(lc.w, 0.0001)) * 0.5 + 0.5;
            if (proj.x <= 0.002 || proj.x >= 0.998 || proj.y <= 0.002 || proj.y >= 0.998 || proj.z >= 0.999) {
                return 1.0;
            }
            float vis = texture(uShadowMap, vec3(proj.xy, proj.z - 0.0022));
            return mix(0.08, 1.0, vis);
        }

        void main() {
            vec3 addCol = vec3(0.0);
            float tintAlpha = 0.0;
            vec3 tintCol = vec3(0.02, 0.24, 0.34);

            // Wave-shaped dynamic meniscus when straddling the waterline
            float waveLine = uSplitLineY
                + 0.018 * sin(vUv.x * 11.0 + uTime * 2.6)
                + 0.009 * cos(vUv.x * 23.0 - uTime * 3.8);

            float belowMask = 0.0;
            if (uSplitActive > 0.5) {
                belowMask = 1.0 - smoothstep(waveLine - 0.012, waveLine + 0.012, vUv.y);
                // Glossy bright meniscus rim right along the air/water lens intersection
                float meniscus = exp(-pow(max(abs(vUv.y - waveLine), 0.0001), 2.0) / 0.000055);
                addCol += vec3(0.75, 0.94, 1.0) * meniscus * 0.42;
            } else {
                belowMask = uSubmergedAmount;
            }

            if (belowMask > 0.01) {
                // Beer-Lambert depth-graded underwater absorption (warm turquoise above -> deep cobalt below)
                float depthGrad = clamp(1.0 - vUv.y * 0.78, 0.12, 1.0);
                vec3 shallowTint = vec3(0.02, 0.36, 0.44);
                vec3 deepTint = vec3(0.008, 0.12, 0.24);
                tintCol = mix(deepTint, shallowTint, uWaterClarity * (1.0 - uStormFactor * 0.48) * (1.0 - depthGrad * 0.55));
                tintAlpha = belowMask * (0.18 + 0.19 * depthGrad);

                // 3D World-Space Volumetric Underwater God Rays driven by live FFT wave focusing & sun shadow occlusion
                vec3 sunDir = normalize(uSunDir);
                if (uGodRaysIntensity > 0.01 && sunDir.y > 0.02) {
                    vec2 ndc = vUv * 2.0 - 1.0;
                    vec4 farW = uInvViewProj * vec4(ndc, 1.0, 1.0);
                    vec3 rayDir = normalize(farW.xyz / max(farW.w, 0.0001) - uCamPos);
                    // Henyey-Greenstein forward scattering phase peaking smoothly toward the refracted sun cone
                    float cosTheta = clamp(dot(rayDir, sunDir), -1.0, 1.0);
                    float g = 0.54;
                    float hg = (1.0 - g * g) / max(4.0 * 3.14159 * pow(max(1.0 + g * g - 2.0 * g * cosTheta, 0.05), 1.5), 0.02);
                    float phaseBoost = clamp(0.32 + hg * 1.45, 0.25, 2.2);

                    int steps = clamp(uRaySteps, 3, 10);
                    float maxDist = 20.0;
                    float stepLen = maxDist / float(steps);
                    float dither = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
                    float accum = 0.0;
                    float invSunY = 1.0 / max(sunDir.y, 0.20);

                    for (int s = 0; s < 10; s++) {
                        if (s >= steps) break;
                        float t = (float(s) + 0.35 + dither * 0.65) * stepLen;
                        vec3 p = uCamPos + rayDir * t;
                        if (p.y >= 0.05) continue;
                        float subDepth = max(-p.y, 0.04);
                        // Project sample upward along sun ray to water surface to sample live FFT wave focusing lens
                        vec2 surfXZ = p.xz + sunDir.xz * (subDepth * invSunY);
                        vec4 n0 = texture(uNormTex0, surfXZ / max(uTileL0, 1.0));
                        vec2 slope = (n0.rg * 2.0 - 1.0) * 1.85;
                        // Converging wave slopes focus sunlight into luminous volumetric curtains
                        float focus = causticPattern(surfXZ * 0.42 + slope * clamp(subDepth * 0.16, 0.04, 0.72), uTime * 0.92);
                        float shadowVis = evalShadowPoint(p);
                        float depthAtten = exp(-subDepth * (0.16 / max(uWaterClarity, 0.25))) * exp(-t * 0.068);
                        accum += focus * shadowVis * depthAtten;
                    }

                    float volShaft = (accum / float(steps)) * phaseBoost;
                    float topFade = smoothstep(0.04, 0.90, vUv.y);
                    vec3 rayTint = mix(vec3(0.16, 0.82, 0.90), vec3(0.86, 0.99, 1.0), clamp(topFade * 0.72 + cosTheta * 0.28, 0.0, 1.0));
                    addCol += rayTint * volShaft * uGodRaysIntensity * (1.0 - uStormFactor * 0.68) * belowMask * 0.82;
                }

                // Two parallax layers of rising underwater micro-bubbles & sunlit marine snow
                vec2 sway1 = vec2(sin(uTime * 1.2 + vUv.y * 9.0) * 0.16, -uTime * 0.52);
                vec2 bUv1 = vUv * vec2(22.0, 15.0) + sway1;
                vec2 cell1 = floor(bUv1);
                vec2 f1 = fract(bUv1) - 0.5;
                float r1 = hash21(cell1);
                if (r1 > 0.83) {
                    vec2 offset = vec2((fract(r1 * 19.7) - 0.5) * 0.48, (fract(r1 * 41.3) - 0.5) * 0.48);
                    float d1 = length(f1 - offset);
                    float rad = 0.07 + (r1 - 0.83) * 0.35;
                    float rim = (1.0 - smoothstep(rad * 0.65, rad, d1)) * smoothstep(rad * 0.15, rad * 0.85, d1);
                    float glint = 1.0 - smoothstep(0.0, max(rad * 0.45, 0.001), length((f1 - offset) - vec2(-rad * 0.28, rad * 0.28)));
                    addCol += (vec3(0.55, 0.92, 0.98) * rim * 0.38 + vec3(0.92, 0.98, 1.0) * glint * 0.55) * belowMask;
                }

                // Distant fine plankton / deep micro-bubble shimmer layer
                vec2 sway2 = vec2(cos(uTime * 0.85 + vUv.y * 14.0) * 0.12, -uTime * 0.28);
                vec2 bUv2 = vUv * vec2(38.0, 26.0) + sway2;
                vec2 cell2 = floor(bUv2);
                vec2 f2 = fract(bUv2) - 0.5;
                float r2 = hash21(cell2 + vec2(31.7, 17.3));
                if (r2 > 0.87) {
                    float mGlow = 1.0 - smoothstep(0.02, 0.15, length(f2));
                    addCol += vec3(0.46, 0.86, 0.94) * mGlow * belowMask * 0.24;
                }
            }

            // Dripping lens water droplets sliding down screen after surfacing
            if (uLensWetness > 0.01 && belowMask < 0.5) {
                vec2 dropGrid = vUv * vec2(12.0, 7.5);
                dropGrid.y += (1.0 - uLensWetness) * 3.8;
                vec2 cell = floor(dropGrid);
                vec2 f = fract(dropGrid) - 0.5;
                float r = hash21(cell);
                if (r > 0.66) {
                    vec2 dropPos = vec2((r - 0.83) * 1.4, (fract(r * 17.3) - 0.5) * 0.5);
                    vec2 d = (f - dropPos) * vec2(1.0, 0.68);
                    float dist = length(d);
                    float dropRim = (1.0 - smoothstep(0.14, 0.22, dist)) * smoothstep(0.05, 0.16, dist);
                    float spec = 1.0 - smoothstep(0.02, 0.09, length(d - vec2(-0.04, 0.06)));
                    addCol += (vec3(0.72, 0.92, 1.0) * dropRim * 0.32 + vec3(1.0) * spec * 0.48) * uLensWetness;
                }
            }

            float finalAlpha = clamp(tintAlpha + length(addCol) * 0.45, 0.0, 0.65);
            vec3 outRgb = (finalAlpha > 0.001) ? (tintCol * tintAlpha + addCol) / max(finalAlpha, 0.001) : vec3(0.0);
            fragColor = vec4(clamp(outRgb, 0.0, 1.0), finalAlpha);
        }
    """

    // =========================================================================
    // SCREEN-SPACE FLUID RENDERING (SSFR) FOR 3D PARTICLE FLUID TANK
    // =========================================================================

    const val SSFR_DEPTH_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec2 aCorner;          // billboard quad [-1..1]
        layout(location = 2) in vec4 aInstancePosFoam; // world xyz, foam w

        uniform mat4 uView;
        uniform mat4 uProj;
        uniform float uParticleRadius;

        out vec2 vCorner;
        out vec3 vViewCenter;
        out float vRadius;
        out float vFoam;

        void main() {
            float r = uParticleRadius * (1.42 + aInstancePosFoam.w * 0.18);
            vec3 viewCenter = (uView * vec4(aInstancePosFoam.xyz, 1.0)).xyz;
            vec3 viewPos = viewCenter + vec3(aCorner * r, 0.0);

            vCorner = aCorner;
            vViewCenter = viewCenter;
            vRadius = r;
            vFoam = aInstancePosFoam.w;
            gl_Position = uProj * vec4(viewPos, 1.0);
        }
    """

    const val SSFR_DEPTH_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vCorner;
        in vec3 vViewCenter;
        in float vRadius;
        in float vFoam;
        out vec4 fragColor;

        uniform mat4 uProj;

        void main() {
            float r2 = dot(vCorner, vCorner);
            if (r2 > 1.0) discard;

            float zSphere = sqrt(max(1.0 - r2, 0.0001));
            vec3 viewPos = vViewCenter + vec3(vCorner * vRadius, zSphere * vRadius);
            vec4 clip = uProj * vec4(viewPos, 1.0);
            gl_FragDepth = (clip.z / clip.w) * 0.5 + 0.5;

            // Pack 16-bit normalized linear depth [0.5m .. 26.0m] into RG channels (universal RGBA8)
            float linDepth = clamp((-viewPos.z - 0.5) / 25.5, 0.0, 0.99);
            float scaled = linDepth * 255.0;
            float hi = floor(scaled) / 255.0;
            float lo = fract(scaled);

            float thickness = clamp(zSphere * 0.78 + 0.22, 0.0, 1.0);
            fragColor = vec4(hi, lo, thickness, clamp(vFoam, 0.0, 1.0));
        }
    """

    /**
     * Separable narrow-range bilateral depth smoother: fuses individual sphere impostors
     * into a continuous glossy liquid meniscus while keeping sharp tank-wall silhouettes.
     */
    const val SSFR_BLUR_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uDepthTex;
        uniform vec2 uTexelStep; // (1/w, 0) for horizontal or (0, 1/h) for vertical
        uniform int uBlurRadius;

        float unpackDepth(vec2 rg) {
            return rg.x + rg.y / 255.0;
        }

        void main() {
            vec4 center = texture(uDepthTex, vUv);
            float cDepth = unpackDepth(center.rg);
            if (cDepth > 0.985) {
                fragColor = vec4(1.0, 1.0, 0.0, 0.0);
                return;
            }

            float sumDepth = cDepth;
            float sumThick = center.b;
            float sumFoam = center.a;
            float sumWeight = 1.0;

            float spatialSigma = max(float(uBlurRadius) * 0.55, 1.2);
            float rangeSigma = 0.022;

            for (int i = -6; i <= 6; i++) {
                if (i == 0 || i < -uBlurRadius || i > uBlurRadius) continue;
                vec2 uv = clamp(vUv + uTexelStep * float(i), vec2(0.001), vec2(0.999));
                vec4 s = texture(uDepthTex, uv);
                float sDepth = unpackDepth(s.rg);
                if (sDepth > 0.985) continue;

                float diff = sDepth - cDepth;
                if (abs(diff) > 0.048) continue;

                float fi = float(i);
                float wSpatial = exp(-(fi * fi) / (2.0 * spatialSigma * spatialSigma));
                float wRange = exp(-(diff * diff) / (2.0 * rangeSigma * rangeSigma));
                float w = wSpatial * wRange;

                sumDepth += sDepth * w;
                sumThick += s.b * w;
                sumFoam += s.a * w;
                sumWeight += w;
            }

            float finalDepth = clamp(sumDepth / sumWeight, 0.0, 0.99);
            float scaled = finalDepth * 255.0;
            float hi = floor(scaled) / 255.0;
            float lo = fract(scaled);

            fragColor = vec4(hi, lo, clamp(sumThick / sumWeight, 0.0, 1.0), clamp(sumFoam / sumWeight, 0.0, 1.0));
        }
    """

    /**
     * Reconstructs smooth view-space surface normals from bilateral-smoothed SSFR depth,
     * applying Beer-Lambert aquamarine depth tint, Fresnel sky reflections, crisp GGX sun glint,
     * and aerated splash foam with accurate depth testing against the glass tank and buoyant spheres.
     */
    val SSFR_COMPOSITE_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler3D;
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uSmoothedTex;
        uniform vec2 uTexelSize;
        uniform mat4 uProj;
        uniform mat4 uInvProj;
        uniform mat4 uInvView;
        uniform vec3 uCamPos;
        uniform vec3 uSunDir;
        uniform float uStormFactor;

        ${ShaderLibrary.GLSL_TONEMAP_COMMON}
        ${ShaderLibrary.GLSL_SKY_COMMON}

        float unpackDepth(vec2 rg) {
            return rg.x + rg.y / 255.0;
        }

        vec3 viewPosFromUv(vec2 uv, float normDepth) {
            float viewZ = -(0.5 + normDepth * 25.5);
            vec4 clip = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            vec4 ray = uInvProj * clip;
            vec3 viewDir = ray.xyz / max(abs(ray.z), 0.0001);
            return viewDir * (-viewZ);
        }

        void main() {
            vec4 c = texture(uSmoothedTex, vUv);
            float dC = unpackDepth(c.rg);
            if (dC > 0.985) discard;

            vec3 P = viewPosFromUv(vUv, dC);

            // Edge-aware one-sided finite differences prevent dark silhouette halos
            float dL = unpackDepth(texture(uSmoothedTex, vUv - vec2(uTexelSize.x, 0.0)).rg);
            float dR = unpackDepth(texture(uSmoothedTex, vUv + vec2(uTexelSize.x, 0.0)).rg);
            float dD = unpackDepth(texture(uSmoothedTex, vUv - vec2(0.0, uTexelSize.y)).rg);
            float dU = unpackDepth(texture(uSmoothedTex, vUv + vec2(0.0, uTexelSize.y)).rg);

            vec3 ddxR = (dR < 0.985) ? (viewPosFromUv(vUv + vec2(uTexelSize.x, 0.0), dR) - P) : vec3(0.0);
            vec3 ddxL = (dL < 0.985) ? (P - viewPosFromUv(vUv - vec2(uTexelSize.x, 0.0), dL)) : vec3(0.0);
            vec3 ddx = (abs(dR - dC) < abs(dC - dL) && dR < 0.985) ? ddxR : ((dL < 0.985) ? ddxL : ddxR);

            vec3 ddyU = (dU < 0.985) ? (viewPosFromUv(vUv + vec2(0.0, uTexelSize.y), dU) - P) : vec3(0.0);
            vec3 ddyD = (dD < 0.985) ? (P - viewPosFromUv(vUv - vec2(0.0, uTexelSize.y), dD)) : vec3(0.0);
            vec3 ddy = (abs(dU - dC) < abs(dC - dD) && dU < 0.985) ? ddyU : ((dD < 0.985) ? ddyD : ddyU);

            vec3 Nview = cross(ddx, ddy);
            float nLen = length(Nview);
            Nview = (nLen > 0.00001) ? (Nview / nLen) : vec3(0.0, 0.0, 1.0);
            if (Nview.z < 0.0) Nview = -Nview;

            vec3 N = normalize(mat3(uInvView) * Nview);
            vec3 worldPos = (uInvView * vec4(P, 1.0)).xyz;

            vec4 clip = uProj * vec4(P, 1.0);
            gl_FragDepth = (clip.z / clip.w) * 0.5 + 0.5;

            vec3 L = normalize(uSunDir);
            vec3 V = normalize(uCamPos - worldPos);
            vec3 H = normalize(L + V);

            float NdotV = max(dot(N, V), 0.0);
            float fresnel = clamp(0.04 + 0.96 * pow(max(1.0 - NdotV, 0.0001), 4.0), 0.0, 0.92);

            vec3 R = reflect(-V, N);
            R.y = max(R.y, 0.04);
            vec3 skyRefl = computeSkyColor(normalize(R), L, uStormFactor);

            // Beer-Lambert glossy turquoise fluid absorption
            float thick = clamp(c.b * 1.35 + 0.15, 0.15, 1.5);
            vec3 shallowAqua = vec3(0.12, 0.78, 0.88);
            vec3 deepMarine = vec3(0.02, 0.24, 0.52);
            vec3 fluidBody = mix(shallowAqua, deepMarine, smoothstep(0.25, 1.25, thick));
            fluidBody *= (0.65 + 0.45 * max(dot(N, L), 0.0));

            // Subsurface liquid glow through thin splash edges
            float rimSss = pow(max(1.0 - NdotV, 0.0001), 2.4) * 0.42;
            fluidBody += vec3(0.14, 0.86, 0.92) * rimSss;

            vec3 col = mix(fluidBody, skyRefl, fresnel * 0.85);

            // Crisp glossy GGX liquid specular highlight
            float spec = pow(max(dot(N, H), 0.0001), 160.0) * 1.45 + pow(max(dot(N, H), 0.0001), 32.0) * 0.18;
            col += vec3(1.0, 0.97, 0.92) * spec;

            // Aerated white splash foam on fast turbulent crests
            float foamAmt = smoothstep(0.22, 0.78, c.a);
            col = mix(col, vec3(0.94, 0.98, 1.0), foamAmt * 0.88);

            float alpha = clamp(0.76 + thick * 0.16 + foamAmt * 0.18 + fresnel * 0.14, 0.78, 0.96);
            fragColor = vec4(acesToneMap(col * 1.15), alpha);
        }
    """
}

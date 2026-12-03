package com.example.engine.gl

/**
 * Shared GLSL #version 300 es utility blocks (tone mapping, PCF sun shadows,
 * procedural noise/caustics/bathymetry) and directional shadow depth shaders.
 */
internal object CommonShadowShaders {

    const val SHADOW_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        uniform mat4 uModel;
        uniform mat4 uLightViewProj;
        void main() {
            gl_Position = uLightViewProj * uModel * vec4(aPos, 1.0);
        }
    """

    const val SHADOW_FOLIAGE_VERT = """#version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in vec3 aPos;
        uniform mat4 uModel;
        uniform mat4 uLightViewProj;
        uniform float uTime;
        uniform vec2 uWindDir;
        uniform float uWindSpeed;
        uniform float uPhaseOffset;
        uniform float uSwayRefHeight;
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
            gl_Position = uLightViewProj * world;
        }
    """

    const val SHADOW_FRAG = """#version 300 es
        precision highp float;
        precision highp int;
        void main() {
        }
    """

    const val GLSL_TONEMAP_COMMON = """
        vec3 acesToneMap(vec3 x) {
            vec3 a = x * (2.51 * x + 0.03);
            vec3 b = x * (2.43 * x + 0.59) + 0.14;
            return clamp(a / max(b, vec3(0.0001)), 0.0, 1.0);
        }
    """

    const val GLSL_SHADOW_COMMON = """
        uniform sampler2DShadow uShadowMap;
        uniform mat4 uLightViewProj;
        uniform float uShadowTexelSize;
        uniform int uShadowPcfTaps;
        uniform int uHasShadowMap;

        float sampleSunShadowRaw(vec3 worldPos, vec3 N, vec3 L) {
            if (uHasShadowMap == 0 || L.y < 0.03) return 1.0;
            float ndl = max(dot(N, L), 0.0);
            vec3 biasedPos = worldPos + N * (0.042 + 0.085 * (1.0 - ndl));
            vec4 lightClip = uLightViewProj * vec4(biasedPos, 1.0);
            vec3 proj = (lightClip.xyz / max(lightClip.w, 0.0001)) * 0.5 + 0.5;
            if (proj.x <= 0.002 || proj.x >= 0.998 || proj.y <= 0.002 || proj.y >= 0.998 || proj.z >= 0.999) {
                return 1.0;
            }
            float edgeX = smoothstep(0.002, 0.07, proj.x) * (1.0 - smoothstep(0.93, 0.998, proj.x));
            float edgeY = smoothstep(0.002, 0.07, proj.y) * (1.0 - smoothstep(0.93, 0.998, proj.y));
            float frustumFade = edgeX * edgeY;
            float bias = max(0.0016 * (1.0 - ndl), 0.00055);
            float refZ = proj.z - bias;

            // Per-pixel interleaved gradient noise angle rotates Poisson PCF disk for smooth penumbras
            float angle = 6.2831853 * fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
            float ca = cos(angle);
            float sa = sin(angle);
            mat2 rot = mat2(ca, -sa, sa, ca);

            float vis = 0.0;
            if (uShadowPcfTaps <= 4) {
                float r = uShadowTexelSize * 1.85;
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.62, -0.32) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.72, -0.40) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.38,  0.76) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.54,  0.66) * r, refZ));
                vis *= 0.25;
            } else if (uShadowPcfTaps <= 6) {
                float r = uShadowTexelSize * 2.25;
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.28,  0.14) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.56,  0.22) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.16, -0.68) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.78,  0.34) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.74, -0.58) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.18,  0.90) * r, refZ));
                vis *= (1.0 / 6.0);
            } else {
                float r = uShadowTexelSize * 2.55;
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.22,  0.12) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.44,  0.26) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.18, -0.56) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.64,  0.22) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.62, -0.44) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.14,  0.78) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2( 0.74, -0.58) * r, refZ));
                vis += texture(uShadowMap, vec3(proj.xy + rot * vec2(-0.84,  0.38) * r, refZ));
                vis *= 0.125;
            }
            return mix(1.0, vis, frustumFade);
        }
    """

    const val GLSL_SKY_COMMON = VolumetricSkyAssets.GLSL_ATMOS_COMMON

    const val GLSL_CLOUD_REFLECTION_COMMON = """
        // Synced atmospheric sky + 3D noise cloud reflection for water surface & glossy wet sand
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
    """

    const val GLSL_NOISE_COMMON = """
        float hash21(vec2 p) {
            p = fract(p * vec2(123.34, 456.21));
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        // Perlin Quintic C2 value noise (eliminates Hermite C1 derivative creases)
        float valueNoise(vec2 p) {
            vec2 i = floor(p);
            vec2 f = fract(p);
            vec2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
            float a = hash21(i);
            float b = hash21(i + vec2(1.0, 0.0));
            float c = hash21(i + vec2(0.0, 1.0));
            float d = hash21(i + vec2(1.0, 1.0));
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        float fbm2(vec2 p) {
            float v = 0.0;
            float a = 0.5;
            mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
            for (int i = 0; i < 4; i++) {
                v += a * valueNoise(p);
                p = rot * p * 2.03 + vec2(13.1, 7.7);
                a *= 0.5;
            }
            return v;
        }

        // Cellular Voronoi caustic ridge web (optical focusing filaments & bright nodal vertices)
        float voronoiCausticLayer(vec2 uv, float t) {
            vec2 n = floor(uv);
            vec2 f = fract(uv);
            float d1 = 8.0;
            float d2 = 8.0;
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    vec2 g = vec2(float(i), float(j));
                    vec2 cell = n + g;
                    float hA = hash21(cell);
                    float hB = hash21(cell + vec2(31.7, 17.3));
                    vec2 o = 0.5 + 0.36 * vec2(sin(t * 0.92 + hA * 6.2831), cos(t * 0.86 + hB * 6.2831));
                    vec2 r = g + o - f;
                    float d = dot(r, r);
                    if (d < d1) {
                        d2 = d1;
                        d1 = d;
                    } else if (d < d2) {
                        d2 = d;
                    }
                }
            }
            float border = sqrt(d2) - sqrt(d1);
            return pow(clamp(1.0 - border * 1.15, 0.0001, 1.0), 2.15);
        }

        float causticPattern(vec2 uv, float t) {
            float c1 = voronoiCausticLayer(uv * 0.82 + vec2(t * 0.14, t * 0.09), t * 1.05);
            mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
            float c2 = voronoiCausticLayer((rot * uv) * 1.18 - vec2(t * 0.11, -t * 0.13), t * 1.28 + 1.7);
            return clamp((c1 * 0.55 + c2 * 0.40 + c1 * c2 * 0.28) * 0.72, 0.0, 1.0);
        }

        // Exact seabed bathymetry matching Kotlin WaterSurfaceField.getSeabedHeight 1:1.
        float getSeabedHeight(vec2 xz, int mode) {
            if (mode == 0) {
                return -14.5 + 1.4 * sin(xz.x * 0.08) * cos(xz.y * 0.07);
            }
            vec2 shelfD = vec2(xz.x / 76.0, (xz.y + 24.0) / 54.0);
            float reefShelf = 8.0 * exp(-dot(shelfD, shelfD));

            vec2 beachD = vec2(xz.x / 54.0, (xz.y + 26.0) / 24.0);
            float beachSlope = 3.85 * exp(-dot(beachD, beachD));

            vec2 mainD = vec2(xz.x / 36.0, (xz.y + 44.0) / 16.5);
            float mainIsland = 5.40 * exp(-dot(mainD, mainD));

            vec2 leftD = vec2((xz.x + 38.0) / 19.0, (xz.y + 17.0) / 14.0);
            float leftHeadland = 3.60 * exp(-dot(leftD, leftD));

            vec2 rightD = vec2((xz.x - 39.0) / 18.5, (xz.y + 16.0) / 14.0);
            float rightHeadland = 3.75 * exp(-dot(rightD, rightD));

            vec2 bayD = vec2(xz.x / 19.0, (xz.y + 8.0) / 10.0);
            float bayCarve = 1.15 * exp(-dot(bayD, bayD));

            vec2 barD = vec2((xz.x - 3.0) / 20.0, (xz.y - 2.5) / 7.5);
            float sandbar = 0.70 * exp(-dot(barD, barD));

            float wx = xz.x + 55.0;
            float wz = xz.y - 16.0;
            float wu = wx * 0.8988 + wz * 0.4384;
            float wv = -wx * 0.4384 + wz * 0.8988;
            float wWarp = 1.65 * sin(wu * 0.24 + 0.7) * cos(wv * 0.29 - 0.5) + 0.95 * sin(wx * 0.37 - wz * 0.31);
            vec2 wApronD = vec2((wu + wWarp * 0.55) / 21.5, (wv - wWarp * 0.45) / 14.5);
            float westApron = 5.6 * exp(-dot(wApronD, wApronD));
            vec2 wSpineD = vec2((wu - 1.2) / 13.8, (wv + 1.8 - 1.4 * sin(wu * 0.14)) / 6.2);
            float westSpine = 6.4 * exp(-dot(wSpineD, wSpineD));
            vec2 wSpurD = vec2((wu - 9.8) / 7.2, (wv - 4.2) / 5.4);
            float westSpur = 4.9 * exp(-dot(wSpurD, wSpurD));
            vec2 wPeakD = vec2((wu + 6.5) / 5.6, (wv + 2.8) / 4.8);
            float westPeak = 3.2 * exp(-dot(wPeakD, wPeakD));
            vec2 wCoveD = vec2((wu - 3.2) / 6.8, (wv + 5.6) / 4.6);
            float westCoveCarve = 3.4 * exp(-dot(wCoveD, wCoveD));
            float westIslet = westApron + westSpine + westSpur + westPeak - westCoveCarve;

            float ex = xz.x - 59.0;
            float ez = xz.y - 11.0;
            float eu = ex * 0.8480 - ez * 0.5299;
            float ev = ex * 0.5299 + ez * 0.8480;
            float eWarp = 1.55 * cos(eu * 0.23 - 0.4) * sin(ev * 0.27 + 0.8) + 0.90 * cos(ex * 0.34 + ez * 0.29);
            vec2 eApronD = vec2((eu + eWarp * 0.50) / 20.0, (ev - eWarp * 0.45) / 13.8);
            float eastApron = 5.4 * exp(-dot(eApronD, eApronD));
            vec2 eSpineD = vec2((eu + 1.5) / 13.0, (ev - 1.5 + 1.2 * cos(eu * 0.15)) / 5.8);
            float eastSpine = 5.9 * exp(-dot(eSpineD, eSpineD));
            vec2 eSpurD = vec2((eu + 9.2) / 6.8, (ev + 4.4) / 5.2);
            float eastSpur = 4.6 * exp(-dot(eSpurD, eSpurD));
            vec2 ePeakD = vec2((eu - 6.8) / 5.8, (ev - 2.4) / 4.6);
            float eastPeak = 2.9 * exp(-dot(ePeakD, ePeakD));
            vec2 eCoveD = vec2((eu + 2.6) / 6.4, (ev + 5.2) / 4.5);
            float eastCoveCarve = 3.2 * exp(-dot(eCoveD, eCoveD));
            float eastIslet = eastApron + eastSpine + eastSpur + eastPeak - eastCoveCarve;

            float duneUndul = 0.20 * sin(xz.x * 0.14 + 0.6) * cos(xz.y * 0.16 - 0.4);
            float microSand = 0.05 * sin(xz.x * 0.85 + xz.y * 0.55) * cos(xz.y * 0.7);
            return -9.6 + reefShelf + beachSlope + mainIsland + leftHeadland + rightHeadland - bayCarve + sandbar + westIslet + eastIslet + duneUndul + microSand;
        }
    """

    const val GLSL_BATHY_COMMON = """
        uniform sampler2D uBathyTex;
        uniform int uHasBathyTex;

        vec3 sampleCoastalBathy(vec2 xz, int mode) {
            if (mode == 0) {
                return vec3(-14.5 + 1.4 * sin(xz.x * 0.08) * cos(xz.y * 0.07), 0.0, 0.0);
            }
            // One floor everywhere. Far from the islands the cheap shelf matches
            // the full function, and the blend sits so far out it cannot draw a ring.
            float r = length(xz - vec2(0.0, -16.0));
            float farW = smoothstep(240.0, 360.0, r);
            vec2 shelfD = vec2(xz.x / 76.0, (xz.y + 24.0) / 54.0);
            float hFar = -9.6 + 8.0 * exp(-dot(shelfD, shelfD))
                + 0.20 * sin(xz.x * 0.14 + 0.6) * cos(xz.y * 0.16 - 0.4);
            float h = (farW > 0.999) ? hFar : mix(getSeabedHeight(xz, mode), hFar, farW);
            vec2 slope = vec2(0.0);
            if (h > -4.2 && uHasBathyTex == 1) {
                vec2 uv = vec2((xz.x + 96.0) / 192.0, (xz.y + 80.0) / 136.0);
                float w = smoothstep(0.06, 0.22, uv.x) * (1.0 - smoothstep(0.78, 0.94, uv.x))
                        * smoothstep(0.06, 0.22, uv.y) * (1.0 - smoothstep(0.78, 0.94, uv.y));
                if (uv.x > 0.02 && uv.x < 0.98 && uv.y > 0.02 && uv.y < 0.98 && w > 0.001) {
                    slope = textureLod(uBathyTex, uv, 0.0).gb * w;
                }
            }
            return vec3(h, slope);
        }
    """
}

package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import static org.lwjgl.opengl.GL45C.*;

/** Per-program state for the optional Forge17 DH terrain shader. DH owns the GL program. */
@Lwjgl3Aware
public final class DistantLighting {
    private static final String ROOT = "assets/distanthorizons/shaders/terrain/gl/";
    private boolean vertexPatched;
    private int sun = -2, sky, waves, range, stableDepth;
    private static final int SKY_UNIT = 21;
    private int skyMap, useSkyMap, savedTexture, savedSampler;
    private boolean skyBound;

    public static boolean matches(String vertex, String fragment) {
        return (ROOT + "vert.vert").equals(vertex) && (ROOT + "frag.frag").equals(fragment);
    }

    public String patch(String source) {
        String main = "void main()";
        if (source == null || !source.contains(main)) return source;
        if (source.contains("in uvec4 irisData;") && source.contains("vNormalIndex = irisData.y;")
                && source.contains("uint lights = meta & 0xFFu;")) {
            vertexPatched = true;
            // DH's TAA moves the actual depth attachment by a different offset
            // on each frame. Remix composites against an unjittered display grid.
            // Leave both DH's setting and its color history alone.
            if (source.contains("if (uFrameMod8 > 0)") && source.contains("TAAJitter(")) {
                source = source.replace(main, "uniform bool remixStableDepth;\n" + main)
                        .replace("if (uFrameMod8 > 0)", "if (uFrameMod8 > 0 && !remixStableDepth)");
            }
            return source.replace(main, "flat out uint remixMaterial;\nout float remixSkyLight;\n" + main)
                    .replace("uint lights = meta & 0xFFu;", """
                            uint lights = meta & 0xFFu;
                            remixMaterial = irisData.x;
                            remixSkyLight = float(lights >> 4u) / 15.0;
                            """);
        }
        if (!vertexPatched || !source.contains("flat in uint vNormalIndex;")
                || !source.contains("in vec3 vertexWorldPos;") || !source.contains("fragColor = vertexColor;")) return source;
        // Preview8 otherwise discards pixels using its own spherical 4x4 dither
        // before the cylindrical coverage (including translucent water) can run.
        String dither = "if (uDitherDhRendering)";
        if (!source.contains(dither)) return source;
        return source.replace(main, "uniform vec4 remixSun;\nuniform float remixRange;\nvoid remixOriginalTerrain()")
                .replace(dither, "if (remixSun.w > 0.0 && remixRange > 0.0) {} else " + dither) + LIGHTING;
    }

    public void bind(int program) {
        if (sun == -2) {
            sun = glGetUniformLocation(program, "remixSun");
            sky = glGetUniformLocation(program, "remixSky");
            waves = glGetUniformLocation(program, "remixWaves");
            range = glGetUniformLocation(program, "remixRange");
            stableDepth = glGetUniformLocation(program, "remixStableDepth");
            skyMap = glGetUniformLocation(program, "remixDome");
            useSkyMap = glGetUniformLocation(program, "remixHasDome");
            if (sun >= 0) RemixClient.LOG.info("RTX Remix linked Distant Horizons terrain lighting.");
        }
        if (sun < 0) return;
        boolean shading = RemixClient.shadingDistantTerrain();
        if (stableDepth >= 0) glUniform1i(stableDepth, shading && RemixClient.stableDistantDepth() ? 1 : 0);
        if (!shading) {
            glUniform4f(sun, 0f, 0f, 0f, 0f);
            return;
        }
        int dome = RemixClient.lightDistantTerrain(sun, sky, waves, range);
        glUniform1i(skyMap, SKY_UNIT);
        glUniform1i(useSkyMap, dome != 0 ? 1 : 0);
        if (dome != 0) {
            if (!skyBound) {
                int active = glGetInteger(GL_ACTIVE_TEXTURE);
                glActiveTexture(GL_TEXTURE0 + SKY_UNIT);
                savedTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
                savedSampler = glGetIntegeri(GL_SAMPLER_BINDING, SKY_UNIT);
                glActiveTexture(active);
                skyBound = true;
            }
            glBindTextureUnit(SKY_UNIT, dome);
            glBindSampler(SKY_UNIT, 0);
        }
    }

    public void unbind() {
        if (!skyBound) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + SKY_UNIT);
        glBindTexture(GL_TEXTURE_2D, savedTexture);
        glBindSampler(SKY_UNIT, savedSampler);
        glActiveTexture(active);
        skyBound = false;
    }

    private static final String LIGHTING = """

            flat in uint remixMaterial;
            in float remixSkyLight;
            uniform vec4 remixSky;
            uniform vec3 remixWaves;
            uniform sampler2D remixDome;
            uniform bool remixHasDome;

            // Static ordered coverage: the host does not accumulate temporal jitter.
            float lodThreshold(ivec2 pixel) {
                int rank = 0;
                for (int i = 0; i < 6; ++i) {
                    ivec2 bit = (pixel >> i) & ivec2(1);
                    rank = 4 * rank + 2 * (bit.x ^ bit.y) + bit.y;
                }
                return (float(rank) + 0.5) / 4096.0;
            }
            const vec3 remixFaces[6] = vec3[6](vec3(0,-1,0), vec3(0,1,0), vec3(0,0,-1),
                    vec3(0,0,1), vec3(-1,0,0), vec3(1,0,0));

            // Periodic lattice, including across the camera/time wraps. Filter the
            // normal before Fresnel so subpixel ripples converge to a calm horizon.
            vec2 waveCorner(vec2 cell) {
                vec3 h = fract(mod(cell.xyx, 64.0) * vec3(0.1031,0.1030,0.0973));
                h += dot(h, h.yzx + 33.33);
                return fract((h.xx + h.yz) * h.zy) * 2.0 - 1.0;
            }
            vec2 waveSlope(vec2 p, float footprint) {
                if (footprint >= 2.0) return vec2(0.0);
                vec2 c = floor(p);
                vec2 f = smoothstep(vec2(0.0), vec2(1.0), fract(p));
                vec2 a = mix(waveCorner(c), waveCorner(c + vec2(1,0)), f.x);
                vec2 b = mix(waveCorner(c + vec2(0,1)), waveCorner(c + vec2(1,1)), f.x);
                return mix(a,b,f.y) * (1.0 - smoothstep(0.35,2.0,footprint));
            }

            void main() {
                remixOriginalTerrain();
                if (remixSun.w <= 0.0) return;
                bool waterFace = remixMaterial == 12u;
                float cylinder = max(length(vertexWorldPos.xz), abs(vertexWorldPos.y) * (waterFace ? 2.0 : 1.0));
                if (remixRange > 0.0 && cylinder < 0.6 * remixRange) {
                    float coverage = smoothstep(0.4 * remixRange, 0.6 * remixRange, cylinder);
                    if (waterFace) fragColor.a *= coverage;
                    else if (coverage < lodThreshold(ivec2(gl_FragCoord.xy))) discard;
                }
                vec3 light = remixSun.xyz;
                float day = smoothstep(-0.08, 0.24, light.y);
                float exposure = smoothstep(0.05, 0.95, remixSkyLight);
                vec3 horizon = mix(vec3(0.66,0.77,0.88) * day, remixSky.rgb, remixSky.a);
                vec3 warm = mix(vec3(1.0,0.59,0.32), vec3(1.0,0.96,0.88), smoothstep(0.0,0.55,light.y));
                vec3 normal = remixFaces[min(vNormalIndex, 5u)];
                // Forge17 EDhApiBlockMaterial.WATER, carried in the original packed vertex.
                if (waterFace) {
                    vec3 eye = normalize(-vertexWorldPos);
                    vec2 p = vertexWorldPos.xz + remixWaves.xy;
                    float footprint = length(fwidth(p));
                    vec2 slope = 0.037 * waveSlope(0.25*p + vec2(64,0)*remixWaves.z, 0.25*footprint)
                               + 0.045 * waveSlope(p - vec2(0,256)*remixWaves.z, footprint);
                    vec3 n = normalize(normal + vec3(slope.x,0,slope.y));
                    vec3 reflected = reflect(-eye,n);
                    float fresnel = 0.05 + 0.86 * pow(1.0-clamp(abs(dot(eye,n)),0.0,1.0),5.0);
                    vec3 sky = horizon;
                    if (remixHasDome) {
                        // SkyAtmosphere's longitude, top hemisphere and display transform.
                        const float pi = 3.14159265;
                        float height = float(textureSize(remixDome, 0).y);
                        vec2 coord = vec2(dot(reflected.xz,reflected.xz) < 1e-10 ? 0.25
                                          : (atan(reflected.z,-reflected.x) + 0.5*pi) / (2.0*pi),
                                          acos(clamp(reflected.y,0.0,1.0)) * (height-1.0) / (height*pi));
                        vec3 hdr = max(textureLod(remixDome,coord,0.0).rgb, vec3(0.0));
                        sky = pow(hdr / (0.65 + hdr), vec3(1.0/2.2));
                    }
                    float glint = pow(clamp(dot(reflected,light),0.0,1.0),96.0) * day * remixSun.w;
                    vec3 body = vec3(0.055,0.30,0.33) * (0.12+0.88*day) * (0.72+0.28*remixSun.w);
                    vec3 water = mix(body,sky,fresnel) + warm * glint;
                    fragColor.rgb = water;
                    return;
                }
                // Preview8 material IDs. Use the same sky and directional light for all LODs.
                vec3 base = fragColor.rgb;
                float nDotL = dot(normal, light);
                float diffuse = max(nDotL, 0.0);
                if (remixMaterial == 1u) {
                    // A merged canopy transmits some light from the far side.
                    diffuse = 0.28 + 0.55 * abs(nDotL);
                    base *= vec3(0.96, 1.03, 1.0);
                } else if (remixMaterial == 13u) {
                    base *= 1.0 + 0.17 * (1.0 - max(normal.y, 0.0));
                } else if (remixMaterial == 8u) {
                    base = mix(base, vec3(dot(base,vec3(0.3,0.6,0.1))), 0.35);
                } else if (remixMaterial == 6u || remixMaterial == 15u) {
                    fragColor.rgb = min(base * 1.35, vec3(1.0));
                    return;
                }
                float night = 1.0 - day;
                float moonDiffuse = max(dot(normal, -light), 0.0) * night * (0.4 + 0.6 * remixSun.w);
                diffuse *= day * remixSun.w;
                // Sample the live RTX sky dome for hemisphere ambient so any fallback LOD
                // beyond the ray-tracing range matches RTX daylight and moonlight exposure.
                vec3 skyAmbient = mix(vec3(0.09,0.12,0.19), vec3(0.42,0.50,0.62), day);
                if (remixHasDome) {
                    const float pi = 3.14159265;
                    float height = float(textureSize(remixDome, 0).y);
                    vec3 hemi = normalize(vec3(normal.x * 0.55, max(0.28, normal.y * 0.65 + 0.45), normal.z * 0.55));
                    vec2 coord = vec2(dot(hemi.xz,hemi.xz) < 1e-10 ? 0.25
                                      : (atan(hemi.z,-hemi.x) + 0.5*pi) / (2.0*pi),
                                      acos(clamp(hemi.y,0.0,1.0)) * (height-1.0) / (height*pi));
                    vec3 dome = max(textureLod(remixDome, coord, 0.0).rgb, vec3(0.0));
                    skyAmbient = mix(skyAmbient, max(dome * 0.62, vec3(0.07, 0.09, 0.14) * night), 0.85);
                }
                vec3 albedo = pow(max(base, vec3(0.0)), vec3(2.2));
                vec3 sunIrradiance = pow(warm, vec3(2.2)) * (diffuse * 1.65)
                                   + vec3(0.14, 0.18, 0.28) * moonDiffuse;
                vec3 bounce = skyAmbient * (0.65 + 0.35 * max(normal.y, 0.0));
                vec3 hdr = albedo * (bounce + sunIrradiance);
                vec3 lit = pow(max(hdr / (0.65 + hdr), vec3(0.0)), vec3(1.0 / 2.2));
                fragColor.rgb = mix(base, lit, exposure);
            }
            """;
}

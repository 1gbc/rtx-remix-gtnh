package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

import static org.lwjgl.opengl.GL20C.*;

/** Per-program state for the optional Forge17 DH terrain shader. DH owns the GL program. */
@Lwjgl3Aware
public final class DistantLighting {
    private static final String ROOT = "assets/distanthorizons/shaders/terrain/gl/";
    private boolean vertexPatched;
    private int sun = -2, sky, waves;

    public static boolean matches(String vertex, String fragment) {
        return (ROOT + "vert.vert").equals(vertex) && (ROOT + "frag.frag").equals(fragment);
    }

    public String patch(String source) {
        String main = "void main()";
        if (source == null || !source.contains(main)) return source;
        if (source.contains("in uvec4 irisData;") && source.contains("vNormalIndex = irisData.y;")
                && source.contains("uint lights = meta & 0xFFu;")) {
            vertexPatched = true;
            return source.replace(main, "flat out uint remixMaterial;\nout float remixSkyLight;\n" + main)
                    .replace("uint lights = meta & 0xFFu;", """
                            uint lights = meta & 0xFFu;
                            remixMaterial = irisData.x;
                            remixSkyLight = float(lights >> 4u) / 15.0;
                            """);
        }
        if (!vertexPatched || !source.contains("flat in uint vNormalIndex;")
                || !source.contains("in vec3 vertexWorldPos;") || !source.contains("fragColor = vertexColor;")) return source;
        return source.replace(main, "void remixOriginalTerrain()") + LIGHTING;
    }

    public void bind(int program) {
        if (sun == -2) {
            sun = glGetUniformLocation(program, "remixSun");
            sky = glGetUniformLocation(program, "remixSky");
            waves = glGetUniformLocation(program, "remixWaves");
            if (sun >= 0) RemixClient.LOG.info("RTX Remix linked Distant Horizons terrain lighting.");
        }
        if (sun < 0) return;
        if (RemixClient.shadingDistantTerrain()) RemixClient.lightDistantTerrain(sun, sky, waves);
        else glUniform4f(sun, 0f, 0f, 0f, 0f);
    }

    private static final String LIGHTING = """

            flat in uint remixMaterial;
            in float remixSkyLight;
            uniform vec4 remixSun;
            uniform vec4 remixSky;
            uniform vec3 remixWaves;
            const vec3 remixFaces[6] = vec3[6](vec3(0,-1,0), vec3(0,1,0), vec3(0,0,-1),
                    vec3(0,0,1), vec3(-1,0,0), vec3(1,0,0));

            void main() {
                remixOriginalTerrain();
                if (remixSun.w <= 0.0) return;
                vec3 light = remixSun.xyz;
                float day = smoothstep(-0.08, 0.24, light.y);
                float exposure = smoothstep(0.05, 0.95, remixSkyLight);
                vec3 horizon = mix(vec3(0.66,0.77,0.88) * day, remixSky.rgb, remixSky.a);
                vec3 warm = mix(vec3(1.0,0.59,0.32), vec3(1.0,0.96,0.88), smoothstep(0.0,0.55,light.y));
                vec3 normal = remixFaces[min(vNormalIndex, 5u)];
                // Forge17 EDhApiBlockMaterial.WATER, carried in the original packed vertex.
                if (remixMaterial == 12u) {
                    vec3 eye = normalize(-vertexWorldPos);
                    vec2 p = (vertexWorldPos.xz + remixWaves.xy) / 256.0;
                    vec2 phase = vec2(dot(p,vec2(31,17)) + 44.0*remixWaves.z,
                                      dot(p,vec2(-19,43)) - 63.0*remixWaves.z);
                    vec2 slope = sin(6.2831853 * phase) * 0.047;
                    vec3 n = normalize(normal + vec3(slope.x,0,slope.y));
                    vec3 reflected = reflect(-eye,n);
                    float fresnel = 0.05 + 0.86 * pow(1.0-clamp(abs(dot(eye,n)),0.0,1.0),5.0);
                    vec3 sky = mix(horizon, horizon * vec3(0.45,0.72,1.08), smoothstep(0.0,0.55,reflected.y));
                    float glint = pow(max(dot(reflected,light),0.0),96.0) * day * remixSun.w;
                    vec3 body = vec3(0.055,0.35,0.36) * (0.12+0.88*day) * (0.72+0.28*remixSun.w);
                    vec3 water = mix(body,sky,fresnel) + warm * glint;
                    fragColor.rgb = water;
                    return;
                }
                float diffuse = max(dot(normal,light),0.0) * day * remixSun.w;
                vec3 base = fragColor.rgb;
                vec3 ambient = mix(vec3(0.56,0.66,0.84),vec3(0.68,0.72,0.78),day);
                vec3 tint = ambient + warm * diffuse * 0.57;
                float luma = dot(base,vec3(0.2126,0.7152,0.0722));
                vec3 lit = mix(base,vec3(luma),0.16) * tint + horizon * 0.035;
                fragColor.rgb = mix(base,lit,exposure);
            }
            """;
}

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

import org.lwjgl.opengl.GL;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Run from the repository root with the same LWJGL/GLFW classpath as RenderOwnershipProbe.
 * java -cp <classpath> tools/fixtures/NightCutoutProbe.java
 * Compare the shipping GLSL against the original sparse walk on identical texture pairs.
 */
public final class NightCutoutProbe {
    private static final int WIDTH = 37, HEIGHT = 23;
    private static final String WALK = """
            ivec2 center = ivec2(round(point * size));
            vec3 dome = vec3(0);
            vec3 foreground = rgb;
            float distance = remixViewDepth(hit);
            for (int y = -3; y < 3; ++y) {
                for (int x = -3; x < 3; ++x) {
                    if ((x == -3 || x == 2) && (y == -2 || y == 1)) continue;
                    if ((y == -3 || y == 2) && (x == -2 || x == 1)) continue;
                    ivec2 tap = center + ivec2(x, y);
                    if (any(lessThan(tap, ivec2(0))) || any(greaterThanEqual(tap, size))) continue;
                    cutoutTap(tap, texelFetch(remixDepth, tap, 0).r, size, cell, distance, dome, foreground);
                }
            }
            """;

    private static String fragment() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/nvidia/rtxremix/gtnh/client/TerrainComposite.java"));
        int surface = source.indexOf("bool surface(float");
        return """
                #version 450
                layout(binding=0) uniform sampler2D remixColor;
                layout(binding=1) uniform sampler2D remixDepth;
                uniform bool hostSky;
                const bool nightCutouts = true;
                const vec2 clipPlanes = vec2(0.05, 512);
                const float remixFarPlane = 1024;
                out vec4 result;
                """
                + source.substring(source.indexOf("float remixViewDepth("), source.indexOf("float hostDepthFromRemix("))
                + source.substring(surface, source.indexOf("}", surface) + 1)
                + source.substring(source.indexOf("void cutoutTap("), source.indexOf("bool skyEdgeBleed("))
                + """
                void main() {
                    vec2 uv = gl_FragCoord.xy / textureSize(remixColor, 0);
                    result = vec4(resolveCutout(uv, texture(remixColor, uv).rgb, hostSky), 1);
                }
                """;
    }

    private static void attach(int program, int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) throw new AssertionError(glGetShaderInfoLog(shader));
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }

    private static int program(String fragment) {
        int p = glCreateProgram();
        attach(p, GL_VERTEX_SHADER, """
                #version 450
                void main() {
                    gl_Position = vec4(gl_VertexID == 1 ? 3 : -1, gl_VertexID == 2 ? 3 : -1, 0, 1);
                }
                """);
        attach(p, GL_FRAGMENT_SHADER, fragment);
        glLinkProgram(p);
        if (glGetProgrami(p, GL_LINK_STATUS) == 0) throw new AssertionError(glGetProgramInfoLog(p));
        return p;
    }

    private static int texture(int width, int height, boolean depth, Random random) {
        int t = glCreateTextures(GL_TEXTURE_2D);
        var bytes = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < width * height; i++) {
            if (depth) {
                bytes.putFloat(switch (random.nextInt(10)) {
                    case 0 -> 0f;
                    case 1, 2 -> 1f;
                    case 3 -> 0.7f;
                    default -> 0.97f;
                });
            } else {
                int value = random.nextInt(226) + 30;
                bytes.put((byte) value).put((byte) value).put((byte) value).put((byte) (random.nextInt(8) == 0 ? 0 : 255));
            }
        }
        glTextureStorage2D(t, 1, depth ? GL_R32F : GL_RGBA8, width, height);
        glTextureSubImage2D(t, 0, 0, 0, width, height, depth ? GL_RED : GL_RGBA,
                depth ? GL_FLOAT : GL_UNSIGNED_BYTE, bytes.flip());
        glTextureParameteri(t, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(t, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(t, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(t, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return t;
    }

    private static int[] draw(int program, int sky) {
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "hostSky"), sky);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        int[] pixels = new int[WIDTH * HEIGHT];
        glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        if (glGetError() != GL_NO_ERROR) throw new AssertionError("GL failure");
        return pixels;
    }

    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new AssertionError("GLFW init");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            long window = glfwCreateWindow(WIDTH, HEIGHT, "Night cutouts", 0, 0);
            if (window == 0) throw new AssertionError("OpenGL 4.5 context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            glBindVertexArray(glCreateVertexArrays());
            glViewport(0, 0, WIDTH, HEIGHT);
            String shader = fragment();
            int candidate = program(shader);
            int reference = program(shader.substring(0, shader.indexOf("vec4 depths;")) + WALK
                    + shader.substring(shader.indexOf("if (dot(dome, dome) <")));
            var random = new Random(5678);
            int output = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(output, 1, GL_RGBA8, WIDTH, HEIGHT);
            int fbo = glCreateFramebuffers();
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, output, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            int cases = 0;
            for (int width : new int[]{1, 2, 3, 5, 11, 25, 36}) {
                for (int iteration = 0; iteration < 16; iteration++) {
                    int color = texture(WIDTH, HEIGHT, false, random);
                    int depth = texture(width, Math.max(1, width - 2), true, random);
                    glBindTextureUnit(0, color);
                    glBindTextureUnit(1, depth);
                    for (int sky = 0; sky < 2; sky++) {
                        int mismatch = Arrays.mismatch(draw(reference, sky), draw(candidate, sky));
                        if (mismatch >= 0) throw new AssertionError("width=" + width + " iteration=" + iteration
                                + " hostSky=" + sky + " pixel=" + mismatch);
                        cases++;
                    }
                    glDeleteTextures(color);
                    glDeleteTextures(depth);
                }
            }
            System.out.println("PASS " + cases + " night cutout comparisons on " + glGetString(GL_RENDERER));
        } finally {
            glfwTerminate();
        }
    }
}

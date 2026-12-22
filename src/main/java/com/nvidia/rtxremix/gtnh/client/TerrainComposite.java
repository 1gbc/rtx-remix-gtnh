package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;

import static org.lwjgl.opengl.GL11.GL_ALPHA_TEST;
import static org.lwjgl.opengl.GL45C.*;

@Lwjgl3Aware
final class TerrainComposite implements AutoCloseable {
    private static final String FRAGMENT = String.join("", """
            #version 330 core
            #extension GL_ARB_texture_gather : require
            uniform sampler2D remixColor;
            uniform sampler2D remixDepth;
            uniform sampler2D skyMissTiles;
            uniform sampler2D terrainDepth;
            uniform sampler2D opaqueDepth;
            uniform sampler2D waterMask;
            uniform sampler2D terrainBeforeEntities;
            uniform sampler2D rasterColor;
            uniform sampler2D shapeDepth;
            uniform sampler2D aerialSky;
            uniform sampler2D solidLeafDepth;
            uniform sampler2D beforeLateColor;
            uniform sampler2D beforeLateDepth;
            uniform sampler2D beforeWaterColor;
            uniform sampler2D afterWaterColor;
            uniform sampler2D translucentFallbackDepth;
            uniform sampler2D beforeHandColor;
            uniform sampler2D terrainPreviewColor;
            uniform sampler2D terrainPreviewDepth;
            uniform usamplerBuffer terrainSections;
            uniform bool partialTerrain;
            uniform bool streamingTerrain;
            uniform vec3 sectionEye;
            uniform ivec3 sectionGrid;
            uniform bool preserveLaterRaster;
            uniform bool preserveHand;
            uniform bool hasHandDepth;
            uniform bool hasTerrainPreview;
            uniform bool fullyCoveredTerrain;
            uniform bool requireTerrainCoverage;
            uniform bool deferredWater;
            uniform bool deferredWaterWritesDepth;
            uniform bool hostTranslucentDepthOnly;
            uniform bool hasGlass;
            uniform bool hasTranslucentFallback;
            uniform vec2 clipPlanes;
            uniform float remixFarPlane;
            uniform vec2 projectionSpread;
            uniform vec4 waterView;
            uniform float waterScatteringScale;
            uniform vec3 worldForward;
            uniform vec3 worldRight;
            uniform vec3 worldUp;
            uniform float aerialDensity;
            uniform float aerialExposure;
            uniform bool translucent;
            uniform bool specialOnly;
            uniform bool preserveColor;
            uniform bool repairEdges;
            uniform bool legacyDepthCut;
            uniform bool seedRemixDepth;
            uniform bool checkRemixAlpha;
            uniform uint directProofGroups;
            uniform bool earlyPass0;
            uniform bool hostTerrainColor;
            uniform bool preserveBackground;
            uniform bool nightCutouts;
            uniform bool reconstructedTerrain;
            uniform bool upstreamColor;
            uniform bool nativeRtxSky;
            uniform vec2 distantFadeRange;
            uniform float distantRtxStart;
            uniform float coveredLodStart;
            uniform uvec4 rimCoverage;
            uniform vec2 rimCenter;
            uniform sampler2D lodDepth;
            uniform sampler2D lodColor;
            uniform sampler2D distantWaterDepth;
            uniform bool hasDistantWater;
            uniform float lodRadius;
            uniform vec4 lodSun;
            uniform vec2 lodProjection;
            uniform bool solidLeaves;
            uniform bool tessellatorColor;
            in vec2 uv;
            out vec4 color;
            bool writtenColor(vec2 point) {
                return !checkRemixAlpha || texture(remixColor, point).a == 1.0;
            }
            vec3 readRemixColor(vec2 point) {
                vec4 outputColor = texture(remixColor, point);
                if (checkRemixAlpha && outputColor.a != 1.0) discard;
                return outputColor.rgb;
            }
            float viewDepth(float depth) {
                float n = clipPlanes.x, f = clipPlanes.y;
                return n * f / (f - depth * (f - n));
            }
            float remixViewDepth(float depth) {
                float n = clipPlanes.x, f = remixFarPlane;
                return n * f / (f - depth * (f - n));
            }
            float hostDepthFromRemix(float depth) {
                if (remixFarPlane == clipPlanes.y || depth <= 0.0 || depth >= 1.0) return depth;
                float z = remixViewDepth(depth);
                float n = clipPlanes.x, f = clipPlanes.y;
                return clamp((f * (z - n)) / (z * (f - n)), 0.0, 1.0);
            }
            // DH and Remix use different clip planes. Compare distances in view space,
            // with room for DLSS pixel footprints and the sub-block water height.
            float lodViewDepth(vec2 coord) {
                float d = texture(lodDepth, coord).r;
                return d > 0.0 && d < 1.0 ? lodProjection.y / (d + lodProjection.x) : -1.0;
            }
            float lodCylinder(float z) {
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                vec3 ray = worldForward + worldRight * plane.x + worldUp * plane.y;
                return z * max(length(ray.xz), abs(ray.y));
            }
            // Apply short-range occlusion only to the raster LOD. Traced surfaces
            // already have visibility, secondary lighting and shadows.
            vec3 shadedLod(vec3 base, float z) {
                const vec2 taps[4] = vec2[4](vec2(1,0),vec2(0,1),vec2(-1,0),vec2(0,-1));
                vec2 stepUv = 2.0 / vec2(textureSize(lodDepth, 0));
                float occlusion = 0.0;
                for (int k = 0; k < 4; ++k) {
                    float delta = z - lodViewDepth(uv + taps[k] * stepUv);
                    occlusion += smoothstep(0.3, 1.5, delta) * (1.0 - smoothstep(3.0, 10.0, delta));
                }
                // Short screen-space sun trace in DH view space. Stop at the viewport
                // and limit thickness so a distant silhouette cannot darken the whole valley.
                float shadow = 0.0;
                if (lodSun.w > 0.0 && z > 0.0) {
                    vec3 dir = vec3(dot(worldRight, lodSun.xyz), dot(worldUp, lodSun.xyz),
                                    dot(worldForward, lodSun.xyz));
                    vec3 point = vec3((uv * 2.0 - 1.0) * projectionSpread, 1.0) * z;
                    for (int i = 1; i <= 8; ++i) {
                        vec3 samplePos = point + dir * (float(i) * 2.5);
                        if (samplePos.z <= 0.0) break;
                        vec2 at = 0.5 + 0.5 * samplePos.xy / (projectionSpread * samplePos.z);
                        if (any(lessThan(at, vec2(0))) || any(greaterThan(at, vec2(1)))) break;
                        float dz = samplePos.z - lodViewDepth(at);
                        shadow = max(shadow, smoothstep(0.25, 1.0, dz) * (1.0 - smoothstep(3.5, 5.0, dz)));
                    }
                }
                return base * (1.0 - 0.055 * occlusion) * (1.0 - 0.34 * lodSun.w * shadow);
            }
            float rimWeight(vec2 point, bool water) {
                float radius = length(point) / lodRadius;
                if (radius <= 0.68) return 0.0;
                float fade = smoothstep(0.68, water ? 0.97 : 1.0, radius);
                if (distantRtxStart <= 0.0) return fade;
                // Cross-fade adjacent sectors so the directional mask has no hard radial edges.
                float sector = atan(point.y, point.x) * (32.0 / 3.14159265359) - 0.5;
                uint a = uint(int(floor(sector)) & 63), b = (a + 1u) & 63u;
                uvec2 mask = water ? rimCoverage.zw : rimCoverage.xy;
                float left = float((mask[a >> 5u] >> (a & 31u)) & 1u);
                float right = float((mask[b >> 5u] >> (b & 31u)) & 1u);
                return fade * (1.0 - mix(left, right, smoothstep(0.0, 1.0, fract(sector))));
            }
            vec3 transitionLand(vec3 lit, float z) {
                if (lodRadius <= 0.0) return lit;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                vec2 ray = worldForward.xz + worldRight.xz * plane.x + worldUp.xz * plane.y;
                float weight = rimWeight(z * ray - rimCenter, false);
                if (weight <= 0.0) return lit;
                float other = lodViewDepth(uv);
                if (other <= 0.0) return lit;
                float gap = abs(other-z);
                float match = 1.0 - smoothstep(0.5, max(1.5, z*0.022), gap);
                if (match <= 0.0) return lit;
                vec4 layer = texture(lodColor, uv);
                if (layer.a <= 0.99) return lit;
                vec3 blended = shadedLod(layer.rgb, other);
                return mix(lit, blended, match * weight);
            }
            // A jittered low-resolution ray can cross a DH silhouette even when
            // its current depth agrees with the center. Use the full-size layer
            // consistently on both sides of a discontinuity.
            bool lodSilhouette(float z) {
                ivec2 size = textureSize(lodDepth, 0);
                if (all(greaterThanEqual(textureSize(remixDepth, 0), size))) return false;
                vec2 stepUv = 1.0 / vec2(size);
                float tolerance = max(1.5, z * 0.022);
                bool edge = false, supported = false;
                for (int axis = 0; axis < 2; ++axis) {
                    if (uv[axis] < stepUv[axis] || uv[axis] + stepUv[axis] >= 1.0) continue;
                    vec2 offset = vec2(0);
                    offset[axis] = stepUv[axis];
                    float a = lodViewDepth(uv - offset), b = lodViewDepth(uv + offset);
                    if (z <= 0.0 && (a > 0.0 || b > 0.0)) return true;
                    supported = supported || min(abs(a-z), abs(b-z)) <= tolerance;
                    edge = edge || abs(a+b-2.0*z) > max(tolerance, abs(a-b) * 0.25);
                }
                return edge && supported;
            }
            bool lodMatches(float distance) {
                float lod = lodViewDepth(uv);
                if (lod <= 0.0) return false;
                float tol = max(0.65, min(lod, distance) * 0.008);
                if (abs(lod - distance) <= tol) return true;
                // Only a reduced ray can straddle multiple DH pixels. A single adjacent
                // hit can be a different mountain behind the foreground silhouette.
                vec2 lodSize = vec2(textureSize(lodDepth, 0));
                vec2 raySize = vec2(textureSize(remixDepth, 0));
                if (all(greaterThanEqual(raySize, lodSize))) return false;
                vec2 center = (floor(uv * raySize) + 0.5) / raySize;
                vec2 offset = (center - uv) * lodSize;
                float estimate = lod;
                for (int axis = 0; axis < 2; ++axis) {
                    if (abs(offset[axis]) < 0.001 || raySize[axis] >= lodSize[axis]) continue;
                    vec2 stepUv = vec2(0.0);
                    stepUv[axis] = 1.0 / lodSize[axis];
                    if (uv[axis] < stepUv[axis] || uv[axis] + stepUv[axis] >= 1.0) return false;
                    float a = lodViewDepth(uv - stepUv), b = lodViewDepth(uv + stepUv);
                    if (a <= 0.0 || b <= 0.0 || abs(a-b) > max(6.0, lod * 0.12)) return false;
                    if (abs(a+b-2.0*lod) > max(tol, abs(a-b) * 0.25)) return false;
                    estimate += offset[axis] * 0.5 * (b-a);
                }
                return abs(estimate - distance) <= tol;
            }
            // Once all visible buffers were submitted, the unjittered DH layer
            // owns coverage outside the clipped inner rim. The current primary
            // ray can belong to a completely different foreground cutout.
            bool coveredLod(float z) {
                if (!reconstructedTerrain || distantRtxStart <= 0.0 || coveredLodStart <= 0.0 || z <= 0.0 || z >= remixFarPlane) return false;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                vec2 ray = worldForward.xz + worldRight.xz * plane.x + worldUp.xz * plane.y;
                return length(z * ray - rimCenter) >= coveredLodStart;
            }
            // DH supplies display coverage. A jittered primary hit only proves
            // that Remix drew the surface, never which display pixel owns it.
            bool tracedLand(float z, float raw, vec2 rayUv) {
                if (distantRtxStart <= 0.0) return false;
                if (raw > 0.0 && coveredLod(z) && texture(lodColor, uv).a > 0.99) return true;
                bool matched = raw > 0.0 && raw < 1.0 && lodMatches(remixViewDepth(raw));
                if (!reconstructedTerrain) return matched && !lodSilhouette(z);
                if (matched) return true;
                // Retain raster lighting for missing and over-budget tiles. Search
                // depth only, keeping the reconstructed color at the original UV.
                ivec2 size = textureSize(remixDepth, 0);
                ivec2 cell = ivec2(rayUv * size);
                float tolerance = max(0.65, z * 0.008);
                for (int y = -1; y <= 1; ++y) for (int x = -1; x <= 1; ++x) {
                    ivec2 tap = cell + ivec2(x,y);
                    if (any(lessThan(tap, ivec2(0))) || any(greaterThanEqual(tap, size))) continue;
                    float d = texelFetch(remixDepth, tap, 0).r;
                    if (d > 0.0 && d < 1.0 && abs(remixViewDepth(d) - z) <= tolerance) return true;
                }
                return false;
            }
            vec3 applyAerialPerspective(vec3 surfaceColor, float distance) {
                if (aerialDensity <= 0.0) return surfaceColor;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                float path = max(0.0, distance * length(vec3(plane, 1.0)) - 36.0);
                if (path <= 0.0) return surfaceColor;
                vec3 ray = worldForward + worldRight * plane.x + worldUp * plane.y;
                const float PI = 3.14159265359;
                float azimuth = dot(ray.xz, ray.xz) < 1e-10 ? 0.25 : (atan(ray.z, -ray.x) + PI * 0.5) / (2.0 * PI);
                float height = float(textureSize(aerialSky, 0).y);
                // Match the sky's horizon color and display transform along this ray.
                vec3 sky = texture(aerialSky, vec2(azimuth, 0.5 * (height - 1.0) / height)).rgb * aerialExposure;
                float extinction = 1.0 - exp(-aerialDensity * path * smoothstep(0.0, 48.0, path));
                vec3 radiance = pow(max(surfaceColor, vec3(0.0)), vec3(2.2));
                vec3 scattered = mix(radiance, sky / (1.083 + sky), extinction);
                return pow(max(scattered, vec3(0.0)), vec3(1.0 / 2.2));
            }
            bool surface(float depth) {
                return depth > 0.0 && depth < 1.0;
            }
            vec3 fadeTerrain(vec3 lit, float distance, ivec2 pixel, sampler2D checkpoint) {
                if (distantRtxStart > 0.0 || distantFadeRange.y <= 0.0) return lit;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                float radial = distance * length(vec3(plane, 1.0));
                if (radial <= distantFadeRange.x) return lit;
                // Use the verified host draw for this layer, before later overlays.
                float weight = smoothstep(distantFadeRange.x, distantFadeRange.y, radial);
                return mix(lit, texelFetch(checkpoint, pixel, 0).rgb, weight);
            }
            uint sectionState(ivec3 section) {
                ivec2 cell = section.xz - sectionGrid.xy;
                int size = sectionGrid.z;
                if (section.y < 0 || section.y >= 16 || any(lessThan(cell, ivec2(0)))
                        || any(greaterThanEqual(cell, ivec2(size)))) return 0u;
                uint column = texelFetch(terrainSections, cell.y * size + cell.x).r;
                return (column >> uint(section.y) & 1u) | (column >> uint(section.y + 15) & 2u);
            }
            bool sectionOwnsColor(float depth, vec2 screenUv, bool matchingRay) {
                vec2 plane = (screenUv * 2.0 - 1.0) * projectionSpread;
                vec3 ray = worldForward + worldRight * plane.x + worldUp * plane.y;
                float distance = viewDepth(depth);
                vec3 pos = sectionEye + ray * (distance + 0.004);
                uint center = sectionState(ivec3(floor(pos / 16.0)));
                if (center >= 2u) return false;
                // Include both sides of the quantized position. A visible pending section anywhere
                // in the interval makes the owner ambiguous, even when the center looks ready.
                float step = min(0.35, max(0.008, 3.0 * distance * distance / (clipPlanes.x * 16777216.0)));
                vec3 error = abs(ray) * step + min(0.06, max(0.004, 0.0004 * distance));
                ivec3 first = ivec3(floor((pos - error) / 16.0));
                ivec3 last = ivec3(floor((pos + error) / 16.0));
                if (all(equal(first, last))) return center == 1u;
                bool ready = center == 1u;
                for (int z = first.z; z <= last.z; z++) {
                    for (int y = first.y; y <= last.y; y++) {
                        for (int x = first.x; x <= last.x; x++) {
                            uint state = sectionState(ivec3(x, y, z));
                            if (state >= 2u) return false;
                            ready = ready || (matchingRay && state == 1u);
                        }
                    }
                }
                return ready;
            }
            // Smooth the actual boundary of the missing volume, including vertical and diagonal
            // neighbors. Reuse the ownership buffer. No additional texture unit or history image.
            float waitingWeight(ivec2 cell, uvec2 bits, float vertical) {
                if (any(lessThan(cell, ivec2(0))) || any(greaterThanEqual(cell, ivec2(sectionGrid.z)))) return 0.0;
                uvec2 state = texelFetch(terrainSections, cell.y * sectionGrid.z + cell.x).rg;
                uvec2 missing = bits & (state.r >> 16u);
                uvec2 early = bits & state.g;
                uvec2 late = bits & (state.g >> 16u);
                vec2 weights = vec2(notEqual(missing, uvec2(0))) + 0.67 * vec2(notEqual(early, uvec2(0)))
                        + 0.25 * vec2(notEqual(late, uvec2(0)));
                return max(weights.x, vertical * weights.y);
            }
            vec3 streamTerrain(vec3 lit, float z, ivec2 pixel) {
                if (!partialTerrain || !hostTerrainColor || !streamingTerrain) return lit;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                vec3 ray = worldForward + worldRight * plane.x + worldUp * plane.y;
                vec3 pos = sectionEye + ray * (z + 0.004);
                ivec3 section = ivec3(floor(pos / 16.0));
                if (section.y < 0 || section.y >= 16) return lit;
                vec3 local = pos - vec3(section) * 16.0 - 8.0;
                ivec3 side = ivec3(sign(local));
                vec3 fade = smoothstep(vec3(0.5), vec3(7.75), abs(local));
                ivec2 cell = section.xz - sectionGrid.xy;
                int otherY = section.y + side.y;
                uvec2 bits = uvec2(1u << uint(section.y), otherY < 0 || otherY >= 16 ? 0u : 1u << uint(otherY));
                float blend = waitingWeight(cell, bits, fade.y);
                blend = max(blend, fade.x * waitingWeight(cell + ivec2(side.x,0), bits, fade.y));
                blend = max(blend, fade.z * waitingWeight(cell + ivec2(0,side.z), bits, fade.y));
                blend = max(blend, fade.x * fade.z * waitingWeight(cell + side.xz, bits, fade.y));
                if (blend <= 0.0) return lit;
                return mix(lit, texelFetch(terrainPreviewColor, pixel, 0).rgb, min(1.0, blend));
            }
            float terrainAt(vec2 point) {
                float depth = texture(terrainDepth, point).r;
                return solidLeaves ? min(depth, texture(solidLeafDepth, point).r) : depth;
            }
            float depthSlope(vec2 axis, float center) {
                float before = terrainAt(uv - axis);
                float after = terrainAt(uv + axis);
                if (!surface(before) || !surface(after)) return 0.0;
                float a = center - before, b = after - center;
                // Bound the change on both sides so leaf silhouettes and terrain steps
                // cannot turn neighboring sunlit geometry into a valid shadow sample.
                float smaller = min(abs(a), abs(b));
                float larger = max(abs(a), abs(b));
                float distance = viewDepth(center);
                return a * b > 0.0 && larger <= 2.5 * smaller
                        && abs(viewDepth(before) - viewDepth(after)) <= 0.065 * distance ? smaller : 0.0;
            }
            float depthTolerance(float distance) {
                return min(0.24, 0.035 + 0.004 * distance);
            }
            float depthConfidence(float traced, float raster, float slope) {
                if (!surface(traced)) return 0.0;
                float distance = viewDepth(raster);
                float error = abs(viewDepth(traced) - distance);
                float tolerance = depthTolerance(distance);
                float exact = 1.0 - smoothstep(tolerance * 0.80, tolerance * 1.65, error);
                if (slope <= 0.0) return exact;
                float sloped = (1.0 - smoothstep(0.75 * slope, 1.65 * slope, abs(traced - raster)))
                        * (1.0 - smoothstep(0.035 * distance, 0.065 * distance, error));
                return max(exact, sloped);
            }
            bool depthMatches(float traced, float raster, float slope) {
                if (!surface(traced)) return false;
                float distance = viewDepth(raster);
                float error = abs(viewDepth(traced) - distance);
                return error <= depthTolerance(distance)
                    || (abs(traced - raster) <= 1.1 * slope && error <= 0.06 * distance);
            }
            float planeDepthGradient(vec2 step, float depth) {
                float before = terrainAt(uv - step);
                float after = terrainAt(uv + step);
                if (!surface(before) || !surface(after)) return 0.0;
                float previous = depth - before, next = after - depth;
                if (previous * next <= 0.0 || abs(previous - next) > 0.125 * max(abs(previous), abs(next))) return 0.0;
                return 0.5 * (previous + next);
            }
            bool coveredPlaneMatchesRay(float traced, float raster, vec2 size, vec2 raySize) {
                if (!surface(traced) || !any(lessThan(raySize, size))) return false;
                vec2 gradient = vec2(planeDepthGradient(vec2(1.0 / size.x, 0.0), raster),
                        planeDepthGradient(vec2(0.0, 1.0 / size.y), raster));
                if (all(equal(gradient, vec2(0)))) return false;
                vec2 rayCenter = (floor(uv * raySize) + 0.5) / raySize;
                if (deferredWater || hasGlass) {
                    float optical = texture(waterMask, rayCenter).r;
                    if (surface(optical) && optical <= raster) return false;
                }
                // Perspective window depth is affine across a projected plane. Test the contributing
                // ray texel in that space so a steep wall cannot switch back to host color as it jitters.
                float expected = raster + dot(gradient, (rayCenter - uv) * size);
                float footprint = dot(abs(gradient), 0.5 * size / raySize);
                return abs(traced - expected) <= footprint;
            }
            bool recoverEdge(vec2 rayUv, vec2 raySize, float raster, float slope, bool terrainOnly, out vec2 recovered) {
                float distance = viewDepth(raster);
                float tolerance = depthTolerance(distance);
                vec2 center = floor(rayUv * raySize) + 0.5;
                float best = 1e6;
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        if (x == 0 && y == 0) continue;
                        vec2 sampleUv = (center + vec2(x, y)) / raySize;
                        if (any(lessThan(sampleUv, vec2(0))) || any(greaterThan(sampleUv, vec2(1)))) continue;
                        vec2 rasterUv = vec2(sampleUv.x, 1.0 - sampleUv.y);
                        float nearby = terrainAt(rasterUv);
                        if (!surface(nearby)) continue;
                        // Opaque recovery cannot borrow radiance from a ray passing through a nearer optical surface.
                        if (deferredWater || hasGlass) {
                            float optical = texture(waterMask, rasterUv).r;
                            if (surface(optical) && optical <= nearby) continue;
                        }
                        if (terrainOnly && (nearby != texture(terrainPreviewDepth, rasterUv).r
                                || any(notEqual(texture(rasterColor, rasterUv), texture(terrainPreviewColor, rasterUv))))) continue;
                        if (!writtenColor(sampleUv)) continue;
                        float candidate = hostDepthFromRemix(texture(remixDepth, sampleUv).r);
                        if (!depthMatches(nearby, raster, slope)
                                || !depthMatches(candidate, nearby, slope)
                                || !depthMatches(candidate, raster, 1.5 * slope)) continue;
                        if (terrainOnly && partialTerrain && !fullyCoveredTerrain && !sectionOwnsColor(nearby, rasterUv, true)) continue;
                        // Prefer the closer depth match, using the pixel offset as a small tie-breaker.
                        float score = abs(viewDepth(candidate) - distance) / tolerance + 0.25 * float(x*x + y*y);
                        if (score < best) {
                            best = score;
                            recovered = sampleUv;
                        }
                    }
                }
                return best < 1e6;
            }
            float visiblePhysicalSurface(ivec2 pixel, float surfaceDepth, bool glass);
            bool changedSinceTerrain(ivec2 pixel, float depth, vec4 colorAtCheckpoint) {
                return hasTerrainPreview && depth == texelFetch(terrainPreviewDepth, pixel, 0).r
                        && any(notEqual(colorAtCheckpoint.rgb, texelFetch(terrainPreviewColor, pixel, 0).rgb));
            }
            bool sameWaterFront(float raster, float mask) {
                // Two independently rasterized D24 planes can differ by a few
                // representable steps, magnified by perspective at the chunk edge.
                if (abs(raster - mask) <= 3.0 / 16777215.0) return true;
                float distance = viewDepth(mask);
                return abs(viewDepth(raster) - distance) <= max(0.006, distance * 0.0004);
            }
            float visibleWater(vec2 point) {
                if (deferredWater) {
                    ivec2 size = textureSize(waterMask, 0);
                    ivec2 pixel = clamp(ivec2(point * vec2(size)), ivec2(0), size - 1);
                    vec2 physical = texelFetch(waterMask, pixel, 0).rg;
                    if (physical.g > 0.5) return 1.0;
                    return visiblePhysicalSurface(pixel, physical.r, false);
                }
                float water = texture(waterMask, point).r;
                float nearest = texture(terrainDepth, point).r;
                float opaque = texture(opaqueDepth, point).r;
                if (!surface(water) || nearest >= opaque
                        || opaque + 0.0000002 < texture(terrainBeforeEntities, point).r) return 1.0;
                if (!sameWaterFront(nearest, water)) return 1.0;
                return water;
            }
            float visiblePhysicalSurface(ivec2 pixel, float surfaceDepth, bool glass) {
                if (!surface(surfaceDepth)) return 1.0;
                // These pairs bracket the same complete host translucent terrain draw.
                float before = texelFetch(opaqueDepth, pixel, 0).r;
                float after = texelFetch(terrainBeforeEntities, pixel, 0).r;
                if (surfaceDepth >= before) return 1.0;
                // A fully clear texel can disappear in Celeritas, leaving either the opaque depth
                // or a farther covered Pass 1 surface (such as another glass or water) behind it.
                bool unchangedGlassDepth = glass && deferredWaterWritesDepth && after == before;
                if (deferredWaterWritesDepth && !unchangedGlassDepth) {
                    float distance = viewDepth(surfaceDepth);
                    float tolerance = max(0.006, distance * 0.0004);
                    float afterDistance = viewDepth(after);
                    if (after >= before || (glass ? afterDistance < distance - tolerance
                            : !sameWaterFront(after, surfaceDepth))) return 1.0;
                }
                if (hasTranslucentFallback && texelFetch(translucentFallbackDepth, pixel, 0).r < before) return 1.0;
                vec4 beforeColor = texelFetch(beforeWaterColor, pixel, 0);
                vec4 afterColor = texelFetch(afterWaterColor, pixel, 0);
                // Keep full RGBA comparison inside the translucent bracket: at midnight,
                // host water over a pitch-black seabed can keep RGB=(0,0,0) while changing alpha.
                bool sameColor = all(equal(beforeColor, afterColor));
                // A clear CTM texel can pass the host depth test without changing its color.
                bool validColorDelta = unchangedGlassDepth ? sameColor
                        : sameColor == hostTranslucentDepthOnly || (glass && deferredWaterWritesDepth && sameColor);
                if (changedSinceTerrain(pixel, before, beforeColor)
                        || !validColorDelta
                        || any(notEqual(beforeColor.rgb, texelFetch(beforeLateColor, pixel, 0).rgb))
                        || any(notEqual(afterColor.rgb, texelFetch(rasterColor, pixel, 0).rgb))
                        || before != texelFetch(beforeLateDepth, pixel, 0).r
                        || after != texelFetch(terrainDepth, pixel, 0).r) return 1.0;
                return surfaceDepth;
            }
            bool hitsAtOrBeyond(float traced, float front) {
                if (traced >= 1.0) return true;
                float distance = viewDepth(front);
                return traced > 0.0 && viewDepth(traced) >= distance - depthTolerance(distance);
            }
            bool hostPreviewMatches(ivec2 center, ivec2 texSize, float depthSample) {
                bool sampleSurface = surface(depthSample);
                ivec2 radius = clamp(ivec2(ceil(vec2(texSize) / vec2(textureSize(remixDepth, 0)))), ivec2(1), ivec2(2));
                for (int dy = -radius.y; dy <= radius.y; dy++) {
                    for (int dx = -radius.x; dx <= radius.x; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        ivec2 p = clamp(center + ivec2(dx, dy), ivec2(0), texSize - 1);
                        float h = texelFetch(terrainPreviewDepth, p, 0).r;
                        if (!sampleSurface) {
                            if (!surface(h)) return true;
                        } else if (surface(h) && depthMatches(depthSample, h, 0.0)) {
                            return true;
                        }
                    }
                }
                return false;
            }
            // DLSS color can contain the lighting dome even on a valid foreground ray.
            // Only remove a mixture verified against both a miss and nearby foreground.
            void cutoutTap(ivec2 tap, float d, ivec2 size, ivec2 cell, float distance, inout vec3 dome, inout vec3 foreground) {
                if (any(lessThan(tap, ivec2(0))) || any(greaterThanEqual(tap, size))) return;
                if (d <= 0.0 || (surface(d) && abs(remixViewDepth(d) - distance) > 0.06 * distance)) return;
                // Tiny holes can contain only mixed samples. Prefer a second sky
                // miss farther along the same direction when available.
                if (d >= 1.0) {
                    ivec2 beyond = clamp(tap + (tap - cell), ivec2(0), size - 1);
                    if (texelFetch(remixDepth, beyond, 0).r >= 1.0) tap = beyond;
                }
                vec4 other = textureLod(remixColor, (vec2(tap) + 0.5) / size, 0.0);
                if (other.a != 1.0) return;
                if (d >= 1.0) {
                    if (dot(other.rgb, other.rgb) > dot(dome, dome)) dome = other.rgb;
                } else if (dot(other.rgb, other.rgb) < dot(foreground, foreground)) {
                    foreground = other.rgb;
                }
            }
            vec3 resolveCutout(vec2 point, vec3 rgb, bool hostSky) {
                ivec2 size = textureSize(remixDepth, 0);
                if (!nightCutouts || all(equal(size, textureSize(remixColor, 0)))) return rgb;
                ivec2 cell = clamp(ivec2(point * size), ivec2(0), size - 1);
                // Use the same nearest sampler as the ownership decision. Recomputing a
                // texel index can select the other side of an exact 3:2 pixel boundary.
                float hit = textureLod(remixDepth, point, 0.0).r;
                if (!surface(hit) || dot(rgb, rgb) < 0.0064) return rgb;
                // Reject continuous surfaces before reading any neighboring color.
                // The four corner blocks contribute only their sampled diagonals.
                vec4 depths;
                vec4 blocks[9];
                // Center the six-texel footprint on the output sample, including subpixel offsets.
                ivec2 center = ivec2(round(point * size));
                // Shifting the gather at borders would change lane indices.
                // cutoutTap ignores lanes outside the texture.
                vec2 origin = vec2(center) / size;
                #define GATHER(I,X,Y) blocks[I] = textureGatherOffset(remixDepth, origin, ivec2(X,Y))
                GATHER(0,-2,-2); GATHER(1,0,-2); GATHER(2,2,-2);
                GATHER(3,-2, 0); GATHER(4,0, 0); GATHER(5,2, 0);
                GATHER(6,-2, 2); GATHER(7,0, 2); GATHER(8,2, 2);
                #undef GATHER
                depths = max(max(blocks[1], blocks[7]), max(blocks[3], blocks[5]));
                depths = max(depths, blocks[4]);
                depths = max(depths, vec4(blocks[0].wy, blocks[2].zx));
                depths = max(depths, vec4(blocks[6].zx, blocks[8].wy));
                if (all(lessThan(depths, vec4(1)))) return rgb;
                vec3 dome = vec3(0);
                vec3 foreground = rgb;
                float distance = remixViewDepth(hit);
                // Constant indices keep the nine gathers in registers. In increasing y,
                // each 2x2 gather contains (w,z) then (x,y). Preserve row order for ties.
                #define TAP(X,Y,I,C) cutoutTap(center + ivec2(X,Y), blocks[I].C, size, cell, distance, dome, foreground)
                TAP(-3,-3,0,w);                 TAP(-1,-3,1,w); TAP( 0,-3,1,z);                 TAP( 2,-3,2,z);
                                TAP(-2,-2,0,y); TAP(-1,-2,1,x); TAP( 0,-2,1,y); TAP( 1,-2,2,x);
                TAP(-3,-1,3,w); TAP(-2,-1,3,z); TAP(-1,-1,4,w); TAP( 0,-1,4,z); TAP( 1,-1,5,w); TAP( 2,-1,5,z);
                TAP(-3, 0,3,x); TAP(-2, 0,3,y); TAP(-1, 0,4,x); TAP( 0, 0,4,y); TAP( 1, 0,5,x); TAP( 2, 0,5,y);
                                TAP(-2, 1,6,z); TAP(-1, 1,7,w); TAP( 0, 1,7,z); TAP( 1, 1,8,w);
                TAP(-3, 2,6,x);                 TAP(-1, 2,7,x); TAP( 0, 2,7,y);                 TAP( 2, 2,8,y);
                #undef TAP
                if (dot(dome, dome) < 0.01 || dot(rgb, rgb) > 2.25 * dot(dome, dome)) return rgb;
                // A subpixel silhouette can lack any clean foreground tap. When raster
                // also sees sky, keep its stars instead of painting the edge with the dome.
                if (hostSky) {
                    float coverage = dot(rgb, dome) / dot(dome, dome);
                    if (coverage > 0.32 && length(rgb - coverage * dome) < 0.035) discard;
                }
                vec3 span = dome - foreground;
                vec3 delta = rgb - foreground;
                float fraction = dot(delta, span) / max(dot(span, span), 0.0001);
                // The reference may itself contain foreground. Allow limited extrapolation.
                if (fraction <= 0.0 || fraction > 1.5) return rgb;
                float error = length(delta - fraction * span);
                float weight = 1.0 - smoothstep(0.025, 0.065, error);
                return mix(rgb, foreground, weight * smoothstep(0.02, 0.08, length(delta)));
            }
            bool skyEdgeBleed(ivec2 pixel, vec2 rayUv, float traced) {
                ivec2 size = textureSize(terrainPreviewDepth, 0);
                ivec2 raySize = textureSize(remixDepth, 0);
                ivec2 cell = clamp(ivec2(floor(rayUv * vec2(raySize))), ivec2(0), raySize - 1);
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        ivec2 neighborCell = cell + ivec2(dx, dy);
                        if (any(lessThan(neighborCell, ivec2(0))) || any(greaterThanEqual(neighborCell, raySize))) continue;
                        if (texelFetch(remixDepth, neighborCell, 0).r >= 1.0) {
                            // A shared ray alone cannot distinguish an interior cutout from open sky.
                            return hostPreviewMatches(pixel, size, traced);
                        }
                    }
                }
                return false;
            }
            bool adjacentHostSky(ivec2 pixel, ivec2 size) {
                const ivec2 offsets[4] = ivec2[4](ivec2(-1, 0), ivec2(1, 0), ivec2(0, -1), ivec2(0, 1));
                for (int i = 0; i < 4; i++) {
                    if (texelFetch(terrainPreviewDepth, clamp(pixel + offsets[i], ivec2(0), size - 1), 0).r >= 1.0) return true;
                }
                return false;
            }
            // The two-sided gradient vanishes at open sky. Verify a one-sided plane before
            // borrowing an interior sample, including when the coarse depth hit is jittered.
            bool recoverDistantPlane(ivec2 pixel, ivec2 size, vec2 raySize, float depth, bool interior, out vec2 recovered) {
                const ivec2 axes[4] = ivec2[4](ivec2(1,0), ivec2(-1,0), ivec2(0,1), ivec2(0,-1));
                for (int i = 0; i < 4; i++) {
                    ivec2 step = axes[i];
                    ivec2 outside = pixel - step, inside = pixel + 2 * step;
                    if (any(lessThan(min(outside, inside), ivec2(0))) || any(greaterThanEqual(max(outside, inside), size))) continue;
                    float opposite = texelFetch(terrainPreviewDepth, outside, 0).r;
                    if (!interior && opposite < 1.0) continue;
                    float d1 = texelFetch(terrainPreviewDepth, pixel + step, 0).r;
                    float d2 = texelFetch(terrainPreviewDepth, inside, 0).r;
                    if (!surface(d1) || !surface(d2)) continue;
                    float gradient = 0.5 * (d2 - depth);
                    float tolerance = max(2.0 / 16777216.0, abs(gradient) * 0.125);
                    if (abs(d1 - depth - gradient) > tolerance) continue;
                    if (interior && (!surface(opposite) || abs(depth - opposite - gradient) > tolerance)) continue;
                    if (d2 != texelFetch(terrainDepth, inside, 0).r
                            || changedSinceTerrain(inside, d2, texelFetch(rasterColor, inside, 0))) continue;
                    if (deferredWater || hasGlass) {
                        float optical = texelFetch(waterMask, inside, 0).r;
                        if (surface(optical) && optical <= d2) continue;
                    }
                    vec2 point = (vec2(inside) + 0.5) / vec2(size);
                    if (partialTerrain && !fullyCoveredTerrain && !sectionOwnsColor(d2, point, true)) continue;
                    point.y = 1.0 - point.y;
                    float candidate = hostDepthFromRemix(texture(remixDepth, point).r);
                    if (!surface(candidate) || !writtenColor(point)) continue;
                    float footprint = dot(abs(vec2(step)), vec2(size) / raySize);
                    if (!depthMatches(candidate, d2, 0.0)
                            && abs(candidate - d2) > abs(gradient) * footprint + 2.0 / 16777216.0) continue;
                    recovered = point;
                    return true;
                }
                return false;
            }
            bool clearGlassInFront(float depth, float background) {
                return surface(depth) && (depth <= background || viewDepth(depth) - viewDepth(background) <= 0.006);
            }
            bool visibleClearGlass(ivec2 pixel, float depth, float previewDepth, float traced, float background) {
                float finalDepth = texelFetch(terrainDepth, pixel, 0).r;
                vec4 finalColor = texelFetch(rasterColor, pixel, 0);
                vec4 backgroundColor = texelFetch(beforeLateColor, pixel, 0);
                if (changedSinceTerrain(pixel, background, backgroundColor)) return false;
                if (deferredWater) {
                    if (hasTranslucentFallback && texelFetch(translucentFallbackDepth, pixel, 0).r < background) return false;
                    if (background != texelFetch(opaqueDepth, pixel, 0).r
                            || finalDepth != texelFetch(terrainBeforeEntities, pixel, 0).r
                            || any(notEqual(backgroundColor, texelFetch(beforeWaterColor, pixel, 0)))
                            || any(notEqual(finalColor, texelFetch(afterWaterColor, pixel, 0)))) return false;
                    // A covered physical layer behind this pane can change both the host depth and the traced hit.
                    if (finalDepth < depth && !depthMatches(finalDepth, depth, 0.0)) return false;
                    if (background == previewDepth && (background != finalDepth || any(notEqual(backgroundColor, finalColor)))
                            && hitsAtOrBeyond(traced, depth)) return true;
                } else if (background != finalDepth || any(notEqual(backgroundColor, finalColor))) {
                    return false;
                }
                // An entity may have replaced the preview depth before the first raster checkpoint.
                if (surface(background) && depthMatches(traced, background, 0.0)) return true;
                if ((fullyCoveredTerrain || partialTerrain) && background == previewDepth
                        && hitsAtOrBeyond(traced, depth)) return true;
                return background == previewDepth && (depthMatches(traced, depth, 0.0)
                        || (background >= 1.0 && traced >= 1.0));
            }
            vec2 remixUv(vec2 screenUv) {
                return vec2(screenUv.x, 1.0 - screenUv.y);
            }
            bool enclosedCutoutForeground(ivec2 pixel, ivec2 size, float traced) {
                if (!surface(traced)) return false;
                ivec2 radius = clamp(ivec2(ceil(vec2(size) / vec2(textureSize(remixDepth, 0)))), ivec2(1), ivec2(2));
                bool left = false, right = false;
                for (int d = 1; d <= radius.x; d++) {
                    if (pixel.x - d >= 0) {
                        float l = texelFetch(terrainPreviewDepth, pixel - ivec2(d, 0), 0).r;
                        if (surface(l) && depthMatches(traced, l, 0.0)) left = true;
                    }
                    if (pixel.x + d < size.x) {
                        float r = texelFetch(terrainPreviewDepth, pixel + ivec2(d, 0), 0).r;
                        if (surface(r) && depthMatches(traced, r, 0.0)) right = true;
                    }
                }
                if (left && right) return true;
                bool down = false, up = false;
                for (int d = 1; d <= radius.y; d++) {
                    if (pixel.y - d >= 0) {
                        float b = texelFetch(terrainPreviewDepth, pixel - ivec2(0, d), 0).r;
                        if (surface(b) && depthMatches(traced, b, 0.0)) down = true;
                    }
                    if (pixel.y + d < size.y) {
                        float t = texelFetch(terrainPreviewDepth, pixel + ivec2(0, d), 0).r;
                        if (surface(t) && depthMatches(traced, t, 0.0)) up = true;
                    }
                }
                return down && up;
            }
            bool recoverGlassEdge(ivec2 pixel, vec2 physical, float traced, inout vec2 tracedUv) {
                if ((!fullyCoveredTerrain && !(partialTerrain && physical.g > 0.5))
                        || !repairEdges || !surface(traced) || traced >= physical.r) return false;
                ivec2 size = textureSize(terrainDepth, 0);
                ivec2 raySize = textureSize(remixDepth, 0);
                if (!hostPreviewMatches(pixel, size, traced)) return false;
                vec2 rayCenter = floor(tracedUv * vec2(raySize)) + 0.5;
                bool reduced = any(lessThan(raySize, size));
                vec2 offsets[12] = vec2[12](
                        vec2(-1, 0), vec2(1, 0), vec2(0, -1), vec2(0, 1),
                        vec2(-1, -1), vec2(1, -1), vec2(-1, 1), vec2(1, 1),
                        vec2(-2, 0), vec2(2, 0), vec2(0, -2), vec2(0, 2));
                int count = reduced ? 12 : 8;
                for (int index = 0; index < count; index++) {
                    vec2 ray = (rayCenter + offsets[index]) / vec2(raySize);
                    if (any(lessThan(ray, vec2(0))) || any(greaterThan(ray, vec2(1)))) continue;
                    ivec2 neighbor = clamp(ivec2(remixUv(ray) * vec2(size)), ivec2(0), size - 1);
                    vec2 nearby = texelFetch(waterMask, neighbor, 0).rg;
                    if (nearby.g != physical.g || !surface(nearby.r) || !depthMatches(nearby.r, physical.r, 0.0)) continue;
                    if (!writtenColor(ray)) continue;
                    float hit = hostDepthFromRemix(texture(remixDepth, ray).r);
                    if (!hitsAtOrBeyond(hit, nearby.r) || !hitsAtOrBeyond(hit, physical.r)) continue;
                    if (physical.g > 1.5) {
                        float background = texelFetch(beforeLateDepth, neighbor, 0).r;
                        if (!clearGlassInFront(nearby.r, background)
                                || !visibleClearGlass(neighbor, nearby.r,
                                        texelFetch(terrainPreviewDepth, neighbor, 0).r, hit, background)
                                || !visibleClearGlass(pixel, physical.r,
                                        texelFetch(terrainPreviewDepth, pixel, 0).r, hit,
                                        texelFetch(beforeLateDepth, pixel, 0).r)) continue;
                    } else if (!surface(visiblePhysicalSurface(neighbor, nearby.r, true))) continue;
                    // Sample the verified glass ray. A foreground ray at this pixel has no proven glass color.
                    tracedUv = ray;
                    return true;
                }
                // Sub-ray-pixel cutout holes enclosed on opposite sides by a covered foreground frame
                // cannot find a clean neighbor glass ray; keep the reconstructed RTX frame+glass pixel
                // instead of discarding to raw sky or un-raytraced host glass on alternating jitter frames.
                if (enclosedCutoutForeground(pixel, size, traced)) {
                    if (partialTerrain && !fullyCoveredTerrain && !sectionOwnsColor(traced, uv, true)) return false;
                    if (physical.g > 1.5) {
                        return visibleClearGlass(pixel, physical.r,
                                texelFetch(terrainPreviewDepth, pixel, 0).r, physical.r,
                                texelFetch(beforeLateDepth, pixel, 0).r);
                    }
                    return true;
                }
                return false;
            }
            bool validWaterRay(vec2 screenUv, float water) {
                vec2 point = remixUv(screenUv);
                return writtenColor(point) && hitsAtOrBeyond(hostDepthFromRemix(texture(remixDepth, point).r), water);
            }
            vec3 waterColor(float water) {
                bool centerValid = validWaterRay(uv, water);
                if (!repairEdges) {
                    if (!centerValid) discard;
                    return readRemixColor(remixUv(uv));
                }
                vec2 pixel = 1.0 / vec2(textureSize(terrainDepth, 0));
                vec2 footprint = max(pixel, 1.0 / vec2(textureSize(remixDepth, 0)));
                vec2 axes[4] = vec2[4](vec2(-1, 0), vec2(1, 0), vec2(0, -1), vec2(0, 1));
                vec2 inward = vec2(0.0);
                for (int index = 0; index < 4; index++) {
                    vec2 axis = axes[index];
                    if (!surface(visibleWater(uv + axis * footprint))) inward -= axis;
                }
                vec2 samplePoint = uv;
                if (dot(inward, inward) > 0.0 || !centerValid) {
                    vec2 towardWater = clamp(inward, vec2(-1), vec2(1));
                    vec2 candidate = uv + towardWater * footprint;
                    float nearby = visibleWater(candidate);
                    if (surface(nearby) && validWaterRay(candidate, nearby)) {
                        samplePoint = candidate;
                        centerValid = true;
                    }
                }
                if (!centerValid) {
                    for (int index = 0; index < 4; index++) {
                        vec2 candidate = uv + axes[index] * footprint;
                        float nearby = visibleWater(candidate);
                        if (surface(nearby) && validWaterRay(candidate, nearby)) {
                            samplePoint = candidate;
                            centerValid = true;
                            break;
                        }
                    }
                }
                if (!centerValid) discard;
                return readRemixColor(remixUv(samplePoint));
            }
            // Only the outer ring of a verified host water surface can transition
            // to DH. Match vertical height, since the same 1/9-block offset can
            // translate into many blocks of ray distance at grazing angles.
            vec3 transitionWater(vec3 lit, float z) {
                if (lodRadius <= 0.0) return lit;
                vec2 plane = (uv * 2.0 - 1.0) * projectionSpread;
                vec3 ray = worldForward + worldRight * plane.x + worldUp * plane.y;
                float weight = rimWeight(z * ray.xz - rimCenter, true);
                if (weight <= 0.0 || ray.y >= -0.015) return lit;
                float other = lodViewDepth(uv);
                if (other <= 0.0 || abs(other-z) > 0.08*z) return lit;
                float dy = (other-z) * ray.y;
                if (dy < -0.05 || dy > 0.23) return lit;
                vec4 layer = texture(lodColor, uv);
                if (layer.a <= 0.0) return lit;
                return mix(lit, layer.rgb, weight * 0.88);
            }
            vec3 scatterWaterColumn(vec3 rayColor, float thickness) {
                if (waterView.w <= 0.0) return rayColor;
                vec3 view = vec3((uv * 2.0 - 1.0) * projectionSpread, 1.0);
                float rayLength = length(view);
                float incidence = clamp(-dot(view, waterView.xyz) / rayLength, 0.0, 1.0);
                float path = thickness < 0.0 ? 24.0 : thickness * rayLength;
                // Accumulate scattered daylight through the water column and retain grazing reflections.
                float scattering = 0.26 * waterScatteringScale * waterView.w * (1.0 - exp(-0.22 * path))
                    * smoothstep(0.02, 0.52, incidence);
                return mix(rayColor, vec3(0.29, 0.36, 0.42) * waterView.w, scattering);
            }
            vec3 scatterWater(vec3 rayColor, float water) {
                float bottom = texture(opaqueDepth, uv).r;
                return scatterWaterColumn(rayColor, surface(bottom) ? max(0.0, viewDepth(bottom) - viewDepth(water)) : -1.0);
            }
            // Transmitted rays can hit the bed or sky. Only the submitted water mesh
            // authorizes this test, never a DH color or a neighboring land pixel.
            bool distantWaterFront(float lod, float raw, out float front) {
                if (!hasDistantWater || raw <= 0.0) return false;
                float d = texelFetch(distantWaterDepth, ivec2(gl_FragCoord.xy), 0).r;
                if (!surface(d)) return false;
                front = remixFarPlane / (remixFarPlane - d * (remixFarPlane - 1.0));
                vec3 view = vec3((uv * 2.0 - 1.0) * projectionSpread, 1.0);
                float dy = -dot(view, waterView.xyz);
                if (dy <= 0.0) return false;
                // DH tops are 1/9 + 0.02 blocks higher. Stop at foreground banks.
                if (lod > 0.0 && (front - lod) * dy > 0.22) return false;
                if (coveredLod(front)) return true;
                float hit = remixViewDepth(raw);
                // At low depth resolution compare against the same plane at the
                // actual Y-flipped ray texel center, never expand tolerance across a shoreline.
                if (raw < 1.0 && hit < front - depthTolerance(front)) {
                    vec2 size = vec2(textureSize(remixDepth, 0));
                    vec2 center = remixUv((floor(remixUv(uv) * size) + 0.5) / size);
                    float nearby = texture(distantWaterDepth, center).r;
                    if (!surface(nearby)) return false;
                    float other = remixFarPlane / (remixFarPlane - nearby * (remixFarPlane - 1.0));
                    float slope = -dot(vec3((center * 2.0 - 1.0) * projectionSpread, 1.0), waterView.xyz);
                    if (abs(other * slope - front * dy) > 0.15 || hit < other - depthTolerance(other)) return false;
                }
                return true;
            }
            vec3 shadeDistantWater(float lod, float front, vec3 rgb) {
                float column = lod > front + 0.25 ? lod - front : -1.0;
                return applyAerialPerspective(scatterWaterColumn(rgb, column), front);
            }
            // Coverage belongs to the raster grid. A coarse miss is evidence of a
            // possible lighting-dome contribution, never a source of display color.
            bool nearbyMiss(ivec2 ray, ivec2 size) {
                vec2 rs = vec2(textureSize(remixDepth, 0));
                vec2 tile = round((vec2(ray) + 0.5) * rs / (8.0 * vec2(size)));
                vec2 at = tile / vec2(textureSize(skyMissTiles, 0));
                vec4 a = textureGatherOffset(skyMissTiles, at, ivec2(-1,-1));
                vec4 b = textureGatherOffset(skyMissTiles, at, ivec2( 1,-1));
                vec4 c = textureGatherOffset(skyMissTiles, at, ivec2(-1, 1));
                vec4 d = textureGatherOffset(skyMissTiles, at, ivec2( 1, 1));
                return any(greaterThan(max(max(a,b),max(c,d)), vec4(0.5)));
            }
            // Atmospheric night dome and cloud light follow Rayleigh/Mie cyan-blue ordering (B > G > R,
            // with G near the midpoint between R and B). Reject pink/lavender/magenta foliage (G <= R),
            // neutral grey/stone, green leaves, warm torchlight, and saturated pure blue.
            float skyDomeWeight(vec3 c) {
                float peak = max(max(c.r, c.g), c.b);
                float cool = c.b - c.r;
                if (cool <= 0.0 || c.b <= c.g) return 0.0;
                float blueRatio = cool / max(c.b, 0.001);
                float greenPos = (c.g - c.r) / cool;
                return smoothstep(0.058, 0.12, peak)
                        * (1.0 - smoothstep(0.68, 0.90, peak))
                        * smoothstep(0.025, 0.060, cool)
                        * smoothstep(0.075, 0.14, blueRatio)
                        * smoothstep(0.12, 0.28, greenPos)
                        * (1.0 - smoothstep(0.75, 0.92, greenPos));
            }
            // A second layer of leaves may fill every raster hole. Estimate both
            // ends of the mixture on the stable display grid, even for DLAA.
            vec3 layeredCutout(ivec2 pixel, ivec2 ray, ivec2 size, vec3 rgb) {
                float strength = skyDomeWeight(rgb);
                if (strength <= 0.0 || !nearbyMiss(ray,size)) return rgb;
                vec3 dome = vec3(0), dark = rgb;
                const vec3 luma = vec3(0.2126,0.7152,0.0722);
                const ivec2 axes[8] = ivec2[8](ivec2(1,0),ivec2(-1,0),ivec2(0,1),ivec2(0,-1),
                        ivec2(1,1),ivec2(-1,1),ivec2(1,-1),ivec2(-1,-1));
                for (int k=1; k<=16; k*=2) for (int i=0; i<8; ++i) {
                    ivec2 offset = axes[i]*k;
                    ivec2 tap = ray + offset * ivec2(1,-1);
                    if (any(lessThan(tap,ivec2(0))) || any(greaterThanEqual(tap,size))) continue;
                    vec4 v = texelFetch(remixColor,tap,0);
                    if (checkRemixAlpha && v.a != 1.0) continue;
                    if (k <= 4 && skyDomeWeight(v.rgb) > 0.20 && v.b < 0.9 && dot(v.rgb,luma) > dot(dome,luma)) dome = v.rgb;
                    if (surface(texelFetch(terrainDepth,pixel + offset,0).r)
                            && dot(v.rgb,v.rgb) < dot(dark,dark)) dark = v.rgb;
                }
                if (dot(dome,dome) < 0.01 || dot(dark,dark) > 0.04) return rgb;
                vec3 span = dome-dark, delta = rgb-dark;
                float f = dot(delta,span)/max(dot(span,span),0.0001);
                // Clouds and the open dome have different luminance. Bound
                // their angular difference as well as the absolute error.
                float error = length(delta-f*span)/max(0.4,length(delta));
                float weight = (1.0-smoothstep(0.16,0.28,error))
                        * strength
                        * smoothstep(0.01,0.03,dot(dome,dome))
                        * (1.0-smoothstep(0.01,0.04,dot(dark,dark)))
                        * smoothstep(0.03,0.12,f) * (1.0-smoothstep(1.75,2.75,f));
                return mix(rgb,dark,weight);
            }
            // A bright reconstruction spike can land on either side of a silhouette. Require
            // a genuine sky step, a continuous foreground plane and two agreeing interior colors.
            vec3 boundSkyRim(ivec2 pixel, float host, vec3 rgb) {
                if (!reconstructedTerrain || !repairEdges || nightCutouts || min(rgb.r,min(rgb.g,rgb.b)) < 0.39)
                    return rgb;
                ivec2 size = textureSize(terrainDepth, 0);
                if (any(lessThan(pixel,ivec2(2))) || any(greaterThanEqual(pixel,size-2))) return rgb;
                bool foreground = surface(host);
                vec4 border = vec4(texelFetchOffset(terrainDepth,pixel,0,ivec2(1,0)).r,
                                   texelFetchOffset(terrainDepth,pixel,0,ivec2(-1,0)).r,
                                   texelFetchOffset(terrainDepth,pixel,0,ivec2(0,1)).r,
                                   texelFetchOffset(terrainDepth,pixel,0,ivec2(0,-1)).r);
                bvec4 stepMask = foreground ? greaterThanEqual(border,vec4(1.0)) : lessThan(border,vec4(1.0));
                if (!any(stepMask)) return rgb;
                ivec2 side = stepMask.x ? ivec2(1,0) : stepMask.y ? ivec2(-1,0)
                        : stepMask.z ? ivec2(0,1) : ivec2(0,-1);
                ivec2 inward = foreground ? -side : side;
                float d1 = texelFetch(terrainDepth,pixel+inward,0).r;
                float d2 = texelFetch(terrainDepth,pixel+2*inward,0).r;
                if (!surface(d1) || !surface(d2)) return rgb;
                if (foreground) {
                    float slope = 0.5 * (d2-host);
                    if (abs(d1-host-slope) > max(4.0/16777216.0,0.15*abs(slope))) return rgb;
                } else if (texelFetch(terrainDepth,pixel-inward,0).r < 1.0
                        || abs(viewDepth(d1)-viewDepth(d2)) > 0.035*viewDepth(d1)) return rgb;
                if (hasTerrainPreview && (texelFetch(terrainPreviewDepth,pixel+inward,0).r != d1
                        || texelFetch(terrainPreviewDepth,pixel+2*inward,0).r != d2
                        || texelFetch(terrainPreviewDepth,pixel-inward,0).r < 1.0)) return rgb;
                if ((hasGlass || deferredWater) && (texelFetch(waterMask,pixel+inward,0).r <= d1
                        || texelFetch(waterMask,pixel+2*inward,0).r <= d2)) return rgb;
                ivec2 ray = ivec2(pixel.x, size.y-1-pixel.y), tap = ivec2(inward.x,-inward.y);
                vec4 sky = texelFetch(remixColor, ray-tap, 0);
                vec4 a = texelFetch(remixColor, ray+tap, 0);
                vec4 b = texelFetch(remixColor, ray+2*tap, 0);
                if (checkRemixAlpha && min(sky.a,min(a.a,b.a)) < 1.0) return rgb;
                if (dot(a.rgb-b.rgb,a.rgb-b.rgb) > 0.045) return rgb;
                vec3 high = max(sky.rgb, max(a.rgb,b.rgb));
                vec3 excess = rgb-high;
                float spike = min(excess.r,min(excess.g,excess.b));
                if (spike <= 0.018) return rgb;
                // Keep painted highlights and thin wires that exist in the original raster color.
                if (foreground && hostTerrainColor) {
                    vec3 delta = texelFetch(terrainPreviewColor,pixel,0).rgb
                            - texelFetch(terrainPreviewColor,pixel+inward,0).rgb;
                    if (min(delta.r,min(delta.g,delta.b)) > 0.14) return rgb;
                }
                return mix(rgb,high,smoothstep(0.018,0.085,spike));
            }
            // Reconstructed color lives on the display grid. A jittered primary ray can
            // miss this pixel even at 1:1 (DLAA); use the raster silhouette for coverage.
            bool displayEdge(ivec2 pixel, float host, float hit, bool verified, out vec3 lit) {
                if (!reconstructedTerrain || hit <= 0.0) return false;
                ivec2 size = textureSize(terrainDepth, 0);
                if (any(lessThan(size, ivec2(4)))) return false;
                bool sky = !surface(host);
                if (sky && !surface(hit) && nightCutouts) return false;
                float z = viewDepth(sky ? hit : host);
                // A foreground ray is valid only if it is distinct from the nearby raster silhouette.
                // Four gathers cover the 4x4 display footprint without sampling the jittered depth.
                vec2 point = vec2(clamp(pixel,ivec2(2),size-2)) / vec2(size);
                vec4 a = textureGatherOffset(terrainDepth, point, ivec2(-1,-1));
                vec4 b = textureGatherOffset(terrainDepth, point, ivec2( 1,-1));
                vec4 c = textureGatherOffset(terrainDepth, point, ivec2(-1, 1));
                vec4 d = textureGatherOffset(terrainDepth, point, ivec2( 1, 1));
                vec4 outside = max(max(a,b),max(c,d));
                vec4 inside = min(min(a,b),min(c,d));
                float nearest = min(min(inside.x,inside.y),min(inside.z,inside.w));
                float farthest = max(max(outside.x,outside.y),max(outside.z,outside.w));
                if (!surface(nearest)) return false;
                bool boundary = viewDepth(farthest) >= viewDepth(nearest)*(nightCutouts ? 1.06 : 1.20);
                // A cutout can reveal another face at almost the same distance.
                // For verified coverage the display sample remains valid on a miss.
                if (!boundary && (sky || !verified || (!nightCutouts && surface(hit)))) return false;
                if (sky) {
                    // Preserve isolated RTX-only geometry away from the raster edge.
                    if (!surface(hit) || viewDepth(nearest) <= z * 1.08) discard;
                    return false;
                }
                if (surface(hit) && viewDepth(hit) < viewDepth(nearest) * 0.90) return false;
                ivec2 ray = ivec2(pixel.x, size.y - 1 - pixel.y);
                vec3 rgb = texelFetch(remixColor, ray, 0).rgb;
                if (!verified && !depthMatches(hit, host, 0.0)) {
                    // Forge lacks the complete-section proof. Require a nearby ray on this face.
                    ivec2 rs = textureSize(remixDepth, 0);
                    ivec2 center = ivec2((vec2(ray) + 0.5) * vec2(rs) / vec2(size));
                    bool supported = false;
                    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                        ivec2 q = clamp(center + ivec2(i,j), ivec2(0), rs-1);
                        float h = hostDepthFromRemix(texelFetch(remixDepth, q, 0).r);
                        supported = supported || depthMatches(h, host, 0.0);
                    }
                    if (!supported) return false;
                }
                if (nightCutouts) rgb = layeredCutout(pixel, ray, size, rgb);
                else if (farthest >= 1.0) rgb = boundSkyRim(pixel,host,rgb);
                lit = applyAerialPerspective(transitionLand(rgb,z),z);
                if (hasTerrainPreview) lit = streamTerrain(fadeTerrain(lit,z,pixel,terrainPreviewColor),z,pixel);
                return true;
            }
            """, """
            void main() {
                vec2 tracedUv = vec2(uv.x, 1.0 - uv.y);
                // The coverage table is unused in whole-frame mode, so its texture unit holds the proof.
                if (directProofGroups != 0u && all(equal(texelFetch(terrainSections, 0).rg, uvec2(0u, directProofGroups)))) {
                    ivec2 pixel = ivec2(gl_FragCoord.xy);
                    if (preserveHand) {
                        if ((hasHandDepth && texelFetch(solidLeafDepth, pixel, 0).r < 1.0)
                                || any(notEqual(texelFetch(beforeHandColor, pixel, 0).rgb, texelFetch(rasterColor, pixel, 0).rgb))) {
                            discard;
                        }
                    }
                    ivec2 ray = ivec2(pixel.x, textureSize(remixColor, 0).y - pixel.y - 1);
                    vec3 rgb = texelFetch(remixColor, ray, 0).rgb;
                    bool nativeDepth = all(equal(textureSize(remixDepth, 0), textureSize(remixColor, 0)));
                    // Match DirectFrameProof exactly, including odd DLSS dimensions and flipped Y.
                    if (earlyPass0 && !nativeDepth) {
                        ivec2 depthSize = textureSize(remixDepth, 0);
                        ivec2 mapped = clamp(ivec2((vec2(pixel) + 0.5) * vec2(depthSize) / vec2(textureSize(remixColor, 0))),
                                ivec2(0), depthSize - 1);
                        ray = ivec2(mapped.x, depthSize.y - mapped.y - 1);
                    }
                    float rayDepthRaw = nativeDepth || earlyPass0 ? texelFetch(remixDepth, ray, 0).r : texture(remixDepth, tracedUv).r;
                    float rayDepth = hostDepthFromRemix(rayDepthRaw);
                    float hostDepth = earlyPass0 ? rayDepth : texelFetch(terrainDepth, pixel, 0).r;
                    // Upstream's full color overlay, gated by GTNH's frame proof and hand mask.
                    if (nativeRtxSky && !earlyPass0) rgb = boundSkyRim(pixel,hostDepth,rgb);
                    if (upstreamColor && !earlyPass0) {
                        color = vec4(rgb, 1.0);
                        gl_FragDepth = hostDepth;
                        return;
                    }
                    if (!earlyPass0 && lodRadius > 0.0 && !surface(hostDepth)) {
                        float z = lodViewDepth(uv);
                        float waterFront;
                        if (distantWaterFront(z, rayDepthRaw, waterFront)) {
                            color = vec4(shadeDistantWater(z, waterFront, rgb), 1.0);
                            gl_FragDepth = hostDepth;
                            return;
                        }
                        if (z <= 0.0 && distantRtxStart > 0.0 && surface(rayDepthRaw)
                                && lodCylinder(remixViewDepth(rayDepthRaw)) >= distantRtxStart && lodSilhouette(z)) discard;
                        if (z > 0.0 && lodCylinder(z) >= 0.4 * lodRadius) {
                            bool tracedLod = tracedLand(z, rayDepthRaw, tracedUv);
                            if (tracedLod) {
                                color = vec4(applyAerialPerspective(rgb, z), 1.0);
                                gl_FragDepth = hostDepth;
                                return;
                            }
                            vec4 layer = texture(lodColor, uv);
                            if (layer.a > 0.99) {
                                color = vec4(applyAerialPerspective(shadedLod(layer.rgb, z), z), 1.0);
                                gl_FragDepth = hostDepth;
                                return;
                            }
                            discard;
                        }
                    }
                    vec3 edgeColor;
                    if (!earlyPass0 && !nativeRtxSky && displayEdge(pixel,hostDepth,rayDepth,true,edgeColor)) {
                        color = vec4(edgeColor,1.0);
                        gl_FragDepth = hostDepth;
                        return;
                    }
                    // A sky miss carries the lighting dome, not the visible sky drawn before terrain,
                    // unless upstream native RTX sky output is active.
                    if (earlyPass0) {
                        if (preserveBackground && rayDepth >= 1.0) discard;
                    } else if (!surface(hostDepth)) {
                        if (nativeRtxSky) {
                            color = vec4(rgb, 1.0);
                            gl_FragDepth = 1.0;
                            return;
                        }
                        if (!surface(rayDepth) || (!nativeDepth && skyEdgeBleed(pixel, tracedUv, rayDepth))) {
                            if (preserveBackground || !nativeDepth) discard;
                        }
                    }
                    // A complete output texture can still contain sky behind a host wall.
                    // Depth-only passes have no raster RGB to restore.
                    bool missedHost = !earlyPass0 && surface(hostDepth) && !surface(rayDepth);
                    if (missedHost && nativeDepth && hostTerrainColor) discard;
                    if (!nativeDepth && surface(rayDepth)) rgb = resolveCutout(tracedUv, rgb, !earlyPass0 && !surface(hostDepth));
                    float outDepth = (earlyPass0 || (nativeDepth && !missedHost)) ? rayDepth : hostDepth;
                    if (surface(outDepth) && (aerialDensity > 0.0 || distantFadeRange.y > 0.0 || lodRadius > 0.0)) {
                        float distance = viewDepth(surface(hostDepth) ? hostDepth : outDepth);
                        if (surface(hostDepth) && !missedHost) rgb = transitionLand(rgb, distance);
                        rgb = applyAerialPerspective(rgb, distance);
                        if (surface(hostDepth)) rgb = fadeTerrain(rgb, distance, pixel, terrainPreviewColor);
                    }
                    color = vec4(rgb, 1.0);
                    gl_FragDepth = outDepth;
                    return;
                }
                if (earlyPass0) discard;
                float tracedRaw = texture(remixDepth, tracedUv).r;
                float traced = hostDepthFromRemix(tracedRaw);
                if (!writtenColor(tracedUv)) discard;
                if (preserveHand) {
                    ivec2 pixel = ivec2(gl_FragCoord.xy);
                    // The leaf-depth sampler is free while the hand framebuffer is active.
                    if ((hasHandDepth && texelFetch(solidLeafDepth, pixel, 0).r < 1.0)
                            || any(notEqual(texelFetch(beforeHandColor, pixel, 0).rgb, texelFetch(rasterColor, pixel, 0).rgb))) {
                        discard;
                    }
                }
                if (deferredWater || hasGlass) {
                    ivec2 pixel = ivec2(gl_FragCoord.xy);
                    vec2 physical = texelFetch(waterMask, pixel, 0).rg;
                    if (hasGlass && physical.g > 1.5) {
                        float background = texelFetch(beforeLateDepth, pixel, 0).r;
                        // The physical mask does not contain opaque terrain or entities.
                        if (clearGlassInFront(physical.r, background)) {
                            if (!visibleClearGlass(pixel, physical.r,
                                    texelFetch(terrainPreviewDepth, pixel, 0).r, traced, background)
                                    && !recoverGlassEdge(pixel, physical, traced, tracedUv)) discard;
                            color = vec4(applyAerialPerspective(readRemixColor(tracedUv), viewDepth(physical.r)), 1.0);
                            gl_FragDepth = texelFetch(terrainDepth, pixel, 0).r;
                            return;
                        }
                    } else if (deferredWater && physical.g < 1.5) {
                        bool glass = hasGlass && physical.g > 0.5;
                        float nearest = visiblePhysicalSurface(pixel, physical.r, glass);
                        if (surface(nearest)) {
                            if (glass) {
                                if (!hitsAtOrBeyond(traced, nearest)
                                        && !recoverGlassEdge(pixel, physical, traced, tracedUv)) discard;
                                color = vec4(applyAerialPerspective(readRemixColor(tracedUv), viewDepth(nearest)), 1.0);
                            } else {
                                float distance = viewDepth(nearest);
                                vec3 lit = transitionWater(scatterWater(waterColor(nearest), nearest), distance);
                                lit = applyAerialPerspective(lit, distance);
                                if (!hostTranslucentDepthOnly) lit = fadeTerrain(lit, distance, pixel, afterWaterColor);
                                color = vec4(lit, 1.0);
                            }
                            gl_FragDepth = texelFetch(terrainDepth, pixel, 0).r;
                            return;
                        }
                        if ((fullyCoveredTerrain || partialTerrain) && surface(physical.r)
                                && physical.r < texelFetch(opaqueDepth, pixel, 0).r) discard;
                    }
                }
                if (preserveLaterRaster) {
                    ivec2 pixel = ivec2(gl_FragCoord.xy);
                    if (texelFetch(beforeLateDepth, pixel, 0).r != texelFetch(terrainDepth, pixel, 0).r
                            || any(notEqual(texelFetch(beforeLateColor, pixel, 0).rgb, texelFetch(rasterColor, pixel, 0).rgb))) {
                        discard;
                    }
                }
                ivec2 pixel = ivec2(gl_FragCoord.xy);
                float rasterDepth = texelFetch(terrainDepth, pixel, 0).r;
                gl_FragDepth = rasterDepth;
                bool seedDepth = seedRemixDepth && all(equal(textureSize(remixDepth, 0), textureSize(terrainDepth, 0)));
                bool coveredTerrain = hasTerrainPreview && rasterDepth == texelFetch(terrainPreviewDepth, pixel, 0).r;
                if (hasTerrainPreview && changedSinceTerrain(pixel, rasterDepth, texelFetch(rasterColor, pixel, 0))) discard;
                bool matchesOwnedShape = false;
                if (requireTerrainCoverage && !coveredTerrain) {
                    if (!preserveColor || !surface(rasterDepth)) discard;
                    float shape = texelFetch(shapeDepth, pixel, 0).r;
                    float shapeDistance = viewDepth(rasterDepth);
                    matchesOwnedShape = surface(shape)
                            && abs(viewDepth(shape) - shapeDistance) <= max(0.008, 0.001 * shapeDistance);
                    if (!matchesOwnedShape) discard;
                }
                // Preserve host ownership before resolving the independent DH layer.
                if (lodRadius > 0.0 && coveredTerrain && !surface(rasterDepth)) {
                    float z = lodViewDepth(uv);
                    float waterFront;
                    if (distantWaterFront(z, tracedRaw, waterFront)) {
                        color = vec4(shadeDistantWater(z, waterFront, readRemixColor(tracedUv)), 1.0);
                        return;
                    }
                    if (z <= 0.0 && distantRtxStart > 0.0 && surface(tracedRaw)
                            && lodCylinder(remixViewDepth(tracedRaw)) >= distantRtxStart && lodSilhouette(z)) discard;
                    if (z > 0.0 && lodCylinder(z) >= 0.4 * lodRadius) {
                        bool tracedLod = tracedLand(z, tracedRaw, tracedUv);
                        if (tracedLod) {
                            color = vec4(applyAerialPerspective(readRemixColor(tracedUv), z), 1.0);
                            return;
                        }
                        vec4 layer = texture(lodColor, uv);
                        if (layer.a > 0.99) {
                            vec3 base = shadedLod(layer.rgb, z);
                            color = vec4(applyAerialPerspective(base, z), 1.0);
                            return;
                        }
                        discard;
                    }
                }
                if (lodRadius <= 0.0 && distantRtxStart > 0.0 && coveredTerrain && !surface(rasterDepth) && surface(tracedRaw)) {
                    float radial = remixViewDepth(tracedRaw) * length(vec3((uv * 2.0 - 1.0) * projectionSpread, 1.0));
                    if (radial >= distantRtxStart) {
                        if (!lodMatches(remixViewDepth(tracedRaw))) discard;
                        color = vec4(readRemixColor(tracedUv), 1.0);
                        return;
                    }
                }
                // Native RTX sky output: after hand, water/glass, entities/overlays, and DH checks
                // have all passed, open sky pixels directly display RTX Remix's own sky, clouds,
                // 3D celestial bodies, and rain overcast dome with matching ACES exposure.
                if (nativeRtxSky && coveredTerrain && !surface(rasterDepth)) {
                    color = vec4(boundSkyRim(pixel, rasterDepth, readRemixColor(tracedUv)), 1.0);
                    return;
                }

                // Matching rays already prove the foreground. Skip the 4x4 depth search,
                // repeated ownership check and distant-plane recovery on ordinary surfaces.
                if (reconstructedTerrain && coveredTerrain && !legacyDepthCut && !nightCutouts
                        && (fullyCoveredTerrain || partialTerrain) && surface(rasterDepth)
                        && depthMatches(traced,rasterDepth,0.0)) {
                    if (!fullyCoveredTerrain && !sectionOwnsColor(rasterDepth,uv,true)) discard;
                    float z = viewDepth(rasterDepth);
                    vec3 rgb = boundSkyRim(pixel,rasterDepth,readRemixColor(tracedUv));
                    vec3 lit = applyAerialPerspective(transitionLand(rgb,z),z);
                    color = vec4(streamTerrain(fadeTerrain(lit,z,pixel,terrainPreviewColor),z,pixel),1.0);
                    if (seedDepth) gl_FragDepth = min(rasterDepth,traced);
                    return;
                }
                vec3 edgeColor;
                if (reconstructedTerrain && !legacyDepthCut && !matchesOwnedShape && (!hasTerrainPreview || coveredTerrain)
                        && (!partialTerrain || fullyCoveredTerrain || !surface(rasterDepth) || sectionOwnsColor(rasterDepth,uv,false))
                        && displayEdge(pixel,rasterDepth,traced,coveredTerrain && (fullyCoveredTerrain || partialTerrain),edgeColor)) {
                    color = vec4(edgeColor,1.0);
                    return;
                }
                if (coveredTerrain && !legacyDepthCut && (fullyCoveredTerrain || partialTerrain)) {
                    if (traced <= 0.0) discard;
                    bool hostSurface = surface(rasterDepth);
                    bool tracedSurface = surface(traced);
                    vec2 raySize = vec2(textureSize(remixDepth, 0));
                    if (!hostSurface) {
                        if (!tracedSurface || skyEdgeBleed(pixel, tracedUv, traced)) discard;
                        vec2 rayCenter = (floor(tracedUv * raySize) + 0.5) / raySize;
                        if (partialTerrain && !sectionOwnsColor(traced, vec2(rayCenter.x, 1.0 - rayCenter.y), false)) discard;
                    } else {
                        bool checkSection = partialTerrain && !fullyCoveredTerrain;
                        bool matchingRay = false;
                        if (checkSection) {
                            matchingRay = depthMatches(traced, rasterDepth, 0.0);
                            if (!matchingRay && surface(traced)) {
                                vec2 depthSize = vec2(textureSize(terrainDepth, 0));
                                vec2 rayPixel = max(vec2(1.0), depthSize / raySize);
                                float slope = rayPixel.x * depthSlope(vec2(1.0 / depthSize.x, 0.0), rasterDepth)
                                            + rayPixel.y * depthSlope(vec2(0.0, 1.0 / depthSize.y), rasterDepth);
                                matchingRay = depthMatches(traced, rasterDepth, slope)
                                        || coveredPlaneMatchesRay(traced, rasterDepth, depthSize, raySize);
                            }
                        }
                        ivec2 size = textureSize(terrainPreviewDepth, 0);
                        bool distant = viewDepth(rasterDepth) > 36.0;
                        if (any(lessThan(raySize, vec2(size))) && (!tracedSurface || distant)) {
                            bool edge = adjacentHostSky(pixel, size);
                            // An isolated night miss inside a wall must agree with the plane
                            // on both sides. Never infer a surface where raster also saw sky.
                            bool interior = !edge && preserveBackground && !tracedSurface;
                            vec2 recovered;
                            if ((distant && (edge || interior)
                                    && recoverDistantPlane(pixel, size, raySize, rasterDepth, interior, recovered))
                                    || (edge && !tracedSurface && recoverEdge(tracedUv, raySize, rasterDepth, 0.0, true, recovered))) {
                                tracedUv = recovered;
                                tracedSurface = true;
                                matchingRay = true;
                            } else if (edge && !tracedSurface) discard;
                        }
                        // A verified plane can resolve quantization, never an explicitly pending section.
                        if (checkSection && !sectionOwnsColor(rasterDepth, uv, matchingRay)) discard;
                    }
                    if (!tracedSurface && (preserveBackground || (hostSurface && hostTerrainColor
                            && all(equal(textureSize(remixDepth, 0), textureSize(terrainDepth, 0)))))) discard;
                    vec3 rgb = readRemixColor(tracedUv);
                    if (tracedSurface) {
                        rgb = resolveCutout(tracedUv, rgb, !hostSurface);
                        float distance = viewDepth(hostSurface ? rasterDepth : traced);
                        if (hostSurface && !translucent) rgb = transitionLand(rgb, distance);
                        rgb = applyAerialPerspective(rgb, distance);
                        if (hostSurface) rgb = streamTerrain(fadeTerrain(rgb, distance, pixel, terrainPreviewColor), distance, pixel);
                    }
                    color = vec4(rgb, 1.0);
                    if (seedDepth && tracedSurface && (!hostSurface || depthMatches(traced, rasterDepth, 0.0))) {
                        gl_FragDepth = min(rasterDepth, traced);
                    }
                    return;
                }
                if (tessellatorColor) {
                    // The opaque handoff uses the otherwise unused water mask sampler.
                    if (texelFetch(waterMask, pixel, 0).r > 0.0) {
                        vec3 rgb = applyAerialPerspective(readRemixColor(tracedUv), viewDepth(rasterDepth));
                        color = vec4(rgb, texelFetch(rasterColor, pixel, 0).a);
                        return;
                    }
                }
                float raster = solidLeaves ? min(rasterDepth, texture(solidLeafDepth, uv).r) : rasterDepth;
                if (!surface(raster)) discard;
                if (specialOnly && raster + 0.0000002 >= texture(terrainBeforeEntities, uv).r) discard;
                if (translucent) {
                    float water = visibleWater(uv);
                    if (!surface(water)) discard;
                    vec3 lit = transitionWater(scatterWater(waterColor(water), water), viewDepth(water));
                    color = vec4(applyAerialPerspective(lit, viewDepth(water)), 1.0);
                    return;
                }
                float distance = viewDepth(raster);
                bool matchesShape = matchesOwnedShape && raster == rasterDepth;
                if (!matchesShape && preserveColor) {
                    float shape = texelFetch(shapeDepth, pixel, 0).r;
                    matchesShape = surface(shape) && abs(viewDepth(shape) - distance) <= max(0.008, 0.001 * distance);
                }
                if (specialOnly && !matchesShape) discard;
                if (traced <= 0.0) discard;
                float confidence = 1.0;
                float threshold = depthTolerance(distance) * (legacyDepthCut ? 1.0 : 0.80);
                if (!surface(traced) || abs(viewDepth(traced) - distance) > threshold) {
                    vec2 size = vec2(textureSize(terrainDepth, 0));
                    vec2 raySize = vec2(textureSize(remixDepth, 0));
                    vec2 rayPixel = max(vec2(1.0), size / raySize);
                    // Remix jitters its rays for denoising. On a sloped plane, a subpixel
                    // offset can move the sample further in depth than at a facing wall.
                    float slope = rayPixel.x * depthSlope(vec2(1.0 / size.x, 0.0), raster)
                                + rayPixel.y * depthSlope(vec2(0.0, 1.0 / size.y), raster);
                    confidence = legacyDepthCut ? float(depthMatches(traced, raster, slope))
                                                : depthConfidence(traced, raster, slope);
                    if (!legacyDepthCut && coveredTerrain && raster == rasterDepth && confidence < 0.99
                            && coveredPlaneMatchesRay(traced, raster, size, raySize)) {
                        confidence = 1.0;
                    } else if (confidence < 0.99 && repairEdges) {
                        vec2 recovered;
                        if (recoverEdge(tracedUv, raySize, raster, slope, false, recovered)) {
                            tracedUv = recovered;
                            confidence = legacyDepthCut ? 1.0 : max(confidence, 0.9);
                        }
                    }
                    if (confidence <= 0.0) discard;
                }
                if (raster < rasterDepth) {
                    if (confidence < 0.5) discard;
                    // Store validated foliage depth so entities and water behind an opaque leaf stay hidden.
                    gl_FragDepth = raster;
                    confidence = 1.0;
                }
                bool exclusive = coveredTerrain || matchesShape;
                if (exclusive && confidence < 0.5) discard;
                // Only the original RTX sample can seed depth. An accepted color repair can come from a neighbor.
                if (seedDepth && exclusive && confidence == 1.0 && raster == rasterDepth
                        && all(equal(tracedUv, vec2(uv.x, 1.0 - uv.y))) && depthMatches(traced, rasterDepth, 0.0)) {
                    gl_FragDepth = min(rasterDepth, traced);
                }
                vec3 result = readRemixColor(tracedUv);
                if (coveredTerrain && !specialOnly && !matchesShape) result = transitionLand(result, distance);
                vec3 lit = applyAerialPerspective(result, distance);
                color = vec4(exclusive ? lit : mix(texture(rasterColor, uv).rgb, lit, confidence), 1.0);
            }
            """);

    private static final int[] CAPABILITIES = {
            GL_DEPTH_TEST, GL_BLEND, GL_CULL_FACE, GL_SCISSOR_TEST, GL_STENCIL_TEST,
            GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_RASTERIZER_DISCARD, GL_SAMPLE_ALPHA_TO_COVERAGE
    };
    private final boolean[] enabled = new boolean[CAPABILITIES.length];
    private final boolean compatibilityProfile =
            (glGetInteger(GL_CONTEXT_PROFILE_MASK) & GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
    private final int clipDistances = glGetInteger(GL_MAX_CLIP_DISTANCES);
    private static final int SKY_MISS_UNIT = 22;
    private static final int LOD_WATER_UNIT = 21;
    private int skyMissProgram, skyMissTexture, skyMissFramebuffer, skyMissWidth, skyMissHeight;
    private static final int LOD_COLOR_UNIT = 20;
    private int distantWaterTexture;
    private final int hasDistantWater;
    private static final int LOD_UNIT = 19;
    private static final int SECTION_TEXTURE_UNIT = 18;
    private final int[] textureBindings = new int[SKY_MISS_UNIT + 1];
    private final int[] samplerBindings = new int[SKY_MISS_UNIT + 1];
    private final int[] viewport = new int[4];
    private final CompositeDepthFrame<CompositeDepthFrame.Target> frameDepth;
    private final int program;
    private final int vao;
    private final int clipPlanes;
    private final int remixFarPlane;
    private final int projectionSpread;
    private final int waterView;
    private final int waterScatteringScale;
    private final int worldForward;
    private final int worldRight;
    private final int worldUp;
    private final int aerialDensity;
    private final int aerialExposure;
    private final int legacyDepthCut;
    private final int seedRemixDepth;
    private final int checkRemixAlpha;
    private final int directProofGroups, upstreamColor, nativeRtxSky;
    private final int earlyPass0, hostTerrainColor;
    private final int preserveBackground, nightCutouts, reconstructedTerrain;
    private boolean reconstruction;

    void reconstruction(boolean enabled) { reconstruction = enabled; }
    private final int distantFadeRange, distantRtxStart, lodProjection;
    private final int rimCoverage, rimCenter, coveredLodStart;
    private float distantStart, coveredStart, lod22, lod23, remixFar;
    private int lodDepth, lodColor;
    private float lodRadius;
    private final int lodRadiusUniform, lodSun;
    private float fadeStart, fadeEnd;
    private RasterCheckpoint distantTerrain;
    private RasterCheckpoint nightSky;
    private int pass0Query;
    private int pass0ColorAttachment;
    private DirectFrameProof directProof;
    private boolean directProofFailed;
    private final int translucent;
    private final int repairEdges;
    private final int specialOnly;
    private final int preserveColor;
    private final int solidLeaves;
    private final int tessellatorColor;
    private final int preserveLaterRaster;
    private final int preserveHand;
    private final int hasHandDepth;
    private final int hasTerrainPreview;
    private final int fullyCoveredTerrain;
    private final int partialTerrain, streamingTerrain;
    private final int sectionEye;
    private final int sectionGrid;
    private final int requireTerrainCoverage;
    private final int deferredWater;
    private final int deferredWaterWritesDepth;
    private final int hostTranslucentDepthOnly;
    private final int hasGlass;
    private final int hasTranslucentFallback;
    private int depthCopy;
    private int weatherDepth;
    private boolean weatherNativeSky;
    private int weatherCompositeColor;
    private int depthWidth;
    private int depthHeight;
    private int depthCopyFormat;
    private int waterDepth;
    private int waterFramebuffer;
    private int terrainBeforeEntities;
    private int terrainPreviewDepth;
    private int terrainPreviewColor;
    private CompositeDepthFrame.Target terrainPreviewTarget;
    private int terrainPreviewColorAttachment;
    enum TerrainPreview { UNVERIFIED, DEPTH_ONLY, COVERED_WITH_COLOR }
    private TerrainPreview terrainPreview = TerrainPreview.UNVERIFIED;
    private boolean partialTerrainReady;
    private CompositeDepthFrame.Target cachedDepthTarget;
    private int cachedDepthFormat;
    private boolean cachedDepthDirect;
    private int cachedColorFramebuffer;
    private int cachedColorWidth;
    private int cachedColorHeight;
    private int cachedColorTexture;
    private int sectionBuffer;
    private int[] uploadedSectionColumns;
    private int sectionTexture;
    private int rasterColor;
    private int beforeLateColor;
    private int beforeLateDepth;
    private int beforeWaterColor;
    private int afterWaterColor;
    private int beforeWaterDepth;
    private int afterWaterDepth;
    private int beforeHandColor;
    private int handDepth;
    private boolean handBackground;
    private boolean handDrawn;
    private RasterCheckpoint lateRaster;
    private int coverageQuery;
    private boolean coveragePending;
    private boolean matchedTerrain;
    private boolean rtxSkyActive;
    private int sampleCountdown;
    private boolean loggedDepth;
    private int waterQuery;
    private boolean waterPending;
    private boolean matchedWater;
    private int waterCountdown;
    private int waterFrames;
    private int chestQuery;
    private boolean chestPending;
    private boolean matchedChest;
    private boolean loggedChestDepth;
    private float horizontalSpread;
    private float verticalSpread;
    private int aerialSky;
    private static final boolean DIAGNOSTICS = Boolean.getBoolean("rtxremix.gtnh.diagnostics");

    private record RasterCheckpoint(CompositeDepthFrame.Target target, int colorAttachment) {}
    record DeferredTranslucency(int mask, int fallbackMask, boolean writesDepth, boolean glass, boolean hostDrawCaptured,
                               CameraInfoParameterizedEXT camera,
                               float daylight, float scattering, boolean hostDepthOnly) {
        DeferredTranslucency(int mask, int fallbackMask, boolean writesDepth, boolean glass, boolean hostDrawCaptured,
                CameraInfoParameterizedEXT camera, float daylight, float scattering) {
            this(mask, fallbackMask, writesDepth, glass, hostDrawCaptured, camera, daylight, scattering, false);
        }
    }

    TerrainComposite(CompositeDepthFrame<CompositeDepthFrame.Target> frameDepth) {
        this.frameDepth = frameDepth;
        program = GlProgram.fullscreen(FRAGMENT);
        vao = glCreateVertexArrays();
        clipPlanes = glGetUniformLocation(program, "clipPlanes");
        remixFarPlane = glGetUniformLocation(program, "remixFarPlane");
        projectionSpread = glGetUniformLocation(program, "projectionSpread");
        waterView = glGetUniformLocation(program, "waterView");
        waterScatteringScale = glGetUniformLocation(program, "waterScatteringScale");
        worldForward = glGetUniformLocation(program, "worldForward");
        worldRight = glGetUniformLocation(program, "worldRight");
        worldUp = glGetUniformLocation(program, "worldUp");
        aerialDensity = glGetUniformLocation(program, "aerialDensity");
        aerialExposure = glGetUniformLocation(program, "aerialExposure");
        glProgramUniform1f(program, aerialExposure, 1f);
        legacyDepthCut = glGetUniformLocation(program, "legacyDepthCut");
        seedRemixDepth = glGetUniformLocation(program, "seedRemixDepth");
        checkRemixAlpha = glGetUniformLocation(program, "checkRemixAlpha");
        directProofGroups = glGetUniformLocation(program, "directProofGroups");
        upstreamColor = glGetUniformLocation(program, "upstreamColor");
        nativeRtxSky = glGetUniformLocation(program, "nativeRtxSky");
        earlyPass0 = glGetUniformLocation(program, "earlyPass0");
        hostTerrainColor = glGetUniformLocation(program, "hostTerrainColor");
        glProgramUniform1i(program, glGetUniformLocation(program, "lodDepth"), LOD_UNIT);
        glProgramUniform1i(program, glGetUniformLocation(program, "lodColor"), LOD_COLOR_UNIT);
        glProgramUniform1i(program, glGetUniformLocation(program, "distantWaterDepth"), LOD_WATER_UNIT);
        glProgramUniform1i(program, glGetUniformLocation(program, "skyMissTiles"), SKY_MISS_UNIT);
        hasDistantWater = glGetUniformLocation(program, "hasDistantWater");
        lodSun = glGetUniformLocation(program, "lodSun");
        lodRadiusUniform = glGetUniformLocation(program, "lodRadius");
        lodProjection = glGetUniformLocation(program, "lodProjection");
        distantRtxStart = glGetUniformLocation(program, "distantRtxStart");
        coveredLodStart = glGetUniformLocation(program, "coveredLodStart");
        rimCoverage = glGetUniformLocation(program, "rimCoverage");
        rimCenter = glGetUniformLocation(program, "rimCenter");
        distantFadeRange = glGetUniformLocation(program, "distantFadeRange");
        reconstructedTerrain = glGetUniformLocation(program, "reconstructedTerrain");
        nightCutouts = glGetUniformLocation(program, "nightCutouts");
        preserveBackground = glGetUniformLocation(program, "preserveBackground");
        translucent = glGetUniformLocation(program, "translucent");
        repairEdges = glGetUniformLocation(program, "repairEdges");
        specialOnly = glGetUniformLocation(program, "specialOnly");
        preserveColor = glGetUniformLocation(program, "preserveColor");
        solidLeaves = glGetUniformLocation(program, "solidLeaves");
        tessellatorColor = glGetUniformLocation(program, "tessellatorColor");
        preserveLaterRaster = glGetUniformLocation(program, "preserveLaterRaster");
        preserveHand = glGetUniformLocation(program, "preserveHand");
        hasHandDepth = glGetUniformLocation(program, "hasHandDepth");
        hasTerrainPreview = glGetUniformLocation(program, "hasTerrainPreview");
        fullyCoveredTerrain = glGetUniformLocation(program, "fullyCoveredTerrain");
        partialTerrain = glGetUniformLocation(program, "partialTerrain");
        streamingTerrain = glGetUniformLocation(program, "streamingTerrain");
        sectionEye = glGetUniformLocation(program, "sectionEye");
        sectionGrid = glGetUniformLocation(program, "sectionGrid");
        requireTerrainCoverage = glGetUniformLocation(program, "requireTerrainCoverage");
        deferredWater = glGetUniformLocation(program, "deferredWater");
        deferredWaterWritesDepth = glGetUniformLocation(program, "deferredWaterWritesDepth");
        hostTranslucentDepthOnly = glGetUniformLocation(program, "hostTranslucentDepthOnly");
        hasGlass = glGetUniformLocation(program, "hasGlass");
        hasTranslucentFallback = glGetUniformLocation(program, "hasTranslucentFallback");
        glProgramUniform1i(program, glGetUniformLocation(program, "remixColor"), 0);
        glProgramUniform1i(program, glGetUniformLocation(program, "remixDepth"), 1);
        glProgramUniform1i(program, glGetUniformLocation(program, "terrainDepth"), 2);
        glProgramUniform1i(program, glGetUniformLocation(program, "opaqueDepth"), 3);
        glProgramUniform1i(program, glGetUniformLocation(program, "waterMask"), 4);
        glProgramUniform1i(program, glGetUniformLocation(program, "terrainBeforeEntities"), 5);
        glProgramUniform1i(program, glGetUniformLocation(program, "rasterColor"), 6);
        glProgramUniform1i(program, glGetUniformLocation(program, "aerialSky"), 8);
        glProgramUniform1i(program, glGetUniformLocation(program, "shapeDepth"), 7);
        glProgramUniform1i(program, glGetUniformLocation(program, "solidLeafDepth"), 9);
        glProgramUniform1i(program, glGetUniformLocation(program, "beforeLateColor"), 10);
        glProgramUniform1i(program, glGetUniformLocation(program, "beforeLateDepth"), 11);
        glProgramUniform1i(program, glGetUniformLocation(program, "beforeWaterColor"), 12);
        glProgramUniform1i(program, glGetUniformLocation(program, "afterWaterColor"), 13);
        glProgramUniform1i(program, glGetUniformLocation(program, "translucentFallbackDepth"), 14);
        glProgramUniform1i(program, glGetUniformLocation(program, "beforeHandColor"), 15);
        glProgramUniform1i(program, glGetUniformLocation(program, "terrainPreviewColor"), 16);
        glProgramUniform1i(program, glGetUniformLocation(program, "terrainPreviewDepth"), 17);
        glProgramUniform1i(program, glGetUniformLocation(program, "terrainSections"), SECTION_TEXTURE_UNIT);
    }

    void setProjection(float fovY, float aspect) {
        verticalSpread = (float) Math.tan(Math.toRadians(fovY * 0.5));
        horizontalSpread = verticalSpread * aspect;
    }

    void setAerialPerspective(CameraInfoParameterizedEXT camera, int skyTexture, float density) {
        setAerialPerspective(camera, skyTexture, density, 1f);
    }

    void setAerialPerspective(CameraInfoParameterizedEXT camera, int skyTexture, float density, float exposure) {
        aerialSky = density > 0f ? skyTexture : 0;
        glProgramUniform1f(program, aerialDensity, aerialSky == 0 ? 0f : density);
        glProgramUniform1f(program, aerialExposure, exposure);
        if (aerialSky == 0) return;
        setWorldBasis(camera);
    }

    private void setWorldBasis(CameraInfoParameterizedEXT camera) {
        glProgramUniform3f(program, worldForward, camera.forward.x, camera.forward.y, camera.forward.z);
        glProgramUniform3f(program, worldRight, camera.right.x, camera.right.y, camera.right.z);
        glProgramUniform3f(program, worldUp, camera.up.x, camera.up.y, camera.up.z);
    }

    static CompositeDepthFrame.Target currentTarget(int framebuffer, int width, int height) {
        if (framebuffer <= 0 || width <= 0 || height <= 0 || glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer
                || glGetInteger(GL_SAMPLE_BUFFERS) != 0
                || glCheckNamedFramebufferStatus(framebuffer, GL_READ_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return null;
        int depthType = glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (depthType == GL_NONE) return null;
        int depthName = glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        return new CompositeDepthFrame.Target(framebuffer, width, height, depthType, depthName);
    }

    private boolean canDirectCopyDepth(CompositeDepthFrame.Target target, int format) {
        return format != 0 && target.equals(cachedDepthTarget) && cachedDepthFormat == format && cachedDepthDirect;
    }

    private void copyHostDepth(CompositeDepthFrame.Target target, int dstDepth, int width, int height) {
        if (canDirectCopyDepth(target, depthCopyFormat)) {
            glCopyImageSubData(target.depthName(), GL_TEXTURE_2D, 0, 0, 0, 0,
                    dstDepth, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
            return;
        }
        int previousRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer());
            glCopyTextureSubImage2D(dstDepth, 0, 0, 0, 0, 0, width, height);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousRead);
        }
    }

    private static void copyHostColor(int srcColor, int dstColor, int width, int height) {
        glCopyImageSubData(srcColor, GL_TEXTURE_2D, 0, 0, 0, 0,
                dstColor, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
    }

    boolean checkpointLateRaster(CompositeDepthFrame.Target target) {
        discardLateRasterCheckpoint();
        if (target == null) return false;
        int depthFormat = lateDepthCopyFormat(target);
        if (depthFormat == 0) return false;
        int color = rasterColorAttachment(target);
        if (color == 0) return false;
        int width = target.width(), height = target.height();
        resizeDepth(width, height, depthFormat);
        if (beforeLateColor == 0) beforeLateColor = makeColorCopy(width, height);
        if (beforeLateDepth == 0) beforeLateDepth = makeCopy(depthFormat, width, height);
        copyHostColor(color, beforeLateColor, width, height);
        copyHostDepth(target, beforeLateDepth, width, height);
        lateRaster = new RasterCheckpoint(target, color);
        return true;
    }

    void discardLateRasterCheckpoint() {
        lateRaster = null;
        handBackground = false;
        handDrawn = false;
    }

    boolean checkpointBeforeHand(CompositeDepthFrame.Target target) {
        if (!canCaptureLateRaster(target)) return false;
        int width = target.width(), height = target.height();
        if (beforeHandColor == 0) beforeHandColor = makeColorCopy(width, height);
        copyHostColor(lateRaster.colorAttachment(), beforeHandColor, width, height);
        copyHostDepth(target, depthCopy, width, height);
        handBackground = true;
        return true;
    }

    boolean hasHandBackground() { return handBackground; }
    int weatherWorldDepth() { return weatherDepth; }
    boolean weatherColorIsComposite() { return weatherNativeSky && weatherCompositeColor != 0 && rasterColor != 0; }
    int weatherHostColor() {
        // On native RTX sky frames, copy the completed composite (including native sky,
        // DH aerial perspective, shaded LODs, and water scattering) on demand only when
        // precipitation is pending. Fallback host-sky paths keep their pre-composite snapshot.
        if (!weatherNativeSky) return rasterColor;
        if (weatherCompositeColor == 0 || rasterColor == 0) return 0;
        copyHostColor(weatherCompositeColor, rasterColor, depthWidth, depthHeight);
        return rasterColor;
    }
    void markHandDrawn() { handDrawn = true; }

    boolean canCaptureLateRaster(CompositeDepthFrame.Target target) {
        return matchesLateRasterTarget(target) && !glIsEnabled(GL_STENCIL_TEST);
    }

    boolean canCaptureDeferredRaster(CompositeDepthFrame.Target target) {
        return matchesLateRasterTarget(target) && unrestrictiveStencil();
    }

    private static boolean unrestrictiveStencil() {
        return !glIsEnabled(GL_STENCIL_TEST)
                || (glGetInteger(GL_STENCIL_FUNC) == GL_ALWAYS && glGetInteger(GL_STENCIL_BACK_FUNC) == GL_ALWAYS);
    }

    private boolean matchesLateRasterTarget(CompositeDepthFrame.Target target) {
        return target != null && lateRaster != null && lateRaster.target().equals(target)
                && lateRaster.colorAttachment() == rasterColorAttachment(target)
                && depthCopyFormat == lateDepthCopyFormat(target)
                && !glIsEnabled(GL_SCISSOR_TEST);
    }

    void captureDeferredTranslucency(CompositeDepthFrame.Target target, boolean after, boolean depthOnly) {
        int width = target.width(), height = target.height();
        boolean captureColor = !after || !depthOnly;
        if (!after && beforeWaterColor == 0) beforeWaterColor = makeColorCopy(width, height);
        if (after && captureColor && afterWaterColor == 0) afterWaterColor = makeColorCopy(width, height);
        if (beforeWaterDepth == 0) beforeWaterDepth = makeCopy(depthCopyFormat, width, height);
        if (afterWaterDepth == 0) afterWaterDepth = makeCopy(depthCopyFormat, width, height);
        if (captureColor) {
            int srcColor = lateRaster != null ? lateRaster.colorAttachment() : rasterColorAttachment(target);
            if (srcColor != 0) {
                copyHostColor(srcColor, after ? afterWaterColor : beforeWaterColor, width, height);
            } else {
                int previousRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
                try {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer());
                    if (glGetInteger(GL_READ_BUFFER) != GL_COLOR_ATTACHMENT0) {
                        throw new IllegalStateException("Expected the deferred water color attachment");
                    }
                    glCopyTextureSubImage2D(after ? afterWaterColor : beforeWaterColor, 0, 0, 0, 0, 0, width, height);
                } finally {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, previousRead);
                }
            }
        }
        copyHostDepth(target, after ? afterWaterDepth : beforeWaterDepth, width, height);
    }

    private int lateDepthCopyFormat(CompositeDepthFrame.Target target) {
        if (target.equals(cachedDepthTarget) && cachedDepthFormat != 0) return cachedDepthFormat;
        int name = target.depthName(), framebuffer = target.framebuffer();
        if (target.depthType() == GL_RENDERBUFFER) {
            if (glGetNamedRenderbufferParameteri(name, GL_RENDERBUFFER_WIDTH) < target.width()
                    || glGetNamedRenderbufferParameteri(name, GL_RENDERBUFFER_HEIGHT) < target.height()) return 0;
        } else if (target.depthType() == GL_TEXTURE) {
            if (glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_DEPTH_ATTACHMENT,
                    GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0
                    || glGetTextureLevelParameteri(name, 0, GL_TEXTURE_WIDTH) < target.width()
                    || glGetTextureLevelParameteri(name, 0, GL_TEXTURE_HEIGHT) < target.height()) return 0;
        } else {
            return 0;
        }
        // Angelica can request an unsized depth texture. Query the bits and component type actually allocated.
        int bits = glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE);
        int type = glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);
        int format = 0;
        if (type == GL_UNSIGNED_NORMALIZED && bits > 0 && bits <= 24) format = GL_DEPTH_COMPONENT24;
        else if (type == GL_FLOAT && bits == 32) format = GL_DEPTH_COMPONENT32F;
        if (format != 0) {
            cachedDepthTarget = target;
            cachedDepthFormat = format;
            cachedDepthDirect = target.depthType() == GL_TEXTURE
                    && glGetTextureLevelParameteri(name, 0, GL_TEXTURE_INTERNAL_FORMAT) == format;
        }
        return format;
    }

    private int rasterColorAttachment(CompositeDepthFrame.Target target) {
        int framebuffer = target.framebuffer();
        if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != framebuffer || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0
                || glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_TEXTURE
                || glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL) != 0) return 0;
        int texture = glGetNamedFramebufferAttachmentParameteri(framebuffer, GL_COLOR_ATTACHMENT0,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (texture != 0 && texture == cachedColorTexture && framebuffer == cachedColorFramebuffer
                && target.width() == cachedColorWidth && target.height() == cachedColorHeight) {
            return texture;
        }
        if (glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT) == GL_RGBA8
                && glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_WIDTH) >= target.width()
                && glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_HEIGHT) >= target.height()) {
            cachedColorFramebuffer = framebuffer;
            cachedColorWidth = target.width();
            cachedColorHeight = target.height();
            cachedColorTexture = texture;
            return texture;
        }
        return 0;
    }

    boolean supportsPrimaryTerrain(CompositeDepthFrame.Target target) {
        if (target == null || rasterColorAttachment(target) == 0 || lateDepthCopyFormat(target) == 0
                || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE || !unrestrictiveStencil()
                || glIsEnabled(GL_SCISSOR_TEST) || !glIsEnabled(GL_DEPTH_TEST) || !glGetBoolean(GL_DEPTH_WRITEMASK)
                || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glIsEnabled(GL_RASTERIZER_DISCARD)
                || glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT
                || glGetInteger(GL_CLIP_DEPTH_MODE) != GL_NEGATIVE_ONE_TO_ONE) return false;
        glGetIntegerv(GL_VIEWPORT, viewport);
        if (viewport[0] != 0 || viewport[1] != 0 || viewport[2] != target.width() || viewport[3] != target.height()) {
            return false;
        }
        try (var stack = MemoryStack.stackPush()) {
            var depthRange = stack.mallocDouble(2);
            var colorMask = stack.malloc(4);
            glGetDoublev(GL_DEPTH_RANGE, depthRange);
            glGetBooleanv(GL_COLOR_WRITEMASK, colorMask);
            return depthRange.get(0) == 0 && depthRange.get(1) == 1
                    && colorMask.get(0) != 0 && colorMask.get(1) != 0 && colorMask.get(2) != 0;
        }
    }

    void captureTerrainPreview(CompositeDepthFrame.Target target) {
        captureTerrainPreview(target, false);
    }

    void captureTerrainPreview(CompositeDepthFrame.Target target, boolean depthOnly) {
        captureTerrainPreview(target, depthOnly ? TerrainPreview.DEPTH_ONLY : TerrainPreview.UNVERIFIED);
    }

    void captureTerrainPreview(CompositeDepthFrame.Target target, TerrainPreview preview) {
        int width = target.width(), height = target.height(), format = lateDepthCopyFormat(target);
        int attachment = rasterColorAttachment(target);
        if (format == 0 || attachment == 0) return;
        resizeDepth(width, height, format);
        if (terrainPreviewDepth == 0) terrainPreviewDepth = makeCopy(format, width, height);
        if (terrainPreviewColor == 0) terrainPreviewColor = makeColorCopy(width, height);
        copyHostDepth(target, terrainPreviewDepth, width, height);
        copyHostColor(attachment, terrainPreviewColor, width, height);
        terrainPreviewTarget = target;
        terrainPreviewColorAttachment = attachment;
        terrainPreview = preview;
        partialTerrainReady = false;
    }

    void setNativeRtxSky(boolean enabled) { rtxSkyActive = enabled; }

    void markNightSky(CompositeDepthFrame.Target target) {
        int color = target == null ? 0 : rasterColorAttachment(target);
        nightSky = color == 0 ? null : new RasterCheckpoint(target, color);
    }

    void markDistantTerrain(CompositeDepthFrame.Target target) {
        int color = target == null ? 0 : rasterColorAttachment(target);
        distantTerrain = color == 0 ? null : new RasterCheckpoint(target, color);
        fadeStart = fadeEnd = 0f;
    }

    void distantFade(float start, float end) {
        if (distantTerrain != null && start > 0f && end > start && Float.isFinite(end)) {
            fadeStart = start;
            fadeEnd = end;
        }
    }

    void distantDepth(int texture, float m22, float m23, boolean zeroToOne) {
        if (!Float.isFinite(m22) || !Float.isFinite(m23) || m23 == 0f || !glIsTexture(texture)) return;
        lodDepth = texture;
        // Clip range is independent of depth direction. Fold NDC remapping into
        // the coefficients so the shader only needs one reciprocal.
        lod22 = zeroToOne ? m22 : (m22 - 1f) * 0.5f;
        lod23 = zeroToOne ? m23 : m23 * 0.5f;
    }

    boolean hasDistantDepth() { return lodDepth != 0; }

    void distantColor(int texture) { lodColor = texture; }

    void distantLayers(CameraInfoParameterizedEXT camera, float radius, float x, float y, float z, float sunlight) {
        setWorldBasis(camera);
        glProgramUniform4f(program, lodSun, x, y, z, sunlight);
        lodRadius = radius;
        glProgramUniform2f(program, rimCenter, 0f, 0f);
    }

    void distantRtx(float start, float centerX, float centerZ, long land, long water) {
        distantRtx(start, centerX, centerZ, land, water, false);
    }

    void distantRtx(float start, float centerX, float centerZ, long land, long water, boolean complete) {
        distantStart = start;
        coveredStart = complete ? start + DistantScene.CIRCLE_CLIP_STEP : 0f;
        glProgramUniform2f(program, rimCenter, centerX, centerZ);
        glProgramUniform4ui(program, rimCoverage, (int)land, (int)(land >>> 32), (int)water, (int)(water >>> 32));
    }

    void setRemixFarPlane(float farPlane) { remixFar = Float.isFinite(farPlane) && farPlane > 0f ? farPlane : 0f; }

    void discardTerrainPreview() {
        distantWaterTexture = 0;
        lodRadius = 0f;
        lodColor = 0;
        lodDepth = 0;
        distantStart = 0;
        coveredStart = 0f;
        remixFar = 0f;
        distantTerrain = null;
        fadeStart = fadeEnd = 0f;
        nightSky = null;
        terrainPreviewTarget = null;
        terrainPreview = TerrainPreview.UNVERIFIED;
        partialTerrainReady = false;
        cachedDepthTarget = null;
        cachedDepthFormat = 0;
        cachedDepthDirect = false;
        cachedColorFramebuffer = 0;
        cachedColorWidth = 0;
        cachedColorHeight = 0;
        cachedColorTexture = 0;
    }

    /** Returns whether the GPU column buffer changed. The camera and grid origin are always current. */
    boolean setSectionColorCoverage(SectionColorCoverage sections, CameraInfoParameterizedEXT camera, int originX, int originZ) {
        int[] columns = sections.columns();
        if (sectionBuffer == 0) sectionBuffer = glCreateBuffers();
        // The grid is rebuilt in place. Compare its bits, including pending sections, rather than
        // assuming a stationary camera means no terrain publication happened this frame.
        boolean changed = !Arrays.equals(uploadedSectionColumns, columns);
        if (uploadedSectionColumns == null) {
            glNamedBufferData(sectionBuffer, columns, GL_STREAM_DRAW);
            uploadedSectionColumns = columns.clone();
        } else if (changed) {
            glNamedBufferSubData(sectionBuffer, 0, columns);
            System.arraycopy(columns, 0, uploadedSectionColumns, 0, columns.length);
        }
        if (sectionTexture == 0) {
            sectionTexture = glCreateTextures(GL_TEXTURE_BUFFER);
            glTextureBuffer(sectionTexture, GL_RG32UI, sectionBuffer);
        }
        if (aerialSky == 0) setWorldBasis(camera);
        glProgramUniform1i(program, streamingTerrain, sections.transitioning() ? 1 : 0);
        glProgramUniform3f(program, sectionEye, camera.position.x, camera.position.y, camera.position.z);
        glProgramUniform3i(program, sectionGrid, sections.firstX() - (originX >> 4),
                sections.firstZ() - (originZ >> 4), SectionColorCoverage.SIZE);
        partialTerrainReady = true;
        return changed;
    }

    int terrainPreviewDepth(CompositeDepthFrame.Target target) {
        return terrainPreviewTarget != null && terrainPreviewTarget.equals(target)
                && terrainPreviewColorAttachment == rasterColorAttachment(target) ? terrainPreviewDepth : 0;
    }

    boolean hasDepthOnlyTerrainPreview() {
        return terrainPreview == TerrainPreview.DEPTH_ONLY && terrainPreviewTarget != null;
    }

    boolean hasDepthOnlyTerrainPreview(CompositeDepthFrame.Target target) {
        return terrainPreview == TerrainPreview.DEPTH_ONLY && terrainPreviewDepth(target) != 0;
    }

    boolean hasCoveredTerrainPreview() {
        return terrainPreview != TerrainPreview.UNVERIFIED && terrainPreviewTarget != null;
    }

    boolean hasCoveredTerrainPreview(CompositeDepthFrame.Target target) {
        return terrainPreview != TerrainPreview.UNVERIFIED && terrainPreviewDepth(target) != 0;
    }

    enum WorldOutput { HYBRID, CHECK_ALPHA, DIRECT_IF_COVERED, EARLY_PASS0 }

    boolean canTryPass0() { return !directProofFailed; }

    boolean drawPass0(CompositeDepthFrame.Target target, int color, int depth, float near, float far) {
        pass0ColorAttachment = 0;
        if (!canTryPass0() || color == 0 || depth == 0 || !supportsPrimaryTerrain(target)
                || glGetQueryi(GL_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0
                || glGetQueryi(GL_ANY_SAMPLES_PASSED_CONSERVATIVE, GL_CURRENT_QUERY) != 0) return false;
        // A partial fullscreen draw cannot authorize skipping an entire host layer.
        try (var stack = MemoryStack.stackPush()) {
            var polygon = stack.callocInt(2);
            nglGetIntegerv(GL_POLYGON_MODE, MemoryUtil.memAddress(polygon));
            if (polygon.get(0) != GL_FILL || (compatibilityProfile && polygon.get(1) != GL_FILL)) return false;
        }
        for (int i = 0; i < clipDistances; i++) {
            if (glIsEnabled(GL_CLIP_DISTANCE0 + i)) return false;
        }
        int attachment = rasterColorAttachment(target);
        if (attachment == 0 || !draw(target, color, depth, near, far, 0, false, false, 0, 0, null, false, false, null,
                false, WorldOutput.EARLY_PASS0)) return false;
        pass0ColorAttachment = attachment;
        return true;
    }

    // Blocking read for the offscreen regression probe only. Runtime batches use drawPass0Fallback.
    boolean pass0WrittenForTest(CompositeDepthFrame.Target target) {
        return pass0ColorAttachment != 0 && rasterColorAttachment(target) == pass0ColorAttachment
                && glGetQueryObjecti(pass0Query, GL_QUERY_RESULT) == GL_TRUE;
    }

    boolean drawPass0Fallback(CompositeDepthFrame.Target target, Runnable draw) {
        if (pass0ColorAttachment == 0 || rasterColorAttachment(target) != pass0ColorAttachment) return false;
        glBeginConditionalRender(pass0Query, GL_QUERY_WAIT_INVERTED);
        try {
            draw.run();
        } finally {
            glEndConditionalRender();
        }
        return true;
    }

    boolean drawTerrain(CompositeDepthFrame.Target target, int color, int depth, float near, float far,
            boolean keepTerrainDepth, int machines, int leaves, TessellatorColorHandoff handoff, boolean preserveRaster,
            boolean requireTerrainCoverage, DeferredTranslucency lateTranslucency, boolean seedNativeDepth) {
        return drawTerrain(target, color, depth, near, far, keepTerrainDepth, machines, leaves, handoff, preserveRaster,
                requireTerrainCoverage, lateTranslucency, seedNativeDepth, WorldOutput.HYBRID);
    }

    boolean drawTerrain(CompositeDepthFrame.Target target, int color, int depth, float near, float far,
            boolean keepTerrainDepth, int machines, int leaves, TessellatorColorHandoff handoff, boolean preserveRaster,
            boolean requireTerrainCoverage, DeferredTranslucency lateTranslucency, boolean seedNativeDepth, WorldOutput output) {
        if (color == 0 || depth == 0 || (handoff != null && (leaves != 0 || preserveRaster))) return false;
        if (preserveRaster) {
            if (lateRaster == null || !lateRaster.target().equals(target)
                    || lateRaster.colorAttachment() != rasterColorAttachment(target)
                    || depthCopyFormat != lateDepthCopyFormat(target)) return false;
        } else {
            int depthFormat = requireTerrainCoverage ? lateDepthCopyFormat(target) : GL_DEPTH_COMPONENT24;
            if (depthFormat == 0) return false;
            resizeDepth(target.width(), target.height(), depthFormat);
        }
        return draw(target, color, depth, near, far, 0, keepTerrainDepth, false, machines, leaves, handoff,
                preserveRaster, requireTerrainCoverage, lateTranslucency, seedNativeDepth, output);
    }

    boolean drawWater(CompositeDepthFrame.Target target, int color, int depth, int mask,
            CameraInfoParameterizedEXT camera, float daylight, float scattering) {
        try {
            if (mask == 0 || color == 0 || depth == 0 || !frameDepth.hasTranslucent(target)) return false;
            setWaterView(camera, daylight, scattering);
            draw(target, color, depth, camera.nearPlane, camera.farPlane, mask, false, false, 0, 0, null, false, false, null,
                    false, WorldOutput.HYBRID);
            return true;
        } finally {
            frameDepth.discardTranslucent();
        }
    }

    void distantWater(int texture, CameraInfoParameterizedEXT camera, float daylight, float scattering) {
        distantWaterTexture = texture;
        setWaterView(camera, daylight, scattering);
    }

    private void setWaterView(CameraInfoParameterizedEXT camera, float daylight, float scattering) {
        glProgramUniform4f(program, waterView, camera.right.y, camera.up.y, camera.forward.y, daylight);
        glProgramUniform1f(program, waterScatteringScale, scattering);
    }

    void drawChest(CompositeDepthFrame.Target target, int color, int depth, float near, float far, int chest) {
        if (chest != 0 && color != 0 && depth != 0 && frameDepth.hasOpaque(target)) {
            draw(target, color, depth, near, far, 0, false, true, chest, 0, null, false, false, null,
                    false, WorldOutput.HYBRID);
        }
    }

    private boolean draw(CompositeDepthFrame.Target target, int color, int depth, float near, float far,
            int mask, boolean keepTerrainDepth, boolean special, int shape, int leaves, TessellatorColorHandoff handoff,
            boolean preserveRaster, boolean requireTerrainCoverage, DeferredTranslucency lateTranslucency,
            boolean seedNativeDepth, WorldOutput output) {
        int framebuffer = target.framebuffer();
        int width = target.width(), height = target.height();
        boolean early = output == WorldOutput.EARLY_PASS0;
        boolean water = mask != 0;
        boolean hand = preserveRaster && handBackground;
        boolean ownedTerrain = !early && !special && !water && terrainPreviewDepth(target) != 0;
        boolean useSections = ownedTerrain && partialTerrainReady && terrainPreview != TerrainPreview.DEPTH_ONLY;
        int background = early && (nightSky != null || distantTerrain != null) ? rasterColorAttachment(target)
                : ownedTerrain ? terrainPreviewColorAttachment : 0;
        boolean keepSky = nightSky != null && nightSky.target().equals(target) && nightSky.colorAttachment() == background;
        boolean keepLods = distantTerrain != null && distantTerrain.target().equals(target)
                && distantTerrain.colorAttachment() == background;
        boolean reconstruct = reconstruction && !early && !water && !special && leaves == 0 && handoff == null;
        int usedUnits = (1 << 0) | (1 << 1);
        if (reconstruct && keepSky) usedUnits |= 1 << SKY_MISS_UNIT;
        if (!early) usedUnits |= (1 << 2);
        // Standalone water returns before blending. Chest pixels must match their shape or discard.
        boolean needsRasterColor = !early && !water && !special;
        if (needsRasterColor) usedUnits |= (1 << 6);
        if (ownedTerrain) usedUnits |= (1 << 16) | (1 << 17);
        boolean layers = lodRadius > 0f && ownedTerrain && lodColor > 0 && lodColor != terrainPreviewColorAttachment
                && glIsTexture(lodColor);
        boolean useLod = (distantStart > 0f || layers) && lodDepth != 0 && glIsTexture(lodDepth);
        if (useLod && layers) usedUnits |= 1 << LOD_COLOR_UNIT;
        boolean wetLod = useLod && layers && distantStart > 0 && distantWaterTexture != 0 && glIsTexture(distantWaterTexture);
        if (wetLod) usedUnits |= 1 << LOD_WATER_UNIT;
        if (useLod) usedUnits |= 1 << LOD_UNIT;
        if (useSections) usedUnits |= (1 << SECTION_TEXTURE_UNIT);
        if (preserveRaster) usedUnits |= (1 << 10) | (1 << 11);
        if (leaves != 0 || (hand && handDrawn)) usedUnits |= (1 << 9);
        if (hand) usedUnits |= (1 << 15);
        if (aerialSky != 0) usedUnits |= (1 << 8);
        if (water) usedUnits |= (1 << 3) | (1 << 4) | (1 << 5);
        if (lateTranslucency != null) {
            usedUnits |= (1 << 4);
            if (lateTranslucency.hostDrawCaptured()) {
                usedUnits |= (1 << 3) | (1 << 5) | (1 << 12) | (1 << 13);
                if (lateTranslucency.fallbackMask() != 0) usedUnits |= (1 << 14);
            }
        }
        if (handoff != null) usedUnits |= (1 << 4);
        if (special) usedUnits |= (1 << 5);
        if (shape != 0) usedUnits |= (1 << 7);
        boolean checkCoverage = !early && (special ? shouldCheckChest() : water ? shouldCheckWater() : shouldCheckCoverage());
        boolean strictDepth = DIAGNOSTICS && Boolean.getBoolean("rtxremix.gtnh.debugLegacyComposite");
        // Whole-frame proof covers verified terrain (including DLSS, DH, and held first-person items).
        boolean candidateDirect = output == WorldOutput.DIRECT_IF_COVERED && preserveRaster && ownedTerrain && !useSections
                && !directProofFailed && !strictDepth && !keepTerrainDepth && shape == 0 && leaves == 0
                && handoff == null && lateTranslucency == null;
        boolean candidateSeed = seedNativeDepth && ownedTerrain && !keepTerrainDepth && !hand && !strictDepth;
        boolean standardClip = (!candidateDirect && !candidateSeed)
                || (glGetInteger(GL_CLIP_ORIGIN) == GL_LOWER_LEFT
                        && glGetInteger(GL_CLIP_DEPTH_MODE) == GL_NEGATIVE_ONE_TO_ONE);
        boolean direct = early || (candidateDirect && standardClip);
        boolean nativeDirectDepth = direct && (early
                || (glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_WIDTH) == width
                        && glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_HEIGHT) == height));
        boolean allowReducedDirectDepth = early || terrainPreview != TerrainPreview.UNVERIFIED;
        if (direct) usedUnits |= (1 << SECTION_TEXTURE_UNIT);
        boolean seedDepth = candidateSeed && standardClip;
        boolean writeDepth = leaves != 0 || seedDepth || (direct && (early || nativeDirectDepth));

        int previousRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int previousDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousDepthFunc = writeDepth ? glGetInteger(GL_DEPTH_FUNC) : 0;
        boolean previousDepthMask = writeDepth && glGetBoolean(GL_DEPTH_WRITEMASK);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        boolean previousAlphaTest = compatibilityProfile && glIsEnabled(GL_ALPHA_TEST);
        glGetIntegerv(GL_VIEWPORT, viewport);
        for (int i = 0; i < enabled.length; i++) enabled[i] = glIsEnabled(CAPABILITIES[i]);

        for (int bits = usedUnits; bits != 0; bits &= bits - 1) {
            int i = Integer.numberOfTrailingZeros(bits);
            textureBindings[i] = glGetIntegeri(i == SECTION_TEXTURE_UNIT ? GL_TEXTURE_BINDING_BUFFER : GL_TEXTURE_BINDING_2D, i);
            samplerBindings[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
        }
        try {
            int srcColor = needsRasterColor ? (lateRaster != null && lateRaster.target().equals(target)
                    ? lateRaster.colorAttachment() : rasterColorAttachment(target)) : 0;
            boolean needReadFbo = (needsRasterColor && srcColor == 0)
                    || ((!early && ((hand && handDrawn) || (!water && !hand))) && !canDirectCopyDepth(target, depthCopyFormat));
            if (needReadFbo) {
                glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
                if (preserveRaster && glGetInteger(GL_READ_BUFFER) != GL_COLOR_ATTACHMENT0) return false;
            }
            int opaqueDepth = depthCopy;
            if (keepTerrainDepth) {
                if (terrainBeforeEntities == 0) terrainBeforeEntities = makeCopy(depthCopyFormat, width, height);
                // Without a hand checkpoint or a foliage depth write, both stages need the same pre-entity depth.
                if (leaves == 0 && !hand) opaqueDepth = terrainBeforeEntities;
            }
            if (!early && hand && handDrawn) {
                if (handDepth == 0) handDepth = makeCopy(depthCopyFormat, width, height);
                if (canDirectCopyDepth(target, depthCopyFormat)) {
                    glCopyImageSubData(target.depthName(), GL_TEXTURE_2D, 0, 0, 0, 0,
                            handDepth, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
                } else {
                    glCopyTextureSubImage2D(handDepth, 0, 0, 0, 0, 0, width, height);
                }
            } else if (!early && !water && !hand) {
                if (canDirectCopyDepth(target, depthCopyFormat)) {
                    glCopyImageSubData(target.depthName(), GL_TEXTURE_2D, 0, 0, 0, 0,
                            opaqueDepth, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
                } else {
                    glCopyTextureSubImage2D(opaqueDepth, 0, 0, 0, 0, 0, width, height);
                }
            }
            if (needsRasterColor) {
                if (rasterColor == 0) rasterColor = makeColorCopy(width, height);
                if (srcColor != 0) copyHostColor(srcColor, rasterColor, width, height);
                else glCopyTextureSubImage2D(rasterColor, 0, 0, 0, 0, 0, width, height);
            }
            if (handoff != null && !handoff.validate(target, opaqueDepth, rasterColor, depth, near, far)) return false;
            if (keepTerrainDepth && hand && leaves == 0) {
                glCopyImageSubData(opaqueDepth, GL_TEXTURE_2D, 0, 0, 0, 0,
                        terrainBeforeEntities, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
            }
            if (water && DIAGNOSTICS && ++waterFrames == 60) logWaterDepth(depth, width, height, mask);
            if (special && DIAGNOSTICS && matchedTerrain && !loggedChestDepth) {
                logChestDepth(depth, shape, width, height, near, far);
                loggedChestDepth = true;
            }
            if (!early && !water && DIAGNOSTICS && matchedTerrain && !loggedDepth) {
                logDepth(opaqueDepth, depth, width, height, near, far);
                loggedDepth = true;
            }
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glViewport(0, 0, width, height);
            for (int capability : CAPABILITIES) glDisable(capability);
            if (compatibilityProfile) glDisable(GL_ALPHA_TEST);
            if (writeDepth) {
                glEnable(GL_DEPTH_TEST);
                glDepthFunc(GL_ALWAYS);
                glDepthMask(true);
            }
            glUseProgram(program);
            glProgramUniform2f(program, clipPlanes, near, far);
            glProgramUniform1f(program, remixFarPlane, remixFar > far ? remixFar : far);
            glProgramUniform2f(program, projectionSpread, horizontalSpread, verticalSpread);
            glProgramUniform1i(program, legacyDepthCut, strictDepth ? 1 : 0);
            glProgramUniform1i(program, seedRemixDepth, seedDepth ? 1 : 0);
            glProgramUniform1i(program, earlyPass0, early ? 1 : 0);
            glProgramUniform1i(program, hostTerrainColor, ownedTerrain && terrainPreview != TerrainPreview.DEPTH_ONLY ? 1 : 0);
            glProgramUniform1i(program, reconstructedTerrain, reconstruct ? 1 : 0);
            boolean rtxSky = rtxSkyActive && !water && !special && !early;
            boolean effectiveKeepSky = keepSky && !rtxSky;
            glProgramUniform1i(program, nightCutouts, effectiveKeepSky && !water ? 1 : 0);
            glProgramUniform1i(program, preserveBackground, effectiveKeepSky || keepLods ? 1 : 0);
            glProgramUniform1i(program, nativeRtxSky, rtxSky ? 1 : 0);
            // Pass 0 runs before DH's own fade. Only later composites need to restore its transition.
            boolean fade = keepLods && ownedTerrain && terrainPreview != TerrainPreview.DEPTH_ONLY;
            glProgramUniform1f(program, distantRtxStart, keepLods && useLod ? distantStart : 0f);
            glProgramUniform1f(program, coveredLodStart, keepLods && useLod ? coveredStart : 0f);
            glProgramUniform1f(program, lodRadiusUniform, keepLods && useLod && layers ? lodRadius : 0f);
            glProgramUniform1i(program, hasDistantWater, wetLod && keepLods ? 1 : 0);
            if (wetLod) glBindTextureUnit(LOD_WATER_UNIT, distantWaterTexture);
            if (useLod) {
                if (layers) glBindTextureUnit(LOD_COLOR_UNIT, lodColor);
                glBindTextureUnit(LOD_UNIT, lodDepth);
                glProgramUniform2f(program, lodProjection, lod22, lod23);
            }
            glProgramUniform2f(program, distantFadeRange, fade ? fadeStart : 0f, fade ? fadeEnd : 0f);
            glProgramUniform1i(program, checkRemixAlpha, output != WorldOutput.HYBRID ? 1 : 0);
            glProgramUniform1i(program, translucent, water ? 1 : 0);
            glProgramUniform1i(program, specialOnly, special ? 1 : 0);
            glProgramUniform1i(program, preserveColor, shape == 0 ? 0 : 1);
            glProgramUniform1i(program, solidLeaves, leaves == 0 ? 0 : 1);
            glProgramUniform1i(program, tessellatorColor, handoff == null ? 0 : 1);
            glProgramUniform1i(program, preserveLaterRaster, preserveRaster ? 1 : 0);
            glProgramUniform1i(program, preserveHand, hand ? 1 : 0);
            glProgramUniform1i(program, hasHandDepth, hand && handDrawn ? 1 : 0);
            glProgramUniform1i(program, hasTerrainPreview, ownedTerrain ? 1 : 0);
            glProgramUniform1i(program, fullyCoveredTerrain, ownedTerrain && terrainPreview != TerrainPreview.UNVERIFIED ? 1 : 0);
            glProgramUniform1i(program, partialTerrain, useSections ? 1 : 0);
            glProgramUniform1i(program, this.requireTerrainCoverage, requireTerrainCoverage ? 1 : 0);
            glProgramUniform1i(program, deferredWater,
                    lateTranslucency != null && lateTranslucency.hostDrawCaptured() ? 1 : 0);
            glProgramUniform1i(program, hostTranslucentDepthOnly,
                    lateTranslucency != null && lateTranslucency.hostDepthOnly() ? 1 : 0);
            glProgramUniform1i(program, hasGlass, lateTranslucency != null && lateTranslucency.glass() ? 1 : 0);
            glProgramUniform1i(program, repairEdges,
                    DIAGNOSTICS && Boolean.getBoolean("rtxremix.gtnh.debugDisableEdgeRepair") ? 0 : 1);
            glBindVertexArray(vao);
            for (int bits = usedUnits; bits != 0; bits &= bits - 1) glBindSampler(Integer.numberOfTrailingZeros(bits), 0);
            glBindTextureUnit(0, color);
            glBindTextureUnit(1, depth);
            if (reconstruct && effectiveKeepSky) {
                drawSkyMissTiles(depth);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glUseProgram(program);
                glBindTextureUnit(SKY_MISS_UNIT, skyMissTexture);
            }
            if (!early) {
                glBindTextureUnit(2, water ? waterDepth : opaqueDepth);
                if (needsRasterColor) glBindTextureUnit(6, rasterColor);
            }
            if (ownedTerrain) {
                glBindTextureUnit(16, terrainPreviewColor);
                glBindTextureUnit(17, terrainPreviewDepth);
            }
            if (useSections) glBindTextureUnit(SECTION_TEXTURE_UNIT, sectionTexture);
            if (preserveRaster) {
                glBindTextureUnit(10, beforeLateColor);
                glBindTextureUnit(11, beforeLateDepth);
            }
            if (leaves != 0) glBindTextureUnit(9, leaves);
            if (hand) {
                glBindTextureUnit(15, beforeHandColor);
                if (handDrawn) glBindTextureUnit(9, handDepth);
            }
            if (aerialSky != 0) glBindTextureUnit(8, aerialSky);
            if (water) {
                glBindTextureUnit(3, depthCopy);
                glBindTextureUnit(4, mask);
                glBindTextureUnit(5, terrainBeforeEntities);
            }
            if (lateTranslucency != null) {
                setWaterView(lateTranslucency.camera(), lateTranslucency.daylight(), lateTranslucency.scattering());
                glProgramUniform1i(program, deferredWaterWritesDepth, lateTranslucency.writesDepth() ? 1 : 0);
                glProgramUniform1i(program, hasTranslucentFallback, lateTranslucency.fallbackMask() != 0 ? 1 : 0);
                glBindTextureUnit(4, lateTranslucency.mask());
                if (lateTranslucency.hostDrawCaptured()) {
                    glBindTextureUnit(3, beforeWaterDepth);
                    glBindTextureUnit(5, afterWaterDepth);
                    glBindTextureUnit(12, beforeWaterColor);
                    glBindTextureUnit(13, lateTranslucency.hostDepthOnly() ? beforeWaterColor : afterWaterColor);
                    if (lateTranslucency.fallbackMask() != 0) glBindTextureUnit(14, lateTranslucency.fallbackMask());
                }
            }
            if (handoff != null) {
                glBindTextureUnit(4, handoff.ownedDepth());
            }
            if (special) glBindTextureUnit(5, terrainBeforeEntities);
            if (shape != 0) {
                glBindTextureUnit(7, shape);
            }
            int proof = direct ? checkDirectFrame(width, height, !early, allowReducedDirectDepth, hand) : 0;
            if (early && proof == 0) return false;
            if (proof != 0) glBindTextureUnit(SECTION_TEXTURE_UNIT, proof);
            int proofGroups = proof != 0 ? DirectFrameProof.groupCount(width, height) : 0;
            glProgramUniform1ui(program, directProofGroups, proofGroups);
            glProgramUniform1i(program, upstreamColor, proofGroups != 0 && !early
                    && Boolean.getBoolean("rtxremix.gtnh.experimentalUpstreamColor") ? 1 : 0);
            if (early) {
                if (pass0Query == 0) pass0Query = glCreateQueries(GL_ANY_SAMPLES_PASSED);
                if (pass0Query == 0) return false;
                glBeginQuery(GL_ANY_SAMPLES_PASSED, pass0Query);
                if (glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != pass0Query) return false;
            }
            if (checkCoverage) glBeginQuery(GL_ANY_SAMPLES_PASSED, special ? chestQuery : water ? waterQuery : coverageQuery);
            try {
                glDrawArrays(GL_TRIANGLES, 0, 3);
            } finally {
                if (early) glEndQuery(GL_ANY_SAMPLES_PASSED);
                if (checkCoverage) {
                    glEndQuery(GL_ANY_SAMPLES_PASSED);
                    if (special) chestPending = true;
                    else if (water) waterPending = true;
                    else coveragePending = true;
                }
            }
            if (leaves != 0 && keepTerrainDepth) {
                copyHostDepth(target, terrainBeforeEntities, width, height);
            }
            if (needsRasterColor) {
                weatherDepth = opaqueDepth;
                weatherNativeSky = rtxSky;
                weatherCompositeColor = srcColor;
            }
            return true;
        } finally {
            for (int bits = usedUnits; bits != 0; bits &= bits - 1) {
                int i = Integer.numberOfTrailingZeros(bits);
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(i == SECTION_TEXTURE_UNIT ? GL_TEXTURE_BUFFER : GL_TEXTURE_2D, textureBindings[i]);
                glBindSampler(i, samplerBindings[i]);
            }
            glActiveTexture(activeTexture);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            if (writeDepth) {
                glDepthFunc(previousDepthFunc);
                glDepthMask(previousDepthMask);
                glDisable(GL_DEPTH_TEST);
            }
            for (int i = 0; i < enabled.length; i++) {
                if (enabled[i]) glEnable(CAPABILITIES[i]);
            }
            if (previousAlphaTest) glEnable(GL_ALPHA_TEST);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousRead);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previousDraw);
        }
    }

    // Summarize each 8x8 block once. A 32x32 neighborhood then costs four
    // gathers per display pixel. This pass needs only the current primary depth
    // on unit 1 and the fullscreen VAO, both bound and restored by draw().
    private void drawSkyMissTiles(int depth) {
        if (skyMissProgram == 0) {
            skyMissProgram = GlProgram.fullscreen("""
                    #version 430 core
                    layout(binding=1) uniform sampler2D primary;
                    out float anyMiss;
                    void main() {
                        vec2 size = vec2(textureSize(primary, 0));
                        vec2 origin = floor(gl_FragCoord.xy) * 8.0;
                        vec4 z = vec4(0);
                        for (int j=1; j<8; j+=2) for (int i=1; i<8; i+=2) {
                            vec2 p = max(vec2(1), min(origin + vec2(i,j), size - 1.0));
                            z = max(z, textureGather(primary, p / size));
                        }
                        anyMiss = float(any(greaterThanEqual(z, vec4(1))));
                    }
                    """);
            skyMissFramebuffer = glCreateFramebuffers();
        }
        int width = (glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_WIDTH) + 7) / 8;
        int height = (glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_HEIGHT) + 7) / 8;
        if (skyMissTexture == 0 || skyMissWidth != width || skyMissHeight != height) {
            if (skyMissTexture != 0) glDeleteTextures(skyMissTexture);
            skyMissTexture = makeCopy(GL_R8, width, height);
            glNamedFramebufferTexture(skyMissFramebuffer, GL_COLOR_ATTACHMENT0, skyMissTexture, 0);
            if (glCheckNamedFramebufferStatus(skyMissFramebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Incomplete sky miss framebuffer");
            }
            skyMissWidth = width;
            skyMissHeight = height;
        }
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, skyMissFramebuffer);
        glViewport(0, 0, width, height);
        glUseProgram(skyMissProgram);
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    private int checkDirectFrame(int width, int height, boolean compareSnapshots, boolean allowReducedDepth, boolean beforeHand) {
        try {
            if (directProof == null) directProof = new DirectFrameProof();
            return directProof.check(width, height, compareSnapshots, allowReducedDepth, beforeHand);
        } catch (RuntimeException | LinkageError failure) {
            directProofFailed = true;
            RemixClient.LOG.warn("RTX direct output proof unavailable. Using hybrid output.", failure);
            return 0;
        }
    }

    TranslucentDepthReplay.Pass beginTranslucentDepth(CompositeDepthFrame.Target target) {
        var capture = captureBeforeTranslucent(target);
        if (capture == null) return null;
        ensureTranslucentDepth(target.width(), target.height());
        var pass = new TranslucentDepthPass(capture);
        try {
            glCopyImageSubData(depthCopy, GL_TEXTURE_2D, 0, 0, 0, 0,
                    waterDepth, GL_TEXTURE_2D, 0, 0, 0, 0, target.width(), target.height(), 1);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, waterFramebuffer);
            glDepthMask(true);
            return pass;
        } catch (RuntimeException | LinkageError error) {
            try {
                pass.close();
            } catch (RuntimeException | LinkageError cleanup) {
                if (error != cleanup) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    CompositeDepthFrame.Capture<CompositeDepthFrame.Target> captureBeforeTranslucent(CompositeDepthFrame.Target target) {
        return frameDepth.beginTranslucent(target, () -> copyHostDepth(target, depthCopy));
    }

    void captureAfterTranslucent(CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture) {
        if (!frameDepth.canFinishTranslucent(capture)) return;
        var target = capture.target();
        ensureWaterDepth(target.width(), target.height());
        copyHostDepth(target, waterDepth);
        frameDepth.finishTranslucent(capture);
    }

    private static void copyHostDepth(CompositeDepthFrame.Target target, int texture) {
        int previousRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer());
            glCopyTextureSubImage2D(texture, 0, 0, 0, 0, 0, target.width(), target.height());
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousRead);
        }
    }

    private void ensureWaterDepth(int width, int height) {
        if (waterDepth == 0) waterDepth = makeDepthTexture(width, height);
    }

    private void ensureTranslucentDepth(int width, int height) {
        if (waterFramebuffer != 0) return;
        ensureWaterDepth(width, height);
        int framebuffer = 0;
        try {
            framebuffer = glCreateFramebuffers();
            glNamedFramebufferTexture(framebuffer, GL_DEPTH_ATTACHMENT, waterDepth, 0);
            glNamedFramebufferDrawBuffer(framebuffer, GL_NONE);
            glNamedFramebufferReadBuffer(framebuffer, GL_NONE);
            if (glCheckNamedFramebufferStatus(framebuffer, GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Translucent depth framebuffer is incomplete");
            }
            waterFramebuffer = framebuffer;
        } finally {
            if (waterFramebuffer == 0 && framebuffer != 0) glDeleteFramebuffers(framebuffer);
        }
    }

    @Lwjgl3Aware
    private final class TranslucentDepthPass implements TranslucentDepthReplay.Pass {
        private final CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture;
        private final int previousRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        private final int previousDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        private final boolean depthWrite = glGetBoolean(GL_DEPTH_WRITEMASK);
        private boolean drew;

        private TranslucentDepthPass(CompositeDepthFrame.Capture<CompositeDepthFrame.Target> capture) {
            this.capture = capture;
        }

        @Override
        public void markDrawn() { drew = true; }

        @Override
        public void close() {
            boolean captured;
            try {
                captured = drew && glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == waterFramebuffer;
            } finally {
                try {
                    glDepthMask(depthWrite);
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previousDraw);
                } finally {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, previousRead);
                }
            }
            if (captured) frameDepth.finishTranslucent(capture);
        }
    }

    private boolean shouldCheckCoverage() {
        if (matchedTerrain) return false;
        if (coveragePending) {
            if (glGetQueryObjecti(coverageQuery, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE) return false;
            coveragePending = false;
            if (glGetQueryObjecti(coverageQuery, GL_QUERY_RESULT) != GL_FALSE) {
                matchedTerrain = true;
                RemixClient.LOG.info("RTX Remix confirmed ray-traced terrain pixels in the Minecraft framebuffer.");
                return false;
            }
        }
        if (sampleCountdown > 0) {
            sampleCountdown--;
            return false;
        }
        if (glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0) return false;
        if (coverageQuery == 0) coverageQuery = glGenQueries();
        sampleCountdown = 30;
        return true;
    }

    boolean matchedTerrain() {
        return matchedTerrain;
    }

    boolean matchedWater() { return matchedWater; }

    boolean matchedChest() { return matchedChest; }

    private boolean shouldCheckChest() {
        if (matchedChest) return false;
        if (chestPending) {
            if (glGetQueryObjecti(chestQuery, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE) return false;
            chestPending = false;
            if (glGetQueryObjecti(chestQuery, GL_QUERY_RESULT) != GL_FALSE) {
                matchedChest = true;
                RemixClient.LOG.info("RTX Remix confirmed ray-traced chest pixels in the Minecraft framebuffer.");
                return false;
            }
        }
        if (glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0) return false;
        if (chestQuery == 0) chestQuery = glGenQueries();
        return true;
    }

    private boolean shouldCheckWater() {
        if (matchedWater) return false;
        if (waterPending) {
            if (glGetQueryObjecti(waterQuery, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE) return false;
            waterPending = false;
            if (glGetQueryObjecti(waterQuery, GL_QUERY_RESULT) != GL_FALSE) {
                matchedWater = true;
                RemixClient.LOG.info("RTX Remix confirmed refractive water pixels in the Minecraft framebuffer.");
                return false;
            }
        }
        if (waterCountdown > 0) {
            waterCountdown--;
            return false;
        }
        if (glGetQueryi(GL_ANY_SAMPLES_PASSED, GL_CURRENT_QUERY) != 0) return false;
        if (waterQuery == 0) waterQuery = glGenQueries();
        waterCountdown = 30;
        return true;
    }

    private void logDepth(int rasterDepth, int traced, int width, int height, float near, float far) {
        int tw = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_WIDTH);
        int th = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_HEIGHT);
        int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        try (var stack = MemoryStack.stackPush()) {
            var point = stack.mallocFloat(1);
            for (int y = 1; y <= 3; y++) {
                for (int x = 1; x <= 3; x++) {
                    glGetTextureSubImage(rasterDepth, 0, x * width / 4, y * height / 4, 0,
                            1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, point);
                    float raster = point.get(0);
                    glGetTextureSubImage(traced, 0, x * tw / 4, th - 1 - y * th / 4, 0,
                            1, 1, 1, GL_RED, GL_FLOAT, point);
                    float ray = point.get(0);
                    RemixClient.LOG.info("RTX depth {}/{} raster={} traced={} rasterMeters={} tracedMeters={}",
                            x, y, raster, ray, viewDepth(raster, near, far), viewDepth(ray, near, far));
                }
            }
        } finally {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
        }
    }

    private static float viewDepth(float value, float near, float far) {
        return near * far / (far - value * (far - near));
    }

    private void logChestDepth(int traced, int shape, int width, int height, float near, float far) {
        int tw = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_WIDTH);
        int th = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_HEIGHT);
        var covered = MemoryUtil.memAllocFloat(width * height);
        var current = MemoryUtil.memAllocFloat(width * height);
        var initial = MemoryUtil.memAllocFloat(width * height);
        var ray = MemoryUtil.memAllocFloat(tw * th);
        int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        try {
            glGetTextureImage(shape, 0, GL_DEPTH_COMPONENT, GL_FLOAT, covered);
            glGetTextureImage(depthCopy, 0, GL_DEPTH_COMPONENT, GL_FLOAT, current);
            glGetTextureImage(terrainBeforeEntities, 0, GL_DEPTH_COMPONENT, GL_FLOAT, initial);
            glGetTextureImage(traced, 0, GL_RED, GL_FLOAT, ray);
            int geometry = 0, rasterized = 0, drawnAfterTerrain = 0, tracedPixels = 0;
            float bestRasterDelta = Float.POSITIVE_INFINITY;
            float bestTraceDelta = Float.POSITIVE_INFINITY;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int offset = y * width + x;
                    float model = covered.get(offset);
                    if (model <= 0 || model >= 0.999999f) continue;
                    geometry++;
                    float raster = current.get(offset);
                    float distance = viewDepth(raster, near, far);
                    float delta = Math.abs(viewDepth(model, near, far) - distance);
                    bestRasterDelta = Math.min(bestRasterDelta, delta);
                    if (delta > Math.max(0.008f, 0.001f * distance)) continue;
                    rasterized++;
                    if (raster + 0.0000002f >= initial.get(offset)) continue;
                    drawnAfterTerrain++;
                    int tx = Math.min(tw - 1, (int) ((x + 0.5) * tw / width));
                    int ty = Math.max(0, th - 1 - (int) ((y + 0.5) * th / height));
                    float traceDelta = Math.abs(viewDepth(ray.get(ty * tw + tx), near, far) - distance);
                    bestTraceDelta = Math.min(bestTraceDelta, traceDelta);
                    if (traceDelta < 0.035f) tracedPixels++;
                }
            }
            RemixClient.LOG.info("Chest depth diagnostics: shape={} raster={} drawnAfterTerrain={} traced={} bestRasterDelta={} bestTraceDelta={}",
                    geometry, rasterized, drawnAfterTerrain, tracedPixels, bestRasterDelta, bestTraceDelta);
        } finally {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            MemoryUtil.memFree(covered);
            MemoryUtil.memFree(current);
            MemoryUtil.memFree(initial);
            MemoryUtil.memFree(ray);
        }
    }

    private void logWaterDepth(int traced, int width, int height, int mask) {
        int tw = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_WIDTH);
        int th = glGetTextureLevelParameteri(traced, 0, GL_TEXTURE_HEIGHT);
        int pbo = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        try (var stack = MemoryStack.stackPush()) {
            var value = stack.mallocFloat(1);
            for (int y = 2; y < 6; y++) {
                glGetTextureSubImage(depthCopy, 0, width / 2, y * height / 10, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, value);
                float opaque = value.get(0);
                glGetTextureSubImage(waterDepth, 0, width / 2, y * height / 10, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, value);
                float transparent = value.get(0);
                glGetTextureSubImage(mask, 0, width / 2, y * height / 10, 0, 1, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, value);
                float water = value.get(0);
                glGetTextureSubImage(traced, 0, tw / 2, th - 1 - y * th / 10, 0, 1, 1, 1, GL_RED, GL_FLOAT, value);
                RemixClient.LOG.info("RTX water depth {} opaque={} transparent={} mask={} traced={}",
                        y, opaque, transparent, water, value.get(0));
            }
        } finally {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
        }
    }

    void resetCoverage() {
        if (coverageQuery != 0) glDeleteQueries(coverageQuery);
        coverageQuery = 0;
        coveragePending = false;
        matchedTerrain = false;
        sampleCountdown = 0;
        loggedDepth = false;
        if (waterQuery != 0) glDeleteQueries(waterQuery);
        waterQuery = 0;
        waterPending = false;
        matchedWater = false;
        waterCountdown = 0;
        waterFrames = 0;
        if (chestQuery != 0) glDeleteQueries(chestQuery);
        chestQuery = 0;
        chestPending = false;
        matchedChest = false;
        loggedChestDepth = false;
    }

    private void resizeDepth(int width, int height, int format) {
        if (depthWidth == width && depthHeight == height && depthCopyFormat == format) return;
        if (depthCopy != 0) glDeleteTextures(depthCopy);
        releaseCopies();
        depthCopy = makeCopy(format, width, height);
        depthWidth = width;
        depthHeight = height;
        depthCopyFormat = format;
    }

    static int makeDepthTexture(int width, int height) {
        return makeCopy(GL_DEPTH_COMPONENT24, width, height);
    }

    private static int makeColorCopy(int width, int height) {
        return makeCopy(GL_RGBA8, width, height);
    }

    private static int makeCopy(int format, int width, int height) {
        int texture = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(texture, 1, format, width, height);
        glTextureParameteri(texture, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(texture, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return texture;
    }

    private void releaseCopies() {
        if (waterFramebuffer != 0) glDeleteFramebuffers(waterFramebuffer);
        if (waterDepth != 0) glDeleteTextures(waterDepth);
        if (terrainBeforeEntities != 0) glDeleteTextures(terrainBeforeEntities);
        if (terrainPreviewDepth != 0) glDeleteTextures(terrainPreviewDepth);
        if (terrainPreviewColor != 0) glDeleteTextures(terrainPreviewColor);
        if (rasterColor != 0) glDeleteTextures(rasterColor);
        if (beforeLateColor != 0) glDeleteTextures(beforeLateColor);
        if (beforeLateDepth != 0) glDeleteTextures(beforeLateDepth);
        if (beforeWaterColor != 0) glDeleteTextures(beforeWaterColor);
        if (afterWaterColor != 0) glDeleteTextures(afterWaterColor);
        if (beforeWaterDepth != 0) glDeleteTextures(beforeWaterDepth);
        if (afterWaterDepth != 0) glDeleteTextures(afterWaterDepth);
        if (beforeHandColor != 0) glDeleteTextures(beforeHandColor);
        if (handDepth != 0) glDeleteTextures(handDepth);
        waterFramebuffer = 0;
        waterDepth = 0;
        weatherDepth = 0;
        weatherNativeSky = false;
        weatherCompositeColor = 0;
        terrainBeforeEntities = 0;
        terrainPreviewDepth = 0;
        terrainPreviewColor = 0;
        rasterColor = 0;
        beforeLateColor = 0;
        beforeLateDepth = 0;
        beforeWaterColor = 0;
        afterWaterColor = 0;
        beforeWaterDepth = 0;
        afterWaterDepth = 0;
        beforeHandColor = 0;
        handDepth = 0;
        discardLateRasterCheckpoint();
        discardTerrainPreview();
    }

    @Override
    public void close() {
        if (sectionTexture != 0) glDeleteTextures(sectionTexture);
        if (sectionBuffer != 0) glDeleteBuffers(sectionBuffer);
        if (directProof != null) directProof.close();
        if (skyMissFramebuffer != 0) glDeleteFramebuffers(skyMissFramebuffer);
        if (skyMissTexture != 0) glDeleteTextures(skyMissTexture);
        if (skyMissProgram != 0) glDeleteProgram(skyMissProgram);
        if (pass0Query != 0) glDeleteQueries(pass0Query);
        glDeleteVertexArrays(vao);
        glDeleteProgram(program);
        if (depthCopy != 0) glDeleteTextures(depthCopy);
        releaseCopies();
        resetCoverage();
    }
}

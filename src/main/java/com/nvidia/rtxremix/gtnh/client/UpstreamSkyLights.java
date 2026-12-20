package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoDistantEXT;

/**
 * Pure photometric sky-light model ported from NVIDIA rtx-remix-minecraft
 * {@code SkyLightRenderer}, {@code SkyLightState}, and {@code SkyRenderer.WeatherDomeState}.
 */
final class UpstreamSkyLights {
    static final float SUN_PATH_ROTATION_DEG = 30.0f;
    static final double SUN_PATH_ROTATION_RAD = Math.toRadians(SUN_PATH_ROTATION_DEG);
    static final float SUN_ANGULAR_DIAMETER_DEGREES = 0.53f;
    static final float MOON_ANGULAR_DIAMETER_DEGREES = 0.52f;
    static final float BASE_SUN_LUMINANCE = 30.0f;
    static final float BASE_MOON_LUMINANCE = 0.06f;
    static final float RAIN_SUN_LUMINANCE = 0.075f;
    static final float THUNDER_SUN_LUMINANCE = 0.03f;
    static final float RAIN_MOON_LUMINANCE = 0.0225f;
    static final float THUNDER_MOON_LUMINANCE = 0.0375f;
    static final float MIN_DIRECT_RADIANCE = 1.0e-6f;
    static final float WEATHER_DOME_RADIANCE_REFERENCE = 10.0f;
    static final float THUNDER_SKY_INTENSITY = 0.8f;
    static final float RAIN_DOME_MIN_INTENSITY = 0.02f;
    static final float OVERCAST_MEAN_R = 0.2393801f;
    static final float OVERCAST_MEAN_G = 0.26890025f;
    static final float OVERCAST_MEAN_B = 0.31064802f;
    static final float DEFAULT_MIE_SCATTERING_ANISOTROPY = 0.9f;
    static final float UPSTREAM_DAY_SCATTERING_SCALE = 16.0f;
    static final float UPSTREAM_NIGHT_SCATTERING_SCALE = 70.0f;

    private UpstreamSkyLights() {}

    record Evaluation(
            float sunX, float sunY, float sunZ,
            float sunSourceLuminance, float moonSourceLuminance,
            float sunR, float sunG, float sunB,
            float moonR, float moonG, float moonB,
            float weatherOpacity, float weatherIntensity) {

        boolean hasSunDirect() {
            return sunR + sunG + sunB > MIN_DIRECT_RADIANCE;
        }

        boolean hasMoonDirect() {
            return moonR + moonG + moonB > MIN_DIRECT_RADIANCE;
        }
    }

    static float[] computeSunDirection(float skyAngle, boolean atmospheric) {
        double angle = skyAngle * 2.0 * Math.PI;
        double altitude = Math.cos(angle);
        double tilt = atmospheric ? SUN_PATH_ROTATION_RAD : 0.0;
        return new float[]{
                -(float) Math.sin(angle),
                (float) (altitude * Math.cos(tilt)),
                (float) (altitude * Math.sin(tilt))
        };
    }

    static float celestialVisibility(float height) {
        float t = clamp01((height + 0.15f) / 0.20f);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Port of NVIDIA upstream {@code AtmosphericSkyGenerator.atmosphereScatteringScale(float sunHeight)}:
     * scales Rayleigh+Mie sky scattering and volumetric cloud illuminance by 16x in daytime and
     * 70x at night so the sky dome, clouds, and SKY_AMBIENT_RECT stay in photometric balance with
     * the 30.0 sun / 0.06 moon distant lights and 3D celestial billboards.
     */
    static float atmosphereScatteringScale(float sunHeight) {
        float visibility = celestialVisibility(sunHeight);
        return UPSTREAM_DAY_SCATTERING_SCALE * visibility
                + UPSTREAM_NIGHT_SCATTERING_SCALE * (1.0f - visibility);
    }

    static float[] directAtmosphereTransmittance(float height) {
        if (height <= 0.0f) {
            return new float[]{0.0f, 0.0f, 0.0f};
        }
        double zenithDegrees = Math.toDegrees(Math.acos(Math.min(1.0, height)));
        double airMass = 1.0 / (height + 0.15 * Math.pow(93.885 - zenithDegrees, -1.253));
        double mie = 0.080;
        return new float[]{
                (float) Math.exp(-(0.145 + mie) * airMass),
                (float) Math.exp(-(0.340 + mie) * airMass),
                (float) Math.exp(-(0.580 + mie) * airMass)
        };
    }

    static float weatherSunDirectScale(float rainStrength, float thunderStrength) {
        float weatherSunLuminance = lerp(RAIN_SUN_LUMINANCE, THUNDER_SUN_LUMINANCE, thunderStrength);
        return lerp(1.0f, weatherSunLuminance / BASE_SUN_LUMINANCE, rainStrength);
    }

    static float weatherMoonDirectScale(float rainStrength, float thunderStrength) {
        float weatherMoonLuminance = lerp(RAIN_MOON_LUMINANCE, THUNDER_MOON_LUMINANCE, thunderStrength);
        return lerp(1.0f, weatherMoonLuminance / BASE_MOON_LUMINANCE, rainStrength);
    }

    static Evaluation evaluate(float skyAngle, boolean atmospheric, float rainStrength, float thunderStrength,
            float sunIntensityScale) {
        float rain = clamp01(rainStrength);
        float thunder = clamp01(thunderStrength);
        float[] sunDir = computeSunDirection(skyAngle, atmospheric);
        float sunX = sunDir[0], sunY = sunDir[1], sunZ = sunDir[2];
        float moonY = -sunY;

        float sunSource = BASE_SUN_LUMINANCE * Math.max(0f, sunIntensityScale);
        float moonSource = BASE_MOON_LUMINANCE;

        float[] sunT = directAtmosphereTransmittance(sunY);
        float[] moonT = directAtmosphereTransmittance(moonY);
        float sunWeather = weatherSunDirectScale(rain, thunder);
        float moonWeather = weatherMoonDirectScale(rain, thunder);

        float sunR = sunSource * sunT[0] * sunWeather;
        float sunG = sunSource * sunT[1] * sunWeather;
        float sunB = sunSource * sunT[2] * sunWeather;
        if (sunR + sunG + sunB <= MIN_DIRECT_RADIANCE) {
            sunR = sunG = sunB = 0f;
        }

        float moonR = (moonSource * 0.85f) * moonT[0] * moonWeather;
        float moonG = (moonSource * 0.90f) * moonT[1] * moonWeather;
        float moonB = moonSource * moonT[2] * moonWeather;
        if (moonR + moonG + moonB <= MIN_DIRECT_RADIANCE) {
            moonR = moonG = moonB = 0f;
        }

        // Upstream SkyLightState.weatherDomeRadiance() + SkyRenderer.weatherDomeState()
        float moonSourceLum = moonSource * (0.85f * 0.2126f + 0.90f * 0.7152f + 0.0722f);
        float celestialIntensity = (sunSource * celestialVisibility(sunY)
                + moonSourceLum * celestialVisibility(moonY)) / WEATHER_DOME_RADIANCE_REFERENCE;
        float rainIntensity = Math.max(celestialIntensity, RAIN_DOME_MIN_INTENSITY);
        float thunderIntensity = celestialIntensity * THUNDER_SKY_INTENSITY;
        float weatherOpacity = lerp(rain, 1.0f, thunder);
        float premultiplied = lerp(rain * rainIntensity, thunderIntensity, thunder);
        float weatherIntensity = weatherOpacity > 0.0f ? premultiplied / weatherOpacity : 0.0f;

        return new Evaluation(sunX, sunY, sunZ, sunSource, moonSource,
                sunR, sunG, sunB, moonR, moonG, moonB, weatherOpacity, weatherIntensity);
    }

    static LightInfo buildDistantLight(float posX, float posY, float posZ, float angularDiameterDegrees,
            float r, float g, float b) {
        var distant = new LightInfoDistantEXT();
        distant.direction.x = -posX;
        distant.direction.y = -posY;
        distant.direction.z = -posZ;
        distant.angularDiameterDegrees = angularDiameterDegrees;
        distant.volumetricRadianceScale = 1.0f;
        return LightInfo.builder().radiance(r, g, b).distantExt(distant).build();
    }

    static float lerp(float from, float to, float amount) {
        return from + (to - from) * clamp01(amount);
    }

    static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}

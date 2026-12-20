package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.TextureFormat;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class RetainedLightRegistryTest {
    @Test
    void reusesUnchangedHandlesAndUpdatesWithTheSameHash() {
        var events = new ArrayList<String>();
        var handles = new AtomicLong(100);
        var lights = new RemixLightStore(null, 10,
                info -> {
                    events.add("create " + info.hash);
                    return handles.getAndIncrement();
                }, handle -> events.add("destroy " + handle), handle -> events.add("draw " + handle));
        var registry = lights.<String, Integer>registry(value -> LightInfo.builder().radiance(value, value, value).build());

        registry.reconcile(Map.of("torch", 12));
        registry.reconcile(Map.of("torch", 12));
        registry.drawAll();
        registry.reconcile(Map.of("torch", 14));
        registry.draw("torch");
        registry.reconcile(Map.of());
        registry.reconcile(Map.of("torch", 14));
        lights.clear();

        assertEquals(List.of("create 10", "draw 100", "create 10", "destroy 100", "draw 101", "destroy 101",
                "create 11", "destroy 102"), events);
        assertEquals(0, registry.size());
    }

    @Test
    void failedReplacementKeepsThePreviousLight() {
        var destroyed = new ArrayList<Long>();
        var drawn = new ArrayList<Long>();
        var attempts = new AtomicLong();
        var lights = new RemixLightStore(null, 10, info -> {
                    if (attempts.getAndIncrement() == 1) throw new IllegalStateException("create failed");
                    return 100;
                }, destroyed::add, drawn::add);
        var registry = lights.<String, Integer>registry(value -> LightInfo.builder().build());

        registry.update("lamp", 1);
        assertThrows(IllegalStateException.class, () -> registry.update("lamp", 2));
        registry.drawAll();
        lights.clear();
        assertEquals(List.of(100L), destroyed);
        assertEquals(List.of(100L), drawn);
    }

    @Test
    void sameNativeHandleTransfersTextureOwnershipWithoutDestroyingTheReplacement() {
        var events = new ArrayList<String>();
        var textures = new RemixTextureStore(info -> 0, Long::parseLong, handle -> events.add("texture " + handle));
        long first = textures.createFromFile("20");
        long second = textures.createFromFile("21");
        var lights = new RemixLightStore(textures, 10, info -> info.hash,
                handle -> events.add("destroy " + handle), handle -> events.add("draw " + handle));
        var registry = lights.<String, Long>registry(texture -> {
            var dome = new com.nvidia.rtxremix.LightInfoDomeEXT();
            dome.setColorTexture(texture);
            return LightInfo.builder().domeExt(dome).build();
        });

        registry.update("dome", first);
        registry.update("dome", second);
        textures.destroy(first);
        assertThrows(IllegalStateException.class, () -> textures.destroy(second));
        registry.drawAll();
        lights.clear();
        textures.destroy(second);

        assertEquals(List.of("texture 20", "draw 10", "destroy 10", "texture 21"), events);
    }

    @Test
    void failedRetirementKeepsTheReplacementAndRetriesCleanupOnClear() {
        var attempts = new AtomicLong();
        var handles = new AtomicLong(100);
        var drawn = new ArrayList<Long>();
        var destroyed = new ArrayList<Long>();
        var lights = new RemixLightStore(null, 10, info -> handles.getAndIncrement(), handle -> {
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException("destroy failed");
            destroyed.add(handle);
        }, drawn::add);
        var registry = lights.<String, Integer>registry(value -> LightInfo.builder().build());

        registry.update("lamp", 1);
        assertThrows(IllegalStateException.class, () -> registry.update("lamp", 2));
        registry.update("lamp", 2);
        registry.drawAll();
        lights.clear();

        assertEquals(List.of(101L), drawn);
        assertEquals(List.of(100L, 101L), destroyed);
    }

    @Test
    void environmentTextureSurvivesAFailedLightCleanup() {
        var events = new ArrayList<String>();
        var failDestroy = new java.util.concurrent.atomic.AtomicBoolean(true);
        var textures = new RemixTextureStore(info -> 20, file -> 20, handle -> events.add("destroy texture"));
        var lights = new RemixLightStore(textures, 10, info -> 21, handle -> {
            if (failDestroy.get()) throw new IllegalStateException("destroy light failed");
            events.add("destroy light");
        }, handle -> events.add("draw light"));
        var dome = new RemixDomeLight(info -> events.add("patch texture"), textures, lights);
        var layout = new RemixDomeLight.ImageLayout(1, 1, TextureFormat.RGBA8_UNORM, 4);
        var pixels = ByteBuffer.allocateDirect(4);

        assertTrue(dome.upload(layout, 1f, pixels));
        assertFalse(dome.upload(layout, 1f, pixels));
        dome.draw();
        assertThrows(IllegalStateException.class, lights::clear);
        assertThrows(IllegalStateException.class, textures::clear);

        failDestroy.set(false);
        lights.clear();
        dome.close();
        assertEquals(List.of("patch texture", "draw light", "destroy light", "destroy texture"), events);
    }
}

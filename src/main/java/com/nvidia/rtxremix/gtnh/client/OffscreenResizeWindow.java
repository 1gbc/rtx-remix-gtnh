package com.nvidia.rtxremix.gtnh.client;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty;
import static org.lwjgl.sdl.SDLVideo.*;

/** Gives the Remix runtime a resize target independent of Minecraft's OpenGL window. */
@Lwjgl3Aware
final class OffscreenResizeWindow {
    final long hwnd;
    private final long window;
    private final Size size;

    private OffscreenResizeWindow(long window, long hwnd, int width, int height) {
        this.window = window;
        this.hwnd = hwnd;
        size = new Size(width, height);
    }

    static OffscreenResizeWindow create(int width, int height) {
        return MainThreadExec.runOnMainThread(() -> {
            long window = SDL_CreateWindow("RTX Remix resize target", width, height,
                    SDL_WINDOW_HIDDEN | SDL_WINDOW_RESIZABLE);
            if (window == 0) throw new IllegalStateException(SDL_GetError());
            long hwnd = SDL_GetPointerProperty(SDL_GetWindowProperties(window), SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0);
            if (hwnd == 0) {
                SDL_DestroyWindow(window);
                throw new IllegalStateException("No native HWND for RTX Remix resize target");
            }
            return new OffscreenResizeWindow(window, hwnd, width, height);
        });
    }

    boolean resize(int width, int height) {
        if (!size.request(width, height, size.retrying ? System.nanoTime() : 0L)) return false;
        try {
            MainThreadExec.runOnMainThread(() -> {
                if (!SDL_SetWindowSize(window, width, height) || !SDL_SyncWindow(window)) {
                    throw new IllegalStateException(SDL_GetError());
                }
            });
        } catch (RuntimeException | LinkageError error) {
            size.failed(width, height, System.nanoTime());
            throw error;
        }
        size.confirm(width, height);
        return true;
    }

    // Sync can fail after Set succeeded. The previous size is then no longer certain.
    static final class Size {
        private int width, height;
        private boolean retrying;
        private long retryAt;

        Size(int width, int height) { confirm(width, height); }

        boolean request(int width, int height, long now) {
            if (width <= 0 || height <= 0) return false;
            return this.width != width || this.height != height || (retrying && now - retryAt >= 0);
        }

        void failed(int width, int height, long now) {
            this.width = width;
            this.height = height;
            retryAt = now + 1_000_000_000L;
            retrying = true;
        }

        void confirm(int width, int height) {
            this.width = width;
            this.height = height;
            retrying = false;
        }
    }

    void destroy() {
        MainThreadExec.runOnMainThread(() -> SDL_DestroyWindow(window));
    }
}

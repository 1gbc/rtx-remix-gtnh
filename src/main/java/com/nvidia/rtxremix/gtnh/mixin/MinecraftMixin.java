package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.client.LegacyMaterialsPack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IResourcePack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.io.File;
import java.util.List;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Shadow private List<IResourcePack> defaultResourcePacks;
    @Unique private boolean remixGtnh$checkedMaterialPack;
    @Unique private Runnable remixGtnh$finishNativeShutdown;

    @Inject(method = "refreshResources", at = @At("HEAD"))
    private void remixGtnh$addMaterialPack(CallbackInfo ci) {
        if (remixGtnh$checkedMaterialPack) return;
        remixGtnh$checkedMaterialPack = true;
        // FML has discovered the mods before the first resource refresh.
        if (RemixClient.angelicaLoaded()) return;
        var game = (Minecraft) (Object) this;
        var archive = new File(game.mcDataDir, "rtx-materials.zip");
        if (archive.isFile()) defaultResourcePacks.add(1, new LegacyMaterialsPack(archive));
    }

    @Inject(method = "shutdownMinecraftApplet", at = @At("HEAD"), require = 0)
    private void remixGtnh$closeBeforeDisplay(CallbackInfo ci) {
        // Release interop with a current GL context. Keep Native Present alive
        // while SDL destroys the parent of the Runtime-owned child window.
        remixGtnh$finishNativeShutdown = RemixClient.closeBeforeDisplay();
    }

    @Inject(method = "shutdownMinecraftApplet", at = {
            @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;destroy()V", shift = At.Shift.AFTER, remap = false),
            @At(value = "INVOKE", target = "Lorg/lwjglx/opengl/Display;destroy()V", shift = At.Shift.AFTER, remap = false)
    }, require = 0)
    private void remixGtnh$closeAfterDisplay(CallbackInfo ci) {
        Runnable finish = remixGtnh$finishNativeShutdown;
        remixGtnh$finishNativeShutdown = null;
        if (finish != null) finish.run();
    }

    @Inject(method = "runGameLoop", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;func_147120_f()V"), require = 0)
    private void remixGtnh$presentFrame(CallbackInfo ci) {
        RemixClient.presentFrame((Minecraft) (Object) this);
    }
}

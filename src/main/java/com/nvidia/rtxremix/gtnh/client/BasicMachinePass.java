package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Optional GT 5.09.54.265 adapter. The generic dispatcher emits nothing for a basic non-IMTERenderer. */
final class BasicMachinePass {
    private static final String BASE = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachine";
    private static final String DISPATCHER = "gregtech.common.render.BaseMetaTileEntityRenderer";
    private final boolean allowHatches;
    private Class<?> baseClass, dispatcherClass, customRenderer, basicMachine, hatch;
    private MethodHandle metaTile;

    BasicMachinePass(boolean allowHatches) {
        this.allowHatches = allowHatches;
    }

    boolean terrainOnly(World world, Object tile) {
        if (!(tile instanceof TileEntity te)) return false;
        Class<?> tileClass = te.getClass();
        if (baseClass != null) {
            if (tileClass != baseClass) return false;
        } else {
            if (!BASE.equals(tileClass.getName())) return false;
            baseClass = tileClass;
        }
        if (te.isInvalid() || te.getWorldObj() != world
                || world.getTileEntity(te.xCoord, te.yCoord, te.zCoord) != te) return false;
        var renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(te);
        if (renderer != null) {
            Class<?> rendererClass = renderer.getClass();
            if (dispatcherClass != null) {
                if (rendererClass != dispatcherClass) return false;
            } else {
                if (!DISPATCHER.equals(rendererClass.getName())) return false;
                dispatcherClass = rendererClass;
            }
        }
        try {
            if (metaTile == null) {
                ClassLoader loader = tileClass.getClassLoader();
                customRenderer = Class.forName("gregtech.common.render.IMTERenderer", false, loader);
                basicMachine = Class.forName(BASIC, false, loader);
                metaTile = MethodHandles.publicLookup()
                        .unreflect(tileClass.getMethod("getMetaTileEntity"))
                        .asType(MethodType.methodType(Object.class, Object.class));
            }
            Object machine = metaTile.invokeExact((Object) te);
            // GT dispatches renderTESR solely through IMTERenderer. Running overlays and
            // lit faces of basic machines belong to the current verified terrain generation.
            if (machine == null || customRenderer.isInstance(machine)) return false;
            if (basicMachine.isInstance(machine)) return true;
            if (!allowHatches) return false;
            if (hatch == null) {
                hatch = Class.forName("gregtech.api.metatileentity.implementations.MTEHatch", false,
                        tileClass.getClassLoader());
            }
            return hatch.isInstance(machine);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        } catch (Throwable error) {
            if (error instanceof RuntimeException runtime) throw runtime;
            if (error instanceof Error jvmError) throw jvmError;
            return false;
        }
    }
}

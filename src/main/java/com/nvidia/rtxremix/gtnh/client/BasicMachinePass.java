package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Method;

/** Optional GT 5.09.54.265 adapter. The generic dispatcher emits nothing for a basic non-IMTERenderer. */
final class BasicMachinePass {
    private static final String BASE = "gregtech.api.metatileentity.BaseMetaTileEntity";
    private static final String BASIC = "gregtech.api.metatileentity.implementations.MTEBasicMachine";
    private static final String DISPATCHER = "gregtech.common.render.BaseMetaTileEntityRenderer";
    private final boolean allowHatches;
    private Class<?> hatch;
    private Method metaTile;
    private Class<?> customRenderer, basicMachine;

    BasicMachinePass(boolean allowHatches) {
        this.allowHatches = allowHatches;
    }

    boolean terrainOnly(World world, Object tile) {
        if (!(tile instanceof TileEntity te) || !BASE.equals(te.getClass().getName()) || te.isInvalid()
                || te.getWorldObj() != world || world.getTileEntity(te.xCoord, te.yCoord, te.zCoord) != te) return false;
        var renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(te);
        if (renderer != null && !DISPATCHER.equals(renderer.getClass().getName())) return false;
        try {
            if (metaTile == null) {
                customRenderer = Class.forName("gregtech.common.render.IMTERenderer", false, te.getClass().getClassLoader());
                basicMachine = Class.forName(BASIC, false, te.getClass().getClassLoader());
                metaTile = te.getClass().getMethod("getMetaTileEntity");
            }
            Object machine = metaTile.invoke(te);
            // GT dispatches renderTESR solely through IMTERenderer. Running overlays and
            // lit faces of basic machines belong to the current verified terrain generation.
            if (machine == null || customRenderer.isInstance(machine)) return false;
            if (basicMachine.isInstance(machine)) return true;
            if (!allowHatches) return false;
            if (hatch == null) {
                hatch = Class.forName("gregtech.api.metatileentity.implementations.MTEHatch", false,
                        te.getClass().getClassLoader());
            }
            return hatch.isInstance(machine);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }
}

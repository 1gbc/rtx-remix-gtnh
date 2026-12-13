package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Collects mod-specific extra block icons (connected-texture arrays, random tile variants,
 * and separate frame icons) via safe cached reflection so GTNH 2.9.0 glasses capture cleanly
 * without hard compile-time dependencies on individual mod JARs.
 */
final class ModGlassSprites {
    private static final String BOTANIA_ELF_GLASS = "vazkii.botania.common.block.decor.BlockElfGlass";
    private static final String THAUMCRAFT_COSMETIC_OPAQUE = "thaumcraft.common.blocks.BlockCosmeticOpaque";
    private static final String ENDERIO_FUSED_QUARTZ = "crazypants.enderio.material.BlockFusedQuartz";
    private static final String AE2_QUARTZ_GLASS = "appeng.block.solids.BlockQuartzGlass";
    private static final String AE2_QUARTZ_LAMP = "appeng.block.solids.BlockQuartzLamp";
    private static final String AE2_EXTRA_TEXTURES = "appeng.client.texture.ExtraBlockTextures";

    private static final ClassValue<Field> BOTANIA_ICONS_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            try {
                var field = type.getDeclaredField("icons");
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    };

    private static final ClassValue<Field> THAUMCRAFT_WARDED_FIELD = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            try {
                var field = type.getField("wardedGlassIcon");
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    };

    private static final ClassValue<Method> ENDERIO_FRAME_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                var method = type.getMethod("getDefaultFrameIcon", int.class);
                method.setAccessible(true);
                return method;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    };

    private static volatile boolean ae2Initialized;
    private static volatile Object[] ae2GlintEnums;
    private static volatile Object ae2FrameEnum;
    private static volatile Method ae2GetIcon;

    private ModGlassSprites() {}

    static void append(Block block, int meta, List<IIcon> target) {
        if (block == null || target == null) return;
        String className = block.getClass().getName();
        if (BOTANIA_ELF_GLASS.equals(className)) {
            appendIconArray(BOTANIA_ICONS_FIELD.get(block.getClass()), block, target);
        } else if (THAUMCRAFT_COSMETIC_OPAQUE.equals(className) && meta == 2) {
            appendIconArray(THAUMCRAFT_WARDED_FIELD.get(block.getClass()), null, target);
        } else if (ENDERIO_FUSED_QUARTZ.equals(className)) {
            appendEnderIoFrame(block, meta, target);
        } else if (isAe2QuartzGlassClass(className)) {
            appendAe2Glints(block.getClass().getClassLoader(), target);
        }
    }

    static boolean isAe2QuartzGlass(Block block) {
        return block != null && isAe2QuartzGlassClass(block.getClass().getName());
    }

    private static boolean isAe2QuartzGlassClass(String className) {
        return AE2_QUARTZ_GLASS.equals(className) || AE2_QUARTZ_LAMP.equals(className);
    }

    static IIcon ae2FrameIcon(Block block) {
        if (block == null) return null;
        ensureAe2(block.getClass().getClassLoader());
        if (ae2FrameEnum == null || ae2GetIcon == null) return null;
        try {
            return ae2GetIcon.invoke(ae2FrameEnum) instanceof IIcon icon ? icon : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static void appendIconArray(Field field, Object owner, List<IIcon> target) {
        if (field == null) return;
        try {
            if (field.get(owner) instanceof IIcon[] icons) {
                for (var icon : icons) {
                    if (icon != null) target.add(icon);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    private static void appendEnderIoFrame(Block block, int meta, List<IIcon> target) {
        var method = ENDERIO_FRAME_METHOD.get(block.getClass());
        if (method == null) return;
        try {
            if (method.invoke(block, meta) instanceof IIcon icon) {
                target.add(icon);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    private static void appendAe2Glints(ClassLoader loader, List<IIcon> target) {
        ensureAe2(loader);
        if (ae2GlintEnums == null || ae2GetIcon == null) return;
        try {
            for (var entry : ae2GlintEnums) {
                if (entry != null && ae2GetIcon.invoke(entry) instanceof IIcon icon) {
                    target.add(icon);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    private static void ensureAe2(ClassLoader loader) {
        if (ae2Initialized) return;
        synchronized (ModGlassSprites.class) {
            if (ae2Initialized) return;
            try {
                var enumClass = Class.forName(AE2_EXTRA_TEXTURES, false, loader);
                var constants = enumClass.getEnumConstants();
                if (constants != null) {
                    var glints = new Object[3];
                    int found = 0;
                    Object frame = null;
                    for (var constant : constants) {
                        String name = ((Enum<?>) constant).name();
                        if ("BlockQuartzGlassB".equals(name)) glints[found++] = constant;
                        else if ("BlockQuartzGlassC".equals(name)) glints[found++] = constant;
                        else if ("BlockQuartzGlassD".equals(name)) glints[found++] = constant;
                        else if ("GlassFrame".equals(name)) frame = constant;
                    }
                    var method = enumClass.getMethod("getIcon");
                    method.setAccessible(true);
                    ae2GlintEnums = glints;
                    ae2FrameEnum = frame;
                    ae2GetIcon = method;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            }
            ae2Initialized = true;
        }
    }
}

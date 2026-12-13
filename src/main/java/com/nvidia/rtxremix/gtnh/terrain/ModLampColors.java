package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;
import net.minecraft.item.ItemDye;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Reads mod lamp state without requiring the mods at compile time. */
final class ModLampColors {
    // Dye order and RGB values from the pack's MrTJPCore color table.
    private static final int[] PROJECT_RED = {
            0xffffff, 0xc06300, 0xb51ab5, 0x6f84f1, 0xbfbf00, 0x6bf100, 0xf14675, 0x535353,
            0x939393, 0x008787, 0x5e00c0, 0x1313c0, 0x4f2700, 0x088700, 0xa20f06, 0x1f1f1f
    };

    private static final ClassValue<Kind> KINDS = new ClassValue<>() {
        @Override protected Kind computeValue(Class<?> type) {
            for (Class<?> parent = type; parent != null; parent = parent.getSuperclass()) {
                switch (parent.getName()) {
                    case "mrtjp.projectred.illumination.BlockLamp": return Kind.PROJECT_RED;
                    case "pl.asie.computronics.block.BlockColorfulLamp": return Kind.COMPUTRONICS;
                    case "codechicken.multipart.BlockMultipart": return Kind.MULTIPART;
                    case "com.kentington.thaumichorizons.common.blocks.BlockLight": return Kind.THAUMIC_HORIZONS;
                    case "com.rwtema.extrautils.block.BlockGreenScreen", "com.rwtema.extrautils.block.BlockColor",
                         "team.chisel.block.BlockCarvableGlowie": return Kind.DECORATIVE_CANDIDATE;
                    default: break;
                }
            }
            return Kind.OTHER;
        }
    };

    private static final ClassValue<Methods> METHODS = new ClassValue<>() {
        @Override protected Methods computeValue(Class<?> type) {
            return new Methods(method(type, "getColor"), method(type, "isOn"), method(type, "getLightValue"),
                    method(type, "side"), method(type, "getLampColor"), method(type, "jPartList"));
        }
    };

    private static final ConcurrentHashMap<Block, Kind> DECORATIVE_CACHE = new ConcurrentHashMap<>();

    private ModLampColors() {}

    static Kind kind(Block block) {
        var kind = KINDS.get(block.getClass());
        if (kind != Kind.DECORATIVE_CANDIDATE) return kind;
        return DECORATIVE_CACHE.computeIfAbsent(block,
                b -> decorativeKind(Block.blockRegistry.getNameForObject(b)));
    }

    static Kind decorativeKind(String id) {
        if ("ExtraUtilities:greenscreen".equalsIgnoreCase(id)) return Kind.GREEN_SCREEN;
        if ("ExtraUtilities:color_redstoneLight".equalsIgnoreCase(id)) return Kind.COLORED_REDSTONE;
        if ("chisel:antiBlock".equalsIgnoreCase(id)) return Kind.ANTI_BLOCK;
        return Kind.OTHER;
    }

    static Fixture decorative(Kind kind, Block block, IBlockAccess world, int x, int y, int z, int meta) {
        int level = block.getLightValue(world, x, y, z);
        if (level <= 0) return null;
        int tint = kind == Kind.COLORED_REDSTONE ? extraUtilitiesPalette(block, world, x, y, z, meta)
                : block.colorMultiplier(world, x, y, z);
        return tintedBlock(level, tint);
    }

    private static int extraUtilitiesPalette(Block block, IBlockAccess world, int x, int y, int z, int meta) {
        // BlockColor.colorMultiplier uses a shared curMetadata field. Use the palette API with explicit metadata
        // so an Angelica chunk build cannot change the color between selecting the variant and reading the palette.
        try {
            var method = ExtraUtilitiesPalette.READ;
            if (method != null && method.invoke(null, world, x, y, z, meta) instanceof float[] rgb && rgb.length >= 3) {
                return (int) (rgb[0] * 255) << 16 | (int) (rgb[1] * 255) << 8 | (int) (rgb[2] * 255);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Use the default palette when the optional world palette is unavailable.
        }
        return block.getRenderColor(meta);
    }

    static Fixture tintedBlock(int level, int tint) {
        return level <= 0 || (tint & 0xffffff) == 0 ? null
                : new Fixture(BlockLightColor.fromSrgb(tint), Math.min(level, 15), -1, 0);
    }

    static Fixture antiBlockPanel(int meta, BlockLightColor sprite) {
        int dye = meta & 15;
        if (dye == 0) return null;
        var color = sprite == null ? BlockLightColor.fromSrgb(ItemDye.field_150922_c[dye]) : sprite;
        return new Fixture(color, 4, -1, 0);
    }

    static BlockLightColor projectRed(int dye) {
        return dye >= 0 && dye < PROJECT_RED.length ? BlockLightColor.fromSrgb(PROJECT_RED[dye]) : null;
    }

    /** A null result leaves ordinary block lighting in charge. An empty result means the lamp is off. */
    static List<Fixture> read(Kind kind, TileEntity tile, int meta) {
        if (kind == Kind.THAUMIC_HORIZONS) {
            // Illumination and its solar variant use the vanilla dye RGB table in item order.
            return List.of(new Fixture(BlockLightColor.fromSrgb(ItemDye.field_150922_c[meta & 15]), 14, -1, 0));
        }
        if (tile == null || tile.isInvalid()) return null;
        try {
            var methods = METHODS.get(tile.getClass());
            return switch (kind) {
                case PROJECT_RED -> projectRedTile(tile, methods);
                case COMPUTRONICS -> computronicsTile(tile, methods);
                default -> null;
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static List<Fixture> projectRedTile(TileEntity tile, Methods methods) throws ReflectiveOperationException {
        if (methods.color() == null || methods.on() == null) return null;
        if (!Boolean.TRUE.equals(methods.on().invoke(tile))) return List.of();
        var color = projectRed(((Number) methods.color().invoke(tile)).intValue());
        return color == null ? null : List.of(new Fixture(color, 15, -1, 0));
    }

    private static List<Fixture> computronicsTile(TileEntity tile, Methods methods) throws ReflectiveOperationException {
        if (methods.rgb555() == null) return null;
        int value = ((Number) methods.rgb555().invoke(tile)).intValue() & 32767;
        return value == 0 ? List.of() : List.of(new Fixture(BlockLightColor.fromRgb555(value), 15, -1, 0));
    }

    static List<?> parts(TileEntity tile) {
        if (tile == null || tile.isInvalid()) return null;
        try {
            var method = METHODS.get(tile.getClass()).parts();
            return method != null && method.invoke(tile) instanceof List<?> parts ? parts : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static List<Fixture> multipart(List<?> parts, List<MicroblockLights.Part> areaLights) {
        if (parts == null) return null;
        var lights = new ArrayList<Fixture>();
        boolean handled = !areaLights.isEmpty();
        for (int index = 0; index < parts.size(); index++) {
            var part = parts.get(index);
            if (part == null) continue;
            int slot = index + 1;
            if (areaLights.stream().anyMatch(light -> light.partSlot() == slot)) continue;
            try {
                var api = METHODS.get(part.getClass());
                boolean projectRed = part.getClass().getName().startsWith("mrtjp.projectred.illumination.")
                        && api.color() != null && api.on() != null;
                handled |= projectRed;
                if (projectRed && !Boolean.TRUE.equals(api.on().invoke(part))) continue;
                if (api.level() == null) continue;
                int level = Math.min(15, ((Number) api.level().invoke(part)).intValue());
                if (level <= 0) continue;
                var color = projectRed ? projectRed(((Number) api.color().invoke(part)).intValue()) : BlockLightColor.NEUTRAL;
                int side = api.side() == null ? -1 : ((Number) api.side().invoke(part)).intValue();
                lights.add(new Fixture(color == null ? BlockLightColor.NEUTRAL : color, level, side, slot));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                if (!handled) return null;
            }
        }
        return handled ? lights : null;
    }

    private static Method method(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }

    enum Kind {
        PROJECT_RED, COMPUTRONICS, MULTIPART, THAUMIC_HORIZONS,
        GREEN_SCREEN, COLORED_REDSTONE, ANTI_BLOCK, DECORATIVE_CANDIDATE, OTHER;

        boolean isDecorative() { return this == GREEN_SCREEN || this == COLORED_REDSTONE; }
    }

    record Fixture(BlockLightColor color, int level, int side, int slot) {}

    private record Methods(Method color, Method on, Method level, Method side, Method rgb555, Method parts) {}

    private static final class ExtraUtilitiesPalette {
        private static final Method READ = find();

        private static Method find() {
            try {
                return Class.forName("com.rwtema.extrautils.block.BlockColorData", false, ModLampColors.class.getClassLoader())
                        .getMethod("getColorData", IBlockAccess.class, int.class, int.class, int.class, int.class);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }
}

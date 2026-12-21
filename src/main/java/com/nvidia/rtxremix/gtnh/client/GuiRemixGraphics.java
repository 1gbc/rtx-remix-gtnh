package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Category;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import cpw.mods.fml.client.config.GuiSlider;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Locale;

final class GuiRemixGraphics extends GuiScreen {
    private static final int SAVE = 100, CANCEL = 101, PREVIOUS = 102, NEXT = 103, RESET = 104;
    private static final Category[] CATEGORIES = Category.values();
    private final GuiScreen parent;
    private final EnumMap<Option, String> original = new EnumMap<>(Option.class);
    private final EnumMap<Option, String> changes = new EnumMap<>(Option.class);
    private final EnumMap<Option, String> displayed = new EnumMap<>(Option.class);
    private final EnumMap<Option, GuiButton> controls = new EnumMap<>(Option.class);
    private int categoryIndex;
    private int panelWidth;
    private boolean previewDirty;
    private boolean previewed;
    private boolean saved;
    private String waitingForPreset;
    private String error;

    GuiRemixGraphics(GuiScreen parent) {
        this.parent = parent;
        changes.putAll(RemixClient.graphicsSettings().values());
        for (Option option : Option.values()) {
            String active = RemixClient.effectiveGraphics(option);
            original.put(option, active);
            displayed.put(option, changes.getOrDefault(option, active));
        }
    }

    @Override
    public void initGui() {
        panelWidth = Math.min(236, Math.max(152, width * 43 / 100));
        rebuild();
    }

    private void rebuild() {
        buttonList.clear();
        controls.clear();
        int x = 8;
        int innerWidth = panelWidth - 16;
        buttonList.add(new GuiButton(PREVIOUS, x, 27, 22, 20, "‹"));
        buttonList.add(new GuiButton(NEXT, panelWidth - x - 22, 27, 22, 20, "›"));
        int y = 52;
        int spacing = Math.min(24, (height - 100) / 7);
        for (Option option : Option.values()) {
            if (option.category() != CATEGORIES[categoryIndex]) continue;
            int id = option.ordinal();
            var range = option.range();
            GuiButton button;
            if (range != null) {
                button = new GuiSlider(id, x, y, innerWidth, 20, "", "",
                        range.minimum(), range.maximum(), range.ticks(displayed.get(option)), false, false, slider -> {
                            slider.displayString = caption(option, range.value(slider.getValueInt()));
                            select(option, range.value(slider.getValueInt()));
                        });
                button.displayString = caption(option, displayed.get(option));
            } else {
                button = new GuiButton(id, x, y, innerWidth, 20, caption(option, displayed.get(option)));
            }
            controls.put(option, button);
            buttonList.add(button);
            y += spacing;
        }
        int footerWidth = (innerWidth - 8) / 3;
        int footerY = height - 26;
        buttonList.add(new GuiButton(RESET, x, footerY, footerWidth, 20, I18n.format("rtxremix.gui.reset")));
        buttonList.add(new GuiButton(CANCEL, x + footerWidth + 4, footerY, footerWidth, 20, I18n.format("gui.cancel")));
        buttonList.add(new GuiButton(SAVE, x + (footerWidth + 4) * 2, footerY, footerWidth, 20,
                I18n.format("rtxremix.gui.save_short")));
        refreshControls();
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == SAVE) {
            try {
                RemixClient.saveGraphics(changes);
                saved = true;
                mc.displayGuiScreen(parent);
            } catch (IOException saveError) {
                RemixClient.LOG.warn("Unable to save RTX Remix graphics settings.", saveError);
                error = I18n.format("rtxremix.gui.save_failed");
            }
        } else if (button.id == CANCEL) {
            mc.displayGuiScreen(parent);
        } else if (button.id == PREVIOUS || button.id == NEXT) {
            categoryIndex = Math.floorMod(categoryIndex + (button.id == NEXT ? 1 : -1), CATEGORIES.length);
            rebuild();
        } else if (button.id == RESET) {
            if (CATEGORIES[categoryIndex] == Category.QUALITY) {
                selectPreset(Option.PRESET.defaultValue);
            } else {
                for (Option option : Option.values()) {
                    if (option.category() == CATEGORIES[categoryIndex] && available(option)) {
                        select(option, option.defaultValue);
                    }
                }
            }
            rebuild();
        } else if (button.id >= 0 && button.id < Option.values().length) {
            Option option = Option.values()[button.id];
            if (option.range() == null) select(option, option.next(displayed.get(option), isShiftKeyDown() ? -1 : 1));
        }
    }

    private void select(Option option, String value) {
        if (value.equals(displayed.get(option))) return;
        displayed.put(option, value);
        changes.put(option, value);
        if (option == Option.PRESET && !value.equals("4")) {
            selectPreset(value);
        } else if (!option.independentOfPreset()) {
            displayed.put(Option.PRESET, "4");
            changes.put(Option.PRESET, "4");
            waitingForPreset = null;
        }
        previewDirty = true;
        refreshControls();
    }

    private void selectPreset(String value) {
        displayed.put(Option.PRESET, value);
        changes.put(Option.PRESET, value);
        for (Option manual : Option.values()) {
            if (!manual.independentOfPreset()) {
                changes.remove(manual);
                displayed.put(manual, manual.defaultValue);
            }
        }
        waitingForPreset = value;
        previewDirty = true;
    }

    private boolean available(Option option) {
        return switch (option) {
            case FRAME_GENERATION -> RemixClient.frameGenerationAvailable();
            case RECONSTRUCTION, DLSS_MODE -> displayed.get(Option.UPSCALER).equals("1");
            case RR_MODEL -> displayed.get(Option.UPSCALER).equals("1")
                    && displayed.get(Option.RECONSTRUCTION).equals("True");
            case REFRACTIVE_WATER, WATER_ANIMATION, WATER_WAVES, WATER_SCATTERING -> RemixClient.supportsWater();
            case SOLID_LEAVES -> !RemixClient.angelicaLoaded();
            case CLOUD_COVERAGE, CLOUD_SHADOWS -> displayed.get(Option.VOLUME_CLOUDS).equals("True");
            default -> true;
        };
    }

    private void refreshControls() {
        controls.forEach((option, control) -> {
            control.enabled = available(option);
            control.displayString = caption(option, displayed.get(option));
        });
    }

    @Override
    public void updateScreen() {
        if (previewDirty) {
            previewed |= RemixClient.previewGraphics(changes);
            previewDirty = false;
        }
        if (waitingForPreset != null && RemixClient.wantsTerrain()
                && waitingForPreset.equals(RemixClient.effectiveGraphics(Option.PRESET))) {
            waitingForPreset = null;
            for (Option option : Option.values()) {
                if (!option.independentOfPreset()) displayed.put(option, RemixClient.effectiveGraphics(option));
            }
            refreshControls();
        }
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void onGuiClosed() {
        if (previewed && !saved) RemixClient.previewGraphics(original);
    }

    @Override
    protected void keyTyped(char key, int code) {
        if (code == 1) mc.displayGuiScreen(parent);
        else super.keyTyped(key, code);
    }

    @Override
    public void drawScreen(int x, int y, float partialTicks) {
        if (mc.theWorld == null) drawDefaultBackground();
        drawRect(0, 0, panelWidth, height, 0xec15191f);
        drawVerticalLine(panelWidth, 0, height, 0xff526070);
        drawString(fontRendererObj, I18n.format("rtxremix.gui.title"), 8, 9, 0xffffff);
        String category = CATEGORIES[categoryIndex].name().toLowerCase(Locale.ROOT);
        drawCenteredString(fontRendererObj, I18n.format("rtxremix.gui.category." + category), panelWidth / 2, 33, 0xffffff);
        int previewX = panelWidth + 10;
        String status = I18n.format(RemixClient.wantsTerrain() ? "rtxremix.gui.live" : "rtxremix.gui.preview_off");
        String resolution = RemixClient.graphicsResolution();
        int statusWidth = fontRendererObj.getStringWidth(status);
        drawRect(previewX - 4, 6, previewX + statusWidth + 4, 21, 0xc015191f);
        drawString(fontRendererObj, status, previewX, 10, 0xffffff);
        if (!resolution.isEmpty() && fontRendererObj.getStringWidth(resolution) <= width - previewX - 10) {
            drawString(fontRendererObj, resolution, previewX, 25, 0xffffff);
        }
        if (error != null) drawString(fontRendererObj, error, 8, height - 39, 0xff8888);
        if (error == null && y >= 52 && x < panelWidth) {
            controls.forEach((option, control) -> {
                if (!control.enabled && y >= control.yPosition && y < control.yPosition + 20) {
                    String reason = option == Option.FRAME_GENERATION ? "fg_unavailable"
                            : option.category() == Category.WATER || option == Option.SOLID_LEAVES
                            ? "forge_only" : "enable_required";
                    drawString(fontRendererObj, I18n.format("rtxremix.gui." + reason), 8, height - 39, 0xbbc5d0);
                }
            });
        }
        super.drawScreen(x, y, partialTicks);
    }

    private static String caption(Option option, String value) {
        String key = "rtxremix.gui." + option.name().toLowerCase(Locale.ROOT);
        var range = option.range();
        String name = I18n.format(key);
        if (range != null) return name + "  " + range.display(range.ticks(value));
        if (option == Option.INDIRECT_BOUNCES || option == Option.BLOCK_LIGHT_LIMIT) return name + "  " + value;
        if (option.ordinal() >= Option.VOLUME_CLOUDS.ordinal()) {
            return name + "  " + I18n.format(Boolean.parseBoolean(value) ? "options.on" : "options.off");
        }
        return name + "  " + I18n.format(key + "." + value.toLowerCase(Locale.ROOT));
    }
}

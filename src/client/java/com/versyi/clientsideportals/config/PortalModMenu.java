package com.versyi.clientsideportals.config;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Mod Menu is optional; this class is only loaded by its entrypoint. */
public final class PortalModMenu implements ModMenuApi {
    @Override public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return SettingsScreen::new;
    }

    private static final class SettingsScreen extends Screen {
        private final Screen parent;

        SettingsScreen(Screen parent) {
            super(Component.translatable("client_side_portals.settings.title"));
            this.parent = parent;
        }

        @Override protected void init() {
            addRenderableWidget(CycleButton.onOffBuilder(PortalSettings.snapshotArrival())
                    .withTooltip(value -> Tooltip.create(Component.translatable("client_side_portals.settings.snapshot_arrival.tooltip")))
                    .create(width / 2 - 100, height / 2 - 36, 200, 20,
                            Component.translatable("client_side_portals.settings.snapshot_arrival"),
                            (button, value) -> PortalSettings.setSnapshotArrival(value)));
            addRenderableWidget(CycleButton.onOffBuilder(PortalSettings.destinationPrecipitation())
                    .withTooltip(value -> Tooltip.create(Component.translatable("client_side_portals.settings.destination_precipitation.tooltip")))
                    .create(width / 2 - 100, height / 2 - 12, 200, 20,
                            Component.translatable("client_side_portals.settings.destination_precipitation"),
                            (button, value) -> PortalSettings.setDestinationPrecipitation(value)));
            addRenderableWidget(CycleButton.onOffBuilder(PortalSettings.nestedPortalPreviews())
                    .withTooltip(value -> Tooltip.create(Component.translatable("client_side_portals.settings.nested_portal_previews.tooltip")))
                    .create(width / 2 - 100, height / 2 + 12, 200, 20,
                            Component.translatable("client_side_portals.settings.nested_portal_previews"),
                            (button, value) -> PortalSettings.setNestedPortalPreviews(value)));
            addRenderableWidget(CycleButton.onOffBuilder(PortalSettings.projectilePreviews())
                    .withTooltip(value -> Tooltip.create(Component.translatable("client_side_portals.settings.projectile_previews.tooltip")))
                    .create(width / 2 - 100, height / 2 + 36, 200, 20,
                            Component.translatable("client_side_portals.settings.projectile_previews"),
                            (button, value) -> PortalSettings.setProjectilePreviews(value)));
            addRenderableWidget(CycleButton.onOffBuilder(PortalSettings.nativeEntityPreviews())
                    .withTooltip(value -> Tooltip.create(Component.translatable("client_side_portals.settings.native_entity_previews.tooltip")))
                    .create(width / 2 - 100, height / 2 + 60, 200, 20,
                            Component.translatable("client_side_portals.settings.native_entity_previews"),
                            (button, value) -> PortalSettings.setNativeEntityPreviews(value)));
            addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                    .bounds(width / 2 - 100, height - 35, 200, 20).build());
        }

        @Override public void extractRenderState(GuiGraphicsExtractor graphics, int x, int y, float tick) {
            super.extractRenderState(graphics, x, y, tick);
            graphics.centeredText(font, title, width / 2, 20, 0xffffffff);
        }

        @Override public void onClose() { minecraft.gui.setScreen(parent); }
    }
}

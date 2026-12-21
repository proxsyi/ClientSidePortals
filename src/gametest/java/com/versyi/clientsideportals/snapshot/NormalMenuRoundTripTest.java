package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;
import org.slf4j.LoggerFactory;

/** Verify the stock in-world pause/options screen stack still round-trips. */
@SuppressWarnings("UnstableApiUsage")
public final class NormalMenuRoundTripTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var game = context.worldBuilder().create()) {
            context.waitFor(client -> client.level != null && client.player != null
                    && client.gui.screen() == null, 240);

            context.runOnClient(client -> {
                var original = client.gui.screen();
                try {
                    var pause = new PauseScreen(true);
                    client.gui.setScreen(pause);
                    if (client.gui.screen() != pause || !pause.showsPauseMenu())
                        throw new AssertionError("The normal in-world pause menu did not open");

                    var expectedOptionsLabel = Component.translatable("menu.options").getString();
                    var optionsButton = pause.children().stream()
                            .filter(Button.class::isInstance)
                            .map(Button.class::cast)
                            .filter(button -> button.getMessage().getString().equals(expectedOptionsLabel))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("The pause menu has no Options button"));
                    optionsButton.onPress(new InputWithModifiers() {
                        @Override public int input() { return 0; }
                        @Override public int modifiers() { return 0; }
                    });

                    if (!(client.gui.screen() instanceof OptionsScreen options)
                            || options.getLastScreen() != pause)
                        throw new AssertionError("The pause-menu Options button did not preserve its parent");
                    options.onClose();
                    if (client.gui.screen() != pause)
                        throw new AssertionError("Closing Options did not return to the pause menu");
                    pause.onClose();
                    if (client.gui.screen() != null || client.level == null || client.player == null)
                        throw new AssertionError("Closing the pause menu did not return to the active world");
                } finally {
                    if (client.gui.screen() != original) client.gui.setScreen(original);
                }
            });

            context.waitFor(client -> client.level != null && client.player != null
                    && client.gui.screen() == null, 20);
            LoggerFactory.getLogger("client_side_portals_test")
                    .info("CSP_NORMAL_MENU_ROUNDTRIP_PASS stock pause -> options -> pause -> world");
        }
    }
}

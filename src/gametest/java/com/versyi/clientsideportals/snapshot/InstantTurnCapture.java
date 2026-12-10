package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.util.Mth;
import org.slf4j.LoggerFactory;

import java.util.Arrays;

@SuppressWarnings("UnstableApiUsage")
final class InstantTurnCapture {
    private static final int WITNESSES = 6, AREA = 17 * 17;
    private static InstantTurnCapture active;
    private final Witness[] witnesses = new Witness[WITNESSES];
    private final long startDraws, startFallbacks;
    private int submitted;

    private record Witness(long serial, float yaw, long draws, long fallback, int cyan, int purple) {}

    private InstantTurnCapture() {
        startDraws = PreviewSession.frameCount();
        startFallbacks = PreviewSession.firstVisibleFallbackFrames();
    }

    static void verifyUnknown(ClientGameTestContext context, TestServerContext server, PortalOpening opening) {
        turn(context, server, opening, false, false);
    }

    static void verifyConfirmed(ClientGameTestContext context, TestServerContext server, PortalOpening opening) {
        // Exercise the actual immediate turn after player input unlocked rather
        // than warming with an extra look from another trial. If the exact
        // route is present but not prepared, do not call it an unknown portal.
        turn(context, server, opening, true, false);
        turn(context, server, opening, true, true);
    }

    private static void turn(ClientGameTestContext context, TestServerContext server,
                             PortalOpening opening, boolean known, boolean establishFirst) {
        if (establishFirst) {
            align(context, server, 180);
            context.waitFor(c -> PreviewSession.confirmedInstance(c.level, opening) != null
                    && PreviewSession.isPreparedFor(c.level, opening) && PreviewSession.activeTarget() != null, 160);
        }
        align(context, server, 0);
        var detachedIdentity = context.computeOnClient(c -> PreviewSession.confirmedInstance(c.level, opening));
        if (known != (detachedIdentity != null))
            throw new AssertionError("Instant turn control's route classification did not match observed crossing: " + known);
        long away = context.computeOnClient(c -> PreviewSession.frameCount());
        context.waitTicks(1);
        if (context.computeOnClient(c -> PreviewSession.frameCount()) != away)
            throw new AssertionError("Facing away still drew the aperture");
        var capture = context.computeOnClient(c -> {
            if (active != null) throw new AssertionError("Turn witness already active");
            active = new InstantTurnCapture();
            c.player.setYRot(180);
            c.player.setOldRot(); // First completed render actually faces the aperture.
            return active;
        });
        try {
            context.waitFor(c -> {
                for (var witness : capture.witnesses) if (witness == null) return false;
                return true;
            }, 60);
            var first = capture.witnesses[0];
            for (int i = 0; i < WITNESSES; i++) {
                var frame = capture.witnesses[i];
                if (frame.serial != first.serial + i || Math.abs(Math.abs(Mth.wrapDegrees(frame.yaw)) - 180) > .1f)
                    throw new AssertionError("Turn witness skipped a render or did not face the opening: " + Arrays.toString(capture.witnesses));
                if (known ? (frame.draws <= capture.startDraws || frame.fallback != capture.startFallbacks
                        || frame.cyan < AREA / 2)
                        : (frame.draws != capture.startDraws || frame.purple < AREA / 2 || frame.cyan >= AREA / 4))
                    throw new AssertionError((known ? (establishFirst ? "Resident" : "Confirmed") : "Unknown")
                            + " turn exposed incorrect first look: " + Arrays.toString(capture.witnesses));
            }
            if (establishFirst && context.computeOnClient(c -> PreviewSession.confirmedInstance(c.level, opening)) != detachedIdentity)
                throw new AssertionError("Offscreen occlusion changed the established route's scene");
            LoggerFactory.getLogger("client_side_portals_test").info("{} turn consecutive final renders: {}",
                    known ? (establishFirst ? "Resident" : "Confirmed") : "Unknown", Arrays.toString(capture.witnesses));
        } finally {
            context.runOnClient(c -> active = null);
        }
    }

    private static void align(ClientGameTestContext context, TestServerContext server, int yaw) {
        server.runCommand("tp @a 40.0 81 7.5 " + yaw + " 0");
        context.waitFor(c -> c.player != null && Math.abs(c.player.getX()-40) < .01
                && Math.abs(c.player.getZ()-7.5) < .01 && Math.abs(Mth.wrapDegrees(c.player.getYRot()-yaw)) < .1f, 30);
    }

    static void frame(long id) {
        if (active == null || active.submitted >= WITNESSES) return;
        active.observe(id);
    }

    private void observe(long id) {
        var client = Minecraft.getInstance();
        float yaw = client.gameRenderer.mainCamera().yRot();
        int index = submitted++;
        long draws = PreviewSession.frameCount(), fallback = PreviewSession.firstVisibleFallbackFrames();
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try(image) {
                int cyan = 0, purple = 0;
                // Upper aperture, above the crosshair, safely away from frame.
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2 - 36 * image.getHeight() / 480;
                for (int y = cy - 8; y <= cy + 8; y++)
                    for (int x = cx - 8; x <= cx + 8; x++) {
                        int pixel = image.getPixel(x, y), r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
                        if (g > r + 14 && b > r + 14) cyan++;
                        if (r > g + 12 && b > g + 25) purple++;
                    }
                witnesses[index] = new Witness(id, yaw, draws, fallback, cyan, purple);
            }
        });
    }
}

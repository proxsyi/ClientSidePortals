package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

@SuppressWarnings("UnstableApiUsage")
public final class NestedPortalTest implements FabricClientGameTest {
    private static final String NETHER = "execute in minecraft:the_nether run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final BlockPos OUTER = new BlockPos(102, 112, 0);
    private static final BlockPos NETHER_CHILD = new BlockPos(0, 128, 6);
    private static final BlockPos OVERWORLD_OUTER = new BlockPos(0, 128, -8);
    private static final BlockPos NETHER_OUTER = new BlockPos(0, 144, 3);
    private static final BlockPos NETHER_OTHER_EXIT = new BlockPos(0, 144, 5);
    private static final BlockPos END_CHILD = new BlockPos(12, 128, 6);

    @Override public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            var dir = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            server.runCommand("gamemode creative @a");
            server.runCommand("tp @a 0.5 130 0.5 0 0");
            server.runOnServer(instance -> {
                var player = instance.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("fill -4 127 -10 17 127 12 minecraft:white_concrete");
            server.runCommand("fill 0 128 6 1 130 6 minecraft:nether_portal[axis=x]");
            server.runCommand("fill 0 128 -8 1 130 -8 minecraft:nether_portal[axis=x]");
            server.runCommand("fill 12 128 6 14 128 8 minecraft:end_portal");
            context.waitFor(client -> client.level.getBlockState(NETHER_CHILD).is(Blocks.NETHER_PORTAL)
                    && client.level.getBlockState(END_CHILD).is(Blocks.END_PORTAL)
                    && client.level.getBlockState(OVERWORLD_OUTER).is(Blocks.NETHER_PORTAL), 240);
            var netherOpening = context.computeOnClient(client -> PortalOpening.at(client.level, NETHER_CHILD).orElseThrow());
            var overworldOuter = context.computeOnClient(client -> PortalOpening.at(client.level, OVERWORLD_OUTER).orElseThrow());
            var endOpening = context.computeOnClient(client -> EndPortalPatch.at(client.level, END_CHILD).orElseThrow());
            var overworld = context.computeOnClient(client -> NetherSnapshots.capture(client.level, client.player.chunkPosition(),
                    client.player.getEyePosition(), 2));

            server.runCommand(NETHER + "tp @a 2.5 145 0.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && client.player.getY() > 144.5, 240);
            server.runCommand(NETHER + "fill 0 143 1 8 143 15 minecraft:gold_block");
            server.runCommand(NETHER + "fill 0 144 3 1 146 3 minecraft:nether_portal[axis=x]");
            server.runCommand(NETHER + "fill 0 144 5 1 146 5 minecraft:nether_portal[axis=x]");
            server.runCommand(NETHER + "fill 0 144 9 8 151 9 minecraft:gold_block");
            context.waitFor(client -> client.level.getBlockState(NETHER_OUTER).is(Blocks.NETHER_PORTAL)
                    && client.level.getBlockState(NETHER_OTHER_EXIT).is(Blocks.NETHER_PORTAL), 160);
            var netherOtherExit = context.computeOnClient(client -> PortalOpening.at(client.level, NETHER_OTHER_EXIT).orElseThrow());
            var netherOuter = context.computeOnClient(client -> PortalOpening.at(client.level, NETHER_OUTER).orElseThrow());
            var nether = context.computeOnClient(client -> {
                var data = NetherSnapshots.capture(client.level, client.player.chunkPosition(), client.player.getEyePosition(), 2);
                var root = NetherSnapshots.encodeRegion(data);
                root.put("viewer", netherOpening.toTag());
                root.put("destination", netherOuter.toTag());
                return root;
            });
            var netherFile = NetherSnapshots.fileFor(dir, netherOpening);

            server.runCommand(END + "tp @a 103.5 119 1.5 0 90");
            context.waitFor(client -> client.level.dimension().equals(Level.END)
                    && client.player.getY() > 118 && client.player.getXRot() == 90, 240);
            server.runCommand(END + "fill 100 111 -2 107 111 5 minecraft:stone");
            server.runCommand(END + "fill 102 112 0 104 112 2 minecraft:end_portal");
            server.runCommand(END + "fill 100 108 12 106 119 12 minecraft:emerald_block");
            context.waitFor(client -> client.level.getBlockState(OUTER).is(Blocks.END_PORTAL)
                    && client.level.getBlockState(new BlockPos(103, 114, 12)).is(Blocks.EMERALD_BLOCK), 200);
            var outer = context.computeOnClient(client -> EndPortalPatch.at(client.level, OUTER).orElseThrow());
            var end = context.computeOnClient(client -> NetherSnapshots.capture(client.level, client.player.chunkPosition(),
                    client.player.getEyePosition(), 2));
            writeEnd(dir, endOpening, end, 103.5, 113, 7.5, 0, 0, "minecraft:the_end");
            writeEnd(dir, outer, overworld, 1, 127, 1.5, 0, 0, "minecraft:overworld");
            var pose = centerEndSource(context, server, outer);
            assertProjectedChild(context, outer, new net.minecraft.world.phys.Vec3(1, 127, 1.5),
                    new TextCameraAngles(0, 0), netherOpening);
            long framesBeforeMissing = context.computeOnClient(client -> nestedWork());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, outer)
                    && PreviewSession.endFrameCount() > 2, 240);
            context.waitTicks(12);
            if (context.computeOnClient(client -> nestedWork()) != framesBeforeMissing)
                throw new AssertionError("A nested portal without a cache was rendered");

            write(netherFile, nether);
            assertNestedDraw(context, outer, netherOpening, "Nether portal inside End preview");
            int[] showing = sample(context);
            context.runOnClient(client -> System.setProperty("clientSidePortals.testNestedPortalPreviews", "false"));
            long disabled = context.computeOnClient(client -> nestedWork());
            try {
                context.waitTicks(8);
                int[] vanilla = sample(context);
                if (context.computeOnClient(client -> nestedWork()) != disabled)
                    throw new AssertionError("Opted-out child continued rendering");
                int different = 0, linkedGold = 0;
                for (int i = 0; i < showing.length; i++) {
                    if (showing[i] != vanilla[i]) different++;
                    if (gold(showing[i]) && !gold(vanilla[i])) linkedGold++;
                }
                if (different < 30 || linkedGold < 20)
                    throw new AssertionError("The nested Nether landmark was not visible: changed="
                            + different + ", gold=" + linkedGold);
                org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                        "Nested Nether aperture with opt-out control: {} changed pixels, {} revealed gold", different, linkedGold);
            } finally {
                context.runOnClient(client -> System.clearProperty("clientSidePortals.testNestedPortalPreviews"));
            }

            // Face away: an offscreen outer opening can never draw or composite its child.
            server.runCommand(END + "tp @a " + pose + " 0 -90");
            context.waitFor(client -> client.player.getXRot() < -80, 100);
            long before = context.computeOnClient(client -> nestedWork());
            context.waitTicks(8);
            if (context.computeOnClient(client -> nestedWork()) != before)
                throw new AssertionError("An offscreen outer portal drew a nested frame");

            // Rebind the same outer opening to another confirmed landing view whose
            // forward sight contains the horizontal child instead of the upright one.
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            writeEnd(dir, outer, overworld, 13.5, 130, 1, 0, 24, "minecraft:overworld");
            centerEndSource(context, server, outer);
            assertProjectedChild(context, outer, new net.minecraft.world.phys.Vec3(13.5, 130, 1),
                    new TextCameraAngles(0, 24), endOpening);
            assertNestedDraw(context, outer, endOpening, "End portal inside End preview");
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });

            var reverse = NetherSnapshots.encodeRegion(overworld);
            reverse.put("viewer", netherOuter.toTag());
            reverse.put("destination", overworldOuter.toTag());
            write(NetherSnapshots.fileFor(dir, netherOuter), reverse);
            server.runCommand(NETHER + "tp @a 1 144.9 0.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.player.getY() > 144.5 && client.level.getBlockState(NETHER_OUTER).is(Blocks.NETHER_PORTAL), 240);
            long nestedBeforeNether = context.computeOnClient(client -> nestedWork());
            long outerBeforeNether = context.computeOnClient(client -> PreviewSession.frameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, netherOuter)
                    && PreviewSession.frameCount() > outerBeforeNether + 2, 350);
            context.waitTicks(16);
            if (context.computeOnClient(client -> nestedWork()) != nestedBeforeNether)
                throw new AssertionError("A route which reverses directly to the outer opening was rendered");
            // Preserve geometry and view; only the confirmed link changes from a cycle
            // back to the outer portal to a different destination portal.
            nether.put("destination", netherOtherExit.toTag());
            write(netherFile, nether);
            boolean graph = context.computeOnClient(client -> PreviewSession.normalPipMode(client)
                    == com.versyi.clientsideportals.pip.PortalGraphFeature.Mode.GRAPH);
            context.waitFor(client -> graph
                    ? nestedWork() > nestedBeforeNether && PipNaturalGraphTest.proofs().stream()
                            .anyMatch(proof -> proof.depth() == 2 && netherOpening.equals(proof.opening()))
                    : presentedNested(nestedBeforeNether, false, netherOpening), 350);
            org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info("Nether portal inside Nether preview rendered a confirmed nested view");
        }
    }

    private static long nestedWork() {
        return PreviewSession.nestedCompositeFrameCount() + PreviewSession.pipDrawCount();
    }

    private static boolean presentedNested(long before, boolean graph, Object exactOpening) {
        // A static graph may publish once and then reuse, but require positive
        // evidence for the exact child and depth on the native-default renderer.
        return graph ? nestedWork() > before && PipNaturalGraphTest.proofs().stream()
                .anyMatch(proof -> proof.depth() == 2 && exactOpening.equals(proof.opening()))
                : nestedWork() > before + 2;
    }

    private static boolean gold(int pixel) {
        int red = pixel >>> 16 & 255, green = pixel >>> 8 & 255, blue = pixel & 255;
        return red > 95 && green > 55 && red > green && green > blue + 24;
    }

    private static String centerEndSource(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, EndPortalPatch outer) {
        var aperture = EndViewTransform.Aperture.of(outer);
        double x = aperture.minX() + aperture.columns() * .5;
        double z = aperture.minZ() + aperture.rows() * .5;
        double y = context.computeOnClient(client -> aperture.planeY()
                + EndApertureCamera.referenceHeight(aperture, client.options.fov().get())
                - client.player.getEyeHeight());
        String position = x + " " + y + " " + z;
        server.runCommand(END + "tp @a " + position + " 0 90");
        context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                && client.player.getAbilities().flying && client.player.getXRot() == 90
                && client.gameRenderer.mainCamera().position().distanceToSqr(new net.minecraft.world.phys.Vec3(
                        x, y + client.player.getEyeHeight(), z)) < .0025, 140);
        return position;
    }

    private static void assertProjectedChild(ClientGameTestContext context, EndPortalPatch outer,
            net.minecraft.world.phys.Vec3 landing, TextCameraAngles facing, Object exactOpening) {
        context.runOnClient(client -> {
            var camera = client.gameRenderer.mainCamera();
            var eye = camera.position();
            var viewport = client.gameRenderer.mainRenderTarget();
            var screen = new com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer(viewport.width, viewport.height);
            var aperture = EndViewTransform.Aperture.of(outer);
            var hostClip = camera.getViewRotationProjectionMatrix(new org.joml.Matrix4f());
            var physical = outer.tiles().stream().map(tile -> aperture.quad(tile, eye)).toList();
            var hostMask = PipScreenMask.projectTiles(hostClip, physical, screen, null, PipProjectiveWindow.ROOT);
            var hostWindow = PipProjectiveWindow.ROOT.throughEnd(hostClip, aperture, eye);
            if (hostWindow == null || hostMask == null || !hostMask.coverage().onScreen()
                    || !outer.equals(EndPortalPatch.at(client.level, OUTER).orElseThrow()))
                throw new AssertionError("Physical End aperture isn't visible at the ordinary test pose");
            var recordedEye = landing.add(0, 1.62, 0);
            var mapped = EndApertureCamera.solve(aperture, recordedEye, facing, eye,
                    client.options.fov().get(), 512).orElseThrow();
            if (mapped.eye().distanceToSqr(recordedEye) > .0025)
                throw new AssertionError("Actual settled source did not map to the recorded landing frame");
            java.util.List<java.util.List<org.joml.Vector3fc>> childFaces;
            if (exactOpening instanceof PortalOpening portal) {
                double distance = mapped.eye().z - NetherViewTransform.center(portal).z;
                childFaces = java.util.List.of(PreviewSession.mask(portal, mapped.eye(), Math.copySign(.126, distance)));
            } else if (exactOpening instanceof EndPortalPatch end) {
                var childAperture = EndViewTransform.Aperture.of(end);
                childFaces = end.tiles().stream().map(tile -> childAperture.quad(tile, mapped.eye())).toList();
            } else throw new AssertionError("Unknown ordinary test opening " + exactOpening);
            var childMask = PipScreenMask.projectTiles(mapped.projectionRotation(), childFaces, screen, hostMask, hostWindow);
            if (childMask == null || !childMask.coverage().onScreen() || childMask.coverage().coveredPixels() < 20)
                throw new AssertionError("Exact child is not visible through the anchored physical aperture: " + exactOpening
                        + ", projected=" + (childMask == null ? null : childMask.coverage()));
            org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                    "Ordinary anchored source {}, recorded destination eye {}, exact visible nested {}, mask {}",
                    eye, recordedEye, exactOpening, childMask.coverage());
        });
    }

    private static void assertNestedDraw(ClientGameTestContext context, EndPortalPatch outer, Object exactOpening, String name) {
        long before = context.computeOnClient(client -> nestedWork());
        boolean graph = context.computeOnClient(client -> PreviewSession.normalPipMode(client)
                == com.versyi.clientsideportals.pip.PortalGraphFeature.Mode.GRAPH);
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        context.waitFor(client -> PreviewSession.isActiveFor(client.level, outer)
                && presentedNested(before, graph, exactOpening), 350);
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info("{} rendered a confirmed nested view", name);
    }

    private static int[] sample(ClientGameTestContext context) {
        var result = new java.util.concurrent.CompletableFuture<int[]>();
        context.runOnClient(client -> net.minecraft.client.Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(), image -> {
                    try (image) {
                        var rgb = new int[101 * 101];
                        int i = 0;
                        int midX = image.getWidth() / 2, midY = image.getHeight() / 2;
                        for (int y = midY - 50; y <= midY + 50; y++)
                            for (int x = midX - 50; x <= midX + 50; x++) rgb[i++] = image.getPixel(x, y);
                        result.complete(rgb);
                    } catch (RuntimeException failure) {
                        result.completeExceptionally(failure);
                    }
                }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void writeEnd(Path dir, EndPortalPatch viewer, NetherSnapshots.Capture data,
                                 double x, double y, double z, float yaw, float pitch, String dimension) {
        var root = NetherSnapshots.encodeRegion(data);
        root.putString("route", "end_portal");
        root.put("viewer", viewer.toTag());
        var arrival = new CompoundTag();
        arrival.putString("dimension", dimension);
        arrival.putDouble("x", x);
        arrival.putDouble("y", y);
        arrival.putDouble("z", z);
        arrival.putFloat("yaw", yaw);
        arrival.putFloat("pitch", pitch);
        root.put("arrival", arrival);
        write(NetherSnapshots.fileFor(dir.resolve("end-routes"), viewer.key()), root);
    }

    private static void write(Path file, CompoundTag root) {
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, file);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}

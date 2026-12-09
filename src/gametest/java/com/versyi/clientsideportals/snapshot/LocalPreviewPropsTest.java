package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.function.Predicate;

/** Real entities in an already loaded destination with no changes from the visual reader. */
@SuppressWarnings("UnstableApiUsage")
public final class LocalPreviewPropsTest implements FabricClientGameTest {
    private static final String DESTINATION = "minecraft:the_nether";
    private static final Vec3 ANCHOR = new Vec3(4, 65, 4);

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("execute in " + DESTINATION + " run forceload add 0 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD), 100);
            var read = new LocalPreviewProps();
            waitFor(context, read, v -> v.items().isEmpty() && v.boats().isEmpty(), 160);
            server.runCommand("execute in " + DESTINATION + " run fill 1 64 1 9 64 9 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 1 65 1 9 69 9 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:item 4.5 65.1 4.5 "
                    + "{Item:{id:\"minecraft:apple\",count:1},Tags:[\"portal_props_test\"]}");
            waitFor(context, read, v -> hasApple(v) && v.boats().isEmpty(), 24);
            if (context.computeOnClient(client -> !client.level.dimension().equals(Level.OVERWORLD)))
                throw new AssertionError("Viewing the first item required a dimension crossing");

            server.runCommand("execute in " + DESTINATION + " run summon minecraft:oak_boat 7.5 65.1 4.5");
            waitFor(context, read, v -> hasApple(v) && hasBoat(v), 24);

            // Collect the item through the normal player/entity interaction, not by
            // resetting the preview or deleting the known entity from its view.
            server.runCommand("execute in " + DESTINATION + " run tp @a 4.5 65 4.5");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && client.player != null && client.player.getInventory().contains(Items.APPLE.getDefaultInstance()), 120);
            waitFor(context, read, v -> !hasApple(v) && hasBoat(v), 24);
            context.waitFor(client -> !client.level.getEntitiesOfClass(AbstractBoat.class,
                    new AABB(1, 63, 1, 10, 70, 10)).isEmpty(), 100);
            context.runOnClient(client -> {
                var capture = NetherSnapshots.capture(client.level, client.player.chunkPosition(),
                        client.player.getEyePosition(), 1);
                var cache = NetherSnapshots.encodeRegion(capture);
                var historical = SnapshotDecor.read(cache, capture.minSectionY(), capture.maxSectionY(),
                        Set.of(ChunkPos.pack(0, 0))).historical();
                if (!hasBoat(historical) || hasApple(historical))
                    throw new AssertionError("Boat was not preserved after a real destination snapshot");
                verifyOldAndInvalidTags();
            });

            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Loaded singleplayer destination observed first dropped item, independently placed boat, and pickup removal");
        }
    }

    private static void verifyOldAndInvalidTags() {
        var old = new CompoundTag();
        var oldItems = new ListTag();
        var entry = new CompoundTag();
        entry.putDouble("x", 4.5);
        entry.putDouble("y", 65.1);
        entry.putDouble("z", 4.5);
        var stack = new CompoundTag();
        stack.putString("id", "minecraft:apple");
        stack.putInt("count", 1);
        entry.put("stack", stack);
        oldItems.add(entry);
        old.put("items", oldItems);
        var columns = Set.of(ChunkPos.pack(0, 0));
        var legacy = SnapshotDecor.read(old, 0, 8, columns).historical();
        if (!hasApple(legacy) || !legacy.boats().isEmpty())
            throw new AssertionError("Legacy props cache no longer resolves its saved apple");
        var boats = new ListTag();
        var fakeBoat = entry.copy();
        fakeBoat.putString("type", "minecraft:creeper");
        boats.add(fakeBoat);
        var outsideBoat = entry.copy();
        outsideBoat.putString("type", "minecraft:oak_boat");
        outsideBoat.putDouble("x", 36.5);
        boats.add(outsideBoat);
        old.put("boats", boats);
        if (!SnapshotDecor.read(old, 0, 8, columns).historical().boats().isEmpty())
            throw new AssertionError("Cached boat reader accepted a non-boat or an uncaptured position");
    }

    private static void waitFor(ClientGameTestContext context, LocalPreviewProps read,
                                Predicate<LocalPreviewProps.View> matches, int limit) {
        context.waitFor(client -> {
            read.tick(client, DESTINATION, ANCHOR);
            var view = read.view();
            return view != null && matches.test(view);
        }, limit);
    }

    private static boolean hasApple(LocalPreviewProps.View view) {
        return view.items().stream().anyMatch(drop -> drop.stack().is(Items.APPLE));
    }

    private static boolean hasBoat(LocalPreviewProps.View view) {
        return view.boats().stream().anyMatch(boat -> boat.type() == EntityTypes.OAK_BOAT);
    }
}

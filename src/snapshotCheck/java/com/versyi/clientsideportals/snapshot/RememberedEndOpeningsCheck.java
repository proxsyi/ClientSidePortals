package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

final class RememberedEndOpeningsCheck {
    private RememberedEndOpeningsCheck() {}

    static void run() {
        var dimension = "minecraft:the_end";
        var tile = new BlockPos(2, 0, -14);
        var opening = new EndPortalPatch(dimension, List.of(tile, tile.east(), tile.south(), tile.south().east()));
        var eye = new Vec3(0, 1.62, 0);
        var source = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 1024f, 0.05f, true);
        var inverse = new Matrix4f(source).invert();
        var aperture = EndViewTransform.Aperture.of(opening);
        for (int i = 0; i < AutomaticPreviews.discoverySampleCount(); i++) {
            var direction = AutomaticPreviews.discoveryDirection(inverse, i);
            if (direction.y >= 0) continue;
            double distance = (aperture.planeY() - eye.y) / direction.y;
            if (distance < 0 || distance > AutomaticPreviews.DISTANCE) continue;
            var hit = BlockPos.containing(eye.add(direction.scale(distance)));
            require(!opening.tiles().contains(hit), "coarse ray " + i + " unexpectedly reaches an End tile");
        }

        var witness = RememberedEndOpenings.projectedWitness(aperture, tile, eye, source, inverse);
        require(witness != null && BlockPos.containing(witness).equals(tile),
                "actual clipped End tile is visible between all sparse samples");
        require(RememberedEndOpenings.projectedWitness(aperture, tile, eye,
                new Matrix4f(source).rotateY((float) Math.PI),
                new Matrix4f(source).rotateY((float) Math.PI).invert()) == null, "look away has no projected witness");

        var scope = new PortalCacheScope(new Object(), Path.of("existing-local-scope"));
        var memory = new RememberedEndOpenings();
        memory.confirm(scope, opening);
        var rays = new AtomicInteger();
        java.util.function.Function<Vec3, BlockPos> trace = point -> {
            rays.incrementAndGet();
            return BlockPos.containing(point);
        };
        var found = memory.sighting(scope, dimension, eye, source, inverse, p -> true, trace, p -> opening);
        require(found != null && found.opening().equals(opening) && rays.get() == 1,
                "known End opening is rediscovered with one exact loaded witness");
        rays.set(0);
        require(memory.sighting(scope, dimension, eye, source, inverse, p -> true,
                p -> { rays.incrementAndGet(); return null; }, p -> opening) == null && rays.get() <= 4,
                "complete terrain occlusion cannot activate a known route and witness work is bounded");
        require(memory.sighting(scope, dimension, eye, source, inverse, p -> true, trace,
                p -> new EndPortalPatch(dimension, List.of(tile))) == null,
                "same coordinate with changed shape cannot activate stale data");
        rays.set(0);
        require(memory.sighting(scope, dimension, eye, source, inverse, p -> false, trace, p -> opening) == null
                        && rays.get() == 0, "unloaded source cannot be discovered");
        require(memory.sighting(scope, dimension, eye.add(0, 0, 14), source, inverse, p -> true, trace,
                p -> opening) == null && rays.get() == 0, "shared draw distance bounds the fallback");
        require(memory.sighting(scope, dimension, new Vec3(0, .5, 0), source, inverse, p -> true, trace,
                p -> opening) == null && rays.get() == 0, "portal bottom never admits an End witness");
        var anotherScope = new PortalCacheScope(new Object(), scope.directory());
        require(memory.sighting(anotherScope, dimension, eye, source, inverse, p -> true, trace,
                p -> opening) == null && rays.get() == 0, "a replacement scope cannot inherit remembered routes");
        System.out.println("Known End aperture between every sparse ray verified; unknown, offscreen, blocked and stale rejected.");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Supplier;

/** Carries native animated sprite IDs from a detached mesh build to its later draws. */
public final class PreviewAnimatedSprites {
    private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();

    private PreviewAnimatedSprites() {}

    private record Capture(Set<Identifier> ids, IdentityHashMap<BlockQuadOutput, BlockQuadOutput> outputs) {}

    public static BlockQuadOutput trackOutput(BlockQuadOutput output) {
        var captured = CAPTURE.get();
        if (captured == null) return output;
        return captured.outputs.computeIfAbsent(output, delegate -> (x, y, z, quad, instance) -> {
            captureSprite(quad.materialInfo().sprite());
            delegate.put(x, y, z, quad, instance);
        });
    }

    public static void captureSprite(TextureAtlasSprite sprite) {
        var captured = CAPTURE.get();
        if (captured != null && sprite != null && sprite.isAnimated()) {
            captured.ids.add(sprite.contents().name());
        }
    }

    static Compiled capture(BlockStateModelSet models, DetachedSectionRegion region, SectionPos section,
                            Supplier<SectionCompiler.Results> compile) {
        var enclosing = CAPTURE.get();
        var spriteIds = new HashSet<Identifier>();
        CAPTURE.set(new Capture(spriteIds, new IdentityHashMap<>()));
        try {
            // Some Fabric renderers transform or replace emitted quads. Keep native
            // model dependencies from this section's palette as a conservative fallback.
            var visited = java.util.Collections.newSetFromMap(new IdentityHashMap<BlockStateModel, Boolean>());
            var parts = new ArrayList<BlockStateModelPart>();
            var random = RandomSource.create(0);
            region.forEachSectionState(section, state -> {
                if (state.getRenderShape() != RenderShape.MODEL) return;
                var model = models.get(state);
                if (!visited.add(model)) return;
                captureSprite(model.particleMaterial().sprite());
                for (long seed = 0; seed < 4; seed++) {
                    parts.clear();
                    random.setSeed(seed);
                    model.collectParts(random, parts);
                    for (var part : parts) {
                        for (var direction : Direction.values())
                            for (var quad : part.getQuads(direction)) captureSprite(quad.materialInfo().sprite());
                        for (var quad : part.getQuads(null)) captureSprite(quad.materialInfo().sprite());
                    }
                }
            });
            return new Compiled(compile.get(), Set.copyOf(spriteIds));
        } finally {
            if (enclosing == null) CAPTURE.remove();
            else CAPTURE.set(enclosing);
        }
    }

    static void markActive(Minecraft client, Iterable<Identifier> sprites) {
        var ids = sprites.iterator();
        if (!ids.hasNext()) return;
        if (!(client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS) instanceof TextureAtlas atlas)) return;
        // Sodium marks any sprite returned by this vanilla lookup as visible. Resolve it against the current atlas.
        do {
            atlas.getSprite(ids.next());
        } while (ids.hasNext());
    }

    record Compiled(SectionCompiler.Results mesh, Set<Identifier> sprites) {}
}

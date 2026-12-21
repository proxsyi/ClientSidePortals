package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.Vec3;
import com.mojang.serialization.Codec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Internal extension point for confirmed portal types; detection, cache reads and drawing stay separate. */
interface CachedPortalRoute<P> {
    CachedPortalRoute<PortalOpening> NETHER = new Nether();
    CachedPortalRoute<EndPortalPatch> END = new End();
    List<CachedPortalRoute<?>> VANILLA = List.of(NETHER, END);

    @FunctionalInterface
    interface EndSnapshotReader {
        SnapshotRegion.EndArrival read(Path file, EndPortalPatch viewer,
                                       Codec<PalettedContainer<BlockState>> codec) throws IOException;
    }

    @FunctionalInterface
    interface NetherSnapshotReader {
        SnapshotRegion read(Path file, PortalOpening viewer,
                            Codec<PalettedContainer<BlockState>> codec) throws IOException;
    }

    boolean matches(BlockState block);
    Optional<P> opening(ClientLevel level, BlockPos pos, Vec3 eye);
    boolean active(ClientLevel level, P opening);
    Optional<P> snapshotOpening(SnapshotRegion region, BlockPos pos, Vec3 eye);
    PreparedNested prepareNested(Path directory, P opening, Codec<PalettedContainer<BlockState>> codec) throws IOException;

    /** Confirm snapshot shape without imposing any one camera; no cache I/O or live world queries. */
    default Optional<IndexedOpening<P>> indexedOpening(SnapshotRegion region, BlockPos pos) { return Optional.empty(); }

    record IndexedOpening<P>(Sighting<P> sighting, List<BlockPos> tiles,
                             java.util.function.Function<Vec3, List<List<org.joml.Vector3fc>>> quads) {
        public IndexedOpening { tiles = List.copyOf(tiles); }
    }

    record PreparedNested(PortalOpening nether, EndPortalPatch end, SnapshotRegion.EndArrival arrival,
                          SnapshotRegion region, SnapshotBlockLight light, CacheStamp stamp) {
        enum Live { UNKNOWN, EXACT, DIFFERENT }

        Live live(ClientLevel level) {
            String dimension = level.dimension().identifier().toString();
            if (!viewerDimension().equals(dimension)) return Live.DIFFERENT;
            if (nether != null) {
                for (int x = -1; x <= nether.width(); x++) {
                    var edge = nether.corner().relative(nether.axis() == net.minecraft.core.Direction.Axis.X
                            ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.SOUTH, x);
                    if (!hasColumn(level, edge)) return Live.UNKNOWN;
                }
                return PortalOpening.at(dimension, nether.corner(), pos -> hasColumn(level, pos)
                        ? Optional.of(level.getBlockState(pos)) : Optional.empty(), true)
                        .filter(nether::equals).isPresent() ? Live.EXACT : Live.DIFFERENT;
            }
            for (BlockPos tile : end.tiles()) {
                if (!hasColumn(level, tile) || !hasColumn(level, tile.north()) || !hasColumn(level, tile.south())
                        || !hasColumn(level, tile.east()) || !hasColumn(level, tile.west())) return Live.UNKNOWN;
            }
            return EndPortalPatch.at(level, end.tiles().getFirst()).filter(end::equals).isPresent()
                    ? Live.EXACT : Live.DIFFERENT;
        }

        private static boolean hasColumn(ClientLevel level, BlockPos position) {
            return level.hasChunk(position.getX() >> 4, position.getZ() >> 4);
        }

        String viewerDimension() { return nether != null ? nether.dimension() : end.dimension(); }

        Vec3 center() { return nether != null ? NetherViewTransform.center(nether) : EndViewTransform.center(end); }
    }

    record CacheStamp(Path file, Object identity, java.nio.file.attribute.FileTime modified, long size) {
        static CacheStamp read(Path file) throws IOException {
            var attributes = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) throw new IOException("Nested cache is not a regular file");
            return new CacheStamp(file, attributes.fileKey(), attributes.lastModifiedTime(), attributes.size());
        }

        boolean current() {
            try { return identity != null && equals(read(file)); }
            catch (IOException | RuntimeException unavailable) { return false; }
        }
    }

    default Optional<Sighting<P>> snapshotSight(SnapshotRegion region, BlockPos pos, Vec3 eye) {
        return snapshotOpening(region, pos, eye).map(opening -> new Sighting<>(this, opening));
    }

    /** Worker thread: use only the confirmed opening, local cache and snapshot codec. */
    Activation prepare(Path directory, P opening, Codec<PalettedContainer<BlockState>> codec) throws IOException;

    default Optional<Sighting<P>> sight(ClientLevel level, BlockPos pos, Vec3 eye) {
        return opening(level, pos, eye).map(opening -> new Sighting<>(this, opening));
    }

    @FunctionalInterface
    interface Activation {
        /** Client thread: recheck scene and sighting before activation. */
        void start(Minecraft client, ClientLevel level, java.util.function.BooleanSupplier stillCurrent);

        default void prewarm(Minecraft client, ClientLevel level, java.util.function.BooleanSupplier stillCurrent) {}
        default CacheStamp diskStamp() { return null; }
        default void start(Minecraft client, ClientLevel level) {
            start(client, level, () -> client.level == level);
        }
    }

    record Sighting<P>(CachedPortalRoute<P> route, P opening) {
        PreparedNested prepareNested(Path directory, Codec<PalettedContainer<BlockState>> codec) throws IOException {
            return route.prepareNested(directory, opening, codec);
        }

        boolean active(ClientLevel level) { return route.active(level, opening); }

        Activation prepare(Path directory, Codec<PalettedContainer<BlockState>> codec) throws IOException {
            return route.prepare(directory, opening, codec);
        }
    }

    final class Nether implements CachedPortalRoute<PortalOpening> {
        @Override public boolean matches(BlockState block) { return block.is(Blocks.NETHER_PORTAL); }

        @Override public Optional<PortalOpening> opening(ClientLevel level, BlockPos pos, Vec3 eye) {
            return PortalOpening.at(level, pos);
        }

        @Override public Optional<PortalOpening> snapshotOpening(SnapshotRegion region, BlockPos pos, Vec3 eye) {
            return PortalOpening.at(region.destinationDimension(), pos, region::blockState, true);
        }

        @Override public Optional<IndexedOpening<PortalOpening>> indexedOpening(SnapshotRegion region, BlockPos pos) {
            return snapshotOpening(region, pos, Vec3.ZERO).map(opening -> {
                var tiles = new java.util.ArrayList<BlockPos>(opening.width() * opening.height());
                var direction = opening.axis() == net.minecraft.core.Direction.Axis.X
                        ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.SOUTH;
                for (int y = 0; y < opening.height(); y++) for (int x = 0; x < opening.width(); x++)
                    tiles.add(opening.corner().relative(direction, x).above(y));
                return new IndexedOpening<>(new Sighting<>(this, opening), tiles, eye -> {
                    var center = NetherViewTransform.center(opening);
                    double signed = opening.axis() == net.minecraft.core.Direction.Axis.X
                            ? eye.z - center.z : eye.x - center.x;
                    return Math.abs(signed) < 0.135 ? List.of()
                            : List.of(PreviewSession.mask(opening, eye, Math.copySign(0.126, signed)));
                });
            });
        }

        @Override public PreparedNested prepareNested(Path directory, PortalOpening opening,
                Codec<PalettedContainer<BlockState>> codec) throws IOException {
            return prepareNested(directory, opening, codec, SnapshotRegion::read);
        }

        PreparedNested prepareNested(Path directory, PortalOpening opening,
                Codec<PalettedContainer<BlockState>> codec, NetherSnapshotReader reader) throws IOException {
            Path file = NetherSnapshots.fileFor(directory, opening);
            if (!Files.isRegularFile(file)) return null;
            var stamp = CacheStamp.read(file);
            var region = reader.read(file, opening, codec);
            if (!stamp.equals(CacheStamp.read(file))) return null;
            return new PreparedNested(opening, null, null, region, SnapshotBlockLight.rebuild(region), stamp);
        }

        @Override public boolean active(ClientLevel level, PortalOpening opening) {
            return PreviewSession.isActiveFor(level, opening);
        }

        @Override public Activation prepare(Path directory, PortalOpening opening,
                                             Codec<PalettedContainer<BlockState>> codec) throws IOException {
            Path file = NetherSnapshots.fileFor(directory, opening);
            if (!Files.isRegularFile(file)) return null;
            var stamp = CacheStamp.read(file);
            var region = SnapshotRegion.read(file, opening, codec);
            if (!stamp.equals(CacheStamp.read(file))) return null;
            return prepare(region, opening, stamp);
        }

        static Activation prepare(SnapshotRegion region, PortalOpening opening) {
            return prepare(region, opening, null);
        }

        private static Activation prepare(SnapshotRegion region, PortalOpening opening, CacheStamp stamp) {
            var light = SnapshotBlockLight.rebuild(region);
            return new Activation() {
                @Override public CacheStamp diskStamp() { return stamp; }

                @Override
                public void start(Minecraft client, ClientLevel level, java.util.function.BooleanSupplier stillCurrent) {
                    if (stillCurrent.getAsBoolean()) PreviewSession.startNativeNether(client, level, opening, region, light);
                }

                @Override
                public void prewarm(Minecraft client, ClientLevel level, java.util.function.BooleanSupplier stillCurrent) {
                    if (stillCurrent.getAsBoolean()) PreviewSession.startDistant(client, level, opening, region, light);
                }
            };
        }
    }

    final class End implements CachedPortalRoute<EndPortalPatch> {
        @Override public boolean matches(BlockState block) { return block.is(Blocks.END_PORTAL); }

        @Override public Optional<EndPortalPatch> opening(ClientLevel level, BlockPos pos, Vec3 eye) {
            return EndPortalPatch.at(level, pos)
                    .filter(opening -> eye.y > EndViewTransform.center(opening).y + 0.025);
        }

        @Override public Optional<EndPortalPatch> snapshotOpening(SnapshotRegion region, BlockPos pos, Vec3 eye) {
            return EndPortalPatch.at(region.destinationDimension(), pos, region::blockState)
                    .filter(opening -> eye.y > EndViewTransform.center(opening).y + 0.025);
        }

        @Override public Optional<IndexedOpening<EndPortalPatch>> indexedOpening(SnapshotRegion region, BlockPos pos) {
            return EndPortalPatch.at(region.destinationDimension(), pos, region::blockState).map(opening -> {
                var aperture = EndViewTransform.Aperture.of(opening);
                return new IndexedOpening<>(new Sighting<>(this, opening), opening.tiles(), eye ->
                        eye.y <= aperture.planeY() + 0.025 ? List.of()
                                : opening.tiles().stream().map(tile -> aperture.quad(tile, eye)).toList());
            });
        }

        @Override public PreparedNested prepareNested(Path directory, EndPortalPatch opening,
                Codec<PalettedContainer<BlockState>> codec) throws IOException {
            return prepareNested(directory, opening, codec, SnapshotRegion::readEnd);
        }

        PreparedNested prepareNested(Path directory, EndPortalPatch opening,
                Codec<PalettedContainer<BlockState>> codec, EndSnapshotReader reader) throws IOException {
            Path file = NetherSnapshots.fileFor(directory.resolve("end-routes"), opening.key());
            if (!Files.isRegularFile(file)) return null;
            var stamp = CacheStamp.read(file);
            var arrival = reader.read(file, opening, codec);
            if (!stamp.equals(CacheStamp.read(file))) return null;
            return new PreparedNested(null, opening, arrival, arrival.region(), SnapshotBlockLight.rebuild(arrival.region()), stamp);
        }

        @Override public boolean active(ClientLevel level, EndPortalPatch opening) {
            return PreviewSession.isActiveFor(level, opening);
        }

        @Override public Activation prepare(Path directory, EndPortalPatch opening,
                                             Codec<PalettedContainer<BlockState>> codec) throws IOException {
            Path file = NetherSnapshots.fileFor(directory.resolve("end-routes"), opening.key());
            if (!Files.isRegularFile(file)) return null;
            var stamp = CacheStamp.read(file);
            var arrival = SnapshotRegion.readEnd(file, opening, codec);
            var light = SnapshotBlockLight.rebuild(arrival.region());
            if (!stamp.equals(CacheStamp.read(file))) return null;
            return new Activation() {
                @Override public CacheStamp diskStamp() { return stamp; }

                @Override public void start(Minecraft client, ClientLevel level, java.util.function.BooleanSupplier stillCurrent) {
                    if (stillCurrent.getAsBoolean()) PreviewSession.startEnd(client, level, opening, arrival, light);
                }
            };
        }
    }
}

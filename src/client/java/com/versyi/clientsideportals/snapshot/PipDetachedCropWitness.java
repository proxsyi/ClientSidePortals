package com.versyi.clientsideportals.snapshot;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.versyi.clientsideportals.render.PortalCrop;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.List;

/** Disposable test tap. Normal frames do not allocate/read these diagnostic targets. */
final class PipDetachedCropWitness {
    static final boolean ENABLED = Boolean.getBoolean("clientSidePortals.testPipCropDetachedWitness")
            && FabricLoader.getInstance().isDevelopmentEnvironment();
    private static boolean requested;
    private static Pair pending;

    private PipDetachedCropWitness() {}

    record Pair(PreviewTarget full, PreviewTarget cropped, PortalCrop.Plan crop) implements AutoCloseable {
        @Override public void close() {
            cropped.close();
            full.close();
        }
    }

    static void request() { requested = ENABLED; }
    static boolean ready() { return pending != null; }

    static Pair take() {
        var pair = pending;
        pending = null;
        return pair;
    }

    static void observe(Minecraft client, CommandEncoder encoder, List<PreviewTarget.Layer> layers,
                        PortalCrop.Plan crop, Matrix4f fullClip, Matrix4f croppedClip, Vector4f exit,
                        Vec3 eye, PortalRasterWindow oldScissor, SnapshotAtmosphere atmosphere,
                        SnapshotLighting lighting) {
        if (!requested || pending != null) return;
        requested = false;
        var full = new PreviewTarget(crop.reference().width(), crop.reference().height(), lighting);
        var small = new PreviewTarget(crop.raster().width(), crop.raster().height(), lighting);
        full.drawUploaded(client, encoder, layers, fullClip, exit, eye, oldScissor, atmosphere);
        small.drawUploaded(client, encoder, layers, croppedClip, exit, eye,
                oldScissor == null ? null : oldScissor.inside(crop), atmosphere);
        pending = new Pair(full, small, crop);
    }
}

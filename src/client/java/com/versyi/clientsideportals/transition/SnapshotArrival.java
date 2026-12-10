package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** A lease on cached render geometry, never attached to the live world or its collisions. */
public interface SnapshotArrival extends AutoCloseable {
    RenderTarget draw(Minecraft client, Vec3 eye, float yaw, float pitch, Matrix4f projection, ArrivalSkyFrame matchingSky);
    void warm();
    default boolean canReveal() { return true; }
    @Override void close();
}

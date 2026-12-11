package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

final class EndApertureCameraCheck {
    private static final float FOV = 70;
    private static final float FAR = 128;
    private static final double ERROR = 2e-5;

    private EndApertureCameraCheck() {}

    static void run() {
        verify("End platform entrance", new Vec3(100.5, 50.62, .5), new TextCameraAngles(90, -20),
                new EndViewTransform.Aperture(3, 3, 3, 3, 80.76));
        verify("Overworld return", new Vec3(7.5, 81.62, 7.5), new TextCameraAngles(17, 37),
                new EndViewTransform.Aperture(102, 1, 3, 2, 90.76));
        verify("steep landing", new Vec3(-99.5, 61.62, -74.5), new TextCameraAngles(-137, 90),
                new EndViewTransform.Aperture(-8, -33, 2, 4, 72.76));
        System.out.println("End preview camera preserves native centered aim, head-independent pixels and depth parallax.");
    }

    private static void verify(String route, Vec3 landingEye, TextCameraAngles facing,
                               EndViewTransform.Aperture aperture) {
        double reference = EndApertureCamera.referenceHeight(aperture, FOV);
        Vec3 centered = new Vec3(aperture.minX() + aperture.columns() * .5, aperture.planeY() + reference,
                aperture.minZ() + aperture.rows() * .5);
        var centeredFrame = EndApertureCamera.solve(aperture, landingEye, facing, centered, FOV, FAR).orElseThrow();
        require(centeredFrame.eye().distanceToSqr(landingEye) < 1e-10, route + ": centered eye is genuine");
        require(centeredFrame.facing().equals(facing), route + ": preserve captured facing basis");
        var nativeFixed = new EndViewTransform(landingEye, Vec3.ZERO, aperture).view(facing, FOV, FAR);
        require(nativeFixed.equals(centeredFrame.projectionRotation(), 2e-6f),
                route + ": centered projection is native fixed card");

        Vec3 look = Vec3.directionFromRotation(facing.pitch(), facing.yaw()).normalize();
        Vec3 right = look.cross(Vec3.directionFromRotation(facing.pitch() - 90, facing.yaw())).normalize();
        Vec3 up = right.cross(look).normalize();
        Vec3 plane = landingEye.add(look.scale(reference));
        Vec3 near = landingEye.add(look.scale(reference * .5));
        Vec3 far = landingEye.add(look.scale(reference * 2));
        var drifted = centered.add(.29, 0, -.17);
        var moved = EndApertureCamera.solve(aperture, landingEye, facing, drifted, FOV, FAR).orElseThrow();
        close(moved.eye().subtract(landingEye).dot(right), .29, route + ": east moves destination eye right");
        close(moved.eye().subtract(landingEye).dot(up), .17, route + ": north moves destination eye up");
        var nearProjected = project(moved, near);
        var farProjected = project(moved, far);
        require(nearProjected.x < -.05 && farProjected.x > .05
                && nearProjected.y < -.02 && farProjected.y > .02, route + ": near/far real parallax");
        require(project(moved, plane).lengthSqr() < 1e-10, route + ": portal plane center stays glued to UV");
        for (int sx : new int[]{-1, 1}) for (int sy : new int[]{-1, 1}) {
            var corner = plane.add(right.scale(sx * aperture.columns() * .5)).add(up.scale(sy * aperture.rows() * .5));
            var ndc = project(moved, corner);
            close(ndc.x, sx, route + ": exact U orientation, no mirroring");
            close(ndc.y, sy, route + ": exact V orientation, no rotation/inversion");
        }
        var tile = new BlockPos(aperture.minX(), net.minecraft.util.Mth.floor(aperture.planeY()), aperture.minZ());
        var sourceCorners = aperture.quad(tile, Vec3.ZERO);
        var texels = aperture.uv(tile);
        for (int i = 0; i < sourceCorners.size(); i++) {
            var vertex = sourceCorners.get(i);
            var destination = plane.add(right.scale(vertex.x() - centered.x))
                    .subtract(up.scale(vertex.z() - centered.z));
            var ndc = project(moved, destination);
            close(ndc.x * .5 + .5, texels.get(i).x(), route + ": native tile U remains glued");
            close(ndc.y * .5 + .5, texels.get(i).y(), route + ": native tile V remains glued");
        }
        var approached = EndApertureCamera.solve(aperture, landingEye, facing,
                centered.add(0, -.3, 0), FOV, FAR).orElseThrow();
        close(approached.eye().subtract(landingEye).dot(look), .3, route + ": toward source enters destination");
        require(project(approached, plane).lengthSqr() < 1e-10, route + ": plane remains anchored on approach");

        // Looking up/down moves the host aperture in the host framebuffer.
        // The destination input is physical eye only; no source rotation is
        // passed through, so this stationary landmark keeps its destination UV.
        var a = sourceProjection(55);
        var b = sourceProjection(70);
        var sourceRay = new Vector4f(0, (float) -reference, 0, 1);
        var aHost = new Vector4f(sourceRay).mul(a);
        var bHost = new Vector4f(sourceRay).mul(b);
        require(Math.abs(aHost.y / aHost.w - bHost.y / bHost.w) > .15,
                route + ": independent pitch moves aperture on the host");
        var sameEye = EndApertureCamera.solve(aperture, landingEye, facing, drifted, FOV, FAR).orElseThrow();
        require(sameEye.eye().equals(moved.eye()) && sameEye.projectionRotation().equals(moved.projectionRotation())
                && project(sameEye, near).equals(nearProjected), route + ": head-only move cannot pan destination");

        require(EndApertureCamera.solve(aperture, landingEye, facing,
                new Vec3(centered.x, aperture.planeY(), centered.z), FOV, FAR).isEmpty(),
                route + ": on or below plane is not a preview camera");
        require(EndApertureCamera.solve(aperture, landingEye, facing, centered, Float.NaN, FAR).isEmpty(),
                route + ": bad lens fails closed");
    }

    private static Matrix4f sourceProjection(float tilt) {
        var direction = Vec3.directionFromRotation(tilt, 0);
        var up = Vec3.directionFromRotation(tilt - 90, 0);
        return new Matrix4f().perspective((float) Math.toRadians(FOV), 16f / 9f, FAR, .05f, true)
                .lookAt(0, 0, 0, (float) direction.x, (float) direction.y, (float) direction.z,
                        (float) up.x, (float) up.y, (float) up.z);
    }

    private static Vec3 project(EndApertureCamera.Frame frame, Vec3 world) {
        var local = world.subtract(frame.eye());
        var clip = new Vector4f((float) local.x, (float) local.y, (float) local.z, 1)
                .mul(frame.projectionRotation());
        require(clip.isFinite() && clip.w > 0, "fixture point projects in front");
        return new Vec3(clip.x / clip.w, clip.y / clip.w, 0);
    }

    private static void close(double actual, double expected, String what) {
        require(Math.abs(actual - expected) < ERROR, what + ": expected " + expected + ", got " + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

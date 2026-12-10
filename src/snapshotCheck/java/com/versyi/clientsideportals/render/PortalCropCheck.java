package com.versyi.clientsideportals.render;

import org.joml.Matrix4d;
import org.joml.Vector4d;

import static com.versyi.clientsideportals.render.PortalCrop.*;

public final class PortalCropCheck {
    private static final Evidence PROVEN = new Evidence(true, true, true);

    private PortalCropCheck() {}

    public static void verify() {
        var frame = new Extent(854, 480);
        var bounds = new Bounds(119.2, 35.8, 384.1, 294.01);
        var nativeCap = new Extent(3, 3); // Must be ignored for the first two levels.
        for (int depth = 1; depth <= 2; depth++) {
            var crop = plan(frame, bounds, PROVEN, 2, depth, nativeCap);
            check(crop.status() == Status.CROPPED && crop.plan().source().equals(new Rect(117, 33, new Extent(270, 264))),
                    "Outward pixel rounding and guard");
            check(crop.plan().raster().equals(new Extent(270, 264)), "Native pixel density must remain one-to-one");
            verifyProjection(crop.plan());
            verifyInterpolation(crop.plan());
        }
        var deep = plan(frame, bounds, PROVEN, 2, 3, new Extent(160, 105)).plan();
        check(deep.raster().equals(new Extent(107, 105)), "Scale both crop axes using the lower density cap");
        verifyProjection(deep);
        verifyScreenSampling(frame, deep);
        verifyExactTexels();
        check(frame.bytes() == 3_279_360 && deep.raster().bytes() == 89_880, "RGBA8 + D32 bytes");

        var clipped = plan(frame, new Bounds(-73, 471.001, 18.1, 509), PROVEN, 2, 2, null).plan();
        check(clipped.source().equals(new Rect(0, 469, new Extent(21, 11))), "Clip bounds against top-left reference frame");
        check(plan(frame, new Bounds(-15, -8, -0.2, 47), PROVEN, 2, 1, null).status() == Status.CLOSED,
                "Proven offscreen remains closed, guard does not invent visibility");
        check(plan(frame, new Bounds(0, 0, 0, 30), PROVEN, 1, 2, null).status() == Status.CLOSED,
                "A zero-area closed aperture stays closed");
        check(plan(frame, new Bounds(-1, -1, 855, 481), PROVEN, 0, 2, null).status() == Status.FULL_VIEW,
                "No benefit keeps full-size path");
        for (var unsafe : new Evidence[]{new Evidence(false, true, true), new Evidence(true, false, true),
                new Evidence(true, true, false)}) {
            check(plan(frame, bounds, unsafe, 2, 1, null).status() == Status.FULL_VIEW, "Unknown sampling or geometry must fail open");
        }
        check(plan(frame, new Bounds(Double.NaN, 0, 14, 50), PROVEN, 2, 2, null).status() == Status.FULL_VIEW,
                "Bad transform cannot suppress the aperture");
        check(plan(frame, new Bounds(60, 0, 50, 80), PROVEN, 2, 2, null).status() == Status.FULL_VIEW,
                "Reversed bounds cannot suppress the aperture");
    }

    private static void verifyExactTexels() {
        var host = new Extent(854, 480);
        var deep = new Extent(782, 439);
        var parent = plan(host, new Bounds(530, 16, 670, 480), PROVEN, 2, 2, null).plan();
        var child = plan(deep, new Bounds(486, 75, 595, 392), PROVEN, 2, 2, null).plan();
        var remap = screenTexels(parent.raster(), parent, child.raster(), child);
        for (int i = 0; i < parent.raster().width(); i++) {
            int original = (int) Math.floor((i + parent.source().x() + .5) * deep.width() / host.width());
            check(remap.sourceX(i) + child.source().x() == original, "Exact source X lattice");
        }
        for (int i = 0; i < parent.raster().height(); i++) {
            int offset = host.height() - parent.source().y() - parent.source().extent().height();
            int original = (int) Math.floor((i + offset + .5) * deep.height() / host.height());
            int reference = deep.height() - child.source().y() - child.source().extent().height();
            check(remap.sourceY(i) + reference == original, "Exact source Y lattice");
        }
        var translated = new PortalRasterWindow(536, 24, 190, 400).inside(parent);
        check(translated.equals(new PortalRasterWindow(8, 24, 136, 400)), "Scissor transported without rerounding");
    }

    private static void verifyScreenSampling(Extent frame, Plan child) {
        var parent = plan(frame, new Bounds(155, 76, 722, 434), PROVEN, 2, 2, null).plan();
        var identity = screenSampling(frame, null, null).at(173.5, 286.5);
        near(identity.u(), 173.5 / frame.width());
        near(identity.v(), 286.5 / frame.height());
        for (var parentPlan : new Plan[]{null, parent}) {
            var raster = parentPlan == null ? frame : parentPlan.raster();
            var mapping = screenSampling(raster, parentPlan, child);
            for (var xy : new double[][]{{.5, .5}, {23.5, 54.5}, {97.5, 205.5}}) {
                double x = xy[0], y = xy[1];
                if (parentPlan != null) {
                    var r = parentPlan.source();
                    x = r.x() + x * r.extent().width() / raster.width();
                    y = frame.height() - r.y() - r.extent().height() + y * r.extent().height() / raster.height();
                }
                var expected = child.sampleStable(x / frame.width(), y / frame.height(), VOrigin.BOTTOM);
                near(expected.u(), mapping.at(xy[0], xy[1]).u());
                near(expected.v(), mapping.at(xy[0], xy[1]).v());
            }
        }
        var cloned = plan(parent.reference(), new Bounds(155, 76, 722, 434), PROVEN, 2, 2, null).plan();
        check(parent != cloned && parent.equals(cloned) && parent.hashCode() == cloned.hashCode(),
                "Identical rectangles must not trigger a redraw");
    }

    private static void verifyProjection(Plan crop) {
        // Off-axis, rotated perspective, so sign mistakes or post-multiply do not cancel.
        var projection = new Matrix4d().frustum(-.39, .70, -.40, .36, .65, 130)
                .rotateX(-.19).rotateY(.41).translate(.84, -.61, -.24);
        var original = new Matrix4d(projection);
        var cropped = crop.projection(projection);
        check(projection.equals(original), "Never mutate existing scene or parent matrices");
        for (var point : new Vector4d[]{new Vector4d(-3, 2, -7, 1), new Vector4d(.32, 1.74, -4.2, 1),
                new Vector4d(.2, -.3, -3.9, 1), new Vector4d(2.1, -5.2, -.03, 1)}) {
            var parent = new Vector4d(point).mul(projection);
            var local = new Vector4d(point).mul(cropped);
            near(parent.z, local.z);
            near(parent.w, local.w);
            double x = (parent.x / parent.w + 1) * crop.reference().width() * .5;
            double y = (1 - parent.y / parent.w) * crop.reference().height() * .5;
            var uv = crop.samplePixel(x, y, VOrigin.TOP);
            near(uv.u(), (local.x / local.w + 1) * .5);
            near(uv.v(), (1 - local.y / local.w) * .5);
            near(uv.u() * crop.raster().width(), (x - crop.source().x()) * crop.raster().width() / crop.source().extent().width());
        }
        if (crop.raster().equals(crop.source().extent())) {
            for (int x : new int[]{crop.source().x() + 2, crop.source().x() + crop.raster().width() - 3}) {
                var texel = crop.samplePixel(x + .5, crop.source().y() + 20.5, VOrigin.TOP);
                near(texel.u() * crop.raster().width(), x - crop.source().x() + .5);
                near(texel.v() * crop.raster().height(), 20.5);
            }
        }
    }

    // Stable End UV must stay perspective-correct under varying w, never be replaced by parent fragCoord.
    private static void verifyInterpolation(Plan crop) {
        final double[] bary = {.22, .39, .39}, w = {.71, 2.9, 1.3}, u = {.09, .30, .59}, v = {.20, .81, .30};
        for (var origin : VOrigin.values()) {
            double denom = 0, su = 0, sv = 0, lu = 0, lv = 0;
            for (int i = 0; i < 3; i++) {
                double weight = bary[i] / w[i];
                var uv = crop.sampleStable(u[i], v[i], origin);
                denom += weight;
                su += u[i] * weight;
                sv += v[i] * weight;
                lu += uv.u() * weight;
                lv += uv.v() * weight;
            }
            var expected = crop.sampleStable(su / denom, sv / denom, origin);
            near(expected.u(), lu / denom);
            near(expected.v(), lv / denom);
        }
    }

    private static void near(double a, double b) {
        check(Double.isFinite(a) && Double.isFinite(b) && Math.abs(a - b) < 1e-10, "Crop transform mismatch: " + a + " vs " + b);
    }

    private static void check(boolean pass, String label) { if (!pass) throw new AssertionError(label); }
}

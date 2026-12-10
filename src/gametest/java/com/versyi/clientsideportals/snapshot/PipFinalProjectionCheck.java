package com.versyi.clientsideportals.snapshot;

import java.util.Arrays;

/** Registered same-frame comparison. Only non-aperture pixels calibrate the output tint. */
final class PipFinalProjectionCheck {
    record Image(int width, int height, int[] rgb) {
        int at(int x, int y) { return rgb[y * width + x]; }
    }
    record Score(int marker, int edges, int matchedEdges, int outside, double markerError, double controlError,
                 boolean valid) {}

    private PipFinalProjectionCheck() {}

    static Score score(Image selected, Image nativeScene, Image displayed, int alpha, PipScreenMask aperture) {
        if (!sameSize(selected, displayed) || !sameSize(nativeScene, displayed))
            throw new AssertionError("Unregistered selected/native/final dimensions for timed fixture");
        var bounds = aperture.coverage();
        int w = displayed.width, h = displayed.height;
        int left = Math.max(2, (int) Math.floor(bounds.left()) - 12);
        int top = Math.max(2, (int) Math.floor(bounds.top()) - 12);
        int right = Math.min(w - 2, (int) Math.ceil(bounds.right()) + 12);
        int bottom = Math.min(h - 2, (int) Math.ceil(bounds.bottom()) + 12);

        // Shell geometry, not the marker, establishes the global output-layer fit.
        var calibration = new Fit[] {new Fit(), new Fit(), new Fit()};
        for (int y = h / 6; y < h * 4 / 5; y += 4) for (int x = w / 5; x < w * 4 / 5; x += 4) {
            if (x >= left && x < right && y >= top && y < bottom) continue;
            int scene = expected(selected, nativeScene, alpha, x, y);
            int output = displayed.at(x, y);
            for (int c = 0; c < 3; c++) calibration[c].learn(channel(scene, c), channel(output, c));
        }
        for (var fit : calibration) fit.finish();
        boolean registered = Arrays.stream(calibration).allMatch(Fit::valid);
        double controlError = 0;
        int controls = 0;
        for (int y = h / 6 + 2; y < h * 4 / 5; y += 4) for (int x = w / 5 + 2; x < w * 4 / 5; x += 4) {
            if (x >= left && x < right && y >= top && y < bottom) continue;
            int ref = expected(selected, nativeScene, alpha, x, y);
            int output = displayed.at(x, y);
            for (int c = 0; c < 3; c++) controlError += Math.abs(calibration[c].forward(channel(ref, c)) - channel(output, c));
            controls += 3;
        }
        controlError /= Math.max(1, controls);
        int marker = 0, edges = 0, matched = 0, outside = 0;
        double markerErr = 0;
        for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) {
            int ref = expected(selected, nativeScene, alpha, x, y);
            int observed = displayed.at(x, y);
            if (!aperture.containsPixel(x, y)) {
                // The controlled Nether route has no other green landmark in
                // the surrounding witness region, including the native frame.
                // No tolerance is added to the actual projected aperture.
                if (lime(ref) || registered && lime(correct(observed, calibration))) outside++;
                continue;
            }
            if (!lime(ref)) continue; // original strict untinted material gate
            marker++;
            for (int c = 0; c < 3; c++) markerErr += Math.abs(calibration[c].forward(channel(ref, c)) - channel(observed, c));
            for (int d = 0; d < 4; d++) {
                int nx = x + (d == 0 ? 2 : d == 1 ? -2 : 0);
                int ny = y + (d == 2 ? 2 : d == 3 ? -2 : 0);
                if (!aperture.containsPixel(nx, ny)) continue;
                int neighbor = expected(selected, nativeScene, alpha, nx, ny);
                if (lime(neighbor) || luma(ref) - luma(neighbor) < 30) continue;
                edges++;
                double expectedEdge = expectedLuma(ref, calibration) - expectedLuma(neighbor, calibration);
                double observedEdge = luma(observed) - luma(displayed.at(nx, ny));
                // A global tint cannot supply a positive, registered edge where
                // there was no physical lime block boundary in the first place.
                if (expectedEdge >= 15 && observedEdge >= Math.max(12, expectedEdge * .6)) matched++;
            }
        }
        markerErr /= Math.max(1, marker * 3);
        return new Score(marker, edges, matched, outside, markerErr, controlError, registered
                && controls >= 300 && marker >= 20 && edges >= 20 && matched * 100 >= edges * 95
                && markerErr <= 12 && controlError <= 9 && outside == 0);
    }

    private static boolean sameSize(Image a, Image b) { return a.width == b.width && a.height == b.height; }
    private static int channel(int p, int c) { return p >>> (2 - c) * 8 & 255; }
    private static int expected(Image overlay, Image nativeScene, int alpha, int x, int y) {
        if (alpha <= 0) return nativeScene.at(x, y);
        if (alpha >= 255) return overlay.at(x, y);
        int a = overlay.at(x, y), b = nativeScene.at(x, y), color = 0;
        for (int i = 0; i < 3; i++)
            color = color << 8 | (alpha * channel(a, i) + (255 - alpha) * channel(b, i) + 127) / 255;
        return color;
    }
    private static double luma(int color) {
        return .2126 * channel(color, 0) + .7152 * channel(color, 1) + .0722 * channel(color, 2);
    }
    private static double expectedLuma(int color, Fit[] c) {
        return .2126 * c[0].forward(channel(color, 0)) + .7152 * c[1].forward(channel(color, 1))
                + .0722 * c[2].forward(channel(color, 2));
    }
    private static boolean lime(int color) {
        int r = channel(color, 0), g = channel(color, 1), b = channel(color, 2);
        return g > 80 && g > r + 35 && r > b + 25;
    }
    private static int correct(int color, Fit[] c) {
        int result = 0;
        for (int i = 0; i < 3; i++) result = result << 8 | c[i].inverse(channel(color, i));
        return result;
    }

    private static final class Fit {
        private double sx, sy, sx2, sxy, n, scale, bias;
        void learn(int x, int y) { sx += x; sy += y; sx2 += x * x; sxy += x * y; n++; }
        void finish() {
            double spread = n * sx2 - sx * sx;
            if (spread > 1) { scale = (n * sxy - sx * sy) / spread; bias = (sy - scale * sx) / n; }
        }
        boolean valid() { return scale >= .5 && scale <= 1.1 && Math.abs(bias) <= 110; }
        double forward(int x) { return Math.clamp(scale * x + bias, 0, 255); }
        int inverse(int y) { return (int) Math.round(Math.clamp((y - bias) / scale, 0, 255)); }
    }
}

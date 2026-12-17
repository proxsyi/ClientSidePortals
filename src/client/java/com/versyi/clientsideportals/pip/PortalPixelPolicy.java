package com.versyi.clientsideportals.pip;

/** Size decisions for already-clipped physical screen coverage, independent of renderer or route. */
public final class PortalPixelPolicy {
    private PortalPixelPolicy() {}

    public record Framebuffer(int width, int height) {
        public Framebuffer {
            if (width < 1 || height < 1) throw new IllegalArgumentException("Empty framebuffer");
        }
    }

    /**
     * Values come from the visible mask intersected with its ancestors, on screen.
     * coveredPixels excludes holes/occluded pixels rather than using the bounding-box area.
     */
    public record Mask(double left, double top, double right, double bottom, double coveredPixels) {
        public Mask {
            if (!Double.isFinite(left) || !Double.isFinite(top) || !Double.isFinite(right)
                    || !Double.isFinite(bottom) || !Double.isFinite(coveredPixels)
                    || left < 0 || top < 0 || right < left || bottom < top || coveredPixels < 0
                    || coveredPixels > (right - left) * (bottom - top) + 1e-8)
                throw new IllegalArgumentException("Expected clipped physical pixel coverage");
        }

        public boolean onScreen() { return right > left && bottom > top && coveredPixels >= 1; }
    }

    public record Target(int width, int height) {
        public Target {
            if (width < 1 || height < 1) throw new IllegalArgumentException("Empty target");
        }
        public long pixels() { return (long) width * height; }

        /**
         * Bounded adaptive degrade: scale down (never up), preserving aspect ratio, to fit within
         * {@code maxPixels}. Used only when a node's reference-resolution target does not fit the
         * remaining render-pixel budget, so a late-ordered sibling gets a smaller real render
         * instead of being dropped outright. Never returns something below 1x1; callers must check
         * {@link #MIN_USABLE_PIXELS} themselves to decide whether a degrade is worth rendering at all.
         */
        public Target scaledToFit(long maxPixels) {
            if (maxPixels <= 0) return new Target(1, 1);
            if (pixels() <= maxPixels) return this;
            double scale = Math.sqrt((double) maxPixels / (double) pixels());
            int w = Math.max(1, (int) Math.floor(width * scale));
            int h = Math.max(1, (int) Math.floor(height * scale));
            return new Target(w, h);
        }

        /** Below this, a degraded render is not worth it -- prefer a bounded retain/defer instead. */
        public static final long MIN_USABLE_PIXELS = 16L * 16L;
    }

    /**
     * A non-null target never becomes terminal solely because of its graph depth. At extreme depths
     * the reference cap may reach a 1px render target, while a genuinely visible mask stays eligible.
     */
    public static Target target(Framebuffer frame, Mask mask, int depth) {
        if (depth < 1 || mask.right > frame.width || mask.bottom > frame.height)
            throw new IllegalArgumentException("Mask is not clipped to this framebuffer");
        if (!mask.onScreen()) return null;
        // Include touched pixel cells; a fractional offset can span one more real pixel.
        var width = Math.ceil(mask.right) - Math.floor(mask.left);
        var height = Math.ceil(mask.bottom) - Math.floor(mask.top);
        if (depth < 3) return new Target((int) width, (int) height);
        double scale = capScale(depth);
        double density = Math.min(1d, Math.min(frame.width * scale / width, frame.height * scale / height));
        return new Target(Math.max(1, (int) Math.floor(width * density + 1e-9)),
                Math.max(1, (int) Math.floor(height * density + 1e-9)));
    }

    private static double capScale(int depth) {
        if (depth == 3) return 1440d / 2160;
        if (depth == 4) return 1080d / 2160;
        int steps = depth - 5;
        // 720, 540, 360, 270, 180… vertical reference at 4K. No visible-depth cutoff.
        return Math.scalb(720d / 2160, -steps / 2) * ((steps & 1) == 0 ? 1 : .75d);
    }
}

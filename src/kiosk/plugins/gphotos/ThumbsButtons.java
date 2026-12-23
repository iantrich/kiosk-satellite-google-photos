// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

/** Where the thumbs down buttons sit: the lower left corner of each photo on screen. */
final class ThumbsButtons {
    private ThumbsButtons() {}

    /** A button's diameter. */
    static float size(int width, int height) { return 0.08f * Math.min(width, height); }

    /** The left and top of each button: one for a photo alone, and one per half for a pair, first photo first. */
    static float[][] corners(Native.Layer layer, int width, int height) {
        if (layer == null || !layer.reviewable) return new float[0][];
        float size = size(width, height), margin = 0.03f * Math.min(width, height);
        float[] corner = {margin, height - margin - size};
        if (layer.partner == null) return new float[][] {corner};
        float gap = Math.max(2f, Math.min(width, height) / 200f);
        if (layer.stacked) return new float[][] {{margin, (height - gap) / 2f - margin - size}, corner};
        return new float[][] {corner, {width - (width - gap) / 2f + margin, height - margin - size}};
    }

    /** The photo whose button is at x, y, or null. The target is half as wide again as the button, for fingers. */
    static Native.Picture hit(Native.Layer layer, float x, float y, int width, int height) {
        float[][] corners = corners(layer, width, height);
        float size = size(width, height), slack = size / 4;
        for (int i = 0; i < corners.length; i++) {
            if (x >= corners[i][0] - slack && x <= corners[i][0] + size + slack
                && y >= corners[i][1] - slack && y <= corners[i][1] + size + slack) {
                return i == 0 ? layer.picture : layer.partner;
            }
        }
        return null;
    }
}

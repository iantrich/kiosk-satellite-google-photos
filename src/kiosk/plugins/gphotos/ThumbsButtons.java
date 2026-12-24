// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

/** Where the buttons over the slideshow sit: thumbs down in the lower left corner of each photo, speaker beside it. */
final class ThumbsButtons {
    private ThumbsButtons() {}

    /** How long a button shows that the photo did not reach the list, before it can be tried again. */
    static final long FAILED_MS = 2500;
    /** How long it keeps its tick if the slideshow has nothing else to move to. */
    static final long ADDED_MS = 3000;
    /** Success stays up this long before the next photo. */
    static final long ADVANCE_MS = 900;

    /** The feedback to draw, or null once it has run its course and the button is itself again. */
    static Native.Feedback.State state(Native.Feedback feedback, long now) {
        if (feedback == null) return null;
        long age = now - feedback.at;
        if (feedback.state == Native.Feedback.State.FAILED && age >= FAILED_MS) return null;
        if (feedback.state == Native.Feedback.State.ADDED && age >= ADDED_MS) return null;
        return feedback.state;
    }

    /** The button's size over time: dipping as it is pressed, popping when the photo is added. */
    static float scale(Native.Feedback.State state, long age) {
        if (state == Native.Feedback.State.SENDING) return 1 - 0.15f * Math.min(1, age / 100f);
        if (state != Native.Feedback.State.ADDED) return 1;
        // Grows past its final size, then settles.
        if (age < 200) return 0.85f + 0.55f * age / 200f;
        if (age < 350) return 1.4f - 0.2f * (age - 200) / 150f;
        return 1.2f;
    }

    /** A sideways shake that dies away, as a share of the button's size, for a photo that was not added. */
    static float shake(Native.Feedback.State state, long age) {
        if (state != Native.Feedback.State.FAILED || age >= 500) return 0;
        return (float) (0.25 * (1 - age / 500.0) * Math.sin(age / 500.0 * 6 * Math.PI));
    }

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

    /**
     * The left and top of the speaker button, or null for anything but a video alone on screen. It sits to the right of
     * the thumbs down, far enough that their targets do not overlap, or in the corner without one.
     */
    static float[] speaker(Native.Layer layer, int width, int height) {
        if (layer == null || layer.partner != null || !layer.picture.photo.video) return null;
        float size = size(width, height), margin = 0.03f * Math.min(width, height);
        return new float[] {layer.reviewable ? margin + size * 1.5f : margin, height - margin - size};
    }

    static boolean hitSpeaker(Native.Layer layer, float x, float y, int width, int height) {
        float[] corner = speaker(layer, width, height);
        float size = size(width, height), slack = size / 4;
        return corner != null && x >= corner[0] - slack && x <= corner[0] + size + slack
            && y >= corner[1] - slack && y <= corner[1] + size + slack;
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

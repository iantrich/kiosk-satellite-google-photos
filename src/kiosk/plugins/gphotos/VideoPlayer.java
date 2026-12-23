// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Plays the current slide's video, muted and looping, on a texture behind the slideshow view. Until the first frame
 * is drawn, and if nothing plays, the video's still frame shows instead. Main thread only.
 */
final class VideoPlayer implements TextureView.SurfaceTextureListener {
    private final TextureView texture;
    private final View over;
    private final Native.Screen screen;
    private Native.Picture picture;
    private MediaPlayer player;
    private Surface surface;
    private int format;
    private boolean wanted;
    private boolean prepared;
    private boolean rendering;
    private boolean visible = true;
    private Native.Picture frameOf;
    private Bitmap frame;

    VideoPlayer(TextureView texture, View over, Native.Screen screen) {
        this.texture = texture;
        this.over = over;
        this.screen = screen;
        texture.setSurfaceTextureListener(this);
    }

    /** The slide now on screen, or null for a message. */
    void show(Native.Layer layer) {
        Native.Picture next = layer != null && layer.partner == null && layer.picture.photo.video ? layer.picture : null;
        if (next == picture) return;
        // The outgoing video fades out from where it stopped.
        frameOf = null;
        frame = null;
        if (rendering) {
            frame = texture.getBitmap();
            if (frame != null) frameOf = picture;
        }
        stop();
        picture = next;
        format = 0;
        wanted = false;
        // Loads while the still frame fades in, so playback can begin as soon as it has.
        open();
    }

    /** Called once the slide has faded in. Does nothing when it is already under way. */
    void start() {
        if (picture == null || wanted) return;
        wanted = true;
        if (player == null) open();
        else if (prepared && visible) player.start();
    }

    boolean playing(Native.Picture shown) { return rendering && shown == picture; }

    Bitmap lastFrame(Native.Picture shown) { return shown == frameOf ? frame : null; }

    /** Sizes the texture to where the photo is drawn, which may reach past the screen when cropped. */
    void place(RectF rect) {
        FrameLayout.LayoutParams now = (FrameLayout.LayoutParams) texture.getLayoutParams();
        int width = Math.round(rect.width()), height = Math.round(rect.height());
        if (now.width != width || now.height != height) {
            now.width = width;
            now.height = height;
            texture.post(texture::requestLayout);
        }
        texture.setTranslationX(rect.left);
        texture.setTranslationY(rect.top);
    }

    void visible(boolean now) {
        visible = now;
        if (player == null || !prepared || !wanted) return;
        if (now) player.start(); else player.pause();
    }

    void release() {
        stop();
        picture = null;
        frame = null;
        frameOf = null;
    }

    private void open() {
        if (picture == null || surface == null || player != null || format >= VideoCache.FORMATS.length) return;
        final MediaPlayer next = new MediaPlayer();
        player = next;
        final long opened = System.currentTimeMillis();
        final java.io.File file = screen.videos.file(picture.photo.url);
        try {
            if (file != null) next.setDataSource(file.getPath());
            else next.setDataSource(picture.photo.url + VideoCache.FORMATS[format]);
            next.setSurface(surface);
            next.setVolume(0, 0);
            next.setLooping(true);
            next.setOnPreparedListener(ready -> {
                if (ready != player) return;
                prepared = true;
                if (wanted && visible) ready.start();
            });
            next.setOnInfoListener((source, what, extra) -> {
                if (source == player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    rendering = true;
                    screen.note("Video playing " + (System.currentTimeMillis() - opened) / 1000 + " s after loading began, "
                        + (file != null ? "downloaded" : "streamed"));
                    screen.playing(picture);
                    over.invalidate();
                }
                return false;
            });
            next.setOnErrorListener((source, what, extra) -> {
                if (source == player) failed(what + "/" + extra);
                return true;
            });
            next.prepareAsync();
        } catch (java.io.IOException | RuntimeException failure) {
            failed(failure.toString());
        }
    }

    private void failed(String reason) {
        screen.note("Video " + VideoCache.FORMATS[format] + " did not play: " + reason);
        stop();
        if (++format < VideoCache.FORMATS.length) over.post(this::open);
    }

    private void stop() {
        rendering = false;
        prepared = false;
        MediaPlayer old = player;
        player = null;
        if (old != null) old.release();
        over.invalidate();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture available, int width, int height) {
        surface = new Surface(available);
        open();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture destroyed) {
        stop();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture changed, int width, int height) {}

    @Override public void onSurfaceTextureUpdated(SurfaceTexture updated) {}
}

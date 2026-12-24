// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Shader;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.OverlayFactory;

/**
 * Draws native screensaver scenes: each photo filled or fitted, over its blurred copy or a plain color, slowly
 * zooming and fading in over the one before. Timing comes from the scene, so a view created halfway through a
 * photo, such as when the screensaver starts, shows it exactly as far along as it is.
 */
final class SlideshowView extends View implements Native.Display {
    private final Paint photoPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint blurPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint();
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint captionPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint detailPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint timePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint datePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Rect bounds = new android.graphics.Rect();
    private final TextPaint markerPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint weatherPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrimPaint = new Paint();
    private final RectF rect = new RectF();
    private Hud hud = Hud.NONE;
    // When the clock next needs drawing, so a stream of animation frames does not queue a redraw each.
    private long tickAt;
    /** Redraws the elapsed time of a video with sound. */
    private final Runnable elapsedTick = this::invalidate;
    private float scrimRadius;
    private KsTheme theme;
    private Native.Scene scene;
    /** Plays videos on a texture behind this view, which leaves a hole over them while they play. */
    private VideoPlayer video;
    private boolean visible;
    private boolean failed;
    /** Told this view's size, so the plugin knows the real shape of the area it draws in. */
    private Native.Screen screen;

    SlideshowView(Context context, KsTheme theme) {
        super(context);
        this.theme = theme;
        // The blurred copy is darkened to half brightness, like the HTML renderer's brightness(.5).
        ColorMatrix darker = new ColorMatrix();
        darker.setScale(0.5f, 0.5f, 0.5f, 1f);
        blurPaint.setColorFilter(new ColorMatrixColorFilter(darker));
        captionPaint.setColor(Color.WHITE);
        titlePaint.setColor(0xFFEEEEEE);
        detailPaint.setColor(0xFFBBBBBB);
        timePaint.setColor(Color.WHITE);
        datePaint.setColor(Color.WHITE);
        markerPaint.setColor(Color.WHITE);
        weatherPaint.setColor(Color.WHITE);
        iconPaint.setColor(Color.WHITE);
        applyTheme();
    }

    void setTheme(KsTheme next) {
        theme = next;
        applyTheme();
        invalidate();
    }

    private void applyTheme() {
        captionPaint.setTypeface(theme.typeface(400));
        titlePaint.setTypeface(theme.typeface(400));
        detailPaint.setTypeface(theme.typeface(400));
        timePaint.setTypeface(theme.typeface(500));
        datePaint.setTypeface(theme.typeface(400));
        markerPaint.setTypeface(theme.typeface(500));
        weatherPaint.setTypeface(theme.typeface(500));
    }

    /** From the worker thread. */
    @Override
    public void hud(Hud next) {
        post(() -> {
            hud = next;
            tickAt = 0;
            invalidate();
        });
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        Native.Screen s = screen;
        if (s != null) s.resized(width, height);
    }

    @Override
    public void feedbackChanged() {
        postInvalidate();
    }

    /** From the worker thread. */
    @Override
    public void show(Native.Scene next) {
        post(() -> {
            scene = next;
            failed = false;
            if (video != null) video.show(next.isMessage() ? null : next.current);
            invalidate();
        });
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // Animation stops while the screen is off or the screensaver is covered, and resumes where it should be.
        visible = visibility == VISIBLE;
        if (video != null) video.visible(visible);
        if (visible) invalidate();
    }

    /**
     * Kiosk Satellite disables a plugin whose screensaver view throws, so a drawing failure shows black instead and is
     * logged once, keeping the slideshow and the plugin running.
     */
    @Override
    protected void onDraw(Canvas canvas) {
        try {
            draw(canvas, scene);
            drawHud(canvas, getWidth(), getHeight());
            drawThumbsButtons(canvas, getWidth(), getHeight());
            drawSpeakerButton(canvas, getWidth(), getHeight());
            drawElapsed(canvas, getWidth(), getHeight());
        } catch (RuntimeException failure) {
            canvas.drawColor(Color.BLACK);
            if (!failed) {
                failed = true;
                android.util.Log.w("SharedAlbumScreensaver", "Could not draw the slide", failure);
            }
        }
    }

    /**
     * From the main thread. Turns a playing video's sound on or off if x, y is on the speaker button, or else calls
     * thumbsDown with the photo whose thumbs down button is there, if any.
     */
    void tap(float x, float y, java.util.function.Consumer<Album.Photo> thumbsDown) {
        Native.Scene current = scene;
        if (current == null || current.isMessage()) return;
        Native.Layer layer = current.current;
        // Early in a crossfade the photo on its way out is still the one being looked at.
        if (current.previous != null && current.style.fadeSeconds > 0
            && System.currentTimeMillis() - current.fadeStart < current.style.fadeSeconds * 500) layer = current.previous;
        if (video != null && video.playing(current.current.picture)
            && ThumbsButtons.hitSpeaker(current.current, x, y, getWidth(), getHeight())) {
            video.toggleSound();
            return;
        }
        Native.Picture picture = ThumbsButtons.hit(layer, x, y, getWidth(), getHeight());
        if (picture != null) thumbsDown.accept(picture.photo);
    }

    /** A speaker in a dark circle while a video plays: crossed out while muted, with sound waves once it is on. */
    private void drawSpeakerButton(Canvas canvas, int width, int height) {
        Native.Scene current = scene;
        if (video == null || current == null || current.isMessage() || !video.playing(current.current.picture)) return;
        float[] corner = ThumbsButtons.speaker(current.current, width, height);
        if (corner == null) return;
        float size = ThumbsButtons.size(width, height);
        float x = corner[0] + size / 2, y = corner[1] + size / 2;
        markPaint.setStyle(Paint.Style.FILL);
        markPaint.setColor(Color.BLACK);
        markPaint.setAlpha(110);
        canvas.drawCircle(x, y, size / 2, markPaint);
        markPaint.setColor(Color.WHITE);
        markPaint.setAlpha(220);
        Path speaker = new Path();
        speaker.moveTo(x - size * 0.27f, y - size * 0.09f);
        speaker.lineTo(x - size * 0.16f, y - size * 0.09f);
        speaker.lineTo(x, y - size * 0.23f);
        speaker.lineTo(x, y + size * 0.23f);
        speaker.lineTo(x - size * 0.16f, y + size * 0.09f);
        speaker.lineTo(x - size * 0.27f, y + size * 0.09f);
        speaker.close();
        canvas.drawPath(speaker, markPaint);
        markPaint.setStyle(Paint.Style.STROKE);
        markPaint.setStrokeWidth(size * 0.06f);
        markPaint.setStrokeCap(Paint.Cap.ROUND);
        if (video.loud()) {
            for (float radius : new float[] {0.13f, 0.24f}) {
                rect.set(x + size * (0.03f - radius), y - size * radius, x + size * (0.03f + radius), y + size * radius);
                canvas.drawArc(rect, -45, 90, false, markPaint);
            }
        } else {
            canvas.drawLine(x + size * 0.09f, y - size * 0.09f, x + size * 0.27f, y + size * 0.09f, markPaint);
            canvas.drawLine(x + size * 0.09f, y + size * 0.09f, x + size * 0.27f, y - size * 0.09f, markPaint);
        }
        markPaint.setStrokeCap(Paint.Cap.BUTT);
    }

    /** While a video has sound: how far in it is, in the bottom right corner above the date it was taken. */
    private void drawElapsed(Canvas canvas, int width, int height) {
        removeCallbacks(elapsedTick);
        Native.Scene current = scene;
        if (video == null || !video.loud() || current == null || current.isMessage()) return;
        Native.Layer layer = current.current;
        if (!video.playing(layer.picture)) return;
        float unit = Math.min(width, height) / 100f;
        // The caption's line, or the one above it when the date or its icon is there.
        float above = layer.marked || !layer.caption.isEmpty() ? 3.8f * unit : 0;
        drawCaption(canvas, Hud.elapsed(video.position(), video.duration()), Mark.NONE, 255,
            width, height - above, width, height);
        if (visible) postDelayed(elapsedTick, 250);
    }

    /**
     * A thumbs down in a dark circle. It stays put while photos fade behind it. Pressed, it dips and spins until Home
     * Assistant answers, then pops into a green tick, or shakes with a red cross.
     */
    private void drawThumbsButtons(Canvas canvas, int width, int height) {
        Native.Scene current = scene;
        if (current == null || current.isMessage() || width == 0 || height == 0) return;
        float size = ThumbsButtons.size(width, height);
        float[][] corners = ThumbsButtons.corners(current.current, width, height);
        long now = System.currentTimeMillis();
        boolean animating = false;
        for (int i = 0; i < corners.length; i++) {
            Native.Picture picture = i == 0 ? current.current.picture : current.current.partner;
            Native.Feedback feedback = screen == null ? null : screen.feedback(picture.photo.id);
            Native.Feedback.State state = ThumbsButtons.state(feedback, now);
            long age = state == null ? 0 : now - feedback.at;
            float x = corners[i][0] + size / 2 + size * ThumbsButtons.shake(state, age), y = corners[i][1] + size / 2;
            canvas.save();
            float scale = ThumbsButtons.scale(state, age);
            canvas.scale(scale, scale, x, y);
            drawThumbsButton(canvas, state, age, x, y, size);
            canvas.restore();
            animating |= state != null;
        }
        if (animating && visible) postInvalidateOnAnimation();
    }

    private void drawThumbsButton(Canvas canvas, Native.Feedback.State state, long age, float x, float y, float size) {
        markPaint.setStyle(Paint.Style.FILL);
        if (state == Native.Feedback.State.ADDED) markPaint.setColor(0xFF2E7D32);
        else if (state == Native.Feedback.State.FAILED) markPaint.setColor(0xFFC62828);
        else {
            markPaint.setColor(Color.BLACK);
            markPaint.setAlpha(110);
        }
        canvas.drawCircle(x, y, size / 2, markPaint);
        markPaint.setColor(Color.WHITE);
        markPaint.setStrokeWidth(size * 0.09f);
        markPaint.setStrokeCap(Paint.Cap.ROUND);
        markPaint.setStyle(Paint.Style.STROKE);
        if (state == Native.Feedback.State.ADDED) {
            // The tick draws itself: the short stroke, then the long one.
            float drawn = (float) clamp((age - 100) / 300.0);
            Path tick = new Path();
            tick.moveTo(x - size * 0.22f, y);
            float first = Math.min(1, drawn * 3);
            tick.lineTo(x - size * (0.22f - 0.16f * first), y + size * 0.16f * first);
            float rest = Math.max(0, (drawn * 3 - 1) / 2);
            tick.lineTo(x - size * 0.06f + size * 0.3f * rest, y + size * (0.16f * first - 0.32f * rest));
            if (drawn > 0) canvas.drawPath(tick, markPaint);
        } else if (state == Native.Feedback.State.FAILED) {
            drawCross(canvas, x, y, size);
        } else {
            if (state == Native.Feedback.State.SENDING) {
                // An arc going round while Home Assistant answers.
                rect.set(x - size * 0.43f, y - size * 0.43f, x + size * 0.43f, y + size * 0.43f);
                canvas.drawArc(rect, age % 900 * 0.4f, 100, false, markPaint);
            }
            markPaint.setStyle(Paint.Style.FILL);
            markPaint.setAlpha(220);
            Path icon = theme.iconPath("mdi:thumb-down-outline");
            if (icon != null) {
                canvas.save();
                canvas.translate(x - size * 0.3f, y - size * 0.3f);
                canvas.scale(size * 0.6f / 24f, size * 0.6f / 24f);
                canvas.drawPath(icon, markPaint);
                canvas.restore();
            } else {
                markPaint.setStyle(Paint.Style.STROKE);
                drawCross(canvas, x, y, size);
            }
        }
        markPaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawCross(Canvas canvas, float x, float y, float size) {
        canvas.drawLine(x - size * 0.18f, y - size * 0.18f, x + size * 0.18f, y + size * 0.18f, markPaint);
        canvas.drawLine(x - size * 0.18f, y + size * 0.18f, x + size * 0.18f, y - size * 0.18f, markPaint);
    }

    private void draw(Canvas canvas, Native.Scene current) {
        int width = getWidth(), height = getHeight();
        if (current == null || width == 0 || height == 0) {
            canvas.drawColor(Color.BLACK);
            return;
        }
        if (current.isMessage()) {
            canvas.drawColor(Color.BLACK);
            drawMessage(canvas, current, width, height);
            return;
        }
        Slides.Style style = current.style;
        int background = parse(style.background);
        long now = System.currentTimeMillis();
        double fadeMs = style.crossfade ? style.fadeSeconds * 1000 : 0;
        double shown = current.previous == null || fadeMs <= 0 ? 1 : clamp((now - current.fadeStart) / fadeMs);
        boolean animating = false;
        // The video starts once its still frame has faded in.
        if (video != null && current.current.picture.photo.video && current.current.partner == null) {
            Native.Layer layer = current.current;
            if (layer.fit == Slides.Fit.FILL) cover(layer.picture.width, layer.picture.height, 0, 0, width, height, style.focusY);
            else contain(layer.picture.width, layer.picture.height, 0, 0, width, height);
            video.place(rect);
            if (shown >= 1) video.start();
            if (shown >= 1 && video.playing(layer.picture)) {
                drawAround(canvas, layer, style, background, now, width, height);
                return;
            }
        }
        canvas.drawColor(background);
        if (current.previous != null && shown < 1) {
            drawLayer(canvas, current.previous, style, background, 255, now, width, height);
            animating = true;
        }
        drawLayer(canvas, current.current, style, background, (int) Math.round(255 * shown), now, width, height);
        // Redraw each frame only while something moves: a fade, or a zoom that has not reached its end.
        if (style.zoom && now - current.current.start < zoomMillis(style)) animating = true;
        if (animating && visible) postInvalidateOnAnimation();
    }

    /** Draws everything but the video's place, so the texture behind this view shows through there. */
    @SuppressWarnings("deprecation")
    private void drawAround(Canvas canvas, Native.Layer layer, Slides.Style style, int background, long now,
                            int width, int height) {
        RectF hole = new RectF(rect);
        canvas.save();
        if (Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(hole);
        else canvas.clipRect(hole, Region.Op.DIFFERENCE);
        canvas.drawColor(background);
        drawLayer(canvas, layer, style, background, 255, now, width, height);
        canvas.restore();
        if (layer.marked || !layer.caption.isEmpty()) drawCaption(canvas, layer.caption, mark(layer, layer.picture), 255, width, height, width, height);
    }

    /** A photo zooms over its whole time on screen, including both fades, like the HTML renderer. */
    private static double zoomMillis(Slides.Style style) {
        return Math.max(1, (style.intervalSeconds + (style.crossfade ? style.fadeSeconds * 2 : 0)) * 1000);
    }

    private void drawLayer(Canvas canvas, Native.Layer layer, Slides.Style style, int background, int alpha,
                           long now, int width, int height) {
        if (layer.picture.bitmap == null || alpha <= 0) return;
        // Each slide brings its own background, so an incoming slide covers the previous one completely.
        fillPaint.setColor(background);
        fillPaint.setAlpha(alpha);
        canvas.drawRect(0, 0, width, height, fillPaint);
        if (layer.partner == null) {
            drawPicture(canvas, layer.picture, layer.fit, style, alpha, now, layer.start, 0, 0, width, height);
            if (layer.marked || !layer.caption.isEmpty()) drawCaption(canvas, layer.caption, mark(layer, layer.picture), alpha, width, height, width, height);
            return;
        }
        // Two photos, each filling its half, with a thin line between them: side by side, or stacked.
        float gap = Math.max(2f, Math.min(width, height) / 200f);
        fillPaint.setColor(parse(layer.divider));
        fillPaint.setAlpha(alpha);
        if (layer.stacked) {
            float half = (height - gap) / 2f;
            drawPicture(canvas, layer.picture, layer.fit, style, alpha, now, layer.start, 0, 0, width, half);
            drawPicture(canvas, layer.partner, layer.partnerFit, style, alpha, now, layer.start, 0, height - half, width, half);
            canvas.drawRect(0, half, width, height - half, fillPaint);
            if (layer.marked || !layer.caption.isEmpty()) drawCaption(canvas, layer.caption, mark(layer, layer.picture), alpha, width, half, width, height);
            if (layer.marked || !layer.partnerCaption.isEmpty()) drawCaption(canvas, layer.partnerCaption, mark(layer, layer.partner), alpha, width, height, width, height);
        } else {
            float half = (width - gap) / 2f;
            drawPicture(canvas, layer.picture, layer.fit, style, alpha, now, layer.start, 0, 0, half, height);
            drawPicture(canvas, layer.partner, layer.partnerFit, style, alpha, now, layer.start, width - half, 0, half, height);
            canvas.drawRect(half, 0, width - half, height, fillPaint);
            if (layer.marked || !layer.caption.isEmpty()) drawCaption(canvas, layer.caption, mark(layer, layer.picture), alpha, half, height, width, height);
            if (layer.marked || !layer.partnerCaption.isEmpty()) drawCaption(canvas, layer.partnerCaption, mark(layer, layer.partner), alpha, width, height, width, height);
        }
    }

    /** One picture within the area at left, top of size w x h, clipped to it, with its background and slow zoom. */
    private void drawPicture(Canvas canvas, Native.Picture picture, Slides.Fit fit, Slides.Style style, int alpha, long now,
                             long start, float left, float top, float w, float h) {
        if (picture.bitmap == null) return;
        canvas.save();
        canvas.clipRect(left, top, left + w, top + h);
        if (fit == Slides.Fit.BLUR && picture.blurred != null) {
            // The blurred copy covers the area, enlarged a fifth so its soft edges stay out of view.
            cover(picture.blurred.getWidth(), picture.blurred.getHeight(), left, top, w, h, 50);
            canvas.save();
            canvas.scale(1.2f, 1.2f, left + w / 2f, top + h / 2f);
            blurPaint.setAlpha(alpha);
            canvas.drawBitmap(picture.blurred, null, rect, blurPaint);
            canvas.restore();
        }
        if (fit == Slides.Fit.FILL) cover(picture.width, picture.height, left, top, w, h, style.focusY);
        else contain(picture.width, picture.height, left, top, w, h);
        // Videos do not zoom, so their still frame lines up with the playing video.
        if (style.zoom && !picture.photo.video) {
            float scale = (float) (1 + style.zoomAmount * clamp((now - start) / zoomMillis(style)));
            canvas.scale(scale, scale, left + w * picture.originX / 100f, top + h * picture.originY / 100f);
        }
        photoPaint.setAlpha(alpha);
        Bitmap still = picture.bitmap;
        if (video != null && picture.photo.video) {
            Bitmap last = video.lastFrame(picture);
            if (last != null) still = last;
        }
        canvas.drawBitmap(still, null, rect, photoPaint);
        canvas.restore();
    }

    /** The photo scaled to cover the area, cropped around focusY: 0 keeps the top, 50 the middle. */
    private void cover(int photoWidth, int photoHeight, float areaLeft, float areaTop, float width, float height, int focusY) {
        float scale = Math.max(width / photoWidth, height / photoHeight);
        float w = photoWidth * scale, h = photoHeight * scale;
        float left = areaLeft + (width - w) / 2, top = areaTop + (height - h) * focusY / 100f;
        rect.set(left, top, left + w, top + h);
    }

    /** The whole photo, centered in the area. */
    private void contain(int photoWidth, int photoHeight, float areaLeft, float areaTop, float width, float height) {
        float scale = Math.min(width / photoWidth, height / photoHeight);
        float w = photoWidth * scale, h = photoHeight * scale;
        float left = areaLeft + (width - w) / 2, top = areaTop + (height - h) / 2;
        rect.set(left, top, left + w, top + h);
    }

    /**
     * Bottom right of the area ending at right and bottom, like the HTML renderer: 2.6% of the screen's short side, 3%
     * in from the edges, with a soft shadow.
     */
    private void drawCaption(Canvas canvas, String caption, Mark mark, int alpha, float right, float bottom,
                             int width, int height) {
        float unit = Math.min(width, height) / 100f;
        captionPaint.setTextSize(2.6f * unit);
        captionPaint.setShadowLayer(1.5f * unit, 0, 0, Color.BLACK);
        captionPaint.setAlpha((int) (alpha * 0.85f));
        float textWidth = captionPaint.measureText(caption);
        float baseline = bottom - 3 * unit - captionPaint.descent();
        float left = right - 3 * unit - textWidth;
        canvas.drawText(caption, left, baseline, captionPaint);
        if (mark == Mark.NONE) return;
        float size = 2.4f * unit;
        float x = left - size - (caption.isEmpty() ? 0 : unit);
        // A dark copy underneath stands in for the text's shadow, which shapes only get from Android 9.
        drawMark(canvas, mark, x + 0.15f * unit, baseline - size + 0.15f * unit, size, Color.BLACK, alpha / 2);
        drawMark(canvas, mark, x, baseline - size, size, Color.WHITE, (int) (alpha * 0.85f));
    }

    private enum Mark { NONE, PHOTO, VIDEO }

    private static Mark mark(Native.Layer layer, Native.Picture picture) {
        if (!layer.marked) return Mark.NONE;
        return picture.photo.video ? Mark.VIDEO : Mark.PHOTO;
    }

    /** A framed landscape for a photo, or a movie camera for a video, in a square of the given size. */
    private void drawMark(Canvas canvas, Mark mark, float left, float top, float size, int color, int alpha) {
        markPaint.setColor(color);
        markPaint.setAlpha(alpha);
        Path path = new Path();
        if (mark == Mark.VIDEO) {
            markPaint.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(left, top + size * 0.2f, left + size * 0.66f, top + size * 0.8f,
                size * 0.08f, size * 0.08f, markPaint);
            path.moveTo(left + size * 0.66f, top + size * 0.5f);
            path.lineTo(left + size, top + size * 0.22f);
            path.lineTo(left + size, top + size * 0.78f);
            path.close();
            canvas.drawPath(path, markPaint);
            return;
        }
        markPaint.setStyle(Paint.Style.STROKE);
        markPaint.setStrokeWidth(size * 0.09f);
        canvas.drawRoundRect(left + size * 0.05f, top + size * 0.12f, left + size * 0.95f, top + size * 0.88f,
            size * 0.1f, size * 0.1f, markPaint);
        markPaint.setStyle(Paint.Style.FILL);
        path.moveTo(left + size * 0.18f, top + size * 0.74f);
        path.lineTo(left + size * 0.4f, top + size * 0.45f);
        path.lineTo(left + size * 0.55f, top + size * 0.62f);
        path.lineTo(left + size * 0.66f, top + size * 0.52f);
        path.lineTo(left + size * 0.82f, top + size * 0.74f);
        path.close();
        canvas.drawPath(path, markPaint);
    }

    /**
     * Lower left, like Google Home's clock: the date on top, the time large below it and the weather to the right of
     * the time, centered on its digits. A soft shadow and glow keep it readable on any photo. It does not fade with
     * the photos. The clock redraws itself each minute while on screen.
     */
    private void drawHud(Canvas canvas, int width, int height) {
        Hud current = hud;
        Native.Scene showing = scene;
        boolean photo = showing != null && !showing.isMessage();
        String place = photo ? showing.current.place : "";
        String before = photo && showing.previous != null ? showing.previous.place : place;
        double faded = photo && showing.previous != null && showing.style.fadeSeconds > 0
            ? clamp((System.currentTimeMillis() - showing.fadeStart) / (showing.style.fadeSeconds * 1000)) : 1;
        if (faded >= 1) before = place;
        if (current.isEmpty() && place.isEmpty() && before.isEmpty() || width == 0 || height == 0) return;
        float unit = Math.min(width, height) / 100f;
        float margin = 3 * unit;
        // The clock and weather make room for the buttons in the corner.
        float[] speaker = photo ? ThumbsButtons.speaker(showing.current, width, height) : null;
        float start = speaker != null ? speaker[0] + ThumbsButtons.size(width, height) + 2.5f * unit
            : photo && showing.current.reviewable ? margin + ThumbsButtons.size(width, height) + 2.5f * unit : margin;
        long now = System.currentTimeMillis();
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        java.util.Locale locale = java.util.Locale.getDefault();

        // A dark glow from the corner keeps white text readable over bright photos.
        float radius = 52 * unit;
        if (radius != scrimRadius) {
            scrimRadius = radius;
            scrimPaint.setShader(new RadialGradient(0, height, radius, 0x73000000, 0x00000000, Shader.TileMode.CLAMP));
        }
        canvas.drawRect(0, height - radius, radius, height, scrimPaint);

        float bottom = height - margin;
        if (current.clock == 0) {
            // Weather alone sits in the corner on its own, with the place above it.
            if (current.hasWeather()) drawWeather(canvas, current, start, bottom - 1 * unit, unit);
            drawPlace(canvas, before, place, faded, start, bottom - (current.hasWeather() ? 8.5f : 1) * unit, unit);
            return;
        }
        String[] time = Hud.time(now, current.clock, zone, locale);
        timePaint.setTextSize(12 * unit);
        markerPaint.setTextSize(3.8f * unit);
        datePaint.setTextSize(3.8f * unit);
        for (Paint paint : new Paint[] {timePaint, markerPaint, datePaint}) paint.setShadowLayer(1.5f * unit, 0, 0, Color.BLACK);
        // The digits' own height, so the date and the weather line up with them rather than with the font's spacing.
        timePaint.getTextBounds("0", 0, 1, bounds);
        float digits = bounds.height();
        float baseline = bottom - timePaint.descent();
        canvas.drawText(time[0], start, baseline, timePaint);
        float right = start + timePaint.measureText(time[0]);
        if (!time[1].isEmpty()) {
            canvas.drawText(time[1], right + 1 * unit, baseline, markerPaint);
            right += 1 * unit + markerPaint.measureText(time[1]);
        }
        canvas.drawText(Hud.date(now, zone, locale), start, baseline - digits - 1.8f * unit, datePaint);
        drawPlace(canvas, before, place, faded, start, baseline - digits - 6.8f * unit, unit);
        // Bottom aligned: the icon and the temperature stand on the same line as the digits.
        if (current.hasWeather()) drawWeather(canvas, current, right + 3 * unit, baseline, unit);
        if (tickAt <= now) {
            long delay = Hud.untilNextMinute(now, zone);
            tickAt = now + delay;
            if (visible) postInvalidateDelayed(delay + 100);
        }
    }

    /** Where the photo was taken. It fades with the photos when the place changes. */
    private void drawPlace(Canvas canvas, String before, String place, double faded, float left, float baseline, float unit) {
        datePaint.setTextSize(3.8f * unit);
        datePaint.setShadowLayer(1.5f * unit, 0, 0, Color.BLACK);
        if (!before.equals(place)) {
            datePaint.setAlpha((int) Math.round(255 * (1 - faded)));
            canvas.drawText(before, left, baseline, datePaint);
            datePaint.setAlpha((int) Math.round(255 * faded));
        }
        canvas.drawText(place, left, baseline, datePaint);
        datePaint.setAlpha(255);
    }

    /** The condition's icon, or its name if KS has no such icon, then the temperature, all standing on a baseline. */
    private void drawWeather(Canvas canvas, Hud current, float left, float baseline, float unit) {
        float size = 6 * unit;
        weatherPaint.setTextSize(5 * unit);
        weatherPaint.setShadowLayer(1.5f * unit, 0, 0, Color.BLACK);
        iconPaint.setShadowLayer(1.5f * unit, 0, 0, Color.BLACK);
        float x = left;
        Path icon = current.icon.isEmpty() ? null : theme.iconPath(current.icon);
        if (icon != null) {
            canvas.save();
            // The icon's drawing stops a little short of its 24 unit box, so the box sits slightly low.
            canvas.translate(x, baseline - size + size * 0.1f);
            canvas.scale(size / 24f, size / 24f);
            canvas.drawPath(icon, iconPaint);
            canvas.restore();
            x += size + 1.2f * unit;
        } else if (!current.condition.isEmpty()) {
            canvas.drawText(current.condition, x, baseline, weatherPaint);
            x += weatherPaint.measureText(current.condition) + 1.6f * unit;
        }
        if (!current.temperature.isEmpty()) canvas.drawText(current.temperature, x, baseline, weatherPaint);
    }

    private void drawMessage(Canvas canvas, Native.Scene message, int width, int height) {
        float unit = Math.min(width, height) / 100f;
        int textWidth = Math.max(1, (int) (width * 0.8f));
        titlePaint.setTextSize(4 * unit);
        detailPaint.setTextSize(2.6f * unit);
        StaticLayout title = layout(message.title, titlePaint, textWidth);
        StaticLayout detail = message.detail.isEmpty() ? null : layout(message.detail, detailPaint, textWidth);
        float total = title.getHeight() + (detail == null ? 0 : 2 * unit + detail.getHeight());
        canvas.save();
        canvas.translate((width - textWidth) / 2f, (height - total) / 2);
        title.draw(canvas);
        if (detail != null) {
            canvas.translate(0, title.getHeight() + 2 * unit);
            detail.draw(canvas);
        }
        canvas.restore();
    }

    private static StaticLayout layout(String text, TextPaint paint, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0, 1.3f).build();
    }

    private static int parse(String color) {
        try {
            return Color.parseColor(color);
        } catch (IllegalArgumentException bad) {
            return Color.BLACK;
        }
    }

    private static double clamp(double value) { return Math.max(0, Math.min(1, value)); }

    /** Builds a view each time the screensaver shows and connects it to the plugin's scenes. */
    static final class Factory implements OverlayFactory {
        private final Native.Screen screen;

        private final Runnable next, previous;
        private final java.util.function.Consumer<Album.Photo> thumbsDown;

        /**
         * The screensaver. next and previous run on swipes and thumbsDown on a tap of a thumbs down button, which only reach
         * a renderer published with touch.
         */
        Factory(Native.Screen screen, Runnable next, Runnable previous, java.util.function.Consumer<Album.Photo> thumbsDown) {
            this.screen = screen;
            this.next = next;
            this.previous = previous;
            this.thumbsDown = thumbsDown;
        }

        @Override public View create(Context context, KsTheme theme) {
            FrameLayout frame = new FrameLayout(context);
            SlideshowView view = add(frame, context, theme, screen);
            Swipes.attach(view, context, theme, next, previous, (x, y) -> view.tap(x, y, thumbsDown));
            return frame;
        }

        /** Adds a slideshow to the frame, over the texture its videos play on. */
        static SlideshowView add(FrameLayout frame, Context context, KsTheme theme, Native.Screen screen) {
            TextureView texture = new TextureView(context);
            frame.addView(texture, new FrameLayout.LayoutParams(1, 1));
            SlideshowView view = open(context, theme, screen);
            view.video = new VideoPlayer(texture, view, screen);
            frame.addView(view, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            return view;
        }

        /** A slideshow view showing whatever the plugin shows, kept up to date until {@link #close}. */
        static SlideshowView open(Context context, KsTheme theme, Native.Screen screen) {
            SlideshowView view = new SlideshowView(context, theme);
            view.screen = screen;
            screen.attach(view);
            return view;
        }

        static void close(Native.Screen screen, SlideshowView view) {
            screen.detach(view);
            if (view.video != null) view.video.release();
        }

        private static SlideshowView in(View view) {
            if (!(view instanceof FrameLayout)) return null;
            View child = ((FrameLayout) view).getChildAt(1);
            return child instanceof SlideshowView ? (SlideshowView) child : null;
        }

        @Override public void onThemeChanged(View view, KsTheme theme) {
            SlideshowView slideshow = in(view);
            if (slideshow != null) slideshow.setTheme(theme);
        }

        @Override public void onDestroy(View view) {
            SlideshowView slideshow = in(view);
            if (slideshow != null) close(screen, slideshow);
        }
    }
}

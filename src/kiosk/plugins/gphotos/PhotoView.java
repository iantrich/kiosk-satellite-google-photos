// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.List;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.PluginViewFactory;

/**
 * The photo viewer: a full-screen Kiosk Satellite view that shows the same slideshow as the screensaver. Swiping left
 * shows the next photo and swiping right the one before. The screensaver with buttons is this view too, with a previous
 * button at the left edge and a next button at the right edge, both halfway down the screen.
 */
final class PhotoView extends FrameLayout {
    /** What swipes, buttons and the view's showing and hiding ask of the plugin. All called on the main thread. */
    interface Controls {
        void next();

        void previous();

        /** The thumbs down button on a photo was tapped. */
        void thumbsDown(Album.Photo photo);

        /** The viewer opened or closed. The slideshow keeps running while any is open. */
        void viewing(boolean open);
    }

    private final SlideshowView slideshow;
    private boolean open;

    /** The strip at each side of the viewer, in dp, where a sideways swipe is left to Compass navigation. */
    private static final int COMPASS_EDGE = 88;

    /** @param host the viewer's host, or null for the screensaver, where no swipe has to be left for Compass */
    PhotoView(Context context, KsTheme theme, Native.Screen screen, Controls controls, KsViewContext host) {
        super(context);
        slideshow = SlideshowView.Factory.add(this, context, theme, screen);
        View swipes = swipeArea(context, theme, controls, slideshow);
        LayoutParams area = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        if (host != null) {
            area.leftMargin = area.rightMargin = theme.px(COMPASS_EDGE);
            host.claimTouch(swipes, true, false);
        }
        addView(swipes, area);
        // Taps in the strips left for Compass reach the slideshow, where the thumbs down button sits.
        tapToReview(slideshow, theme, controls);
        if (host == null) {
            addView(button(context, theme, "mdi:chevron-left", "\u2039", "Previous photo", controls::previous,
                    Gravity.START));
            addView(button(context, theme, "mdi:chevron-right", "\u203A", "Next photo", controls::next, Gravity.END));
        }
    }

    /**
     * Which way a drag from start to end goes: 1 for the next photo (leftward), -1 for the previous one (rightward),
     * or 0 when it is too short or more up and down than sideways.
     */
    static int swipe(float dx, float dy, float shortest) {
        if (Math.abs(dx) < shortest || Math.abs(dx) < Math.abs(dy) * 1.5f) return 0;
        return dx < 0 ? 1 : -1;
    }

    /** An invisible layer over the photo, under the buttons, that turns a sideways swipe into a photo change. */
    private static View swipeArea(Context context, KsTheme theme, Controls controls, SlideshowView slideshow) {
        float slop = theme.px(16);
        float shortest = theme.px(48);
        float[] start = new float[2];
        View area = new View(context);
        area.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                start[0] = event.getX();
                start[1] = event.getY();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                int way = swipe(event.getX() - start[0], event.getY() - start[1], shortest);
                if (way > 0) controls.next();
                else if (way < 0) controls.previous();
                else if (Math.abs(event.getX() - start[0]) < slop && Math.abs(event.getY() - start[1]) < slop) {
                    slideshow.tap(event.getX() + view.getLeft(), event.getY() + view.getTop(), controls::thumbsDown);
                }
            }
            return true;
        });
        return area;
    }

    private static void tapToReview(SlideshowView slideshow, KsTheme theme, Controls controls) {
        float slop = theme.px(16);
        float[] start = new float[2];
        slideshow.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                start[0] = event.getX();
                start[1] = event.getY();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                    && Math.abs(event.getX() - start[0]) < slop && Math.abs(event.getY() - start[1]) < slop) {
                slideshow.tap(event.getX(), event.getY(), controls::thumbsDown);
            }
            return true;
        });
    }

    /** A round, translucent button over the photo, centered vertically against one side. */
    private static View button(Context context, KsTheme theme, String icon, String fallback, String label,
                               Runnable action, int side) {
        int size = theme.px(56);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(0x80000000);
        Drawable glyph = theme.icon(icon, "onSurface");
        View view;
        if (glyph != null) {
            glyph.setTint(Color.WHITE);
            ImageView image = new ImageView(context);
            image.setImageDrawable(glyph);
            image.setScaleType(ImageView.ScaleType.CENTER);
            view = image;
        } else {
            // An older icon set without the chevrons.
            TextView text = new TextView(context);
            text.setText(fallback);
            text.setTextColor(Color.WHITE);
            text.setTextSize(32);
            text.setGravity(Gravity.CENTER);
            view = text;
        }
        view.setBackground(background);
        view.setContentDescription(label);
        view.setClickable(true);
        view.setOnClickListener(v -> action.run());
        LayoutParams params = new LayoutParams(size, size, side | Gravity.CENTER_VERTICAL);
        params.leftMargin = params.rightMargin = theme.px(16);
        view.setLayoutParams(params);
        return view;
    }

    /** Called when the view becomes visible or leaves, so the plugin knows whether a viewer is open. */
    void opened(boolean now, Controls controls) {
        if (now == open) return;
        open = now;
        controls.viewing(now);
    }

    SlideshowView slideshow() { return slideshow; }

    /**
     * The screensaver with buttons, for a Kiosk Satellite that passes it single taps. The screensaver's own
     * state keeps the slideshow running, so this does not count as an open viewer.
     */
    static final class Screensaver implements OverlayFactory {
        private final Native.Screen screen;
        private final Controls controls;

        Screensaver(Native.Screen screen, Controls controls) {
            this.screen = screen;
            this.controls = controls;
        }

        @Override public View create(Context context, KsTheme theme) {
            return new PhotoView(context, theme, screen, controls, null);
        }

        @Override public void onThemeChanged(View view, KsTheme theme) {
            if (view instanceof PhotoView) ((PhotoView) view).slideshow().setTheme(theme);
        }

        @Override public void onDestroy(View view) {
            if (view instanceof PhotoView) SlideshowView.Factory.close(screen, ((PhotoView) view).slideshow());
        }
    }

    static final class Factory implements PluginViewFactory {
        private final Native.Screen screen;
        private final Controls controls;

        Factory(Native.Screen screen, Controls controls) {
            this.screen = screen;
            this.controls = controls;
        }

        @Override public View create(Context context, KsTheme theme, KsViewContext viewContext) {
            return new PhotoView(context, theme, screen, controls, viewContext);
        }

        @Override public void onThemeChanged(View view, KsTheme theme) {
            if (view instanceof PhotoView) ((PhotoView) view).slideshow().setTheme(theme);
        }

        @Override public void onShow(View view, List<String> args) {
            if (view instanceof PhotoView) ((PhotoView) view).opened(true, controls);
        }

        @Override public void onHide(View view) {
            if (view instanceof PhotoView) ((PhotoView) view).opened(false, controls);
        }

        @Override public void onDestroy(View view) {
            if (!(view instanceof PhotoView)) return;
            PhotoView photos = (PhotoView) view;
            photos.opened(false, controls);
            SlideshowView.Factory.close(screen, photos.slideshow());
        }
    }
}

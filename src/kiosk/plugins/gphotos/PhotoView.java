// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.util.List;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;
import me.jxl.kiosk.plugins.PluginViewFactory;

/**
 * The photo viewer: a full-screen Kiosk Satellite view that shows the same slideshow as the screensaver. Swiping left
 * shows the next photo and swiping right the one before.
 */
final class PhotoView extends FrameLayout {
    /** What swipes and the view's showing and hiding ask of the plugin. All called on the main thread. */
    interface Controls {
        void next();

        void previous();

        /** The viewer opened or closed. The slideshow keeps running while any is open. */
        void viewing(boolean open);
    }

    private final SlideshowView slideshow;
    private boolean open;

    PhotoView(Context context, KsTheme theme, Native.Screen screen, Controls controls) {
        super(context);
        slideshow = Factory.open(context, theme, screen);
        addView(slideshow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        // A swipe left shows the next photo and a swipe right the one before.
        final int distance = theme.px(64);
        final GestureDetector swipes = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }

            @Override public boolean onFling(MotionEvent from, MotionEvent to, float velocityX, float velocityY) {
                if (from == null || to == null) return false;
                float dx = to.getX() - from.getX(), dy = to.getY() - from.getY();
                if (Math.abs(dx) < distance || Math.abs(dx) < Math.abs(dy) * 1.5f) return false;
                if (dx < 0) controls.next(); else controls.previous();
                return true;
            }
        });
        setOnTouchListener((view, event) -> swipes.onTouchEvent(event));
    }

    /** Called when the view becomes visible or leaves, so the plugin knows whether a viewer is open. */
    void opened(boolean now, Controls controls) {
        if (now == open) return;
        open = now;
        controls.viewing(now);
    }

    SlideshowView slideshow() { return slideshow; }

    static final class Factory implements PluginViewFactory {
        private final Native.Screen screen;
        private final Controls controls;

        Factory(Native.Screen screen, Controls controls) {
            this.screen = screen;
            this.controls = controls;
        }

        static SlideshowView open(Context context, KsTheme theme, Native.Screen screen) {
            return SlideshowView.Factory.open(context, theme, screen);
        }

        @Override public View create(Context context, KsTheme theme, KsViewContext viewContext) {
            PhotoView view = new PhotoView(context, theme, screen, controls);
            // Horizontal drags belong to the viewer, so they change photos instead of sliding Compass away.
            viewContext.claimTouch(view, true, false);
            return view;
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

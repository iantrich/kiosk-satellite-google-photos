// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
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

        /** The thumbs down button on a photo was tapped. */
        void thumbsDown(Album.Photo photo);

        /** The viewer opened or closed. The slideshow keeps running while any is open. */
        void viewing(boolean open);
    }

    private final SlideshowView slideshow;
    private boolean open;

    PhotoView(Context context, KsTheme theme, Native.Screen screen, Controls controls) {
        super(context);
        slideshow = SlideshowView.Factory.add(this, context, theme, screen);
        Swipes.attach(slideshow, context, theme, controls::next, controls::previous,
            (x, y) -> slideshow.tap(x, y, controls::thumbsDown));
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

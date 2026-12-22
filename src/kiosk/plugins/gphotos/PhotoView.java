// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.List;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.KsViewContext;
import me.jxl.kiosk.plugins.PluginViewFactory;

/**
 * The photo viewer: a full-screen Kiosk Satellite view that shows the same slideshow as the screensaver, with a
 * previous button at the left edge and a next button at the right edge, both halfway down the screen.
 */
final class PhotoView extends FrameLayout {
    /** What the buttons and the view's showing and hiding ask of the plugin. All called on the main thread. */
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
        addView(button(context, theme, "mdi:chevron-left", "\u2039", "Previous photo", controls::previous, Gravity.START));
        addView(button(context, theme, "mdi:chevron-right", "\u203A", "Next photo", controls::next, Gravity.END));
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
            return new PhotoView(context, theme, screen, controls);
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

// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import me.jxl.kiosk.plugins.KsTheme;

/** A swipe left on a view shows the next photo and a swipe right the one before. A tap is offered to the view. */
final class Swipes {
    private Swipes() {}

    interface Tap {
        void at(float x, float y);
    }

    static void attach(View view, Context context, KsTheme theme, Runnable next, Runnable previous, Tap tap) {
        final int distance = theme.px(64);
        final GestureDetector swipes = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }

            @Override public boolean onSingleTapUp(MotionEvent event) {
                tap.at(event.getX(), event.getY());
                return true;
            }

            @Override public boolean onFling(MotionEvent from, MotionEvent to, float velocityX, float velocityY) {
                if (from == null || to == null) return false;
                float dx = to.getX() - from.getX(), dy = to.getY() - from.getY();
                if (Math.abs(dx) < distance || Math.abs(dx) < Math.abs(dy) * 1.5f) return false;
                if (dx < 0) next.run(); else previous.run();
                return true;
            }
        });
        view.setOnTouchListener((touched, event) -> swipes.onTouchEvent(event));
    }
}

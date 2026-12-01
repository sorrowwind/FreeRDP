/**
 * FreeRDP: A Remote Desktop Protocol Implementation
 * Android Client
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package com.freerdp.freerdpcore.presentation;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** Local, non-interactive feedback. The gesture detector remains responsible for the click. */
final class LongPressRing extends Drawable {
    private static final long QUIET_TAP_MS = 100;
    private final View host;
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final float radius, padding;
    private final Runnable frame = this::onFrame;
    private long showAt, deadline;
    private boolean shown;

    LongPressRing(View host) {
        this.host = host;
        float density = host.getResources().getDisplayMetrics().density;
        radius = 19f * density;
        padding = 3f * density;
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(4.5f * density);
        outline.setStrokeCap(Paint.Cap.ROUND);
        accent.setStyle(Paint.Style.STROKE);
        accent.setStrokeWidth(2f * density);
        accent.setStrokeCap(Paint.Cap.ROUND);
    }

    void start(float x, float y, long downAt, long deadline) {
        long now = SystemClock.uptimeMillis();
        if (deadline <= now || deadline <= downAt || !host.isAttachedToWindow()) return;
        this.deadline = deadline;
        showAt = downAt + Math.min(QUIET_TAP_MS, (deadline - downAt) / 4);
        arc.set(x - radius, y - radius, x + radius, y + radius);
        setBounds((int)Math.floor(arc.left - padding), (int)Math.floor(arc.top - padding),
                  (int)Math.ceil(arc.right + padding), (int)Math.ceil(arc.bottom + padding));
        host.postDelayed(frame, Math.max(0, showAt - now));
    }

    boolean isPending() { return deadline != 0; }

    void clear() {
        if (!isPending() && !shown) return;
        deadline = 0;
        host.removeCallbacks(frame);
        if (shown) {
            shown = false;
            host.getOverlay().remove(this);
        }
    }

    private void onFrame() {
        long now = SystemClock.uptimeMillis();
        if (deadline == 0) return;
        if (now >= deadline) { clear(); return; }
        if (!shown) {
            shown = true;
            host.getOverlay().add(this);
        }
        invalidateSelf();
        // No animation work outside the pending hold. Invalidate the drawable, not the remote framebuffer.
        host.postOnAnimation(frame);
    }

    @Override public void draw(Canvas canvas) {
        if (!shown || deadline == 0) return;
        float fraction = Math.max(0f, Math.min(1f, (float)(SystemClock.uptimeMillis() - showAt)
                                     / Math.max(1L, deadline - showAt)));
        outline.setColor(0x90000000);
        accent.setColor(0x72FFFFFF);
        canvas.drawOval(arc, outline);
        canvas.drawOval(arc, accent);
        if (fraction == 0) return;
        outline.setColor(0xFA141923);
        accent.setColor(Color.WHITE);
        canvas.drawArc(arc, -90f, 360f * fraction, false, outline);
        canvas.drawArc(arc, -90f, 360f * fraction, false, accent);
    }

    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

/* This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * http://mozilla.org/MPL/2.0/. */
package com.freerdp.freerdpcore.utils;

/** Converts finger travel into bounded wheel notches, retaining sub-notch motion. */
public final class TouchScrollAccumulator {
    private float pending;
    public void reset() { pending = 0; }
    public int add(float delta, float step) {
        if (!Float.isFinite(delta) || !Float.isFinite(step) || step <= 0) return 0;
        pending += delta;
        // Bound work per MotionEvent even for malformed/very large coordinates.
        pending = Math.max(-32 * step, Math.min(32 * step, pending));
        int notches = (int)(pending / step);
        pending -= notches * step;
        return notches;
    }
}

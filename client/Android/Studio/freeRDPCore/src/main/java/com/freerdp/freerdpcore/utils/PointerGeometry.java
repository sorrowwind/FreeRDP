/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. */
package com.freerdp.freerdpcore.utils;

/** Maps the reachable puck travel to the entire cursor viewport, independently of its buttons. */
public final class PointerGeometry {
    private PointerGeometry() {}
    public static float inset(float extent, float puckSize, float margin) {
        return Math.min(Math.max(0, extent) * 0.25f, puckSize * 0.5f + margin);
    }
    public static float origin(float requested, float extent, float puckCenter, float inset) {
        return Math.max(inset - puckCenter, Math.min(extent - inset - puckCenter, requested));
    }
    public static float hotspot(float origin, float extent, float puckCenter, float inset) {
        if (extent <= 1) return 0;
        float lo = inset - puckCenter, hi = extent - inset - puckCenter;
        if (hi <= lo) return (extent - 1) * 0.5f;
        float middle = (lo + hi) * 0.5f;
        // Retain the familiar top-left cursor offset around the centre. Gain changes
        // continuously in position, reaching the last pixel before the finger reaches an edge.
        float anchor = Math.max(0, Math.min(extent - 1, middle));
        float bounded = Math.max(lo, Math.min(hi, origin));
        return bounded <= middle
            ? (bounded - lo) / (middle - lo) * anchor
            : anchor + (bounded - middle) / (hi - middle) * (extent - 1 - anchor);
    }
}

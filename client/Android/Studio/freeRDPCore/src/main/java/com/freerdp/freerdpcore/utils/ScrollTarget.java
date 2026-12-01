/* SPDX-License-Identifier: MPL-2.0 */
package com.freerdp.freerdpcore.utils;

/** View-local coordinates already include the parent scroll offset; do not add it again. */
public final class ScrollTarget {
    private ScrollTarget() {}
    public static int[] map(float x, float y, float scale, int width, int height) {
        if (!Float.isFinite(scale) || scale <= 0 || !Float.isFinite(x) || !Float.isFinite(y))
            return null;
        if (width <= 0 || height <= 0) return null;
        return new int[]{Math.max(0, Math.min((int)(x / scale), width - 1)),
                         Math.max(0, Math.min((int)(y / scale), height - 1))};
    }
}

/* SPDX-License-Identifier: MPL-2.0 */
package com.freerdp.freerdpcore.presentation;

/** Pure geometry used for rotation and keyboard viewport fitting. */
final class ViewportScale {
    private ViewportScale() {}
    static float effective(int dw, int dh, int vw, int vh, float preferred, boolean keyboard) {
        float fitted = fit(dw, dh, vw, vh);
        return keyboard ? Math.min(preferred, fitted) : preferred * fitted;
    }
    static float fit(int desktopWidth, int desktopHeight, int viewportWidth, int viewportHeight) {
        if (desktopWidth <= 0 || desktopHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0)
            return 1.0f;
        return Math.min(1.0f, Math.min((float)viewportWidth / desktopWidth,
                                    (float)viewportHeight / desktopHeight));
    }
}

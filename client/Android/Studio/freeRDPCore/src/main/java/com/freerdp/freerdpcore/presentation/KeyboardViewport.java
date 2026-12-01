package com.freerdp.freerdpcore.presentation;

/** Geometry policy: IME visibility is not the same as bottom-edge occlusion. */
final class KeyboardViewport {
    private KeyboardViewport() {}

    static int dockedBottom(int imeBottom, int navigationBottom) {
        // A floating IME can report no inset, or just the navigation strip.
        return imeBottom > Math.max(0, navigationBottom) ? imeBottom : 0;
    }

    static boolean reserveKeyPanel(boolean visible, boolean expanded, int dockedBottom) {
        return visible && (expanded || dockedBottom > 0);
    }
}

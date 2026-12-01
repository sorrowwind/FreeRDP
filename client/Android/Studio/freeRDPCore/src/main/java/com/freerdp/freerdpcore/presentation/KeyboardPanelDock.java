package com.freerdp.freerdpcore.presentation;

import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

/** Keeps the keyboard panel and the remote screen in separate regions when space is reserved. */
final class KeyboardPanelDock {
    enum Edge {
        BOTTOM, TOP, LEFT, RIGHT;
        static Edge parse(String value) {
            if ("top".equals(value)) return TOP;
            if ("left".equals(value)) return LEFT;
            if ("right".equals(value)) return RIGHT;
            return BOTTOM;
        }
        boolean side() { return this == LEFT || this == RIGHT; }
    }
    private KeyboardPanelDock() {}

    static int railWidth(int available, float density) {
        int standard = Math.round(152 * density);
        // Preserve usable desktop space in a narrow split-screen window.
        return available > 0 ? Math.min(standard, Math.max(1, available / 2)) : standard;
    }

    static boolean reserves(Edge edge, boolean visible, boolean expanded, int imeBottom) {
        return reserves(edge, visible, expanded, imeBottom, false);
    }

    static boolean reserves(Edge edge, boolean visible, boolean expanded, int imeBottom,
                            boolean overlay) {
        if (overlay) return false;
        return visible && (edge != Edge.BOTTOM || KeyboardViewport.reserveKeyPanel(true, expanded, imeBottom));
    }

    private static final int[] PANEL_EDGES = {
        RelativeLayout.ALIGN_PARENT_BOTTOM, RelativeLayout.ALIGN_PARENT_TOP,
        RelativeLayout.ALIGN_PARENT_LEFT, RelativeLayout.ALIGN_PARENT_RIGHT
    };
    private static final int[] REMOTE_EDGES = {
        RelativeLayout.ABOVE, RelativeLayout.BELOW, RelativeLayout.RIGHT_OF, RelativeLayout.LEFT_OF
    };

    static void positionPanel(View panel, Edge edge, int sideWidth, int left, int top,
                              int right, int bottom) {
        positionPanel(panel, edge, sideWidth, left, top, right, bottom, false);
    }

    static void positionPanel(View panel, Edge edge, int sideWidth, int left, int top,
                              int right, int bottom, boolean overlay) {
        RelativeLayout.LayoutParams p = (RelativeLayout.LayoutParams)panel.getLayoutParams();
        int width = edge.side() ? sideWidth : ViewGroup.LayoutParams.MATCH_PARENT;
        int height = edge.side() && !overlay ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT;
        int leftMargin = edge == Edge.LEFT ? left : 0;
        int rightMargin = edge == Edge.RIGHT ? right : 0;
        int topMargin = edge == Edge.BOTTOM ? 0 : top;
        int bottomMargin = edge.side() ? bottom : 0;
        boolean changed = p.width != width || p.height != height || p.leftMargin != leftMargin ||
            p.rightMargin != rightMargin || p.topMargin != topMargin || p.bottomMargin != bottomMargin;
        p.width = width;
        p.height = height;
        p.setMargins(leftMargin, topMargin, rightMargin, bottomMargin);
        for (int index = 0; index < PANEL_EDGES.length; index++) {
            int rule = PANEL_EDGES[index];
            boolean should = index == edge.ordinal();
            if ((p.getRule(rule) != 0) != should) {
                if (should) p.addRule(rule); else p.removeRule(rule);
                changed = true;
            }
        }
        if (changed) panel.setLayoutParams(p);
    }

    static void positionDesktop(View desktop, int panelId, Edge edge, boolean reserve) {
        RelativeLayout.LayoutParams p = (RelativeLayout.LayoutParams)desktop.getLayoutParams();
        boolean changed = false;
        for (int index = 0; index < REMOTE_EDGES.length; index++) {
            int rule = REMOTE_EDGES[index];
            int desired = reserve && index == edge.ordinal() ? panelId : 0;
            if (p.getRule(rule) != desired) {
                if (desired != 0) p.addRule(rule, desired); else p.removeRule(rule);
                changed = true;
            }
        }
        if (changed) desktop.setLayoutParams(p);
    }
}

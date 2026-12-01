/* This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * http://mozilla.org/MPL/2.0/. */
package com.freerdp.freerdpcore.utils;

import java.util.ArrayDeque;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Numeric resize telemetry only. No logcat, disk, clipboard or network output. */
public final class ResizeDiagnostics {
    private static final int LIMIT = 200;
    private static final ResizeDiagnostics INSTANCE = new ResizeDiagnostics();
    private static final String[] EVENTS = {"", "resize", "timer_scheduled", "timer_fired",
        "skipped", "send_succeeded", "send_failed", "stopped", "new_connection"};
    private final ArrayDeque<String> entries = new ArrayDeque<>();
    private final Map<Long, Connection> connections = new LinkedHashMap<>();
    private static final String[] COUNTERS = {"copy", "copy_ok", "copy_failed", "copy_current",
        "copy_stale", "copy_unknown", "bottom128_copy", "bottom128_ok", "invalid_rect",
        "draw", "draw_current", "draw_stale", "draw_unknown"};
    private static final class Connection {
        final long label;
        long generation;
        WeakReference<Object> bitmap = new WeakReference<>(null);
        int width, height;
        long[] counts = new long[COUNTERS.length];
        long[] afterSend;
        Connection(long label) { this.label = label; }
    }
    private long nextGeneration;
    private final long origin = System.nanoTime();
    private long nextConnection;
    private long dropped;

    public static void record(long instance, int event, int width, int height, int flags) {
        try { INSTANCE.add(instance, event, width, height, flags); }
        catch (RuntimeException ignored) { /* Diagnostics must not disrupt an RDP callback. */ }
    }

    public static void surface(long instance, Object bitmap, int width, int height) {
        try { INSTANCE.setSurface(instance, bitmap, width, height); }
        catch (RuntimeException ignored) { }
    }

    public static void copy(long instance, Object bitmap, boolean ok, int x, int y, int w, int h) {
        try { INSTANCE.countCopy(instance, bitmap, ok, x, y, w, h); }
        catch (RuntimeException ignored) { }
    }

    public static void draw(long instance, Object bitmap) {
        try { INSTANCE.countDraw(instance, bitmap); }
        catch (RuntimeException ignored) { }
    }

    private Connection connection(long instance) {
        Connection c = connections.get(instance);
        if (c == null) {
            if (connections.size() >= LIMIT) {
                Long oldest = connections.keySet().iterator().next();
                appendSummary(connections.remove(oldest), "evicted");
            }
            c = new Connection(++nextConnection);
            connections.put(instance, c);
        }
        return c;
    }

    private long elapsed() { return Math.max(0, (System.nanoTime() - origin) / 1_000_000L); }
    private void entry(String value) {
        if (entries.size() == LIMIT) { entries.removeFirst(); dropped++; }
        entries.addLast(value);
    }
    private void appendSummary(Connection c, String reason) {
        entry("+" + elapsed() + "ms " + summary(c, reason));
    }
    private static String summary(Connection c, String reason) {
        StringBuilder b = new StringBuilder("C").append(c.label).append(" G");
        if (c.generation == 0) b.append("unknown"); else b.append(c.generation);
        b.append(' ').append(reason).append(' ').append(c.width).append('x').append(c.height);
        for (int i = 0; i < COUNTERS.length; i++) b.append(' ').append(COUNTERS[i]).append('=').append(c.counts[i]);
        b.append(" after_send=");
        if (c.afterSend == null) b.append("n/a");
        else {
            for (int i = 0; i < COUNTERS.length; i++) {
                if (i > 0) b.append(',');
                b.append(COUNTERS[i]).append(':').append(c.counts[i] - c.afterSend[i]);
            }
        }
        return b.toString();
    }
    private synchronized void setSurface(long instance, Object bitmap, int width, int height) {
        Connection c = connection(instance);
        int w = width > 0 && width <= 65535 ? width : 0;
        int h = height > 0 && height <= 65535 ? height : 0;
        if (c.generation != 0 && bitmap != null && c.bitmap.get() == bitmap && c.width == w && c.height == h) return;
        if (bitmap == null && c.generation == 0 && c.width == w && c.height == h) return;
        appendSummary(c, "surface_replaced");
        c.generation = bitmap == null ? 0 : ++nextGeneration;
        c.bitmap = new WeakReference<>(bitmap);
        c.width = w; c.height = h;
        c.counts = new long[COUNTERS.length];
        c.afterSend = null;
    }
    // Called in the copy/draw paths: only bounded lookup and counters, no strings or per-frame events.
    private synchronized void countCopy(long instance, Object bitmap, boolean ok, int x, int y, int w, int h) {
        Connection c = connection(instance);
        c.counts[0]++; c.counts[ok ? 1 : 2]++;
        Object current = c.bitmap.get();
        boolean known = c.generation != 0 && current != null && bitmap != null;
        boolean same = known && current == bitmap;
        c.counts[!known ? 5 : same ? 3 : 4]++;
        boolean invalid = w <= 0 || h <= 0 || x < 0 || y < 0
            || (same && ((long)x + w > c.width || (long)y + h > c.height));
        if (invalid) c.counts[8]++;
        // Intersection is computed in long arithmetic, never inspecting pixels or storing coordinates.
        int bandTop = c.height - Math.min(c.height, 128);
        boolean bottom = same && w > 0 && h > 0 && c.width > 0 && c.height > 0
            && x < c.width && (long)x + w > 0 && y < c.height && (long)y + h > bandTop;
        if (bottom) { c.counts[6]++; if (ok) c.counts[7]++; }
    }
    private synchronized void countDraw(long instance, Object bitmap) {
        Connection c = connection(instance);
        c.counts[9]++;
        Object current = c.bitmap.get();
        boolean known = c.generation != 0 && current != null && bitmap != null;
        c.counts[!known ? 12 : current == bitmap ? 10 : 11]++;
    }

    public static String snapshot() { return INSTANCE.report(); }

    private synchronized void add(long instance, int event, int width, int height, int flags) {
        if (event < 1 || event >= EVENTS.length) return;
        Connection connection = connection(instance);
        if (event == 8) {
            appendSummary(connection, "new_connection_reset");
            connection = new Connection(++nextConnection);
            connections.put(instance, connection);
        }
        if (event == 5) {
            appendSummary(connection, "send_boundary");
            connection.afterSend = connection.counts.clone();
        }
        long elapsed = elapsed();
        // Validate dimensions and expose only the five documented state bits.
        String w = width > 0 && width <= 65535 ? Integer.toString(width) : "invalid";
        String h = height > 0 && height <= 65535 ? Integer.toString(height) : "invalid";
        String state = (event == 1 || event == 7 || event == 8) ? "state=n/a"
            : String.format(Locale.ROOT,
                "active=%d disconnecting=%d remote_app=%d refresh_rect=%d callback=%d",
                flags & 1, (flags >>> 1) & 1, (flags >>> 2) & 1,
                (flags >>> 3) & 1, (flags >>> 4) & 1);
        entry(String.format(Locale.ROOT, "+%dms C%d %s %sx%s %s",
            elapsed, connection.label, EVENTS[event], w, h, state));
    }

    private synchronized String report() {
        StringBuilder report = new StringBuilder("AH resize diagnostics v2\n");
        report.append("In-memory only; anonymous connections; monotonic time since collector start.\n");
        report.append("state=n/a: state not sampled for resize, stopped or new_connection.\n");
        report.append("invalid: dimension <=0 or >65535. Refresh delay: 6000ms.\n");
        report.append("send_succeeded: protocol submission only, not proof of Windows redraw.\n");
        report.append("G=surface generation; 0 dimensions=unknown/invalid; bottom128=last min(height,128) framebuffer rows.\n");
        report.append("copy_ok=JNI status, not pixel correctness; draw=Canvas draw call, not presentation.\n");
        report.append("Stale copy/draw can occur during handoff, not proof of a defect; bottom128 is intersection, not coverage or taskbar detection.\n");
        report.append("after_send=counters since latest protocol submission in this generation; n/a=no boundary.\n");
        report.append("Entries: ").append(entries.size()).append("/200; older entries dropped: ")
            .append(dropped).append('\n');
        if (entries.isEmpty()) report.append("No resize events captured in this app process.\n");
        for (String entry : entries) report.append(entry).append('\n');
        report.append("Current aggregate snapshots:\n");
        for (Connection c : connections.values()) report.append(summary(c, "current")).append('\n');
        return report.toString();
    }
}

/* Local bookmark connection facts.
 * This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * https://mozilla.org/MPL/2.0/
 */
package com.freerdp.freerdpcore.utils;

import android.content.Context;
import com.freerdp.freerdpcore.domain.BookmarkBase;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Local session facts only; never probes a host or persists online/offline guesses. */
public final class BookmarkConnectionHistory {
    public enum State { NONE, CONNECTING, CONNECTED }
    private static final String PREFS = "ah_bookmark_connections";
    private static final Map<Long, Entry> sessions = new HashMap<>();
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final class Entry {
        final long bookmarkId;
        final String endpoint;
        boolean connected;
        Entry(long id, String endpoint) { bookmarkId = id; this.endpoint = endpoint; }
    }
    private BookmarkConnectionHistory() {}
    public static void begin(long instance, BookmarkBase bookmark) {
        begin(instance, bookmark.getId(), targetKey(bookmark));
    }
    public static void begin(long instance, long bookmarkId) { begin(instance, bookmarkId, ""); }
    private static synchronized void begin(long instance, long bookmarkId, String endpoint) {
        if (bookmarkId <= 0 || sessions.containsKey(instance)) return;
        sessions.put(instance, new Entry(bookmarkId, endpoint));
        changed();
    }
    public static synchronized void success(Context context, long instance, long timestamp) {
        Entry entry = sessions.get(instance);
        if (entry == null || entry.connected) return;
        entry.connected = true;
        if (timestamp > 0) {
            long previous = entry.endpoint.equals(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(entry.bookmarkId + ".endpoint", "")) ? lastSuccess(context, entry.bookmarkId) : 0;
            context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(Long.toString(entry.bookmarkId), Math.max(previous, timestamp))
                .putString(entry.bookmarkId + ".endpoint", entry.endpoint).apply();
        }
        changed();
    }
    public static synchronized void end(long instance) {
        if (sessions.remove(instance) != null) changed();
    }
    public static State state(BookmarkBase bookmark) { return state(bookmark.getId(), targetKey(bookmark)); }
    public static State state(long bookmarkId) { return state(bookmarkId, ""); }
    private static synchronized State state(long bookmarkId, String endpoint) {
        State result = State.NONE;
        for (Entry entry : sessions.values()) {
            if (entry.bookmarkId != bookmarkId || !entry.endpoint.equals(endpoint)) continue;
            if (entry.connected) return State.CONNECTED;
            result = State.CONNECTING;
        }
        return result;
    }
    public static long lastSuccess(Context context, BookmarkBase bookmark) {
        String saved = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(bookmark.getId() + ".endpoint", "");
        return targetKey(bookmark).equals(saved) ? lastSuccess(context, bookmark.getId()) : 0;
    }
    // Hash only routing identity, never credentials. Renaming keeps history; changing target does not.
    public static String targetKey(BookmarkBase bookmark) {
        String route = bookmark.getHostname() + "\n" + bookmark.getPort() + "\n"
            + bookmark.getEnableGatewaySettings() + "\n"
            + (bookmark.getEnableGatewaySettings() ? bookmark.getGatewaySettings().getHostname()
                + "\n" + bookmark.getGatewaySettings().getPort() : "") + "\n"
            + bookmark.getAdvancedSettings().getVmConnectMode() + "\n"
            + (bookmark.getAdvancedSettings().getVmConnectMode()
                ? bookmark.getAdvancedSettings().getVmConnectGuid() : "");
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(route.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
    public static long lastSuccess(Context context, long bookmarkId) {
        if (bookmarkId <= 0) return 0;
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(Long.toString(bookmarkId), 0);
    }
    public static synchronized void forget(Context context, long bookmarkId) {
        sessions.values().removeIf(entry -> entry.bookmarkId == bookmarkId);
        context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(Long.toString(bookmarkId)).remove(bookmarkId + ".endpoint").apply();
        changed();
    }
    public static void addListener(Runnable listener) { listeners.addIfAbsent(listener); }
    public static void removeListener(Runnable listener) { listeners.remove(listener); }
    private static void changed() {
        main.post(() -> { for (Runnable listener : listeners) listener.run(); });
    }
}

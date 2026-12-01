/* This Source Code Form is subject to the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * http://mozilla.org/MPL/2.0/. */
package com.freerdp.freerdpcore.presentation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.SystemClock;
import android.net.Uri;
import android.util.Log;
import androidx.core.content.ContextCompat;
import com.freerdp.freerdpcore.R;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Raises process priority during live RDP sessions; not a guarantee against OS termination. */
public class SessionKeepAliveService extends Service {
    private static final String CHANNEL = "ah_rdp_session";
    private static final int NOTIFICATION_ID = 24017;
    // All access is on the main thread (activity lifecycle / service callbacks).
    private static final String DISCONNECT = "com.freerdp.ah.DISCONNECT";
    private static final Map<Long, Connection> sessions = new LinkedHashMap<>();
    private static long nextToken;
    private static SessionKeepAliveService running;
    private static final class Connection {
        final long started = SystemClock.elapsedRealtime();
        final long token = ++nextToken;
        final BooleanSupplier disconnect;
        String computerName;
        boolean ending;
        Connection(BooleanSupplier disconnect) { this.disconnect = disconnect; }
    }


    public static void register(Context context, long instance, String computerName, BooleanSupplier disconnect) {
        if (instance == 0) return;
        Connection connection = sessions.remove(instance);
        if (connection == null) connection = new Connection(disconnect);
        connection.computerName = computerName;
        sessions.put(instance, connection);

        try {
            ContextCompat.startForegroundService(context, new Intent(context, SessionKeepAliveService.class));
        } catch (RuntimeException error) {
            // Android may reject a foreground-service start if connect finished in background.
            // The foreground activity retries onResume; never terminate the RDP session here.
            Log.w("AH.Session", "Foreground service unavailable: " + error.getClass().getSimpleName());
        }
    }

    public static void unregister(Context context, long instance) {
        sessions.remove(instance);
        if (sessions.isEmpty()) context.stopService(new Intent(context, SessionKeepAliveService.class));
        else if (running != null) running.showNotification();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        running = this;
        // Publish first, including when a stale notification action starts an empty service.
        showNotification();
        if (intent != null && DISCONNECT.equals(intent.getAction())) {
            long instance = intent.getLongExtra("instance", 0);
            Connection connection = sessions.get(instance);
            if (connection != null && connection.token == intent.getLongExtra("token", -1)
                && !connection.ending) {
                connection.ending = true;
                showNotification();
                if (!connection.disconnect.getAsBoolean()) {
                    connection.ending = false;
                    showNotification();
                }
            }
        }
        if (sessions.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        return START_NOT_STICKY;
    }

    private void showNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL,
            getString(R.string.ah_session_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        manager.createNotificationChannel(channel);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_touch_pointer)
            .setContentTitle(getString(R.string.ah_session_title))
            .setContentText(getString(R.string.ah_session_body))
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        if (launch != null) builder.setContentIntent(PendingIntent.getActivity(this, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Map.Entry<Long, Connection> selected = null;
        for (Map.Entry<Long, Connection> entry : sessions.entrySet()) selected = entry;
        if (selected != null) {
            Connection connection = selected.getValue();
            String name = cleanName(connection.computerName, false);
            if (name.isEmpty()) name = getString(R.string.ah_session_computer_unknown);
            builder.setContentText(connection.ending
                ? getString(R.string.ah_session_ending) + " \u00b7 " + name : name);
            builder.setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - connection.started))
                .setShowWhen(true).setUsesChronometer(!connection.ending);
            if (!connection.ending) {
                Intent end = new Intent(this, SessionKeepAliveService.class)
                    .setAction(DISCONNECT)
                    .setData(Uri.parse("ah-session://disconnect/" + connection.token))
                    .putExtra("instance", selected.getKey()).putExtra("token", connection.token);
                PendingIntent action = PendingIntent.getService(this, 1, end,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                builder.addAction(new Notification.Action.Builder(null,
                    getString(R.string.ah_session_disconnect), action).build());
            }
        }
        // Fulfil startForegroundService's contract even after a rapid disconnect.
        startForeground(NOTIFICATION_ID, builder.build());
    }

    /** Only dedicated display/host fields may reach the notification, never a raw connection URI. */
    static String computerName(String label, String hostname, Uri uri) {
        String name = cleanName(label, false);
        if (!name.isEmpty()) return name;
        name = cleanName(hostname, true);
        if (!name.isEmpty()) return name;
        if (uri != null) {
            // getHost omits user info, port, query (including passwords), path and fragment.
            name = cleanName(uri.getHost(), true);
            if (!name.isEmpty()) return name;
        }
        return "";
    }

    private static String cleanName(String value, boolean host) {
        if (value == null) return "";
        String name = value.trim();
        if (name.isEmpty() || name.length() > 253) return "";
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_') continue;
            if (host && (c == ':' || c == '[' || c == ']')) continue;
            if (!host && (c == ' ' || c == '(' || c == ')' || c == ':' || c == '[' || c == ']')) continue;
            // Reject control/bidi characters, URI syntax, credential assignments and multiline text.
            return "";
        }
        return name;
    }

    @Override public void onDestroy() {
        if (running == this) running = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}

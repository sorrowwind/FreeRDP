package com.freerdp.freerdpcore.presentation;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Foreground-only advice based on VPN links available to this app, not VPN identity or a probe. */
final class TailnetReminder {
    enum Status { NOT_NEEDED, COMPATIBLE, NOT_VISIBLE, UNCONFIRMED }

    static final class Dismissal {
        private boolean dismissed;
        void dismiss() { dismissed = true; }
        Status visibleStatus(Status status) {
            if (status == Status.NOT_NEEDED || status == Status.COMPATIBLE) dismissed = false;
            return dismissed ? Status.NOT_NEEDED : status;
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ConnectivityManager connectivity;
    private final Consumer<Status> listener;
    private final Map<Network, LinkProperties> links = new HashMap<>();
    private final Map<Network, Boolean> blocked = new HashMap<>();
    private final Runnable refresh = this::evaluate;
    private ConnectivityManager.NetworkCallback callback;
    private List<Inet4Address> targets;
    private boolean foreground, unavailable;

    TailnetReminder(Context context, Consumer<Status> listener) {
        this(context.getSystemService(ConnectivityManager.class), listener);
    }

    TailnetReminder(ConnectivityManager connectivity, Consumer<Status> listener) {
        this.connectivity = connectivity;
        this.listener = listener;
    }

    void setTargets(List<Inet4Address> targets) {
        this.targets = targets;
        if (foreground && targets != null && targets.isEmpty()) {
            handler.removeCallbacks(refresh);
            evaluate();
        } else {
            schedule();
        }
    }

    void start() {
        if (foreground) return;
        foreground = true;
        unavailable = connectivity == null;
        if (!unavailable) {
            callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    if (callback != this) return;
                    links.put(network, null);
                    schedule();
                }
                @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                    if (callback != this) return;
                    links.put(network, properties);
                    schedule();
                }
                @Override public void onBlockedStatusChanged(Network network, boolean isBlocked) {
                    if (callback != this) return;
                    blocked.put(network, isBlocked);
                    schedule();
                }
                @Override public void onLost(Network network) {
                    if (callback != this) return;
                    links.remove(network);
                    blocked.remove(network);
                    schedule();
                }
            };
            try {
                NetworkRequest vpn = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
                connectivity.registerNetworkCallback(vpn, callback, handler);
            } catch (RuntimeException ignored) {
                callback = null;
                unavailable = true;
            }
        }
        schedule();
    }

    void stop() {
        foreground = false;
        handler.removeCallbacks(refresh);
        ConnectivityManager.NetworkCallback registered = callback;
        callback = null;
        if (registered != null) {
            try { connectivity.unregisterNetworkCallback(registered); }
            catch (IllegalArgumentException ignored) { /* Already unregistered. */ }
        }
        links.clear();
        blocked.clear();
    }

    private void schedule() {
        if (!foreground) return;
        handler.removeCallbacks(refresh);
        // Availability, routes and blocked status arrive in separate callbacks.
        handler.postDelayed(refresh, 300);
    }

    private void evaluate() {
        if (!foreground || targets == null) return;
        if (targets.isEmpty()) {
            listener.accept(Status.NOT_NEEDED);
            return;
        }
        if (unavailable) {
            listener.accept(Status.UNCONFIRMED);
            return;
        }
        for (Map.Entry<Network, LinkProperties> entry : links.entrySet()) {
            if (!Boolean.TRUE.equals(blocked.get(entry.getKey()))
                && hasCompatibleRoutes(entry.getValue(), targets)) {
                listener.accept(Status.COMPATIBLE);
                return;
            }
        }
        listener.accept(links.isEmpty() ? Status.NOT_VISIBLE : Status.UNCONFIRMED);
    }

    static Inet4Address parseTarget(String host) {
        String input = host.trim();
        // Literal dotted decimal only. No DNS lookup, URI or fuzzy 100.* match.
        String[] octets = input.split("\\.", -1);
        if (octets.length != 4) return null;
        byte[] bytes = new byte[4];
        for (int i = 0; i < octets.length; i++) {
            String octet = octets[i];
            if (octet.isEmpty() || octet.length() > 3
                || (octet.length() > 1 && octet.charAt(0) == '0')) return null;
            int number = 0;
            for (int j = 0; j < octet.length(); j++) {
                char digit = octet.charAt(j);
                if (digit < '0' || digit > '9') return null;
                number = 10 * number + digit - '0';
            }
            if (number > 255) return null;
            bytes[i] = (byte)number;
        }
        try {
            InetAddress address = InetAddress.getByAddress(bytes);
            return cgnat(address) ? (Inet4Address) address : null;
        } catch (UnknownHostException impossible) {
            return null;
        }
    }

    private static boolean cgnat(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == 4 && (bytes[0] & 255) == 100 && (bytes[1] & 192) == 64;
    }

    private static boolean tailnetV6(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 255) == 0xfd && bytes[1] == 0x7a
            && bytes[2] == 0x11 && bytes[3] == 0x5c && (bytes[4] & 255) == 0xa1 && (bytes[5] & 255) == 0xe0;
    }

    static boolean hasCompatibleRoutes(LinkProperties properties, List<Inet4Address> targets) {
        if (properties == null) return false;
        boolean tailnetAddress = false;
        for (LinkAddress link : properties.getLinkAddresses()) {
            InetAddress address = link.getAddress();
            tailnetAddress |= cgnat(address) || tailnetV6(address);
        }
        if (!tailnetAddress) return false;
        for (Inet4Address target : targets) {
            RouteInfo best = null;
            for (RouteInfo route : properties.getRoutes()) {
                if (route.matches(target) && (best == null ||
                    route.getDestination().getPrefixLength() > best.getDestination().getPrefixLength())) best = route;
            }
            // Do not infer tailnet routing from a generic full tunnel (0.0.0.0/0).
            if (best == null || best.getDestination().getPrefixLength() < 10
                || !cgnat(best.getDestination().getAddress())
                || (Build.VERSION.SDK_INT >= 33 && best.getType() != RouteInfo.RTN_UNICAST)) return false;
        }
        return true;
    }
}

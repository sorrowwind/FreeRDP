package com.freerdp.freerdpcore.utils;

/** Windows virtual media keys. Existing JNI maps these to extended RDP scancodes. */
public final class RemoteMediaKeys {
    private RemoteMediaKeys() { }
    public interface Sender { boolean send(int virtualKey, boolean down); }
    public static boolean send(int key, Sender sender) {
        if (sender == null || key < 0xB0 || key > 0xB3) return false;
        int extendedKey = key | 0x100; // WinPR KBDEXT: media keys live in the E0 map.
        boolean pressed = sender.send(extendedKey, true);
        // Always attempt release, including a reported enqueue failure.
        boolean released = sender.send(extendedKey, false);
        return pressed && released;
    }
}

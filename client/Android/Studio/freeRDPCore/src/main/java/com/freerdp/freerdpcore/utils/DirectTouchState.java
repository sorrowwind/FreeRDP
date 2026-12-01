package com.freerdp.freerdpcore.utils;

/** One RDPEI gesture owns its contacts until UP/CANCEL; never converts to mouse. */
public final class DirectTouchState {
    public static final int DOWN = 0, MOVE = 1, UP = 2;
    public interface Sink {
        boolean send(int id, int action, int x, int y);
        void cancel();
    }
    private final Sink sink;
    private final boolean[] contacts = new boolean[32];
    private boolean accepting;
    public DirectTouchState(Sink sink) { this.sink = sink; }
    public void start() { cancel(); accepting = true; }
    public boolean send(int id, int action, int x, int y) {
        if (!accepting) return false;
        if (id < 0 || id >= contacts.length || action < DOWN || action > UP ||
            (action == DOWN ? contacts[id] : !contacts[id])) {
            cancel(); return false;
        }
        if (!sink.send(id, action, x, y)) {
            // A failed send may have been accepted by a lower layer. Cancel even
            // when it was the first DOWN, and do not retry as mouse input.
            sink.cancel(); clear(); return false;
        }
        contacts[id] = action != UP;
        return true;
    }
    public void cancel() {
        for (boolean contact : contacts) if (contact) { sink.cancel(); break; }
        clear();
    }
    private void clear() {
        java.util.Arrays.fill(contacts, false);
        accepting = false;
    }
}

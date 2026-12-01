package com.freerdp.freerdpcore.utils;

/** Bounded raw-pixel dirty coverage. No Android dependencies; producer and UI consumer safe. */
public final class DirtyRegionBatch {
    private int left, top, right, bottom, count;
    private long firstNanos, copyNanos;
    public synchronized boolean add(int l, int t, int r, int b, long copyDuration) {
        if (r <= l || b <= t) return false;
        boolean first = count == 0;
        if (first) { left=l; top=t; right=r; bottom=b; firstNanos=System.nanoTime(); }
        else { left=Math.min(left,l); top=Math.min(top,t); right=Math.max(right,r); bottom=Math.max(bottom,b); }
        if (count < Integer.MAX_VALUE) count++;
        copyNanos += Math.max(0, copyDuration);
        return first;
    }
    public synchronized long[] drain() {
        if (count == 0) return null;
        long[] result = {left,top,right,bottom,count,Math.max(0,System.nanoTime()-firstNanos),copyNanos};
        count=0; copyNanos=0;
        return result;
    }
}

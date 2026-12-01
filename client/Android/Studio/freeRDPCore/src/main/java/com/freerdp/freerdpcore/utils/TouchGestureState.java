/* SPDX-License-Identifier: MPL-2.0 */
package com.freerdp.freerdpcore.utils;
/** Once a second finger joins, remote input stays blocked until the next DOWN.
 * A third finger cancels local gestures too, avoiding centroid/pointer jumps. */
public final class TouchGestureState {
    private boolean awaitingDown = true, multiTouch, extraPointers;
    public void down() { awaitingDown = false; multiTouch = extraPointers = false; }
    public void additionalPointer(int count) { multiTouch = true; if (count > 2) extraPointers = true; }
    public void cancel() { awaitingDown = true; multiTouch = extraPointers = false; }
    public boolean canTouch() { return !awaitingDown && !multiTouch; }
    public boolean canMulti() { return !awaitingDown && !extraPointers; }
}

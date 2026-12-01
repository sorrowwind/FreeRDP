/*
   This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
   If a copy of the MPL was not distributed with this file, You can obtain one at
   http://mozilla.org/MPL/2.0/.
*/
package com.freerdp.freerdpcore.presentation;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import androidx.appcompat.widget.AppCompatImageButton;

// The invisible corners of a button are not part of its circular hit area.
public class MouseWheelCommandButton extends AppCompatImageButton {
    public MouseWheelCommandButton(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    boolean contains(float x, float y) {
        float radius = Math.min(getWidth(), getHeight()) * .5f;
        return Math.hypot(x - getWidth() * .5f, y - getHeight() * .5f) <= radius;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN &&
            !contains(event.getX(), event.getY())) return false;
        return super.dispatchTouchEvent(event);
    }
}

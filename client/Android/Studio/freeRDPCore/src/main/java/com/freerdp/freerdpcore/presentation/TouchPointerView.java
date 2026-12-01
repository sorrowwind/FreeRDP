/*
   Android Touch Pointer view

   Copyright 2013 Thincast Technologies GmbH, Author: Martin Fleisz
   Copyright 2026 Ibrahim Sevinc <ibrahim.sevinc.mail@gmail.com>

   This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
   If a copy of the MPL was not distributed with this file, You can obtain one at
   http://mozilla.org/MPL/2.0/.
*/

package com.freerdp.freerdpcore.presentation;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.TextView;
import android.graphics.drawable.BitmapDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;

import com.freerdp.freerdpcore.R;
import com.freerdp.freerdpcore.utils.Mouse;

// Full-screen overlay with an anchored mouse handle and on-demand command wheel.
public class TouchPointerView extends FrameLayout
{
	private static final int SCROLL_TICK_MS = 16;
	private static final float SCROLL_DEADZONE_DP = 8f;  // no scroll within this of the press point
	private static final float SCROLL_NPS_PER_DP = 0.6f; // notches/sec added per dp past deadzone
	private static final float SCROLL_MAX_NPS = 25f;     // max scroll speed (notches/sec)
	private static final int LONG_PRESS_MS = 500;

	private FrameLayout frame;
    private View shield, hotspotMarker;
    // Ring starts at twelve o'clock; grid and focus start with the left click.
    private static final int[] RING_ORDER = {3, 1, 2, 6, 4, 5, 0};
    private static final int[] READING_ORDER = {0, 3, 1, 2, 6, 5, 4};
    private final View[] actions = new View[7];
    private final TextView[] labels = new TextView[7];
    private ValueAnimator entrance;
    private float entranceProgress = 1;
    private boolean wheelOpen;
    private boolean centeredDismiss;
	private ImageView cursor;
    private android.widget.ImageButton puck;
    private boolean cursorGrabActive;
    private float hotspotX, hotspotY, cursorHotX, cursorHotY;

	private TouchPointerListener listener = null;

	private float density;
	private int touchSlop;
	private boolean placed = false;
    private long lastTapUp;
    private float lastTapX, lastTapY;
    private boolean puckCancelled;

	// puck drag state
	private float downRawX, downRawY, startTransX, startTransY;
	private boolean dragging = false;
	private boolean holdDragging = false;

	private int cursorTint, handleTint;

	private final Handler uiHandler = new Handler(Looper.getMainLooper());
	private final Runnable longPress = () ->
	{
		if (!dragging && !holdDragging)
		{
			holdDragging = true;
			sendLeft(true);
            updateHeldStyle();
		}
	};

	private final RateScroller vScroller = new RateScroller(false);
	private final RateScroller hScroller = new RateScroller(true);

	// A scroll button held down: the displacement from the press point sets the scroll rate.
	private final class RateScroller implements Runnable
	{
		private final boolean horizontal;
		private View button;
		private float anchor, current, accum;
		private boolean active;

		RateScroller(boolean horizontal)
		{
			this.horizontal = horizontal;
		}

		void attach(View v)
		{
			button = v;
			v.setOnTouchListener((view, e) -> onTouch(e));
		}

		// negated on Y so that a positive displacement always means a positive scroll
		private float pos(MotionEvent e)
		{
			return horizontal ? e.getRawX() : -e.getRawY();
		}

		private void send(int notch)
		{
			if (listener == null)
				return;
			if (horizontal)
				listener.onTouchPointerHScroll(notch);
			else
				listener.onTouchPointerScroll(notch);
		}

		private boolean onTouch(MotionEvent e)
		{
			switch (e.getActionMasked())
			{
				case MotionEvent.ACTION_DOWN:
					anchor = current = pos(e);
					accum = 1.0f;
					active = true;
					uiHandler.post(this);
					button.setActivated(true);
                    setScrollContrast(true);
					return true;
				case MotionEvent.ACTION_MOVE:
					current = pos(e);
					return true;
				case MotionEvent.ACTION_UP:
				case MotionEvent.ACTION_POINTER_DOWN:
				case MotionEvent.ACTION_CANCEL:
					stop();
					dismissCommandWheel();
					return true;
			}
			return false;
		}

        private void setScrollContrast(boolean active) {
            ImageViewCompat.setImageTintList((ImageView) button,
                ColorStateList.valueOf(active ? 0xFFFFFFFF : cursorTint));
            labels[horizontal ? 6 : 2].setTextColor(active ? 0xFFFFFFFF : 0xFF373E4A);
        }

        void stop()
		{
			uiHandler.removeCallbacks(this);
			// A cancelled or completed gesture cannot send further wheel events.
			if (!active)
				return;
			active = false;
			button.setActivated(false);
            setScrollContrast(false);
		}

		@Override public void run()
		{
			if (!active || !wheelOpen) return;
			float dispDp = (current - anchor) / density;
			float adisp = Math.abs(dispDp);
			if (adisp <= SCROLL_DEADZONE_DP)
			{
				accum = 1.0f; // primed: fire a notch immediately on leaving the deadzone
			}
			else
			{
				float nps =
				    Math.min((adisp - SCROLL_DEADZONE_DP) * SCROLL_NPS_PER_DP, SCROLL_MAX_NPS);
				accum += nps * SCROLL_TICK_MS / 1000f;
				int notch = dispDp > 0 ? Mouse.WHEEL_DELTA : -Mouse.WHEEL_DELTA;
				while (accum >= 1.0f)
				{
					accum -= 1.0f;
					send(notch);
				}
			}
			uiHandler.postDelayed(this, SCROLL_TICK_MS);
		}

	}

	public TouchPointerView(Context context)
	{
		this(context, null);
	}

	public TouchPointerView(Context context, AttributeSet attrs)
	{
		this(context, attrs, 0);
	}

	public TouchPointerView(Context context, AttributeSet attrs, int defStyle)
	{
		super(context, attrs, defStyle);
		initTouchPointer(context);
	}

	private void initTouchPointer(Context context)
	{
		density = getResources().getDisplayMetrics().density;
		touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
		cursorTint = ContextCompat.getColor(context, R.color.tp_icon);
        handleTint = ContextCompat.getColor(context, R.color.tp_accent);
		setClipChildren(false);

		LayoutInflater.from(context).inflate(R.layout.touch_pointer, this, true);
        frame = findViewById(R.id.tp_cluster);
        setMotionEventSplittingEnabled(false);
        frame.setMotionEventSplittingEnabled(false);
        cursor = findViewById(R.id.tp_cursor);
        puck = findViewById(R.id.tp_puck);
        shield = new View(context);
        shield.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        frame.addView(shield, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        shield.setOnClickListener(v -> dismissCommandWheel());
        shield.setOnTouchListener((v, e) -> {
            // Own the entire gesture. Dismiss on UP, never forward an outside tap.
            if (e.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
            return true;
        });
        hotspotMarker = new View(context) {
            private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float middle = getWidth() / 2f, nearEdge = 7 * density;
                int dx = hotspotX < nearEdge ? 1 :
                    hotspotX >= TouchPointerView.this.getWidth() - nearEdge ? -1 : 0;
                int dy = hotspotY < nearEdge ? 1 :
                    hotspotY >= TouchPointerView.this.getHeight() - nearEdge ? -1 : 0;
                // A dot at the exact edge can be mostly clipped. Add an inward leader,
                // but keep the center of the dot at the actual remote click coordinate.
                markerPaint.setStrokeCap(Paint.Cap.ROUND);
                if (dx != 0 || dy != 0) {
                    float endX = middle + dx * 16 * density;
                    float endY = middle + dy * 16 * density;
                    markerPaint.setColor(0xFF293342);
                    markerPaint.setStrokeWidth(4 * density);
                    canvas.drawLine(middle, middle, endX, endY, markerPaint);
                    markerPaint.setColor(0xFFF1F5FA);
                    markerPaint.setStrokeWidth(2 * density);
                    canvas.drawLine(middle, middle, endX, endY, markerPaint);
                }
                markerPaint.setColor(0xFF293342);
                canvas.drawCircle(middle, middle, 6 * density, markerPaint);
                markerPaint.setColor(0xFFE5EAF0);
                canvas.drawCircle(middle, middle, 5 * density, markerPaint);
            }
        };
        hotspotMarker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        int markerSize = Math.round(40 * density);
        frame.addView(hotspotMarker, new LayoutParams(markerSize, markerSize));

        int[] ids = { R.id.tp_lclick, R.id.tp_rclick, R.id.tp_scroll, R.id.tp_mclick,
            R.id.tp_close, R.id.tp_reset, R.id.tp_hscroll };
        int[] titles = { R.string.tp_left_click, R.string.tp_right_click, R.string.tp_vertical_scroll,
            R.string.tp_middle_click, R.string.tp_exit_mouse, R.string.tp_reset_view,
            R.string.tp_horizontal_scroll };
        int[] captions = { R.string.tp_left_short, R.string.tp_right_short, R.string.tp_vertical_short,
            R.string.tp_middle_short, R.string.tp_exit_short, R.string.tp_reset_short,
            R.string.tp_horizontal_short };
        for (int i = 0; i < ids.length; i++) {
            actions[i] = findViewById(ids[i]);
            actions[i].setContentDescription(getResources().getText(titles[i]));
            // Gesture-based scroll buttons use their visible label and screen-reader hint rather
            // than a tooltip triggered by the very same hold-and-drag gesture.
            if (i != 2 && i != 6) {
                actions[i].setTooltipText(getResources().getText(titles[i]));
                actions[i].setOnTouchListener(this::onCommandTap);
            }
            // Draw the 24dp vector at its intrinsic size, with a separate caption below.
            ((ImageView) actions[i]).setScaleType(ImageView.ScaleType.CENTER);
            actions[i].setPadding(0, 0, 0, Math.round(17 * density));
            TextView label = new TextView(context);
            label.setText(captions[i]);
            label.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL));
            label.setTextSize(11);
            label.setTextColor(0xFF373E4A);
            label.setElevation(actions[i].getElevation());
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(1);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            frame.addView(label, new LayoutParams(Math.round(58 * density), Math.round(17 * density)));
            labels[i] = label;
        }

        int previous = R.id.tp_puck;
        for (int i : READING_ORDER) {
            actions[i].setAccessibilityTraversalAfter(previous);
            previous = actions[i].getId();
        }

        vScroller.attach(actions[2]);
        hScroller.attach(actions[6]);
        puck.setOnClickListener(v -> {
            if (!dismissCommandWheel()) openCommandWheel();
        });
        puck.setOnTouchListener((v, e) -> {
            if (!wheelOpen) return onPuckTouch(e, () -> v.performClick(), false);
            return onCommandTap(v, e);
        });

        actions[0].setOnClickListener(v -> { dismissCommandWheel(); performClick(); });
        actions[1].setOnClickListener(v -> {
            dismissCommandWheel();
            sendRight(true);
            sendRight(false);
        });
        actions[3].setOnClickListener(v -> {
            dismissCommandWheel();
            sendMiddle(true);
            sendMiddle(false);
        });
        actions[4].setOnClickListener(v -> {
            dismissCommandWheel();
            if (listener != null) listener.onTouchPointerClose();
        });
        actions[5].setOnClickListener(v -> {
            dismissCommandWheel();
            if (listener != null) listener.onTouchPointerResetScrollZoom();
        });
        updateWheelState();
    }

    private boolean onCommandTap(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                v.setPressed(true);
                return true;
            case MotionEvent.ACTION_UP:
                boolean pressed = v.isPressed();
                v.setPressed(false);
                if (pressed && wheelOpen && hitCommand(v, e)) v.performClick();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!hitCommand(v, e)) v.setPressed(false);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                v.setPressed(false);
                return true;
            default:
                return true;
        }
    }

    private boolean hitCommand(View view, MotionEvent e) {
        if (view instanceof MouseWheelCommandButton)
            return ((MouseWheelCommandButton) view).contains(e.getX(), e.getY());
        return e.getX() >= 0 && e.getX() < view.getWidth()
            && e.getY() >= 0 && e.getY() < view.getHeight();
    }

    private void updateHeldStyle() {
        puck.setBackgroundTintList(centeredDismiss ? null
            : ColorStateList.valueOf(holdDragging ? 0xFF905100 : handleTint));
    }

    private void updateDismissStyle(boolean centered) {
        if (centeredDismiss != centered) {
            centeredDismiss = centered;
            puck.setBackgroundResource(centered ? R.drawable.bg_tp_wheel_center_close
                : R.drawable.bg_tp_circle);
            updateHeldStyle();
        }
        // Put the untouched remote point over the menu. These views never handle taps.
        hotspotMarker.setElevation(puck.getElevation() + 2 * density);
        cursor.setElevation(puck.getElevation() + (wheelOpen ? 3 : -1) * density);
        puck.setImageResource(!wheelOpen ? R.drawable.ic_tp_mouse
            : centered ? 0 : R.drawable.ic_close);
    }

    private void updateWheelState() {
        int visibility = wheelOpen ? VISIBLE : INVISIBLE;
        shield.setVisibility(visibility);
        puck.setVisibility(VISIBLE);
        hotspotMarker.setVisibility(visibility);
        for (int i = 0; i < actions.length; i++) {
            actions[i].setVisibility(visibility);
            labels[i].setVisibility(visibility);
        }
        updateDismissStyle(false);
        puck.setContentDescription(getResources().getText(wheelOpen
            ? R.string.tp_hide_commands : R.string.tp_show_commands));
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            puck.setStateDescription(getResources().getText(wheelOpen
                ? R.string.tp_commands_expanded : R.string.tp_commands_collapsed));
        }
    }

    private void openCommandWheel() {
        if (wheelOpen || getVisibility() != VISIBLE || getWidth() == 0 || getHeight() == 0) return;
        lastTapUp = 0;
        wheelOpen = true;
        entranceProgress = ValueAnimator.areAnimatorsEnabled() ? 0f : 1f;
        updateWheelState();
        positionControls();
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        entrance = ValueAnimator.ofFloat(0f, 1f);
        entrance.setDuration(170);
        entrance.setInterpolator(new android.view.animation.DecelerateInterpolator());
        entrance.addUpdateListener(animator -> {
            entranceProgress = (float) animator.getAnimatedValue();
            positionControls();
        });
        entrance.start();
    }

    public boolean dismissCommandWheel() {
        if (!wheelOpen) return false;
        wheelOpen = false;
        if (entrance != null) {
            entrance.cancel();
            entrance = null;
        }
        vScroller.stop();
        hScroller.stop();
        updateWheelState();
        positionControls();
        return true;
    }


	public void setTouchPointerListener(TouchPointerListener listener)
	{
		this.listener = listener;
	}

	public int getPointerWidth()
	{
		return getResources().getDimensionPixelSize(R.dimen.tp_cluster_size);
	}

	public int getPointerHeight()
	{
		return getResources().getDimensionPixelSize(R.dimen.tp_cluster_size);
	}

	public float[] getPointerPosition()
	{
		return new float[] { boundedHotspot(hotspotX, getWidth()), boundedHotspot(hotspotY, getHeight()) };
	}

	// Keep the existing input/auto-scroll contract inside the viewport even when the
    // visual group protrudes; SessionInputManager retains its session-coordinate clamp.
    private static float boundedHotspot(float value, int extent) {
        return Math.max(0, Math.min(extent - 1, value));
    }

    // RDP callbacks use the same bounded position as auto-scroll.
	private int[] hotspot()
	{
		return new int[] { Math.round(boundedHotspot(hotspotX, getWidth())),
                           Math.round(boundedHotspot(hotspotY, getHeight())) };
	}

	private void sendLeft(boolean down)
	{
		int[] h = hotspot();
		if (listener != null)
			listener.onTouchPointerLeftClick(h[0], h[1], down);
	}

	private void sendRight(boolean down)
	{
		int[] h = hotspot();
		if (listener != null)
			listener.onTouchPointerRightClick(h[0], h[1], down);
	}

	private void sendMiddle(boolean down)
	{
		int[] h = hotspot();
		if (listener != null)
			listener.onTouchPointerMiddleClick(h[0], h[1], down);
	}

	private void sendMove()
	{
		int[] h = hotspot();
		if (listener != null)
			listener.onTouchPointerMove(h[0], h[1]);
	}

    private void updateCursorPosition() {
        if (cursor == null) return;
        cursor.setX(hotspotX - cursorHotX);
        cursor.setY(hotspotY - cursorHotY);
    }

    private static float within(float p, float margin, float size) {
        if (2 * margin > size) return size * 0.5f;
        return Math.max(margin, Math.min(size - margin, p));
    }

    private static float popupOffset(float point, float extent, float offset) {
        // Keep the handle on a consistent side, but flip it inward at the right edge.
        return point + (point + offset * 1.5f <= extent ? offset : -offset);
    }

    private void positionControls() {
        if (puck == null || getWidth() <= 0 || getHeight() <= 0) return;
        float w = getWidth(), h = getHeight();
        float half = getResources().getDimensionPixelSize(R.dimen.tp_wheel_target) / 2f;
        float puckX = within(popupOffset(hotspotX, w, 42 * density), half + 4 * density, w);
        float puckY = within(hotspotY + 28 * density, half + 4 * density, h);
        float cx = puckX, cy = puckY;
        if (wheelOpen) {
            // The menu may slide away from an edge; the remote hotspot cannot follow it.
            float targetHalf = getResources().getDimensionPixelSize(R.dimen.tp_wheel_command_target) / 2f;
            // Seven 60dp targets fit at a 74dp radius with ~4dp between neighbours.
            float radius = 74 * density;
            float edge = radius + targetHalf + 4 * density;
            boolean compact = Math.min(w, h) < 2 * edge;
            cx = within(hotspotX, edge, w);
            cy = within(hotspotY, edge, h);
            boolean centered = !compact && cx == hotspotX && cy == hotspotY;
            if (centered != centeredDismiss) updateDismissStyle(centered);
            puck.setVisibility(compact ? INVISIBLE : VISIBLE);
            if (compact) { cx = w / 2f; cy = h / 2f; }
            float markerHalf = hotspotMarker.getLayoutParams().width / 2f;
            hotspotMarker.setX(hotspotX - markerHalf);
            hotspotMarker.setY(hotspotY - markerHalf);
            hotspotMarker.invalidate();
            hotspotMarker.setAlpha(entranceProgress);
            int[] order = compact ? READING_ORDER : RING_ORDER;
            for (int slot = 0; slot < order.length; slot++) {
                int i = order[slot];
                double angle = 2 * Math.PI * slot / order.length - Math.PI / 2;
                float x = cx + (float)Math.cos(angle) * radius;
                float y = cy + (float)Math.sin(angle) * radius;
                if (compact) {
                    // In a very short split-screen viewport, use a grid rather than
                    // overlap circular touch targets.
                    int columns = w >= h ? 4 : 2;
                    int rows = (actions.length + columns - 1) / columns;
                    int columnsInRow = Math.min(columns, actions.length - (slot / columns) * columns);
                    x = w / 2f + w * ((slot % columns) - (columnsInRow - 1) / 2f) / columns;
                    y = h * ((slot / columns) + 0.5f) / rows;
                }
                View action = actions[i];
                // Hit areas stay in their final positions even during the transition.
                action.setX(Math.round(x - targetHalf));
                action.setY(Math.round(y - targetHalf));
                action.setAlpha(entranceProgress);
                TextView label = labels[i];
                label.setVisibility(VISIBLE);
                label.setX(Math.round(x - 29 * density));
                label.setY(Math.round(y + 5 * density));
                label.setAlpha(entranceProgress);
            }
        }
        puck.setX(cx - half);
        puck.setY(cy - half);
        updateCursorPosition();
    }

    private void setHotspot(float x, float y) {
        hotspotX = boundedHotspot(x, getWidth());
        hotspotY = boundedHotspot(y, getHeight());
        positionControls();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!placed && getWidth() > 0 && getHeight() > 0) {
            placed = true;
            setHotspot(getWidth() / 2f, getHeight() / 2f);
        } else {
            setHotspot(hotspotX, hotspotY);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
            cancelHeldGestures();
            dismissCommandWheel();
        }
    }


    @Override public boolean performClick() {
        super.performClick();
        sendLeft(true);
        sendLeft(false);
        return true;
    }

    private boolean hitsCursor(float x, float y) {
        // Keep the existing grab halo around the click point, and include the full
        // displayed arrow. A remote cursor can have any hotspot within its bitmap.
        if (Math.hypot(x - hotspotX, y - hotspotY) <= 24 * density) return true;
        float left = cursor.getX(), top = cursor.getY();
        ViewGroup.LayoutParams bounds = cursor.getLayoutParams();
        return bounds.width > 0 && bounds.height > 0 &&
            x >= left - touchSlop && x <= left + bounds.width + touchSlop &&
            y >= top - touchSlop && y <= top + bounds.height + touchSlop;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cursorGrabActive = !wheelOpen && hitsCursor(e.getX(), e.getY());
        }
        if (!cursorGrabActive) return super.onTouchEvent(e);
        boolean handled = onPuckTouch(e, () -> performClick(), true);
        if (e.getActionMasked() == MotionEvent.ACTION_UP ||
            e.getActionMasked() == MotionEvent.ACTION_CANCEL) cursorGrabActive = false;
        return handled;
    }

	private boolean onPuckTouch(MotionEvent e, Runnable clickAction, boolean allowDoubleTap)
	{
		if (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            cancelHeldGestures();
            puckCancelled = true;
            return true;
        }
        if (puckCancelled && e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
		switch (e.getActionMasked())
		{
			case MotionEvent.ACTION_DOWN:
                puckCancelled = false;
				downRawX = e.getRawX();
				downRawY = e.getRawY();
				startTransX = hotspotX;
				startTransY = hotspotY;
				dragging = false;
				holdDragging = false;
				int doubleSlop = ViewConfiguration.get(getContext()).getScaledDoubleTapSlop();
                long gap = e.getEventTime() - lastTapUp;
                if (allowDoubleTap && lastTapUp > 0 && gap >= 0 && gap <= ViewConfiguration.getDoubleTapTimeout()
                    && Math.hypot(e.getRawX()-lastTapX, e.getRawY()-lastTapY) <= doubleSlop) {
                    holdDragging = true;
                    sendLeft(true);
                    updateHeldStyle();
                } else uiHandler.postDelayed(longPress, LONG_PRESS_MS);
                lastTapUp = 0;
				return true;
			case MotionEvent.ACTION_MOVE:
			{
				float dx = e.getRawX() - downRawX;
				float dy = e.getRawY() - downRawY;
				if (!dragging && Math.hypot(dx, dy) > touchSlop)
				{
					dragging = true;
					if (!holdDragging)
						uiHandler.removeCallbacks(longPress);
				}
				if (dragging || holdDragging)
				{
					setHotspot(startTransX + dx, startTransY + dy);
					sendMove();
				}
				return true;
			}
			case MotionEvent.ACTION_UP:
				uiHandler.removeCallbacks(longPress);
				if (holdDragging)
				{
					sendLeft(false);
					holdDragging = false;
                    updateHeldStyle();
				}
				else if (!dragging)
				{
					lastTapUp = allowDoubleTap ? e.getEventTime() : 0;
                    lastTapX = e.getRawX(); lastTapY = e.getRawY();
					// Cursor taps click, while the mouse handle tap opens the wheel.
                    clickAction.run();
				}
				if (listener != null)
					listener.onTouchPointerMoveEnd();
				return true;
            case MotionEvent.ACTION_CANCEL:
                cancelHeldGestures();
                puckCancelled = true;
                return true;
		}
		return false;
	}

	// Nothing delivers an UP once the overlay is gone, so the held-button timers have to be
	// killed explicitly or they keep re-posting forever.
	private void cancelHeldGestures()
	{
		// reachable from onVisibilityChanged before our field initializers have run
		if (uiHandler == null)
			return;
		uiHandler.removeCallbacks(longPress);
        cursorGrabActive = false;
        lastTapUp = 0;
        if (listener != null) listener.onTouchPointerMoveEnd();
        if (holdDragging) { sendLeft(false); holdDragging = false; updateHeldStyle(); }
		vScroller.stop();
		hScroller.stop();
	}

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) { cancelHeldGestures(); dismissCommandWheel(); puckCancelled = true; }
    }

	@Override protected void onDetachedFromWindow()
	{
		cancelHeldGestures();
		dismissCommandWheel();
		super.onDetachedFromWindow();
	}

    @Override public void setVisibility(int visibility) {
        if (visibility != VISIBLE && getVisibility() == VISIBLE && puck != null) {
            cancelHeldGestures();
            dismissCommandWheel();
            placed = false;
        }
        super.setVisibility(visibility);
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility)
	{
		super.onVisibilityChanged(changedView, visibility);
		if (visibility != VISIBLE) {
            cancelHeldGestures();
            dismissCommandWheel();
            placed = false;
        } else if (frame != null) {
            placed = false;
            requestLayout();
        }
	}

	// Set the real remote cursor bitmap (null clears to the fallback); never recycled.
	public void setRemoteCursor(int[] pixels, int width, int height, int hotX, int hotY)
	{
		ViewGroup.LayoutParams lp = cursor.getLayoutParams();
		if (pixels == null || width <= 0 || height <= 0)
		{
			cursor.setImageResource(R.drawable.ic_cursor);
			ImageViewCompat.setImageTintList(cursor, ColorStateList.valueOf(cursorTint));
			int s = getResources().getDimensionPixelSize(R.dimen.tp_cursor_size);
			lp.width = s;
			lp.height = s;
			cursor.setLayoutParams(lp);
			cursorHotX = cursorHotY = 0;
            updateCursorPosition();
			return;
		}
		Bitmap bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
		float scale = 40 * density / height;
		if (scale < 1.2f)
			scale = 1.2f;
		if (scale > 3.0f)
			scale = 3.0f;
		ImageViewCompat.setImageTintList(cursor, null);
		// filterBitmap=false -> nearest-neighbour scaling keeps the small cursor crisp
		BitmapDrawable bd = new BitmapDrawable(getResources(), bmp);
		bd.setFilterBitmap(false);
		cursor.setImageDrawable(bd);
		lp.width = Math.round(width * scale);
		lp.height = Math.round(height * scale);
		cursor.setLayoutParams(lp);
		// Keep a changed bitmap hotspot aligned with the shared cursor/controls anchor.
		cursorHotX = hotX * scale;
        cursorHotY = hotY * scale;
        updateCursorPosition();
	}

	// touch pointer listener - triggered when an action field is hit
	public interface TouchPointerListener
	{
		void onTouchPointerClose();

		void onTouchPointerLeftClick(int x, int y, boolean down);

		void onTouchPointerRightClick(int x, int y, boolean down);

		void onTouchPointerMiddleClick(int x, int y, boolean down);

		void onTouchPointerMove(int x, int y);

		void onTouchPointerMoveEnd();

		void onTouchPointerScroll(int amount);

		void onTouchPointerHScroll(int amount);

		void onTouchPointerToggleKeyboard();

		void onTouchPointerResetScrollZoom();
	}
}

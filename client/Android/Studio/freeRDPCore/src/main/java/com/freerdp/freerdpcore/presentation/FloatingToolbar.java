/*
   Floating toolbar for RDP session controls

   Copyright 2026 Ibrahim Sevinc <ibrahim.sevinc.mail@gmail.com>

   This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
   If a copy of the MPL was not distributed with this file, You can obtain one at
   http://mozilla.org/MPL/2.0/.
*/

package com.freerdp.freerdpcore.presentation;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.widget.ImageButton;
import android.os.Build;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;

import com.freerdp.freerdpcore.R;

public class FloatingToolbar
{
	public interface Listener
	{
		void onToggleTouchPointer();
		void onToggleKeyboard();
        void onToggleSwipeScroll();
        void onToggleDirectTouch();
        void onMediaPanelOpened();
        void onMediaKey(int virtualKeyCode);
        void onRequestDisconnect();
	}

	private enum Edge
	{
		LEFT,
		RIGHT,
		TOP,
		BOTTOM
	}

	private final LinearLayout container;
	private final LinearLayout buttons;
    private android.view.ViewGroup buttonViewport;
    private int viewportOrientation = -1;
    private final View handle;
    private final ImageButton swipeScrollButton;
    private final ImageButton directTouchButton;
	private android.widget.PopupWindow mediaPanel;
	private boolean expanded = true;
	private int insetLeft = 0, insetTop = 0, insetRight = 0, insetBottom = 0;
	private Edge snappedEdge = Edge.LEFT;
	private float snappedFraction = 0.4f;

	public void setInsets(int left, int top, int right, int bottom)
	{
		if (insetLeft == left && insetTop == top && insetRight == right && insetBottom == bottom)
			return;
		insetLeft = left;
		insetTop = top;
		insetRight = right;
		insetBottom = bottom;
		dismissMediaPanel();
		// IME insets can change without changing the parent's outer dimensions.
		resnapToSameEdge();
	}

	public FloatingToolbar(Activity activity, Listener listener)
	{
		container = activity.findViewById(R.id.floating_toolbar_container);
		buttons = activity.findViewById(R.id.floating_toolbar_buttons);
		handle = activity.findViewById(R.id.floating_toolbar_handle);
        swipeScrollButton = activity.findViewById(R.id.floating_toolbar_swipe_scroll);
        directTouchButton = activity.findViewById(R.id.floating_toolbar_direct_touch);
		setTooltip(handle);

		GestureDetector gestureDetector =
		    new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
			    @Override public boolean onSingleTapConfirmed(MotionEvent e)
			    {
				    toggle();
				    return true;
			    }
		    });

		View.OnTouchListener dragListener = buildDragListener(activity, gestureDetector, handle);
		container.setOnTouchListener(dragListener);
		handle.setOnTouchListener(dragListener);
        // Buttons keep native taps and scroll gestures; drag the dedicated handle.
        // An overflow viewport prevents the bottom actions disappearing behind IME.

		bindButton(activity, R.id.floating_toolbar_touch_pointer, listener::onToggleTouchPointer);
		bindButton(activity, R.id.floating_toolbar_sys_keyboard, listener::onToggleKeyboard);
        bindButton(activity, R.id.floating_toolbar_swipe_scroll, listener::onToggleSwipeScroll);
        setSwipeScrollEnabled(true);
        bindButton(activity, R.id.floating_toolbar_direct_touch, listener::onToggleDirectTouch);
        setDirectTouchEnabled(false);
        bindButton(activity, R.id.floating_toolbar_media, () -> toggleMediaPanel(activity, listener));
        bindButton(activity, R.id.floating_toolbar_disconnect, listener::onRequestDisconnect);
        container.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { dismissMediaPanel(); }
        });

        container.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
                resnapToSameEdge();
        });

		ViewTreeObserver vto = container.getViewTreeObserver();
		vto.addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
			@Override public void onGlobalLayout()
			{
				container.getViewTreeObserver().removeOnGlobalLayoutListener(this);
				View parent = (View)container.getParent();
				if (parent == null)
					return;
				positionInitial(parent);
				parent.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop,
				                                  oldRight, oldBottom) -> {
					if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                        dismissMediaPanel();
						resnapToSameEdge();
                    }
				});
			}
		});
	}

    public void dismissMediaPanel() {
        if (mediaPanel != null) {
            mediaPanel.dismiss();
            mediaPanel = null;
        }
    }

    private void toggleMediaPanel(Activity activity, Listener listener) {
        if (mediaPanel != null && mediaPanel.isShowing()) {
            dismissMediaPanel();
            return;
        }
        listener.onMediaPanelOpened();
        View content = activity.getLayoutInflater().inflate(R.layout.ah_media_panel, null);
        android.graphics.Rect visible = new android.graphics.Rect();
        container.getWindowVisibleDisplayFrame(visible);
        float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.min(Math.round(56 * density), visible.width());
        if (width <= 0 || visible.height() <= 0 || activity.isFinishing() || activity.isDestroyed() || !container.isAttachedToWindow()) return;
        android.widget.PopupWindow popup = new android.widget.PopupWindow(content, width,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(8 * density);
        popup.setInputMethodMode(android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED);
        mediaPanel = popup;
        popup.setOnDismissListener(() -> { if (mediaPanel == popup) mediaPanel = null; });
        setTooltip(content.findViewById(R.id.ah_media_close));
        content.findViewById(R.id.ah_media_close).setOnClickListener(v -> dismissMediaPanel());
        bindMediaButton(content, R.id.ah_media_previous, 0xB1, listener);
        bindMediaButton(content, R.id.ah_media_play_pause, 0xB3, listener);
        bindMediaButton(content, R.id.ah_media_stop, 0xB2, listener);
        bindMediaButton(content, R.id.ah_media_next, 0xB0, listener);
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(visible.height(), View.MeasureSpec.AT_MOST));
        int height = Math.min(content.getMeasuredHeight(), visible.height());
        popup.setHeight(height);
        // Keep the media strip at the left, alongside (not over) the main left toolbar.
        int[] toolbarLocation = new int[2];
        container.getLocationOnScreen(toolbarLocation);
        int gap = Math.round(4 * density);
        int x = visible.left;
        if (snappedEdge == Edge.LEFT) x = toolbarLocation[0] + container.getWidth() + gap;
        x = Math.max(visible.left, Math.min(x, visible.right - width));
        int y = Math.max(visible.top, Math.min(toolbarLocation[1], visible.bottom - height));
        popup.showAtLocation(container, android.view.Gravity.TOP | android.view.Gravity.LEFT, x, y);
    }

    private void bindMediaButton(View content, int id, int key, Listener listener) {
        View button = content.findViewById(id);
        setTooltip(button);
        button.setOnClickListener(v -> listener.onMediaKey(key));
    }

    public void setDirectTouchEnabled(boolean enabled) {
        directTouchButton.setSelected(enabled);
        directTouchButton.setImageTintList(ColorStateList.valueOf(Color.parseColor(enabled ? "#80E6FF" : "#FFFFFF")));
        directTouchButton.setBackgroundTintList(enabled ? ColorStateList.valueOf(Color.parseColor("#80427680")) : null);
        directTouchButton.setContentDescription(container.getContext().getString(
            enabled ? R.string.ah_direct_touch_on : R.string.ah_direct_touch_off));
        setTooltip(directTouchButton);
        // This lock controls client-side mouse scrolling, not native Windows touch.
        swipeScrollButton.setEnabled(!enabled);
        swipeScrollButton.setAlpha(enabled ? 0.4f : 1.0f);
    }

    public void setSwipeScrollEnabled(boolean enabled) {
        swipeScrollButton.setSelected(!enabled);
        swipeScrollButton.setImageResource(enabled ? R.drawable.ic_ah_lock_open : R.drawable.ic_ah_lock);
        swipeScrollButton.setImageTintList(ColorStateList.valueOf(Color.parseColor(enabled ? "#FFFFFF" : "#FFD1E1")));
        swipeScrollButton.setContentDescription(container.getContext().getString(
            enabled ? R.string.ah_swipe_unlocked : R.string.ah_swipe_locked));
        setTooltip(swipeScrollButton);
    }

    private void configureButtonViewport(int orientation) {
        View parent = (View) container.getParent();
        if (parent == null) return;
        container.setOrientation(orientation);
        buttons.setOrientation(orientation);
        if (buttonViewport == null || viewportOrientation != orientation) {
            android.view.ViewGroup oldParent = (android.view.ViewGroup) buttons.getParent();
            if (oldParent != null) oldParent.removeView(buttons);
            if (buttonViewport != null) container.removeView(buttonViewport);
            buttonViewport = orientation == LinearLayout.VERTICAL
                ? new android.widget.ScrollView(container.getContext())
                : new android.widget.HorizontalScrollView(container.getContext());
            buttonViewport.setClipToPadding(false);
            buttonViewport.addView(buttons, new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            container.addView(buttonViewport);
            viewportOrientation = orientation;
        }
        int size = Math.round(42 * container.getResources().getDisplayMetrics().density);
        int padding = orientation == LinearLayout.VERTICAL
            ? container.getPaddingTop() + container.getPaddingBottom()
            : container.getPaddingLeft() + container.getPaddingRight();
        int available = orientation == LinearLayout.VERTICAL
            ? parent.getHeight() - insetTop - insetBottom
            : parent.getWidth() - insetLeft - insetRight;
        int extent = Math.min(size * buttons.getChildCount(), Math.max(0, available - size - padding));
        buttonViewport.setLayoutParams(new LinearLayout.LayoutParams(
            orientation == LinearLayout.VERTICAL ? size : extent,
            orientation == LinearLayout.VERTICAL ? extent : size));
        buttonViewport.setVisibility(expanded ? View.VISIBLE : View.GONE);
    }

	private void positionInitial(View parent)
	{
        configureButtonViewport(LinearLayout.VERTICAL);
		snappedEdge = Edge.LEFT;
		snappedFraction = 0.4f;
		float ph = parent.getHeight();
		float ch = container.getHeight();
		container.setX(insetLeft);
		container.setY(
		    Math.max(insetTop, insetTop + snappedFraction * (ph - insetTop - insetBottom - ch)));
	}

	private void resnapToSameEdge()
	{
		View parent = (View)container.getParent();
		if (parent == null)
			return;

		int orientation = (snappedEdge == Edge.LEFT || snappedEdge == Edge.RIGHT)
		                      ? LinearLayout.VERTICAL
		                      : LinearLayout.HORIZONTAL;
        configureButtonViewport(orientation);

		container.post(() -> {
			float pw = parent.getWidth(), ph = parent.getHeight();
			float w = container.getWidth(), h = container.getHeight();
			float tx, ty;
			switch (snappedEdge)
			{
				case LEFT:
					tx = insetLeft;
					ty = insetTop + snappedFraction * (ph - insetTop - insetBottom - h);
					break;
				case RIGHT:
					tx = pw - w - insetRight;
					ty = insetTop + snappedFraction * (ph - insetTop - insetBottom - h);
					break;
				case TOP:
					tx = insetLeft + snappedFraction * (pw - insetLeft - insetRight - w);
					ty = insetTop;
					break;
				default:
					tx = insetLeft + snappedFraction * (pw - insetLeft - insetRight - w);
					ty = ph - h - insetBottom;
					break;
			}
			tx = Math.max(insetLeft, Math.min(tx, pw - w - insetRight));
			ty = Math.max(insetTop, Math.min(ty, ph - h - insetBottom));
			container.animate().x(tx).y(ty).setDuration(250).start();
		});
	}

	private void toggle()
	{
		expanded = !expanded;
		if (buttonViewport != null) buttonViewport.setVisibility(expanded ? View.VISIBLE : View.GONE);
		snap();
	}

    void bindExtraKeysShortcut(Activity activity, java.util.function.BooleanSupplier action)
    {
        View v = activity.findViewById(R.id.floating_toolbar_sys_keyboard);
        v.setOnLongClickListener(ignored -> action.getAsBoolean());
        v.setLongClickable(false);
    }

    void setExtraKeysShortcutEnabled(Activity activity, boolean enabled)
    {
        View v = activity.findViewById(R.id.floating_toolbar_sys_keyboard);
        v.setLongClickable(enabled);
        v.setContentDescription(activity.getString(enabled
            ? R.string.key_panel_ime_with_extra_shortcut : R.string.menu_sys_keyboard));
        setTooltip(v);
    }

	private void bindButton(Activity activity, int id, Runnable action)
	{
		View v = activity.findViewById(id);
		if (v != null)
		{
			setTooltip(v);
			v.setOnClickListener(ignored -> action.run());
		}
	}

	private static void setTooltip(View v)
	{
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
			v.setTooltipText(v.getContentDescription());
	}

	private View.OnTouchListener buildDragListener(Activity activity,
	                                               GestureDetector gestureDetector, View handle)
	{
		int touchSlop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
		return new View.OnTouchListener() {
			private float startX, startY, offsetX, offsetY;
			private boolean dragging;

			@Override public boolean onTouch(View v, MotionEvent e)
			{
				if (v == handle || v == container)
					gestureDetector.onTouchEvent(e);

				switch (e.getActionMasked())
				{
					case MotionEvent.ACTION_DOWN:
						startX = e.getRawX();
						startY = e.getRawY();
						offsetX = container.getX() - startX;
						offsetY = container.getY() - startY;
						dragging = false;
						v.onTouchEvent(e);
						break;
					case MotionEvent.ACTION_MOVE:
						if (!dragging && (Math.abs(e.getRawX() - startX) > touchSlop ||
						                  Math.abs(e.getRawY() - startY) > touchSlop))
						{
							dragging = true;
							MotionEvent cancel = MotionEvent.obtain(e);
							cancel.setAction(MotionEvent.ACTION_CANCEL);
							v.onTouchEvent(cancel);
							cancel.recycle();
						}
						if (dragging)
							container.animate()
							    .x(e.getRawX() + offsetX)
							    .y(e.getRawY() + offsetY)
							    .setDuration(0)
							    .start();
						else
							v.onTouchEvent(e);
						break;
					case MotionEvent.ACTION_UP:
					case MotionEvent.ACTION_CANCEL:
						if (!dragging)
							v.onTouchEvent(e);
						snap();
						break;
				}
				return true;
			}
		};
	}

	private void snap()
	{
		View parent = (View)container.getParent();
		if (parent == null)
			return;

		float px = container.getX(), py = container.getY();
		float pw = parent.getWidth(), ph = parent.getHeight();
		float cw = container.getWidth(), ch = container.getHeight();

		float dLeft = px - insetLeft;
		float dRight = Math.max(0, pw - px - cw - insetRight);
		float dTop = py - insetTop;
		float dBottom = Math.max(0, ph - py - ch - insetBottom);
		float min = Math.min(Math.min(dLeft, dRight), Math.min(dTop, dBottom));

		if (min == dLeft)
			snappedEdge = Edge.LEFT;
		else if (min == dRight)
			snappedEdge = Edge.RIGHT;
		else if (min == dTop)
			snappedEdge = Edge.TOP;
		else
			snappedEdge = Edge.BOTTOM;

		int orientation = (snappedEdge == Edge.LEFT || snappedEdge == Edge.RIGHT)
		                      ? LinearLayout.VERTICAL
		                      : LinearLayout.HORIZONTAL;
        configureButtonViewport(orientation);

		container.post(() -> {
			float w = container.getWidth(), h = container.getHeight();
			float tx = container.getX(), ty = container.getY();
			switch (snappedEdge)
			{
				case LEFT:
					tx = insetLeft;
					break;
				case RIGHT:
					tx = pw - w - insetRight;
					break;
				case TOP:
					ty = insetTop;
					break;
				case BOTTOM:
					ty = ph - h - insetBottom;
					break;
			}
			tx = Math.max(insetLeft, Math.min(tx, pw - w - insetRight));
			ty = Math.max(insetTop, Math.min(ty, ph - h - insetBottom));
			if (snappedEdge == Edge.LEFT || snappedEdge == Edge.RIGHT)
			{
				float available = ph - insetTop - insetBottom - h;
				snappedFraction =
				    available > 0 ? Math.max(0f, Math.min(1f, (ty - insetTop) / available)) : 0.5f;
			}
			else
			{
				float available = pw - insetLeft - insetRight - w;
				snappedFraction =
				    available > 0 ? Math.max(0f, Math.min(1f, (tx - insetLeft) / available)) : 0.5f;
			}
			container.animate().x(tx).y(ty).setDuration(250).start();
		});
	}
}

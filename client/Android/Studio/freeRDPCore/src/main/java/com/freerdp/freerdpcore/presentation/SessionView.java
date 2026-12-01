/*
   Android Session view

   Copyright 2013 Thincast Technologies GmbH, Author: Martin Fleisz

   This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
   If a copy of the MPL was not distributed with this file, You can obtain one at
   http://mozilla.org/MPL/2.0/.
*/

package com.freerdp.freerdpcore.presentation;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import androidx.annotation.NonNull;
import androidx.core.view.ViewConfigurationCompat;

import com.freerdp.freerdpcore.application.SessionState;
import com.freerdp.freerdpcore.utils.TouchGestureState;
import com.freerdp.freerdpcore.utils.DirectTouchState;
import com.freerdp.freerdpcore.R;
import com.freerdp.freerdpcore.utils.ScrollTarget;
import com.freerdp.freerdpcore.utils.GestureDetector;

import com.freerdp.freerdpcore.utils.DirtyRegionBatch;
import com.freerdp.freerdpcore.utils.TouchScrollAccumulator;

public class SessionView extends View
{
	public static final float MAX_SCALE_FACTOR = 3.0f;
	public static final float MIN_SCALE_FACTOR = 0.75f;
	private static final String TAG = "SessionView";
	private static final float SCALE_FACTOR_DELTA = 0.0001f;
	private static final float TOUCH_SCROLL_DELTA = 10.0f;
	private int width;
	private int height;
	private BitmapDrawable surface;
	private final DirtyRegionBatch invalidRegions = new DirtyRegionBatch();
    private long diagnosticLastNanos = System.nanoTime();
    private long diagnosticUpdates, diagnosticBatches, diagnosticMaxWaitNanos, diagnosticCopyNanos;
    private long diagnosticDrawNanos, diagnosticDrawCount;
	private int touchPointerPaddingWidth = 0;
	private int touchPointerPaddingHeight = 0;
	private SessionViewListener sessionViewListener = null;
	private OnZoomChangedListener zoomChangedListener = null;
	private boolean railMode = false;
	// helpers for scaling gesture handling
	private float scaleFactor = 1.0f;
	private float userScaleFactor = 1.0f;
	private int imeViewportWidth, imeViewportHeight;
	private boolean keyboardViewport;
	private Matrix scaleMatrix;
	private Matrix invScaleMatrix;
	private RectF invalidRegionF;
	private GestureDetector gestureDetector;
	private LongPressRing longPressRing;
	private boolean tapDragging;
    private boolean tapDragMoved;
    private float tapDragStartX, tapDragStartY;
    private int tapDragSlopSquared;
    private int firstTapRemoteX, firstTapRemoteY;
    private RemoteInputConnection imeConnection;
    private boolean imeRestartPending, imeDetaching;
    private final java.util.concurrent.atomic.AtomicInteger imeGeneration = new java.util.concurrent.atomic.AtomicInteger();
    private boolean directTouchEnabled;
    private boolean requireFreshTouch;
    private boolean directTouchFailureShown;
    private final DirectTouchState directTouch = new DirectTouchState(new DirectTouchState.Sink() {
        public boolean send(int id, int action, int x, int y) {
            return sessionViewListener != null && sessionViewListener.onSessionViewDirectTouch(id, action, x, y);
        }
        public void cancel() {
            if (sessionViewListener != null) sessionViewListener.onSessionViewCancelDirectTouch();
        }
    });
    private int dragX, dragY;
	private final TouchGestureState touchGesture = new TouchGestureState();
    private ScaleGestureDetector multiScaleDetector;
    private float navigationStartX, navigationStartY, navigationLastX, navigationLastY;
    private boolean navigationPanning, multiPanStarted;
    private int scrollRemoteX, scrollRemoteY;
	private boolean directScrollStarted;
    private boolean swipeScrollEnabled = true;
	private boolean directLongPress;
	private float directLastX, directLastY;
    private boolean directHorizontal;
    private final TouchScrollAccumulator directScroll = new TouchScrollAccumulator();
	private SessionState currentSession;

	// Pixels of touchpad travel per wheel notch, and leftover between events.
	private float notchPxX = 1.0f;
	private float notchPxY = 1.0f;
	private float touchpadScrollX = 0;
	private float touchpadScrollY = 0;

	private int[] cursorPixels = null;
	private int cursorWidth = 0;
	private int cursorHeight = 0;
	private int cursorHotX = 0;
	private int cursorHotY = 0;

	// private static final String TAG = "FreeRDP.SessionView";

	public SessionView(Context context)
	{
		super(context);
		initSessionView(context);
	}

	public SessionView(Context context, AttributeSet attrs)
	{
		super(context, attrs);
		initSessionView(context);
	}

	public SessionView(Context context, AttributeSet attrs, int defStyle)
	{
		super(context, attrs, defStyle);
		initSessionView(context);
	}

	private void initSessionView(Context context)
	{
		// Ensure the view is focusable so the soft keyboard can attach to it (required for API 30+)
		setFocusable(true);
		setFocusableInTouchMode(true);

		gestureDetector = new GestureDetector(context, new SessionGestureListener(), null, true);
		gestureDetector.setLongPressTimeout(Math.max(0, ViewConfiguration.getLongPressTimeout() - ViewConfiguration.getTapTimeout()));
		longPressRing = new LongPressRing(this);
		ViewConfiguration vc = ViewConfiguration.get(context);
        int tapDragSlop = vc.getScaledTouchSlop();
        tapDragSlopSquared = tapDragSlop * tapDragSlop;
		notchPxX =
		    Math.max(1.0f, ViewConfigurationCompat.getScaledHorizontalScrollFactor(vc, context));
		notchPxY =
		    Math.max(1.0f, ViewConfigurationCompat.getScaledVerticalScrollFactor(vc, context));


		scaleFactor = 1.0f;
		scaleMatrix = new Matrix();
		invScaleMatrix = new Matrix();
		invalidRegionF = new RectF();
	}

	/* External Mouse Hover */
	@Override public boolean onHoverEvent(MotionEvent event)
	{
		if (event.getAction() == MotionEvent.ACTION_HOVER_MOVE)
		{
			// Handle hover move event
			float x = event.getX();
			float y = event.getY();
			// Perform actions based on the hover position (x, y)
			MotionEvent mappedEvent = mapTouchEvent(event);
			sessionViewListener.onSessionViewMouseMove((int)mappedEvent.getX(),
			                                           (int)mappedEvent.getY());
			mappedEvent.recycle();
		}
		// Return true to indicate that you've handled the event
		return true;
	}

	public void setScaleGestureDetector(ScaleGestureDetector scaleGestureDetector)
	{
        multiScaleDetector = scaleGestureDetector;
        multiScaleDetector.setQuickScaleEnabled(false);
        multiScaleDetector.setStylusScaleEnabled(false);
	}

	public void setSessionViewListener(SessionViewListener sessionViewListener)
	{
		if (this.sessionViewListener != null && this.sessionViewListener != sessionViewListener)
            cancelTouchGestures();
		this.sessionViewListener = sessionViewListener;
	}

    public boolean addInvalidRegion(Rect region, long copyNanos)
    {
        // Keep desktop pixels here. Apply the current matrix only on the UI thread,
        // so a zoom/rotation between enqueue and draw does not use a stale transform.
        return invalidRegions.add(region.left, region.top, region.right, region.bottom, copyNanos);
    }

    public void invalidateRegion()
    {
        long[] batch = invalidRegions.drain();
        if (batch == null) return;
        invalidRegionF.set(batch[0], batch[1], batch[2], batch[3]);
        scaleMatrix.mapRect(invalidRegionF);
        Rect dirty = new Rect();
        invalidRegionF.roundOut(dirty);
        invalidate(dirty);
        diagnosticUpdates += batch[4]; diagnosticBatches++;
        diagnosticMaxWaitNanos = Math.max(diagnosticMaxWaitNanos, batch[5]);
        diagnosticCopyNanos += batch[6];
        long now = System.nanoTime();
        if (now - diagnosticLastNanos >= 5_000_000_000L) {
            // Only aggregate timings/counts, never server identity or desktop content.
            Log.i("AH.Performance", "updates=" + diagnosticUpdates + " batches=" + diagnosticBatches
                  + " maxUiWaitMs=" + diagnosticMaxWaitNanos / 1_000_000
                  + " copyTotalMs=" + diagnosticCopyNanos / 1_000_000
                  + " draws=" + diagnosticDrawCount + " drawTotalMs=" + diagnosticDrawNanos / 1_000_000);
            diagnosticLastNanos=now; diagnosticUpdates=diagnosticBatches=diagnosticMaxWaitNanos=diagnosticCopyNanos=0;
            diagnosticDrawCount=diagnosticDrawNanos=0;
        }
    }

	public void onSurfaceChange(SessionState session)
	{
        cancelTouchGestures();
		surface = session.getSurface();
		Bitmap bitmap = surface.getBitmap();
		width = bitmap.getWidth();
		height = bitmap.getHeight();
		surface.setBounds(0, 0, width, height);

		setMinimumWidth(width);
		setMinimumHeight(height);

		requestLayout();
		currentSession = session;
		applyViewportZoom();
		// A new bitmap can have identical dimensions/scale. Layout alone does not
		// invalidate the hardware display list containing the previous bitmap.
		postInvalidateOnAnimation();
	}

	public float getUserZoom() { return userScaleFactor; }

	public float getZoom()
	{
		return scaleFactor;
	}

	public void setRailMode(boolean rail)
	{
		if (railMode == rail)
			return;
		railMode = rail;
		invalidate();
	}

	public interface OnZoomChangedListener
	{
		void onZoomChanged(float zoom);
	}

	public void setOnZoomChangedListener(OnZoomChangedListener l)
	{
		zoomChangedListener = l;
	}

	public void setZoom(float factor)
	{
		userScaleFactor = factor;
		applyViewportZoom();
	}

	// Fit every measured viewport (rotation, fixed resolution and keyboards), including
	// servers that refuse/restrict dynamic resizing. Preserve preferred zoom on dismissal.
	public void setViewport(int viewportWidth, int viewportHeight, boolean keyboardVisible)
	{
		boolean viewportChanged = imeViewportWidth != viewportWidth ||
		    imeViewportHeight != viewportHeight || keyboardViewport != keyboardVisible;
		keyboardViewport = keyboardVisible;
		imeViewportWidth = viewportWidth;
		imeViewportHeight = viewportHeight;
		applyViewportZoom();
		if (viewportChanged) {
            cancelTouchGestures();
			postInvalidateOnAnimation();
        }
	}

	private void applyViewportZoom()
	{
		float next = ViewportScale.effective(width, height, imeViewportWidth, imeViewportHeight,
		                                     userScaleFactor, keyboardViewport);
		if (Math.abs(scaleFactor - next) < SCALE_FACTOR_DELTA)
			return;
		scaleFactor = next;
		scaleMatrix.setScale(scaleFactor, scaleFactor);
		invScaleMatrix.setScale(1.0f / scaleFactor, 1.0f / scaleFactor);

		if (cursorPixels != null)
			applyScaledCursor();

		if (zoomChangedListener != null)
			zoomChangedListener.onZoomChanged(scaleFactor);

		requestLayout();
		// The canvas matrix changed even if integer-rounded view bounds did not.
		postInvalidateOnAnimation();
	}

	public boolean isAtMaxZoom()
	{
		return (userScaleFactor > (MAX_SCALE_FACTOR - SCALE_FACTOR_DELTA));
	}

	public boolean isAtMinZoom()
	{
		return (userScaleFactor < (MIN_SCALE_FACTOR + SCALE_FACTOR_DELTA));
	}

	public boolean zoomIn(float factor)
	{
		boolean res = true;
		userScaleFactor += factor;
		if (userScaleFactor > (MAX_SCALE_FACTOR - SCALE_FACTOR_DELTA))
		{
			userScaleFactor = MAX_SCALE_FACTOR;
			res = false;
		}
		setZoom(userScaleFactor);
		return res;
	}

	public boolean zoomOut(float factor)
	{
		boolean res = true;
		userScaleFactor -= factor;
		if (userScaleFactor < (MIN_SCALE_FACTOR + SCALE_FACTOR_DELTA))
		{
			userScaleFactor = MIN_SCALE_FACTOR;
			res = false;
		}
		setZoom(userScaleFactor);
		return res;
	}

	public void setTouchPointerPadding(int width, int height)
	{
		touchPointerPaddingWidth = width;
		touchPointerPaddingHeight = height;
		requestLayout();
	}

	public int getTouchPointerPaddingWidth()
	{
		return touchPointerPaddingWidth;
	}

	public int getTouchPointerPaddingHeight()
	{
		return touchPointerPaddingHeight;
	}

	@Override public void onMeasure(int widthMeasureSpec, int heightMeasureSpec)
	{
		Log.v(TAG, width + "x" + height);
		this.setMeasuredDimension((int)(width * scaleFactor) + touchPointerPaddingWidth,
		                          (int)(height * scaleFactor) + touchPointerPaddingHeight);
	}

	@Override public void onDraw(@NonNull Canvas canvas)
	{
		long drawStarted = System.nanoTime();
		super.onDraw(canvas);

		canvas.save();
		canvas.concat(scaleMatrix);
		canvas.drawColor(Color.BLACK);
		BitmapDrawable drawnSurface = surface;
		if (!railMode && drawnSurface != null)
		{
			drawnSurface.draw(canvas);
            if (currentSession != null)
                com.freerdp.freerdpcore.utils.ResizeDiagnostics.draw(currentSession.getInstance(),
                    drawnSurface.getBitmap());
		}
		canvas.restore();
        diagnosticDrawNanos += System.nanoTime() - drawStarted; diagnosticDrawCount++;
	}

	// perform mapping on the touch event's coordinates according to the current scaling
	private MotionEvent mapTouchEvent(MotionEvent event)
	{
		MotionEvent mappedEvent = MotionEvent.obtain(event);
		float[] coordinates = { mappedEvent.getX(), mappedEvent.getY() };
		invScaleMatrix.mapPoints(coordinates);
		mappedEvent.setLocation(coordinates[0], coordinates[1]);
		return mappedEvent;
	}

    public boolean isSwipeScrollEnabled() { return swipeScrollEnabled; }
    public void setSwipeScrollEnabled(boolean enabled) {
        if (swipeScrollEnabled == enabled) return;
        cancelTouchGestures(); // Never reinterpret a finger held while the lock changes.
        swipeScrollEnabled = enabled;
    }

    @Override protected void onDetachedFromWindow() {
        imeDetaching = true; // mAttachInfo can remain valid during this callback.
        resetImeContext();
        cancelTouchGestures();
        super.onDetachedFromWindow();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        imeDetaching = false;
        post(this::restartImeIfNeeded);
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (!isVisible && gestureDetector != null) cancelTouchGestures();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (imeGeneration == null) return;
        if (!hasFocus) {
            resetImeContext();
            if (gestureDetector != null) cancelTouchGestures();
        } else {
            // Android may keep the same served View across a focusable popup.
            // Rebind after focus dispatch, never send the abandoned candidate.
            post(this::restartImeIfNeeded);
        }
    }

    @Override protected void onFocusChanged(boolean gainFocus, int direction, Rect previous) {
        super.onFocusChanged(gainFocus, direction, previous);
        if (imeGeneration == null) return; // View construction can dispatch focus.
        if (!gainFocus) resetImeContext();
        else post(this::restartImeIfNeeded);
    }

    private void releaseTapDrag() {
        if (tapDragging) {
            tapDragging = false;
            if (sessionViewListener != null) sessionViewListener.onSessionViewLeftTouch(dragX, dragY, false);
        }
    }

    public boolean isDirectTouchEnabled() { return directTouchEnabled; }

    public void setDirectTouchEnabled(boolean enabled) {
        if (directTouchEnabled == enabled) return;
        cancelTouchGestures();
        directTouchEnabled = enabled;
        directTouchFailureShown = false;
    }

    private boolean sendDirectContact(MotionEvent event, int index, int action, int history) {
        if (width <= 0 || height <= 0 || invScaleMatrix == null) return false;
        float[] xy = history < 0 ? new float[] { event.getX(index), event.getY(index) } :
            new float[] { event.getHistoricalX(index, history), event.getHistoricalY(index, history) };
        invScaleMatrix.mapPoints(xy);
        if (!Float.isFinite(xy[0]) || !Float.isFinite(xy[1])) return false;
        int x = Math.max(0, Math.min(width - 1, Math.round(xy[0])));
        int y = Math.max(0, Math.min(height - 1, Math.round(xy[1])));
        return directTouch.send(event.getPointerId(index), action, x, y);
    }

    private boolean routeDirectTouch(MotionEvent event) {
        int action = event.getActionMasked();
        boolean ok = true;
        if (action == MotionEvent.ACTION_DOWN) {
            directTouch.start();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            if (sessionViewListener != null) sessionViewListener.onSessionViewBeginTouch();
            ok = sendDirectContact(event, 0, DirectTouchState.DOWN, -1);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            ok = sendDirectContact(event, event.getActionIndex(), DirectTouchState.DOWN, -1);
        } else if (action == MotionEvent.ACTION_MOVE) {
            // Preserve recent glide samples without replaying arbitrarily stale batches.
            int first = Math.max(0, event.getHistorySize() - 8);
            for (int h = first; ok && h < event.getHistorySize(); h++)
                for (int i = 0; ok && i < event.getPointerCount(); i++)
                    ok = sendDirectContact(event, i, DirectTouchState.MOVE, h);
            for (int i = 0; ok && i < event.getPointerCount(); i++)
                ok = sendDirectContact(event, i, DirectTouchState.MOVE, -1);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            ok = sendDirectContact(event, event.getActionIndex(), DirectTouchState.UP, -1);
        }
        if (!ok || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            directTouch.cancel();
            requireFreshTouch = true;
            if (sessionViewListener != null) sessionViewListener.onSessionViewEndTouch();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        if (!ok && !directTouchFailureShown) {
            directTouchFailureShown = true;
            android.widget.Toast.makeText(getContext(), R.string.ah_direct_touch_lost,
                android.widget.Toast.LENGTH_LONG).show();
        }
        return true; // Never fall through to mouse/scroll/pinch for this gesture.
    }

    public void cancelTouchGestures() {
        longPressRing.clear();
        directTouch.cancel();
        requireFreshTouch = true;
        releaseTapDrag();
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        gestureDetector.onTouchEvent(cancel);
        if (multiScaleDetector != null) multiScaleDetector.onTouchEvent(cancel);
        cancel.recycle();
        touchGesture.cancel();
        directScroll.reset();
        directScrollStarted = directLongPress = navigationPanning = false;
        if (sessionViewListener != null) sessionViewListener.onSessionViewEndTouch();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    private void onMultiTouch(MotionEvent event) {
        int action = event.getActionMasked();
        // Screen-space centroid does not shift when the zoomed child is scrolled.
        if (event.getPointerCount() != 2 || action == MotionEvent.ACTION_POINTER_UP) {
            navigationPanning = multiPanStarted = false;
            return;
        }
        float x = (event.getRawX(0) + event.getRawX(1)) * 0.5f;
        float y = (event.getRawY(0) + event.getRawY(1)) * 0.5f;
        if (action == MotionEvent.ACTION_POINTER_DOWN || !navigationPanning) {
            navigationStartX = navigationLastX = x;
            navigationStartY = navigationLastY = y;
            navigationPanning = true;
            multiPanStarted = false;
            return;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            float dx = navigationStartX - x, dy = navigationStartY - y;
            if (multiPanStarted || dx * dx + dy * dy > slop * slop) {
                multiPanStarted = true;
                int panX = Math.round(navigationLastX - x);
                int panY = Math.round(navigationLastY - y);
                sessionViewListener.onSessionViewPan(panX, panY);
                navigationLastX -= panX;
                navigationLastY -= panY;
            }
        }
    }

	@Override public boolean onTouchEvent(MotionEvent event)
	{
		// Physical mouse events: bypass gesture detector entirely.
		// Buttons are handled in onGenericMotionEvent; hover moves in onHoverEvent.
		// Only ACTION_MOVE with a button held (drag) needs handling here.
		if (event.isFromSource(InputDevice.SOURCE_MOUSE))
		{
			int action = event.getActionMasked();
			// Some ROMs (e.g. HarmonyOS) deliver the wheel as a touch event.
			if (action == MotionEvent.ACTION_SCROLL)
				return onGenericMotionEvent(event);
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
			    event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE)
			{
				handleTouchpadScroll(event);
				return true;
			}
			if (action == MotionEvent.ACTION_MOVE && event.getButtonState() != 0)
			{
				MotionEvent mapped = mapTouchEvent(event);
				sessionViewListener.onSessionViewMouseMove((int)mapped.getX(), (int)mapped.getY());
				mapped.recycle();
				return true;
			}
			return true;
		}

        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_MOVE) longPressRing.clear();
        if (action == MotionEvent.ACTION_DOWN) {
            resetImeContext();
            requireFreshTouch = false;
        }
        if (requireFreshTouch) return true;
        if (directTouchEnabled) return routeDirectTouch(event);
        if (action == MotionEvent.ACTION_DOWN) {
            touchGesture.down();
            directScrollStarted = directLongPress = false;
            directScroll.reset();
            directLastX = event.getX(); directLastY = event.getY();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            releaseTapDrag();
            touchGesture.additionalPointer(event.getPointerCount());
            // A second finger takes ownership: cancel remote tap/hold/scroll until all lift.
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestureDetector.onTouchEvent(cancel);
            cancel.recycle();
        }
        if (touchGesture.canMulti()) {
            // Feed DOWN and pointer transitions too, so scale recognition has a clean stream.
            if (multiScaleDetector != null) multiScaleDetector.onTouchEvent(event);
            onMultiTouch(event);
        } else if (event.getPointerCount() > 2 && multiScaleDetector != null) {
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            multiScaleDetector.onTouchEvent(cancel);
            cancel.recycle();
            navigationPanning = false;
        }
        if (touchGesture.canTouch()) gestureDetector.onTouchEvent(event);
        // Read the detector's decision after the event; do not create another click timer.
        if (action == MotionEvent.ACTION_DOWN && event.getButtonState() == 0 &&
            sessionViewListener != null && sessionViewListener.onSessionViewCanRightClick()) {
            longPressRing.start(event.getX(), event.getY(), event.getDownTime(),
                                gestureDetector.getPendingLongPressDeadline());
        } else if (action == MotionEvent.ACTION_MOVE && longPressRing.isPending() &&
                   (directScrollStarted || gestureDetector.getPendingLongPressDeadline() == 0)) {
            longPressRing.clear();
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            cancelTouchGestures();
        } else if (action == MotionEvent.ACTION_UP) {
            // Keep the tap detector's double-click window, but end this routing sequence.
            touchGesture.cancel();
            directScroll.reset();
            directLongPress = navigationPanning = false;
            sessionViewListener.onSessionViewEndTouch();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

	// Handle physical touchpad two-finger scroll gesture.
	private void handleTouchpadScroll(MotionEvent event)
	{
		if (event.getActionMasked() != MotionEvent.ACTION_MOVE)
		{
			touchpadScrollX = 0;
			touchpadScrollY = 0;
			return;
		}

		touchpadScrollY += gestureDistance(event, MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE);
		while (Math.abs(touchpadScrollY) >= notchPxY)
		{
			final boolean down = touchpadScrollY > 0;
			touchpadScrollY += down ? -notchPxY : notchPxY;
			sessionViewListener.onSessionViewScroll(down);
		}

		touchpadScrollX += gestureDistance(event, MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE);
		while (Math.abs(touchpadScrollX) >= notchPxX)
		{
			final boolean right = touchpadScrollX > 0;
			touchpadScrollX += right ? -notchPxX : notchPxX;
			sessionViewListener.onSessionViewHScroll(right);
		}
	}

	// Sum batched historical and current sample deltas for a gesture axis.
	private static float gestureDistance(MotionEvent event, int axis)
	{
		float distance = 0;
		for (int i = 0; i < event.getHistorySize(); i++)
			distance += event.getHistoricalAxisValue(axis, 0, i);
		return distance + event.getAxisValue(axis);
	}

	// Handle all physical mouse buttons here; finger taps come via onSingleTapUp.
	@Override public boolean onGenericMotionEvent(MotionEvent event)
	{
		final boolean isPointer = event.isFromSource(InputDevice.SOURCE_CLASS_POINTER);
		if (!isPointer)
			return false;

		final boolean isMouse = event.isFromSource(InputDevice.SOURCE_MOUSE);
		int action = event.getActionMasked();

		if (isMouse && (action == MotionEvent.ACTION_BUTTON_PRESS ||
		                action == MotionEvent.ACTION_BUTTON_RELEASE))
		{
			boolean down = action == MotionEvent.ACTION_BUTTON_PRESS;
			MotionEvent mapped = mapTouchEvent(event);
			int x = (int)mapped.getX();
			int y = (int)mapped.getY();
			mapped.recycle();

			switch (event.getActionButton())
			{
				case MotionEvent.BUTTON_PRIMARY:
					if (down)
						sessionViewListener.onSessionViewBeginTouch();
					sessionViewListener.onSessionViewLeftTouch(x, y, down);
					if (!down)
						sessionViewListener.onSessionViewEndTouch();
					return true;
				case MotionEvent.BUTTON_SECONDARY:
					if (down)
						sessionViewListener.onSessionViewBeginTouch();
					sessionViewListener.onSessionViewRightTouch(x, y, down);
					return true;
				case MotionEvent.BUTTON_TERTIARY:
					sessionViewListener.onSessionViewMiddleTouch(x, y, down);
					return true;
				default:
					return true; // consume unknown buttons silently
			}
		}

		if (action == MotionEvent.ACTION_SCROLL)
		{
			float vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
			float hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
			if (vScroll != 0)
				sessionViewListener.onSessionViewScroll(vScroll > 0);
			if (hScroll != 0)
				sessionViewListener.onSessionViewHScroll(hScroll > 0);
			return true;
		}

		return false;
	}

	public interface SessionViewListener
	{
        boolean onSessionViewImeEdit(int backspaces, String append);
        boolean onSessionViewImeKey(android.view.KeyEvent event);
        boolean onSessionViewDirectTouch(int id, int action, int x, int y);
        void onSessionViewCancelDirectTouch();
		void onSessionViewBeginTouch();

		void onSessionViewEndTouch();

		void onSessionViewLeftTouch(int x, int y, boolean down);

		void onSessionViewMiddleTouch(int x, int y, boolean down);

		void onSessionViewRightTouch(int x, int y, boolean down);

		default boolean onSessionViewCanRightClick() { return false; }

		void onSessionViewMove(int x, int y);

		void onSessionViewMouseMove(int x, int y);

		void onSessionViewScroll(boolean down);

		void onSessionViewHScroll(boolean right);
        void onSessionViewScrollAt(int x, int y, boolean horizontal, boolean positive);
        void onSessionViewPan(int distanceX, int distanceY);
	}

	public void setRemoteCursor(int[] pixels, int width, int height, int hotX, int hotY)
	{
		if (pixels == null || width == 0 || height == 0)
		{
			cursorPixels = null;
			setPointerIcon(PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_NULL));
			return;
		}
		cursorPixels = pixels;
		cursorWidth = width;
		cursorHeight = height;
		cursorHotX = hotX;
		cursorHotY = hotY;
		applyScaledCursor();
	}

	private void applyScaledCursor()
	{
		int scaledWidth = Math.max(1, (int)(cursorWidth * scaleFactor));
		int scaledHeight = Math.max(1, (int)(cursorHeight * scaleFactor));
		Bitmap bm =
		    Bitmap.createBitmap(cursorPixels, cursorWidth, cursorHeight, Bitmap.Config.ARGB_8888);
		Bitmap scaled = Bitmap.createScaledBitmap(bm, scaledWidth, scaledHeight, true);
		PointerIcon icon =
		    PointerIcon.create(scaled, cursorHotX * scaleFactor, cursorHotY * scaleFactor);
		setPointerIcon(icon);
	}

	public void setDefaultCursor()
	{
		setPointerIcon(PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_ARROW));
	}

	private class SessionGestureListener extends GestureDetector.SimpleOnGestureListener
	{

		public boolean onDown(MotionEvent e)
		{
			return true;
		}

		public boolean onUp(MotionEvent e)
		{
			sessionViewListener.onSessionViewEndTouch();
			return true;
		}

        public void onLongPress(MotionEvent e)
        {
            longPressRing.clear();
            if (!touchGesture.canTouch() || directScrollStarted || tapDragging) return;
            MotionEvent mapped = mapTouchEvent(e);
            sessionViewListener.onSessionViewBeginTouch();
            sessionViewListener.onSessionViewRightTouch((int)mapped.getX(), (int)mapped.getY(), true);
            sessionViewListener.onSessionViewRightTouch((int)mapped.getX(), (int)mapped.getY(), false);
            mapped.recycle();
            directLongPress = true;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        }

        public void onLongPressUp(MotionEvent e)
        {
            directLongPress = false;
            sessionViewListener.onSessionViewEndTouch();
        }

        public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY)
        {
            if (!touchGesture.canTouch() || directLongPress) return true;
            if (!directScrollStarted) {
                float dx = e2.getX() - e1.getX(), dy = e2.getY() - e1.getY();
                int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                if (dx * dx + dy * dy <= slop * slop) return true;
                directScrollStarted = true;
                directHorizontal = Math.abs(dx) > Math.abs(dy);
                // Hover the starting point first, so Windows scrolls the intended control.
                int[] target = ScrollTarget.map(e1.getX(), e1.getY(), scaleFactor, width, height);
                if (target == null) { directScrollStarted = false; return true; }
                scrollRemoteX = target[0]; scrollRemoteY = target[1];
            }
            if (!swipeScrollEnabled) return true;
            float travel = directHorizontal ? e2.getX() - directLastX : e2.getY() - directLastY;
            directLastY = e2.getY(); directLastX = e2.getX();
            int notches = directScroll.add(travel, 64f * getResources().getDisplayMetrics().density);
            for (int i = 0; i < Math.abs(notches); i++) {
                // Same direction convention and user inversion setting as the existing two-finger gesture.
                sessionViewListener.onSessionViewScrollAt(scrollRemoteX, scrollRemoteY,
                    directHorizontal, notches > 0);
            }
            return true;
        }

        public boolean onDoubleTap(MotionEvent e) { return true; }

        public boolean onDoubleTapEvent(MotionEvent e) {
            if (!touchGesture.canTouch()) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // Windows tests double clicks in desktop pixels, not Android's tap region.
                    // Use exactly the point sent for the first click, even when zoom magnifies jitter.
                    dragX = firstTapRemoteX;
                    dragY = firstTapRemoteY;
                    tapDragStartX = e.getX();
                    tapDragStartY = e.getY();
                    tapDragMoved = false;
                    sessionViewListener.onSessionViewBeginTouch();
                    tapDragging = true;
                    sessionViewListener.onSessionViewLeftTouch(dragX, dragY, true);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (tapDragging) {
                        float dx = e.getX() - tapDragStartX, dy = e.getY() - tapDragStartY;
                        if (!tapDragMoved && dx * dx + dy * dy <= tapDragSlopSquared) break;
                        tapDragMoved = true;
                        MotionEvent mapped = mapTouchEvent(e);
                        dragX = (int)mapped.getX();
                        dragY = (int)mapped.getY();
                        mapped.recycle();
                        sessionViewListener.onSessionViewMouseMove(dragX, dragY);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (tapDragging && tapDragMoved) {
                        MotionEvent mapped = mapTouchEvent(e);
                        dragX = (int)mapped.getX();
                        dragY = (int)mapped.getY();
                        mapped.recycle();
                    }
                    releaseTapDrag();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    releaseTapDrag();
                    break;
            }
            return true;
        }

		public boolean onSingleTapUp(MotionEvent e)
		{
			// Physical mouse buttons are handled via ACTION_BUTTON_PRESS in onGenericMotionEvent.
			// If buttonState is non-zero this event came from a physical mouse button
			if (e.getButtonState() != 0)
				return false;

			if (!touchGesture.canTouch() || directScrollStarted || directLongPress) return false;

			// Finger touch -> left click. Keep the emitted point for a possible second tap.
			MotionEvent mappedEvent = mapTouchEvent(e);
            firstTapRemoteX = (int)mappedEvent.getX();
            firstTapRemoteY = (int)mappedEvent.getY();
            mappedEvent.recycle();
			sessionViewListener.onSessionViewBeginTouch();
			sessionViewListener.onSessionViewLeftTouch(firstTapRemoteX, firstTapRemoteY, true);
			sessionViewListener.onSessionViewLeftTouch(firstTapRemoteX, firstTapRemoteY, false);
			sessionViewListener.onSessionViewEndTouch();
			return true;
		}
	}

    public void finishImeContext() {
        if (imeConnection != null) {
            imeConnection.finishComposingText();
            drainImeContext();
        }
    }

    public void drainImeContext() {
        if (imeConnection != null) imeConnection.drainCommittedText();
    }

    public void resetImeContext() {
        final int invalidation = imeGeneration.incrementAndGet(); // Reject old edits immediately.
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            post(() -> { if (imeGeneration.get() == invalidation) retireImeConnection(); });
            return;
        }
        retireImeConnection();
    }
    private void retireImeConnection() {
        if (imeConnection != null) {
            imeConnection.closeConnection();
            imeConnection = null;
        }
        imeRestartPending = true;
        restartImeIfNeeded();
    }

    private void restartImeIfNeeded() {
        if (!imeRestartPending || imeDetaching || !isAttachedToWindow() || !hasFocus() || !hasWindowFocus()) return;
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
            getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imeRestartPending = false;
            imm.restartInput(this);
        }
    }

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        if (imeConnection != null) imeConnection.closeConnection();
        RemoteInputConnection.configureEditor(outAttrs);
        imeRestartPending = false;
        final int generation = imeGeneration.incrementAndGet();
        imeConnection = new RemoteInputConnection(this, new RemoteInputConnection.Sink() {
            public boolean edit(int backspaces, String append) {
                return generation == imeGeneration.get() && hasWindowFocus() && sessionViewListener != null && sessionViewListener.onSessionViewImeEdit(backspaces, append);
            }
            public boolean key(android.view.KeyEvent event) {
                return generation == imeGeneration.get() && hasWindowFocus() && sessionViewListener != null && sessionViewListener.onSessionViewImeKey(event);
            }
        });
        return imeConnection;
    }
}

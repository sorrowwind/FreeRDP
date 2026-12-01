/*
   Android Session Activity

   Copyright 2013 Thincast Technologies GmbH, Author: Martin Fleisz
   Copyright 2026 Ibrahim Sevinc <ibrahim.sevinc.mail@gmail.com>

   This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
   If a copy of the MPL was not distributed with this file, You can obtain one at
   http://mozilla.org/MPL/2.0/.
 */

package com.freerdp.freerdpcore.presentation;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;

import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver.OnGlobalLayoutListener;
import android.view.RoundedCorner;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toast;

import com.freerdp.freerdpcore.R;
import com.freerdp.freerdpcore.application.GlobalApp;
import com.freerdp.freerdpcore.application.SessionState;
import com.freerdp.freerdpcore.domain.BookmarkBase;
import com.freerdp.freerdpcore.domain.ConnectionReference;
import com.freerdp.freerdpcore.services.LibFreeRDP;
import com.freerdp.freerdpcore.utils.ClipboardManagerProxy;

public class SessionActivity extends AppCompatActivity
    implements LibFreeRDP.UIEventListener, ClipboardManagerProxy.OnClipboardChangedListener
{
	public static final String PARAM_CONNECTION_REFERENCE = "conRef";
	public static final String PARAM_INSTANCE = "instance";
	private static final String TAG = "FreeRDP.SessionActivity";
	static volatile SessionActivity activeSession;
	private Bitmap bitmap;
    private final Object bitmapWriteLock = new Object();
    private androidx.appcompat.app.AlertDialog bottomPreviewDialog;
    private androidx.appcompat.app.AlertDialog disconnectDialog;
	private SessionState session;
	private SessionView sessionView;
	private TouchPointerView touchPointerView;

	private static final int REFRESH_SESSIONVIEW = 1;
	private static final int DISPLAY_TOAST = 2;
	private static final int GRAPHICS_CHANGED = 6;
	private static final int POINTER_SET = 7;
	private static final int REQUEST_MEDIA_PERMISSIONS = 100;

	private RailWindowManager railManager;

	private final Handler uiHandler = new Handler(Looper.getMainLooper()) {
		@Override public void handleMessage(Message msg)
		{
			switch (msg.what)
			{
				case GRAPHICS_CHANGED:
				{
					sessionView.onSurfaceChange(session);
					scrollView.requestLayout();
					break;
				}
				case REFRESH_SESSIONVIEW:
				{
					sessionView.invalidateRegion();
					break;
				}
				case DISPLAY_TOAST:
				{
					Toast errorToast = Toast.makeText(getApplicationContext(), msg.obj.toString(),
					                                  Toast.LENGTH_LONG);
					errorToast.show();
					break;
				}
				case POINTER_SET:
				{
					Bundle data = msg.getData();
					if (data != null && data.containsKey("pixels"))
					{
						int[] pixels = data.getIntArray("pixels");
						int width = data.getInt("width");
						int height = data.getInt("height");
						int hotX = data.getInt("hotX");
						int hotY = data.getInt("hotY");
						sessionView.setRemoteCursor(pixels, width, height, hotX, hotY);
						if (touchPointerView != null)
							touchPointerView.setRemoteCursor(pixels, width, height, hotX, hotY);
					}
					else
					{
						sessionView.setRemoteCursor(null, 0, 0, 0, 0);
						if (touchPointerView != null)
							touchPointerView.setRemoteCursor(null, 0, 0, 0, 0);
					}
					break;
				}
			}
		}
	};

	private int screen_width;
	private int screen_height;
	private boolean imeViewportActive;
	private boolean keyPanelReservesViewport;
    private boolean keyPanelOverlaysViewport;
    private KeyboardPanelDock.Edge keyPanelEdge = KeyboardPanelDock.Edge.BOTTOM;
	private boolean displayConnected = false;
	private int lastMonitorWidth;
	private int lastMonitorHeight;
	private int monitorRetries;
	private final Runnable updateMonitorLayout = this::applyMonitorLayout;

	private void applyMonitorLayout()
	{
		if (!displayConnected || session == null || session.getBookmark() == null)
			return;
		BookmarkBase.ScreenSettings settings = session.getBookmark().getActiveScreenSettings();
		if (!settings.isAutomatic() && !settings.isFitScreen())
			return; // Never override a deliberately fixed desktop resolution.
		if (screen_width < 200 || screen_height < 200 ||
		    (screen_width == lastMonitorWidth && screen_height == lastMonitorHeight))
			return;
		if (LibFreeRDP.sendMonitorLayout(session.getInstance(), screen_width, screen_height))
		{
			lastMonitorWidth = screen_width;
			lastMonitorHeight = screen_height;
		}
		else if (monitorRetries++ < 3)
		{
			// The display channel may become ready shortly after the session connects.
			scheduleMonitorRetry();
		}
	}

	private final Runnable retryMonitorLayout = this::applyMonitorLayout;

	private void scheduleMonitorRetry()
	{
		uiHandler.postDelayed(retryMonitorLayout, 500);
	}

	private void scheduleMonitorLayout()
	{
		monitorRetries = 0;
		uiHandler.removeCallbacks(retryMonitorLayout);
		uiHandler.removeCallbacks(updateMonitorLayout);
		uiHandler.postDelayed(updateMonitorLayout, 200);
	}

	private BookmarkBase pendingConnectBookmark = null;
	private boolean connectCancelledByUser = false;
	private boolean sessionRunning = false;
	private long backPressedTime = 0;

	private SessionViewModel sessionViewModel;
	private ScrollView2D scrollView;
	private ClipboardManagerProxy mClipboardManager;
	private SessionInputManager inputManager;
	private SessionDialogs dialogs;

	private FloatingToolbar floatingToolbar;

	void hideSystemBars()
	{
		boolean hideStatusBar = ApplicationSettingsActivity.getHideStatusBar(this);
		boolean hideNavBar = ApplicationSettingsActivity.getHideNavigationBar(this);

		if (inputManager != null && inputManager.isSoftInputActive())
		{
			// out of immersive mode while the IME is up, so the back gesture works right away
			hideNavBar = false;
		}

		WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

		if (getSupportActionBar() != null)
			getSupportActionBar().hide();

		WindowInsetsControllerCompat controller =
		    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
		controller.setAppearanceLightStatusBars(false);
		controller.setAppearanceLightNavigationBars(false);

		getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
		getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
			getWindow().setNavigationBarContrastEnforced(false);

		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
		{
			int toHide = 0;
			int toShow = 0;
			if (hideStatusBar)
				toHide |= WindowInsetsCompat.Type.statusBars();
			else
				toShow |= WindowInsetsCompat.Type.statusBars();

			if (hideNavBar)
				toHide |= WindowInsetsCompat.Type.navigationBars();
			else
				toShow |= WindowInsetsCompat.Type.navigationBars();

			if (toHide != 0)
			{
				// whatever stays hidden keeps immersive behaviour; BEHAVIOR_DEFAULT would let any
				// tap on the session pull the bar back in
				controller.setSystemBarsBehavior(
				    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
				controller.hide(toHide);
			}

			if (toShow != 0)
			{
				controller.show(toShow);
			}
		}
		else
		{
			// API 29: layout flags must be set explicitly to keep drawing behind system bars.
			int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
			            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
			if (hideStatusBar)
				flags |= View.SYSTEM_UI_FLAG_FULLSCREEN;
			if (hideNavBar)
				flags |= View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
			if ((flags & (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)) !=
			    0)
				flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

			getWindow().getDecorView().setSystemUiVisibility(flags);
		}

		WindowManager.LayoutParams lp = getWindow().getAttributes();
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
			lp.layoutInDisplayCutoutMode =
			    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
		else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
			lp.layoutInDisplayCutoutMode =
			    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
		getWindow().setAttributes(lp);
	}

	@Override public void onCreate(Bundle savedInstanceState)
	{
		super.onCreate(savedInstanceState);

		hideSystemBars();

		this.setContentView(R.layout.session);

		Log.v(TAG, "Session.onCreate");

		// ATTENTION: We use the onGlobalLayout notification to start our
		// session.
		// This is because only then we can know the exact size of our session
		// when using fit screen
		// accounting for any status bars etc. that Android might throws on us.
		// A bit weird looking
		// but this is the only way ...
		final View activityRootView = findViewById(R.id.session_root_view);
		activityRootView.setFitsSystemWindows(false);
		ViewCompat.setOnApplyWindowInsetsListener(activityRootView,
		                                          (v, insets) -> onWindowInsetsChanged(v, insets));
        activityRootView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (keyPanelEdge.side() && right - left != oldRight - oldLeft)
                ViewCompat.requestApplyInsets(v);
        });
		activityRootView.getViewTreeObserver().addOnGlobalLayoutListener(
		    new OnGlobalLayoutListener() {
			    @Override public void onGlobalLayout()
			    {
				    int previousWidth = screen_width;
				    int previousHeight = screen_height;
				    screen_width = scrollView.getWidth() - scrollView.getPaddingLeft() -
				                   scrollView.getPaddingRight();
				    screen_height = scrollView.getHeight() - scrollView.getPaddingTop() -
				                    scrollView.getPaddingBottom();

				    if (screen_width <= 0 || screen_height <= 0)
					    return;
				    if (inputManager != null)
					    inputManager.setScreenSize(screen_width, screen_height);
				    sessionView.setViewport(screen_width, screen_height,
				        imeViewportActive || keyPanelReservesViewport);
				    if (screen_width != previousWidth || screen_height != previousHeight)
					    scheduleMonitorLayout();

				    // start session
				    if (!sessionRunning && getIntent() != null)
				    {
					    processIntent(getIntent());
					    sessionRunning = true;
				    }
			    }
		    });

		sessionView = findViewById(R.id.sessionView);
		sessionView.requestFocus();

		touchPointerView = findViewById(R.id.touchPointerView);

		floatingToolbar = new FloatingToolbar(this, new FloatingToolbar.Listener() {
			@Override public void onToggleTouchPointer()
			{
				if (inputManager != null) {
                    sessionView.cancelTouchGestures();
                    inputManager.toggleTouchPointer();
                    floatingToolbar.setDirectTouchEnabled(false);
                }
			}
            @Override public void onMediaPanelOpened() {
                sessionView.finishImeContext();
                sessionView.resetImeContext();
                sessionView.cancelTouchGestures();
            }
            @Override public void onMediaKey(int virtualKeyCode) {
                if (inputManager != null) inputManager.onRemoteMediaKey(virtualKeyCode);
            }
            @Override public void onRequestDisconnect() {
                showDisconnectConfirmation();
            }
            @Override public void onToggleDirectTouch() {
                if (inputManager == null) return;
                boolean enabled = !sessionView.isDirectTouchEnabled();
                if (!inputManager.setDirectTouchEnabled(enabled)) {
                    android.widget.Toast.makeText(SessionActivity.this, R.string.ah_direct_touch_unavailable,
                        android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                floatingToolbar.setDirectTouchEnabled(enabled);
                android.widget.Toast.makeText(SessionActivity.this,
                    enabled ? R.string.ah_direct_touch_enabled_hint : R.string.ah_direct_touch_disabled_hint,
                    android.widget.Toast.LENGTH_LONG).show();
            }
            @Override public void onToggleSwipeScroll() {
                boolean enabled = !sessionView.isSwipeScrollEnabled();
                sessionView.setSwipeScrollEnabled(enabled);
                floatingToolbar.setSwipeScrollEnabled(enabled);
                android.widget.Toast.makeText(SessionActivity.this,
                    enabled ? R.string.ah_swipe_enabled_hint : R.string.ah_swipe_disabled_hint,
                    android.widget.Toast.LENGTH_SHORT).show();
            }
			@Override public void onToggleKeyboard()
			{
				if (inputManager != null)
					inputManager.toggleKeyboard();
			}
		});

		ExtendedKeyboardView keyboard = findViewById(R.id.extended_keyboard);
        floatingToolbar.bindExtraKeysShortcut(this, () -> {
            if (!keyPanelOverlaysViewport || inputManager == null) return false;
            inputManager.toggleExtraKeysOnly();
            return true;
        });

		scrollView = findViewById(R.id.sessionScrollView);
        scrollView.setTouchPanningEnabled(false);
		scrollView.setScrollViewListener(null);
		railManager = new RailWindowManager(this, findViewById(R.id.railContainer), sessionView);
		sessionViewModel = new ViewModelProvider(this).get(SessionViewModel.class);
		sessionViewModel.getState().observe(this, this::onConnectionStateChanged);

		dialogs = new SessionDialogs(this, new SessionDialogs.OnUserCancelListener() {
			@Override public void onUserCancel()
			{
				connectCancelledByUser = true;
			}
		});

		// Wire up the input manager (instance is attached later in bindSession()).
		inputManager =
		    new SessionInputManager(this, scrollView, sessionView, touchPointerView, keyboard);
		sessionView.setSessionViewListener(inputManager);
		touchPointerView.setTouchPointerListener(inputManager);
		sessionView.setScaleGestureDetector(
		    new ScaleGestureDetector(this, inputManager.getPinchZoomListener()));

		mClipboardManager = ClipboardManagerProxy.getClipboardManager(this);
		mClipboardManager.addClipboardChangedListener(this);

		getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
			@Override public void handleOnBackPressed()
			{
				handleBackPressed();
			}
		});

		hideSystemBars();
	}

	@Override public void onWindowFocusChanged(boolean hasFocus)
	{
		super.onWindowFocusChanged(hasFocus);
		if (hasFocus)
		{
			hideSystemBars();
			mClipboardManager.getPrimaryClipManually();
		}
	}


	@Override protected void onStart()
	{
		super.onStart();
		Log.v(TAG, "Session.onStart");
		if (session != null)
			LibFreeRDP.setForeground(session.getInstance(), true);
	}

	@Override protected void onRestart()
	{
		super.onRestart();
		Log.v(TAG, "Session.onRestart");
	}

	@Override protected void onResume()
	{
		super.onResume();
		Log.v(TAG, "Session.onResume");
		activeSession = this;
        keyPanelEdge = ApplicationSettingsActivity.getKeyPanelEdge(this);
        keyPanelOverlaysViewport = ApplicationSettingsActivity.getKeyPanelOverlay(this);
        if (inputManager != null)
            inputManager.setKeyPanelOverlay(keyPanelOverlaysViewport,
                ApplicationSettingsActivity.getKeyPanelOverlayOpacity(this));
        if (floatingToolbar != null)
            floatingToolbar.setExtraKeysShortcutEnabled(this, keyPanelOverlaysViewport);
        View rootView = findViewById(R.id.session_root_view);
        if (rootView != null) ViewCompat.requestApplyInsets(rootView);
        if (displayConnected && session != null)
            SessionKeepAliveService.register(this, session.getInstance(), notificationComputerName(),
                this::disconnectFromNotification);
	}

	@Override protected void onPause()
	{
		super.onPause();
		Log.v(TAG, "Session.onPause");
        dismissDisconnectConfirmation();
        if (floatingToolbar != null) floatingToolbar.dismissMediaPanel();
        sessionView.cancelTouchGestures();
		if (activeSession == this)
			activeSession = null;
		// hide any visible keyboards
		inputManager.hideKeyboards();
	}

	@Override protected void onStop()
	{
		super.onStop();
		Log.v(TAG, "Session.onStop");
		if (session != null)
			LibFreeRDP.setForeground(session.getInstance(), false);
	}

	@Override protected void onDestroy()
	{
        dismissDisconnectConfirmation();
        if (bottomPreviewDialog != null) bottomPreviewDialog.dismiss();
        if (session != null) SessionKeepAliveService.unregister(this, session.getInstance());
		if (connectThread != null)
		{
			connectThread.interrupt();
		}
		displayConnected = false;
		uiHandler.removeCallbacks(retryMonitorLayout);
		uiHandler.removeCallbacks(updateMonitorLayout);
		super.onDestroy();
		Log.v(TAG, "Session.onDestroy");

		// Cancel running disconnect timers.
		GlobalApp.cancelDisconnectTimer();

		// Disconnect only this activity's session.
		if (session != null)
			LibFreeRDP.disconnect(session.getInstance());

		// unregister freerdp session listener
		sessionViewModel.unregister();

		// remove clipboard listener
		mClipboardManager.removeClipboardboardChangedListener(this);

		// free session
		GlobalApp.freeSession(session.getInstance());

		session = null;
	}

	@Override public void onConfigurationChanged(Configuration newConfig)
	{
		super.onConfigurationChanged(newConfig);
        sessionView.cancelTouchGestures();

		hideSystemBars();

		// Resize from the measured viewport in onGlobalLayout, not stale pre-rotation values.
		scrollView.requestLayout();
	}

	private WindowInsetsCompat onWindowInsetsChanged(View rootView, WindowInsetsCompat windowInsets)
	{
		boolean fitSafeArea = ApplicationSettingsActivity.getFitRoundedCorners(this);
		boolean hideStatusBar = ApplicationSettingsActivity.getHideStatusBar(this);
		boolean hideNavBar = ApplicationSettingsActivity.getHideNavigationBar(this);

		int insetsTop = windowInsets
		                    .getInsets(WindowInsetsCompat.Type.statusBars() |
		                               WindowInsetsCompat.Type.displayCutout())
		                    .top;
		// Reserve the IME on the always-visible root, not on a keyboard child that
		// can be GONE. This also constrains the touch overlay to the visible desktop.
		boolean imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime());
		int imeBottom = KeyboardViewport.dockedBottom(
		    windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
		    windowInsets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars()).bottom);
		imeViewportActive = imeBottom > 0;
		rootView.setPadding(0, hideStatusBar ? 0 : insetsTop, 0, imeBottom);
		Insets navInsets = hideNavBar
		                       ? Insets.NONE
		                       : windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
		if (floatingToolbar != null)
			floatingToolbar.setInsets(navInsets.left, hideStatusBar ? 0 : insetsTop,
			                          navInsets.right, Math.max(navInsets.bottom, imeBottom));

		int safeLeft = 0, safeTop = 0, safeRight = 0, safeBottom = 0;
		if (fitSafeArea && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
		{
			WindowInsets platformInsets = windowInsets.toWindowInsets();
			if (platformInsets != null)
			{
				boolean landscape = getResources().getConfiguration().orientation ==
				                    Configuration.ORIENTATION_LANDSCAPE;

				int radTL = cornerRadius(platformInsets, RoundedCorner.POSITION_TOP_LEFT);
				int radBL = cornerRadius(platformInsets, RoundedCorner.POSITION_BOTTOM_LEFT);
				int radTR = cornerRadius(platformInsets, RoundedCorner.POSITION_TOP_RIGHT);
				int radBR = cornerRadius(platformInsets, RoundedCorner.POSITION_BOTTOM_RIGHT);

				if (landscape)
				{
					safeLeft = Math.max(0, Math.max(radTL, radBL) - rootView.getPaddingLeft());
					safeRight = Math.max(0, Math.max(radTR, radBR) - rootView.getPaddingRight());
				}
				else
				{
					safeTop = Math.max(0, Math.max(radTL, radTR) - rootView.getPaddingTop());
					safeBottom = Math.max(0, Math.max(radBL, radBR) - rootView.getPaddingBottom());
				}
			}
		}

		// the only reliable account of whether the IME is really on screen: it lets the input
		// manager tell an external dismissal from a show request that has not animated in yet
		if (inputManager != null)
			inputManager.onImeVisibilityChanged(imeVisible);

        ExtendedKeyboardView extKeyboard = findViewById(R.id.extended_keyboard);
        int left = Math.max(safeLeft, navInsets.left);
        int right = Math.max(safeRight, navInsets.right);
        int bottom = imeBottom > 0 ? 0 : Math.max(safeBottom, navInsets.bottom);
        boolean visible = extKeyboard != null && extKeyboard.getVisibility() == View.VISIBLE;
        keyPanelReservesViewport = KeyboardPanelDock.reserves(keyPanelEdge, visible,
            visible && extKeyboard.isExpanded(), imeBottom, keyPanelOverlaysViewport);
        if (extKeyboard != null) {
            extKeyboard.setSideDocked(keyPanelEdge.side());
            int sideWidth = KeyboardPanelDock.railWidth(rootView.getWidth() - left - right,
                                                         getResources().getDisplayMetrics().density);
            KeyboardPanelDock.positionPanel(extKeyboard, keyPanelEdge, sideWidth, left, safeTop,
                                             right, bottom, keyPanelOverlaysViewport);
            extKeyboard.setInsets(keyPanelEdge.side() ? 0 : left, keyPanelEdge.side() ? 0 : right,
                keyPanelEdge == KeyboardPanelDock.Edge.BOTTOM ? bottom : 0);
        }
        KeyboardPanelDock.positionDesktop(scrollView, R.id.extended_keyboard, keyPanelEdge,
                                          keyPanelReservesViewport);
        // Do not count a safe edge twice when the dock already occupies that edge.
        scrollView.setPadding(
            keyPanelReservesViewport && keyPanelEdge == KeyboardPanelDock.Edge.LEFT ? 0 : left,
            keyPanelReservesViewport && keyPanelEdge == KeyboardPanelDock.Edge.TOP ? 0 : safeTop,
            keyPanelReservesViewport && keyPanelEdge == KeyboardPanelDock.Edge.RIGHT ? 0 : right,
            keyPanelReservesViewport && keyPanelEdge == KeyboardPanelDock.Edge.BOTTOM ? 0 : bottom);

		return WindowInsetsCompat.CONSUMED;
	}

	@RequiresApi(Build.VERSION_CODES.S)
	private static int cornerRadius(WindowInsets insets, int position)
	{
		RoundedCorner corner = insets.getRoundedCorner(position);
		return (corner != null) ? corner.getRadius() : 0;
	}

	private void processIntent(Intent intent)
	{
		// get either session instance or create one from a bookmark/uri
		Bundle bundle = intent.getExtras();
		Uri openUri = intent.getData();
		if (openUri != null)
		{
			// Launched from URI, e.g:
			// freerdp://user@ip:port/connect?sound=&rfx=&p=password&clipboard=%2b&themes=-
			connect(openUri);
		}
		else if (bundle.containsKey(PARAM_INSTANCE))
		{
			int inst = bundle.getInt(PARAM_INSTANCE);
			session = GlobalApp.getSession(inst);
			synchronized (bitmapWriteLock) { bitmap = session.getSurface().getBitmap(); }
			displayConnected = true;
			bindSession();
			scheduleMonitorLayout();
		}
		else if (bundle.containsKey(PARAM_CONNECTION_REFERENCE))
		{
			String refStr = bundle.getString(PARAM_CONNECTION_REFERENCE);
			if (ConnectionReference.isHostnameReference(refStr))
			{
				BookmarkBase bookmark = new BookmarkBase();
				bookmark.setHostname(ConnectionReference.getHostname(refStr));
				connect(bookmark);
			}
			else if (ConnectionReference.isBookmarkReference(refStr))
			{
				sessionViewModel.loadBookmarkById(ConnectionReference.getBookmarkId(refStr),
				                                  bookmark -> {
					                                  if (bookmark != null)
						                                  connect(bookmark);
					                                  else
						                                  closeSessionActivity(RESULT_CANCELED);
				                                  });
			}
			else
			{
				closeSessionActivity(RESULT_CANCELED);
			}
		}
		else
		{
			// no session found - exit
			closeSessionActivity(RESULT_CANCELED);
		}
	}

	private void connect(BookmarkBase bookmark)
	{
		session = GlobalApp.createSession(bookmark, getApplicationContext());

		BookmarkBase.ScreenSettings screenSettings =
		    session.getBookmark().getActiveScreenSettings();
		Log.v(TAG, "Screen Resolution: " + screenSettings.getResolutionString());
		if (screenSettings.isAutomatic())
		{
			// Instead of enforcing obsolete ratios based on screen categories,
			// directly map to actual device metrics without arbitrary multi-scaling.
			screenSettings.setHeight(screen_height);
			screenSettings.setWidth(screen_width);
		}
		if (screenSettings.isFitScreen())
		{
			screenSettings.setHeight(screen_height);
			screenSettings.setWidth(screen_width);
		}

		// RECORD_AUDIO / CAMERA: only if the matching redirect is enabled.
		java.util.ArrayList<String> needed = new java.util.ArrayList<>();
		if (bookmark.getAdvancedSettings().getRedirectMicrophone() &&
		    checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
		        PackageManager.PERMISSION_GRANTED)
			needed.add(Manifest.permission.RECORD_AUDIO);
		if (bookmark.getAdvancedSettings().getRedirectCamera() &&
		    checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
			needed.add(Manifest.permission.CAMERA);

		if (!needed.isEmpty())
		{
			pendingConnectBookmark = bookmark;
			requestPermissions(needed.toArray(new String[0]), REQUEST_MEDIA_PERMISSIONS);
			return;
		}

		connectWithTitle(bookmark.getLabel());
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
	                                       @NonNull int[] grantResults)
	{
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode == REQUEST_MEDIA_PERMISSIONS && pendingConnectBookmark != null)
		{
			BookmarkBase bookmark = pendingConnectBookmark;
			pendingConnectBookmark = null;
			connectWithTitle(bookmark.getLabel());
		}
	}

	private void connect(Uri openUri)
	{
		session = GlobalApp.createSession(openUri, getApplicationContext());

		connectWithTitle(openUri.getAuthority());
	}

	static class ConnectThread extends Thread
	{
		private final SessionState runnableSession;
		private final Context context;

		public ConnectThread(@NonNull Context context, @NonNull SessionState session)
		{
			this.context = context;
			runnableSession = session;
		}

		public void run()
		{
			runnableSession.connect(context.getApplicationContext());
		}
	}

	private ConnectThread connectThread = null;

	private void connectWithTitle(String title)
	{
		session.setUIEventListener(this);

		sessionViewModel.register(session.getInstance());

		dialogs.showProgress(title, () -> {
			connectCancelledByUser = true;
			LibFreeRDP.cancelConnection(session.getInstance());
		});

		connectThread = new ConnectThread(getApplicationContext(), session);
		connectThread.start();
	}

	// binds the current session to the activity by wiring it up with the
	// sessionView and updating all internal objects accordingly
	private void bindSession()
	{
		Log.v(TAG, "bindSession called");
		session.setUIEventListener(this);
		sessionView.onSurfaceChange(session);
		scrollView.requestLayout();

		Bitmap surface = session.getSurface() != null ? session.getSurface().getBitmap() : null;
		inputManager.attachSession(session.getInstance(), surface);
		inputManager.setScreenSize(screen_width, screen_height);
		hideSystemBars();
		View rootView = findViewById(R.id.session_root_view);
		if (rootView != null)
			ViewCompat.requestApplyInsets(rootView);
	}

	private void closeSessionActivity(int resultCode)
	{
		// Go back to home activity (and send intent data back to home)
		setResult(resultCode, getIntent());
		finish();
	}

	public void handleBackPressed()
	{
        if (disconnectDialog != null) { dismissDisconnectConfirmation(); return; }
        if (bottomPreviewDialog != null) { bottomPreviewDialog.dismiss(); return; }
        if (touchPointerView != null && touchPointerView.dismissCommandWheel()) return;
		// hide keyboards (if any visible) or send alt+f4 to the session
		if (inputManager != null)
		{
			if (inputManager.handleKeyboardBack())
				return;
			if (inputManager.handleBackAsAltF4())
				return;
		}
		if (System.currentTimeMillis() - backPressedTime < 2000)
		{
			connectCancelledByUser = true;
			LibFreeRDP.disconnect(session.getInstance());
		}
		else
		{
			backPressedTime = System.currentTimeMillis();
			Toast.makeText(this, R.string.session_double_back_to_exit, Toast.LENGTH_SHORT).show();
		}
	}

	@Override public boolean onKeyLongPress(int keyCode, KeyEvent event)
	{
        if (bottomPreviewDialog != null) return true;
		if (inputManager.onAndroidKeyLongPress(keyCode))
			return true;
		return super.onKeyLongPress(keyCode, event);
	}

	boolean handleKeyEvent(KeyEvent event)
	{
        if (bottomPreviewDialog != null) return true;
		return inputManager != null && inputManager.onAndroidKeyEvent(event);
	}

	// android keyboard input handling
	// We always use the unicode value to process input from the android
	// keyboard except if key modifiers
	// (like Win, Alt, Ctrl) are activated. In this case we will send the
	// virtual key code to allow key
	// combinations (like Win + E to open the explorer).
	@Override public boolean onKeyDown(int keycode, KeyEvent event)
	{
        if (bottomPreviewDialog != null) return true;
		if (keycode == KeyEvent.KEYCODE_BACK)
			return super.onKeyDown(keycode, event);
		return inputManager.onAndroidKeyEvent(event);
	}

	@Override public boolean onKeyUp(int keycode, KeyEvent event)
	{
        if (bottomPreviewDialog != null) return true;
		if (keycode == KeyEvent.KEYCODE_BACK)
			return super.onKeyUp(keycode, event);
		return inputManager.onAndroidKeyEvent(event);
	}

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (bottomPreviewDialog != null) return true;
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (bottomPreviewDialog != null) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    static int bottomPreviewHeight(int width, int height) {
        if (width <= 0 || height <= 0 || width > 65535 || height > 65535) return 0;
        int rows = Math.min(height, 128);
        return (long)width * rows * 4 <= 8L * 1024 * 1024 ? rows : 0;
    }

    private Bitmap freezeBottomPreview() {
        synchronized (bitmapWriteLock) {
            Bitmap source = bitmap;
            if (source == null || source.isRecycled()) return null;
            int width = source.getWidth(), height = source.getHeight();
            int rows = bottomPreviewHeight(width, height);
            if (rows == 0) return null;
            // Always allocate an independent pixel buffer; a cropped createBitmap may alias source.
            Bitmap frozen = Bitmap.createBitmap(width, rows, Config.ARGB_8888);
            try {
                android.graphics.Canvas canvas = new android.graphics.Canvas(frozen);
                canvas.drawBitmap(source, new Rect(0, height - rows, width, height),
                    new Rect(0, 0, width, rows), null);
                return frozen;
            } catch (RuntimeException | OutOfMemoryError error) {
                frozen.recycle();
                throw error;
            }
        }
    }

    private void showBottomPreview() {
        if (bottomPreviewDialog != null || isFinishing() || isDestroyed()) return;
        Bitmap frozen = null;
        android.widget.ImageView preview = null;
        try {
            // Capture before focus/insets change. Do not hide keyboard, resize or reconnect.
            frozen = freezeBottomPreview();
            if (frozen == null) {
                Toast.makeText(this, R.string.ah_bottom_preview_unavailable, Toast.LENGTH_LONG).show();
                return;
            }
            sessionView.cancelTouchGestures();
            if (inputManager != null) inputManager.cancelPendingEvents();
            final Bitmap sample = frozen;
            final android.widget.ImageView image = new android.widget.ImageView(this);
            preview = image;
            image.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            image.setImageBitmap(sample);
            image.setContentDescription(getString(R.string.ah_bottom_preview_image));
            image.setOnTouchListener((v, event) -> true);
            image.setOnGenericMotionListener((v, event) -> true);
            int padding = (int)(16 * getResources().getDisplayMetrics().density + 0.5f);
            android.widget.LinearLayout content = new android.widget.LinearLayout(this);
            content.setOrientation(android.widget.LinearLayout.VERTICAL);
            content.setPadding(padding, padding / 2, padding, 0);
            android.widget.TextView explanation = new android.widget.TextView(this);
            explanation.setText(R.string.ah_bottom_preview_info);
            content.addView(explanation);
            content.addView(image, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, padding * 8));
            androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.ah_bottom_preview_title).setView(content)
                .setPositiveButton(R.string.ah_bottom_preview_close, (d, which) -> d.dismiss()).create();
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(d -> {
                image.setImageDrawable(null);
                if (!sample.isRecycled()) sample.recycle();
                if (bottomPreviewDialog == dialog) bottomPreviewDialog = null;
            });
            dialog.setOnKeyListener((d, code, event) -> {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    if (event.getAction() == KeyEvent.ACTION_UP) dialog.dismiss();
                    return true;
                }
                return false; // Local focus/Close navigation only, not SessionActivity.
            });
            if (dialog.getWindow() != null) {
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            }
            bottomPreviewDialog = dialog;
            dialog.show();
        } catch (RuntimeException | OutOfMemoryError error) {
            if (bottomPreviewDialog != null) bottomPreviewDialog.dismiss();
            bottomPreviewDialog = null;
            if (preview != null) preview.setImageDrawable(null);
            if (frozen != null && !frozen.isRecycled()) frozen.recycle();
            Toast.makeText(this, R.string.ah_bottom_preview_unavailable, Toast.LENGTH_LONG).show();
        }
    }

	// onKeyMultiple is called for input of some special characters like umlauts
	// and some symbol characters
	@Override public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event)
	{
        if (bottomPreviewDialog != null) return true;
		return inputManager.onAndroidKeyEvent(event);
	}

	// ****************************************************************************
	// KeyboardMapper.KeyProcessingListener — delegated to SessionInputManager

	// ****************************************************************************
	// LibFreeRDP UI event listener implementation
	@Override public void OnSettingsChanged(int width, int height, int bpp)
	{
        synchronized (bitmapWriteLock) {

		if (bpp > 16)
			bitmap = Bitmap.createBitmap(width, height, Config.ARGB_8888);
		else
			bitmap = Bitmap.createBitmap(width, height, Config.RGB_565);

		com.freerdp.freerdpcore.utils.ResizeDiagnostics.surface(session.getInstance(), bitmap, width, height);
		session.setSurface(new BitmapDrawable(getResources(), bitmap));

		if (inputManager != null)
			inputManager.setBitmap(bitmap);

        }

		if (session.getBookmark() == null)
		{
			// Return immediately if we launch from URI
			return;
		}
		// check this settings and initial settings - if they are not equal the
		// server doesn't support our settings
		// FIXME: the additional check (settings.getWidth() != width + 1) is for
		// the RDVH bug fix to avoid accidental notifications
		// (refer to android_freerdp.c for more info on this problem)
		BookmarkBase.ScreenSettings settings = session.getBookmark().getActiveScreenSettings();
		if ((settings.getWidth() != width && settings.getWidth() != width + 1) ||
		    settings.getHeight() != height || settings.getColors() != bpp)
			uiHandler.sendMessage(Message.obtain(
			    null, DISPLAY_TOAST, getResources().getText(R.string.info_capabilities_changed)));
	}

	@Override public void OnGraphicsUpdate(int x, int y, int width, int height)
	{
        long copyStarted = System.nanoTime();
        Bitmap copiedBitmap;
        boolean copied;
        synchronized (bitmapWriteLock) {
            copiedBitmap = bitmap;
            if (session == null || copiedBitmap == null || copiedBitmap.isRecycled()) return;
            copied = LibFreeRDP.updateGraphics(session.getInstance(), copiedBitmap, x, y, width, height);
        }
        long copyNanos = System.nanoTime() - copyStarted;
        com.freerdp.freerdpcore.utils.ResizeDiagnostics.copy(session.getInstance(), copiedBitmap,
            copied, x, y, width, height);
        boolean needsMessage = sessionView.addInvalidRegion(new Rect(x, y, x + width, y + height),
                                                           copyNanos);

		/*
		 * since sessionView can only be modified from the UI thread any
		 * modifications to it need to be scheduled
		 */

		if (needsMessage) uiHandler.sendEmptyMessage(REFRESH_SESSIONVIEW);
	}

	@Override public void OnReconnecting()
	{
        sessionView.resetImeContext();
		railManager.onSessionEnd();
		uiHandler.sendMessage(Message.obtain(null, DISPLAY_TOAST,
		                                     getResources().getText(R.string.info_reconnecting)));
	}

    static boolean canReuseResizeSurface(Bitmap current, int width, int height, int bpp) {
        return current != null && !current.isRecycled() && current.isMutable()
            && current.getWidth() == width && current.getHeight() == height
            && current.getConfig() == (bpp > 16 ? Config.ARGB_8888 : Config.RGB_565);
    }

    static Bitmap createResizedSurface(Bitmap previous, int width, int height, int bpp) {
        Bitmap replacement = Bitmap.createBitmap(width, height,
            bpp > 16 ? Config.ARGB_8888 : Config.RGB_565);
        if (previous != null && !previous.isRecycled()) {
            // Do not publish a zero-filled surface while waiting for the first repaint.
            // Allocate independently: the previous frame may still be in the UI display list.
            android.graphics.Canvas canvas = new android.graphics.Canvas(replacement);
            canvas.drawBitmap(previous,
                new Rect(0, 0, previous.getWidth(), previous.getHeight()),
                new Rect(0, 0, width, height), null);
        }
        return replacement;
    }

	@Override public void OnGraphicsResize(int width, int height, int bpp)
	{
        synchronized (bitmapWriteLock) {
        // Protocol resize/DPI negotiation and native repaint still run. A repeated
        // geometry notification does not require replacing the same Java surface,
        // cancelling gestures or relaying out the view. New sessions use OnSettingsChanged.
        if (canReuseResizeSurface(bitmap, width, height, bpp) && session != null
            && session.getSurface() != null && session.getSurface().getBitmap() == bitmap) {
            com.freerdp.freerdpcore.utils.ResizeDiagnostics.surface(session.getInstance(), bitmap, width, height);
            return;
        }
        // Keep a provisional image during the server's resize/repaint gap.
        // The same lock serializes this copy with JNI writes and bitmap replacement.
        // Protocol updates continue to overwrite the new bitmap normally.
        bitmap = createResizedSurface(bitmap, width, height, bpp);
		com.freerdp.freerdpcore.utils.ResizeDiagnostics.surface(session.getInstance(), bitmap, width, height);
		session.setSurface(new BitmapDrawable(getResources(), bitmap));

		if (inputManager != null)
			inputManager.setBitmap(bitmap);

        }

		/*
		 * since sessionView can only be modified from the UI thread any
		 * modifications to it need to be scheduled
		 */
		uiHandler.sendEmptyMessage(GRAPHICS_CHANGED);
	}

	@Override
	public boolean OnAuthenticate(StringBuilder username, StringBuilder domain,
	                              StringBuilder password)
	{
		return dialogs.promptCredentials(username, domain, password);
	}

	@Override
	public boolean OnGatewayAuthenticate(StringBuilder username, StringBuilder domain,
	                                     StringBuilder password)
	{
		return dialogs.promptCredentials(username, domain, password);
	}

	@Override
	public int OnVerifiyCertificateEx(String host, long port, String commonName, String subject,
	                                  String issuer, String fingerprint, long flags)
	{
		if (ApplicationSettingsActivity.getAcceptAllCertificates(this))
			return 0;
		return dialogs.verifyCertificate(host, port, subject, issuer, fingerprint, flags);
	}

	@Override
	public int OnVerifyChangedCertificateEx(String host, long port, String commonName,
	                                        String subject, String issuer, String fingerprint,
	                                        String oldSubject, String oldIssuer,
	                                        String oldFingerprint, long flags)
	{
		if (ApplicationSettingsActivity.getAcceptAllCertificates(this))
			return 0;
		return dialogs.verifyChangedCertificate(host, port, subject, issuer, fingerprint, flags);
	}

	@Override public boolean OnExperimentalFeature(int feature)
	{
		final String featureKey;
		final String displayName;
		switch (feature)
		{
			case LibFreeRDP.EXPERIMENTAL_REMOTEAPP:
				featureKey = "remoteapp";
				displayName = getString(R.string.experimental_feature_remoteapp);
				break;
			case LibFreeRDP.EXPERIMENTAL_CAMERA:
				featureKey = "camera";
				displayName = getString(R.string.experimental_feature_camera);
				break;
			default:
				return true;
		}
		if (ApplicationSettingsActivity.isExperimentalEnabled(this, featureKey))
			return true;
		// suppress the generic failure toast; the dialog explains the abort
		connectCancelledByUser = true;
		dialogs.showExperimentalBlocked(displayName);
		return false;
	}

	@Override public void OnRemoteClipboardChanged(String data)
	{
		Log.v(TAG, "OnRemoteClipboardChanged: " + data);
		mClipboardManager.setClipboardData(data);
	}

	@Override public void OnRemoteClipboardImageChanged(byte[] data)
	{
		Log.v(TAG, "OnRemoteClipboardImageChanged: " + data.length + " bytes");
		mClipboardManager.setClipboardImage(data);
	}

	@Override public void OnPointerSet(int[] pixels, int width, int height, int hotX, int hotY)
	{
		Bundle data = new Bundle();
		data.putIntArray("pixels", pixels);
		data.putInt("width", width);
		data.putInt("height", height);
		data.putInt("hotX", hotX);
		data.putInt("hotY", hotY);
		Message msg = uiHandler.obtainMessage(POINTER_SET);
		msg.setData(data);
		uiHandler.sendMessage(msg);
	}

	@Override public void OnPointerSetNull()
	{
		uiHandler.sendEmptyMessage(POINTER_SET);
	}

	@Override public void OnPointerSetDefault()
	{
		sessionView.setDefaultCursor();
	}

	@Override public void OnRailWindowUpdate(long windowId, int width, int height, int[] pixels)
	{
		railManager.onWindowUpdate(windowId, width, height, pixels);
	}

	@Override public void OnRailWindowMove(long windowId, int x, int y, int w, int h)
	{
		railManager.onWindowMove(windowId, x, y, w, h);
	}

	@Override public void OnRailWindowHide(long windowId)
	{
		railManager.onWindowHide(windowId);
	}

	@Override public void OnRailWindowDestroy(long windowId)
	{
		railManager.onWindowDestroy(windowId);
	}

	@Override public void OnRailSessionEnd()
	{
		railManager.onSessionEnd();
	}

	@Override public void OnRailMonitoredDesktop(long[] windowIds, long activeWindowId)
	{
		railManager.onMonitoredDesktop(windowIds, activeWindowId);
	}

	// ****************************************************************************
	// SessionView.SessionViewListener and TouchPointerView.TouchPointerListener
	// — delegated to SessionInputManager

	@Override public boolean onGenericMotionEvent(MotionEvent e)
	{
        if (bottomPreviewDialog != null) return true;
		super.onGenericMotionEvent(e);
		return inputManager != null && inputManager.onGenericMotionEvent(e);
	}

	// ****************************************************************************
	// ClipboardManagerProxy.OnClipboardChangedListener
	@Override public void onClipboardChanged(String data)
	{
		Log.v(TAG, "onClipboardChanged: " + data);
		if (session != null)
			LibFreeRDP.sendClipboardData(session.getInstance(), data);
	}

	@Override public void onClipboardImageChanged(byte[] data, String mimeType)
	{
		if (session != null && data != null)
			LibFreeRDP.sendClipboardImageData(session.getInstance(), data, mimeType);
	}

	private void onConnectionStateChanged(SessionViewModel.ConnectionState state)
	{
		if (session == null)
			return;
		switch (state)
		{
			case CONNECTED:
				onSessionConnected();
				break;
			case FAILED:
				onSessionFailed();
				break;
			case DISCONNECTED:
				onSessionDisconnected();
				break;
			default:
				break;
		}
	}

	private void onSessionConnected()
	{
        lastMonitorWidth = lastMonitorHeight = 0;
		Log.v(TAG, "onSessionConnected");

		if (connectCancelledByUser)
		{
			LibFreeRDP.disconnect(session.getInstance());
			closeSessionActivity(RESULT_CANCELED);
			return;
		}

		// A foreground service makes the ongoing connection visible and raises its priority.
        SessionKeepAliveService.register(this, session.getInstance(), notificationComputerName(),
                this::disconnectFromNotification);
        if (Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("ahNotificationAsked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("ahNotificationAsked", true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 24017);
        }

        // bind session
		displayConnected = true;
		bindSession();
		scheduleMonitorLayout();

		if (ApplicationSettingsActivity.getKeepScreenOnWhenConnected(this))
		{
			getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		}

		dialogs.dismissProgress();

		if (session.getBookmark() == null)
		{
			// Return immediately if we launch from URI
			return;
		}

		// add hostname to history if quick connect was used
		Bundle bundle = getIntent().getExtras();
		if (bundle != null && bundle.containsKey(PARAM_CONNECTION_REFERENCE))
		{
			if (ConnectionReference.isHostnameReference(
			        bundle.getString(PARAM_CONNECTION_REFERENCE)))
			{
				assert session.getBookmark().getType() == BookmarkBase.TYPE_MANUAL;
				sessionViewModel.recordQuickConnectHistory(session.getBookmark().getHostname());
			}
		}
	}

	private void onSessionFailed()
	{
        dismissDisconnectConfirmation();
        if (bottomPreviewDialog != null) bottomPreviewDialog.dismiss();
        SessionKeepAliveService.unregister(this, session.getInstance());
		displayConnected = false;
		uiHandler.removeCallbacks(retryMonitorLayout);
		uiHandler.removeCallbacks(updateMonitorLayout);
		Log.v(TAG, "onSessionFailed");

		// cancel any pending input events
		if (inputManager != null)
			inputManager.cancelPendingEvents();

		dialogs.dismissProgress();

		// post error message on UI thread
		if (!connectCancelledByUser)
			uiHandler.sendMessage(Message.obtain(
			    null, DISPLAY_TOAST, getResources().getText(R.string.error_connection_failure)));

		closeSessionActivity(RESULT_CANCELED);
	}

    private String notificationComputerName() {
        if (session == null) return "";
        BookmarkBase bookmark = session.getBookmark();
        return SessionKeepAliveService.computerName(
            bookmark != null ? bookmark.getLabel() : null,
            bookmark != null ? bookmark.getHostname() : null, session.getOpenUri());
    }

    private void showDisconnectConfirmation() {
        if (disconnectDialog != null || session == null || !displayConnected || connectCancelledByUser
            || isFinishing() || isDestroyed()) return;
        final SessionState requestedSession = session;
        sessionView.cancelTouchGestures();
        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.ah_toolbar_disconnect_title)
            .setMessage(R.string.ah_toolbar_disconnect_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ah_toolbar_disconnect, (d, which) -> {
                if (disconnectDialog != d || session != requestedSession || !displayConnected
                    || connectCancelledByUser || isFinishing() || isDestroyed()) return;
                if (!disconnectFromNotification())
                    Toast.makeText(this, R.string.ah_toolbar_disconnect_failed, Toast.LENGTH_SHORT).show();
            })
            .create();
        dialog.setOnDismissListener(d -> {
            if (disconnectDialog == d) disconnectDialog = null;
        });
        disconnectDialog = dialog;
        dialog.show();
    }

    private void dismissDisconnectConfirmation() {
        if (disconnectDialog == null) return;
        androidx.appcompat.app.AlertDialog dialog = disconnectDialog;
        disconnectDialog = null;
        dialog.dismiss();
    }

    private boolean disconnectFromNotification() {
        if (session == null || !displayConnected) return false;
        connectCancelledByUser = true;
        if (inputManager != null) inputManager.cancelPendingEvents();
        boolean requested = LibFreeRDP.disconnect(session.getInstance());
        if (!requested) connectCancelledByUser = false;
        return requested;
    }

	private void onSessionDisconnected()
	{
        dismissDisconnectConfirmation();
        if (bottomPreviewDialog != null) bottomPreviewDialog.dismiss();
        SessionKeepAliveService.unregister(this, session.getInstance());
		displayConnected = false;
		uiHandler.removeCallbacks(retryMonitorLayout);
		uiHandler.removeCallbacks(updateMonitorLayout);
		Log.v(TAG, "onSessionDisconnected");

		// cancel any pending input events
		if (inputManager != null)
			inputManager.cancelPendingEvents();

		if (ApplicationSettingsActivity.getKeepScreenOnWhenConnected(this))
		{
			getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		}

		dialogs.dismissProgress();

		railManager.clear();

		session.setUIEventListener(null);
		closeSessionActivity(RESULT_OK);
	}
}

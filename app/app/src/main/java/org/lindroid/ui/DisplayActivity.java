package org.lindroid.ui;

import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.*;
import android.widget.*;

import static org.lindroid.ui.NativeLib.nativeDisplayDestroyed;
import static org.lindroid.ui.NativeLib.nativeKeyEvent;
import static org.lindroid.ui.NativeLib.nativePointerButtonEvent;
import static org.lindroid.ui.NativeLib.nativePointerMotionEvent;
import static org.lindroid.ui.NativeLib.nativePointerScrollEvent;
import static org.lindroid.ui.NativeLib.nativeReconfigureInputDevice;
import static org.lindroid.ui.NativeLib.nativeStopInputDevice;
import static org.lindroid.ui.NativeLib.nativeSurfaceChanged;
import static org.lindroid.ui.NativeLib.nativeSurfaceCreated;
import static org.lindroid.ui.NativeLib.nativeSurfaceDestroyed;
import static org.lindroid.ui.NativeLib.nativeTouchEvent;
import static org.lindroid.ui.NativeLib.nativeTouchStylusButtonEvent;
import static org.lindroid.ui.NativeLib.nativeTouchStylusHoverEvent;
import static org.lindroid.ui.NativeLib.nativeTouchStylusEvent;
import static org.lindroid.ui.NativeLib.nativeSetAppForeground;
import static org.lindroid.ui.NativeLib.nativeGetUiRunning;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DisplayActivity extends AppCompatActivity implements SurfaceHolder.Callback,
        View.OnTouchListener,
        View.OnHoverListener,
        View.OnGenericMotionListener {
    private static final String TAG = "DisplayActivity";
    private static Handler mHandler;
    private static volatile DisplayActivity activeInstance;
    public static volatile boolean isForeground = false;
    private String mContainerName;
    private int mDisplayID = 0;
    private int mPreviousWidth = 0;
    private int mPreviousHeight = 0;
    private int mPreviousDensityDpi = 0;
    private float mPreviousRefresh = 0.0f;
    private Runnable mSurfaceRunnable;
    private OnBackPressedCallback backCallback;
    private final ExecutorService teardownExecutor = Executors.newSingleThreadExecutor();
    private SurfaceView mSurfaceView;
    private EditText mImeInputProxy;
    private boolean mImeVisible = false;
    private boolean mImeWasActuallyVisible = false;
    private Handler mDpmsHandler;
    private Runnable mDpmsOffRunnable;
    private volatile boolean mPowerTransitionInProgress = false;
    private volatile boolean mBlockSurfaceAttach = false;
    private volatile long mLastWakeTimeMs = 0L;
    private final ContainerManager.LogUpdateListener mLogListener = this::onLogUpdated;
    private android.view.OrientationEventListener mOrientationListener;
    private int mLastBroadcastDeg = -1;
    private int mSavedHeadsUp = -1;

    private final List<String> displayedLogs = new ArrayList<>();
    private int scrollOffset = 0;
    private static final int LINE_HEIGHT = 20;
    private int visibleLines;

    @Override
    @SuppressLint("ClickableViewAccessibility")
    protected void onCreate(Bundle savedInstanceState) {
        int displayID = getIntent().getIntExtra("displayID", 0);
        String containerName = getIntent().getStringExtra("containerName");
        super.onCreate(savedInstanceState);
        if (HardwareService.getInstance() == null) {
            startForegroundService(new Intent(this, HardwareService.class));
        }
        FrameLayout root = new FrameLayout(this);
        mSurfaceView = new SurfaceView(this);
        root.addView(mSurfaceView, new FrameLayout.LayoutParams(-1, -1));
        setupImeOverlay(root);
        setContentView(root);
        applyImmersiveSystemBars();
        HardwareService svcFg = HardwareService.getInstance();
        if (svcFg != null) svcFg.notifyAppForegrounded();

        Log.d(TAG, "Starting container: " + containerName + " on display: " + displayID);
        if (containerName != null && !ContainerManager.isRunning(containerName)) {
            nativeDisplayDestroyed(displayID);
        }
        mDisplayID = displayID;
        if (displayID == 0) activeInstance = this;
        mContainerName = containerName;

        if (mHandler == null)
            mHandler = new Handler(Looper.getMainLooper());
        mDpmsHandler = new Handler(Looper.getMainLooper());
        mDpmsOffRunnable = () -> nativeSetAppForeground(mDisplayID, false);

        SurfaceHolder sh = mSurfaceView.getHolder();
        mSurfaceView.setOnTouchListener(this);
        mSurfaceView.setOnHoverListener(this);
        mSurfaceView.setOnGenericMotionListener(this);
        sh.addCallback(this);
        mSurfaceView.setPointerIcon(PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL));

        ContainerManager.addLogUpdateListener(mContainerName, mLogListener);
        ContainerManager.startFetchingLogs(mContainerName);
        bindImeListener();
        bindPowerActionListener();

        backCallback = new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                // Forward Android Back button / edge-swipe gesture as Linux KEY_BACK (158 -> XF86Back)
                nativeKeyEvent(mDisplayID, 158, true);
                nativeKeyEvent(mDisplayID, 158, false);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backCallback);
        mOrientationListener = new android.view.OrientationEventListener(this) {
            @Override public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                int deg = (orientation >= 315 || orientation < 45) ? 0 :
                          (orientation < 135 ? 270 : (orientation < 225 ? 180 : 90));
                if (deg != mLastBroadcastDeg) {
                    mLastBroadcastDeg = deg;
                    SettingsSocketServer.broadcastRotation(deg);
                }
            }
        };
        if (mOrientationListener.canDetectOrientation()) mOrientationListener.enable();
        if (mDisplayID == 0 && getIntent() != null && getIntent().getBooleanExtra("trigger_shutdown", false)) {
            getIntent().removeExtra("trigger_shutdown");
            if (mDpmsHandler != null) mDpmsHandler.postDelayed(this::performFullShutdown, 120);
        }
        if (mDisplayID == 0 && getIntent() != null && getIntent().getBooleanExtra("trigger_reboot", false)) {
            getIntent().removeExtra("trigger_reboot");
            if (mDpmsHandler != null) mDpmsHandler.postDelayed(this::performInWindowReboot, 120);
        }
        if (mDisplayID == 0 && getIntent() != null && getIntent().getBooleanExtra("show_power_dialog", false)) {
            getIntent().removeExtra("show_power_dialog");
            if (mDpmsHandler != null) {
                mDpmsHandler.postDelayed(this::showPowerActionDialog, 150);
            }
        }
    }

    private void applyImmersiveSystemBars() {
        final WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private void setupImeOverlay(FrameLayout root) {
        mImeInputProxy = new EditText(this) {
            @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
                outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE;
                return new BaseInputConnection(this, false) {
                    @Override public boolean commitText(CharSequence t, int pos) { forwardText(t); return true; }
                    @Override public boolean deleteSurroundingText(int b, int a) {
                        for (int i = 0; i < b; i++) { nativeKeyEvent(mDisplayID, 14, true); nativeKeyEvent(mDisplayID, 14, false); }
                        return true;
                    }
                    @Override public boolean sendKeyEvent(KeyEvent e) {
                        return dispatchAndroidKeyEvent(e) || super.sendKeyEvent(e);
                    }
                };
            }
        };
        mImeInputProxy.setAlpha(0f);
        root.addView(mImeInputProxy, new FrameLayout.LayoutParams(1, 1));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            boolean nowVisible = insets.isVisible(android.view.WindowInsets.Type.ime());
            if (mImeWasActuallyVisible && !nowVisible && mImeVisible) setImeVisible(false);
            mImeWasActuallyVisible = nowVisible;
            return v.onApplyWindowInsets(insets);
        });
    }

    private boolean dispatchAndroidKeyEvent(KeyEvent e) {
        if (e == null) return false;
        int act = e.getAction();
        if (act != KeyEvent.ACTION_DOWN && act != KeyEvent.ACTION_UP) return false;
        boolean isDown = act == KeyEvent.ACTION_DOWN;
        int sc = e.getScanCode();
        if (sc > 0) {
            nativeKeyEvent(mDisplayID, sc, isDown);
            return true;
        }
        int[] mapped = mapKeyCode(e.getKeyCode());
        if (mapped == null) {
            int uni = e.getUnicodeChar();
            if (uni > 0 && uni < 128) mapped = mapKey((char) uni);
        }
        if (mapped == null) return false;
        boolean needShift = mapped[1] == 1 || e.isShiftPressed();
        if (needShift && isDown) nativeKeyEvent(mDisplayID, 42, true);
        nativeKeyEvent(mDisplayID, mapped[0], isDown);
        if (needShift && !isDown) nativeKeyEvent(mDisplayID, 42, false);
        return true;
    }

    private static int[] mapKeyCode(int kc) {
        if (kc >= KeyEvent.KEYCODE_1 && kc <= KeyEvent.KEYCODE_9) return new int[]{2 + (kc - KeyEvent.KEYCODE_1), 0};
        if (kc == KeyEvent.KEYCODE_0) return new int[]{11, 0};
        if (kc >= KeyEvent.KEYCODE_NUMPAD_1 && kc <= KeyEvent.KEYCODE_NUMPAD_9) return new int[]{2 + (kc - KeyEvent.KEYCODE_NUMPAD_1), 0};
        if (kc == KeyEvent.KEYCODE_NUMPAD_0) return new int[]{11, 0};
        if (kc >= KeyEvent.KEYCODE_A && kc <= KeyEvent.KEYCODE_Z) {
            int[] let = {30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44};
            return new int[]{let[kc - KeyEvent.KEYCODE_A], 0};
        }
        if (kc >= KeyEvent.KEYCODE_F1 && kc <= KeyEvent.KEYCODE_F10) return new int[]{59 + (kc - KeyEvent.KEYCODE_F1), 0};
        if (kc == KeyEvent.KEYCODE_F11) return new int[]{87, 0};
        if (kc == KeyEvent.KEYCODE_F12) return new int[]{88, 0};
        switch (kc) {
            case KeyEvent.KEYCODE_ESCAPE: return new int[]{1, 0};
            case KeyEvent.KEYCODE_MINUS: case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return new int[]{12, 0};
            case KeyEvent.KEYCODE_EQUALS: case KeyEvent.KEYCODE_NUMPAD_EQUALS: return new int[]{13, 0};
            case KeyEvent.KEYCODE_PLUS: case KeyEvent.KEYCODE_NUMPAD_ADD: return new int[]{13, 1};
            case KeyEvent.KEYCODE_DEL: return new int[]{14, 0};
            case KeyEvent.KEYCODE_TAB: return new int[]{15, 0};
            case KeyEvent.KEYCODE_LEFT_BRACKET: return new int[]{26, 0};
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return new int[]{27, 0};
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: return new int[]{28, 0};
            case KeyEvent.KEYCODE_CTRL_LEFT: return new int[]{29, 0};
            case KeyEvent.KEYCODE_CTRL_RIGHT: return new int[]{97, 0};
            case KeyEvent.KEYCODE_SEMICOLON: return new int[]{39, 0};
            case KeyEvent.KEYCODE_APOSTROPHE: return new int[]{40, 0};
            case KeyEvent.KEYCODE_GRAVE: return new int[]{41, 0};
            case KeyEvent.KEYCODE_SHIFT_LEFT: return new int[]{42, 0};
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return new int[]{54, 0};
            case KeyEvent.KEYCODE_BACKSLASH: return new int[]{43, 0};
            case KeyEvent.KEYCODE_COMMA: case KeyEvent.KEYCODE_NUMPAD_COMMA: return new int[]{51, 0};
            case KeyEvent.KEYCODE_PERIOD: case KeyEvent.KEYCODE_NUMPAD_DOT: return new int[]{52, 0};
            case KeyEvent.KEYCODE_SLASH: case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return new int[]{53, 0};
            case KeyEvent.KEYCODE_STAR: case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return new int[]{9, 1};
            case KeyEvent.KEYCODE_POUND: return new int[]{4, 1};
            case KeyEvent.KEYCODE_AT: return new int[]{3, 1};
            case KeyEvent.KEYCODE_ALT_LEFT: return new int[]{56, 0};
            case KeyEvent.KEYCODE_ALT_RIGHT: return new int[]{100, 0};
            case KeyEvent.KEYCODE_SPACE: return new int[]{57, 0};
            case KeyEvent.KEYCODE_CAPS_LOCK: return new int[]{58, 0};
            case KeyEvent.KEYCODE_MOVE_HOME: return new int[]{102, 0};
            case KeyEvent.KEYCODE_DPAD_UP: return new int[]{103, 0};
            case KeyEvent.KEYCODE_PAGE_UP: return new int[]{104, 0};
            case KeyEvent.KEYCODE_DPAD_LEFT: return new int[]{105, 0};
            case KeyEvent.KEYCODE_DPAD_RIGHT: return new int[]{106, 0};
            case KeyEvent.KEYCODE_MOVE_END: return new int[]{107, 0};
            case KeyEvent.KEYCODE_DPAD_DOWN: return new int[]{108, 0};
            case KeyEvent.KEYCODE_PAGE_DOWN: return new int[]{109, 0};
            case KeyEvent.KEYCODE_INSERT: return new int[]{110, 0};
            case KeyEvent.KEYCODE_FORWARD_DEL: return new int[]{111, 0};
            case KeyEvent.KEYCODE_META_LEFT: return new int[]{125, 0};
            case KeyEvent.KEYCODE_META_RIGHT: return new int[]{126, 0};
            default: return null;
        }
    }

    private void forwardText(CharSequence t) {
        if (t == null) return;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            int[] m = mapKey(c);
            if (m != null) {
                if (m[1] == 1) nativeKeyEvent(mDisplayID, 42, true);
                nativeKeyEvent(mDisplayID, m[0], true); nativeKeyEvent(mDisplayID, m[0], false);
                if (m[1] == 1) nativeKeyEvent(mDisplayID, 42, false);
            } else {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("IME", String.valueOf(c)));
                    nativeKeyEvent(mDisplayID, 29, true); nativeKeyEvent(mDisplayID, 47, true);
                    nativeKeyEvent(mDisplayID, 47, false); nativeKeyEvent(mDisplayID, 29, false);
                }
            }
        }
    }

    private static int[] mapKey(char c) {
        int[] let = {30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44};
        if (c >= 'a' && c <= 'z') return new int[]{let[c - 'a'], 0};
        if (c >= 'A' && c <= 'Z') return new int[]{let[c - 'A'], 1};
        if (c >= '1' && c <= '9') return new int[]{2 + (c - '1'), 0};
        if (c == '0') return new int[]{11, 0};
        char[] k = {' ', '-', '\n', '\t', '=', '[', ']', '\\', ';', '\'', '`', ',', '.', '/'};
        char[] sh = {' ', '_', '\n', '\t', '+', '{', '}', '|', ':', '"', '~', '<', '>', '?'};
        int[] sc = {57, 12, 28, 15, 13, 26, 27, 43, 39, 40, 41, 51, 52, 53};
        for (int i = 0; i < k.length; i++) {
            if (c == k[i]) return new int[]{sc[i], 0};
            if (c == sh[i]) return new int[]{sc[i], 1};
        }
        String top = "!@#$%^&*()";
        int idx2 = top.indexOf(c);
        return idx2 >= 0 ? new int[]{2 + idx2, 1} : null;
    }

    private void setImeVisible(boolean show) {
        if (mImeInputProxy == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (show) {
            mImeInputProxy.setVisibility(View.VISIBLE);
            mImeInputProxy.setFocusable(true);
            mImeInputProxy.setFocusableInTouchMode(true);
            mImeInputProxy.requestFocus();
            mImeVisible = true;
            mImeInputProxy.post(() -> {
                if (mImeInputProxy.getWindowInsetsController() != null) {
                    mImeInputProxy.getWindowInsetsController().show(android.view.WindowInsets.Type.ime());
                } else if (imm != null) {
                    imm.showSoftInput(mImeInputProxy, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        } else {
            if (mImeInputProxy.getWindowInsetsController() != null) {
                mImeInputProxy.getWindowInsetsController().hide(android.view.WindowInsets.Type.ime());
            } else if (imm != null) {
                imm.hideSoftInputFromWindow(mImeInputProxy.getWindowToken(), 0);
            }
            mImeInputProxy.clearFocus();
            mImeVisible = false;
            HardwareService svcHide = HardwareService.getInstance();
            if (svcHide != null) svcHide.notifyImeHidden();
            applyImmersiveSystemBars();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveSystemBars();
            HardwareService svc = HardwareService.getInstance();
            if (svc != null) svc.notifyAppForegrounded();
        }
    }

    private void bindImeListener() {
        HardwareService svc = HardwareService.getInstance();
        if (svc != null) svc.setImeListener(cmd -> {
            if ("SHOW".equals(cmd)) setImeVisible(true);
            else if ("HIDE".equals(cmd)) setImeVisible(false);
            else if ("TOGGLE".equals(cmd)) setImeVisible(!mImeVisible);
        });
        else mDpmsHandler.postDelayed(this::bindImeListener, 300);
    }

    public static boolean bringActiveTaskToFront(android.content.Context ctx) {
        DisplayActivity inst = activeInstance;
        if (inst == null || inst.isFinishing() || inst.isDestroyed()) return false;
        Intent resumeIntent = new Intent(ctx, DisplayActivity.class);
        resumeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        ctx.startActivity(resumeIntent);
        return true;
    }

    public static void dispatchPowerAction(String action) {
        DisplayActivity inst = activeInstance;
        if (inst == null) return;
        inst.runOnUiThread(() -> {
            if ("reboot".equalsIgnoreCase(action)) {
                inst.performInWindowReboot();
            } else if ("sleep".equalsIgnoreCase(action)) {
                inst.performContainerSleep();
            } else {
                inst.performFullShutdown();
            }
        });
    }

    private void bindPowerActionListener() {
        if (mDisplayID != 0) return;
        HardwareService svc = HardwareService.getInstance();
        if (svc != null) {
            svc.setPowerActionListener(action -> runOnUiThread(() -> {
                if ("reboot".equalsIgnoreCase(action)) {
                    performInWindowReboot();
                } else if ("sleep".equalsIgnoreCase(action)) {
                    performContainerSleep();
                } else {
                    performFullShutdown();
                }
            }));
        } else if (mDpmsHandler != null) {
            mDpmsHandler.postDelayed(this::bindPowerActionListener, 250);
        }
    }

    private void stopContainerWithHardKill(String target) {
        if (target == null) return;
        ContainerManager.stop(target);
        long deadline = android.os.SystemClock.uptimeMillis() + 8000L;
        while (ContainerManager.isRunning(target) && android.os.SystemClock.uptimeMillis() < deadline) {
            try { Thread.sleep(150); } catch (InterruptedException ignored) { break; }
        }
        if (ContainerManager.isRunning(target)) {
            Log.w(TAG, "Container " + target + " exceeded 8s stop timeout; forcing termination");
            ContainerManager.stop(target);
            try { Thread.sleep(250); } catch (InterruptedException ignored) {}
        }
    }

    public static boolean requestPowerTransition(boolean reboot) {
        DisplayActivity act = activeInstance;
        if (act == null || act.isFinishing() || act.isDestroyed()) return false;
        act.runOnUiThread(() -> {
            if (reboot) act.performInWindowReboot();
            else act.performFullShutdown();
        });
        return true;
    }

    private final Runnable mConsoleTicker = new Runnable() {
        @Override
        public void run() {
            if (!mPowerTransitionInProgress) return;
            drawLogs();
            if (mHandler != null) mHandler.postDelayed(this, 60);
        }
    };

    private void appendConsoleLine(String line) {
        runOnUiThread(() -> {
            synchronized (displayedLogs) {
                displayedLogs.add(line);
                scrollOffset = 0;
            }
            drawLogs();
        });
    }

    private void setContainerFrozen(String target, boolean freeze) {
        if (target == null || target.isEmpty()) return;
        java.io.File cg = new java.io.File("/sys/fs/cgroup/lxc.payload." + target + "/cgroup.freeze");
        if (!cg.exists()) cg = new java.io.File("/sys/fs/cgroup/freezer/lxc.payload." + target + "/freezer.state");
        if (!cg.exists()) return;
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(cg)) {
            String val = cg.getName().equals("cgroup.freeze") ? (freeze ? "1" : "0") : (freeze ? "FROZEN" : "THAWED");
            fos.write(val.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(TAG, "Failed setting container freeze=" + freeze + " for " + target, e);
        }
    }

    private void performContainerSleep() {
        if (android.os.SystemClock.uptimeMillis() - mLastWakeTimeMs < 1500L) {
            return;
        }
        final String target = mContainerName != null ? mContainerName : ContainerManager.isAtLeastOneRunning();
        setContainerFrozen(target, true);
        moveTaskToBack(true);
    }

    private void performFullShutdown() {
        if (mPowerTransitionInProgress) return;
        mPowerTransitionInProgress = true;
        final String target = mContainerName != null ? mContainerName : ContainerManager.isAtLeastOneRunning();
        synchronized (displayedLogs) {
            displayedLogs.clear();
            displayedLogs.add("Stopping Lindroid services...");
            scrollOffset = 0;
        }
        rebuildDisplaySurface();
        drawLogs();
        new Thread(() -> {
            try {
                stopService(new Intent(DisplayActivity.this, HardwareService.class));
                if (target != null) ContainerManager.startFetchingLogs(target);
                appendConsoleLine("Stopping container " + (target != null ? target : "") + "...");
                stopContainerWithHardKill(target);
                nativeDisplayDestroyed(mDisplayID);
                if (target != null) ContainerManager.stopFetchingLogs(target);
                appendConsoleLine("Container stopped.");
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}
            } catch (Exception e) {
                Log.e(TAG, "Failure stopping container", e);
            } finally {
                runOnUiThread(() -> {
                    if (mSurfaceView != null && mSurfaceView.getHolder().getSurface() != null
                            && mSurfaceView.getHolder().getSurface().isValid()) {
                        nativeSurfaceDestroyed(mDisplayID, mSurfaceView.getHolder().getSurface());
                    }
                    nativeStopInputDevice(mDisplayID);
                    nativeDisplayDestroyed(mDisplayID);
                });
                try {
                    Class<?> sp = Class.forName("android.os.SystemProperties");
                    sp.getMethod("set", String.class, String.class).invoke(null, "ctl.restart", "perspectived");
                } catch (Exception ignored) {}
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                System.exit(0);
            }
        }, "LindroidShutdown").start();
    }

    private void performInWindowReboot() {
        if (mPowerTransitionInProgress) return;
        mPowerTransitionInProgress = true;
        final String target = mContainerName != null ? mContainerName : ContainerManager.isAtLeastOneRunning();
        synchronized (displayedLogs) {
            displayedLogs.clear();
            displayedLogs.add(getString(R.string.rebooting_container));
            scrollOffset = 0;
        }
        mBlockSurfaceAttach = true;
        nativeSetAppForeground(mDisplayID, false);
        rebuildDisplaySurface();
        drawLogs();
        if (mHandler != null) {
            mHandler.removeCallbacks(mConsoleTicker);
            mHandler.postDelayed(mConsoleTicker, 50);
        }
        teardownExecutor.execute(() -> {
            try {
                if (target != null) ContainerManager.startFetchingLogs(target);
                appendConsoleLine("Stopping container " + (target != null ? target : "") + "...");
                stopContainerWithHardKill(target);
                appendConsoleLine("Container stopped.");
                Thread.sleep(250);
                appendConsoleLine("Starting container " + (target != null ? target : "") + "...");
                if (target != null) {
                    ContainerManager.start(target);
                    ContainerManager.startFetchingLogs(target);
                }
                runOnUiThread(() -> {
                    mBlockSurfaceAttach = false;
                    bindImeListener();
                    bindPowerActionListener();
                    nativeSetAppForeground(mDisplayID, true);
                    if (mSurfaceView != null && mSurfaceView.getHolder().getSurface() != null
                            && mSurfaceView.getHolder().getSurface().isValid()) {
                        Surface sf = mSurfaceView.getHolder().getSurface();
                        int w = mSurfaceView.getWidth() > 0 ? mSurfaceView.getWidth() : getResources().getDisplayMetrics().widthPixels;
                        int h = mSurfaceView.getHeight() > 0 ? mSurfaceView.getHeight() : getResources().getDisplayMetrics().heightPixels;
                        int dpi = getResources().getConfiguration().densityDpi;
                        resetSurfaceChangeCache();
                        nativeSurfaceCreated(mDisplayID, sf);
                        nativeSurfaceChanged(mDisplayID, sf, dpi, 60.0f);
                        nativeReconfigureInputDevice(mDisplayID, w, h);
                        scheduleForegroundRenderWake();
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Failure rebooting container", e);
            } finally {
                runOnUiThread(() -> {
                    mBlockSurfaceAttach = false;
                    mPowerTransitionInProgress = false;
                    if (mHandler != null) mHandler.removeCallbacks(mConsoleTicker);
                    nativeSetAppForeground(mDisplayID, true);
                    drawLogs();
                    scheduleForegroundRenderWake();
                });
            }
        });
    }

    private void drawLogs() {
        if (nativeGetUiRunning() && !mPowerTransitionInProgress)
            return;
        if (mSurfaceView == null || mSurfaceView.getHolder() == null)
            return;
        Canvas canvas = mSurfaceView.getHolder().lockCanvas();
        if (canvas != null) {
            try {
                canvas.drawColor(android.graphics.Color.BLACK);
                android.graphics.Paint paint = new android.graphics.Paint();
                paint.setColor(android.graphics.Color.WHITE);
                paint.setTextSize(24);
                paint.setAntiAlias(true);
                paint.setTypeface(android.graphics.Typeface.MONOSPACE);

                int surfaceHeight = canvas.getHeight();
                int lineHeight = (int) paint.getTextSize() + LINE_HEIGHT;
                visibleLines = surfaceHeight / lineHeight;
                int startLine = Math.max(0, displayedLogs.size() - visibleLines - scrollOffset);
                int y = lineHeight;
                for (int i = startLine; i < displayedLogs.size(); i++) {
                    canvas.drawText(displayedLogs.get(i), 10, y, paint);
                    y += lineHeight;
                }
            } finally {
                mSurfaceView.getHolder().unlockCanvasAndPost(canvas);
            }
        }
    }

    private void onLogUpdated(String containerName, String latestLog) {
        runOnUiThread(() -> {
            synchronized (displayedLogs) {
                for (String line : latestLog.split("\n")) {
                    displayedLogs.add(line);
                }
                scrollOffset = displayedLogs.size() > visibleLines
                        ? 0 : Math.max(0, visibleLines - displayedLogs.size());
            }
            drawLogs();
        });
    }

    private void triggerForegroundRenderWake() {
        if (mSurfaceView == null || mSurfaceView.getHolder().getSurface() == null
                || !mSurfaceView.getHolder().getSurface().isValid()) {
            return;
        }
        nativeSetAppForeground(mDisplayID, false);
        nativeSetAppForeground(mDisplayID, true);
        int cx = mPreviousWidth > 0 ? mPreviousWidth / 2 : 100;
        int cy = mPreviousHeight > 0 ? mPreviousHeight / 2 : 100;
        nativePointerMotionEvent(mDisplayID, Math.max(0, cx - 1), cy);
        nativePointerMotionEvent(mDisplayID, cx, cy);
        nativeTouchEvent(mDisplayID, 0, MotionEvent.ACTION_DOWN, 0, 0, 0);
        nativeTouchEvent(mDisplayID, 0, MotionEvent.ACTION_UP, 0, 0, 0);
    }

    private void scheduleForegroundRenderWake() {
        if (mDpmsHandler == null) return;
        mDpmsHandler.removeCallbacks(this::triggerForegroundRenderWake);
        mDpmsHandler.postDelayed(this::triggerForegroundRenderWake, 180);
        mDpmsHandler.postDelayed(this::triggerForegroundRenderWake, 480);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mContainerName != null) {
            mLastWakeTimeMs = android.os.SystemClock.uptimeMillis();
            final String target = mContainerName;
            new Thread(() -> setContainerFrozen(target, false), "LindroidThaw").start();
        }
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        applyImmersiveSystemBars();
        mDpmsHandler.removeCallbacks(mDpmsOffRunnable);
        nativeSetAppForeground(mDisplayID, true);
        if (mDisplayID == 0) {
            isForeground = true;
            NfcSocketServer.bindReaderMode(this, true);
            try {
                mSavedHeadsUp = android.provider.Settings.Global.getInt(getContentResolver(), "heads_up_notifications_enabled", 1);
                android.provider.Settings.Global.putInt(getContentResolver(), "heads_up_notifications_enabled", 0);
            } catch (Exception ignored) {}
        }
        scheduleForegroundRenderWake();
    }

    @Override
    protected void onPause() {
        if (mDisplayID == 0) {
            isForeground = false;
            NfcSocketServer.bindReaderMode(this, false);
            if (mSavedHeadsUp >= 0) {
                try { android.provider.Settings.Global.putInt(getContentResolver(), "heads_up_notifications_enabled", mSavedHeadsUp); } catch (Exception ignored) {}
                mSavedHeadsUp = -1;
            }
        }
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        super.onPause();
        mDpmsHandler.postDelayed(mDpmsOffRunnable, 1000);
    }

    @Override
    protected void onDestroy() {
        if (mOrientationListener != null) mOrientationListener.disable();
        if (teardownExecutor != null) teardownExecutor.shutdownNow();
        super.onDestroy();
        if (mDpmsHandler != null) {
            mDpmsHandler.removeCallbacks(mDpmsOffRunnable);
        }
        if (mHandler != null && mSurfaceRunnable != null) {
            mHandler.removeCallbacks(mSurfaceRunnable);
            mSurfaceRunnable = null;
        }
        if (mSurfaceView != null) mSurfaceView.getHolder().removeCallback(this);
        if (activeInstance == this) activeInstance = null;
        if (isFinishing()) {
            boolean keepDisplayAlive = (mDisplayID == 0 && !mPowerTransitionInProgress && mContainerName != null
                    && ContainerManager.isRunning(mContainerName) && HardwareService.getInstance() != null);
            if (!keepDisplayAlive) {
                nativeDisplayDestroyed(mDisplayID);
            }
            nativeStopInputDevice(mDisplayID);
            if (keepDisplayAlive) {
                HardwareService.getInstance().relaunchDisplayWithPowerDialog(mDisplayID, mContainerName);
            }
            if (ContainerManager.isAtLeastOneRunning() == null && HardwareService.getInstance() != null)
                stopService(new Intent(this, HardwareService.class));
        }
        ContainerManager.stopFetchingLogs(mContainerName);
        ContainerManager.removeLogUpdateListener(mContainerName, mLogListener);
    }

    private void showPowerActionDialog() {
        if (mDisplayID != 0 || isFinishing() || isDestroyed() || mPowerTransitionInProgress) return;
        new MaterialAlertDialogBuilder(DisplayActivity.this)
                .setTitle(R.string.stop_title)
                .setMessage(R.string.stop_message)
                .setCancelable(false)
                .setPositiveButton(R.string.yes, (dialog, which) -> performFullShutdown())
                .setNeutralButton(R.string.reboot, (dialog, which) -> performInWindowReboot())
                .setNegativeButton(R.string.no, (dialog, which) -> dialog.dismiss())
                .show();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (mDisplayID == 0 && intent.getBooleanExtra("trigger_shutdown", false)) {
            intent.removeExtra("trigger_shutdown");
            performFullShutdown();
            return;
        }
        if (mDisplayID == 0 && intent.getBooleanExtra("trigger_reboot", false)) {
            intent.removeExtra("trigger_reboot");
            performInWindowReboot();
            return;
        }
        if (mDisplayID == 0 && intent.getBooleanExtra("show_power_dialog", false)) {
            intent.removeExtra("show_power_dialog");
            showPowerActionDialog();
        }
    }

    @Override
    public boolean onGenericMotion(View view, MotionEvent motionEvent) {
        if (motionEvent.getAction() == MotionEvent.ACTION_SCROLL) {
            int vScroll = (int) motionEvent.getAxisValue(MotionEvent.AXIS_VSCROLL);
            int hScroll = (int) motionEvent.getAxisValue(MotionEvent.AXIS_HSCROLL);
            if (vScroll != 0) nativePointerScrollEvent(mDisplayID, vScroll, true);
            else if (hScroll != 0) nativePointerScrollEvent(mDisplayID, hScroll, false);
        }
        if (motionEvent.getAction() == MotionEvent.ACTION_BUTTON_PRESS ||
                motionEvent.getAction() == MotionEvent.ACTION_BUTTON_RELEASE) {
            int x = (int) motionEvent.getX();
            int y = (int) motionEvent.getY();
            boolean isDown = motionEvent.getAction() == MotionEvent.ACTION_BUTTON_PRESS;
            switch (motionEvent.getActionButton()) {
                case MotionEvent.BUTTON_PRIMARY: nativePointerButtonEvent(mDisplayID, 0x110, x, y, isDown); break;
                case MotionEvent.BUTTON_SECONDARY: nativePointerButtonEvent(mDisplayID, 0x111, x, y, isDown); break;
                case MotionEvent.BUTTON_TERTIARY: nativePointerButtonEvent(mDisplayID, 0x112, x, y, isDown); break;
                case MotionEvent.BUTTON_BACK: nativePointerButtonEvent(mDisplayID, 0x116, x, y, isDown); break;
                case MotionEvent.BUTTON_FORWARD: nativePointerButtonEvent(mDisplayID, 0x115, x, y, isDown); break;
            }
        }
        return true;
    }

    @Override
    public boolean onHover(View view, MotionEvent motionEvent) {
        int x = (int) motionEvent.getX(0);
        int y = (int) motionEvent.getY(0);
        if (motionEvent.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
            int distance = (int) motionEvent.getAxisValue(MotionEvent.AXIS_DISTANCE);
            float tilt = motionEvent.getAxisValue(MotionEvent.AXIS_TILT);
            float orientation = motionEvent.getAxisValue(MotionEvent.AXIS_ORIENTATION);
            nativeTouchStylusHoverEvent(mDisplayID, motionEvent.getActionMasked(), x, y, distance,
                    (int) (tilt * Math.cos(orientation)), (int) (tilt * Math.sin(orientation)));
        } else {
            nativePointerMotionEvent(mDisplayID, x, y);
        }
        return true;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouch(View view, MotionEvent motionEvent) {
        if (motionEvent.getSource() == InputDevice.SOURCE_MOUSE) {
            onGenericMotion(view, motionEvent);
            return onHover(view, motionEvent);
        }
        if (motionEvent.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
            int x = (int) motionEvent.getX(0);
            int y = (int) motionEvent.getY(0);
            int pressure = (int) (motionEvent.getPressure(0) * 4096);
            float tilt = motionEvent.getAxisValue(MotionEvent.AXIS_TILT);
            float orientation = motionEvent.getAxisValue(MotionEvent.AXIS_ORIENTATION);
            nativeTouchStylusEvent(mDisplayID, motionEvent.getActionMasked(), pressure, x, y,
                    (int) (tilt * Math.cos(orientation) * 90), (int) (tilt * Math.sin(orientation) * 90));
            return true;
        }
        int masked = motionEvent.getActionMasked();
        int actionIdx = motionEvent.getActionIndex();
        int pointerCount = motionEvent.getPointerCount();
        for (int i = 0; i < pointerCount; i++) {
            int pointerId = motionEvent.getPointerId(i);
            int x = (int) motionEvent.getX(i);
            int y = (int) motionEvent.getY(i);
            int pressure = Math.max(1, (int) (motionEvent.getPressure(i) * 255));
            if (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_POINTER_DOWN) {
                if (i == actionIdx) {
                    nativeTouchEvent(mDisplayID, pointerId, MotionEvent.ACTION_DOWN, pressure, x, y);
                }
            } else if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_POINTER_UP) {
                if (i == actionIdx) {
                    nativeTouchEvent(mDisplayID, pointerId, MotionEvent.ACTION_UP, 0, x, y);
                }
            } else if (masked == MotionEvent.ACTION_CANCEL) {
                nativeTouchEvent(mDisplayID, pointerId, MotionEvent.ACTION_UP, 0, x, y);
            } else if (masked == MotionEvent.ACTION_MOVE) {
                nativeTouchEvent(mDisplayID, pointerId, MotionEvent.ACTION_MOVE, pressure, x, y);
            }
        }
        return true;
    }

    private static int mapVolumeKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_VOLUME_MUTE: return 113; // KEY_MUTE
            case KeyEvent.KEYCODE_VOLUME_DOWN: return 114; // KEY_VOLUMEDOWN
            case KeyEvent.KEYCODE_VOLUME_UP: return 115;   // KEY_VOLUMEUP
            default: return -1;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null) {
            int volCode = mapVolumeKeyCode(event.getKeyCode());
            if (volCode > 0) {
                int act = event.getAction();
                if (act == KeyEvent.ACTION_DOWN || act == KeyEvent.ACTION_UP) {
                    nativeKeyEvent(mDisplayID, volCode, act == KeyEvent.ACTION_DOWN);
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_POWER) return super.onKeyDown(keyCode, event);
        dispatchAndroidKeyEvent(event);
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_POWER) return super.onKeyUp(keyCode, event);
        dispatchAndroidKeyEvent(event);
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (mBlockSurfaceAttach) {
            drawLogs();
            return;
        }
        if (mPowerTransitionInProgress) {
            holder.addCallback(this);
            drawLogs();
            return;
        }
        Surface surface = holder.getSurface();
        if (surface != null) {
            resetSurfaceChangeCache();
            nativeSurfaceCreated(mDisplayID, surface);
            scheduleForegroundRenderWake();
            if (!nativeGetUiRunning() || mPowerTransitionInProgress) {
                drawLogs();
            }
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int w, int h) {
        if (mBlockSurfaceAttach) {
            drawLogs();
            return;
        }
        if (mHandler == null) {
            applySurfaceChanges(holder, format, w, h);
            return;
        }
        if (mSurfaceRunnable != null) mHandler.removeCallbacks(mSurfaceRunnable);
        mSurfaceRunnable = () -> applySurfaceChanges(holder, format, w, h);
        mHandler.postDelayed(mSurfaceRunnable, 200);
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        if (mHandler != null && mSurfaceRunnable != null) {
            mHandler.removeCallbacks(mSurfaceRunnable);
            mSurfaceRunnable = null;
        }
        Surface surface = holder.getSurface();
        if (surface != null) nativeSurfaceDestroyed(mDisplayID, surface);
        resetSurfaceChangeCache();
    }

    private void applySurfaceChanges(@NonNull SurfaceHolder holder, int format, int w, int h) {
        Surface surface = holder.getSurface();
        if (surface != null && surface.isValid()) {
            float refresh = 60.0f;
            try {
                refresh = Objects.requireNonNull(getDisplay()).getRefreshRate();
            } catch (Exception e) {
                Log.e(TAG, "Failed to get display refresh rate", e);
            }
            int densityDpi = getResources().getConfiguration().densityDpi;
            boolean sizeChanged = (mPreviousWidth != w || mPreviousHeight != h);
            boolean densityChanged = (mPreviousDensityDpi != densityDpi);
            boolean refreshChanged = (Float.compare(mPreviousRefresh, refresh) != 0);
            if (sizeChanged || densityChanged || refreshChanged) {
                nativeSurfaceChanged(mDisplayID, surface, densityDpi, refresh);
                if (sizeChanged) {
                    nativeReconfigureInputDevice(mDisplayID, w, h);
                    mPreviousWidth = w;
                    mPreviousHeight = h;
                }
                mPreviousDensityDpi = densityDpi;
                mPreviousRefresh = refresh;
                triggerForegroundRenderWake();
            }
        }
    }

    private void rebuildDisplaySurface() {
        if (mHandler != null && mSurfaceRunnable != null) {
            mHandler.removeCallbacks(mSurfaceRunnable);
            mSurfaceRunnable = null;
        }
        if (mSurfaceView != null) {
            SurfaceHolder oldHolder = mSurfaceView.getHolder();
            oldHolder.removeCallback(this);
            Surface oldSurface = oldHolder.getSurface();
            if (oldSurface != null && oldSurface.isValid()) {
                nativeSurfaceDestroyed(mDisplayID, oldSurface);
            }
        }
        resetSurfaceChangeCache();
        FrameLayout root = new FrameLayout(this);
        mSurfaceView = new SurfaceView(this);
        root.addView(mSurfaceView, new FrameLayout.LayoutParams(-1, -1));
        setupImeOverlay(root);
        setContentView(root);
        applyImmersiveSystemBars();
        mSurfaceView.setOnTouchListener(this);
        mSurfaceView.setOnHoverListener(this);
        mSurfaceView.setOnGenericMotionListener(this);
        mSurfaceView.setPointerIcon(PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL));
        mSurfaceView.getHolder().addCallback(this);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyImmersiveSystemBars();
        if (mSurfaceView != null) mSurfaceView.requestLayout();
        int rot = getDisplay() != null ? getDisplay().getRotation() : Surface.ROTATION_0;
        int deg = (rot == Surface.ROTATION_90) ? 90 : (rot == Surface.ROTATION_180 ? 180 : (rot == Surface.ROTATION_270 ? 270 : 0));
        SettingsSocketServer.broadcastRotation(deg);
    }

    private void resetSurfaceChangeCache() {
        mPreviousWidth = 0;
        mPreviousHeight = 0;
        mPreviousDensityDpi = 0;
        mPreviousRefresh = 0.0f;
    }
}

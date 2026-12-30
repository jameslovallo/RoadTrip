package dev.freebuff.cardisplay;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;

/**
 * Injects touchscreen events into one display using hidden InputManager APIs.
 * Runs inside the shell-UID helper process.
 */
// The shell-UID helper is exempt from the targetSdk 35 hidden-API reflection block.
@SuppressLint("BlockedPrivateApi")
final class InputInjector {
    private static final String TAG = "VdInputInjector";
    private static final int INJECT_MODE_ASYNC = 0;

    private final Object lock = new Object();
    private final Handler timerHandler;
    private final Object inputManager;
    private final Method injectInputEvent;
    private final Method setDisplayId;
    private final Method setActionButton;

    private int displayId = -1;
    private int displayWidth = 1;
    private int displayHeight = 1;
    private float cursorX;
    private float cursorY;
    private boolean buttonDown;
    private long buttonDownTime;

    private boolean streamDown;
    private long streamDownTime;
    private float streamX;
    private float streamY;

    private boolean pinchOpen;
    private long pinchDownTime;
    private float pinchSpan;
    private float pinchFocusX;
    private float pinchFocusY;
    private boolean pinchVertical;
    private float[] pinchXs = new float[2];
    private float[] pinchYs = new float[2];

    private final Runnable pinchFinalizeRunnable = new Runnable() {
        @Override
        public void run() {
            synchronized (lock) {
                finalizePinchLocked();
            }
        }
    };

    InputInjector(Handler timerHandler) {
        this.timerHandler = timerHandler;
        Object manager = null;
        Method inject = null;
        String[] managerClasses = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ? new String[] {
                        "android.hardware.input.InputManagerGlobal",
                        "android.hardware.input.InputManager"
                }
                : new String[] {
                        "android.hardware.input.InputManager",
                        "android.hardware.input.InputManagerGlobal"
                };
        for (String className : managerClasses) {
            try {
                Class<?> managerClass = Class.forName(className);
                Method getInstance = managerClass.getDeclaredMethod("getInstance");
                getInstance.setAccessible(true);
                Object candidate = getInstance.invoke(null);
                Method candidateInject = managerClass.getDeclaredMethod(
                        "injectInputEvent", InputEvent.class, int.class);
                candidateInject.setAccessible(true);
                if (candidate != null) {
                    manager = candidate;
                    inject = candidateInject;
                    Log.i(TAG, "Using " + className + " for input injection");
                    break;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Input manager path unavailable: " + className, t);
            }
        }
        if (manager == null) {
            Log.e(TAG, "Could not initialize InputManager access");
        }
        this.inputManager = manager;
        this.injectInputEvent = inject;

        Method setDisplay = null;
        try {
            setDisplay = InputEvent.class.getDeclaredMethod("setDisplayId", int.class);
            setDisplay.setAccessible(true);
        } catch (Throwable t) {
            Log.e(TAG, "Could not find InputEvent.setDisplayId", t);
        }
        this.setDisplayId = setDisplay;

        Method setAction = null;
        try {
            setAction = MotionEvent.class.getDeclaredMethod("setActionButton", int.class);
            setAction.setAccessible(true);
        } catch (Throwable t) {
            Log.w(TAG, "Could not find MotionEvent.setActionButton", t);
        }
        this.setActionButton = setAction;
    }

    void setDisplay(int id, int width, int height) {
        synchronized (lock) {
            if (displayId >= 0) {
                finalizePinchLocked();
                finishStreamLocked();
                releaseButtonLocked();
            }
            boolean sameDisplay = displayId == id && displayWidth > 0 && displayHeight > 0;
            float oldCursorX = cursorX;
            float oldCursorY = cursorY;
            float oldWidth = displayWidth;
            float oldHeight = displayHeight;
            displayId = id;
            displayWidth = Math.max(1, width);
            displayHeight = Math.max(1, height);
            if (sameDisplay) {
                cursorX = clamp(oldCursorX * displayWidth / oldWidth, 0f, displayWidth - 1f);
                cursorY = clamp(oldCursorY * displayHeight / oldHeight, 0f,
                        displayHeight - 1f);
            } else {
                cursorX = displayWidth / 2f;
                cursorY = displayHeight / 2f;
            }
        }
    }

    void clearDisplay() {
        synchronized (lock) {
            finalizePinchLocked();
            finishStreamLocked();
            releaseButtonLocked();
            timerHandler.removeCallbacks(pinchFinalizeRunnable);
            displayId = -1;
        }
    }

    void close() {
        synchronized (lock) {
            finalizePinchLocked();
            finishStreamLocked();
            releaseButtonLocked();
            timerHandler.removeCallbacks(pinchFinalizeRunnable);
            displayId = -1;
        }
    }

    boolean touchDown(float x, float y) {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            long now = SystemClock.uptimeMillis();
            streamDown = true;
            streamDownTime = now;
            streamX = clamp(x, 0f, displayWidth - 1f);
            streamY = clamp(y, 0f, displayHeight - 1f);
            boolean ok = sendSingleLocked(MotionEvent.ACTION_DOWN, streamX, streamY, streamDownTime);
            Log.d(TAG, "touchDown " + streamX + "," + streamY + " -> " + ok);
            return ok;
        }
    }

    boolean touchMove(float x, float y) {
        synchronized (lock) {
            if (displayId < 0 || !streamDown) {
                return false;
            }
            streamX = clamp(x, 0f, displayWidth - 1f);
            streamY = clamp(y, 0f, displayHeight - 1f);
            return sendSingleLocked(MotionEvent.ACTION_MOVE, streamX, streamY, streamDownTime);
        }
    }

    boolean touchUp(float x, float y) {
        synchronized (lock) {
            if (displayId < 0 || !streamDown) {
                return false;
            }
            streamX = clamp(x, 0f, displayWidth - 1f);
            streamY = clamp(y, 0f, displayHeight - 1f);
            boolean ok = sendSingleLocked(MotionEvent.ACTION_UP, streamX, streamY, streamDownTime);
            streamDown = false;
            Log.d(TAG, "touchUp " + streamX + "," + streamY + " -> " + ok);
            return ok;
        }
    }

    boolean tap(float x, float y) {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            if (!touchDown(x, y)) {
                return false;
            }
            SystemClock.sleep(40L);
            return touchUp(x, y);
        }
    }

    /**
     * Moves a mouse pointer on the virtual display. Both deltas use the display width
     * as the unit, so equal finger motion moves the pointer equally on both axes.
     * Returns the new pointer position as {x, y} fractions of the display, or an empty
     * array when injection fails.
     */
    float[] trackpadMove(float dxFraction, float dyFraction) {
        synchronized (lock) {
            if (displayId < 0) {
                return new float[0];
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            float step = Math.max(1f, displayWidth);
            cursorX = clamp(cursorX + dxFraction * step, 0f, displayWidth - 1f);
            cursorY = clamp(cursorY + dyFraction * step, 0f, displayHeight - 1f);
            long now = SystemClock.uptimeMillis();
            int action = buttonDown ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_HOVER_MOVE;
            long downTime = buttonDown ? buttonDownTime : now;
            int buttonState = buttonDown ? MotionEvent.BUTTON_PRIMARY : 0;
            boolean ok = sendMouseLocked(action, downTime, now, buttonState, 0, 0f, 0f);
            return ok ? cursorFractionLocked() : new float[0];
        }
    }

    /** Returns the current pointer position as {x, y} fractions of the display. */
    float[] getCursorPosition() {
        synchronized (lock) {
            if (displayId < 0) {
                return new float[0];
            }
            return cursorFractionLocked();
        }
    }

    private float[] cursorFractionLocked() {
        float x = clamp(cursorX / Math.max(1f, displayWidth), 0f, 1f);
        float y = clamp(cursorY / Math.max(1f, displayHeight), 0f, 1f);
        return new float[] {x, y};
    }

    /** Left-clicks at the mouse pointer position on the virtual display. */
    boolean trackpadClick() {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            if (buttonDown) {
                releaseButtonLocked();
            }
            long downTime = SystemClock.uptimeMillis();
            long now = downTime;
            boolean ok = sendMouseLocked(MotionEvent.ACTION_DOWN, downTime, now,
                    MotionEvent.BUTTON_PRIMARY, 0, 0f, 0f);
            if (ok) {
                ok = sendMouseLocked(MotionEvent.ACTION_BUTTON_PRESS, downTime, now,
                        MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY, 0f, 0f);
            }
            if (ok) {
                ok = sendMouseLocked(MotionEvent.ACTION_BUTTON_RELEASE, downTime, now,
                        0, MotionEvent.BUTTON_PRIMARY, 0f, 0f);
            }
            if (ok) {
                ok = sendMouseLocked(MotionEvent.ACTION_UP, downTime, now,
                        0, 0, 0f, 0f);
            }
            Log.d(TAG, "trackpadClick " + cursorX + "," + cursorY + " -> " + ok);
            return ok;
        }
    }

    /** Presses and holds the primary mouse button at the pointer position. */
    boolean trackpadDown() {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            if (buttonDown) {
                return true;
            }
            long now = SystemClock.uptimeMillis();
            boolean ok = sendMouseLocked(MotionEvent.ACTION_DOWN, now, now,
                    MotionEvent.BUTTON_PRIMARY, 0, 0f, 0f);
            if (ok) {
                ok = sendMouseLocked(MotionEvent.ACTION_BUTTON_PRESS, now, now,
                        MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY, 0f, 0f);
            }
            if (ok) {
                buttonDown = true;
                buttonDownTime = now;
            }
            Log.d(TAG, "trackpadDown " + cursorX + "," + cursorY + " -> " + ok);
            return ok;
        }
    }

    /** Releases the held primary mouse button. */
    boolean trackpadUp() {
        synchronized (lock) {
            if (!buttonDown) {
                return false;
            }
            boolean ok = releaseButtonLocked();
            Log.d(TAG, "trackpadUp " + cursorX + "," + cursorY + " -> " + ok);
            return ok;
        }
    }

    private boolean releaseButtonLocked() {
        if (!buttonDown) {
            return true;
        }
        buttonDown = false;
        if (displayId < 0) {
            return false;
        }
        long downTime = buttonDownTime;
        long now = SystemClock.uptimeMillis();
        boolean ok = sendMouseLocked(MotionEvent.ACTION_BUTTON_RELEASE, downTime, now,
                0, MotionEvent.BUTTON_PRIMARY, 0f, 0f);
        if (ok) {
            ok = sendMouseLocked(MotionEvent.ACTION_UP, downTime, now, 0, 0, 0f, 0f);
        }
        return ok;
    }

    /** Scrolls at the mouse pointer position. Deltas are fractions of the display size. */
    boolean trackpadScroll(float dxFraction, float dyFraction) {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            float hScroll = clamp(-dxFraction * 8f, -10f, 10f);
            float vScroll = clamp(-dyFraction * 8f, -10f, 10f);
            if (hScroll == 0f && vScroll == 0f) {
                return false;
            }
            long now = SystemClock.uptimeMillis();
            return sendMouseLocked(MotionEvent.ACTION_SCROLL, now, now,
                    0, 0, hScroll, vScroll);
        }
    }

    /** Sends a Back key press to the virtual display. */
    boolean pressBack() {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            if (buttonDown) {
                releaseButtonLocked();
            }
            long downTime = SystemClock.uptimeMillis();
            boolean ok = sendKeyLocked(KeyEvent.ACTION_DOWN, downTime, downTime);
            if (ok) {
                SystemClock.sleep(20L);
                long upTime = SystemClock.uptimeMillis();
                ok = sendKeyLocked(KeyEvent.ACTION_UP, downTime, upTime);
            }
            Log.d(TAG, "pressBack -> " + ok);
            return ok;
        }
    }

    private boolean sendKeyLocked(int action, long downTime, long eventTime) {
        if (displayId < 0 || inputManager == null || injectInputEvent == null) {
            return false;
        }
        KeyEvent event = new KeyEvent(downTime, eventTime, action, KeyEvent.KEYCODE_BACK,
                0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
        try {
            if (setDisplayId != null) {
                setDisplayId.invoke(event, displayId);
            }
            Object result = injectInputEvent.invoke(inputManager, event, INJECT_MODE_ASYNC);
            return Boolean.TRUE.equals(result);
        } catch (Throwable t) {
            Log.w(TAG, "Key injectInputEvent failed", t);
            return false;
        }
    }

    boolean swipe(float x1, float y1, float x2, float y2, int durationMs) {
        synchronized (lock) {
            if (displayId < 0) {
                return false;
            }
            int duration = Math.max(16, Math.min(durationMs, 2000));
            int steps = Math.max(1, Math.min(60, duration / 16));
            float sx = clamp(x1, 0f, displayWidth - 1f);
            float sy = clamp(y1, 0f, displayHeight - 1f);
            float ex = clamp(x2, 0f, displayWidth - 1f);
            float ey = clamp(y2, 0f, displayHeight - 1f);

            finalizePinchLocked();
            if (streamDown) {
                finishStreamLocked();
            }
            long downTime = SystemClock.uptimeMillis();
            boolean ok = sendSingleLocked(MotionEvent.ACTION_DOWN, sx, sy, downTime);
            long sleepPerStep = Math.max(1L, duration / steps);
            for (int i = 1; i <= steps && ok; i++) {
                SystemClock.sleep(sleepPerStep);
                float t = i / (float) steps;
                ok = sendSingleLocked(MotionEvent.ACTION_MOVE,
                        sx + (ex - sx) * t,
                        sy + (ey - sy) * t,
                        downTime);
            }
            if (ok) {
                ok = sendSingleLocked(MotionEvent.ACTION_UP, ex, ey, downTime);
            } else {
                sendSingleLocked(MotionEvent.ACTION_CANCEL, ex, ey, downTime);
            }
            Log.d(TAG, "swipe " + sx + "," + sy + " -> " + ex + "," + ey + " -> " + ok);
            return ok;
        }
    }

    /**
     * Incremental two-finger pinch. The host sends scaleFactor relative to the previous
     * scale event. A short timer lifts the fingers after the host stops sending events.
     */
    boolean scale(float focusX, float focusY, float scaleFactor) {
        synchronized (lock) {
            if (displayId < 0 || scaleFactor <= 0f || Float.isNaN(scaleFactor)) {
                return false;
            }
            if (streamDown) {
                finishStreamLocked();
            }

            float maxDim = Math.max(displayWidth, displayHeight);
            float maxSpan = 0.8f * maxDim;
            float minSpan = Math.min(96f, maxSpan * 0.2f);
            float initialSpan = (float) Math.sqrt(minSpan * maxSpan);

            boolean wasOpen = pinchOpen;
            if (!wasOpen) {
                pinchOpen = true;
                pinchDownTime = SystemClock.uptimeMillis();
                pinchSpan = initialSpan;
                pinchFocusX = focusX >= 0f ? focusX : displayWidth / 2f;
                pinchFocusY = focusY >= 0f ? focusY : displayHeight / 2f;
                pinchVertical = displayHeight >= displayWidth;
            } else {
                if (focusX >= 0f) {
                    pinchFocusX = focusX;
                }
                if (focusY >= 0f) {
                    pinchFocusY = focusY;
                }
            }

            pinchSpan = clamp(pinchSpan * scaleFactor, minSpan, maxSpan);
            float half = pinchSpan / 2f;
            float fx;
            float fy;
            if (pinchVertical) {
                fx = clamp(pinchFocusX, 0f, displayWidth - 1f);
                fy = clamp(pinchFocusY, half, Math.max(half, displayHeight - half));
            } else {
                fx = clamp(pinchFocusX, half, Math.max(half, displayWidth - half));
                fy = clamp(pinchFocusY, 0f, displayHeight - 1f);
            }

            float[] xs;
            float[] ys;
            if (pinchVertical) {
                xs = new float[] {fx, fx};
                ys = new float[] {fy - half, fy + half};
            } else {
                xs = new float[] {fx - half, fx + half};
                ys = new float[] {fy, fy};
            }
            pinchXs = xs;
            pinchYs = ys;

            boolean ok;
            if (!wasOpen) {
                ok = sendMultiLocked(MotionEvent.ACTION_DOWN, 1,
                        new float[] {xs[0]}, new float[] {ys[0]}, pinchDownTime);
                if (ok) {
                    ok = sendMultiLocked(
                            MotionEvent.ACTION_POINTER_DOWN
                                    | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                            2, xs, ys, pinchDownTime);
                }
            } else {
                ok = true;
            }
            if (ok) {
                ok = sendMultiLocked(MotionEvent.ACTION_MOVE, 2, xs, ys, pinchDownTime);
            }
            timerHandler.removeCallbacks(pinchFinalizeRunnable);
            timerHandler.postDelayed(pinchFinalizeRunnable, 300L);
            Log.d(TAG, "scale span=" + pinchSpan + " focus=" + fx + "," + fy + " -> " + ok);
            return ok;
        }
    }

    private void finishStreamLocked() {
        if (!streamDown) {
            return;
        }
        if (displayId >= 0) {
            sendSingleLocked(MotionEvent.ACTION_CANCEL, streamX, streamY, streamDownTime);
        }
        streamDown = false;
    }

    private void finalizePinchLocked() {
        if (!pinchOpen) {
            return;
        }
        timerHandler.removeCallbacks(pinchFinalizeRunnable);
        pinchOpen = false;
        if (displayId < 0) {
            return;
        }
        sendMultiLocked(
                MotionEvent.ACTION_POINTER_UP
                        | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                2, pinchXs, pinchYs, pinchDownTime);
        sendMultiLocked(MotionEvent.ACTION_UP, 1,
                new float[] {pinchXs[0]}, new float[] {pinchYs[0]}, pinchDownTime);
    }

    private boolean sendMouseLocked(int action, long downTime, long eventTime,
            int buttonState, int actionButton, float hScroll, float vScroll) {
        if (displayId < 0 || inputManager == null || injectInputEvent == null) {
            return false;
        }
        MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        props.id = 0;
        props.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = clamp(cursorX, 0f, displayWidth - 1f);
        coords.y = clamp(cursorY, 0f, displayHeight - 1f);
        coords.pressure = (action == MotionEvent.ACTION_HOVER_MOVE
                || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_BUTTON_RELEASE) ? 0f : 1f;
        coords.size = 1f;
        if (hScroll != 0f || vScroll != 0f) {
            coords.setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll);
            coords.setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
        }
        MotionEvent event = MotionEvent.obtain(
                downTime, eventTime, action, 1,
                new MotionEvent.PointerProperties[] {props},
                new MotionEvent.PointerCoords[] {coords},
                0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            event.setSource(InputDevice.SOURCE_MOUSE);
            if (actionButton != 0 && setActionButton != null) {
                setActionButton.invoke(event, actionButton);
            }
            if (setDisplayId != null) {
                setDisplayId.invoke(event, displayId);
            }
            Object result = injectInputEvent.invoke(inputManager, event, INJECT_MODE_ASYNC);
            return Boolean.TRUE.equals(result);
        } catch (Throwable t) {
            Log.w(TAG, "Mouse injectInputEvent failed", t);
            return false;
        } finally {
            event.recycle();
        }
    }

    private boolean sendSingleLocked(int action, float x, float y, long downTime) {
        return sendMultiLocked(action, 1, new float[] {x}, new float[] {y}, downTime);
    }

    private boolean sendMultiLocked(int action, int pointerCount, float[] xs, float[] ys,
            long downTime) {
        if (displayId < 0 || inputManager == null || injectInputEvent == null) {
            return false;
        }
        MotionEvent.PointerProperties[] properties =
                new MotionEvent.PointerProperties[pointerCount];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[pointerCount];
        for (int i = 0; i < pointerCount; i++) {
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
            p.id = i;
            p.toolType = MotionEvent.TOOL_TYPE_FINGER;
            properties[i] = p;

            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
            c.x = xs[i];
            c.y = ys[i];
            c.pressure = 1f;
            c.size = 1f;
            coords[i] = c;
        }
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(
                downTime, now, action, pointerCount, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            if (setDisplayId != null) {
                setDisplayId.invoke(event, displayId);
            }
            Object result = injectInputEvent.invoke(inputManager, event, INJECT_MODE_ASYNC);
            return Boolean.TRUE.equals(result);
        } catch (Throwable t) {
            Log.w(TAG, "injectInputEvent failed", t);
            return false;
        } finally {
            event.recycle();
        }
    }

    private static float clamp(float value, float min, float max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}

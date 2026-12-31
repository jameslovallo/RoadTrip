package dev.freebuff.cardisplay;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import androidx.annotation.Keep;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Shizuku user service running as UID 2000 (shell).
 * It creates a trusted public virtual display, launches apps on it and injects touch.
 */
@Keep
public class VirtualDisplayService extends IVirtualDisplayService.Stub {
    private static final String TAG = "VdUserService";

    // VirtualDisplay hidden flags, matching scrcpy's NewDisplayCapture.
    private static final int FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
    private static final int FLAG_PRESENTATION = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION;
    private static final int FLAG_OWN_CONTENT_ONLY =
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    // FLAG_ROTATES_WITH_CONTENT (1 << 7) is intentionally not set: the car display
    // orientation stays fixed, and portrait-only apps are letterboxed instead.
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    private static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;
    private static final int FLAG_OWN_FOCUS = 1 << 14;
    private static final int FLAG_DEVICE_DISPLAY_GROUP = 1 << 15;

    private static final String DISPLAY_NAME = "VdAuto";
    private static final String WAKE_LOCK_TAG = "RoadTrip:virtual-display";
    private static final Pattern PACKAGE_NAME =
            Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");

    // A virtual display with its own display group has its own timeout. The lock screen
    // sets a 10 s timeout on Android 16/17, and a sleeping power group ignores a screen
    // wake lock. Refresh display activity well inside that window and wake the group if
    // it still turns off.
    private static final long KEEP_AWAKE_INTERVAL_MS = 4000L;
    private static final int USER_ACTIVITY_EVENT_OTHER = 0;
    private static final int WAKE_REASON_APPLICATION = 2;

    private final Object lock = new Object();
    private final InputInjector inputInjector;
    private final HandlerThread timerThread;
    private final Handler timerHandler;

    private Context appContext;
    private Context shellContext;
    private DisplayManager displayManager;
    private VirtualDisplay virtualDisplay;
    private PowerManager.WakeLock displayWakeLock;
    private Context displayContext;
    private PowerManager displayPowerManager;
    private Method wakeUpMethod;
    private Method userActivityMethod;
    private boolean wakeRequested;
    private boolean keepAwakeFailureLogged;
    private Surface outputSurface;
    private int displayId = -1;
    private int width = 1;
    private int height = 1;
    private int dpi = 160;

    private final Runnable keepAwakeRunnable = new Runnable() {
        @Override
        public void run() {
            synchronized (lock) {
                if (virtualDisplay == null || displayId < 0) {
                    return;
                }
                refreshDisplayAwakeLocked(displayId);
                timerHandler.postDelayed(this, KEEP_AWAKE_INTERVAL_MS);
            }
        }
    };

    @Keep
    public VirtualDisplayService(Context context) {
        this.appContext = context;
        this.timerThread = new HandlerThread("vd-inject-timer");
        this.timerThread.start();
        this.timerHandler = new Handler(timerThread.getLooper());
        this.inputInjector = new InputInjector(timerHandler);
        try {
            ensureInitialized();
        } catch (Throwable t) {
            Log.w(TAG, "Initialization deferred", t);
        }
    }

    @Keep
    public VirtualDisplayService() {
        this(null);
    }

    private void ensureInitialized() throws Exception {
        if (displayManager != null) {
            return;
        }
        Context base = createSystemContext(appContext);
        if (base == null) {
            throw new IllegalStateException("No context for the shell display manager");
        }
        shellContext = new ShellContext(base);
        Constructor<DisplayManager> constructor =
                DisplayManager.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        displayManager = constructor.newInstance(shellContext);
    }

    private static Context createSystemContext(Context fallback) {
        try {
            Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
            Object thread;
            try {
                thread = activityThreadClass.getMethod("currentActivityThread").invoke(null);
            } catch (Throwable ignored) {
                thread = null;
            }
            if (thread == null) {
                thread = activityThreadClass.getMethod("systemMain").invoke(null);
            }
            Object context = activityThreadClass.getMethod("getSystemContext").invoke(thread);
            if (context instanceof Context) {
                return (Context) context;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Could not get system context", t);
        }
        return fallback;
    }

    private int buildFlags() {
        int flags = FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY
                | FLAG_SUPPORTS_TOUCH | FLAG_DESTROY_CONTENT_ON_REMOVAL;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            flags |= FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED
                    | FLAG_TOUCH_FEEDBACK_DISABLED;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                flags |= FLAG_OWN_FOCUS | FLAG_DEVICE_DISPLAY_GROUP;
            }
        }
        return flags;
    }

    @Override
    public int createDisplay(Surface surface, int w, int h, int densityDpi) {
        synchronized (lock) {
            if (surface == null) {
                return -1;
            }
            try {
                ensureInitialized();
                releaseDisplayLocked();
                return createDisplayLocked(surface, w, h, densityDpi);
            } catch (Throwable t) {
                Log.e(TAG, "createDisplay failed", t);
                return -1;
            }
        }
    }

    private int createDisplayLocked(Surface surface, int w, int h, int densityDpi) {
        width = Math.max(1, w);
        height = Math.max(1, h);
        dpi = densityDpi > 0 ? densityDpi : 160;
        outputSurface = surface;

        List<Integer> attempts = new ArrayList<>();
        int full = buildFlags();
        attempts.add(full);
        if ((full & FLAG_TRUSTED) != 0) {
            attempts.add(full & ~FLAG_TRUSTED);
            attempts.add(full & ~(FLAG_TRUSTED | FLAG_OWN_FOCUS | FLAG_DEVICE_DISPLAY_GROUP
                    | FLAG_OWN_DISPLAY_GROUP));
        }
        attempts.add(FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY
                | FLAG_SUPPORTS_TOUCH);

        VirtualDisplay created = null;
        for (int flags : attempts) {
            try {
                created = displayManager.createVirtualDisplay(
                        DISPLAY_NAME, width, height, dpi, surface, flags);
                if (created != null) {
                    Log.i(TAG, "Display flags accepted: 0x" + Integer.toHexString(flags));
                    break;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Display flags rejected: 0x" + Integer.toHexString(flags), t);
            }
        }
        if (created == null) {
            Log.e(TAG, "createVirtualDisplay returned null");
            return -1;
        }

        virtualDisplay = created;
        displayId = created.getDisplay().getDisplayId();
        inputInjector.setDisplay(displayId, width, height);
        applyImePolicy(displayId);
        acquireDisplayWakeLockLocked(displayId);
        startDisplayKeepAwakeLocked(displayId);
        Log.i(TAG, "Created virtual display " + displayId + " "
                + width + "x" + height + "@" + dpi);
        return displayId;
    }

    @Override
    public int updateSurface(Surface surface, int w, int h, int densityDpi) {
        synchronized (lock) {
            if (surface == null || virtualDisplay == null || displayId < 0) {
                return -1;
            }
            try {
                int newWidth = Math.max(1, w);
                int newHeight = Math.max(1, h);
                int newDpi = densityDpi > 0 ? densityDpi : dpi;
                virtualDisplay.resize(newWidth, newHeight, newDpi);
                virtualDisplay.setSurface(surface);
                outputSurface = surface;
                width = newWidth;
                height = newHeight;
                dpi = newDpi;
                inputInjector.setDisplay(displayId, width, height);
                Log.i(TAG, "Resized display " + displayId + " to "
                        + width + "x" + height + "@" + dpi);
                return displayId;
            } catch (Throwable t) {
                Log.e(TAG, "updateSurface failed", t);
                return -1;
            }
        }
    }

    @Override
    public int resizeDisplay(int w, int h, int densityDpi) {
        synchronized (lock) {
            if (virtualDisplay == null || displayId < 0) {
                return -1;
            }
            int newWidth = Math.max(1, w);
            int newHeight = Math.max(1, h);
            int newDpi = densityDpi > 0 ? densityDpi : dpi;
            try {
                virtualDisplay.resize(newWidth, newHeight, newDpi);
                if (waitForDisplaySizeLocked(newWidth, newHeight, 250L)) {
                    width = newWidth;
                    height = newHeight;
                    dpi = newDpi;
                    inputInjector.setDisplay(displayId, width, height);
                    Log.i(TAG, "Resized display " + displayId + " to "
                            + width + "x" + height + "@" + dpi);
                    return displayId;
                }
                Log.w(TAG, "Display resize did not apply; recreating display");
            } catch (Throwable t) {
                Log.w(TAG, "Display resize failed; recreating display", t);
            }

            Surface surface = outputSurface;
            if (surface == null || !surface.isValid()) {
                Log.e(TAG, "Cannot recreate display: output surface is gone");
                return -1;
            }
            releaseDisplayLocked();
            try {
                ensureInitialized();
                int id = createDisplayLocked(surface, newWidth, newHeight, newDpi);
                if (id >= 0) {
                    Log.i(TAG, "Recreated display " + id + " at "
                            + newWidth + "x" + newHeight + "@" + newDpi);
                }
                return id;
            } catch (Throwable t) {
                Log.e(TAG, "Display recreate failed", t);
                return -1;
            }
        }
    }

    private boolean waitForDisplaySizeLocked(int w, int h, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (true) {
            try {
                Display display = virtualDisplay.getDisplay();
                if (display != null) {
                    Display.Mode mode = display.getMode();
                    if (mode != null && mode.getPhysicalWidth() == w
                            && mode.getPhysicalHeight() == h) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (SystemClock.uptimeMillis() >= deadline) {
                return false;
            }
            SystemClock.sleep(20L);
        }
    }

    @Override
    public void releaseDisplay() {
        synchronized (lock) {
            releaseDisplayLocked();
            outputSurface = null;
        }
    }

    private void releaseDisplayLocked() {
        timerHandler.removeCallbacks(keepAwakeRunnable);
        wakeRequested = false;
        keepAwakeFailureLogged = false;
        displayContext = null;
        displayPowerManager = null;
        inputInjector.clearDisplay();
        releaseDisplayWakeLockLocked();
        if (virtualDisplay != null) {
            try {
                virtualDisplay.setSurface(null);
            } catch (Throwable ignored) {
            }
            try {
                virtualDisplay.release();
            } catch (Throwable t) {
                Log.w(TAG, "release failed", t);
            }
            virtualDisplay = null;
        }
        displayId = -1;
    }

    @Override
    public String launchHome() {
        int id = currentDisplayId();
        if (id < 0) {
            return "ERROR: no virtual display";
        }
        String home = runAmStart(id,
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME",
                "--activity-multiple-task");
        if (isAmError(home)) {
            Log.w(TAG, "HOME launch failed: " + home);
            String fallback = launchApp("com.android.settings");
            return "HOME failed: " + home.trim() + "\nFallback Settings: " + fallback;
        }
        Log.i(TAG, "HOME launch: " + home);
        return home.trim();
    }

    @Override
    public String launchApp(String packageName) {
        int id = currentDisplayId();
        if (id < 0) {
            return "ERROR: no virtual display";
        }
        if (packageName == null || !PACKAGE_NAME.matcher(packageName).matches()) {
            return "ERROR: invalid package name";
        }
        try {
            ensureInitialized();
            String component = resolveLauncherComponent(packageName);
            if (component == null) {
                return "ERROR: no launcher activity for " + packageName;
            }
            String output = runAmStart(id, "-n", component);
            Log.i(TAG, "launchApp " + component + ": " + output);
            return output.trim();
        } catch (Throwable t) {
            Log.e(TAG, "launchApp failed", t);
            return "ERROR: " + t;
        }
    }

    private String resolveLauncherComponent(String packageName) {
        try {
            PackageManager pm = shellContext.getPackageManager();
            Intent intent = pm.getLaunchIntentForPackage(packageName);
            if (intent != null && intent.getComponent() != null) {
                return intent.getComponent().flattenToShortString();
            }
        } catch (Throwable t) {
            Log.w(TAG, "PackageManager launch lookup failed", t);
        }
        String output = runCommand("/system/bin/cmd", "package", "resolve-activity",
                "--brief", "--user", "current", "-c", "android.intent.category.LAUNCHER",
                packageName);
        if (output != null) {
            String[] lines = output.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.contains("/") && !line.startsWith("priority=")
                        && !line.startsWith("packageName=")) {
                    return line;
                }
            }
        }
        return null;
    }

    private String runAmStart(int id, String... intentArgs) {
        List<String> args = new ArrayList<>();
        args.add("/system/bin/am");
        args.add("start");
        args.add("--user");
        args.add("current");
        args.add("--display");
        args.add(String.valueOf(id));
        args.add("--windowingMode");
        args.add("1");
        for (String arg : intentArgs) {
            args.add(arg);
        }
        String output = runCommand(args.toArray(new String[0]));
        if (output != null && output.contains("Unknown option")) {
            // Older am builds may not accept --windowingMode.
            args = new ArrayList<>();
            args.add("/system/bin/am");
            args.add("start");
            args.add("--user");
            args.add("current");
            args.add("--display");
            args.add(String.valueOf(id));
            for (String arg : intentArgs) {
                args.add(arg);
            }
            output = runCommand(args.toArray(new String[0]));
        }
        return output != null ? output : "ERROR: am produced no output";
    }

    private static boolean isAmError(String output) {
        if (output == null) {
            return true;
        }
        return output.contains("Error") || output.contains("Exception")
                || output.contains("does not exist") || output.contains("Permission Denial");
    }

    private static String runCommand(String... command) {
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            process = builder.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            int exit = process.waitFor();
            if (exit != 0 && output.length() == 0) {
                output.append("ERROR: exit ").append(exit);
            }
            return output.toString();
        } catch (Throwable t) {
            return "ERROR: " + t;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    private int currentDisplayId() {
        synchronized (lock) {
            return displayId;
        }
    }

    /**
     * Keeps the virtual display awake. The display has its own display group, so on
     * Android 16+ the default wake lock (tied to the phone display group) does not
     * keep it on, and its power group sleeps after the screen timeout. A wake lock
     * tied to this display ID holds the virtual display's power group awake.
     */
    private void acquireDisplayWakeLockLocked(int id) {
        releaseDisplayWakeLockLocked();
        attachDisplayPowerLocked();
        try {
            PowerManager.WakeLock lock = createDisplayWakeLockLocked(id);
            if (lock == null) {
                Log.w(TAG, "Display wake lock returned null");
                return;
            }
            lock.setReferenceCounted(false);
            lock.acquire();
            displayWakeLock = lock;
            Log.i(TAG, "Display wake lock acquired for display " + id);
        } catch (Throwable t) {
            Log.w(TAG, "Could not acquire display wake lock", t);
        }
    }

    /** PowerManager for the virtual display, so activity updates target its power group. */
    private void attachDisplayPowerLocked() {
        displayContext = null;
        displayPowerManager = null;
        Display display = currentDisplayLocked();
        if (display == null) {
            return;
        }
        try {
            displayContext = shellContext.createDisplayContext(display);
            displayPowerManager = (PowerManager) displayContext.getSystemService(
                    Context.POWER_SERVICE);
        } catch (Throwable t) {
            Log.w(TAG, "Could not create display context", t);
            displayContext = null;
            displayPowerManager = null;
        }
    }

    private PowerManager.WakeLock createDisplayWakeLockLocked(int id) throws Exception {
        if (displayPowerManager != null) {
            try {
                // On Android 16+ this is scoped to the display of this context.
                return displayPowerManager.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK, WAKE_LOCK_TAG);
            } catch (Throwable t) {
                Log.w(TAG, "Display context wake lock failed", t);
            }
        }
        PowerManager powerManager =
                (PowerManager) shellContext.getSystemService(Context.POWER_SERVICE);
        if (powerManager == null) {
            return null;
        }
        Method newWakeLock = PowerManager.class.getMethod(
                "newWakeLock", int.class, String.class, int.class);
        return (PowerManager.WakeLock) newWakeLock.invoke(
                powerManager, PowerManager.SCREEN_BRIGHT_WAKE_LOCK, WAKE_LOCK_TAG, id);
    }

    private Display currentDisplayLocked() {
        try {
            return virtualDisplay != null ? virtualDisplay.getDisplay() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private void startDisplayKeepAwakeLocked(int id) {
        keepAwakeFailureLogged = false;
        wakeRequested = false;
        timerHandler.removeCallbacks(keepAwakeRunnable);
        refreshDisplayAwakeLocked(id);
        timerHandler.postDelayed(keepAwakeRunnable, KEEP_AWAKE_INTERVAL_MS);
        Log.i(TAG, "Display keep-awake started for display " + id);
    }

    private void refreshDisplayAwakeLocked(int id) {
        Display display = currentDisplayLocked();
        if (display == null) {
            return;
        }
        boolean on = display.getState() == Display.STATE_ON;
        if (!on) {
            if (!wakeRequested) {
                wakeRequested = true;
                Log.i(TAG, "Waking sleeping virtual display " + id);
            }
            wakeDisplayGroupLocked(id);
        } else if (wakeRequested) {
            wakeRequested = false;
            Log.i(TAG, "Virtual display " + id + " is awake");
        }
        markDisplayUserActivityLocked();
    }

    /** Wakes the virtual display's power group. Requires DEVICE_POWER, which shell has. */
    private void wakeDisplayGroupLocked(int id) {
        try {
            PowerManager powerManager =
                    (PowerManager) shellContext.getSystemService(Context.POWER_SERVICE);
            if (powerManager == null) {
                return;
            }
            if (wakeUpMethod == null) {
                wakeUpMethod = PowerManager.class.getMethod(
                        "wakeUp", long.class, int.class, String.class, int.class);
            }
            wakeUpMethod.invoke(powerManager, SystemClock.uptimeMillis(),
                    WAKE_REASON_APPLICATION, WAKE_LOCK_TAG, id);
        } catch (Throwable t) {
            logKeepAwakeFailureLocked("Could not wake virtual display " + id, t);
        }
    }

    /** Resets the inactivity timer of the virtual display's power group. */
    private void markDisplayUserActivityLocked() {
        if (displayPowerManager == null) {
            return;
        }
        try {
            if (userActivityMethod == null) {
                userActivityMethod = PowerManager.class.getMethod(
                        "userActivity", long.class, int.class, int.class);
            }
            userActivityMethod.invoke(displayPowerManager, SystemClock.uptimeMillis(),
                    USER_ACTIVITY_EVENT_OTHER, 0);
        } catch (Throwable t) {
            logKeepAwakeFailureLocked("Could not refresh display activity", t);
        }
    }

    private void logKeepAwakeFailureLocked(String message, Throwable t) {
        if (keepAwakeFailureLogged) {
            return;
        }
        keepAwakeFailureLogged = true;
        Log.w(TAG, message, t);
    }

    private void releaseDisplayWakeLockLocked() {
        PowerManager.WakeLock lock = displayWakeLock;
        displayWakeLock = null;
        if (lock == null) {
            return;
        }
        try {
            if (lock.isHeld()) {
                lock.release();
                Log.i(TAG, "Display wake lock released");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Display wake lock release failed", t);
        }
    }

    /** Shows the keyboard on the phone's main display, not on the virtual display. */
    private void applyImePolicy(int id) {
        try {
            Class<?> windowManagerGlobal = Class.forName("android.view.WindowManagerGlobal");
            Method getService = windowManagerGlobal.getDeclaredMethod(
                    "getWindowManagerService");
            getService.setAccessible(true);
            Object windowManager = getService.invoke(null);
            Class<?> iWindowManager = Class.forName("android.view.IWindowManager");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // DISPLAY_IME_POLICY_FALLBACK_DISPLAY: the IME uses the default display.
                Method setPolicy = iWindowManager.getMethod(
                        "setDisplayImePolicy", int.class, int.class);
                setPolicy.invoke(windowManager, id, 1);
                Log.d(TAG, "Set fallback IME policy for display " + id);
            } else {
                // Pre-Android 12: false keeps the IME off the virtual display.
                Method setShow = iWindowManager.getMethod(
                        "setShouldShowIme", int.class, boolean.class);
                setShow.invoke(windowManager, id, false);
                Log.d(TAG, "Disabled local IME for display " + id);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Could not set IME policy: " + t);
        }
    }

    @Override
    public boolean touchDown(float x, float y) {
        return inputInjector.touchDown(x, y);
    }

    @Override
    public boolean touchMove(float x, float y) {
        return inputInjector.touchMove(x, y);
    }

    @Override
    public boolean touchUp(float x, float y) {
        return inputInjector.touchUp(x, y);
    }

    @Override
    public boolean tap(float x, float y) {
        return inputInjector.tap(x, y);
    }

    @Override
    public boolean swipe(float x1, float y1, float x2, float y2, int durationMs) {
        return inputInjector.swipe(x1, y1, x2, y2, durationMs);
    }

    @Override
    public boolean scale(float focusX, float focusY, float scaleFactor) {
        return inputInjector.scale(focusX, focusY, scaleFactor);
    }

    @Override
    public boolean pressBack() {
        return inputInjector.pressBack();
    }

    @Override
    public float[] trackpadMove(float dx, float dy) {
        return inputInjector.trackpadMove(dx, dy);
    }

    @Override
    public boolean trackpadClick() {
        return inputInjector.trackpadClick();
    }

    @Override
    public boolean trackpadDown() {
        return inputInjector.trackpadDown();
    }

    @Override
    public boolean trackpadUp() {
        return inputInjector.trackpadUp();
    }

    @Override
    public boolean trackpadScroll(float dx, float dy) {
        return inputInjector.trackpadScroll(dx, dy);
    }

    @Override
    public float[] getCursorPosition() {
        return inputInjector.getCursorPosition();
    }

    /**
     * Returns "address\nname" for the Bluetooth device that looks like the connected car,
     * or an empty string if none is found. Shell UID has BLUETOOTH_CONNECT.
     */
    @Override
    public String getVehicleBluetoothInfo() {
        Context context = shellContext != null ? shellContext : appContext;
        if (context == null) {
            return "";
        }
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            if (manager == null) {
                return "";
            }
            Map<String, BluetoothDevice> devices = new LinkedHashMap<>();
            int[] profiles = { BluetoothProfile.HEADSET, BluetoothProfile.A2DP };
            for (int profile : profiles) {
                List<BluetoothDevice> connected = manager.getConnectedDevices(profile);
                if (connected == null) {
                    continue;
                }
                for (BluetoothDevice device : connected) {
                    addBluetoothDevice(devices, device);
                }
            }
            // Some builds return an empty profile list. Check bonded devices directly.
            BluetoothAdapter adapter = manager.getAdapter();
            if (adapter != null) {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice device : bonded) {
                        if (bluetoothDeviceConnected(device)) {
                            addBluetoothDevice(devices, device);
                        }
                    }
                }
            }
            // A car kit is preferred over headphones so the key stays the same when
            // other Bluetooth audio devices are also connected.
            BluetoothDevice best = null;
            String bestAddress = "";
            int bestRank = Integer.MAX_VALUE;
            for (Map.Entry<String, BluetoothDevice> entry : devices.entrySet()) {
                BluetoothDevice device = entry.getValue();
                int rank = bluetoothVehicleRank(device);
                if (best == null || rank < bestRank
                        || (rank == bestRank && entry.getKey().compareTo(bestAddress) < 0)) {
                    best = device;
                    bestAddress = entry.getKey();
                    bestRank = rank;
                }
            }
            if (best == null) {
                return "";
            }
            return bluetoothDeviceInfo(best);
        } catch (Throwable t) {
            Log.w(TAG, "Bluetooth vehicle lookup failed", t);
        }
        return "";
    }

    private static void addBluetoothDevice(Map<String, BluetoothDevice> devices,
            BluetoothDevice device) {
        if (device == null) {
            return;
        }
        try {
            String address = device.getAddress();
            if (address != null && !address.isEmpty() && !devices.containsKey(address)) {
                devices.put(address, device);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Lower rank means more likely to be the car head unit. */
    private static int bluetoothVehicleRank(BluetoothDevice device) {
        try {
            BluetoothClass bluetoothClass = device.getBluetoothClass();
            if (bluetoothClass != null) {
                int deviceClass = bluetoothClass.getDeviceClass();
                if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO) {
                    return 0;
                }
                if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE) {
                    return 1;
                }
                if (bluetoothClass.getMajorDeviceClass()
                        == BluetoothClass.Device.Major.AUDIO_VIDEO) {
                    return 2;
                }
            }
        } catch (Throwable ignored) {
        }
        return 3;
    }

    private static boolean bluetoothDeviceConnected(BluetoothDevice device) {
        if (device == null) {
            return false;
        }
        try {
            Method method = BluetoothDevice.class.getMethod("isConnected");
            Object result = method.invoke(device);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String bluetoothDeviceInfo(BluetoothDevice device) {
        if (device == null) {
            return "";
        }
        try {
            String address = device.getAddress();
            if (address == null || address.isEmpty()) {
                return "";
            }
            String name = "";
            try {
                String raw = device.getName();
                if (raw != null) {
                    name = raw.replace('\n', ' ').replace('\r', ' ').trim();
                }
            } catch (Throwable ignored) {
            }
            return address + "\n" + name;
        } catch (Throwable ignored) {
            return "";
        }
    }

    @Override
    public void destroy() {
        synchronized (lock) {
            releaseDisplayLocked();
        }
        inputInjector.close();
        timerThread.quitSafely();
        SystemClock.sleep(50L);
        System.exit(0);
    }
}

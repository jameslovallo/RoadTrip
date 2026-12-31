package dev.freebuff.cardisplay.auto;

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.car.app.AppManager;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.SurfaceCallback;
import androidx.car.app.SurfaceContainer;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.hardware.CarHardwareManager;
import androidx.car.app.hardware.common.CarValue;
import androidx.car.app.hardware.info.Model;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.freebuff.cardisplay.DisplayCompositor;
import dev.freebuff.cardisplay.IVirtualDisplayService;
import dev.freebuff.cardisplay.ShizukuManager;
import dev.freebuff.cardisplay.TrackpadCursorState;
import dev.freebuff.cardisplay.VehicleState;

/**
 * NavigationTemplate screen that shows a Shizuku-owned virtual display and forwards touch.
 * The virtual display size follows the visible area reported by the car host.
 */
public final class MirrorScreen extends Screen
        implements SurfaceCallback, ShizukuManager.Listener {
    private static final String TAG = "MirrorScreen";
    private static final int DEFAULT_DPI = 160;
    private static final long RESIZE_DEBOUNCE_MS = 150L;
    private static final long HOME_LAUNCH_DELAY_MS = 200L;
    private static final int FLING_DURATION_MS = 200;
    private static final float FLING_SECONDS = 0.2f;

    private interface HelperCall {
        boolean run(IVirtualDisplayService service) throws Exception;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "vd-helper");
        thread.setDaemon(true);
        return thread;
    });
    private final TrackpadCursorState.Listener cursorListener;
    private final VehicleState.Listener vehicleListener;

    private final Rect visibleArea = new Rect();
    private final Rect stableArea = new Rect();
    private final Rect safeArea = new Rect();
    private final Rect viewport = new Rect();

    private SurfaceContainer container;
    private Surface aaSurface;
    private DisplayCompositor compositor;
    private int displayId = -1;
    private int displayWidth;
    private int displayHeight;
    private int displayDpi = DEFAULT_DPI;
    private boolean pendingAttach;
    private boolean destroyed;
    private PowerManager.WakeLock wakeLock;
    private String vehicleKey;
    private String vehicleLabel;
    private String modelLabel = "";
    private String modelKey = "";
    private String bluetoothAddress = "";
    private String bluetoothLabel = "";
    private long vehicleDelayMs;
    private boolean displayAutoLaunched;
    private String launchedDefaultPackage = "";
    private boolean vehicleIdentityChecking;
    private boolean vehicleIdentityResolved;
    private boolean vehicleLookupScheduled;
    private int vehicleLookupAttempts;
    private boolean carModelRequested;
    private boolean cursorVisible;
    private float cursorXFraction = 0.5f;
    private float cursorYFraction = 0.5f;

    // Touch state lives in virtual-display pixel coordinates.
    private boolean hasAnchor;
    private float anchorX;
    private float anchorY;
    private boolean dragging;
    private float dragX;
    private float dragY;
    private long lastScaleTime;

    private final Runnable resizeRunnable = new Runnable() {
        @Override
        public void run() {
            applySurfaceLayout();
        }
    };
    private final Runnable autoLaunchRunnable = new Runnable() {
        @Override
        public void run() {
            launchForDisplay();
        }
    };

    public MirrorScreen(@NonNull CarContext carContext) {
        super(carContext);
        // Every connection starts as an unnamed pending vehicle. The key changes to a
        // stable Bluetooth or model key when the identity becomes known.
        vehicleKey = "pending:" + UUID.randomUUID();
        vehicleLabel = "Android Auto";
        vehicleDelayMs = VehicleState.getDelay(carContext, vehicleKey);
        VehicleState.register(carContext, this, vehicleKey, vehicleLabel);
        vehicleListener = () -> main.post(() -> {
            if (destroyed) {
                return;
            }
            String activeKey = VehicleState.getActiveKey(this);
            if (activeKey != null && !activeKey.equals(vehicleKey)) {
                vehicleKey = activeKey;
                if (activeKey.startsWith("pending:")) {
                    onVehicleReset();
                }
            }
            applyVehicleDelay(VehicleState.getDelay(getCarContext(), vehicleKey));
        });
        VehicleState.addListener(vehicleListener);
        cursorListener = (visible, xFraction, yFraction) -> main.post(() -> {
            if (destroyed) {
                return;
            }
            cursorVisible = visible;
            cursorXFraction = xFraction;
            cursorYFraction = yFraction;
            if (compositor != null) {
                compositor.setCursor(visible, xFraction, yFraction);
            }
        });
        carContext.getCarService(AppManager.class).setSurfaceCallback(this);
        ShizukuManager.get().init(carContext);
        TrackpadCursorState.setListener(cursorListener);
        ShizukuManager.get().addListener(this);
        startVehicleIdentityLookup();
        startCarModelLookup();
        getLifecycle().addObserver((LifecycleEventObserver) (source, event) -> {
            if (event == Lifecycle.Event.ON_DESTROY) {
                cleanup();
            }
        });
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        // NavigationTemplate needs a non-empty action strip. Action.PAN is dropped by
        // the host when no pan-mode listener is set, so the strip renders nothing and
        // takes no screen space. Without an action strip the template fails to load.
        return new NavigationTemplate.Builder()
                .setActionStrip(new ActionStrip.Builder().addAction(Action.PAN).build())
                .build();
    }

    @Override
    public void onHelperStateChanged() {
        if (destroyed) {
            return;
        }
        startVehicleIdentityLookup();
        if (compositor == null || aaSurface == null) {
            return;
        }
        if (ShizukuManager.get().getService() == null) {
            // The helper process died. The old display is gone.
            displayId = -1;
            pendingAttach = true;
            dragging = false;
            return;
        }
        if (pendingAttach || displayId < 0) {
            bindOrAttach(true);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Car surface callbacks
    // ---------------------------------------------------------------------------------------

    @Override
    public void onSurfaceAvailable(@NonNull SurfaceContainer surfaceContainer) {
        if (destroyed) {
            return;
        }
        Surface surface = surfaceContainer.getSurface();
        if (surface == null) {
            Log.w(TAG, "onSurfaceAvailable: surface is null");
            return;
        }
        Log.i(TAG, "onSurfaceAvailable: " + surfaceContainer);
        Surface previousSurface = aaSurface;
        // A surface can be sent again with a new size while still alive.
        teardownDisplay(true, previousSurface != null && previousSurface != surface);
        container = surfaceContainer;
        aaSurface = surface;
        int width = Math.max(1, surfaceContainer.getWidth());
        int height = Math.max(1, surfaceContainer.getHeight());
        visibleArea.set(0, 0, width, height);
        stableArea.set(visibleArea);
        safeArea.set(visibleArea);
        displayDpi = surfaceContainer.getDpi() > 0 ? surfaceContainer.getDpi() : DEFAULT_DPI;
        displayWidth = width;
        displayHeight = height;
        resetTouchState();
        applySurfaceLayout();
        acquireWakeLock();
    }

    @Override
    public void onVisibleAreaChanged(@NonNull Rect rect) {
        if (rect.isEmpty()) {
            Log.w(TAG, "onVisibleAreaChanged: empty rect, ignored");
            return;
        }
        visibleArea.set(rect);
        Log.d(TAG, "onVisibleAreaChanged: " + rect + " display="
                + displayWidth + "x" + displayHeight);
        applySafeAreaChange();
    }

    @Override
    public void onStableAreaChanged(@NonNull Rect rect) {
        if (rect.isEmpty()) {
            Log.w(TAG, "onStableAreaChanged: empty rect, ignored");
            return;
        }
        stableArea.set(rect);
        Log.d(TAG, "onStableAreaChanged: " + rect + " display="
                + displayWidth + "x" + displayHeight);
        applySafeAreaChange();
    }

    /**
     * Combines the areas reported by the host. The taskbar and media cards can show up in
     * either callback, so the mirrored desktop must stay inside both.
     */
    private void applySafeAreaChange() {
        if (container == null) {
            return;
        }
        int surfaceWidth = Math.max(1, container.getWidth());
        int surfaceHeight = Math.max(1, container.getHeight());
        safeArea.set(0, 0, surfaceWidth, surfaceHeight);
        if (!visibleArea.isEmpty()) {
            safeArea.intersect(visibleArea);
        }
        if (!stableArea.isEmpty()) {
            safeArea.intersect(stableArea);
        }
        if (safeArea.isEmpty()) {
            safeArea.set(0, 0, surfaceWidth, surfaceHeight);
        }
        Log.d(TAG, "Safe area: " + safeArea + " visible=" + visibleArea
                + " stable=" + stableArea);
        if (compositor == null || aaSurface == null) {
            return;
        }
        if (safeArea.width() == displayWidth && safeArea.height() == displayHeight) {
            applyViewport(safeArea);
            return;
        }
        // Keep the old viewport until the display has its new size. Otherwise the
        // picture is stretched while the resize is pending or if the resize fails.
        main.removeCallbacks(resizeRunnable);
        main.postDelayed(resizeRunnable, RESIZE_DEBOUNCE_MS);
    }

    @Override
    public void onSurfaceDestroyed(@NonNull SurfaceContainer surfaceContainer) {
        Log.i(TAG, "onSurfaceDestroyed: " + surfaceContainer);
        if (aaSurface == null) {
            return;
        }
        teardownDisplay(true, true);
        releaseWakeLock();
    }

    /** Keeps the phone awake while the car mirror is active so the virtual display stays on. */
    @SuppressWarnings("deprecation")
    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        try {
            PowerManager powerManager = (PowerManager) getCarContext()
                    .getSystemService(Context.POWER_SERVICE);
            if (powerManager == null) {
                return;
            }
            if (wakeLock == null) {
                wakeLock = powerManager.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "RoadTrip:mirror");
                wakeLock.setReferenceCounted(false);
            }
            wakeLock.acquire();
            Log.i(TAG, "Wake lock acquired");
        } catch (Throwable t) {
            Log.w(TAG, "Wake lock acquire failed", t);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock == null) {
            return;
        }
        try {
            if (wakeLock.isHeld()) {
                wakeLock.release();
                Log.i(TAG, "Wake lock released");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Wake lock release failed", t);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Surface / display lifecycle
    // ---------------------------------------------------------------------------------------

    private void applySurfaceLayout() {
        if (destroyed || aaSurface == null || container == null) {
            return;
        }
        Rect targetArea = new Rect(safeArea);
        int targetWidth = Math.max(1, targetArea.width());
        int targetHeight = Math.max(1, targetArea.height());
        int targetDpi = displayDpi > 0 ? displayDpi : DEFAULT_DPI;

        if (compositor == null) {
            ensureCompositor(targetWidth, targetHeight, targetDpi, targetArea);
            if (compositor == null) {
                return;
            }
            bindOrAttach(true);
            return;
        }

        if (displayId < 0) {
            bindOrAttach(true);
            return;
        }

        if (targetWidth == displayWidth && targetHeight == displayHeight) {
            applyViewport(targetArea);
            return;
        }

        IVirtualDisplayService service = ShizukuManager.get().getService();
        if (service == null) {
            recreateCompositor(targetWidth, targetHeight, targetDpi, targetArea);
            return;
        }

        int previousId = displayId;
        int id;
        try {
            id = service.resizeDisplay(targetWidth, targetHeight, targetDpi);
        } catch (Throwable t) {
            Log.e(TAG, "Resize call failed", t);
            id = -1;
        }
        if (id >= 0) {
            displayId = id;
            displayWidth = targetWidth;
            displayHeight = targetHeight;
            displayDpi = targetDpi;
            compositor.setInputSize(targetWidth, targetHeight);
            applyViewport(targetArea);
            applyCursorConfig();
            dragging = false;
            Log.i(TAG, "Resized display " + displayId + " to "
                    + targetWidth + "x" + targetHeight + "@" + targetDpi);
            if (displayId != previousId) {
                scheduleAutoLaunch(0L);
            }
            return;
        }

        // Fallback: replace the virtual display on the same input surface.
        Log.w(TAG, "Resize failed; recreating display");
        try {
            compositor.setInputSize(targetWidth, targetHeight);
            id = service.createDisplay(compositor.getInputSurface(),
                    targetWidth, targetHeight, targetDpi);
        } catch (Throwable t) {
            Log.e(TAG, "Display recreate call failed", t);
            id = -1;
        }
        if (id >= 0) {
            displayId = id;
            displayWidth = targetWidth;
            displayHeight = targetHeight;
            displayDpi = targetDpi;
            compositor.setInputSize(targetWidth, targetHeight);
            applyViewport(targetArea);
            applyCursorConfig();
            dragging = false;
            pendingAttach = false;
            Log.i(TAG, "Recreated display " + displayId + " at "
                    + targetWidth + "x" + targetHeight + "@" + targetDpi);
            scheduleAutoLaunch(0L);
            return;
        }
        compositor.setInputSize(displayWidth, displayHeight);
        Log.e(TAG, "Resize and recreate failed; keeping old display");
    }

    private void applyViewport(Rect area) {
        viewport.set(area);
        if (compositor != null) {
            compositor.setViewport(area);
        }
    }

    private void applyCursorConfig() {
        if (compositor == null) {
            return;
        }
        float density = displayDpi > 0 ? displayDpi / 160f : 1f;
        compositor.setCursorSize(24f * density);
        compositor.setCursor(cursorVisible, cursorXFraction, cursorYFraction);
    }

    private void ensureCompositor(int width, int height, int dpi, Rect area) {
        if (compositor != null || aaSurface == null || container == null) {
            return;
        }
        try {
            compositor = new DisplayCompositor(aaSurface, container.getWidth(),
                    container.getHeight(), width, height, area);
            displayWidth = width;
            displayHeight = height;
            displayDpi = dpi;
            viewport.set(area);
            applyCursorConfig();
            compositor.setVideoDelayMs(vehicleDelayMs);
        } catch (Throwable t) {
            compositor = null;
            Log.e(TAG, "Could not create compositor", t);
        }
    }

    private void recreateCompositor(int width, int height, int dpi, Rect area) {
        if (aaSurface == null || container == null) {
            return;
        }
        DisplayCompositor next;
        try {
            next = new DisplayCompositor(aaSurface, container.getWidth(), container.getHeight(),
                    width, height, area);
        } catch (Throwable t) {
            Log.e(TAG, "Could not rebuild compositor", t);
            return;
        }
        DisplayCompositor old = compositor;
        compositor = next;
        displayWidth = width;
        displayHeight = height;
        displayDpi = dpi;
        viewport.set(area);
        applyCursorConfig();
        compositor.setVideoDelayMs(vehicleDelayMs);
        dragging = false;
        pendingAttach = true;
        if (old != null) {
            old.release();
        }
        ShizukuManager.get().init(getCarContext());
        ShizukuManager.get().bind(getCarContext());
        Log.i(TAG, "Rebuilt compositor for " + width + "x" + height + ", waiting for helper");
    }

    private void bindOrAttach(boolean launchHome) {
        if (compositor == null || aaSurface == null) {
            return;
        }
        IVirtualDisplayService service = ShizukuManager.get().getService();
        if (service == null) {
            pendingAttach = true;
            ShizukuManager.get().init(getCarContext());
            ShizukuManager.get().bind(getCarContext());
            Log.i(TAG, "Waiting for Shizuku helper");
            return;
        }
        boolean wasNew = displayId < 0;
        int id;
        try {
            if (wasNew) {
                id = service.createDisplay(compositor.getInputSurface(),
                        displayWidth, displayHeight, displayDpi);
            } else {
                id = service.updateSurface(compositor.getInputSurface(),
                        displayWidth, displayHeight, displayDpi);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Helper display call failed", t);
            id = -1;
        }
        if (id < 0) {
            Log.e(TAG, "Helper could not attach the display");
            return;
        }
        displayId = id;
        pendingAttach = false;
        Log.i(TAG, (wasNew ? "Created" : "Updated") + " display " + id + " "
                + displayWidth + "x" + displayHeight + "@" + displayDpi);
        if (wasNew && launchHome) {
            scheduleAutoLaunch(HOME_LAUNCH_DELAY_MS);
        }
    }

    private void teardownDisplay(boolean releaseDisplay, boolean releaseOutputSurface) {
        main.removeCallbacks(resizeRunnable);
        main.removeCallbacks(autoLaunchRunnable);
        displayAutoLaunched = false;
        launchedDefaultPackage = "";
        DisplayCompositor oldCompositor = compositor;
        compositor = null;
        if (oldCompositor != null) {
            oldCompositor.release();
        }
        if (releaseDisplay) {
            IVirtualDisplayService service = ShizukuManager.get().getService();
            if (service != null) {
                try {
                    service.releaseDisplay();
                } catch (Throwable t) {
                    Log.w(TAG, "releaseDisplay failed", t);
                }
            }
        }
        Surface oldSurface = aaSurface;
        aaSurface = null;
        if (releaseOutputSurface && oldSurface != null) {
            try {
                oldSurface.release();
            } catch (Throwable ignored) {
            }
        }
        container = null;
        displayId = -1;
        pendingAttach = false;
        displayWidth = 0;
        displayHeight = 0;
        safeArea.setEmpty();
        viewport.setEmpty();
        resetTouchState();
    }

    private void cleanup() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        VehicleState.removeListener(vehicleListener);
        VehicleState.unregister(this);
        teardownDisplay(true, true);
        releaseWakeLock();
        TrackpadCursorState.setListener(null);
        cursorVisible = false;
        ShizukuManager.get().removeListener(this);
        io.shutdownNow();
    }

    private String chooseAutoLabel() {
        if (modelLabel != null && !modelLabel.isEmpty()) {
            return modelLabel;
        }
        if (bluetoothLabel != null && !bluetoothLabel.isEmpty()) {
            return bluetoothLabel;
        }
        return "Android Auto";
    }

    private void applyResolvedIdentity() {
        if (destroyed) {
            return;
        }
        if (vehicleKey.startsWith("manual:")) {
            VehicleState.linkVehicleAlias(getCarContext(), vehicleKey, bluetoothAddress, modelKey);
            return;
        }
        String resolved = VehicleState.resolveVehicleKey(getCarContext(), bluetoothAddress,
                modelKey);
        if (resolved == null || resolved.isEmpty()) {
            return;
        }
        String previousKey = vehicleKey;
        boolean keyChanged = !resolved.equals(vehicleKey);
        vehicleKey = resolved;
        vehicleLabel = chooseAutoLabel();
        VehicleState.update(getCarContext(), this, vehicleKey, vehicleLabel);
        if (keyChanged) {
            VehicleState.migratePendingVehicle(getCarContext(), previousKey, vehicleKey);
            applyVehicleDelay(VehicleState.getDelay(getCarContext(), vehicleKey));
            maybeLaunchDefaultAfterResolve();
        }
    }

    /** Restarts identity lookup after a connected vehicle was deleted and reset. */
    private void onVehicleReset() {
        vehicleIdentityResolved = false;
        vehicleIdentityChecking = false;
        vehicleLookupAttempts = 0;
        bluetoothAddress = "";
        bluetoothLabel = "";
        String autoLabel = chooseAutoLabel();
        if (!autoLabel.equals(vehicleLabel)) {
            vehicleLabel = autoLabel;
            VehicleState.update(getCarContext(), this, vehicleKey, vehicleLabel);
        }
        if (!modelKey.isEmpty()) {
            applyResolvedIdentity();
        }
        startVehicleIdentityLookup();
    }

    private void startCarModelLookup() {
        if (carModelRequested || destroyed) {
            return;
        }
        carModelRequested = true;
        try {
            CarHardwareManager hardware = getCarContext().getCarService(CarHardwareManager.class);
            if (hardware == null) {
                return;
            }
            hardware.getCarInfo().fetchModel(getCarContext().getMainExecutor(), model -> {
                if (model == null || destroyed) {
                    return;
                }
                String manufacturer = carString(model.getManufacturer());
                String name = carString(model.getName());
                Integer year = carInt(model.getYear());
                if (name.isEmpty() && manufacturer.isEmpty()) {
                    return;
                }
                String label = buildModelLabel(manufacturer, name, year);
                String nextModelKey = VehicleState.modelKey(manufacturer, name);
                main.post(() -> {
                    if (destroyed) {
                        return;
                    }
                    modelLabel = label;
                    modelKey = nextModelKey;
                    applyResolvedIdentity();
                });
            });
        } catch (Throwable t) {
            Log.w(TAG, "Car model lookup unavailable", t);
        }
    }

    private static String carString(CarValue<String> value) {
        if (value == null || value.getStatus() != CarValue.STATUS_SUCCESS) {
            return "";
        }
        String text = value.getValue();
        return text == null ? "" : text.trim();
    }

    private static Integer carInt(CarValue<Integer> value) {
        if (value == null || value.getStatus() != CarValue.STATUS_SUCCESS) {
            return null;
        }
        Integer number = value.getValue();
        return number != null && number > 0 ? number : null;
    }

    private static String buildModelLabel(String manufacturer, String name, Integer year) {
        StringBuilder builder = new StringBuilder();
        if (year != null) {
            builder.append(year).append(' ');
        }
        boolean hasManufacturer = !manufacturer.isEmpty();
        boolean nameHasManufacturer = hasManufacturer
                && name.toLowerCase(Locale.US).contains(manufacturer.toLowerCase(Locale.US));
        if (hasManufacturer && !nameHasManufacturer) {
            builder.append(manufacturer).append(' ');
        }
        if (!name.isEmpty()) {
            builder.append(name);
        }
        return builder.toString().trim();
    }

    private void applyVehicleDelay(long delayMs) {
        long safe = Math.max(0L, Math.min(VehicleState.MAX_VIDEO_DELAY_MS, delayMs));
        if (safe == vehicleDelayMs) {
            return;
        }
        vehicleDelayMs = safe;
        if (compositor != null) {
            compositor.setVideoDelayMs(safe);
        }
    }

    private void startVehicleIdentityLookup() {
        if (destroyed || vehicleIdentityResolved || vehicleIdentityChecking) {
            return;
        }
        final IVirtualDisplayService service = ShizukuManager.get().getService();
        if (service == null) {
            return;
        }
        vehicleIdentityChecking = true;
        try {
            io.execute(() -> {
                String info = "";
                try {
                    String result = service.getVehicleBluetoothInfo();
                    if (result != null) {
                        info = result;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Vehicle identity lookup failed", t);
                }
                final String result = info;
                main.post(() -> {
                    vehicleIdentityChecking = false;
                    if (destroyed) {
                        return;
                    }
                    if (!handleVehicleInfo(result)) {
                        scheduleVehicleLookupRetry();
                    }
                });
            });
        } catch (Throwable t) {
            vehicleIdentityChecking = false;
            Log.d(TAG, "Vehicle identity task rejected: " + t);
        }
    }

    private boolean handleVehicleInfo(String info) {
        if (info == null || info.isEmpty()) {
            return false;
        }
        String[] parts = info.split("\n", 2);
        String address = parts[0] != null ? parts[0].trim() : "";
        String name = parts.length > 1 && parts[1] != null ? parts[1].trim() : "";
        if (address.isEmpty()) {
            return false;
        }
        vehicleIdentityResolved = true;
        bluetoothAddress = address;
        bluetoothLabel = name;
        applyResolvedIdentity();
        return true;
    }

    private void scheduleVehicleLookupRetry() {
        if (destroyed || vehicleIdentityResolved || vehicleLookupScheduled) {
            return;
        }
        if (vehicleLookupAttempts >= 10) {
            return;
        }
        vehicleLookupScheduled = true;
        vehicleLookupAttempts++;
        main.postDelayed(() -> {
            vehicleLookupScheduled = false;
            startVehicleIdentityLookup();
        }, 3000L);
    }

    private void scheduleAutoLaunch(long delayMs) {
        if (destroyed || displayId < 0) {
            return;
        }
        main.removeCallbacks(autoLaunchRunnable);
        displayAutoLaunched = false;
        launchedDefaultPackage = "";
        main.postDelayed(autoLaunchRunnable, Math.max(0L, delayMs));
    }

    /** Opens the configured default app for the vehicle, or Home when none is set. */
    private void launchForDisplay() {
        if (destroyed || displayId < 0) {
            return;
        }
        final String packageName = VehicleState.getDefaultApp(getCarContext(), vehicleKey);
        displayAutoLaunched = true;
        launchedDefaultPackage = packageName;
        if (!packageName.isEmpty()) {
            runHelper("launchDefault", service -> {
                String result = service.launchApp(packageName);
                Log.i(TAG, "launchDefault " + packageName + ": " + result);
                if (result != null && !result.startsWith("ERROR")) {
                    return true;
                }
                String fallback = service.launchHome();
                Log.i(TAG, "launchHome: " + fallback);
                return fallback != null && !fallback.startsWith("ERROR");
            });
            return;
        }
        runHelper("launchHome", service -> {
            String result = service.launchHome();
            Log.i(TAG, "launchHome: " + result);
            return result != null && !result.startsWith("ERROR");
        });
    }

    /**
     * The display can be ready before the vehicle identity is known. When the key later
     * resolves to a vehicle with a default app, open that app in place of Home.
     */
    private void maybeLaunchDefaultAfterResolve() {
        if (destroyed || displayId < 0 || !displayAutoLaunched
                || vehicleKey.startsWith("pending:")) {
            return;
        }
        String packageName = VehicleState.getDefaultApp(getCarContext(), vehicleKey);
        if (packageName.isEmpty() || packageName.equals(launchedDefaultPackage)) {
            return;
        }
        main.removeCallbacks(autoLaunchRunnable);
        launchForDisplay();
    }

    // ---------------------------------------------------------------------------------------
    // Touch forwarding
    // ---------------------------------------------------------------------------------------

    @Override
    public void onClick(float x, float y) {
        if (!isInsideVisible(x, y) || displayWidth <= 0) {
            return;
        }
        if (!ShizukuManager.get().isBound()) {
            return;
        }
        final float mappedX = mapX(x);
        final float mappedY = mapY(y);
        anchorX = mappedX;
        anchorY = mappedY;
        hasAnchor = true;
        dragging = false;
        runHelper("tap", service -> service.tap(mappedX, mappedY));
    }

    @Override
    public void onScroll(float distanceX, float distanceY) {
        if (distanceX == 0f && distanceY == 0f) {
            endDrag();
            return;
        }
        if (displayWidth <= 0 || viewport.isEmpty() || !ShizukuManager.get().isBound()) {
            return;
        }
        float scaleX = displayWidth / (float) Math.max(1, viewport.width());
        float scaleY = displayHeight / (float) Math.max(1, viewport.height());
        // SurfaceCallback distances have the GestureDetector sign:
        // positive distanceX means the content moved left, so the pointer moves -distanceX.
        final float deltaX = -distanceX * scaleX;
        final float deltaY = -distanceY * scaleY;

        if (!dragging) {
            dragging = true;
            dragX = hasAnchor ? anchorX : displayWidth / 2f;
            dragY = hasAnchor ? anchorY : displayHeight / 2f;
            final float startX = dragX;
            final float startY = dragY;
            runHelper("touchDown", service -> service.touchDown(startX, startY));
        }
        dragX = clamp(dragX + deltaX, 0f, displayWidth - 1f);
        dragY = clamp(dragY + deltaY, 0f, displayHeight - 1f);
        final float moveX = dragX;
        final float moveY = dragY;
        runHelper("touchMove", service -> service.touchMove(moveX, moveY));
    }

    @Override
    public void onFling(float velocityX, float velocityY) {
        if (displayWidth <= 0 || viewport.isEmpty() || !ShizukuManager.get().isBound()) {
            return;
        }
        float scaleX = displayWidth / (float) Math.max(1, viewport.width());
        float scaleY = displayHeight / (float) Math.max(1, viewport.height());
        final float vx = velocityX * scaleX;
        final float vy = velocityY * scaleY;
        if (Math.abs(vx) + Math.abs(vy) < 50f) {
            return;
        }
        boolean wasDragging = dragging;
        final float startX = wasDragging ? dragX
                : (hasAnchor ? anchorX : displayWidth / 2f);
        final float startY = wasDragging ? dragY
                : (hasAnchor ? anchorY : displayHeight / 2f);
        final float endX = clamp(startX + vx * FLING_SECONDS, 0f, displayWidth - 1f);
        final float endY = clamp(startY + vy * FLING_SECONDS, 0f, displayHeight - 1f);
        dragging = false;
        anchorX = endX;
        anchorY = endY;
        hasAnchor = true;
        runHelper("swipe", service -> service.swipe(startX, startY, endX, endY,
                FLING_DURATION_MS));
    }

    @Override
    public void onScale(float focusX, float focusY, float scaleFactor) {
        long now = SystemClock.uptimeMillis();
        boolean separated = now - lastScaleTime > 300L;
        lastScaleTime = now;
        if (displayWidth <= 0 || viewport.isEmpty() || !ShizukuManager.get().isBound()) {
            return;
        }
        boolean validFocus = focusX >= 0f && focusY >= 0f;

        // Some hosts report a host-side double tap as one scale event with factor 2.0.
        if (separated && Math.abs(scaleFactor - 2.0f) < 0.001f
                && validFocus && isInsideVisible(focusX, focusY)) {
            final float x = mapX(focusX);
            final float y = mapY(focusY);
            anchorX = x;
            anchorY = y;
            hasAnchor = true;
            dragging = false;
            runHelper("doubleTap-1", service -> service.tap(x, y));
            runHelper("doubleTap-2", service -> service.tap(x, y));
            return;
        }

        if (scaleFactor <= 0f || Float.isNaN(scaleFactor)) {
            return;
        }
        final float mappedX = validFocus ? mapX(focusX) : displayWidth / 2f;
        final float mappedY = validFocus ? mapY(focusY) : displayHeight / 2f;
        dragging = false;
        runHelper("scale", service -> service.scale(mappedX, mappedY, scaleFactor));
    }

    private void endDrag() {
        if (!dragging) {
            return;
        }
        dragging = false;
        final float x = dragX;
        final float y = dragY;
        runHelper("touchUp", service -> service.touchUp(x, y));
    }

    private void runHelper(String label, HelperCall call) {
        try {
            io.execute(() -> {
                IVirtualDisplayService service = ShizukuManager.get().getService();
                if (service == null) {
                    return;
                }
                try {
                    boolean ok = call.run(service);
                    if (!ok) {
                        Log.w(TAG, label + " returned false");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, label + " failed", t);
                }
            });
        } catch (Throwable t) {
            Log.d(TAG, "Helper task rejected after shutdown: " + label);
        }
    }

    private void resetTouchState() {
        hasAnchor = false;
        anchorX = 0f;
        anchorY = 0f;
        dragging = false;
        dragX = 0f;
        dragY = 0f;
        lastScaleTime = 0L;
    }

    private boolean isInsideVisible(float surfaceX, float surfaceY) {
        return !viewport.isEmpty()
                && surfaceX >= viewport.left && surfaceX <= viewport.right
                && surfaceY >= viewport.top && surfaceY <= viewport.bottom;
    }

    private float mapX(float surfaceX) {
        float scale = displayWidth / (float) Math.max(1, viewport.width());
        return clamp((surfaceX - viewport.left) * scale, 0f,
                Math.max(0f, displayWidth - 1f));
    }

    private float mapY(float surfaceY) {
        float scale = displayHeight / (float) Math.max(1, viewport.height());
        return clamp((surfaceY - viewport.top) * scale, 0f,
                Math.max(0f, displayHeight - 1f));
    }

    private static float clamp(float value, float min, float max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}

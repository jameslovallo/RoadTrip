package dev.freebuff.cardisplay;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import rikka.shizuku.Shizuku;

/**
 * Owns the Shizuku permission request and the connection to the shell-UID helper.
 * Shared by the phone activity and the Android Auto screen.
 */
public final class ShizukuManager {
    private static final String TAG = "ShizukuManager";
    public static final int REQUEST_CODE = 4201;

    public interface Listener {
        void onHelperStateChanged();
    }

    private static final ShizukuManager INSTANCE = new ShizukuManager();

    public static ShizukuManager get() {
        return INSTANCE;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private Context appContext;
    private IVirtualDisplayService service;
    private Shizuku.UserServiceArgs userServiceArgs;
    private boolean listenerRegistered;
    private boolean bound;
    private boolean binding;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = IVirtualDisplayService.Stub.asInterface(binder);
            bound = true;
            binding = false;
            Log.i(TAG, "User service connected");
            notifyListeners();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
            binding = false;
            Log.w(TAG, "User service disconnected");
            notifyListeners();
        }
    };

    private final Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, grantResult) -> {
                if (requestCode != REQUEST_CODE) {
                    return;
                }
                Log.i(TAG, "Shizuku permission result: " + grantResult);
                if (grantResult == PackageManager.PERMISSION_GRANTED && appContext != null) {
                    bind(appContext);
                }
                notifyListeners();
            };

    private ShizukuManager() {
    }

    public void init(Context context) {
        if (appContext == null) {
            appContext = context.getApplicationContext();
        }
        if (!listenerRegistered) {
            try {
                Shizuku.addRequestPermissionResultListener(permissionListener);
                listenerRegistered = true;
            } catch (Throwable t) {
                Log.w(TAG, "Could not register Shizuku permission listener", t);
            }
        }
    }

    public boolean isBinderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean hasPermission() {
        if (!isBinderAlive()) {
            return false;
        }
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            Log.w(TAG, "checkSelfPermission failed", t);
            return false;
        }
    }

    /** Returns true if permission is already granted, otherwise starts the Shizuku dialog. */
    public boolean ensurePermission(Activity activity) {
        init(activity);
        if (!isBinderAlive()) {
            return false;
        }
        if (hasPermission()) {
            bind(activity);
            return true;
        }
        try {
            Shizuku.requestPermission(REQUEST_CODE);
        } catch (Throwable t) {
            Log.w(TAG, "requestPermission failed", t);
        }
        return false;
    }

    public void bind(Context context) {
        init(context);
        if (bound && service != null) {
            return;
        }
        if (binding || appContext == null) {
            return;
        }
        if (!hasPermission()) {
            Log.i(TAG, "Shizuku permission is not granted yet");
            return;
        }
        try {
            binding = true;
            userServiceArgs = new Shizuku.UserServiceArgs(
                    new ComponentName(appContext.getPackageName(), VirtualDisplayService.class.getName()))
                    .daemon(false)
                    .processNameSuffix("display")
                    .debuggable(BuildConfig.DEBUG)
                    .version(BuildConfig.VERSION_CODE);
            Shizuku.bindUserService(userServiceArgs, connection);
            Log.i(TAG, "Binding user service");
        } catch (Throwable t) {
            binding = false;
            bound = false;
            service = null;
            Log.e(TAG, "bindUserService failed", t);
            notifyListeners();
        }
    }

    public void unbind() {
        if (userServiceArgs == null) {
            return;
        }
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true);
        } catch (Throwable t) {
            Log.w(TAG, "unbindUserService failed", t);
        }
        bound = false;
        binding = false;
        service = null;
    }

    public IVirtualDisplayService getService() {
        return service;
    }

    public boolean isBound() {
        return bound && service != null;
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        mainHandler.post(() -> {
            for (Listener listener : listeners) {
                try {
                    listener.onHelperStateChanged();
                } catch (Throwable t) {
                    Log.w(TAG, "Helper listener failed", t);
                }
            }
        });
    }
}

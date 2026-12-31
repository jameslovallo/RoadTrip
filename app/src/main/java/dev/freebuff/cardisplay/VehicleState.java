package dev.freebuff.cardisplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shares the connected Android Auto sessions and per-vehicle settings between the
 * phone UI and the Android Auto mirror. Both run in the app process.
 */
public final class VehicleState {
    public static final long MAX_VIDEO_DELAY_MS = 1000L;
    public static final long DELAY_STEP_MS = 25L;

    private static final String PREFS_NAME = "roadtrip_vehicles";
    private static final String KEY_DELAY_PREFIX = "delay_ms_";

    public interface Listener {
        void onVehiclesChanged();
    }

    public static final class ActiveVehicle {
        public final String vehicleKey;
        public final String label;
        public final long delayMs;

        ActiveVehicle(String vehicleKey, String label, long delayMs) {
            this.vehicleKey = vehicleKey;
            this.label = label;
            this.delayMs = delayMs;
        }
    }

    private static final class Entry {
        final String vehicleKey;
        final String label;

        Entry(String vehicleKey, String label) {
            this.vehicleKey = vehicleKey;
            this.label = label;
        }
    }

    private static final Object LOCK = new Object();
    private static final Map<Object, Entry> ACTIVE = new LinkedHashMap<>();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Context appContext;

    private VehicleState() {
    }

    public static void init(Context context) {
        synchronized (LOCK) {
            if (appContext == null && context != null) {
                appContext = context.getApplicationContext();
            }
        }
    }

    public static void register(Context context, Object owner, String vehicleKey, String label) {
        init(context);
        synchronized (LOCK) {
            ACTIVE.put(owner, new Entry(vehicleKey, label));
        }
        notifyListeners();
    }

    public static void update(Context context, Object owner, String vehicleKey, String label) {
        init(context);
        boolean changed;
        synchronized (LOCK) {
            Entry current = ACTIVE.get(owner);
            changed = current == null
                    || !current.vehicleKey.equals(vehicleKey)
                    || !current.label.equals(label);
            if (changed) {
                ACTIVE.put(owner, new Entry(vehicleKey, label));
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    public static void unregister(Object owner) {
        boolean removed;
        synchronized (LOCK) {
            removed = ACTIVE.remove(owner) != null;
        }
        if (removed) {
            notifyListeners();
        }
    }

    public static List<ActiveVehicle> snapshot(Context context) {
        init(context);
        List<Entry> entries;
        synchronized (LOCK) {
            entries = new ArrayList<>(ACTIVE.values());
        }
        List<ActiveVehicle> result = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            result.add(new ActiveVehicle(entry.vehicleKey, entry.label,
                    getDelay(context, entry.vehicleKey)));
        }
        return result;
    }

    public static long getDelay(Context context, String vehicleKey) {
        init(context);
        Context ctx = context != null ? context.getApplicationContext() : appContext;
        if (ctx == null) {
            return 0L;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return clampDelay(prefs.getLong(KEY_DELAY_PREFIX + vehicleKey, 0L));
    }

    public static void setDelay(Context context, String vehicleKey, long delayMs) {
        init(context);
        Context ctx = context != null ? context.getApplicationContext() : appContext;
        if (ctx == null) {
            return;
        }
        long safe = clampDelay(delayMs);
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putLong(KEY_DELAY_PREFIX + vehicleKey, safe).apply();
        notifyListeners();
    }

    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        MAIN.post(() -> {
            for (Listener listener : LISTENERS) {
                try {
                    listener.onVehiclesChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static long clampDelay(long delayMs) {
        if (delayMs < 0L) {
            return 0L;
        }
        return Math.min(delayMs, MAX_VIDEO_DELAY_MS);
    }
}

package dev.freebuff.cardisplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
    private static final String KEY_NAME_PREFIX = "name_";
    private static final String KEY_LABEL_PREFIX = "label_";
    private static final String KEY_MANUAL_VEHICLES = "manual_vehicles";
    private static final String KEY_KNOWN_VEHICLES = "known_vehicles";

    public interface Listener {
        void onVehiclesChanged();
    }

    public static final class ActiveVehicle {
        public final String vehicleKey;
        public final String label;
        public final long delayMs;
        public final boolean pending;
        public final boolean connected;

        ActiveVehicle(String vehicleKey, String label, long delayMs, boolean pending,
                boolean connected) {
            this.vehicleKey = vehicleKey;
            this.label = label;
            this.delayMs = delayMs;
            this.pending = pending;
            this.connected = connected;
        }
    }

    public static final class SavedVehicle {
        public final String vehicleKey;
        public final String name;
        public final long delayMs;

        SavedVehicle(String vehicleKey, String name, long delayMs) {
            this.vehicleKey = vehicleKey;
            this.name = name;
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
        persistLabel(context, vehicleKey, label);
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
            persistLabel(context, vehicleKey, label);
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

    /** Returns the current settings key for an active session, or null. */
    public static String getActiveKey(Object owner) {
        synchronized (LOCK) {
            Entry entry = ACTIVE.get(owner);
            return entry != null ? entry.vehicleKey : null;
        }
    }

    public static List<ActiveVehicle> snapshot(Context context) {
        init(context);
        List<Entry> entries;
        synchronized (LOCK) {
            entries = new ArrayList<>(ACTIVE.values());
        }
        List<ActiveVehicle> result = new ArrayList<>(entries.size());
        Set<String> activeKeys = new HashSet<>();
        for (Entry entry : entries) {
            String customName = getCustomName(context, entry.vehicleKey);
            String label = customName.isEmpty() ? entry.label : customName;
            boolean pending = entry.vehicleKey.startsWith("pending:");
            activeKeys.add(entry.vehicleKey);
            result.add(new ActiveVehicle(entry.vehicleKey, label,
                    getDelay(context, entry.vehicleKey), pending, true));
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return result;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<ActiveVehicle> saved = new ArrayList<>();
        for (String key : readStringSet(prefs, KEY_KNOWN_VEHICLES)) {
            if (activeKeys.contains(key) || key.startsWith("pending:")) {
                continue;
            }
            String label = getCustomName(context, key);
            if (label.isEmpty()) {
                String stored = prefs.getString(KEY_LABEL_PREFIX + key, "");
                label = stored == null ? "" : stored;
            }
            if (label.isEmpty()) {
                label = "Android Auto";
            }
            saved.add(new ActiveVehicle(key, label,
                    clampDelay(prefs.getLong(KEY_DELAY_PREFIX + key, 0L)), false, false));
        }
        saved.sort((first, second) -> first.label.compareToIgnoreCase(second.label));
        result.addAll(saved);
        return result;
    }

    public static String getCustomName(Context context, String vehicleKey) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return "";
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String name = prefs.getString(KEY_NAME_PREFIX + vehicleKey, "");
        return name == null ? "" : name;
    }

    /** Saves a custom name for a vehicle. An empty name removes the custom name. */
    public static void setCustomName(Context context, String vehicleKey, String name) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        String safe = name == null ? "" : name.trim();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        if (safe.isEmpty()) {
            editor.remove(KEY_NAME_PREFIX + vehicleKey);
        } else {
            editor.putString(KEY_NAME_PREFIX + vehicleKey, safe);
        }
        if (!vehicleKey.startsWith("pending:")) {
            Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
            boolean manual = readStringSet(prefs, KEY_MANUAL_VEHICLES).contains(vehicleKey);
            long delay = prefs.getLong(KEY_DELAY_PREFIX + vehicleKey, 0L);
            if (!safe.isEmpty() || manual || delay > 0L) {
                if (known.add(vehicleKey)) {
                    editor.putStringSet(KEY_KNOWN_VEHICLES, known);
                }
                if (!safe.isEmpty() && !prefs.contains(KEY_LABEL_PREFIX + vehicleKey)) {
                    String activeLabel = findActiveLabel(vehicleKey);
                    if (!activeLabel.isEmpty()) {
                        editor.putString(KEY_LABEL_PREFIX + vehicleKey, activeLabel);
                    }
                }
            } else if (known.remove(vehicleKey)) {
                editor.putStringSet(KEY_KNOWN_VEHICLES, known);
                editor.remove(KEY_DELAY_PREFIX + vehicleKey);
                editor.remove(KEY_LABEL_PREFIX + vehicleKey);
            }
        }
        editor.apply();
        notifyListeners();
    }

    /**
     * Turns an unnamed connection into a saved manual vehicle. The delay and the new name
     * are stored under a new manual key. Returns the new key.
     */
    public static String saveManualVehicle(Context context, String oldKey, String name) {
        init(context);
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return oldKey;
        }
        String safe = name == null ? "" : name.trim();
        if (safe.isEmpty()) {
            return oldKey;
        }
        String newKey = "manual:" + UUID.randomUUID();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        if (oldKey != null && !oldKey.equals(newKey)) {
            long delay = prefs.getLong(KEY_DELAY_PREFIX + oldKey, 0L);
            if (delay > 0L) {
                editor.putLong(KEY_DELAY_PREFIX + newKey, clampDelay(delay));
            }
        }
        editor.putString(KEY_NAME_PREFIX + newKey, safe);
        Set<String> manual = readStringSet(prefs, KEY_MANUAL_VEHICLES);
        manual.add(newKey);
        editor.putStringSet(KEY_MANUAL_VEHICLES, manual);
        Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
        known.add(newKey);
        editor.putStringSet(KEY_KNOWN_VEHICLES, known);
        editor.apply();
        rekeyActiveEntries(oldKey, newKey);
        notifyListeners();
        return newKey;
    }

    /** Assigns an unnamed connection to a saved manual vehicle. */
    public static void useSavedVehicle(Context context, String oldKey, String savedKey) {
        init(context);
        if (savedKey == null || savedKey.isEmpty()) {
            return;
        }
        if (rekeyActiveEntries(oldKey, savedKey)) {
            notifyListeners();
        }
    }

    public static List<SavedVehicle> listManualVehicles(Context context) {
        init(context);
        Context ctx = resolveContext(context);
        List<SavedVehicle> result = new ArrayList<>();
        if (ctx == null) {
            return result;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        for (String key : readStringSet(prefs, KEY_MANUAL_VEHICLES)) {
            String name = prefs.getString(KEY_NAME_PREFIX + key, "");
            if (name == null || name.trim().isEmpty()) {
                continue;
            }
            result.add(new SavedVehicle(key, name,
                    clampDelay(prefs.getLong(KEY_DELAY_PREFIX + key, 0L))));
        }
        result.sort((first, second) -> first.name.compareToIgnoreCase(second.name));
        return result;
    }

    public static long getDelay(Context context, String vehicleKey) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return 0L;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return clampDelay(prefs.getLong(KEY_DELAY_PREFIX + vehicleKey, 0L));
    }

    public static void setDelay(Context context, String vehicleKey, long delayMs) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        long safe = clampDelay(delayMs);
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putLong(KEY_DELAY_PREFIX + vehicleKey, safe);
        if (!vehicleKey.startsWith("pending:")) {
            Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
            if (known.add(vehicleKey)) {
                editor.putStringSet(KEY_KNOWN_VEHICLES, known);
            }
            if (!prefs.contains(KEY_LABEL_PREFIX + vehicleKey)) {
                String activeLabel = findActiveLabel(vehicleKey);
                if (!activeLabel.isEmpty()) {
                    editor.putString(KEY_LABEL_PREFIX + vehicleKey, activeLabel);
                }
            }
        }
        editor.apply();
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

    private static Context resolveContext(Context context) {
        init(context);
        Context ctx = context != null ? context.getApplicationContext() : appContext;
        if (ctx == null) {
            synchronized (LOCK) {
                ctx = appContext;
            }
        }
        return ctx;
    }

    private static Set<String> readStringSet(SharedPreferences prefs, String prefKey) {
        Set<String> stored = prefs.getStringSet(prefKey, null);
        Set<String> copy = new HashSet<>();
        if (stored != null) {
            for (String key : stored) {
                if (key != null) {
                    copy.add(key);
                }
            }
        }
        return copy;
    }

    private static void persistLabel(Context context, String vehicleKey, String label) {
        if (vehicleKey == null || vehicleKey.startsWith("pending:")) {
            return;
        }
        String safe = label == null ? "" : label.trim();
        if (safe.isEmpty()) {
            return;
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String existing = prefs.getString(KEY_LABEL_PREFIX + vehicleKey, "");
        if (safe.equals(existing)) {
            return;
        }
        if ("Android Auto".equals(safe) && existing != null && !existing.isEmpty()) {
            return;
        }
        prefs.edit().putString(KEY_LABEL_PREFIX + vehicleKey, safe).apply();
    }

    private static String findActiveLabel(String vehicleKey) {
        synchronized (LOCK) {
            for (Entry entry : ACTIVE.values()) {
                if (entry.vehicleKey.equals(vehicleKey)) {
                    return entry.label == null ? "" : entry.label;
                }
            }
        }
        return "";
    }

    private static boolean rekeyActiveEntries(String oldKey, String newKey) {
        if (oldKey == null || newKey == null || oldKey.equals(newKey)) {
            return false;
        }
        boolean changed = false;
        synchronized (LOCK) {
            for (Map.Entry<Object, Entry> item : ACTIVE.entrySet()) {
                Entry entry = item.getValue();
                if (entry != null && entry.vehicleKey.equals(oldKey)) {
                    item.setValue(new Entry(newKey, entry.label));
                    changed = true;
                }
            }
        }
        return changed;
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

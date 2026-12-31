package dev.freebuff.cardisplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
    private static final String KEY_DEFAULT_APP_PREFIX = "default_app_";
    private static final String KEY_ALIAS_BT_PREFIX = "alias_bt_";
    private static final String KEY_ALIAS_MODEL_PREFIX = "alias_model_";
    private static final String KEY_MANUAL_VEHICLES = "manual_vehicles";
    private static final String KEY_KNOWN_VEHICLES = "known_vehicles";
    private static final String MODEL_KEY_PREFIX = "model:";

    public interface Listener {
        void onVehiclesChanged();
    }

    public static final class ActiveVehicle {
        public final String vehicleKey;
        public final String label;
        public final long delayMs;
        public final String defaultApp;
        public final boolean pending;
        public final boolean connected;

        ActiveVehicle(String vehicleKey, String label, long delayMs, String defaultApp,
                boolean pending, boolean connected) {
            this.vehicleKey = vehicleKey;
            this.label = label;
            this.delayMs = delayMs;
            this.defaultApp = defaultApp;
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
                    getDelay(context, entry.vehicleKey),
                    getDefaultApp(context, entry.vehicleKey), pending, true));
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return result;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<ActiveVehicle> saved = new ArrayList<>();
        for (String key : readStringSet(prefs, KEY_KNOWN_VEHICLES)) {
            if (activeKeys.contains(key) || isProvisional(key)) {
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
            String defaultApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + key, "");
            saved.add(new ActiveVehicle(key, label,
                    clampDelay(prefs.getLong(KEY_DELAY_PREFIX + key, 0L)),
                    defaultApp == null ? "" : defaultApp, false, false));
        }
        saved.sort((first, second) -> first.label.compareToIgnoreCase(second.label));
        result.addAll(saved);
        return result;
    }

    /** Builds the car model key. The year is left out so the key does not change. */
    public static String modelKey(String manufacturer, String name) {
        String maker = cleanModelPart(manufacturer).toLowerCase(Locale.US);
        String model = cleanModelPart(name).toLowerCase(Locale.US);
        if (maker.isEmpty() && model.isEmpty()) {
            return "";
        }
        return MODEL_KEY_PREFIX + maker + "|" + model;
    }

    /**
     * Returns the stable settings key for a connected car from the Bluetooth address
     * and the car model, or an empty string if neither is known. Saved vehicles keep
     * aliases for both signals, so a later connection that reports only one of them
     * maps to the same vehicle. Duplicate saved entries are merged into one.
     */
    public static String resolveVehicleKey(Context context, String btAddress, String modelKey) {
        init(context);
        String address = normalizeBluetoothAddress(btAddress);
        String btKey = address.isEmpty() ? "" : "bt:" + address;
        String model = normalizeModelKey(modelKey);
        if (btKey.isEmpty() && model.isEmpty()) {
            return "";
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return !btKey.isEmpty() ? btKey : model;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Map<String, ?> all = prefs.getAll();
        Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
        Set<String> manual = readStringSet(prefs, KEY_MANUAL_VEHICLES);
        Set<String> saved = new HashSet<>(known);
        saved.addAll(manual);

        String signature = model.isEmpty() ? "" : model.substring(MODEL_KEY_PREFIX.length());
        String btAlias = address.isEmpty() ? "" : stringPref(all, KEY_ALIAS_BT_PREFIX + address);
        String modelAlias = signature.isEmpty() ? ""
                : stringPref(all, KEY_ALIAS_MODEL_PREFIX + signature);

        String btMatch = "";
        if (!address.isEmpty()) {
            if (!btAlias.isEmpty()) {
                btMatch = btAlias;
            } else if (saved.contains(btKey)) {
                btMatch = btKey;
            }
        }

        List<String> modelMatches = new ArrayList<>();
        if (!model.isEmpty()) {
            if (!modelAlias.isEmpty()) {
                modelMatches.add(modelAlias);
            } else {
                for (String key : saved) {
                    if (key.startsWith(MODEL_KEY_PREFIX) && normalizeModelKey(key).equals(model)) {
                        modelMatches.add(key);
                    }
                }
                modelMatches.sort(String::compareTo);
            }
        }

        String canonical;
        if (!btKey.isEmpty()) {
            canonical = !btMatch.isEmpty() ? btMatch : btKey;
        } else {
            canonical = modelMatches.isEmpty() ? model : modelMatches.get(0);
        }

        SharedPreferences.Editor editor = prefs.edit();
        boolean dirty = false;
        List<String> merged = new ArrayList<>();
        for (String match : modelMatches) {
            if (match.equals(canonical) || hasBtAlias(all, match)) {
                continue;
            }
            mergeVehicleData(prefs, editor, known, manual, match, canonical);
            merged.add(match);
            dirty = true;
        }
        boolean keepModelAlias = !modelAlias.isEmpty()
                && !modelAlias.equals(canonical)
                && !merged.contains(modelAlias);
        if (!address.isEmpty() && !canonical.equals(btAlias)) {
            editor.putString(KEY_ALIAS_BT_PREFIX + address, canonical);
            dirty = true;
        }
        if (!model.isEmpty() && !keepModelAlias && !canonical.equals(modelAlias)) {
            editor.putString(KEY_ALIAS_MODEL_PREFIX + signature, canonical);
            dirty = true;
        }
        if (dirty) {
            editor.apply();
        }
        if (!merged.isEmpty()) {
            notifyListeners();
        }
        return canonical;
    }

    /** Links a saved manual vehicle to identity signals so later connections find it. */
    public static void linkVehicleAlias(Context context, String vehicleKey, String btAddress,
            String modelKey) {
        init(context);
        if (vehicleKey == null || vehicleKey.isEmpty()) {
            return;
        }
        String address = normalizeBluetoothAddress(btAddress);
        String model = normalizeModelKey(modelKey);
        if (address.isEmpty() && model.isEmpty()) {
            return;
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Map<String, ?> all = prefs.getAll();
        SharedPreferences.Editor editor = prefs.edit();
        boolean dirty = false;
        if (!address.isEmpty()) {
            String key = KEY_ALIAS_BT_PREFIX + address;
            if (stringPref(all, key).isEmpty()) {
                editor.putString(key, vehicleKey);
                dirty = true;
            }
        }
        if (!model.isEmpty()) {
            String key = KEY_ALIAS_MODEL_PREFIX + model.substring(MODEL_KEY_PREFIX.length());
            if (stringPref(all, key).isEmpty()) {
                editor.putString(key, vehicleKey);
                dirty = true;
            }
        }
        if (dirty) {
            editor.apply();
        }
    }

    /** Moves settings set on an unnamed pending connection to its resolved key. */
    public static void migratePendingVehicle(Context context, String fromKey, String toKey) {
        init(context);
        if (fromKey == null || toKey == null || fromKey.equals(toKey)) {
            return;
        }
        if (!fromKey.startsWith("pending:") || toKey.startsWith("pending:")) {
            return;
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        boolean moved = false;
        String name = prefs.getString(KEY_NAME_PREFIX + fromKey, "");
        if (name != null && !name.isEmpty()) {
            String existing = prefs.getString(KEY_NAME_PREFIX + toKey, "");
            if (existing == null || existing.isEmpty()) {
                editor.putString(KEY_NAME_PREFIX + toKey, name);
                moved = true;
            }
        }
        long delay = prefs.getLong(KEY_DELAY_PREFIX + fromKey, 0L);
        if (delay > 0L) {
            if (!prefs.contains(KEY_DELAY_PREFIX + toKey)) {
                editor.putLong(KEY_DELAY_PREFIX + toKey, clampDelay(delay));
            }
            moved = true;
        }
        String defaultApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + fromKey, "");
        if (defaultApp != null && !defaultApp.isEmpty()) {
            String existingApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + toKey, "");
            if (existingApp == null || existingApp.isEmpty()) {
                editor.putString(KEY_DEFAULT_APP_PREFIX + toKey, defaultApp);
                moved = true;
            }
        }
        editor.remove(KEY_NAME_PREFIX + fromKey);
        editor.remove(KEY_DELAY_PREFIX + fromKey);
        editor.remove(KEY_DEFAULT_APP_PREFIX + fromKey);
        editor.remove(KEY_LABEL_PREFIX + fromKey);
        if (moved) {
            Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
            if (known.add(toKey)) {
                editor.putStringSet(KEY_KNOWN_VEHICLES, known);
            }
        }
        editor.apply();
        if (moved) {
            notifyListeners();
        }
    }

    /** Removes a vehicle and all of its saved settings. */
    public static void removeVehicle(Context context, String vehicleKey) {
        init(context);
        if (vehicleKey == null || vehicleKey.isEmpty()) {
            return;
        }
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.remove(KEY_NAME_PREFIX + vehicleKey);
        editor.remove(KEY_DELAY_PREFIX + vehicleKey);
        editor.remove(KEY_DEFAULT_APP_PREFIX + vehicleKey);
        editor.remove(KEY_LABEL_PREFIX + vehicleKey);
        Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
        if (known.remove(vehicleKey)) {
            editor.putStringSet(KEY_KNOWN_VEHICLES, known);
        }
        Set<String> manual = readStringSet(prefs, KEY_MANUAL_VEHICLES);
        if (manual.remove(vehicleKey)) {
            editor.putStringSet(KEY_MANUAL_VEHICLES, manual);
        }
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(KEY_ALIAS_BT_PREFIX) || key.startsWith(KEY_ALIAS_MODEL_PREFIX)) {
                if (vehicleKey.equals(entry.getValue())) {
                    editor.remove(key);
                }
            }
        }
        editor.apply();
        resetActiveEntries(vehicleKey);
        notifyListeners();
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
        if (!isProvisional(vehicleKey)) {
            Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
            boolean manual = readStringSet(prefs, KEY_MANUAL_VEHICLES).contains(vehicleKey);
            long delay = prefs.getLong(KEY_DELAY_PREFIX + vehicleKey, 0L);
            String defaultApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + vehicleKey, "");
            boolean hasDefaultApp = defaultApp != null && !defaultApp.isEmpty();
            if (!safe.isEmpty() || manual || delay > 0L || hasDefaultApp) {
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
                editor.remove(KEY_DEFAULT_APP_PREFIX + vehicleKey);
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

    public static String getDefaultApp(Context context, String vehicleKey) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return "";
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String value = prefs.getString(KEY_DEFAULT_APP_PREFIX + vehicleKey, "");
        return value == null ? "" : value;
    }

    /** Saves the app that opens when the vehicle connects. An empty value uses Home. */
    public static void setDefaultApp(Context context, String vehicleKey, String packageName) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        String safe = packageName == null ? "" : packageName.trim();
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        if (safe.isEmpty()) {
            editor.remove(KEY_DEFAULT_APP_PREFIX + vehicleKey);
        } else {
            editor.putString(KEY_DEFAULT_APP_PREFIX + vehicleKey, safe);
        }
        if (!isProvisional(vehicleKey)) {
            Set<String> known = readStringSet(prefs, KEY_KNOWN_VEHICLES);
            boolean manual = readStringSet(prefs, KEY_MANUAL_VEHICLES).contains(vehicleKey);
            String name = prefs.getString(KEY_NAME_PREFIX + vehicleKey, "");
            long delay = prefs.getLong(KEY_DELAY_PREFIX + vehicleKey, 0L);
            boolean configured = !safe.isEmpty() || manual || delay > 0L
                    || (name != null && !name.trim().isEmpty());
            if (configured) {
                if (known.add(vehicleKey)) {
                    editor.putStringSet(KEY_KNOWN_VEHICLES, known);
                }
                if (!prefs.contains(KEY_LABEL_PREFIX + vehicleKey)) {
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

    public static void setDelay(Context context, String vehicleKey, long delayMs) {
        Context ctx = resolveContext(context);
        if (ctx == null) {
            return;
        }
        long safe = clampDelay(delayMs);
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putLong(KEY_DELAY_PREFIX + vehicleKey, safe);
        if (!isProvisional(vehicleKey)) {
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

    private static boolean isProvisional(String vehicleKey) {
        return vehicleKey == null
                || vehicleKey.startsWith("pending:")
                || vehicleKey.startsWith("session:");
    }

    private static String normalizeBluetoothAddress(String address) {
        if (address == null) {
            return "";
        }
        return address.trim().toUpperCase(Locale.US);
    }

    private static String cleanModelPart(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('|', ' ').replace('\n', ' ').replace('\r', ' ')
                .trim().replaceAll("\\s+", " ");
    }

    /** Normalizes a model key and drops a trailing numeric year from older keys. */
    private static String normalizeModelKey(String key) {
        if (key == null) {
            return "";
        }
        String trimmed = key.trim();
        if (!trimmed.startsWith(MODEL_KEY_PREFIX)) {
            return "";
        }
        String body = trimmed.substring(MODEL_KEY_PREFIX.length()).trim();
        String[] parts = body.split("\\|", -1);
        if (parts.length >= 3) {
            boolean yearTail = true;
            for (int i = 2; i < parts.length; i++) {
                String part = parts[i].trim();
                if (part.isEmpty() || !part.matches("\\d+")) {
                    yearTail = false;
                    break;
                }
            }
            if (yearTail) {
                body = parts[0] + "|" + parts[1];
            }
        }
        return MODEL_KEY_PREFIX + body.trim().toLowerCase(Locale.US);
    }

    private static String stringPref(Map<String, ?> all, String key) {
        Object value = all.get(key);
        return value instanceof String ? (String) value : "";
    }

    private static boolean hasBtAlias(Map<String, ?> all, String vehicleKey) {
        if (vehicleKey == null || vehicleKey.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            if (entry.getKey().startsWith(KEY_ALIAS_BT_PREFIX)
                    && vehicleKey.equals(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /** Moves the saved settings of one key to another and removes the old key. */
    private static void mergeVehicleData(SharedPreferences prefs, SharedPreferences.Editor editor,
            Set<String> known, Set<String> manual, String fromKey, String toKey) {
        if (fromKey == null || toKey == null || fromKey.equals(toKey)) {
            return;
        }
        if (fromKey.startsWith("manual:") || isProvisional(fromKey)) {
            return;
        }
        if (prefs.contains(KEY_DELAY_PREFIX + fromKey)) {
            long delay = prefs.getLong(KEY_DELAY_PREFIX + fromKey, 0L);
            if (delay > 0L && !prefs.contains(KEY_DELAY_PREFIX + toKey)) {
                editor.putLong(KEY_DELAY_PREFIX + toKey, clampDelay(delay));
            }
            editor.remove(KEY_DELAY_PREFIX + fromKey);
        }
        String fromName = prefs.getString(KEY_NAME_PREFIX + fromKey, "");
        if (fromName != null && !fromName.isEmpty()) {
            String toName = prefs.getString(KEY_NAME_PREFIX + toKey, "");
            if (toName == null || toName.isEmpty()) {
                editor.putString(KEY_NAME_PREFIX + toKey, fromName);
            }
            editor.remove(KEY_NAME_PREFIX + fromKey);
        }
        String fromLabel = prefs.getString(KEY_LABEL_PREFIX + fromKey, "");
        if (fromLabel != null && !fromLabel.isEmpty()) {
            String toLabel = prefs.getString(KEY_LABEL_PREFIX + toKey, "");
            if (toLabel == null || toLabel.isEmpty()) {
                editor.putString(KEY_LABEL_PREFIX + toKey, fromLabel);
            }
            editor.remove(KEY_LABEL_PREFIX + fromKey);
        }
        String fromApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + fromKey, "");
        if (fromApp != null && !fromApp.isEmpty()) {
            String toApp = prefs.getString(KEY_DEFAULT_APP_PREFIX + toKey, "");
            if (toApp == null || toApp.isEmpty()) {
                editor.putString(KEY_DEFAULT_APP_PREFIX + toKey, fromApp);
            }
            editor.remove(KEY_DEFAULT_APP_PREFIX + fromKey);
        }
        if (known.remove(fromKey)) {
            known.add(toKey);
            editor.putStringSet(KEY_KNOWN_VEHICLES, known);
        }
        if (manual.remove(fromKey)) {
            manual.add(toKey);
            editor.putStringSet(KEY_MANUAL_VEHICLES, manual);
        }
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(KEY_ALIAS_BT_PREFIX) || key.startsWith(KEY_ALIAS_MODEL_PREFIX)) {
                if (fromKey.equals(entry.getValue())) {
                    editor.putString(key, toKey);
                }
            }
        }
        rekeyActiveEntries(fromKey, toKey);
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
        if (isProvisional(vehicleKey)) {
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

    private static boolean resetActiveEntries(String vehicleKey) {
        if (vehicleKey == null || vehicleKey.isEmpty()) {
            return false;
        }
        boolean changed = false;
        synchronized (LOCK) {
            for (Map.Entry<Object, Entry> item : ACTIVE.entrySet()) {
                Entry entry = item.getValue();
                if (entry != null && entry.vehicleKey.equals(vehicleKey)) {
                    item.setValue(new Entry("pending:" + UUID.randomUUID(), "Android Auto"));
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

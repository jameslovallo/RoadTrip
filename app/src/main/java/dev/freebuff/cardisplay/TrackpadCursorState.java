package dev.freebuff.cardisplay;

/**
 * Shares the trackpad pointer state between the phone UI and the Android Auto
 * compositor. Both run in the app process.
 */
public final class TrackpadCursorState {
    public interface Listener {
        void onCursorChanged(boolean visible, float xFraction, float yFraction);
    }

    private static final Object LOCK = new Object();
    private static boolean visible;
    private static float xFraction = 0.5f;
    private static float yFraction = 0.5f;
    private static Listener listener;

    private TrackpadCursorState() {
    }

    public static void setListener(Listener newListener) {
        boolean currentVisible;
        float currentX;
        float currentY;
        synchronized (LOCK) {
            listener = newListener;
            currentVisible = visible;
            currentX = xFraction;
            currentY = yFraction;
        }
        if (newListener != null) {
            newListener.onCursorChanged(currentVisible, currentX, currentY);
        }
    }

    public static void show(float x, float y) {
        Listener currentListener;
        float safeX = clamp01(x);
        float safeY = clamp01(y);
        synchronized (LOCK) {
            visible = true;
            xFraction = safeX;
            yFraction = safeY;
            currentListener = listener;
        }
        if (currentListener != null) {
            currentListener.onCursorChanged(true, safeX, safeY);
        }
    }

    /** Resets the pointer fade timer and shows the pointer at its current position. */
    public static void wake() {
        Listener currentListener;
        boolean currentVisible;
        float currentX;
        float currentY;
        synchronized (LOCK) {
            currentVisible = visible;
            currentX = xFraction;
            currentY = yFraction;
            currentListener = listener;
        }
        if (currentVisible && currentListener != null) {
            currentListener.onCursorChanged(true, currentX, currentY);
        }
    }

    public static void hide() {
        Listener currentListener;
        float currentX;
        float currentY;
        synchronized (LOCK) {
            visible = false;
            currentX = xFraction;
            currentY = yFraction;
            currentListener = listener;
        }
        if (currentListener != null) {
            currentListener.onCursorChanged(false, currentX, currentY);
        }
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) {
            return 0.5f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}

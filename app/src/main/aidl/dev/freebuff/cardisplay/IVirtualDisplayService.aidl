package dev.freebuff.cardisplay;

import android.view.Surface;

/**
 * Interface to the shell-UID helper that owns the virtual display and injects input.
 * All touch coordinates use the virtual display's pixel coordinate space.
 */
interface IVirtualDisplayService {
    int createDisplay(in Surface surface, int width, int height, int dpi);
    int updateSurface(in Surface surface, int width, int height, int dpi);
    int resizeDisplay(int width, int height, int dpi);
    void releaseDisplay();

    String launchHome();
    String launchApp(String packageName);
    String getVehicleBluetoothInfo();

    boolean touchDown(float x, float y);
    boolean touchMove(float x, float y);
    boolean touchUp(float x, float y);
    boolean tap(float x, float y);
    boolean swipe(float x1, float y1, float x2, float y2, int durationMs);
    boolean scale(float focusX, float focusY, float scaleFactor);
    boolean pressBack();

    float[] trackpadMove(float dx, float dy);
    boolean trackpadClick();
    boolean trackpadScroll(float dx, float dy);
    float[] getCursorPosition();

    void destroy();

    boolean trackpadDown();
    boolean trackpadUp();
}

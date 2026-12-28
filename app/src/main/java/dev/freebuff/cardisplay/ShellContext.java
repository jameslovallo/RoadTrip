package dev.freebuff.cardisplay;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Process;

/**
 * Context wrapper that makes framework calls look like they come from com.android.shell.
 * The Shizuku user service already runs with UID 2000; the package name must match for
 * hidden API permission checks such as ADD_TRUSTED_DISPLAY.
 */
final class ShellContext extends ContextWrapper {
    private static final String SHELL_PACKAGE = "com.android.shell";

    ShellContext(Context base) {
        super(base);
    }

    @Override
    public String getPackageName() {
        return SHELL_PACKAGE;
    }

    @Override
    public String getOpPackageName() {
        return SHELL_PACKAGE;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }

    @Override
    public AttributionSource getAttributionSource() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new AttributionSource.Builder(Process.myUid())
                    .setPackageName(SHELL_PACKAGE)
                    .build();
        }
        // AttributionSource does not exist before API 31.
        return null;
    }
}

package dev.freebuff.cardisplay.auto;

import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.car.app.Screen;
import androidx.car.app.Session;

/** One Android Auto session per connected car display. */
public final class MirrorSession extends Session {
    private final String sessionId;

    public MirrorSession(@NonNull String sessionId) {
        this.sessionId = sessionId;
    }

    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        return new MirrorScreen(getCarContext(), sessionId);
    }
}

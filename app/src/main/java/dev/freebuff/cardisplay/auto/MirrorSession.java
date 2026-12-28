package dev.freebuff.cardisplay.auto;

import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.car.app.Screen;
import androidx.car.app.Session;

/** One Android Auto session per connected car display. */
public final class MirrorSession extends Session {
    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        return new MirrorScreen(getCarContext());
    }
}

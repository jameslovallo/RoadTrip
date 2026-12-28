package dev.freebuff.cardisplay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.freebuff.cardisplay.audio.AudioMirrorService;

/**
 * Phone-side control screen: grants Shizuku access, starts audio capture consent,
 * and can launch an app on the active virtual display.
 */
public final class MainActivity extends Activity {
    private static final int REQ_RECORD_AUDIO = 2001;
    private static final int REQ_PROJECTION = 2002;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private TextView statusView;
    private TextView resultView;
    private EditText packageInput;

    private final ShizukuManager.Listener helperListener = this::refreshStatus;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ShizukuManager.get().init(this);
        ShizukuManager.get().addListener(helperListener);
        setContentView(buildContentView());
        if (ShizukuManager.get().hasPermission()) {
            ShizukuManager.get().bind(this);
        }
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refreshRunnable);
        handler.post(refreshRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshRunnable);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ShizukuManager.get().removeListener(helperListener);
        executor.shutdownNow();
    }

    private View buildContentView() {
        int pad = dp(20);
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(0xFFFFFFFF);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scrollView.addView(root, new ScrollView.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Road Trip");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        title.setTextColor(0xFF111111);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("Prototype: a Shizuku shell helper creates a virtual display. "
                + "Android Auto shows it on a navigation surface. Audio uses MediaProjection.");
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        intro.setTextColor(0xFF444444);
        addSpaced(root, intro, 12);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        statusView.setTextColor(0xFF111111);
        statusView.setBackgroundColor(0xFFF2F4F7);
        statusView.setPadding(dp(12), dp(12), dp(12), dp(12));
        addSpaced(root, statusView, 12);

        Button grantButton = new Button(this);
        grantButton.setText("Grant Shizuku permission");
        grantButton.setOnClickListener(v -> onGrantClicked());
        addSpaced(root, grantButton, 8);

        Button bindButton = new Button(this);
        bindButton.setText("Bind shell helper");
        bindButton.setOnClickListener(v -> onBindClicked());
        addSpaced(root, bindButton, 8);

        Button audioButton = new Button(this);
        audioButton.setText("Allow audio capture");
        audioButton.setOnClickListener(v -> onAudioCaptureClicked());
        addSpaced(root, audioButton, 8);

        Button stopAudioButton = new Button(this);
        stopAudioButton.setText("Stop audio capture");
        stopAudioButton.setOnClickListener(v -> onStopAudioClicked());
        addSpaced(root, stopAudioButton, 8);

        packageInput = new EditText(this);
        packageInput.setHint("Package name");
        packageInput.setText("com.android.settings");
        packageInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        packageInput.setSingleLine(true);
        addSpaced(root, packageInput, 12);

        Button launchButton = new Button(this);
        launchButton.setText("Launch package on virtual display");
        launchButton.setOnClickListener(v -> onLaunchClicked());
        addSpaced(root, launchButton, 8);

        resultView = new TextView(this);
        resultView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        resultView.setTextColor(0xFF333333);
        resultView.setPadding(0, dp(12), 0, 0);
        addSpaced(root, resultView, 8);

        return scrollView;
    }

    private void addSpaced(LinearLayout parent, View child, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topDp);
        parent.addView(child, params);
    }

    private void onGrantClicked() {
        if (!ShizukuManager.get().isBinderAlive()) {
            showResult("Shizuku is not running. Install Shizuku and start it first.");
            refreshStatus();
            return;
        }
        boolean alreadyGranted = ShizukuManager.get().ensurePermission(this);
        if (alreadyGranted) {
            showResult("Shizuku permission is granted. Helper binding started.");
        } else {
            showResult("Approve the Shizuku permission dialog.");
        }
        refreshStatus();
    }

    private void onBindClicked() {
        if (!ShizukuManager.get().hasPermission()) {
            showResult("Grant Shizuku permission first.");
            return;
        }
        ShizukuManager.get().bind(this);
        showResult("Binding shell helper...");
        refreshStatus();
    }

    private void onAudioCaptureClicked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            List<String> permissions = new ArrayList<>();
            permissions.add(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            requestPermissions(permissions.toArray(new String[0]), REQ_RECORD_AUDIO);
            return;
        }
        requestProjectionConsent();
    }

    private void requestProjectionConsent() {
        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (manager == null) {
            showResult("MediaProjectionManager is unavailable.");
            return;
        }
        showResult("Allow screen capture. It is used only to capture system audio.");
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    private void onStopAudioClicked() {
        Intent stop = new Intent(this, AudioMirrorService.class)
                .setAction(AudioMirrorService.ACTION_STOP);
        startService(stop);
        showResult("Stopping audio capture...");
        refreshStatus();
    }

    private void onLaunchClicked() {
        IVirtualDisplayService service = ShizukuManager.get().getService();
        if (service == null) {
            showResult("Shell helper is not connected. Open Android Auto first or bind it now.");
            return;
        }
        String packageName = packageInput.getText().toString().trim();
        if (packageName.isEmpty()) {
            showResult("Enter a package name.");
            return;
        }
        showResult("Launching " + packageName + "...");
        executor.execute(() -> {
            String output;
            try {
                output = service.launchApp(packageName);
            } catch (Throwable t) {
                output = "ERROR: " + t;
            }
            final String text = output;
            runOnUiThread(() -> showResult("Launch result:\n" + text));
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_RECORD_AUDIO) {
            return;
        }
        boolean recordGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (recordGranted) {
            requestProjectionConsent();
        } else {
            showResult("RECORD_AUDIO permission is needed for AudioPlaybackCapture.");
        }
        refreshStatus();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PROJECTION) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            showResult("Screen capture consent was denied.");
            return;
        }
        Intent start = new Intent(this, AudioMirrorService.class)
                .setAction(AudioMirrorService.ACTION_START)
                .putExtra(AudioMirrorService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(AudioMirrorService.EXTRA_RESULT_DATA, data);
        startForegroundService(start);
        showResult("Audio capture service starting...");
        refreshStatus();
    }

    private void refreshStatus() {
        if (statusView == null) {
            return;
        }
        boolean alive = ShizukuManager.get().isBinderAlive();
        boolean permission = ShizukuManager.get().hasPermission();
        boolean bound = ShizukuManager.get().isBound();
        boolean audio = AudioMirrorService.isCapturing();
        boolean record = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        String text = "Shizuku binder: " + (alive ? "running" : "not running") + "\n"
                + "Shizuku permission: " + (permission ? "granted" : "not granted") + "\n"
                + "Shell helper: " + (bound ? "connected" : "not connected") + "\n"
                + "RECORD_AUDIO: " + (record ? "granted" : "not granted") + "\n"
                + "Audio capture: " + (audio ? "running" : "stopped");
        statusView.setText(text);
    }

    private void showResult(String message) {
        if (resultView != null) {
            resultView.setText(message);
        }
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}

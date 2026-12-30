package dev.freebuff.cardisplay.audio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media.MediaBrowserServiceCompat;

import java.util.Collections;
import java.util.List;

import dev.freebuff.cardisplay.MainActivity;
import dev.freebuff.cardisplay.R;

/**
 * Captures system media audio through MediaProjection (unprivileged), plays it with
 * AudioTrack, and exposes it through a MediaBrowserService + MediaSession.
 * Android Auto connects to this service as a media app and routes the AudioTrack output.
 *
 * The Shizuku helper does not capture audio. AudioPlaybackCapture only needs the normal
 * RECORD_AUDIO permission and the user's MediaProjection consent.
 */
public final class AudioMirrorService extends MediaBrowserServiceCompat {
    private static final String TAG = "AudioMirrorService";

    public static final String ACTION_START =
            "dev.freebuff.cardisplay.action.START_AUDIO";
    public static final String ACTION_STOP =
            "dev.freebuff.cardisplay.action.STOP_AUDIO";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_TARGET_UID = "targetUid";

    private static final String CHANNEL_ID = "audio_mirror";
    private static final int NOTIFICATION_ID = 4102;
    private static final String ROOT_ID = "root";
    private static final String MEDIA_ID = "system_audio";

    private static volatile boolean capturing;

    private MediaSessionCompat mediaSession;
    private AudioRecord audioRecord;
    private AudioTrack audioTrack;
    private Thread audioThread;
    private MediaProjection mediaProjection;
    private volatile boolean paused;

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            Log.i(TAG, "MediaProjection stopped");
            stopCapture();
            stopSelf();
        }
    };

    public static boolean isCapturing() {
        return capturing;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        mediaSession = new MediaSessionCompat(this, "VdAudioMirror");
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                if (!capturing) {
                    Log.i(TAG, "Play requested, but audio capture is not running");
                    updatePlaybackState();
                    return;
                }
                paused = false;
                if (audioTrack != null) {
                    try {
                        audioTrack.play();
                    } catch (Throwable t) {
                        Log.w(TAG, "AudioTrack.play failed", t);
                    }
                }
                updatePlaybackState();
            }

            @Override
            public void onPause() {
                paused = true;
                if (audioTrack != null) {
                    try {
                        audioTrack.pause();
                    } catch (Throwable t) {
                        Log.w(TAG, "AudioTrack.pause failed", t);
                    }
                }
                updatePlaybackState();
            }

            @Override
            public void onStop() {
                stopCapture();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        });
        Intent openIntent = new Intent(this, MainActivity.class);
        mediaSession.setSessionActivity(PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        setSessionToken(mediaSession.getSessionToken());
        // Stay dormant until capture starts so Android Auto does not treat this
        // service as an active media source while audio forwarding is off.
        updatePlaybackState();
    }

    @Nullable
    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid,
            @Nullable Bundle rootHints) {
        return new BrowserRoot(ROOT_ID, null);
    }

    @Override
    public void onLoadChildren(@NonNull String parentId,
            @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        if (!capturing || !ROOT_ID.equals(parentId)) {
            result.sendResult(Collections.emptyList());
            return;
        }
        MediaDescriptionCompat description = new MediaDescriptionCompat.Builder()
                .setMediaId(MEDIA_ID)
                .setTitle("System audio")
                .setSubtitle("Virtual display audio")
                .build();
        MediaBrowserCompat.MediaItem item = new MediaBrowserCompat.MediaItem(
                description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE);
        result.sendResult(Collections.singletonList(item));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopCapture();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action) && intent != null) {
            startForegroundForCapture();
            if (!capturing) {
                int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                int targetUid = intent.getIntExtra(EXTRA_TARGET_UID, -1);
                Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                if (data != null) {
                    startCapture(resultCode, data, targetUid);
                } else {
                    Log.e(TAG, "Missing MediaProjection result data");
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            }
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void startForegroundForCapture() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("System audio mirror")
                .setContentText("Capturing system audio for the virtual display")
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
        startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
    }

    private void startCapture(int resultCode, Intent data, int targetUid) {
        if (capturing) {
            return;
        }
        try {
            MediaProjectionManager manager =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (manager == null) {
                throw new IllegalStateException("MediaProjectionManager unavailable");
            }
            MediaProjection projection = manager.getMediaProjection(resultCode, data);
            if (projection == null) {
                throw new IllegalStateException("getMediaProjection returned null");
            }
            mediaProjection = projection;
            projection.registerCallback(projectionCallback, new Handler(Looper.getMainLooper()));

            AudioPlaybackCaptureConfiguration.Builder captureBuilder =
                    new AudioPlaybackCaptureConfiguration.Builder(projection);
            if (targetUid >= 0) {
                // Single app: match only this UID. Excluding a UID cannot be combined
                // with matching a UID in the capture configuration.
                captureBuilder.addMatchingUid(targetUid);
            } else {
                captureBuilder
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .excludeUid(Process.myUid());
            }
            AudioPlaybackCaptureConfiguration captureConfig = captureBuilder.build();

            final int sampleRate = 48000;
            AudioFormat recordFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            int minBuffer = AudioRecord.getMinBufferSize(sampleRate,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(minBuffer * 2, 64 * 1024);

            AudioRecord record = new AudioRecord.Builder()
                    .setAudioFormat(recordFormat)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                throw new IllegalStateException("AudioRecord not initialized");
            }

            AudioFormat trackFormat = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build();
            AudioAttributes playbackAttributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(playbackAttributes)
                    .setAudioFormat(trackFormat)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                record.release();
                throw new IllegalStateException("AudioTrack not initialized");
            }

            audioRecord = record;
            audioTrack = track;
            paused = false;
            capturing = true;
            // Deliberately do not request audio focus: the source apps are being mirrored and
            // must keep playing so there is audio to capture.
            record.startRecording();
            track.play();

            audioThread = new Thread(() -> audioLoop(record, track, bufferSize), "vd-audio");
            audioThread.start();
            updateMediaMetadata();
            updatePlaybackState();
            mediaSession.setActive(true);
            Log.i(TAG, "Audio capture started: " + sampleRate + " Hz stereo, targetUid="
                    + targetUid);
        } catch (Throwable t) {
            Log.e(TAG, "startCapture failed", t);
            stopCapture();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void audioLoop(AudioRecord record, AudioTrack track, int bufferSize) {
        byte[] buffer = new byte[bufferSize];
        while (capturing && !Thread.currentThread().isInterrupted()) {
            int read = record.read(buffer, 0, buffer.length);
            if (read < 0) {
                if (read != AudioRecord.ERROR_INVALID_OPERATION) {
                    Log.w(TAG, "AudioRecord.read error: " + read);
                }
                break;
            }
            if (read == 0 || paused) {
                continue;
            }
            int written = 0;
            while (written < read && capturing && !paused
                    && !Thread.currentThread().isInterrupted()) {
                int count = track.write(buffer, written, read - written,
                        AudioTrack.WRITE_BLOCKING);
                if (count < 0) {
                    Log.w(TAG, "AudioTrack.write error: " + count);
                    return;
                }
                written += count;
            }
        }
        Log.i(TAG, "Audio loop ended");
    }

    private void stopCapture() {
        capturing = false;
        paused = false;

        AudioRecord record = audioRecord;
        AudioTrack track = audioTrack;
        audioRecord = null;
        audioTrack = null;

        if (record != null) {
            try {
                record.stop();
            } catch (Throwable ignored) {
            }
        }
        Thread thread = audioThread;
        audioThread = null;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (record != null) {
            try {
                record.release();
            } catch (Throwable ignored) {
            }
        }
        if (track != null) {
            try {
                track.pause();
                track.flush();
            } catch (Throwable ignored) {
            }
            try {
                track.release();
            } catch (Throwable ignored) {
            }
        }

        MediaProjection projection = mediaProjection;
        mediaProjection = null;
        if (projection != null) {
            try {
                projection.unregisterCallback(projectionCallback);
            } catch (Throwable ignored) {
            }
            try {
                projection.stop();
            } catch (Throwable ignored) {
            }
        }
        updatePlaybackState();
        updateMediaMetadata();
    }

    private void updateMediaMetadata() {
        if (mediaSession == null) {
            return;
        }
        if (!capturing) {
            mediaSession.setMetadata(new MediaMetadataCompat.Builder().build());
            return;
        }
        MediaMetadataCompat metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, MEDIA_ID)
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "System audio")
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Virtual display audio")
                .build();
        mediaSession.setMetadata(metadata);
    }

    private void updatePlaybackState() {
        if (mediaSession == null) {
            return;
        }
        if (!capturing) {
            if (mediaSession.isActive()) {
                mediaSession.setActive(false);
            }
            mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                    .setState(PlaybackStateCompat.STATE_NONE,
                            PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 0f)
                    .build());
            return;
        }
        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_STOP;
        int state = paused ? PlaybackStateCompat.STATE_PAUSED
                : PlaybackStateCompat.STATE_PLAYING;
        mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build());
    }

    private void createNotificationChannel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.audio_channel_name), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.audio_channel_description));
        manager.createNotificationChannel(channel);
    }

    @Override
    public void onDestroy() {
        stopCapture();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }

}

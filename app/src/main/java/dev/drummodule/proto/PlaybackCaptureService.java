package dev.drummodule.proto;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;

/**
 * Captures what other apps play (YouTube etc.) with Android's playback capture
 * API and feeds it to the native engine, which mixes it into the drum output.
 *
 * Android only allows playback capture inside a foreground service of type
 * mediaProjection, started after the user accepted the screen-capture prompt
 * (Android 14+ enforces that order), so this is a service rather than part of
 * the activity. State is published through static fields the UI polls.
 */
public final class PlaybackCaptureService extends Service {
    static final String EXTRA_RESULT_CODE = "resultCode";
    static final String EXTRA_RESULT_DATA = "resultData";
    static final String EXTRA_MUTE_SPEAKER = "muteSpeaker";
    static final String ACTION_STOP = "dev.drummodule.proto.STOP_CAPTURE";

    static final int SAMPLE_RATE = 48000;
    private static final int CHUNK_FRAMES = 480; // 10 ms per read
    private static final String CHANNEL_ID = "playalong";
    private static final int NOTIFICATION_ID = 1;

    /** Read by the UI. */
    static volatile boolean running;
    static volatile String status = "Off";

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioRecord record;
    private Thread thread;
    private volatile boolean stopThread;
    private int savedMusicVolume = -1;
    private String fgsTypes = "";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;

        // Must be foreground (type mediaProjection) before getMediaProjection().
        try {
            startForegroundCompat();
        } catch (RuntimeException e) {
            fail("Could not start the capture service: " + e);
            return START_NOT_STICKY;
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Needs the recording permission");
            return START_NOT_STICKY;
        }
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = resultData(intent);
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        try {
            projection = mpm.getMediaProjection(resultCode, data);
        } catch (RuntimeException e) {
            fail("Android refused the capture permission: " + e.getMessage());
            return START_NOT_STICKY;
        }
        if (projection == null) {
            fail("Android refused the capture permission");
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                // The user stopped sharing from the status bar, or another app
                // started a capture.
                status = "Stopped by Android (capture ended from outside the app)";
                main.post(PlaybackCaptureService.this::stopSelf);
            }
        }, main);

        String error = startRecording();
        if (error != null) {
            fail(error);
            return START_NOT_STICKY;
        }
        if (intent.getBooleanExtra(EXTRA_MUTE_SPEAKER, false)) muteMusic();
        running = true;
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopRecording();
        restoreMusic();
        if (projection != null) {
            projection.stop();
            projection = null;
        }
        running = false;
        if (status.startsWith("Capturing")) status = "Off";
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private static Intent resultData(Intent intent) {
        return intent.getParcelableExtra(EXTRA_RESULT_DATA); // typed overload is API 33+
    }

    private void fail(String message) {
        status = message;
        stopSelf();
    }

    private void startForegroundCompat() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Play-along capture",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, PlaybackCaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Mixing other apps' audio into the drums")
                .setContentText("Play-along capture is on")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .build();
        // Microphone type too: playback capture is checked like recording, and
        // without it Android may silence the capture once YouTube is in front.
        // It needs RECORD_AUDIO granted, so fall back to mediaProjection alone.
        try {
            if (Build.VERSION.SDK_INT < 30) throw new SecurityException("microphone type needs Android 11");
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            fgsTypes = "mediaProjection + microphone";
        } catch (SecurityException e) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            fgsTypes = "mediaProjection only (" + e.getMessage() + ")";
        }
    }

    /** Returns null on success, otherwise an error message. */
    private String startRecording() {
        AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                // Never capture our own drums back (matters on the Oboe path).
                .excludeUid(Process.myUid())
                .build();

        boolean isFloat = true;
        try {
            record = build(config, AudioFormat.ENCODING_PCM_FLOAT);
        } catch (Exception e) {
            record = null;
        }
        if (record == null || record.getState() != AudioRecord.STATE_INITIALIZED) {
            if (record != null) record.release();
            isFloat = false;
            try {
                record = build(config, AudioFormat.ENCODING_PCM_16BIT);
            } catch (Exception e) {
                return "Could not open the capture: " + e.getMessage();
            }
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                record = null;
                return "Could not open the capture (AudioRecord not initialised)";
            }
        }
        try {
            record.startRecording();
        } catch (IllegalStateException e) {
            record.release();
            record = null;
            return "Could not start the capture: " + e.getMessage();
        }
        final int rate = record.getSampleRate();
        final boolean f = isFloat;
        final AudioRecord rec = record;
        status = "Capturing at " + rate + " Hz (" + (f ? "float" : "16-bit") + "), service: " + fgsTypes;
        NativeEngine.setCaptureActive(true, rate);
        stopThread = false;
        thread = new Thread(() -> readLoop(rec, f), "playalong-capture");
        thread.start();
        return null;
    }

    @SuppressLint("MissingPermission") // checked in onStartCommand; failures are caught by the caller
    private static AudioRecord build(AudioPlaybackCaptureConfiguration config, int encoding) {
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, encoding);
        int bytesPerFrame = encoding == AudioFormat.ENCODING_PCM_FLOAT ? 8 : 4;
        int size = Math.max(min, CHUNK_FRAMES * bytesPerFrame * 8);
        return new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(size)
                .setAudioPlaybackCaptureConfig(config)
                .build();
    }

    private void readLoop(AudioRecord rec, boolean isFloat) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        float[] stereo = new float[CHUNK_FRAMES * 2];
        short[] pcm = isFloat ? null : new short[CHUNK_FRAMES * 2];
        while (!stopThread) {
            int samples;
            if (isFloat) {
                samples = rec.read(stereo, 0, stereo.length, AudioRecord.READ_BLOCKING);
            } else {
                samples = rec.read(pcm, 0, pcm.length, AudioRecord.READ_BLOCKING);
                for (int i = 0; i < samples; i++) stereo[i] = pcm[i] / 32768f;
            }
            if (samples < 0) {
                status = "Capture read failed (error " + samples + ")";
                break;
            }
            if (samples > 0) NativeEngine.pushCapture(stereo, samples / 2);
        }
    }

    private void stopRecording() {
        stopThread = true;
        if (record != null) {
            try {
                record.stop();
            } catch (IllegalStateException ignored) {
            }
        }
        if (thread != null) {
            try {
                thread.join(500);
            } catch (InterruptedException ignored) {
            }
            thread = null;
        }
        NativeEngine.setCaptureActive(false, 0);
        if (record != null) {
            record.release();
            record = null;
        }
    }

    // While the direct USB driver owns the interface, YouTube's own output
    // goes to the phone speaker, so you'd hear it twice. Turning media volume
    // down silences the speaker; the capture is reported to be taken before
    // the volume is applied (unverified on the Oppo: watch "in peak").
    private void muteMusic() {
        AudioManager am = getSystemService(AudioManager.class);
        try {
            savedMusicVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        } catch (SecurityException e) {
            savedMusicVolume = -1;
        }
    }

    private void restoreMusic() {
        if (savedMusicVolume < 0) return;
        try {
            getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0);
        } catch (SecurityException ignored) {
        }
        savedMusicVolume = -1;
    }

    static Intent stopIntent(Context c) {
        return new Intent(c, PlaybackCaptureService.class).setAction(ACTION_STOP);
    }
}

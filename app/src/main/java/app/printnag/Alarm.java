package app.printnag;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * The nagging itself: a sound on the alarm volume and a buzz, every few seconds, until Stop.
 * Both sources use it: the printers on Wi-Fi, and the Bambu Handy notifications.
 */
final class Alarm {
    static volatile boolean alarming;
    static volatile String text = "";
    static volatile String key;

    private static final String CHANNEL = "alarm";
    private static final int NOTE_ID = 1;
    private static final long MAX_MS = 2 * 60 * 60 * 1000L; // give up after 2 hours
    private static final long LONG_SOUND_MS = 4000L;
    // The same numbers in NotificationManager and in NotificationListenerService.
    private static final int FILTER_ALL = 1, FILTER_PRIORITY = 2, FILTER_NONE = 3, FILTER_ALARMS = 4;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static Context app;
    private static PowerManager.WakeLock wakeLock;
    private static MediaPlayer player;
    private static ToneGenerator tone;
    private static AudioTrack siren;
    private static long alarmStart;
    private static int savedVolume = -1;
    private static int savedFilter = -1;

    private Alarm() {}

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!alarming) return;
            if (System.currentTimeMillis() - alarmStart > MAX_MS) {
                Prefs.addLog(app, "Alarm gave up after 2 hours");
                stopNow();
                return;
            }
            ping();
            handler.postDelayed(this, Prefs.interval(app) * 1000L);
        }
    };

    private static final Runnable cutSound = new Runnable() {
        @Override
        public void run() {
            releasePlayer();
        }
    };

    /** Starts the nagging, or updates its text if it is already running. Safe from any thread. */
    static void start(Context c, final String what, final String sourceKey) {
        final Context a = c.getApplicationContext();
        handler.post(new Runnable() {
            @Override
            public void run() {
                app = a;
                startNow(what, sourceKey);
            }
        });
    }

    /** Safe from any thread. */
    static void stop(Context c) {
        final Context a = c.getApplicationContext();
        handler.post(new Runnable() {
            @Override
            public void run() {
                app = a;
                stopNow();
            }
        });
    }

    private static void startNow(String what, String sourceKey) {
        text = what == null ? "" : what;
        key = sourceKey;
        if (!alarming) {
            alarming = true;
            alarmStart = System.currentTimeMillis();
            try {
                PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "printnag:alarm");
                wakeLock.acquire(MAX_MS + 60000L);
            } catch (Exception ignored) {
            }
            // Do Not Disturb off for as long as the alarm runs. It is put back afterwards.
            savedFilter = -1;
            if (Prefs.overrideDnd(app)) {
                try {
                    int f = getFilter();
                    if (f == FILTER_PRIORITY || f == FILTER_NONE || f == FILTER_ALARMS) {
                        savedFilter = f;
                        setFilter(FILTER_ALL);
                    }
                } catch (Exception ignored) {
                }
            }
            // The alarm volume is separate from the ringer, so silent mode does not mute it.
            savedVolume = -1;
            try {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
                int target = Math.max(1, Math.round(max * Prefs.volume(app) / 100f));
                am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0);
            } catch (Exception ignored) {
            }
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        showNotification();
    }

    private static void stopNow() {
        alarming = false;
        key = null;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(cutSound);
        releasePlayer();
        if (tone != null) {
            try {
                tone.release();
            } catch (Exception ignored) {
            }
            tone = null;
        }
        if (app == null) return;
        try {
            Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.cancel();
        } catch (Exception ignored) {
        }
        if (savedVolume >= 0) {
            try {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0);
            } catch (Exception ignored) {
            }
            savedVolume = -1;
        }
        if (savedFilter >= 0) {
            try {
                setFilter(savedFilter);
            } catch (Exception ignored) {
            }
            savedFilter = -1;
        }
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(NOTE_ID);
        } catch (Exception ignored) {
        }
    }

    private static int getFilter() {
        WatcherService w = WatcherService.instance;
        if (w != null && WatcherService.connected) return w.getCurrentInterruptionFilter();
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm.getCurrentInterruptionFilter();
    }

    private static void setFilter(int filter) {
        WatcherService w = WatcherService.instance;
        if (w != null && WatcherService.connected) {
            w.requestInterruptionFilter(filter);
            return;
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.setInterruptionFilter(filter);
    }

    /** One ping: sound on the alarm channel, and a buzz. */
    private static void ping() {
        AudioAttributes alarmAudio = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        int sound = Prefs.sound(app);
        boolean longSound = sound == 2;
        handler.removeCallbacks(cutSound);
        releasePlayer();
        if (sound == 0) {
            if (!playSiren(alarmAudio)) beep();
        } else {
            try {
                Uri uri = RingtoneManager.getDefaultUri(longSound ? RingtoneManager.TYPE_ALARM : RingtoneManager.TYPE_NOTIFICATION);
                if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (uri == null) throw new IllegalStateException("no sound set on this phone");
                MediaPlayer p = new MediaPlayer();
                p.setAudioAttributes(alarmAudio);
                p.setDataSource(app, uri);
                p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                    @Override
                    public void onPrepared(MediaPlayer mp) {
                        try {
                            mp.start();
                        } catch (Exception ignored) {
                        }
                    }
                });
                p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                    @Override
                    public boolean onError(MediaPlayer mp, int what, int extra) {
                        beep();
                        return true;
                    }
                });
                p.prepareAsync();
                player = p;
                if (longSound) handler.postDelayed(cutSound, LONG_SOUND_MS);
            } catch (Exception ex) {
                releasePlayer();
                beep();
            }
        }
        if (Prefs.vibrate(app)) {
            try {
                Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    v.vibrate(VibrationEffect.createWaveform(new long[]{0, 400, 150, 400}, -1), alarmAudio);
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** A wailing siren, made in code, as long as the interval allows (1 to 3 seconds). */
    private static boolean playSiren(AudioAttributes alarmAudio) {
        try {
            int rate = 22050;
            double secs = Math.max(1.0, Math.min(3.0, Prefs.interval(app) - 0.5));
            int n = (int) (rate * secs);
            short[] buf = new short[n];
            double phase = 0;
            for (int i = 0; i < n; i++) {
                double t = i / (double) rate;
                double f = 1150 + 450 * Math.sin(2 * Math.PI * 3 * t);
                phase += 2 * Math.PI * f / rate;
                double s = Math.sin(phase) * 3;
                if (s > 1) s = 1;
                if (s < -1) s = -1;
                double env = Math.min(1.0, Math.min(i, n - 1 - i) / 200.0);
                buf[i] = (short) (s * env * 30000);
            }
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(alarmAudio)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(n * 2)
                    .build();
            t.write(buf, 0, n);
            t.play();
            siren = t;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Fallback when no other sound can be played. */
    private static void beep() {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
            tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800);
        } catch (Exception ignored) {
        }
    }

    private static void releasePlayer() {
        if (siren != null) {
            try {
                siren.release();
            } catch (Exception ignored) {
            }
            siren = null;
        }
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private static void showNotification() {
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Printer alarm", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Shown while the alarm is running, with a Stop button");
            ch.setSound(null, null); // the app plays its own sound
            ch.enableVibration(false);
            ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);

            Intent open = new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pOpen = PendingIntent.getActivity(app, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent pStop = ActionReceiver.pending(app, ActionReceiver.STOP, 1);
            Notification.Action stop = new Notification.Action.Builder(
                    Icon.createWithResource(app, R.drawable.ic_bell), "Stop alarm", pStop).build();
            Notification note = new Notification.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.ic_bell)
                    .setContentTitle("Printer needs attention")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setColor(0xFFD32F2F)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(pOpen)
                    .addAction(stop)
                    .build();
            nm.notify(NOTE_ID, note);
        } catch (Exception ignored) {
        }
    }
}

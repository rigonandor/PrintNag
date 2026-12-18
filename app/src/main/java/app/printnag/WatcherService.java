package app.printnag;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Locale;

/**
 * Android keeps this service running in the background once "notification access" is granted.
 * It sees every notification, picks out the printer app's, and nags until Stop is pressed.
 */
public class WatcherService extends NotificationListenerService {
    static volatile WatcherService instance;
    static volatile boolean connected;
    static volatile boolean alarming;
    static volatile String alarmText = "";

    private static final String CHANNEL = "alarm";
    private static final int NOTE_ID = 1;
    private static final long MAX_MS = 2 * 60 * 60 * 1000L; // give up after 2 hours
    private static final long LONG_SOUND_MS = 4000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, String> seen = new HashMap<>();
    private PowerManager.WakeLock wakeLock;
    private MediaPlayer player;
    private ToneGenerator tone;
    private AudioTrack siren;
    private String alarmKey;
    private long alarmStart;
    private int savedVolume = -1;
    private int savedFilter = -1;
    private boolean lastLogWasProgress;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!alarming) return;
            if (System.currentTimeMillis() - alarmStart > MAX_MS) {
                Prefs.addLog(WatcherService.this, "Alarm gave up after 2 hours");
                stopAlarm();
                return;
            }
            ping();
            handler.postDelayed(this, Prefs.interval(WatcherService.this) * 1000L);
        }
    };

    private final Runnable cutSound = new Runnable() {
        @Override
        public void run() {
            releasePlayer();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        connected = true;
        createChannel();
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        try {
            requestRebind(new ComponentName(this, WatcherService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (alarming) stopAlarm();
        connected = false;
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.equals(getPackageName())) return;
        if (!Prefs.containsAny(pkg.toLowerCase(Locale.ROOT), Prefs.split(Prefs.packages(this)))) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        Bundle e = n.extras == null ? new Bundle() : n.extras;
        String title = str(e, Notification.EXTRA_TITLE);
        String text = str(e, Notification.EXTRA_TEXT);
        String big = str(e, Notification.EXTRA_BIG_TEXT);
        String full = title;
        if (!text.isEmpty()) full = full.isEmpty() ? text : full + ": " + text;
        if (!big.isEmpty() && !big.equals(text)) full = full.isEmpty() ? big : full + " " + big;
        if (full.isEmpty() && n.tickerText != null) full = n.tickerText.toString();
        full = full.trim();
        if (full.isEmpty()) return;

        // The same message posted again (an update with no new words) does not count twice.
        String key = sbn.getKey();
        if (full.equals(seen.get(key))) return;
        if (seen.size() > 200) seen.clear();
        seen.put(key, full);

        boolean progress = sbn.isOngoing()
                || e.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
                || e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        String lower = full.toLowerCase(Locale.ROOT);

        boolean alert;
        String why;
        if (Prefs.containsAny(lower, Prefs.split(Prefs.alertWords(this)))) {
            alert = true;
            why = "ALARM (problem word)";
        } else if (Prefs.containsAny(lower, Prefs.split(Prefs.ignoreWords(this)))) {
            alert = false;
            why = "ignored (success word)";
        } else if (progress && Prefs.ignoreOngoing(this)) {
            alert = false;
            why = "ignored (progress)";
        } else if (Prefs.unknownAlerts(this)) {
            alert = true;
            why = "ALARM (unknown message)";
        } else {
            alert = false;
            why = "ignored (no problem word)";
        }
        if (alert && !Prefs.enabled(this)) {
            alert = false;
            why = "would alarm, but watching is paused";
        }

        // Progress updates arrive all the time: log the first of a run only.
        boolean isProgressLine = !alert && progress;
        if (!(isProgressLine && lastLogWasProgress)) Prefs.addLog(this, why + " | " + full);
        lastLogWasProgress = isProgressLine;

        if (alert) startAlarm(full, key);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        if (sbn == null) return;
        String key = sbn.getKey();
        seen.remove(key);
        boolean byUser = reason == REASON_CANCEL || reason == REASON_CLICK;
        if (alarming && byUser && key != null && key.equals(alarmKey) && Prefs.stopOnDismiss(this)) {
            Prefs.addLog(this, "Alarm stopped: you opened or dismissed the printer notification");
            stopAlarm();
        }
    }

    /** Starts the nagging, or updates its text if it is already running. */
    void startAlarm(String text, String key) {
        alarmText = text == null ? "" : text;
        alarmKey = key;
        if (!alarming) {
            alarming = true;
            alarmStart = System.currentTimeMillis();
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "printnag:alarm");
                wakeLock.acquire(MAX_MS + 60000L);
            } catch (Exception ignored) {
            }
            // Do Not Disturb off for as long as the alarm runs. It is put back afterwards.
            savedFilter = -1;
            if (Prefs.overrideDnd(this)) {
                try {
                    int f = getCurrentInterruptionFilter();
                    if (f == INTERRUPTION_FILTER_PRIORITY || f == INTERRUPTION_FILTER_NONE || f == INTERRUPTION_FILTER_ALARMS) {
                        savedFilter = f;
                        requestInterruptionFilter(INTERRUPTION_FILTER_ALL);
                    }
                } catch (Exception ignored) {
                }
            }
            // The alarm volume is separate from the ringer, so silent mode does not mute it.
            savedVolume = -1;
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
                int target = Math.max(1, Math.round(max * Prefs.volume(this) / 100f));
                am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0);
            } catch (Exception ignored) {
            }
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        showAlarmNotification();
    }

    void stopAlarm() {
        alarming = false;
        alarmKey = null;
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
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.cancel();
        } catch (Exception ignored) {
        }
        if (savedVolume >= 0) {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0);
            } catch (Exception ignored) {
            }
            savedVolume = -1;
        }
        if (savedFilter >= 0) {
            try {
                requestInterruptionFilter(savedFilter);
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
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(NOTE_ID);
        } catch (Exception ignored) {
        }
    }

    /** One ping: sound on the alarm channel, and a buzz. */
    private void ping() {
        AudioAttributes alarmAudio = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        int sound = Prefs.sound(this);
        boolean longSound = sound == 2;
        handler.removeCallbacks(cutSound);
        releasePlayer();
        if (sound == 0) {
            if (!playSiren(alarmAudio)) beep();
        } else try {
            Uri uri = RingtoneManager.getDefaultUri(longSound ? RingtoneManager.TYPE_ALARM : RingtoneManager.TYPE_NOTIFICATION);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) throw new IllegalStateException("no sound set on this phone");
            MediaPlayer p = new MediaPlayer();
            p.setAudioAttributes(alarmAudio);
            p.setDataSource(this, uri);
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
        if (Prefs.vibrate(this)) {
            try {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    v.vibrate(VibrationEffect.createWaveform(new long[]{0, 400, 150, 400}, -1), alarmAudio);
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** A wailing siren, made in code, as long as the interval allows (1 to 3 seconds). */
    private boolean playSiren(AudioAttributes alarmAudio) {
        try {
            int rate = 22050;
            double secs = Math.max(1.0, Math.min(3.0, Prefs.interval(this) - 0.5));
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

    /** Fallback when the phone's own sound cannot be played. */
    private void beep() {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
            tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800);
        } catch (Exception ignored) {
        }
    }

    private void releasePlayer() {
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

    private void createChannel() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Printer alarm", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Shown while the alarm is running, with a Stop button");
            ch.setSound(null, null); // the app plays its own sound
            ch.enableVibration(false);
            ch.setBypassDnd(true);
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {
        }
    }

    private void showAlarmNotification() {
        try {
            createChannel();
            Intent open = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pOpen = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent pStop = ActionReceiver.pending(this, ActionReceiver.STOP, 1);
            Notification.Action stop = new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_bell), "Stop alarm", pStop).build();
            Notification note = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_bell)
                    .setContentTitle("Printer needs attention")
                    .setContentText(alarmText)
                    .setStyle(new Notification.BigTextStyle().bigText(alarmText))
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setColor(0xFFD32F2F)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(pOpen)
                    .addAction(stop)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTE_ID, note);
        } catch (Exception ignored) {
        }
    }

    private static String str(Bundle e, String key) {
        CharSequence cs = e.getCharSequence(key);
        return cs == null ? "" : cs.toString().trim();
    }
}

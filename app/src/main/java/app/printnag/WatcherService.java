package app.printnag;

import android.app.Notification;
import android.content.ComponentName;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.HashMap;
import java.util.Locale;

/**
 * The backup source: Bambu Handy's own notifications.
 * Android keeps this service running once "notification access" is granted.
 */
public class WatcherService extends NotificationListenerService {
    static volatile WatcherService instance;
    static volatile boolean connected;

    private final HashMap<String, String> seen = new HashMap<>();
    private boolean lastLogWasProgress;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        connected = true;
        MonitorService.apply(this); // also (re)starts the direct printer monitoring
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
            why = "ALARM (Handy, problem word)";
        } else if (Prefs.containsAny(lower, Prefs.split(Prefs.ignoreWords(this)))) {
            alert = false;
            why = "Handy ignored (success word)";
        } else if (progress && Prefs.ignoreOngoing(this)) {
            alert = false;
            why = "Handy ignored (progress)";
        } else if (Prefs.unknownAlerts(this)) {
            alert = true;
            why = "ALARM (Handy, unknown message)";
        } else {
            alert = false;
            why = "Handy ignored (no problem word)";
        }
        if (alert && !Prefs.enabled(this)) {
            alert = false;
            why = "Handy: would alarm, but alarms are off";
        }

        // Progress updates arrive all the time: log the first of a run only.
        boolean isProgressLine = !alert && progress;
        if (!(isProgressLine && lastLogWasProgress)) Prefs.addLog(this, why + " | " + full);
        lastLogWasProgress = isProgressLine;

        if (alert) Alarm.start(this, full, key);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        if (sbn == null) return;
        String key = sbn.getKey();
        seen.remove(key);
        boolean byUser = reason == REASON_CANCEL || reason == REASON_CLICK;
        if (Alarm.alarming && byUser && key != null && key.equals(Alarm.key) && Prefs.stopOnDismiss(this)) {
            Prefs.addLog(this, "Alarm stopped: you opened or dismissed the printer notification");
            Alarm.stop(this);
        }
    }

    private static String str(Bundle e, String key) {
        CharSequence cs = e.getCharSequence(key);
        return cs == null ? "" : cs.toString().trim();
    }
}

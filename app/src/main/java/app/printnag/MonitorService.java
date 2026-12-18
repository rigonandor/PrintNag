package app.printnag;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps a connection to each printer on the home network and raises the alarm when one reports a problem.
 * Runs as a foreground service, so Android shows a small permanent notification for it.
 */
public class MonitorService extends Service implements PrinterLink.Listener {
    static volatile MonitorService instance;

    private static final String CHANNEL = "monitor";
    private static final int NOTE_ID = 2;
    private static final long LOOP_MS = 15000L;
    private static final long GRACE_MS = 3 * 60 * 1000L;
    private static final long QUIET_ASK_MS = 60000L;
    private static final long QUIET_RECONNECT_MS = 180000L;

    private volatile List<PrinterLink> links = new ArrayList<>();
    private HandlerThread thread;
    private Handler worker;
    private PowerManager.WakeLock wakeLock;
    private ConnectivityManager.NetworkCallback netCallback;
    private String config = "";
    private String shownStatus = "";
    private volatile long graceUntil;

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            try {
                long now = System.currentTimeMillis();
                int up = 0;
                for (PrinterLink l : links) {
                    if (l.isConnected()) {
                        up++;
                        long quiet = now - l.lastMessage;
                        if (quiet > QUIET_RECONNECT_MS) l.dispose();
                        else if (quiet > QUIET_ASK_MS) l.requestFullStatus();
                    } else {
                        l.connect();
                    }
                }
                // The phone may sleep only when no printer is reachable (away from home).
                boolean keepAwake = up > 0 || now < graceUntil;
                if (keepAwake && !wakeLock.isHeld()) wakeLock.acquire();
                if (!keepAwake && wakeLock.isHeld()) wakeLock.release();
                String status = statusText(up);
                if (!status.equals(shownStatus)) {
                    shownStatus = status;
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    nm.notify(NOTE_ID, note(status));
                }
            } catch (Exception ignored) {
            }
            worker.postDelayed(this, LOOP_MS);
        }
    };

    /** Starts, reloads or stops the monitoring, to match the saved printers. */
    static void apply(Context c) {
        Intent i = new Intent(c, MonitorService.class);
        try {
            if (Prefs.anyPrinter(c)) c.startForegroundService(i);
            else c.stopService(i);
        } catch (Exception e) {
            Prefs.addLog(c, "Could not start the printer monitoring: " + e.getMessage());
        }
    }

    static PrinterLink linkFor(int slot) {
        MonitorService s = instance;
        if (s == null) return null;
        for (PrinterLink l : s.links) if (l.slot == slot) return l;
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Printer monitoring", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Shows that the app is listening to the printers");
        nm.createNotificationChannel(ch);
        shownStatus = "Starting";
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE_ID, note(shownStatus), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTE_ID, note(shownStatus));
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "printnag:monitor");
        wakeLock.setReferenceCounted(false);
        thread = new HandlerThread("printnag-links");
        thread.start();
        worker = new Handler(thread.getLooper());
        graceUntil = System.currentTimeMillis() + GRACE_MS;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    // A new network (coming home): stay awake a few minutes and try at once.
                    graceUntil = System.currentTimeMillis() + GRACE_MS;
                    worker.removeCallbacks(loop);
                    worker.postDelayed(loop, 2000);
                }
            };
            cm.registerDefaultNetworkCallback(netCallback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        worker.post(new Runnable() {
            @Override
            public void run() {
                reload();
            }
        });
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        instance = null;
        try {
            if (netCallback != null) {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                cm.unregisterNetworkCallback(netCallback);
            }
        } catch (Exception ignored) {
        }
        final List<PrinterLink> old = links;
        links = new ArrayList<>();
        worker.removeCallbacks(loop);
        worker.post(new Runnable() {
            @Override
            public void run() {
                for (PrinterLink l : old) l.close();
                thread.quitSafely();
            }
        });
        try {
            if (wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    /** Worker thread. Rebuilds the connections only when the saved printers changed. */
    private void reload() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Prefs.MAX_PRINTERS; i++) {
            if (!Prefs.printerReady(this, i)) continue;
            b.append(i).append('|').append(Prefs.printer(this, i, "name")).append('|')
                    .append(Prefs.printer(this, i, "ip")).append('|')
                    .append(Prefs.printer(this, i, "serial")).append('|')
                    .append(Prefs.printer(this, i, "code")).append('\n');
        }
        b.append(Prefs.hmsAlerts(this));
        String now = b.toString();
        if (!now.equals(config)) {
            config = now;
            for (PrinterLink l : links) l.close();
            List<PrinterLink> fresh = new ArrayList<>();
            for (int i = 0; i < Prefs.MAX_PRINTERS; i++) {
                if (!Prefs.printerReady(this, i)) continue;
                fresh.add(new PrinterLink(i, Prefs.printer(this, i, "name"), Prefs.printer(this, i, "ip"),
                        Prefs.printer(this, i, "serial"), Prefs.printer(this, i, "code"),
                        Prefs.hmsAlerts(this), this));
            }
            links = fresh;
            graceUntil = System.currentTimeMillis() + GRACE_MS;
        }
        worker.removeCallbacks(loop);
        worker.post(loop);
    }

    @Override
    public void onProblem(PrinterLink link, String what) {
        String text = link.name + ": " + what;
        if (Prefs.enabled(this)) {
            Prefs.addLog(this, "ALARM (printer) | " + text);
            Alarm.start(this, text, "direct:" + link.slot);
        } else {
            Prefs.addLog(this, "Printer: would alarm, but alarms are off | " + text);
        }
    }

    @Override
    public void onInfo(PrinterLink link, String what) {
        Prefs.addLog(this, "Printer | " + link.name + ": " + what);
    }

    private String statusText(int up) {
        int total = links.size(), printing = 0;
        for (PrinterLink l : links) if (l.isConnected() && l.state.equals("RUNNING")) printing++;
        if (up == 0) return "No printer reachable (" + total + " saved)";
        return up + " of " + total + " printers connected" + (printing > 0 ? ", " + printing + " printing" : "");
    }

    private Notification note(String status) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pOpen = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_bell)
                .setContentTitle("Print Nag is listening")
                .setContentText(status)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pOpen)
                .build();
    }
}

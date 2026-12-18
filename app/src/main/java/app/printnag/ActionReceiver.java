package app.printnag;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The Stop button on the alarm notification. */
public class ActionReceiver extends BroadcastReceiver {
    static final String STOP = "app.printnag.STOP";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (STOP.equals(action)) {
            Prefs.addLog(context, "Alarm stopped by you");
            Alarm.stop(context);
        }
    }

    static PendingIntent pending(Context c, String action, int code) {
        Intent i = new Intent(c, ActionReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(c, code, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}

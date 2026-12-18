package app.printnag;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** All settings live here, stored on the phone only. */
final class Prefs {
    static final String DEF_PACKAGES = "bambulab";
    static final String DEF_ALERT = "fail, error, paused, stopped, spaghetti, cancel, problem, abnormal, runout, ran out, clog, jam, incomplete";
    static final String DEF_IGNORE = "success, completed, finished, complete";
    private static final int LOG_LINES = 40;

    private Prefs() {}

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("printnag", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return sp(c).getBoolean("enabled", true); }
    static boolean vibrate(Context c) { return sp(c).getBoolean("vibrate", true); }
    /** 0 siren, 1 short ping, 2 the phone's alarm tone. */
    static int sound(Context c) { return sp(c).getInt("sound", 0); }
    static boolean overrideDnd(Context c) { return sp(c).getBoolean("overrideDnd", true); }
    static boolean unknownAlerts(Context c) { return sp(c).getBoolean("unknownAlerts", true); }
    static boolean ignoreOngoing(Context c) { return sp(c).getBoolean("ignoreOngoing", true); }
    static boolean stopOnDismiss(Context c) { return sp(c).getBoolean("stopOnDismiss", true); }
    static boolean hmsAlerts(Context c) { return sp(c).getBoolean("hmsAlerts", true); }

    static final int MAX_PRINTERS = 4;

    /** field is one of: name, ip, serial, code. */
    static String printer(Context c, int slot, String field) {
        return sp(c).getString("p" + slot + "_" + field, "").trim();
    }

    static boolean printerReady(Context c, int slot) {
        return !printer(c, slot, "ip").isEmpty() && !printer(c, slot, "serial").isEmpty() && !printer(c, slot, "code").isEmpty();
    }

    static boolean anyPrinter(Context c) {
        for (int i = 0; i < MAX_PRINTERS; i++) if (printerReady(c, i)) return true;
        return false;
    }

    /** Seconds between pings. */
    static int interval(Context c) {
        return Math.max(2, Math.min(3600, sp(c).getInt("interval", 10)));
    }

    /** Alarm loudness, 10 to 100 percent of the phone's alarm volume. */
    static int volume(Context c) {
        return Math.max(10, Math.min(100, sp(c).getInt("volume", 100)));
    }

    static String packages(Context c) { return sp(c).getString("packages", DEF_PACKAGES); }
    static String alertWords(Context c) { return sp(c).getString("alert", DEF_ALERT); }
    static String ignoreWords(Context c) { return sp(c).getString("ignore", DEF_IGNORE); }

    static void put(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); }
    static void put(Context c, String key, int v) { sp(c).edit().putInt(key, v).apply(); }
    static void put(Context c, String key, String v) { sp(c).edit().putString(key, v).apply(); }

    /** "a, B ,c" becomes [a, b, c]. */
    static List<String> split(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String part : s.split(",")) {
            String t = part.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    static boolean containsAny(String lowerText, List<String> words) {
        for (String w : words) {
            if (lowerText.contains(w)) return true;
        }
        return false;
    }

    static String log(Context c) { return sp(c).getString("log", ""); }

    static void clearLog(Context c) { sp(c).edit().remove("log").apply(); }

    /** Newest line first, the last 40 lines are kept. */
    static void addLog(Context c, String line) {
        String time = new SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()).format(new Date());
        String[] old = log(c).split("\n");
        StringBuilder b = new StringBuilder(time).append("  ").append(line.replace('\n', ' '));
        int kept = 1;
        for (String o : old) {
            if (o.isEmpty()) continue;
            if (kept++ >= LOG_LINES) break;
            b.append('\n').append(o);
        }
        sp(c).edit().putString("log", b.toString()).apply();
    }
}

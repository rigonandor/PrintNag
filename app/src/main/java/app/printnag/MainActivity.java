package app.printnag;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/** The one settings screen. */
public class MainActivity extends Activity {
    private static final String[] KEYS = {"name", "ip", "serial", "code"};
    private static final String[] HINTS = {"Name, for example X1C left", "IP address, for example 192.168.1.50", "Serial number", "Access code"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final EditText[][] fields = new EditText[Prefs.MAX_PRINTERS][KEYS.length];
    private final TextView[] printerStatus = new TextView[Prefs.MAX_PRINTERS];
    private TextView status, volumeLabel, logView;
    private Button stop, access, battery, find;
    private EditText interval;
    private String shownLog = null;
    private boolean printersChanged;

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    private abstract static class Saver implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

        @Override
        public void onTextChanged(CharSequence s, int a, int b, int c) {}
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_main);
        status = findViewById(R.id.status);
        volumeLabel = findViewById(R.id.volume_label);
        logView = findViewById(R.id.log);
        stop = findViewById(R.id.stop);
        access = findViewById(R.id.access);
        battery = findViewById(R.id.battery);
        find = findViewById(R.id.find);
        interval = findViewById(R.id.interval);

        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.addLog(MainActivity.this, "Alarm stopped by you");
                Alarm.stop(MainActivity.this);
            }
        });

        Switch enabled = findViewById(R.id.enabled);
        enabled.setChecked(Prefs.enabled(this));
        bind(enabled, "enabled");
        bind((CheckBox) findViewById(R.id.vibrate), "vibrate", Prefs.vibrate(this));
        bind((CheckBox) findViewById(R.id.override_dnd), "overrideDnd", Prefs.overrideDnd(this));
        bind((CheckBox) findViewById(R.id.unknown_alerts), "unknownAlerts", Prefs.unknownAlerts(this));
        bind((CheckBox) findViewById(R.id.ignore_ongoing), "ignoreOngoing", Prefs.ignoreOngoing(this));
        bind((CheckBox) findViewById(R.id.stop_on_dismiss), "stopOnDismiss", Prefs.stopOnDismiss(this));

        CheckBox hms = findViewById(R.id.hms_alerts);
        hms.setChecked(Prefs.hmsAlerts(this));
        hms.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.put(MainActivity.this, "hmsAlerts", on);
                MonitorService.apply(MainActivity.this);
            }
        });

        RadioGroup sound = findViewById(R.id.sound);
        int chosen = Prefs.sound(this);
        sound.check(chosen == 1 ? R.id.sound_ping : chosen == 2 ? R.id.sound_tone : R.id.sound_siren);
        sound.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int id) {
                Prefs.put(MainActivity.this, "sound", id == R.id.sound_ping ? 1 : id == R.id.sound_tone ? 2 : 0);
            }
        });

        interval.setText(String.valueOf(Prefs.interval(this)));
        interval.addTextChangedListener(new Saver() {
            @Override
            public void afterTextChanged(Editable s) {
                try {
                    int n = Integer.parseInt(s.toString().trim());
                    if (n >= 2 && n <= 3600) Prefs.put(MainActivity.this, "interval", n);
                } catch (NumberFormatException ignored) {
                }
            }
        });
        quick(R.id.sec5, 5);
        quick(R.id.sec10, 10);
        quick(R.id.sec30, 30);

        SeekBar volume = findViewById(R.id.volume);
        volume.setMax(100);
        volume.setProgress(Prefs.volume(this));
        volumeLabel.setText("Loudness: " + Prefs.volume(this) + "%");
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                int v = Math.max(10, value);
                Prefs.put(MainActivity.this, "volume", v);
                volumeLabel.setText("Loudness: " + v + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {}

            @Override
            public void onStopTrackingTouch(SeekBar bar) {}
        });

        text(R.id.packages, "packages", Prefs.packages(this));
        text(R.id.alert_words, "alert", Prefs.alertWords(this));
        text(R.id.ignore_words, "ignore", Prefs.ignoreWords(this));

        buildPrinters();
        find.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                findPrinters();
            }
        });
        findViewById(R.id.apply).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                printersChanged = false;
                MonitorService.apply(MainActivity.this);
                Toast.makeText(MainActivity.this,
                        Prefs.anyPrinter(MainActivity.this) ? "Saved. Connecting to the printers." : "A printer needs an IP address, a serial number and an access code.",
                        Toast.LENGTH_LONG).show();
            }
        });

        findViewById(R.id.test).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.addLog(MainActivity.this, "Test alarm started");
                Alarm.start(MainActivity.this, "Test alarm. Press Stop to end it.", null);
            }
        });

        access.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            }
        });
        findViewById(R.id.app_info).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
            }
        });
        battery.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            }
        });
        findViewById(R.id.clear_log).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.clearLog(MainActivity.this);
                refresh();
            }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        MonitorService.apply(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        if (printersChanged) {
            printersChanged = false;
            MonitorService.apply(this);
        }
        super.onPause();
    }

    /** Four slots, each with a status line and four text fields. */
    private void buildPrinters() {
        LinearLayout box = findViewById(R.id.printers);
        float dp = getResources().getDisplayMetrics().density;
        for (int i = 0; i < Prefs.MAX_PRINTERS; i++) {
            TextView head = new TextView(this);
            head.setText("Printer " + (i + 1));
            head.setTextSize(15);
            head.setTypeface(null, android.graphics.Typeface.BOLD);
            head.setPadding(0, (int) (16 * dp), 0, 0);
            box.addView(head);
            TextView st = new TextView(this);
            st.setTextSize(13);
            box.addView(st);
            printerStatus[i] = st;
            for (int k = 0; k < KEYS.length; k++) {
                final String key = "p" + i + "_" + KEYS[k];
                final boolean serial = k == 2;
                EditText e = new EditText(this);
                e.setHint(HINTS[k]);
                e.setSingleLine(true);
                e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | (serial ? InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS : 0)
                        | (k == 0 ? 0 : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
                e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                e.setText(Prefs.printer(this, i, KEYS[k]));
                e.addTextChangedListener(new Saver() {
                    @Override
                    public void afterTextChanged(Editable s) {
                        String v = s.toString().trim();
                        Prefs.put(MainActivity.this, key, serial ? v.toUpperCase(Locale.ROOT) : v);
                        printersChanged = true;
                    }
                });
                box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                fields[i][k] = e;
            }
        }
    }

    /** Listens on the Wi-Fi for 10 seconds and fills in what the printers announce. */
    private void findPrinters() {
        find.setEnabled(false);
        find.setText("Listening for 10 seconds");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<String[]> found = Discovery.find(MainActivity.this);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        find.setEnabled(true);
                        find.setText("Find printers on this Wi-Fi");
                        int added = 0, updated = 0;
                        for (String[] p : found) {
                            int slot = -1;
                            for (int i = 0; i < Prefs.MAX_PRINTERS; i++) {
                                if (fields[i][2].getText().toString().trim().equalsIgnoreCase(p[0])) slot = i;
                            }
                            if (slot >= 0) {
                                if (!fields[slot][1].getText().toString().trim().equals(p[1])) {
                                    fields[slot][1].setText(p[1]);
                                    updated++;
                                }
                                continue;
                            }
                            for (int i = 0; i < Prefs.MAX_PRINTERS && slot < 0; i++) {
                                if (fields[i][1].getText().toString().trim().isEmpty()
                                        && fields[i][2].getText().toString().trim().isEmpty()) slot = i;
                            }
                            if (slot < 0) continue;
                            if (fields[slot][0].getText().toString().trim().isEmpty()) {
                                fields[slot][0].setText(p[2].isEmpty() ? p[3] : p[2]);
                            }
                            fields[slot][1].setText(p[1]);
                            fields[slot][2].setText(p[0]);
                            added++;
                        }
                        String msg = found.isEmpty()
                                ? "No printer answered. Type the details in by hand."
                                : "Heard " + found.size() + " printer(s): " + added + " added, " + updated + " updated. Now type each access code.";
                        Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void refresh() {
        boolean granted = hasAccess();
        int saved = 0, up = 0;
        for (int i = 0; i < Prefs.MAX_PRINTERS; i++) {
            PrinterLink l = MonitorService.linkFor(i);
            boolean ready = Prefs.printerReady(this, i);
            if (ready) saved++;
            if (l != null && l.isConnected()) up++;
            String line = l != null ? l.statusLine() : ready ? "Saved. Tap Save and connect." : "Empty";
            if (!line.contentEquals(printerStatus[i].getText())) printerStatus[i].setText(line);
        }
        if (Alarm.alarming) {
            status.setText("ALARM\n" + Alarm.text);
            status.setTextColor(0xFFD32F2F);
        } else if (!Prefs.enabled(this)) {
            status.setText("Alarms are off");
            status.setTextColor(0xFF757575);
        } else if (saved == 0 && !granted) {
            status.setText("Not watching yet: add a printer, or do step 1");
            status.setTextColor(0xFFEF6C00);
        } else {
            String s = saved > 0 ? "Listening to " + up + " of " + saved + " printers" : "No printer saved";
            s += granted ? "\nBambu Handy notifications: watched" : "\nBambu Handy notifications: not watched";
            status.setText(s);
            status.setTextColor(saved > 0 && up == 0 ? 0xFFEF6C00 : 0xFF2E7D32);
        }
        stop.setVisibility(Alarm.alarming ? View.VISIBLE : View.GONE);
        access.setText(granted ? "1. Notification access: granted" : "1. Grant notification access");
        boolean exempt = false;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            exempt = pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception ignored) {
        }
        battery.setText(exempt ? "2. Battery: unrestricted" : "2. Allow running in the background");
        String log = Prefs.log(this);
        if (!log.equals(shownLog)) {
            shownLog = log;
            logView.setText(log.isEmpty() ? "Nothing yet. Printer events and Bambu Handy notifications will be listed here, with what the app decided." : log);
        }
    }

    private boolean hasAccess() {
        String list = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return list != null && list.contains(getPackageName());
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Could not open that settings page", Toast.LENGTH_LONG).show();
        }
    }

    private void bind(CompoundButton box, final String key) {
        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.put(MainActivity.this, key, on);
            }
        });
    }

    private void bind(CheckBox box, String key, boolean value) {
        box.setChecked(value);
        bind(box, key);
    }

    private void quick(int id, final int seconds) {
        findViewById(id).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                interval.setText(String.valueOf(seconds));
            }
        });
    }

    private void text(int id, final String key, String value) {
        EditText field = findViewById(id);
        field.setText(value);
        field.addTextChangedListener(new Saver() {
            @Override
            public void afterTextChanged(Editable s) {
                Prefs.put(MainActivity.this, key, s.toString());
            }
        });
    }
}

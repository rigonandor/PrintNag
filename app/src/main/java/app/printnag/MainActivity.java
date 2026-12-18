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
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** The one settings screen. */
public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, volumeLabel, logView;
    private Button stop, access, battery;
    private EditText interval;
    private String shownLog = null;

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
        interval = findViewById(R.id.interval);

        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                WatcherService s = WatcherService.instance;
                if (s != null) {
                    Prefs.addLog(MainActivity.this, "Alarm stopped by you");
                    s.stopAlarm();
                }
                refresh();
            }
        });

        Switch enabled = findViewById(R.id.enabled);
        enabled.setChecked(Prefs.enabled(this));
        bind(enabled, "enabled");
        bind((CheckBox) findViewById(R.id.vibrate), "vibrate", Prefs.vibrate(this));
        RadioGroup sound = findViewById(R.id.sound);
        int chosen = Prefs.sound(this);
        sound.check(chosen == 1 ? R.id.sound_ping : chosen == 2 ? R.id.sound_tone : R.id.sound_siren);
        sound.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int id) {
                Prefs.put(MainActivity.this, "sound", id == R.id.sound_ping ? 1 : id == R.id.sound_tone ? 2 : 0);
            }
        });
        bind((CheckBox) findViewById(R.id.override_dnd), "overrideDnd", Prefs.overrideDnd(this));
        bind((CheckBox) findViewById(R.id.unknown_alerts), "unknownAlerts", Prefs.unknownAlerts(this));
        bind((CheckBox) findViewById(R.id.ignore_ongoing), "ignoreOngoing", Prefs.ignoreOngoing(this));
        bind((CheckBox) findViewById(R.id.stop_on_dismiss), "stopOnDismiss", Prefs.stopOnDismiss(this));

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

        findViewById(R.id.test).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                WatcherService s = WatcherService.instance;
                if (s == null || !hasAccess()) {
                    Toast.makeText(MainActivity.this, "Grant notification access first (step 1)", Toast.LENGTH_LONG).show();
                    return;
                }
                Prefs.addLog(MainActivity.this, "Test alarm started");
                s.startAlarm("Test alarm. Press Stop to end it.", null);
                refresh();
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
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    private void refresh() {
        boolean granted = hasAccess();
        if (WatcherService.alarming) {
            status.setText("ALARM\n" + WatcherService.alarmText);
            status.setTextColor(0xFFD32F2F);
        } else if (!granted) {
            status.setText("Not watching yet: do step 1 below");
            status.setTextColor(0xFFEF6C00);
        } else if (!Prefs.enabled(this)) {
            status.setText("Paused");
            status.setTextColor(0xFF757575);
        } else {
            status.setText("Watching for printer problems");
            status.setTextColor(0xFF2E7D32);
        }
        stop.setVisibility(WatcherService.alarming ? View.VISIBLE : View.GONE);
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
            logView.setText(log.isEmpty() ? "Nothing yet. Printer notifications will be listed here, with what the app decided." : log);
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

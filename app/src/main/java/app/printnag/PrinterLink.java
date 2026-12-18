package app.printnag;

import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * One printer, heard directly over the home network.
 * A Bambu printer publishes its status on its own MQTT server: port 8883, user "bblp",
 * password = the access code, topic device/SERIAL/report. This class only listens.
 */
final class PrinterLink implements MqttCallback {
    interface Listener {
        void onProblem(PrinterLink link, String what);

        void onInfo(PrinterLink link, String what);
    }

    /** The printer's code for "you cancelled the print": no alarm for that. */
    private static final long CANCELLED = 0x0300400CL;

    final int slot;
    final String name, ip, serial, code;
    private final Listener listener;
    private final boolean hmsAlerts;

    volatile String state = "";
    volatile int percent = -1;
    volatile String job = "";
    volatile String lastError = "";
    volatile long lastMessage;

    private volatile MqttAsyncClient client;
    private volatile boolean connecting;
    private volatile boolean closed;
    private volatile boolean wasConnected;
    private long printError;
    private boolean errorKnown, hmsKnown;
    private Set<String> hms = new HashSet<>();

    PrinterLink(int slot, String name, String ip, String serial, String code, boolean hmsAlerts, Listener listener) {
        this.slot = slot;
        this.name = name.isEmpty() ? "Printer " + (slot + 1) : name;
        this.ip = ip;
        this.serial = serial;
        this.code = code;
        this.hmsAlerts = hmsAlerts;
        this.listener = listener;
    }

    boolean isConnected() {
        MqttAsyncClient c = client;
        return c != null && c.isConnected();
    }

    /** Called from the service's worker thread, again and again while not connected. */
    void connect() {
        if (closed || connecting || isConnected()) return;
        dispose();
        connecting = true;
        try {
            final MqttAsyncClient c = new MqttAsyncClient("ssl://" + ip + ":8883",
                    "printnag_" + Long.toHexString(System.nanoTime()), new MemoryPersistence());
            MqttConnectOptions o = new MqttConnectOptions();
            o.setUserName("bblp");
            o.setPassword(code.toCharArray());
            o.setSocketFactory(trustAll());
            o.setHttpsHostnameVerificationEnabled(false);
            o.setAutomaticReconnect(false);
            o.setCleanSession(true);
            o.setKeepAliveInterval(30);
            o.setConnectionTimeout(10);
            o.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
            c.setCallback(this);
            client = c;
            c.connect(o, null, new IMqttActionListener() {
                @Override
                public void onSuccess(IMqttToken token) {
                    connecting = false;
                    lastError = "";
                    lastMessage = System.currentTimeMillis();
                    try {
                        c.subscribe("device/" + serial + "/report", 0);
                    } catch (Exception e) {
                        lastError = describe(e);
                    }
                    requestFullStatus();
                    if (!wasConnected) listener.onInfo(PrinterLink.this, "connected");
                    wasConnected = true;
                }

                @Override
                public void onFailure(IMqttToken token, Throwable e) {
                    connecting = false;
                    lastError = describe(e);
                }
            });
        } catch (Exception e) {
            connecting = false;
            lastError = describe(e);
        }
    }

    /** Asks the printer to send its whole status once. Harmless if the printer refuses. */
    void requestFullStatus() {
        MqttAsyncClient c = client;
        if (c == null || !c.isConnected()) return;
        try {
            byte[] body = "{\"pushing\":{\"sequence_id\":\"0\",\"command\":\"pushall\"}}".getBytes(StandardCharsets.UTF_8);
            c.publish("device/" + serial + "/request", body, 0, false);
        } catch (Exception ignored) {
        }
    }

    /** Drops the connection so that the next connect() starts fresh. */
    void dispose() {
        MqttAsyncClient c = client;
        client = null;
        if (c == null) return;
        try {
            c.setCallback(null);
        } catch (Exception ignored) {
        }
        try {
            c.disconnectForcibly(500, 500);
        } catch (Exception ignored) {
        }
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    void close() {
        closed = true;
        dispose();
    }

    @Override
    public void connectionLost(Throwable cause) {
        lastError = describe(cause);
        if (wasConnected) listener.onInfo(this, "connection lost" + (state.equals("RUNNING") ? " while printing" : ""));
        wasConnected = false;
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        try {
            lastMessage = System.currentTimeMillis();
            JSONObject root = new JSONObject(new String(message.getPayload(), StandardCharsets.UTF_8));
            JSONObject p = root.optJSONObject("print");
            if (p != null) onReport(p);
        } catch (Exception ignored) {
            // A message that cannot be read is skipped. The connection stays.
        }
    }

    /** Reports may hold the whole status or only the fields that changed: both are handled. */
    private void onReport(JSONObject p) {
        List<String> reasons = new ArrayList<>();

        long errNow = printError;
        if (p.has("print_error")) errNow = p.optLong("print_error", 0);
        boolean cancelled = errNow == CANCELLED;

        if (p.has("mc_percent")) percent = p.optInt("mc_percent", percent);
        if (p.has("subtask_name")) job = p.optString("subtask_name", "");

        if (p.has("gcode_state")) {
            String s = p.optString("gcode_state", "").toUpperCase(Locale.ROOT);
            if (!s.isEmpty() && !s.equals(state)) {
                boolean known = !state.isEmpty();
                state = s;
                if (known) {
                    if (s.equals("PAUSE")) {
                        reasons.add("print paused");
                    } else if (s.equals("FAILED")) {
                        if (cancelled) listener.onInfo(this, "print cancelled");
                        else reasons.add("print failed");
                    } else if (s.equals("FINISH")) {
                        listener.onInfo(this, "print finished");
                    } else if (s.equals("RUNNING")) {
                        listener.onInfo(this, "printing" + (job.isEmpty() ? "" : " " + job));
                    }
                }
            }
        }

        if (p.has("print_error")) {
            if (errNow != printError) {
                if (errorKnown && errNow != 0 && !cancelled) {
                    reasons.add("error " + String.format(Locale.ROOT, "%04X_%04X", (errNow >> 16) & 0xFFFF, errNow & 0xFFFF));
                }
                printError = errNow;
            }
            errorKnown = true;
        }

        if (p.has("hms")) {
            JSONArray a = p.optJSONArray("hms");
            Set<String> now = new HashSet<>();
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject h = a.optJSONObject(i);
                    if (h == null) continue;
                    long attr = h.optLong("attr", 0), c = h.optLong("code", 0);
                    String id = String.format(Locale.ROOT, "%04X_%04X_%04X_%04X",
                            (attr >> 16) & 0xFFFF, attr & 0xFFFF, (c >> 16) & 0xFFFF, c & 0xFFFF);
                    now.add(id);
                    long severity = (c >> 16) & 0xFFFF; // 1 fatal, 2 serious, 3 common, 4 info
                    if (hmsKnown && !hms.contains(id)) {
                        if (hmsAlerts && severity != 4) reasons.add("warning HMS_" + id);
                        else listener.onInfo(this, "notice HMS_" + id);
                    }
                }
            }
            hms = now;
            hmsKnown = true;
        }

        if (!reasons.isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (String r : reasons) {
                if (b.length() > 0) b.append(", ");
                b.append(r);
            }
            if (!job.isEmpty()) b.append(" (").append(job).append(")");
            listener.onProblem(this, b.toString());
        }
    }

    String statusLine() {
        if (isConnected()) {
            String s = state.isEmpty() ? "waiting for status" : state.toLowerCase(Locale.ROOT);
            if (state.equals("RUNNING") && percent >= 0) s += " " + percent + "%";
            if (!job.isEmpty() && (state.equals("RUNNING") || state.equals("PAUSE") || state.equals("PREPARE"))) s += " · " + job;
            return "Connected · " + s;
        }
        return "Not connected" + (lastError.isEmpty() ? "" : " · " + lastError);
    }

    private static String describe(Throwable e) {
        if (e == null) return "";
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String m = e.getMessage();
        String rm = root.getMessage();
        String out = (m == null || m.isEmpty() || m.equals("MqttException")) ? (rm == null ? root.getClass().getSimpleName() : rm) : m;
        return out.length() > 90 ? out.substring(0, 90) : out;
    }

    private static SSLSocketFactory factory;

    /**
     * The printer signs its own certificate, so the usual check cannot pass.
     * This is used only for the printer's address on the home network.
     */
    private static synchronized SSLSocketFactory trustAll() throws Exception {
        if (factory == null) {
            TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            factory = ctx.getSocketFactory();
        }
        return factory;
    }
}

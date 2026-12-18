package app.printnag;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bambu printers announce themselves on the local network every few seconds (UDP port 2021).
 * Listening for a short while gives each printer's serial number, IP address and name.
 */
final class Discovery {
    private Discovery() {}

    /** Blocks for about 10 seconds. Each entry: {serial, ip, name, model}. Call from a background thread. */
    static List<String[]> find(Context c) {
        Map<String, String[]> found = new LinkedHashMap<>();
        WifiManager.MulticastLock lock = null;
        DatagramSocket socket = null;
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            lock = wm.createMulticastLock("printnag-discovery");
            lock.acquire();
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(2021));
            socket.setSoTimeout(1000);
            byte[] buf = new byte[2048];
            long end = System.currentTimeMillis() + 10000;
            while (System.currentTimeMillis() < end) {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketTimeoutException timeout) {
                    continue;
                }
                String text = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                String serial = "", ip = "", name = "", model = "";
                for (String line : text.split("\r?\n")) {
                    int colon = line.indexOf(':');
                    if (colon < 0) continue;
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = line.substring(colon + 1).trim();
                    if (k.equals("usn")) serial = v;
                    else if (k.equals("location")) ip = v;
                    else if (k.equals("devname.bambu.com")) name = v;
                    else if (k.equals("devmodel.bambu.com")) model = v;
                }
                if (ip.isEmpty() && packet.getAddress() != null) ip = packet.getAddress().getHostAddress();
                if (!serial.isEmpty() && !ip.isEmpty()) found.put(serial, new String[]{serial, ip, name, model});
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) socket.close();
            try {
                if (lock != null && lock.isHeld()) lock.release();
            } catch (Exception ignored) {
            }
        }
        return new ArrayList<>(found.values());
    }
}

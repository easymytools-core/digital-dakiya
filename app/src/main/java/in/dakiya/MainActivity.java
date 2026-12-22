package in.dakiya;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

public class MainActivity extends Activity {

    // Custom 16-bit BLE Service Data UUID (D4C1)
    private static final ParcelUuid SERVICE_UUID =
            ParcelUuid.fromString("0000D4C1-0000-1000-8000-00805F9B34FB");
    private static final byte PKT_VERSION = 1;
    private static final int MAX_TEXT_BYTES = 17; // 5 byte header + 17 byte text = 22 bytes total

    private EditText etMyId, etToId, etMsg;
    private TextView tvLog;
    private Button btnScan;

    private BluetoothAdapter btAdapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private boolean scanning = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> seenPackets = new HashSet<>();
    private final Random random = new Random();

    private final Runnable stopAdTask = new Runnable() {
        @Override
        public void run() {
            stopBroadcast();
        }
    };

    private final AdvertiseCallback adCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            log("Signal bheja ja raha hai (15 sec burst)...");
        }

        @Override
        public void onStartFailure(int errorCode) {
            log("Broadcast fail (code " + errorCode + ")");
        }
    };

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getScanRecord() == null) return;
            byte[] data = result.getScanRecord().getServiceData(SERVICE_UUID);
            if (data == null || data.length < 6 || data[0] != PKT_VERSION) return;

            int fromId = data[1] & 0xFF;
            int toId = data[2] & 0xFF;
            int msgId = data[3] & 0xFF;
            int ttl = data[4] & 0xFF;

            int key = (fromId << 8) | msgId;
            if (seenPackets.contains(key)) return;
            if (seenPackets.size() > 200) seenPackets.clear();
            seenPackets.add(key);

            String rawText = new String(data, 5, data.length - 5, StandardCharsets.UTF_8);
            String readable = expandPreset(rawText);
            int myId = parseId(etMyId, 1);

            if (toId == myId || toId == 0) {
                log("AAYA [From " + fromId + "]: " + readable);
                beep();
            } else if (ttl > 1) {
                // Dakiya auto-relay: aage pass karo
                byte[] relayPkt = Arrays.copyOf(data, data.length);
                relayPkt[4] = (byte) (ttl - 1);
                log("Relay kiya [From " + fromId + " -> To " + toId + "]");
                broadcastRaw(relayPkt, 12000);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        if (bm != null) btAdapter = bm.getAdapter();

        buildMinimalUi();
        requestBlePermissions();
    }

    private void buildMinimalUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);

        TextView title = new TextView(this);
        title.setText("DAKIYA LITE (0 KB DATA)");
        title.setTextSize(18);
        root.addView(title);

        etMyId = makeNumInput("Mera ID (1-254)", "1");
        etToId = makeNumInput("Bhejne ka ID (0 = Sabko)", "2");
        root.addView(etMyId);
        root.addView(etToId);

        // 3 One-Tap Preset Buttons (Sirf 7 bytes!)
        root.addView(makeBtn("1. Mujhe Call Karo", v -> sendText("#1")));
        root.addView(makeBtn("2. Main Theek Hoon", v -> sendText("#2")));
        root.addView(makeBtn("3. EMERGENCY - Madad", v -> sendText("#3")));

        etMsg = new EditText(this);
        etMsg.setHint("Chhota text likho (max 17 letters)");
        root.addView(etMsg);

        root.addView(makeBtn("Text Bhejo (Offline)", v -> {
            String txt = etMsg.getText().toString().trim();
            if (!txt.isEmpty()) {
                sendText(txt);
                etMsg.setText("");
            }
        }));

        btnScan = makeBtn("Dakiya / Sunna: OFF (Tap karo)", v -> toggleScan());
        root.addView(btnScan);

        tvLog = new TextView(this);
        tvLog.setPadding(0, 20, 0, 0);
        tvLog.setText("Ready. Bluetooth ON rakho.\n");
        root.addView(tvLog);

        scroll.addView(root);
        setContentView(scroll);
    }

    private EditText makeNumInput(String hint, String defVal) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(defVal);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        return et;
    }

    private Button makeBtn(String label, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(l);
        return b;
    }

    private void sendText(String msg) {
        if (!checkBtReady()) return;

        int fromId = parseId(etMyId, 1);
        int toId = parseId(etToId, 2);
        int msgId = 1 + random.nextInt(254);

        byte[] textBytes = trimUtf8(msg, MAX_TEXT_BYTES);
        byte[] pkt = new byte[5 + textBytes.length];
        pkt[0] = PKT_VERSION;
        pkt[1] = (byte) fromId;
        pkt[2] = (byte) toId;
        pkt[3] = (byte) msgId;
        pkt[4] = (byte) 3; // TTL = 3 hops
        System.arraycopy(textBytes, 0, pkt, 5, textBytes.length);

        seenPackets.add((fromId << 8) | msgId);
        log("Bheja [" + pkt.length + " bytes]: " + expandPreset(msg));
        broadcastRaw(pkt, 15000);
    }

    private void broadcastRaw(byte[] payload, long durationMs) {
        try {
            advertiser = btAdapter.getBluetoothLeAdvertiser();
            if (advertiser == null) {
                log("Is phone me BLE advertise support nahi hai.");
                return;
            }
            stopBroadcast();

            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(false)
                    .build();

            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addServiceData(SERVICE_UUID, payload)
                    .build();

            advertiser.startAdvertising(settings, data, adCallback);
            handler.postDelayed(stopAdTask, durationMs);
        } catch (SecurityException | IllegalStateException e) {
            log("Permission ya Bluetooth check karo.");
        }
    }

    private void stopBroadcast() {
        handler.removeCallbacks(stopAdTask);
        try {
            if (advertiser != null) advertiser.stopAdvertising(adCallback);
        } catch (Exception ignored) {}
    }

    private void toggleScan() {
        if (scanning) {
            stopScanning();
        } else {
            if (!checkBtReady()) return;
            try {
                scanner = btAdapter.getBluetoothLeScanner();
                if (scanner == null) return;

                ScanFilter filter = new ScanFilter.Builder()
                        .setServiceData(SERVICE_UUID, new byte[]{PKT_VERSION}, new byte[]{(byte) 0xFF})
                        .build();

                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                        .build();

                scanner.startScan(Collections.singletonList(filter), settings, scanCallback);
                scanning = true;
                btnScan.setText("Dakiya / Sunna: ON (Battery Saver)");
                log("Offline scan chalu (Low Power)...");
            } catch (SecurityException | IllegalStateException e) {
                log("Scan permission allow karo.");
            }
        }
    }

    private void stopScanning() {
        try {
            if (scanner != null) scanner.stopScan(scanCallback);
        } catch (Exception ignored) {}
        scanning = false;
        btnScan.setText("Dakiya / Sunna: OFF (Tap karo)");
        log("Scan band kiya.");
    }

    private boolean checkBtReady() {
        if (btAdapter == null || !btAdapter.isEnabled()) {
            log("Pehle phone ka Bluetooth ON karo.");
            return false;
        }
        return true;
    }

    private void requestBlePermissions() {
        String[] perms = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};

        boolean missing = false;
        for (String p : perms) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                missing = true;
                break;
            }
        }
        if (missing) requestPermissions(perms, 101);
    }

    private int parseId(EditText et, int fallback) {
        try {
            int val = Integer.parseInt(et.getText().toString().trim());
            return (val >= 0 && val <= 254) ? val : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private byte[] trimUtf8(String s, int maxBytes) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length <= maxBytes) return b;
        int len = s.length();
        while (len > 0) {
            byte[] cut = s.substring(0, len).getBytes(StandardCharsets.UTF_8);
            if (cut.length <= maxBytes) return cut;
            len--;
        }
        return new byte[0];
    }

    private String expandPreset(String raw) {
        if ("#1".equals(raw)) return "Mujhe Call Karo!";
        if ("#2".equals(raw)) return "Main Theek Hoon";
        if ("#3".equals(raw)) return "EMERGENCY - Madad Chahiye!";
        return raw;
    }

    private void beep() {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 350);
            handler.postDelayed(tg::release, 500);
        } catch (Exception ignored) {}
    }

    private void log(String line) {
        tvLog.setText(line + "\n" + tvLog.getText());
    }

    @Override
    protected void onDestroy() {
        stopBroadcast();
        if (scanning) stopScanning();
        super.onDestroy();
    }
}

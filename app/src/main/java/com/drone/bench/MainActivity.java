package com.drone.bench;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int REQ_BT_PERM = 101;

    private WebView webView;
    private BluetoothAdapter btAdapter;
    private BluetoothSocket btSocket;
    private OutputStream outStream;
    private volatile boolean running = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        btAdapter = BluetoothAdapter.getDefaultAdapter();
        requestBtPermissionsIfNeeded();

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);

        webView.addJavascriptInterface(new BtBridge(), "AndroidBT");
        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);
    }

    private void requestBtPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 31) {
            boolean needConnect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED;
            boolean needScan = checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED;
            if (needConnect || needScan) {
                requestPermissions(new String[]{
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                }, REQ_BT_PERM);
            }
        }
    }

    private boolean hasBtConnectPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void callJs(final String js) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private synchronized void closeSocket() {
        running = false;
        try { if (outStream != null) outStream.close(); } catch (Exception ignored) {}
        try { if (btSocket != null) btSocket.close(); } catch (Exception ignored) {}
        outStream = null;
        btSocket = null;
    }

    @Override
    protected void onDestroy() {
        closeSocket();
        super.onDestroy();
    }

    public class BtBridge {

        @JavascriptInterface
        public String getPairedDevices() {
            JSONArray arr = new JSONArray();
            try {
                if (btAdapter == null) return arr.toString();
                if (!hasBtConnectPermission()) {
                    requestBtPermissionsIfNeeded();
                    return arr.toString();
                }
                @SuppressLint("MissingPermission")
                Set<BluetoothDevice> paired = btAdapter.getBondedDevices();
                if (paired != null) {
                    for (BluetoothDevice d : paired) {
                        JSONObject obj = new JSONObject();
                        @SuppressLint("MissingPermission")
                        String name = d.getName();
                        obj.put("name", name != null ? name : "Unknown");
                        obj.put("address", d.getAddress());
                        arr.put(obj);
                    }
                }
            } catch (Exception e) {
                callJs("window.onBtStatus && onBtStatus(false, " + JSONObject.quote("خطأ في قراءة الأجهزة: " + e.getMessage()) + ")");
            }
            return arr.toString();
        }

        @JavascriptInterface
        public void connect(final String address) {
            new Thread(() -> {
                closeSocket();
                if (btAdapter == null) {
                    callJs("onBtStatus(false, 'الجهاز لا يدعم البلوتوث')");
                    return;
                }
                if (!btAdapter.isEnabled()) {
                    callJs("onBtStatus(false, 'شغّل البلوتوث من إعدادات الموبايل الأول')");
                    return;
                }
                if (!hasBtConnectPermission()) {
                    requestBtPermissionsIfNeeded();
                    callJs("onBtStatus(false, 'اسمح بصلاحية البلوتوث للتطبيق ثم حاول تاني')");
                    return;
                }
                try {
                    BluetoothDevice device = btAdapter.getRemoteDevice(address);
                    @SuppressLint("MissingPermission")
                    BluetoothSocket sock = device.createRfcommSocketToServiceRecord(SPP_UUID);
                    btSocket = sock;
                    try {
                        @SuppressLint("MissingPermission")
                        boolean canceling = btAdapter.cancelDiscovery();
                    } catch (Exception ignored) {}

                    sock.connect();
                    outStream = sock.getOutputStream();
                    running = true;
                    callJs("onBtStatus(true, 'تم الاتصال بنجاح ✓')");

                    BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while (running && (line = reader.readLine()) != null) {
                        callJs("onBtLine(" + JSONObject.quote(line.trim()) + ")");
                    }
                } catch (Exception e) {
                    callJs("onBtStatus(false, " + JSONObject.quote("فشل الاتصال: " + e.getMessage()) + ")");
                } finally {
                    closeSocket();
                    callJs("onBtStatus(false, 'تم قطع الاتصال')");
                }
            }).start();
        }

        @JavascriptInterface
        public void send(final String cmd) {
            new Thread(() -> {
                try {
                    if (outStream != null && running) {
                        outStream.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
                        outStream.flush();
                    }
                } catch (Exception e) {
                    callJs("onBtStatus(false, " + JSONObject.quote("خطأ إرسال: " + e.getMessage()) + ")");
                }
            }).start();
        }

        @JavascriptInterface
        public void disconnect() {
            closeSocket();
            callJs("onBtStatus(false, 'تم قطع الاتصال')");
        }
    }
}

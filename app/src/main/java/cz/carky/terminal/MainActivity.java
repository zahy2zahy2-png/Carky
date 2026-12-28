package cz.carky.terminal;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;
import com.hoho.android.usbserial.util.SerialInputOutputManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Čárky – pivní terminál pro Android.
 * Uvnitř běží stejná aplikace (assets/carky-demo.html) ve WebView. Čtečky RFID na USB obsluhuje
 * knihovna usb-serial-for-android a do stránky je zpřístupňuje most „AndroidSerial“ –
 * stránka nad ním vytvoří navigator.serial (Web Serial), takže kód aplikace je stejný jako v Chrome.
 * Soubory (záloha, export CSV) ukládá most „AndroidFiles“ do složky Stažené soubory / Carky.
 */
public class MainActivity extends Activity {
    static final String ACTION_USB_PERMISSION = "cz.carky.terminal.USB_PERMISSION";
    static final int REQ_FILE = 2, REQ_PERMS = 3;

    WebView web;
    UsbManager usb;
    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<Integer, Conn> conns = new HashMap<>();
    final Map<String, Pending> pending = new HashMap<>();   // čekání na povolení USB, podle zařízení
    int nextH = 1;
    ValueCallback<Uri[]> fileCb;
    PermissionRequest webPerm;
    long lastBack = 0;

    static class Conn { int h; String key; UsbSerialPort port; SerialInputOutputManager io; }
    static class Pending { String req; boolean open; int baud; Pending(String r, boolean o, int b){ req=r; open=o; baud=b; } }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        web = new WebView(this);
        setContentView(web);
        WebView.setWebContentsDebuggingEnabled(true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(final PermissionRequest r) {      // kamera pro čárové kódy a QR párování
                ui.post(() -> {
                    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        webPerm = r; requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERMS);
                    } else r.grant(r.getResources());
                });
            }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {   // „načíst soubor“
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try { startActivityForResult(p.createIntent(), REQ_FILE); } catch (Exception e) { fileCb = null; return false; }
                return true;
            }
        });
        web.addJavascriptInterface(new SerialBridge(), "AndroidSerial");
        web.addJavascriptInterface(new FilesBridge(), "AndroidFiles");

        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbRx, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbRx, f);

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 23) {
            if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.CAMERA);
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_PERMS);

        if (b != null) web.restoreState(b); else web.loadUrl("file:///android_asset/carky-demo.html");
    }

    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override public void onBackPressed() {                // zpět = jen dvojí stisk do 2 s ukončí aplikaci (aby se terminál nezavřel omylem)
        long t = System.currentTimeMillis();
        if (t - lastBack < 2000) { super.onBackPressed(); return; }
        lastBack = t;
        Toast.makeText(this, "Pro ukončení Čárek stiskněte Zpět ještě jednou", Toast.LENGTH_SHORT).show();
    }

    @Override protected void onNewIntent(Intent i) {      // čtečka připojená, když už aplikace běží
        super.onNewIntent(i);
        if (i != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d != null) attached(d);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && fileCb != null) { fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data)); fileCb = null; }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (webPerm != null) {
            boolean ok = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            if (ok) webPerm.grant(webPerm.getResources()); else webPerm.deny();
            webPerm = null;
        }
    }

    @Override protected void onDestroy() {
        for (Integer h : new ArrayList<>(conns.keySet())) closeConn(h, false);
        try { unregisterReceiver(usbRx); } catch (Exception ignored) {}
        super.onDestroy();
    }

    /* ---------------- USB ---------------- */
    List<UsbSerialDriver> drivers() { return UsbSerialProber.getDefaultProber().findAllDrivers(usb); }
    static String key(UsbDevice d) { return d.getDeviceName(); }
    UsbSerialDriver driverFor(String k) { for (UsbSerialDriver d : drivers()) if (key(d.getDevice()).equals(k)) return d; return null; }
    String info(UsbSerialDriver drv) {
        UsbDevice d = drv.getDevice();
        try {
            JSONObject o = new JSONObject();
            o.put("key", key(d)); o.put("vid", d.getVendorId()); o.put("pid", d.getProductId());
            String n = Build.VERSION.SDK_INT >= 21 ? d.getProductName() : null;
            o.put("name", n != null ? n : drv.getClass().getSimpleName().replace("SerialDriver", ""));
            o.put("perm", usb.hasPermission(d));
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
    void js(final String code) { ui.post(() -> web.evaluateJavascript(code, null)); }
    void resolve(String req, boolean ok, String val) { js("window.__serial&&__serial.resolve(" + JSONObject.quote(req) + "," + ok + "," + JSONObject.quote(val) + ")"); }

    void askPerm(UsbSerialDriver d, Pending p) {
        pending.put(key(d.getDevice()), p);
        int fl = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        usb.requestPermission(d.getDevice(), PendingIntent.getBroadcast(this, 0, i, fl));
    }

    void doOpen(String req, String k, int baud) {
        UsbSerialDriver d = driverFor(k);
        if (d == null) { resolve(req, false, "Čtečka není připojena"); return; }
        UsbDeviceConnection c = usb.openDevice(d.getDevice());
        if (c == null) { resolve(req, false, "Čtečku nelze otevřít (povolení USB?)"); return; }
        final Conn cn = new Conn();
        try {
            cn.port = d.getPorts().get(0);
            cn.port.open(c);
            cn.port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            try { cn.port.setDTR(true); cn.port.setRTS(true); } catch (Exception ignored) {}
        } catch (Exception e) {
            try { cn.port.close(); } catch (Exception ignored) {}
            resolve(req, false, "Chyba otevření: " + e.getMessage()); return;
        }
        cn.h = nextH++; cn.key = k;
        cn.io = new SerialInputOutputManager(cn.port, new SerialInputOutputManager.Listener() {
            @Override public void onNewData(byte[] data) { js("window.__serial&&__serial.data(" + cn.h + ",'" + Base64.encodeToString(data, Base64.NO_WRAP) + "')"); }
            @Override public void onRunError(Exception e) { ui.post(() -> closeConn(cn.h, true)); }
        });
        cn.io.start();
        conns.put(cn.h, cn);
        resolve(req, true, String.valueOf(cn.h));
    }

    void closeConn(int h, boolean notify) {
        Conn c = conns.remove(h);
        if (c == null) return;
        try { c.io.stop(); } catch (Exception ignored) {}
        try { c.port.close(); } catch (Exception ignored) {}
        if (notify) js("window.__serial&&__serial.closed(" + h + ")");
    }

    void attached(UsbDevice dev) {
        for (UsbSerialDriver d : drivers()) if (key(d.getDevice()).equals(key(dev))) { js("window.__serial&&__serial.attached(" + info(d) + ")"); return; }
    }

    final BroadcastReceiver usbRx = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent i) {
            String a = i.getAction();
            UsbDevice dev = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (dev == null) return;
            if (ACTION_USB_PERMISSION.equals(a)) {
                Pending p = pending.remove(key(dev));
                if (p == null) return;
                if (!i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) { resolve(p.req, false, "Přístup k čtečce USB nebyl povolen"); return; }
                if (p.open) doOpen(p.req, key(dev), p.baud);
                else { UsbSerialDriver d = driverFor(key(dev)); resolve(p.req, d != null, d != null ? info(d) : "Čtečka zmizela"); }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
                attached(dev);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                for (Conn c : new ArrayList<>(conns.values())) if (c.key.equals(key(dev))) closeConn(c.h, true);
            }
        }
    };

    /** Most pro stránku: navigator.serial nad USB (viz polyfill na začátku carky-demo.html). */
    class SerialBridge {
        @JavascriptInterface public String list() {
            JSONArray a = new JSONArray();
            for (UsbSerialDriver d : drivers()) { try { a.put(new JSONObject(info(d))); } catch (Exception ignored) {} }
            return a.toString();
        }
        @JavascriptInterface public void request(final String req) {
            ui.post(() -> {
                final List<UsbSerialDriver> ds = drivers();
                if (ds.isEmpty()) { resolve(req, false, "Nenalezena žádná čtečka na USB (zkontrolujte kabel / OTG redukci)"); return; }
                if (ds.size() == 1) { pick(ds.get(0), req); return; }
                String[] names = new String[ds.size()];
                for (int i = 0; i < ds.size(); i++) {
                    UsbDevice d = ds.get(i).getDevice();
                    String n = Build.VERSION.SDK_INT >= 21 ? d.getProductName() : null;
                    names[i] = (n != null ? n : "USB") + String.format("  (%04X:%04X)", d.getVendorId(), d.getProductId());
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("Vyberte čtečku")
                        .setItems(names, (dlg, w) -> pick(ds.get(w), req))
                        .setOnCancelListener(dlg -> resolve(req, false, "Zrušeno"))
                        .show();
            });
        }
        void pick(UsbSerialDriver d, String req) {
            if (usb.hasPermission(d.getDevice())) resolve(req, true, info(d));
            else askPerm(d, new Pending(req, false, 0));
        }
        @JavascriptInterface public void open(final String req, final String k, final int baud) {
            ui.post(() -> {
                UsbSerialDriver d = driverFor(k);
                if (d == null) { resolve(req, false, "Čtečka není připojena"); return; }
                for (Conn c : conns.values()) if (c.key.equals(k)) { resolve(req, false, "Čtečka už je otevřená"); return; }
                if (usb.hasPermission(d.getDevice())) doOpen(req, k, baud > 0 ? baud : 115200);
                else askPerm(d, new Pending(req, true, baud > 0 ? baud : 115200));
            });
        }
        @JavascriptInterface public void write(int h, String b64) {
            Conn c = conns.get(h);
            if (c == null) return;
            try { c.port.write(Base64.decode(b64, Base64.NO_WRAP), 200); } catch (Exception ignored) {}
        }
        @JavascriptInterface public void close(final int h) { ui.post(() -> closeConn(h, false)); }
    }

    /** Most pro ukládání souborů (záloha, synchronizace souborem, CSV) do Stažené soubory / Carky. */
    class FilesBridge {
        @JavascriptInterface public String save(String name, String b64) {
            byte[] data = Base64.decode(b64, Base64.NO_WRAP);
            String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentResolver cr = getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Carky");
                    Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (u == null) return "";
                    try (OutputStream os = cr.openOutputStream(u)) { os.write(data); }
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Carky");
                    if (!dir.exists() && !dir.mkdirs()) return "";
                    try (FileOutputStream os = new FileOutputStream(new File(dir, safe))) { os.write(data); }
                }
                return "Stažené soubory/Carky/" + safe;
            } catch (Exception e) { return ""; }
        }
        @JavascriptInterface public String version() { return "1"; }
    }
}

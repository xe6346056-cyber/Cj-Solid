package com.cjjibon.livematrix;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.app.ActivityManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import com.journeyapps.barcodescanner.CaptureActivity;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FilterInputStream;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.io.ByteArrayOutputStream;
import android.util.Base64;

public class MainActivity extends Activity {
    private static final int FILE_REQUEST = 1001;
    private static final int PHOTO_PICK_REQUEST = 1002;
    private static final int VIDEO_PICK_REQUEST = 1003;
    private static final int QR_SCAN_REQUEST = 1004;
    private static final int QR_SAVE_REQUEST = 1005;
    private static final int WIFI_PERMISSION_REQUEST = 1006;
    private static final String APP_HOST = "cj-privacy.local";
    private static final String PREFS_NAME = "private_media";
    private static final String ITEMS_KEY = "items";
    private static final String CLIP_PREFS_NAME = "clipboard_manager";
    private static final String CLIP_ITEMS_KEY = "entries";
    private static final String APP_LOCK_PREFS_NAME = "app_lock";
    private static final String PROTECTED_APPS_KEY = "protected_apps";

    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private SecurityBridge securityBridge;
    private final ExecutorService mediaExecutor = Executors.newSingleThreadExecutor();
    private File mediaDirectory;
    private SharedPreferences mediaPreferences;
    private SharedPreferences clipPreferences;
    private volatile byte[] lastQrPng;
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF020803);
        getWindow().setNavigationBarColor(0xFF020803);

        mediaDirectory = new File(getNoBackupFilesDir(), "private-media");
        if (!mediaDirectory.exists() && !mediaDirectory.mkdirs()) {
            throw new IllegalStateException("Unable to create private media storage");
        }
        mediaPreferences = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        clipPreferences = getSharedPreferences(CLIP_PREFS_NAME, MODE_PRIVATE);

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF020803);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        securityBridge = new SecurityBridge(this);
        webView.addJavascriptInterface(new PrivacyBridge(), "PrivacyStore");
        webView.addJavascriptInterface(new AppBridge(), "AppFeatures");
        webView.addJavascriptInterface(securityBridge, "SecurityBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                return !APP_HOST.equals(url.getHost());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (!APP_HOST.equals(url.getHost())) return null;
                String[] parts = url.getPathSegments().toArray(new String[0]);
                if (parts.length != 2 || !("media".equals(parts[0]) || "thumb".equals(parts[0]))) {
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                            Collections.<String, String>emptyMap(), null);
                }
                if (!securityBridge.isAuthorized()) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Privacy is locked",
                            Collections.<String, String>emptyMap(), null);
                }
                File file = findMediaFile(parts[1], "thumb".equals(parts[0]));
                if (file == null || !file.isFile()) {
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                            Collections.<String, String>emptyMap(), null);
                }
                try {
                    String mimeType = "thumb".equals(parts[0]) ? "image/jpeg" : mimeTypeFor(file);
                    return mediaResponse(file, mimeType, request);
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "UTF-8", 500, "Unable to open media",
                            Collections.<String, String>emptyMap(), null);
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, FILE_REQUEST);
                    return true;
                } catch (Exception e) {
                    callback.onReceiveValue(null);
                    fileCallback = null;
                    return true;
                }
            }
        });
        setContentView(webView);
        try (InputStream input = getAssets().open("index.html")) {
            byte[] html = readAll(input);
            webView.loadDataWithBaseURL("https://" + APP_HOST + "/", new String(html, "UTF-8"),
                    "text/html", "UTF-8", null);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to load the app interface", e);
        }
    }

    private final class AppBridge {
        @JavascriptInterface
        public String getWifiInfo() {
            if (ContextCompat.checkSelfPermission(MainActivity.this,
                    android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                JSONObject result = new JSONObject();
                try {
                    result.put("status", "permission_required");
                    result.put("message", "Location permission is required to read the current Wi-Fi network.");
                } catch (JSONException ignored) { }
                return result.toString();
            }
            try {
                JSONObject result = new JSONObject();
                ConnectivityManager connectivity =
                        (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                WifiManager wifi = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                boolean wifiEnabled = wifi != null && wifi.isWifiEnabled();
                boolean connected = false;
                if (connectivity != null) {
                    Network network = connectivity.getActiveNetwork();
                    NetworkCapabilities capabilities = network == null ? null
                            : connectivity.getNetworkCapabilities(network);
                    connected = capabilities != null
                            && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                }
                result.put("wifiEnabled", wifiEnabled);
                result.put("connected", connected);
                if (connected && wifi != null) {
                    android.net.wifi.WifiInfo info = wifi.getConnectionInfo();
                    String ssid = info.getSSID();
                    if (ssid != null) ssid = ssid.replaceAll("^\"|\"$", "");
                    if ("<unknown ssid>".equalsIgnoreCase(ssid)) ssid = "Unavailable";
                    result.put("ssid", ssid);
                    result.put("bssid", info.getBSSID());
                    result.put("rssi", info.getRssi());
                    result.put("linkSpeedMbps", info.getLinkSpeed());
                    int frequency = info.getFrequency();
                    result.put("frequencyMHz", frequency);
                    result.put("band", frequency >= 5925 ? "6 GHz" :
                            frequency >= 4900 ? "5 GHz" : frequency > 0 ? "2.4 GHz" : "Unavailable");
                    result.put("networkId", info.getNetworkId());
                } else {
                    result.put("ssid", "Not connected");
                    result.put("bssid", "Unavailable");
                    result.put("rssi", 0);
                    result.put("linkSpeedMbps", 0);
                    result.put("frequencyMHz", 0);
                    result.put("band", "Unavailable");
                }
                result.put("status", "ok");
                return result.toString();
            } catch (Exception e) {
                JSONObject result = new JSONObject();
                try {
                    result.put("status", "error");
                    result.put("message", "Unable to read Wi-Fi information.");
                } catch (JSONException ignored) { }
                return result.toString();
            }
        }

        @JavascriptInterface
        public void requestWifiPermission() {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        android.Manifest.permission.ACCESS_FINE_LOCATION)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    webView.evaluateJavascript("window.onWifiPermissionResult(true)", null);
                    return;
                }
                ActivityCompat.requestPermissions(MainActivity.this,
                        new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION},
                        WIFI_PERMISSION_REQUEST);
            });
        }

        @JavascriptInterface
        public String getDeviceMonitor() {
            JSONObject result = new JSONObject();
            try {
                ActivityManager activity = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
                if (activity != null) activity.getMemoryInfo(memory);

                StatFs internal = new StatFs(Environment.getDataDirectory().getAbsolutePath());
                long blockSize = internal.getBlockSizeLong();
                long total = internal.getBlockCountLong() * blockSize;
                long available = internal.getAvailableBlocksLong() * blockSize;

                Intent batteryIntent = registerReceiver(null,
                        new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                int level = -1;
                boolean charging = false;
                if (batteryIntent != null) {
                    level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                            * 100 / Math.max(1,
                            batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                    int status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    int chargePlug = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
                    charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL
                            || chargePlug == BatteryManager.BATTERY_PLUGGED_AC
                            || chargePlug == BatteryManager.BATTERY_PLUGGED_USB
                            || chargePlug == BatteryManager.BATTERY_PLUGGED_WIRELESS;
                }

                String loadAverage = "Unavailable";
                try (java.util.Scanner scanner =
                             new java.util.Scanner(new java.io.File("/proc/loadavg"))) {
                    if (scanner.hasNextLine()) {
                        String[] parts = scanner.nextLine().trim().split("\\s+");
                        if (parts.length >= 3) {
                            loadAverage = parts[0] + ", " + parts[1] + ", " + parts[2];
                        }
                    }
                } catch (IOException ignored) { }

                result.put("ramTotalBytes", memory.totalMem);
                result.put("ramAvailableBytes", memory.availMem);
                result.put("ramUsedBytes", memory.totalMem - memory.availMem);
                result.put("ramLowMemory", memory.lowMemory);
                result.put("storageTotalBytes", total);
                result.put("storageAvailableBytes", available);
                result.put("storageUsedBytes", total - available);
                result.put("batteryPercent", level);
                result.put("charging", charging);
                result.put("cpuCores", Runtime.getRuntime().availableProcessors());
                result.put("cpuArchitecture", Build.SUPPORTED_ABIS.length > 0
                        ? Build.SUPPORTED_ABIS[0] : Build.CPU_ABI);
                result.put("cpuLoadAverage", loadAverage);
                result.put("status", "ok");
            } catch (Exception e) {
                try {
                    result.put("status", "error");
                    result.put("message", "Unable to read live device information.");
                } catch (JSONException ignored) { }
            }
            return result.toString();
        }

        @JavascriptInterface
        public String getInstalledApps() {
            JSONArray result = new JSONArray();
            PackageManager manager = getPackageManager();
            Intent launcher = new Intent(Intent.ACTION_MAIN);
            launcher.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> resolved =
                    manager.queryIntentActivities(launcher, PackageManager.MATCH_ALL);
            SharedPreferences protectedPrefs =
                    getSharedPreferences(APP_LOCK_PREFS_NAME, MODE_PRIVATE);
            java.util.Set<String> protectedApps = protectedPrefs
                    .getStringSet(PROTECTED_APPS_KEY, Collections.<String>emptySet());
            Collections.sort(resolved, (left, right) -> {
                String leftLabel = String.valueOf(left.loadLabel(manager));
                String rightLabel = String.valueOf(right.loadLabel(manager));
                return leftLabel.compareToIgnoreCase(rightLabel);
            });
            for (android.content.pm.ResolveInfo resolveInfo : resolved) {
                if (resolveInfo.activityInfo == null) continue;
                String packageName = resolveInfo.activityInfo.packageName;
                if (packageName.equals(getPackageName())) continue;
                try {
                    JSONObject app = new JSONObject();
                    app.put("packageName", packageName);
                    app.put("label", resolveInfo.loadLabel(manager).toString());
                    app.put("protected", protectedApps.contains(packageName));
                    result.put(app);
                } catch (JSONException ignored) { }
            }
            return result.toString();
        }

        @JavascriptInterface
        public void setProtectedApp(String packageName, boolean protectedApp) {
            if (packageName == null || packageName.length() > 256) return;
            SharedPreferences preferences =
                    getSharedPreferences(APP_LOCK_PREFS_NAME, MODE_PRIVATE);
            java.util.Set<String> current = new java.util.HashSet<>(
                    preferences.getStringSet(PROTECTED_APPS_KEY,
                            Collections.<String>emptySet()));
            if (protectedApp) current.add(packageName);
            else current.remove(packageName);
            preferences.edit().putStringSet(PROTECTED_APPS_KEY, current).commit();
        }

        @JavascriptInterface
        public String authenticateAndLaunchApp(String packageName, String pin) {
            if (packageName == null || packageName.length() > 256
                    || !isValidProtectedApp(packageName)) {
                return "invalid";
            }
            SharedPreferences preferences =
                    getSharedPreferences(APP_LOCK_PREFS_NAME, MODE_PRIVATE);
            java.util.Set<String> protectedApps = preferences
                    .getStringSet(PROTECTED_APPS_KEY, Collections.<String>emptySet());
            if (!protectedApps.contains(packageName)) return "not_protected";
            String auth = securityBridge.verifyPin(pin);
            if (!"ok".equals(auth)) return auth;
            runOnUiThread(() -> {
                Intent intent = getPackageManager().getLaunchIntentForPackage(packageName);
                if (intent == null) {
                    notifyFeatureError("This app is installed but has no launchable interface.");
                    return;
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            });
            return "ok";
        }

        @JavascriptInterface
        public String launchApp(String packageName) {
            if (packageName == null || packageName.length() > 256
                    || !isValidProtectedApp(packageName)) {
                return "invalid";
            }
            runOnUiThread(() -> {
                Intent intent = getPackageManager().getLaunchIntentForPackage(packageName);
                if (intent == null) {
                    notifyFeatureError("This app is installed but has no launchable interface.");
                    return;
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            });
            return "ok";
        }

        @JavascriptInterface
        public String generateQr(String text) {
            if (text == null || text.trim().isEmpty() || text.length() > 2000) {
                throw new IllegalArgumentException("Enter text up to 2,000 characters.");
            }
            try {
                Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
                hints.put(EncodeHintType.MARGIN, 2);
                BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 512, 512, hints);
                Bitmap bitmap = Bitmap.createBitmap(matrix.getWidth(), matrix.getHeight(), Bitmap.Config.ARGB_8888);
                for (int y = 0; y < matrix.getHeight(); y++) {
                    for (int x = 0; x < matrix.getWidth(); x++) {
                        bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
                    }
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
                bitmap.recycle();
                lastQrPng = output.toByteArray();
                return Base64.encodeToString(lastQrPng, Base64.NO_WRAP);
            } catch (WriterException e) {
                throw new IllegalArgumentException("Could not encode this text as a QR code.", e);
            }
        }

        @JavascriptInterface
        public void scanQr() {
            runOnUiThread(() -> {
                IntentIntegrator scanner = new IntentIntegrator(MainActivity.this);
                scanner.setRequestCode(QR_SCAN_REQUEST);
                scanner.setPrompt("Point the camera at a QR code");
                scanner.setBeepEnabled(false);
                scanner.setOrientationLocked(true);
                scanner.setCaptureActivity(CaptureActivity.class);
                scanner.initiateScan(Collections.singletonList("QR_CODE"));
            });
        }

        @JavascriptInterface
        public void saveQr() {
            runOnUiThread(() -> {
                if (lastQrPng == null) {
                    notifyFeatureError("Generate a QR code before saving it.");
                    return;
                }
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/png");
                intent.putExtra(Intent.EXTRA_TITLE, "cj-jibon-qr.png");
                try {
                    startActivityForResult(intent, QR_SAVE_REQUEST);
                } catch (Exception e) {
                    notifyFeatureError("Unable to open the system save dialog.");
                }
            });
        }

        @JavascriptInterface
        public void shareQr() {
            runOnUiThread(() -> {
                if (lastQrPng == null) {
                    notifyFeatureError("Generate a QR code before sharing it.");
                    return;
                }
                try {
                    File directory = new File(getCacheDir(), "qr");
                    if (!directory.exists() && !directory.mkdirs()) throw new IOException("Unable to create QR cache");
                    File image = new File(directory, "cj-jibon-qr.png");
                    try (OutputStream output = new FileOutputStream(image)) {
                        output.write(lastQrPng);
                    }
                    Uri uri = FileProvider.getUriForFile(MainActivity.this,
                            getPackageName() + ".fileprovider", image);
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("image/png");
                    share.putExtra(Intent.EXTRA_STREAM, uri);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "Share QR code"));
                } catch (Exception e) {
                    notifyFeatureError("Unable to share this QR code.");
                }
            });
        }

        @JavascriptInterface
        public String generatePassword(int length) {
            if (length < 4 || length > 128) throw new IllegalArgumentException("Choose a length from 4 to 128.");
            String upper = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
            String lower = "abcdefghijklmnopqrstuvwxyz";
            String digits = "0123456789";
            String symbols = "!@#$%^&*()-_=+[]{};:,.?";
            String all = upper + lower + digits + symbols;
            char[] password = new char[length];
            password[0] = upper.charAt(secureRandom.nextInt(upper.length()));
            password[1] = lower.charAt(secureRandom.nextInt(lower.length()));
            password[2] = digits.charAt(secureRandom.nextInt(digits.length()));
            password[3] = symbols.charAt(secureRandom.nextInt(symbols.length()));
            for (int i = 4; i < length; i++) password[i] = all.charAt(secureRandom.nextInt(all.length()));
            for (int i = password.length - 1; i > 0; i--) {
                int j = secureRandom.nextInt(i + 1);
                char value = password[i];
                password[i] = password[j];
                password[j] = value;
            }
            return new String(password);
        }

        @JavascriptInterface
        public String getClipboardEntries() {
            return readClipboardEntries().toString();
        }

        @JavascriptInterface
        public void saveClipboardText(String text) {
            if (!validClipboardText(text)) {
                notifyFeatureError("Enter text up to 50,000 characters.");
                return;
            }
            JSONArray entries = readClipboardEntries();
            JSONObject item = new JSONObject();
            try {
                item.put("id", UUID.randomUUID().toString());
                item.put("text", text);
                item.put("updated", System.currentTimeMillis());
                entries.put(0, item);
                while (entries.length() > 200) entries.remove(entries.length() - 1);
                saveClipboardEntries(entries);
            } catch (JSONException e) {
                notifyFeatureError("Could not save this clipboard item.");
                return;
            }
            notifyClipboardChanged();
        }

        @JavascriptInterface
        public void editClipboardText(String id, String text) {
            if (id == null || id.length() > 64 || !validClipboardText(text)) {
                notifyFeatureError("Enter text up to 50,000 characters.");
                return;
            }
            JSONArray entries = readClipboardEntries();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item != null && id.equals(item.optString("id"))) {
                    item.remove("text");
                    item.remove("updated");
                    try {
                        item.put("text", text);
                        item.put("updated", System.currentTimeMillis());
                    } catch (JSONException e) {
                        notifyFeatureError("Could not update this clipboard item.");
                        return;
                    }
                    saveClipboardEntries(entries);
                    notifyClipboardChanged();
                    return;
                }
            }
            notifyFeatureError("Clipboard item was not found.");
        }

        @JavascriptInterface
        public void deleteClipboardText(String id) {
            if (id == null || id.length() > 64) return;
            JSONArray entries = readClipboardEntries();
            for (int i = entries.length() - 1; i >= 0; i--) {
                JSONObject item = entries.optJSONObject(i);
                if (item != null && id.equals(item.optString("id"))) entries.remove(i);
            }
            saveClipboardEntries(entries);
            notifyClipboardChanged();
        }

        @JavascriptInterface
        public void copyClipboardText(String text) {
            if (!validClipboardText(text)) {
                notifyFeatureError("Nothing to copy.");
                return;
            }
            runOnUiThread(() -> {
                try {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CJ JIBON", text));
                    Toast.makeText(MainActivity.this, "Copied to clipboard", Toast.LENGTH_SHORT).show();
                } catch (RuntimeException e) {
                    notifyFeatureError("Android could not update the clipboard.");
                }
            });
        }

        @JavascriptInterface
        public void pasteClipboardText() {
            runOnUiThread(() -> {
                try {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (!clipboard.hasPrimaryClip() || clipboard.getPrimaryClipDescription() == null ||
                            !clipboard.getPrimaryClipDescription().hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) {
                        notifyFeatureError("No text is available on the system clipboard.");
                        return;
                    }
                    ClipData clip = clipboard.getPrimaryClip();
                    if (clip == null || clip.getItemCount() == 0) {
                        notifyFeatureError("No text is available on the system clipboard.");
                        return;
                    }
                    CharSequence value = clip.getItemAt(0).coerceToText(MainActivity.this);
                    if (value == null || value.length() > 50000) {
                        notifyFeatureError("Clipboard text is empty or too large.");
                        return;
                    }
                    String escaped = JSONObject.quote(value.toString());
                    webView.evaluateJavascript("window.onClipboardPaste(" + escaped + ")", null);
                } catch (RuntimeException e) {
                    notifyFeatureError("Android blocked access to the clipboard. Tap Paste while the app is open.");
                }
            });
        }

        @JavascriptInterface
        public void runSpeedTest() {
            networkExecutor.execute(() -> {
                try {
                    JSONObject result = runNetworkSpeedTest();
                    runOnUiThread(() -> {
                        if (webView != null) webView.evaluateJavascript(
                                "window.onSpeedTestResult(" + result.toString() + ")", null);
                    });
                } catch (Exception e) {
                    notifyFeatureError("Speed test failed: " + safeErrorMessage(e));
                    runOnUiThread(() -> {
                        if (webView != null) webView.evaluateJavascript("window.onSpeedTestFinished()", null);
                    });
                }
            });
        }
    }

    private final class PrivacyBridge {
        @JavascriptInterface
        public void pickMedia(String kind) {
            if (!securityBridge.isAuthorized()) {
                notifyMediaError("Unlock Privacy before accessing private media.");
                return;
            }
            if (!"photo".equals(kind) && !"video".equals(kind)) {
                notifyMediaError("Choose either photos or videos.");
                return;
            }
            runOnUiThread(() -> launchMediaPicker(kind));
        }

        @JavascriptInterface
        public String getMediaItems() {
            if (!securityBridge.isAuthorized()) {
                throw new IllegalStateException("Privacy is locked.");
            }
            return mediaItemsJson().toString();
        }

        @JavascriptInterface
        public void setDeleted(String id, boolean deleted) {
            if (!securityBridge.isAuthorized()) {
                notifyMediaError("Unlock Privacy before changing private media.");
                return;
            }
            if (id == null || id.length() > 64) return;
            mediaExecutor.execute(() -> {
                JSONArray items = readItems();
                boolean changed = false;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item != null && id.equals(item.optString("id"))) {
                        item.remove("deleted");
                        try {
                            item.put("deleted", deleted);
                        } catch (JSONException e) {
                            notifyMediaError("Unable to update this item.");
                            return;
                        }
                        changed = true;
                        break;
                    }
                }
                if (changed && saveItems(items)) notifyMediaChanged();
            });
        }
    }

    private JSONArray readClipboardEntries() {
        try {
            return new JSONArray(clipPreferences.getString(CLIP_ITEMS_KEY, "[]"));
        } catch (JSONException e) {
            throw new IllegalStateException("Clipboard list is unreadable", e);
        }
    }

    private boolean saveClipboardEntries(JSONArray entries) {
        if (!clipPreferences.edit().putString(CLIP_ITEMS_KEY, entries.toString()).commit()) {
            notifyFeatureError("Unable to save clipboard changes.");
            return false;
        }
        return true;
    }

    private boolean validClipboardText(String text) {
        return text != null && !text.trim().isEmpty() && text.length() <= 50000;
    }

    private JSONObject runNetworkSpeedTest() throws Exception {
        long latencyTotal = 0;
        for (int i = 0; i < 3; i++) latencyTotal += measureLatency();
        long downloadBytes = 10_000_000L;
        long downloadStart = System.nanoTime();
        HttpURLConnection download = openSpeedConnection(
                "https://speed.cloudflare.com/__down?bytes=" + downloadBytes, "GET");
        long received = 0;
        try (InputStream input = download.getInputStream()) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) received += count;
        } finally {
            download.disconnect();
        }
        double downloadSeconds = (System.nanoTime() - downloadStart) / 1_000_000_000.0;
        if (received == 0) throw new IOException("The download test returned no data");

        byte[] uploadBytes = new byte[2_000_000];
        long uploadStart = System.nanoTime();
        HttpURLConnection upload = openSpeedConnection("https://speed.cloudflare.com/__up", "POST");
        upload.setDoOutput(true);
        upload.setFixedLengthStreamingMode(uploadBytes.length);
        try (OutputStream output = upload.getOutputStream()) {
            output.write(uploadBytes);
        }
        int responseCode = upload.getResponseCode();
        try (InputStream response = responseCode >= 400 ? upload.getErrorStream() : upload.getInputStream()) {
            if (response != null) {
                byte[] buffer = new byte[4096];
                while (response.read(buffer) != -1) { }
            }
        } finally {
            upload.disconnect();
        }
        double uploadSeconds = (System.nanoTime() - uploadStart) / 1_000_000_000.0;
        if (responseCode < 200 || responseCode >= 300) {
            throw new IOException("Upload test returned HTTP " + responseCode);
        }

        JSONObject result = new JSONObject();
        result.put("latencyMs", latencyTotal / 3.0);
        result.put("downloadMbps", received * 8.0 / downloadSeconds / 1_000_000.0);
        result.put("uploadMbps", uploadBytes.length * 8.0 / uploadSeconds / 1_000_000.0);
        return result;
    }

    private long measureLatency() throws IOException {
        long start = System.nanoTime();
        HttpURLConnection connection = openSpeedConnection(
                "https://speed.cloudflare.com/__down?bytes=1000", "GET");
        try (InputStream input = connection.getInputStream()) {
            byte[] buffer = new byte[2048];
            while (input.read(buffer) != -1) { }
        } finally {
            connection.disconnect();
        }
        return (System.nanoTime() - start) / 1_000_000L;
    }

    private HttpURLConnection openSpeedConnection(String address, String method) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", "CJ-JIBON-Android/1.0.2");
        if ("POST".equals(method)) connection.setRequestProperty("Content-Type", "application/octet-stream");
        return connection;
    }

    private String safeErrorMessage(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) return "check your connection and try again";
        return message.length() > 120 ? message.substring(0, 120) : message;
    }

    private void launchMediaPicker(String kind) {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("photo".equals(kind) ? "image/*" : "video/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, "photo".equals(kind) ? PHOTO_PICK_REQUEST : VIDEO_PICK_REQUEST);
        } catch (Exception e) {
            notifyMediaError("No compatible media picker is available.");
        }
    }

    private boolean isValidProtectedApp(String packageName) {
        try {
            PackageManager manager = getPackageManager();
            for (android.content.pm.ResolveInfo resolveInfo :
                    manager.queryIntentActivities(
                            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                            PackageManager.MATCH_ALL)) {
                if (resolveInfo.activityInfo != null
                        && packageName.equals(resolveInfo.activityInfo.packageName)) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == WIFI_PERMISSION_REQUEST) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            webView.evaluateJavascript(
                    "window.onWifiPermissionResult(" + granted + ")", null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == QR_SCAN_REQUEST) {
            IntentResult scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
            if (scan != null && scan.getContents() != null) {
                String escaped = JSONObject.quote(scan.getContents());
                webView.evaluateJavascript("window.onQrScanResult(" + escaped + ")", null);
            }
            return;
        }
        if (requestCode == QR_SAVE_REQUEST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && lastQrPng != null) {
                try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
                    if (output == null) throw new IOException("Unable to open selected save location");
                    output.write(lastQrPng);
                    Toast.makeText(this, "QR code saved", Toast.LENGTH_SHORT).show();
                } catch (IOException e) {
                    notifyFeatureError("Could not save the QR code.");
                }
            }
            return;
        }
        if (requestCode == FILE_REQUEST && fileCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            fileCallback.onReceiveValue(result);
            fileCallback = null;
            return;
        }
        if (requestCode != PHOTO_PICK_REQUEST && requestCode != VIDEO_PICK_REQUEST) return;
        if (resultCode != RESULT_OK || data == null) return;
        String kind = requestCode == PHOTO_PICK_REQUEST ? "photo" : "video";
        List<Uri> selected = new ArrayList<>();
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            for (int i = 0; i < clipData.getItemCount(); i++) {
                Uri uri = clipData.getItemAt(i).getUri();
                if (uri != null) selected.add(uri);
            }
        } else if (data.getData() != null) {
            selected.add(data.getData());
        }
        if (selected.isEmpty()) return;
        mediaExecutor.execute(() -> importSelectedMedia(selected, kind));
    }

    private void importSelectedMedia(List<Uri> uris, String kind) {
        JSONArray items = readItems();
        int imported = 0;
        boolean importFailed = false;
        for (Uri uri : uris) {
            String id = UUID.randomUUID().toString();
            File destination = null;
            try {
                String displayName = displayName(uri);
                String extension = extensionFor(displayName, getContentResolver().getType(uri));
                destination = new File(mediaDirectory, id + extension);
                try (InputStream input = getContentResolver().openInputStream(uri);
                     OutputStream output = new FileOutputStream(destination)) {
                    if (input == null) throw new IOException("The selected media could not be opened.");
                    byte[] buffer = new byte[32 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                }
                JSONObject item = new JSONObject();
                item.put("id", id);
                item.put("name", displayName);
                item.put("kind", kind);
                item.put("file", destination.getName());
                item.put("deleted", false);
                if ("video".equals(kind)) {
                    File thumbnail = new File(mediaDirectory, id + ".jpg");
                    if (createVideoThumbnail(destination, thumbnail)) item.put("thumbnail", thumbnail.getName());
                }
                items.put(item);
                imported++;
            } catch (Exception e) {
                if (destination != null && destination.exists()) destination.delete();
                importFailed = true;
            }
        }
        if (imported > 0) {
            if (saveItems(items)) notifyMediaChanged();
        }
        if (importFailed) {
            String message = imported == 0 ? "Could not import selected media." :
                    "Some selected media could not be imported.";
            notifyMediaError(message);
        }
    }

    private boolean createVideoThumbnail(File video, File thumbnail) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap frame = null;
        try (FileOutputStream output = new FileOutputStream(thumbnail)) {
            retriever.setDataSource(video.getAbsolutePath());
            frame = retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            return frame != null && frame.compress(Bitmap.CompressFormat.JPEG, 82, output);
        } catch (Exception e) {
            thumbnail.delete();
            return false;
        } finally {
            if (frame != null) frame.recycle();
            try {
                retriever.release();
            } catch (IOException ignored) {
                // The selected video remains usable even if thumbnail extraction is unsupported.
            }
        }
    }

    private String displayName(Uri uri) {
        String result = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) result = cursor.getString(column);
            }
        } catch (RuntimeException ignored) {
            // Some document providers do not expose display-name metadata.
        }
        if (result == null || result.trim().isEmpty()) result = "Media";
        return result;
    }

    private String extensionFor(String name, String mimeType) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String suffix = name.substring(dot).replaceAll("[^A-Za-z0-9.]", "");
            if (suffix.length() <= 12) return suffix;
        }
        String extension = MimeTypeMapCompat.extensionFromMimeType(mimeType);
        return extension.isEmpty() ? "" : "." + extension;
    }

    private JSONArray mediaItemsJson() {
        JSONArray result = new JSONArray();
        JSONArray stored = readItems();
        for (int i = 0; i < stored.length(); i++) {
            JSONObject item = stored.optJSONObject(i);
            if (item == null) continue;
            try {
                JSONObject viewItem = new JSONObject(item.toString());
                String id = item.getString("id");
                viewItem.put("url", "https://" + APP_HOST + "/media/" + id);
                if (item.has("thumbnail")) {
                    viewItem.put("thumbnailUrl", "https://" + APP_HOST + "/thumb/" + id);
                }
                result.put(viewItem);
            } catch (JSONException e) {
                // Ignore malformed stored entries and keep other private media visible.
            }
        }
        return result;
    }

    private JSONArray readItems() {
        try {
            return new JSONArray(mediaPreferences.getString(ITEMS_KEY, "[]"));
        } catch (JSONException e) {
            throw new IllegalStateException("Private media index is unreadable", e);
        }
    }

    private boolean saveItems(JSONArray items) {
        if (!mediaPreferences.edit().putString(ITEMS_KEY, items.toString()).commit()) {
            notifyMediaError("Unable to save the private media list.");
            return false;
        }
        return true;
    }

    private File findMediaFile(String id, boolean thumbnail) {
        JSONArray items = readItems();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !id.equals(item.optString("id"))) continue;
            String storedName = item.optString(thumbnail ? "thumbnail" : "file", "");
            if (storedName.isEmpty()) return null;
            File file = new File(mediaDirectory, storedName);
            try {
                if (file.getCanonicalFile().getParentFile().equals(mediaDirectory.getCanonicalFile())) return file;
            } catch (IOException ignored) {
                return null;
            }
        }
        return null;
    }

    private String mimeTypeFor(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot < 0) return "application/octet-stream";
        String extension = name.substring(dot + 1).toLowerCase();
        if ("jpg".equals(extension) || "jpeg".equals(extension)) return "image/jpeg";
        if ("png".equals(extension)) return "image/png";
        if ("gif".equals(extension)) return "image/gif";
        if ("webp".equals(extension)) return "image/webp";
        if ("mp4".equals(extension) || "m4v".equals(extension)) return "video/mp4";
        if ("3gp".equals(extension)) return "video/3gpp";
        if ("webm".equals(extension)) return "video/webm";
        if ("mkv".equals(extension)) return "video/x-matroska";
        if ("mov".equals(extension)) return "video/quicktime";
        return "application/octet-stream";
    }

    private WebResourceResponse mediaResponse(File file, String mimeType, WebResourceRequest request)
            throws IOException {
        long length = file.length();
        long start = 0;
        long end = length - 1;
        boolean partial = false;
        String range = request.getRequestHeaders().get("Range");
        if (range != null) {
            if (!range.matches("bytes=\\d*-\\d*")) {
                return rangeNotSatisfiable(length);
            }
            String[] bounds = range.substring("bytes=".length()).split("-", -1);
            try {
                if (bounds[0].isEmpty()) {
                    long suffixLength = Long.parseLong(bounds[1]);
                    if (suffixLength <= 0) return rangeNotSatisfiable(length);
                    start = Math.max(0, length - suffixLength);
                } else {
                    start = Long.parseLong(bounds[0]);
                    if (!bounds[1].isEmpty()) end = Math.min(end, Long.parseLong(bounds[1]));
                }
            } catch (NumberFormatException e) {
                return rangeNotSatisfiable(length);
            }
            if (start >= length || end < start) return rangeNotSatisfiable(length);
            partial = true;
        }

        long responseLength = end - start + 1;
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept-Ranges", "bytes");
        headers.put("Cache-Control", "no-store");
        headers.put("Content-Length", Long.toString(responseLength));
        if (partial) headers.put("Content-Range", "bytes " + start + "-" + end + "/" + length);
        FileInputStream input = new FileInputStream(file);
        long skipped = 0;
        while (skipped < start) {
            long count = input.skip(start - skipped);
            if (count <= 0) {
                input.close();
                throw new IOException("Unable to seek in private media");
            }
            skipped += count;
        }
        InputStream responseStream = partial ? new LimitedInputStream(input, responseLength) : input;
        return new WebResourceResponse(mimeType, null, partial ? 206 : 200,
                partial ? "Partial Content" : "OK", headers, responseStream);
    }

    private WebResourceResponse rangeNotSatisfiable(long length) {
        Map<String, String> headers = Collections.singletonMap("Content-Range", "bytes */" + length);
        return new WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable", headers, null);
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private long remaining;

        LimitedInputStream(InputStream input, long length) {
            super(input);
            remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int value = super.read();
            if (value != -1) remaining--;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) return -1;
            int count = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (count > 0) remaining -= count;
            return count;
        }
    }

    private void notifyMediaChanged() {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript("window.onPrivacyMediaChanged()", null);
        });
    }

    private void notifyMediaError(String message) {
        runOnUiThread(() -> {
            if (webView == null) return;
            String escaped = JSONObject.quote(message == null ? "Media operation failed." : message);
            webView.evaluateJavascript("window.onPrivacyMediaError(" + escaped + ")", null);
        });
    }

    private void notifyClipboardChanged() {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript("window.onClipboardChanged()", null);
        });
    }

    private void notifyFeatureError(String message) {
        runOnUiThread(() -> {
            if (webView == null) return;
            String escaped = JSONObject.quote(message == null ? "Operation failed." : message);
            webView.evaluateJavascript("window.onAppError(" + escaped + ")", null);
        });
    }

    private byte[] readAll(InputStream input) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }

    private static final class MimeTypeMapCompat {
        static String extensionFromMimeType(String mimeType) {
            if (mimeType == null) return "";
            if ("image/jpeg".equals(mimeType)) return "jpg";
            if ("image/png".equals(mimeType)) return "png";
            if ("image/webp".equals(mimeType)) return "webp";
            if ("image/gif".equals(mimeType)) return "gif";
            if ("video/mp4".equals(mimeType)) return "mp4";
            if ("video/3gpp".equals(mimeType)) return "3gp";
            if ("video/webm".equals(mimeType)) return "webm";
            if ("video/quicktime".equals(mimeType)) return "mov";
            return "";
        }
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        webView.evaluateJavascript("window.closePrivacyViewerIfOpen()", result -> {
            if (!"true".equals(result)) {
                if (webView.canGoBack()) webView.goBack();
                else finish();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        mediaExecutor.shutdown();
        networkExecutor.shutdown();
        if (webView != null) webView.destroy();
        super.onDestroy();
    }
}

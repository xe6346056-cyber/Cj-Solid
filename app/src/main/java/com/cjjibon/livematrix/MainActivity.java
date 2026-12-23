package com.cjjibon.livematrix;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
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
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int FILE_REQUEST = 1001;
    private static final int PHOTO_PICK_REQUEST = 1002;
    private static final int VIDEO_PICK_REQUEST = 1003;
    private static final String APP_HOST = "cj-privacy.local";
    private static final String PREFS_NAME = "private_media";
    private static final String ITEMS_KEY = "items";

    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private SecurityBridge securityBridge;
    private final ExecutorService mediaExecutor = Executors.newSingleThreadExecutor();
    private File mediaDirectory;
    private SharedPreferences mediaPreferences;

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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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
        if (webView != null) webView.destroy();
        super.onDestroy();
    }
}

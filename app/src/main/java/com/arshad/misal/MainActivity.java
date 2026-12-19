package com.arshad.misal;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.print.*;
import android.provider.CalendarContract;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.documentscanner.*;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.*;

public class MainActivity extends Activity {
    private static final int SCAN = 1, PICK = 2, RESTORE = 3, UNLOCK = 4;
    private WebView web;
    private File lib;
    private SharedPreferences prefs;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private String restoreCb;
    private long leftAt;
    private boolean locked, childOpen, asking;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        lib = new File(getFilesDir(), "lib");
        lib.mkdirs();
        prefs = getSharedPreferences("misal", MODE_PRIVATE);
        if (prefs.getBoolean("secure", false)) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        if (state != null) restoreCb = state.getString("restoreCb");

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            }
            return in;
        });
        setContentView(root);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!"app.local".equals(u.getHost())) return null;
                try {
                    String name = u.getLastPathSegment();
                    if ("index.html".equals(name)) return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                    if (name != null && safe(name)) {
                        String w = u.getQueryParameter("w");
                        if (w != null) return new WebResourceResponse("image/jpeg", null, thumb(name, Math.max(64, Math.min(1200, Integer.parseInt(w)))));
                        return new WebResourceResponse(name.endsWith(".png") ? "image/png" : "image/jpeg", null, new FileInputStream(new File(lib, name)));
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError ignored) { }
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.loadUrl("https://app.local/index.html");
        if (state == null) receive(getIntent());
        locked = prefs.getBoolean("lock", false);
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putString("restoreCb", restoreCb); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); receive(i); }
    @Override protected void onStop() { super.onStop(); leftAt = SystemClock.elapsedRealtime(); }

    @Override protected void onStart() {
        super.onStart();
        if (prefs.getBoolean("lock", false) && !childOpen && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > 60000) locked = true;
        if (locked && !asking) askUnlock();
    }

    private void askUnlock() {
        KeyguardManager k = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        Intent i = k.createConfirmDeviceCredentialIntent("Misal Scanner", "Unlock to see your documents");
        if (i == null) { locked = false; web.setVisibility(View.VISIBLE); return; }
        web.setVisibility(View.INVISIBLE);
        asking = true;
        startActivityForResult(i, UNLOCK);
    }

    /** Small copy of a page for lists, made once and kept in the cache. */
    private InputStream thumb(String name, int side) throws IOException {
        File dir = new File(getCacheDir(), "thumbs");
        dir.mkdirs();
        File t = new File(dir, side + "_" + name.replace(".png", ".jpg"));
        if (!t.exists() || t.length() == 0) {
            Bitmap b = Exporter.load(new File(lib, name), side);
            File tmp = new File(dir, side + "_" + UUID.randomUUID() + ".tmp");
            try (OutputStream o = new FileOutputStream(tmp)) { b.compress(Bitmap.CompressFormat.JPEG, 80, o); }
            b.recycle();
            if (!tmp.renameTo(t)) { t = tmp; }
        }
        return new FileInputStream(t);
    }

    static boolean safe(String n) { return n.matches("[A-Za-z0-9-]{1,64}\\.(jpg|png)"); }

    /* ---------- incoming files ---------- */

    private synchronized void queue(String target, List<String> files, String source) {
        try {
            JSONArray q = new JSONArray(prefs.getString("inbox", "[]"));
            q.put(new JSONObject().put("target", target).put("files", new JSONArray(files)).put("source", source));
            prefs.edit().putString("inbox", q.toString()).commit();
        } catch (JSONException e) { toast("Could not add the pages"); }
        runOnUiThread(() -> web.evaluateJavascript("window.inbox&&window.inbox()", null));
    }

    private void importUris(List<Uri> uris, String target, String source) {
        if (uris.isEmpty()) return;
        work.execute(() -> {
            List<String> names = new ArrayList<>();
            for (Uri u : uris) {
                try {
                    String type = getContentResolver().getType(u);
                    if ("application/pdf".equals(type) || String.valueOf(u).toLowerCase(Locale.US).endsWith(".pdf")) importPdf(u, names);
                    else names.add(importImage(u, source.equals("scan")));
                } catch (Exception | OutOfMemoryError e) { toast("One file could not be read"); }
            }
            if (!names.isEmpty()) queue(target, names, source);
        });
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    private String importImage(Uri u, boolean asIs) throws IOException {
        File tmp = File.createTempFile("in", ".img", getCacheDir());
        try {
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(tmp)) { copy(in, out); }
            if (asIs) {
                String name = Images.newName();
                try (InputStream in = new FileInputStream(tmp); OutputStream out = new FileOutputStream(new File(lib, name))) { copy(in, out); }
                return name;
            }
            Bitmap b = Exporter.load(tmp, 2800);
            int deg = 0;
            int o = new android.media.ExifInterface(tmp.getPath()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            if (o == 3) deg = 180; else if (o == 6) deg = 90; else if (o == 8) deg = 270;
            if (deg != 0) { Matrix m = new Matrix(); m.postRotate(deg); b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true); }
            return Images.write(lib, b, 92);
        } finally { tmp.delete(); }
    }

    private void importPdf(Uri u, List<String> names) throws IOException {
        File tmp = File.createTempFile("in", ".pdf", getCacheDir());
        try {
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(tmp)) { copy(in, out); }
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY); PdfRenderer r = new PdfRenderer(fd)) {
                int n = Math.min(r.getPageCount(), 150);
                if (n < r.getPageCount()) toast("Only the first 150 pages were imported");
                for (int i = 0; i < n; i++) {
                    try (PdfRenderer.Page p = r.openPage(i)) {
                        float s = 2000f / Math.max(p.getWidth(), p.getHeight());
                        Bitmap b = Bitmap.createBitmap(Math.round(p.getWidth() * s), Math.round(p.getHeight() * s), Bitmap.Config.ARGB_8888);
                        b.eraseColor(Color.WHITE);
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                        names.add(Images.write(lib, b, 90));
                        b.recycle();
                    }
                }
            }
        } finally { tmp.delete(); }
    }

    @SuppressWarnings("deprecation")
    private void receive(Intent i) {
        if (i == null) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) uris.addAll(l);
        }
        // Only accept content handed over by other apps, never paths into this app's own files.
        uris.removeIf(u -> !"content".equals(u.getScheme()) || String.valueOf(u.getAuthority()).startsWith(getPackageName()));
        importUris(uris, "", "share");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == UNLOCK) {
            asking = false;
            if (res == RESULT_OK) { locked = false; leftAt = 0; web.setVisibility(View.VISIBLE); } else finish();
            return;
        }
        childOpen = false;
        leftAt = 0;
        if (res != RESULT_OK || data == null) return;
        if (req == SCAN) {
            GmsDocumentScanningResult r = GmsDocumentScanningResult.fromActivityResultIntent(data);
            if (r == null || r.getPages() == null) return;
            List<Uri> uris = new ArrayList<>();
            for (GmsDocumentScanningResult.Page p : r.getPages()) uris.add(p.getImageUri());
            importUris(uris, prefs.getString("scanTarget", ""), "scan");
        } else if (req == PICK) {
            List<Uri> uris = new ArrayList<>();
            ClipData c = data.getClipData();
            if (c != null) for (int k = 0; k < c.getItemCount(); k++) uris.add(c.getItemAt(k).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            importUris(uris, prefs.getString("scanTarget", ""), "import");
        } else if (req == RESTORE) {
            restore(data.getData(), restoreCb);
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        web.evaluateJavascript("window.goBack?window.goBack():false", v -> { if (!"true".equals(v)) finish(); });
    }

    /* ---------- backup ---------- */

    private void restore(Uri u, String cb) {
        work.execute(() -> {
            try (ZipInputStream z = new ZipInputStream(getContentResolver().openInputStream(u))) {
                String index = null;
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    if (e.getName().equals("index.json")) {
                        ByteArrayOutputStream o = new ByteArrayOutputStream();
                        copy(z, o);
                        index = o.toString("UTF-8");
                    } else if (safe(e.getName())) {
                        File f = new File(lib, e.getName());
                        if (!f.exists()) try (OutputStream o = new FileOutputStream(f)) { copy(z, o); }
                    }
                }
                if (index == null) throw new IOException("This is not a Misal Scanner backup");
                done(cb, true, index);
            } catch (Exception e) { done(cb, false, e.getMessage()); }
        });
    }

    private File backup() throws Exception {
        File o = File.createTempFile("backup", ".zip", getCacheDir());
        File[] files = lib.listFiles();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(o))) {
            if (files != null) for (File f : files) {
                if (!f.getName().equals("index.json") && !safe(f.getName())) continue;
                if (f.length() == 0) continue;
                z.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream in = new FileInputStream(f)) { copy(in, z); }
                z.closeEntry();
            }
        }
        return o;
    }

    /* ---------- output ---------- */

    private static final class Out {
        final String name, mime; final byte[] data; final File file;
        Out(String n, String m, byte[] d) { name = n; mime = m; data = d; file = null; }
        Out(String n, String m, File f) { name = n; mime = m; data = null; file = f; }
        long size() { return file != null ? file.length() : data.length; }
    }

    private List<Out> build(JSONObject a) throws Exception {
        String kind = a.getString("kind");
        String base = a.optString("name", "Scan").replaceAll("[^\\p{L}\\p{M}\\p{N} ._-]", " ").trim();
        if (base.isEmpty()) base = "Scan";
        if (base.length() > 80) base = base.substring(0, 80);
        JSONArray pages = a.optJSONArray("pages");
        JSONObject opt = a.optJSONObject("opt");
        if (opt == null) opt = new JSONObject();
        List<Out> out = new ArrayList<>();
        switch (kind) {
            case "pdf": out.add(new Out(base + ".pdf", "application/pdf", Exporter.pdf(lib, pages, opt))); break;
            case "jpg":
            case "png":
                for (int i = 0; i < pages.length(); i++) {
                    Bitmap b = Exporter.decorate(new File(lib, pages.getJSONObject(i).getString("f")), 2400, opt, i, pages.length());
                    String n = base + (pages.length() > 1 ? " p" + (i + 1) : "") + "." + kind;
                    if (kind.equals("jpg")) out.add(new Out(n, "image/jpeg", Exporter.jpeg(b, 90)));
                    else { ByteArrayOutputStream o = new ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o); out.add(new Out(n, "image/png", o.toByteArray())); }
                }
                break;
            case "zip": out.add(new Out(base + ".zip", "application/zip", Exporter.zipImages(lib, pages, opt, base))); break;
            case "docx": out.add(new Out(base + ".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", Exporter.docx(pages))); break;
            case "txt": out.add(new Out(base + ".txt", "text/plain", a.getString("text").getBytes(StandardCharsets.UTF_8))); break;
            case "csv": out.add(new Out(base + ".csv", "text/csv", ("﻿" + a.getString("text")).getBytes(StandardCharsets.UTF_8))); break;
            case "backup": out.add(new Out(base + ".zip", "application/zip", backup())); break;
            default: throw new IOException("Unknown format");
        }
        return out;
    }

    private ArrayList<File> cacheFiles(List<Out> outs) throws IOException {
        File dir = new File(getCacheDir(), "share");
        dir.mkdirs();
        File[] old = dir.listFiles();
        // Keep recent files: the receiving app may still be reading them.
        if (old != null) for (File f : old) if (System.currentTimeMillis() - f.lastModified() > 3600000) f.delete();
        ArrayList<File> files = new ArrayList<>();
        for (Out o : outs) {
            File f = new File(dir, o.name);
            try (OutputStream s = new FileOutputStream(f)) { write(o, s); }
            if (o.file != null) o.file.delete();
            files.add(f);
        }
        return files;
    }

    private void write(Out o, OutputStream s) throws IOException {
        if (o.file == null) s.write(o.data);
        else try (InputStream in = new FileInputStream(o.file)) { copy(in, s); }
    }

    private void share(List<Out> outs) throws IOException {
        ArrayList<Uri> uris = new ArrayList<>();
        for (File f : cacheFiles(outs)) uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fp", f));
        Intent i = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType(outs.get(0).mime);
        if (uris.size() == 1) i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData clip = ClipData.newRawUri("", uris.get(0));
        for (int k = 1; k < uris.size(); k++) clip.addItem(new ClipData.Item(uris.get(k)));
        i.setClipData(clip);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        runOnUiThread(() -> startActivity(Intent.createChooser(i, "Share")));
    }

    private void save(List<Out> outs) throws IOException {
        for (Out o : outs) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, o.name);
            v.put(MediaStore.Downloads.MIME_TYPE, o.mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Misal Scanner");
            Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new IOException("Could not save to Downloads");
            try (OutputStream s = getContentResolver().openOutputStream(u)) { write(o, s); }
            if (o.file != null) o.file.delete();
        }
    }

    private void print(Out pdf) throws IOException {
        File f = cacheFiles(Collections.singletonList(pdf)).get(0);
        runOnUiThread(() -> ((PrintManager) getSystemService(PRINT_SERVICE)).print(pdf.name, new PrintDocumentAdapter() {
            @Override public void onLayout(PrintAttributes o, PrintAttributes n, CancellationSignal c, LayoutResultCallback cb, Bundle b) {
                if (c.isCanceled()) { cb.onLayoutCancelled(); return; }
                cb.onLayoutFinished(new PrintDocumentInfo.Builder(pdf.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true);
            }
            @Override public void onWrite(PageRange[] r, ParcelFileDescriptor dest, CancellationSignal c, WriteResultCallback cb) {
                try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(dest.getFileDescriptor())) {
                    copy(in, out);
                    cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (IOException e) { cb.onWriteFailed(e.getMessage()); }
            }
        }, null));
    }

    private JSONObject ocr(String name) throws Exception {
        Bitmap b = Exporter.load(new File(lib, name), 2400);
        TextRecognizer rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            Text t = Tasks.await(rec.process(InputImage.fromBitmap(b, 0)));
            JSONArray lines = new JSONArray();
            float w = b.getWidth(), h = b.getHeight();
            for (Text.TextBlock bl : t.getTextBlocks()) for (Text.Line ln : bl.getLines()) {
                Rect r = ln.getBoundingBox();
                if (r != null) lines.put(new JSONArray().put(r.left / w).put(r.top / h).put(r.width() / w).put(r.height() / h).put(ln.getText()));
            }
            return new JSONObject().put("t", t.getText()).put("l", lines);
        } finally { rec.close(); }
    }

    private void done(String cb, boolean ok, String value) {
        String js = "window.done(" + JSONObject.quote(cb) + "," + ok + "," + JSONObject.quote(value == null ? "" : value) + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    private void toast(String t) { runOnUiThread(() -> Toast.makeText(this, t, Toast.LENGTH_LONG).show()); }

    /* ---------- bridge to the screen ---------- */

    class Bridge {
        @JavascriptInterface public String loadIndex() {
            try {
                File f = new File(lib, "index.json");
                return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            } catch (IOException e) { return "ERROR"; }
        }

        @JavascriptInterface public boolean saveIndex(String json) {
            try {
                File tmp = new File(lib, "index.tmp");
                Files.write(tmp.toPath(), json.getBytes(StandardCharsets.UTF_8));
                Files.move(tmp.toPath(), new File(lib, "index.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (IOException e) { return false; }
        }

        @JavascriptInterface public String takeInbox() {
            synchronized (MainActivity.this) {
                String q = prefs.getString("inbox", "[]");
                prefs.edit().remove("inbox").commit();
                return q;
            }
        }

        @JavascriptInterface public void scan(String target) {
            prefs.edit().putString("scanTarget", target).commit();
            runOnUiThread(() -> {
                GmsDocumentScannerOptions o = new GmsDocumentScannerOptions.Builder()
                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                        .setGalleryImportAllowed(true)
                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                        .build();
                GmsDocumentScanning.getClient(o).getStartScanIntent(MainActivity.this)
                        .addOnSuccessListener(sender -> {
                            try { childOpen = true; startIntentSenderForResult(sender, SCAN, null, 0, 0, 0); }
                            catch (IntentSender.SendIntentException e) { childOpen = false; toast("Could not open the scanner"); }
                        })
                        .addOnFailureListener(e -> toast("The scanner is not ready. Connect to the internet once so Google Play services can download it. " + e.getMessage()));
            });
        }

        @JavascriptInterface public void pick(String target) {
            prefs.edit().putString("scanTarget", target).commit();
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"})
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            runOnUiThread(() -> { childOpen = true; startActivityForResult(i, PICK); });
        }

        @JavascriptInterface public void restoreBackup(String cb) {
            restoreCb = cb;
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip");
            runOnUiThread(() -> { childOpen = true; startActivityForResult(i, RESTORE); });
        }

        /** action: share, save or print. */
        @JavascriptInterface public void output(String cb, String json) {
            work.execute(() -> {
                try {
                    JSONObject a = new JSONObject(json);
                    List<Out> outs = build(a);
                    String action = a.getString("action");
                    long bytes = 0;
                    for (Out o : outs) bytes += o.size();
                    if (action.equals("save")) save(outs);
                    else if (action.equals("print")) print(outs.get(0));
                    else share(outs);
                    done(cb, true, String.valueOf(bytes));
                } catch (OutOfMemoryError e) { done(cb, false, "Too many pages at once for this phone's memory"); }
                catch (Exception e) { done(cb, false, e.getMessage()); }
            });
        }

        @JavascriptInterface public void image(String cb, String json) {
            work.execute(() -> {
                try {
                    JSONObject a = new JSONObject(json);
                    String op = a.getString("op");
                    done(cb, true, op.equals("twoup") ? Images.twoUp(lib, a.getString("f"), a.getString("g"))
                            : op.equals("detect") ? Images.detect(lib, a.getString("f")) : Images.edit(lib, a));
                } catch (Exception | OutOfMemoryError e) { done(cb, false, e.getMessage()); }
            });
        }

        /** Saves a page that was marked up on screen. The data is a JPEG, base64 encoded. */
        @JavascriptInterface public void imageData(String cb, String b64) {
            work.execute(() -> {
                try {
                    byte[] data = Base64.decode(b64, Base64.DEFAULT);
                    if (data.length < 4 || (data[0] & 255) != 0xFF || (data[1] & 255) != 0xD8) throw new IOException("The edited page could not be read");
                    String name = Images.newName();
                    Files.write(new File(lib, name).toPath(), data);
                    done(cb, true, name);
                } catch (Exception | OutOfMemoryError e) { done(cb, false, e.getMessage()); }
            });
        }

        @JavascriptInterface public void qr() {
            runOnUiThread(() -> {
                childOpen = true;
                GmsBarcodeScanning.getClient(MainActivity.this, new GmsBarcodeScannerOptions.Builder().enableAutoZoom().build()).startScan()
                        .addOnSuccessListener(code -> {
                            String raw = code.getRawValue();
                            if (raw != null) web.evaluateJavascript("window.qrResult(" + JSONObject.quote(raw) + ")", null);
                        })
                        .addOnFailureListener(e -> toast("The code scanner is not ready. Connect to the internet once so Google Play services can download it."))
                        .addOnCompleteListener(t -> { childOpen = false; leftAt = 0; });
            });
        }

        @JavascriptInterface public void openUrl(String url) {
            if (url == null || !url.matches("(?is)^https?://.*")) return;
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()))); }
                catch (ActivityNotFoundException e) { toast("No app can open this link"); }
            });
        }

        @JavascriptInterface public boolean getSecure() { return prefs.getBoolean("secure", false); }

        @JavascriptInterface public void setSecure(boolean on) {
            prefs.edit().putBoolean("secure", on).apply();
            runOnUiThread(() -> {
                if (on) getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            });
        }

        @JavascriptInterface public void ocr(String cb, String name) {
            work.execute(() -> {
                try { done(cb, true, MainActivity.this.ocr(name).toString()); }
                catch (Exception | OutOfMemoryError e) { done(cb, false, e.getMessage()); }
            });
        }

        @JavascriptInterface public void deleteFiles(String json) {
            try {
                JSONArray a = new JSONArray(json);
                for (int i = 0; i < a.length(); i++) if (safe(a.getString(i))) new File(lib, a.getString(i)).delete();
            } catch (JSONException ignored) { }
        }

        @JavascriptInterface public boolean saveSignature(String b64) {
            try { Files.write(new File(lib, "signature.png").toPath(), Base64.decode(b64, Base64.DEFAULT)); return true; }
            catch (IOException e) { return false; }
        }

        @JavascriptInterface public boolean hasSignature() { return new File(lib, "signature.png").exists(); }
        @JavascriptInterface public boolean getLock() { return prefs.getBoolean("lock", false); }

        @JavascriptInterface public boolean setLock(boolean on) {
            KeyguardManager k = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (on && !k.isDeviceSecure()) return false;
            prefs.edit().putBoolean("lock", on).apply();
            return true;
        }

        @JavascriptInterface public void shareText(String text) {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            runOnUiThread(() -> startActivity(Intent.createChooser(i, "Share text")));
        }

        @JavascriptInterface public void copyText(String text) {
            runOnUiThread(() -> ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("text", text)));
        }

        @JavascriptInterface public void calendar(String title, double dayMillis) {
            Intent i = new Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, title)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, (long) dayMillis)
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true);
            runOnUiThread(() -> { try { startActivity(i); } catch (ActivityNotFoundException e) { toast("No calendar app found"); } });
        }
    }
}

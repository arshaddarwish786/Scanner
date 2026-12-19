package com.arshad.misal;

import android.graphics.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/** Page edits. Every edit writes a new file so the original can always be restored. */
final class Images {
    static String newName() { return UUID.randomUUID().toString() + ".jpg"; }

    static String write(File dir, Bitmap b, int q) throws IOException {
        String name = newName();
        try (FileOutputStream o = new FileOutputStream(new File(dir, name))) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, q, o)) throw new IOException("Could not write the image");
        }
        return name;
    }

    static String edit(File dir, JSONObject a) throws Exception {
        String op = a.getString("op");
        if (op.equals("crop")) return crop(dir, a);
        Bitmap src = Exporter.load(new File(dir, a.getString("f")), 2800);
        switch (op) {
            case "rotl":
            case "rotr": {
                Matrix m = new Matrix();
                m.postRotate(op.equals("rotr") ? 90 : -90);
                return write(dir, Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true), 92);
            }
            case "sign": {
                Bitmap b = src.copy(Bitmap.Config.ARGB_8888, true);
                Bitmap s = BitmapFactory.decodeFile(new File(dir, "signature.png").getPath());
                if (s == null) throw new IOException("Draw your signature first");
                float w = b.getWidth() * 0.26f, h = w * s.getHeight() / s.getWidth();
                float x = (float) a.getDouble("x") * b.getWidth(), y = (float) a.getDouble("y") * b.getHeight();
                new Canvas(b).drawBitmap(s, null, new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
                return write(dir, b, 92);
            }
            case "magic": return write(dir, flatten(src, 0), 92);
            case "bw": return write(dir, flatten(src, 1), 92);
            case "gray": return write(dir, flatten(src, 2), 92);
            case "auto": return write(dir, levels(src), 92);
            case "sharp": return write(dir, sharpen(src), 92);
            default: {
                float gain = 1f, shift = 0f;
                if (op.equals("light")) { gain = 1.2f; shift = 14f; }
                else if (op.equals("br+")) shift = 20f;
                else if (op.equals("br-")) shift = -20f;
                else if (op.equals("ct+")) { gain = 1.18f; shift = -128f * 0.18f; }
                else if (op.equals("ct-")) { gain = 0.85f; shift = 128f * 0.15f; }
                else throw new IOException("Unknown edit");
                return write(dir, colorMatrix(src, gain, shift), 92);
            }
        }
    }

    private static Bitmap colorMatrix(Bitmap src, float gain, float shift) {
        Bitmap b = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                gain, 0, 0, 0, shift, 0, gain, 0, 0, shift, 0, 0, gain, 0, shift, 0, 0, 0, 1, 0})));
        new Canvas(b).drawBitmap(src, 0, 0, p);
        return b;
    }

    private static int clamp(float v) { return v < 0 ? 0 : v > 255 ? 255 : (int) (v + 0.5f); }

    /** Stretches the brightness range so a dull or dark photo uses the full range. */
    private static Bitmap levels(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] row = new int[w], hist = new int[256];
        long count = 0;
        for (int y = 0; y < h; y += 2) {
            src.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x += 2) {
                int p = row[x];
                hist[(77 * ((p >> 16) & 255) + 150 * ((p >> 8) & 255) + 29 * (p & 255)) >> 8]++;
                count++;
            }
        }
        int lo = 0, hi = 255;
        long acc = 0;
        for (int i = 0; i < 256; i++) { acc += hist[i]; if (acc >= count * 0.01) { lo = i; break; } }
        acc = 0;
        for (int i = 255; i >= 0; i--) { acc += hist[i]; if (acc >= count * 0.007) { hi = i; break; } }
        if (hi - lo < 40) return colorMatrix(src, 1f, 0f);
        float gain = Math.min(3f, 255f / (hi - lo));
        return colorMatrix(src, gain, -lo * gain);
    }

    private static void maxFilter(float[] a, int w, int h, int r) {
        float[] t = new float[a.length];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float m = 0;
            for (int k = Math.max(0, x - r); k <= Math.min(w - 1, x + r); k++) m = Math.max(m, a[y * w + k]);
            t[y * w + x] = m;
        }
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float m = 0;
            for (int k = Math.max(0, y - r); k <= Math.min(h - 1, y + r); k++) m = Math.max(m, t[k * w + x]);
            a[y * w + x] = m;
        }
    }

    private static void boxBlur(float[] a, int w, int h, int r) {
        float[] t = new float[a.length];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float s = 0; int n = 0;
            for (int k = Math.max(0, x - r); k <= Math.min(w - 1, x + r); k++) { s += a[y * w + k]; n++; }
            t[y * w + x] = s / n;
        }
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float s = 0; int n = 0;
            for (int k = Math.max(0, y - r); k <= Math.min(h - 1, y + r); k++) { s += t[k * w + x]; n++; }
            a[y * w + x] = s / n;
        }
    }

    /**
     * Removes shadows and uneven light by dividing the page by an estimate of the blank paper.
     * mode 0: colour, mode 1: clean black and white, mode 2: grey.
     */
    private static Bitmap flatten(Bitmap src, int mode) {
        int w = src.getWidth(), h = src.getHeight();
        int sw = Math.max(8, w / 10), sh = Math.max(8, h / 10);
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        int[] sp = new int[sw * sh];
        small.getPixels(sp, 0, sw, 0, 0, sw, sh);
        float[][] ch = new float[3][sw * sh];
        for (int i = 0; i < sp.length; i++) {
            ch[0][i] = (sp[i] >> 16) & 255;
            ch[1][i] = (sp[i] >> 8) & 255;
            ch[2][i] = sp[i] & 255;
        }
        for (float[] c : ch) { maxFilter(c, sw, sh, 3); boxBlur(c, sw, sh, 3); }
        int[] bs = new int[sw * sh];
        for (int i = 0; i < bs.length; i++) bs[i] = 0xFF000000 | (clamp(ch[0][i]) << 16) | (clamp(ch[1][i]) << 8) | clamp(ch[2][i]);
        Bitmap bg = Bitmap.createScaledBitmap(Bitmap.createBitmap(bs, sw, sh, Bitmap.Config.ARGB_8888), w, h, true);

        int[] lut = new int[256];
        double gamma = mode == 0 ? 1.35 : 1.15;
        for (int i = 0; i < 256; i++) lut[i] = clamp((float) (255 * Math.pow(i / 255.0, gamma)));
        float white = mode == 2 ? 0.95f : 0.92f;

        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] s = new int[w], g = new int[w];
        for (int y = 0; y < h; y++) {
            src.getPixels(s, 0, w, 0, y, w, 1);
            bg.getPixels(g, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int p = s[x], q = g[x];
                int r = (p >> 16) & 255, gr = (p >> 8) & 255, b = p & 255;
                int qr = Math.max(1, (q >> 16) & 255), qg = Math.max(1, (q >> 8) & 255), qb = Math.max(1, q & 255);
                if (mode == 0) {
                    int rr = lut[clamp(255f * Math.min(1f, r / (qr * white)))];
                    int gg = lut[clamp(255f * Math.min(1f, gr / (qg * white)))];
                    int bb = lut[clamp(255f * Math.min(1f, b / (qb * white)))];
                    s[x] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
                } else {
                    float lum = (77 * r + 150 * gr + 29 * b) / 256f, bl = Math.max(1f, (77 * qr + 150 * qg + 29 * qb) / 256f);
                    float ratio = lum / bl;
                    int v;
                    if (mode == 1) {
                        float t = Math.max(0f, Math.min(1f, (ratio - 0.50f) / 0.28f));
                        v = clamp(255f * t * t * (3f - 2f * t));
                    } else {
                        v = lut[clamp(255f * Math.min(1f, ratio / white))];
                    }
                    s[x] = 0xFF000000 | (v << 16) | (v << 8) | v;
                }
            }
            out.setPixels(s, 0, w, 0, y, w, 1);
        }
        return out;
    }

    private static Bitmap sharpen(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] out = px.clone();
        for (int y = 1; y < h - 1; y++) for (int x = 1; x < w - 1; x++) {
            int c = px[y * w + x], u = px[(y - 1) * w + x], d = px[(y + 1) * w + x], l = px[y * w + x - 1], r = px[y * w + x + 1];
            int res = 0xFF000000;
            for (int sh = 16; sh >= 0; sh -= 8) {
                int cv = (c >> sh) & 255;
                int sum = ((u >> sh) & 255) + ((d >> sh) & 255) + ((l >> sh) & 255) + ((r >> sh) & 255);
                res |= clamp(cv + (4 * cv - sum) * 0.45f) << sh;
            }
            out[y * w + x] = res;
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    private static double dist(float[] s, int a, int b) { return Math.hypot(s[a] - s[b], s[a + 1] - s[b + 1]); }

    /** Cuts out the four marked corners (top left, top right, bottom right, bottom left) and straightens the page. */
    private static String crop(File dir, JSONObject a) throws Exception {
        Bitmap src = Exporter.load(new File(dir, a.getString("f")), 3200);
        JSONArray p = a.getJSONArray("pts");
        float[] s = new float[8];
        for (int i = 0; i < 8; i++) s[i] = (float) p.getDouble(i) * (i % 2 == 0 ? src.getWidth() : src.getHeight());
        double top = dist(s, 0, 2), bottom = dist(s, 6, 4), left = dist(s, 0, 6), right = dist(s, 2, 4);
        double w = Math.max(top, bottom), h = Math.max(left, right);
        if (w < 30 || h < 30) throw new IOException("The marked area is too small");
        double k = Math.min(1.0, 3200.0 / Math.max(w, h));
        int ow = (int) Math.round(w * k), oh = (int) Math.round(h * k);
        float[] d = {0, 0, ow, 0, ow, oh, 0, oh};
        Matrix m = new Matrix();
        if (!m.setPolyToPoly(s, 0, d, 0, 4)) throw new IOException("The corners cannot form a page. Move them apart.");
        Bitmap out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return write(dir, out, 92);
    }

    /** Looks for the bright page against its background. Returns the four corners as fractions of the picture. */
    static String detect(File dir, String name) throws Exception {
        Bitmap b = Exporter.load(new File(dir, name), 300);
        int w = b.getWidth(), h = b.getHeight(), n = w * h;
        int[] px = new int[n], g = new int[n], hist = new int[256];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < n; i++) {
            int p = px[i];
            g[i] = (77 * ((p >> 16) & 255) + 150 * ((p >> 8) & 255) + 29 * (p & 255)) >> 8;
            hist[g[i]]++;
        }
        double sum = 0;
        for (int t = 0; t < 256; t++) sum += t * (double) hist[t];
        double sumB = 0, best = -1;
        int wB = 0, thr = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            int wF = n - wB;
            if (wF == 0) break;
            sumB += t * (double) hist[t];
            double mB = sumB / wB, mF = (sum - sumB) / wF, v = (double) wB * wF * (mB - mF) * (mB - mF);
            if (v > best) { best = v; thr = t; }
        }
        int[] comp = new int[n], stack = new int[n];
        int bestId = 0, bestSize = 0, id = 0;
        for (int s = 0; s < n; s++) {
            if (g[s] <= thr || comp[s] != 0) continue;
            id++;
            int sp = 0, size = 0;
            stack[sp++] = s;
            comp[s] = id;
            while (sp > 0) {
                int c = stack[--sp], x = c % w, y = c / w;
                size++;
                if (x > 0 && g[c - 1] > thr && comp[c - 1] == 0) { comp[c - 1] = id; stack[sp++] = c - 1; }
                if (x < w - 1 && g[c + 1] > thr && comp[c + 1] == 0) { comp[c + 1] = id; stack[sp++] = c + 1; }
                if (y > 0 && g[c - w] > thr && comp[c - w] == 0) { comp[c - w] = id; stack[sp++] = c - w; }
                if (y < h - 1 && g[c + w] > thr && comp[c + w] == 0) { comp[c + w] = id; stack[sp++] = c + w; }
            }
            if (size > bestSize) { bestSize = size; bestId = id; }
        }
        double[] r = {0.03, 0.03, 0.97, 0.03, 0.97, 0.97, 0.03, 0.97};
        if (bestSize >= n * 0.15 && bestSize <= n * 0.985) {
            int tl = Integer.MAX_VALUE, br = Integer.MIN_VALUE, tr = Integer.MIN_VALUE, bl = Integer.MAX_VALUE;
            int[] at = new int[4];
            for (int i = 0; i < n; i++) {
                if (comp[i] != bestId) continue;
                int x = i % w, y = i / w;
                if (x + y < tl) { tl = x + y; at[0] = i; }
                if (x - y > tr) { tr = x - y; at[1] = i; }
                if (x + y > br) { br = x + y; at[2] = i; }
                if (x - y < bl) { bl = x - y; at[3] = i; }
            }
            for (int k = 0; k < 4; k++) {
                r[2 * k] = (at[k] % w) / (double) (w - 1);
                r[2 * k + 1] = (at[k] / w) / (double) (h - 1);
            }
        }
        JSONArray out = new JSONArray();
        for (double v : r) out.put(v);
        return out.toString();
    }

    /** Puts two pages (for example both sides of a card) on one A4 sheet. */
    static String twoUp(File dir, String first, String second) throws Exception {
        Bitmap sheet = Bitmap.createBitmap(1654, 2339, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(sheet);
        c.drawColor(Color.WHITE);
        String[] names = {first, second};
        for (int i = 0; i < 2; i++) {
            Bitmap b = Exporter.load(new File(dir, names[i]), 1600);
            float s = Math.min(1100f / b.getWidth(), 940f / b.getHeight()), w = b.getWidth() * s, h = b.getHeight() * s;
            float x = (1654 - w) / 2, y = 130 + i * 1100 + (940 - h) / 2;
            c.drawBitmap(b, null, new RectF(x, y, x + w, y + h), new Paint(Paint.FILTER_BITMAP_FLAG));
        }
        return write(dir, sheet, 90);
    }
}

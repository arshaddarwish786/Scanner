package com.arshad.misal;

import android.graphics.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds the shareable formats. Pages are JSON objects {f: file name, t: text, l: [[x,y,w,h,text]]}. */
final class Exporter {
    static Bitmap load(File f, int maxSide) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) throw new IOException("Unreadable image " + f.getName());
        int longest = Math.max(o.outWidth, o.outHeight);
        o.inSampleSize = 1;
        while (longest / (o.inSampleSize * 2) >= maxSide) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) throw new IOException("Unreadable image " + f.getName());
        float s = maxSide / (float) Math.max(b.getWidth(), b.getHeight());
        if (s < 1) b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
        return b;
    }

    static byte[] jpeg(Bitmap b, int q) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, q, o);
        return o.toByteArray();
    }

    /** Loads a page and draws the watermark and page number, if asked for. */
    static Bitmap decorate(File f, int maxSide, JSONObject opt, int index, int total) throws IOException {
        Bitmap src = load(f, maxSide);
        String mark = opt.optString("watermark", "").trim(), stamp = opt.optString("stamp", "").trim();
        boolean num = opt.optBoolean("numbers");
        if (mark.isEmpty() && stamp.isEmpty() && !num) return src;
        Bitmap b = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(b);
        float w = b.getWidth(), h = b.getHeight();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextAlign(Paint.Align.CENTER);
        if (!mark.isEmpty()) {
            p.setColor(Color.argb(55, 120, 120, 120));
            p.setTextSize(100);
            p.setTextSize(Math.min(w / 6, 100 * w * 0.95f / Math.max(1, p.measureText(mark))));
            c.save();
            c.rotate(-35, w / 2, h / 2);
            c.drawText(mark, w / 2, h / 2, p);
            c.restore();
        }
        if (!stamp.isEmpty() && index == 0) {
            p.setTextSize(w / 40);
            p.setColor(Color.rgb(20, 40, 130));
            float tw = p.measureText(stamp), x = w - tw / 2 - w / 25, y = w / 18;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2, w / 500));
            c.drawRect(x - tw / 2 - w / 80, y - w / 32, x + tw / 2 + w / 80, y + w / 90, p);
            p.setStyle(Paint.Style.FILL);
            c.drawText(stamp, x, y, p);
        }
        if (num) {
            p.setTextSize(w / 45);
            p.setColor(Color.BLACK);
            c.drawText((index + 1) + " / " + total, w / 2, h - w / 50, p);
        }
        return b;
    }

    private static String pdfText(String s) {
        StringBuilder o = new StringBuilder();
        for (char ch : s.toCharArray()) {
            if (ch == '(' || ch == ')' || ch == '\\') o.append('\\').append(ch);
            else if (ch >= 32 && ch < 127) o.append(ch);
            else o.append(' ');
        }
        return o.toString();
    }

    private static final class Pdf {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Map<Integer, Integer> offsets = new TreeMap<>();
        void put(String s) { byte[] b = s.getBytes(StandardCharsets.ISO_8859_1); out.write(b, 0, b.length); }
        void obj(int id, String body) { offsets.put(id, out.size()); put(id + " 0 obj\n" + body + "\nendobj\n"); }
        void stream(int id, String dict, byte[] data) {
            offsets.put(id, out.size());
            put(id + " 0 obj\n<< " + dict + " /Length " + data.length + " >>\nstream\n");
            out.write(data, 0, data.length);
            put("\nendstream\nendobj\n");
        }
    }

    private static byte[] pdfOnce(File dir, JSONArray pages, JSONObject opt, int side, int q) throws Exception {
        Pdf d = new Pdf();
        int n = pages.length();
        d.put("%PDF-1.4\n");
        d.obj(1, "<< /Type /Catalog /Pages 2 0 R >>");
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < n; i++) kids.append(4 + 3 * i).append(" 0 R ");
        d.obj(2, "<< /Type /Pages /Count " + n + " /Kids [ " + kids + "] >>");
        d.obj(3, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        String size = opt.optString("size", "a4");
        for (int i = 0; i < n; i++) {
            JSONObject pg = pages.getJSONObject(i);
            Bitmap b = decorate(new File(dir, pg.getString("f")), side, opt, i, n);
            float iw = b.getWidth(), ih = b.getHeight(), pw, ph;
            if (size.equals("fit")) { pw = 595; ph = 595 * ih / iw; }
            else {
                pw = size.equals("legal") || size.equals("letter") ? 612 : 595;
                ph = size.equals("legal") ? 1008 : size.equals("letter") ? 792 : 842;
                if (iw > ih) { float t = pw; pw = ph; ph = t; }
            }
            float s = Math.min(pw / iw, ph / ih), dw = iw * s, dh = ih * s, dx = (pw - dw) / 2, dy = (ph - dh) / 2;
            StringBuilder c = new StringBuilder(String.format(Locale.US, "q %.2f 0 0 %.2f %.2f %.2f cm /Im0 Do Q\n", dw, dh, dx, dy));
            // Invisible text over the picture makes the PDF searchable.
            JSONArray lines = pg.optJSONArray("l");
            if (lines != null) for (int k = 0; k < lines.length(); k++) {
                JSONArray ln = lines.getJSONArray(k);
                String t = ln.getString(4);
                if (t.isEmpty()) continue;
                double fs = Math.max(2, ln.getDouble(3) * dh * 0.8), x = dx + ln.getDouble(0) * dw;
                double y = dy + dh - (ln.getDouble(1) + ln.getDouble(3)) * dh + fs * 0.2;
                double tz = Math.max(10, Math.min(500, 100 * ln.getDouble(2) * dw / (t.length() * fs * 0.5)));
                c.append(String.format(Locale.US, "BT 3 Tr /F1 %.1f Tf %.0f Tz %.2f %.2f Td (", fs, tz, x, y)).append(pdfText(t)).append(") Tj ET\n");
            }
            int page = 4 + 3 * i;
            d.obj(page, String.format(Locale.US, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.2f %.2f] /Resources << /Font << /F1 3 0 R >> /XObject << /Im0 %d 0 R >> >> /Contents %d 0 R >>", pw, ph, page + 2, page + 1));
            d.stream(page + 1, "", c.toString().getBytes(StandardCharsets.ISO_8859_1));
            d.stream(page + 2, "/Type /XObject /Subtype /Image /Width " + b.getWidth() + " /Height " + b.getHeight() + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode", jpeg(b, q));
            b.recycle();
        }
        int total = 4 + 3 * n, xref = d.out.size();
        d.put("xref\n0 " + total + "\n0000000000 65535 f \n");
        for (int i = 1; i < total; i++) d.put(String.format(Locale.US, "%010d 00000 n \n", d.offsets.get(i)));
        d.put("trailer\n<< /Size " + total + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF");
        return d.out.toByteArray();
    }

    /** maxBytes 0 means best quality; otherwise step down until the file fits. */
    static byte[] pdf(File dir, JSONArray pages, JSONObject opt) throws Exception {
        long max = opt.optLong("maxBytes", 0);
        int[][] steps = max <= 0 ? new int[][]{{2400, 88}}
                : new int[][]{{2400, 85}, {2000, 75}, {1700, 68}, {1400, 62}, {1200, 55}, {1000, 48}, {850, 40}, {700, 34}};
        byte[] out = null;
        for (int[] s : steps) {
            out = pdfOnce(dir, pages, opt, s[0], s[1]);
            if (max <= 0 || out.length <= max) return out;
        }
        throw new IOException("Cannot fit " + pages.length() + " pages under " + (max / 1000000) + " MB. Send fewer pages or choose a larger limit.");
    }

    private static void entry(ZipOutputStream z, String name, byte[] data) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(data);
        z.closeEntry();
    }

    private static String xml(String s) {
        return s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static byte[] docx(JSONArray pages) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < pages.length(); i++) {
            if (i > 0) body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            for (String line : pages.getJSONObject(i).optString("t").split("\n"))
                body.append("<w:p><w:r><w:t xml:space=\"preserve\">").append(xml(line)).append("</w:t></w:r></w:p>");
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            entry(z, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>".getBytes(StandardCharsets.UTF_8));
            entry(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>".getBytes(StandardCharsets.UTF_8));
            entry(z, "word/document.xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" + body + "</w:body></w:document>").getBytes(StandardCharsets.UTF_8));
        }
        return o.toByteArray();
    }

    static byte[] zipImages(File dir, JSONArray pages, JSONObject opt, String base) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            for (int i = 0; i < pages.length(); i++) {
                Bitmap b = decorate(new File(dir, pages.getJSONObject(i).getString("f")), 2400, opt, i, pages.length());
                entry(z, base + " p" + (i + 1) + ".jpg", jpeg(b, 90));
            }
        }
        return o.toByteArray();
    }
}

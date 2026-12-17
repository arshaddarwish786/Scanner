package com.arshad.misal;

import android.graphics.*;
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
        Bitmap src = Exporter.load(new File(dir, a.getString("f")), 2800);
        String op = a.getString("op");
        if (op.equals("rotl") || op.equals("rotr")) {
            Matrix m = new Matrix();
            m.postRotate(op.equals("rotr") ? 90 : -90);
            return write(dir, Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true), 92);
        }
        Bitmap b = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(b);
        if (op.equals("sign")) {
            Bitmap s = BitmapFactory.decodeFile(new File(dir, "signature.png").getPath());
            if (s == null) throw new IOException("Draw your signature first");
            float w = b.getWidth() * 0.26f, h = w * s.getHeight() / s.getWidth();
            float x = (float) a.getDouble("x") * b.getWidth(), y = (float) a.getDouble("y") * b.getHeight();
            c.drawBitmap(s, null, new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), new Paint(Paint.FILTER_BITMAP_FLAG));
        } else {
            ColorMatrix cm = new ColorMatrix();
            if (op.equals("gray") || op.equals("bw")) cm.setSaturation(0);
            float gain = op.equals("bw") ? 2.6f : op.equals("light") ? 1.2f : op.equals("gray") ? 1.15f : 1f;
            float shift = op.equals("bw") ? -200f : op.equals("light") ? 14f : 0f;
            ColorMatrix k = new ColorMatrix(new float[]{gain,0,0,0,shift, 0,gain,0,0,shift, 0,0,gain,0,shift, 0,0,0,1,0});
            cm.postConcat(k);
            Paint p = new Paint();
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            c.drawBitmap(src, 0, 0, p);
        }
        return write(dir, b, 92);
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

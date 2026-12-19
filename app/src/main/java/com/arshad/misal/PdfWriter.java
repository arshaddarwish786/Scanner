package com.arshad.misal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Writes a PDF file object by object. With a password, every stream is encrypted. */
final class PdfWriter {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final Map<Integer, Integer> offsets = new TreeMap<>();
    private final PdfCrypt crypt;

    PdfWriter(String password) throws IOException, GeneralSecurityException {
        crypt = password == null || password.isEmpty() ? null : new PdfCrypt(password);
        put("%PDF-1.6\n");
    }

    private void put(String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }

    void obj(int id, String body) {
        offsets.put(id, out.size());
        put(id + " 0 obj\n" + body + "\nendobj\n");
    }

    void stream(int id, String dict, byte[] data) throws IOException {
        if (crypt != null) {
            try { data = crypt.encrypt(id, data); }
            catch (GeneralSecurityException e) { throw new IOException("Could not protect the PDF with a password"); }
        }
        offsets.put(id, out.size());
        put(id + " 0 obj\n<< " + dict + " /Length " + data.length + " >>\nstream\n");
        out.write(data, 0, data.length);
        put("\nendstream\nendobj\n");
    }

    /** objectCount is the highest object number used plus one. Object 1 must be the catalog. */
    byte[] finish(int objectCount) {
        int total = objectCount, enc = 0;
        if (crypt != null) { enc = total; obj(enc, crypt.encryptDictionary()); total++; }
        int xref = out.size();
        put("xref\n0 " + total + "\n0000000000 65535 f \n");
        for (int i = 1; i < total; i++) put(String.format(Locale.US, "%010d 00000 n \n", offsets.get(i)));
        put("trailer\n<< /Size " + total + " /Root 1 0 R" + (crypt != null ? " /Encrypt " + enc + " 0 R /ID " + crypt.idEntry() : "") + " >>\nstartxref\n" + xref + "\n%%EOF");
        return out.toByteArray();
    }
}

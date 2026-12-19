package com.arshad.misal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** PDF standard security handler, revision 4 (AES 128-bit). The password is needed to open the file. */
final class PdfCrypt {
    private static final byte[] PAD = {
        0x28, (byte) 0xBF, 0x4E, 0x5E, 0x4E, 0x75, (byte) 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, (byte) 0xFF, (byte) 0xFA, 0x01, 0x08,
        0x2E, 0x2E, 0x00, (byte) 0xB6, (byte) 0xD0, 0x68, 0x3E, (byte) 0x80, 0x2F, 0x0C, (byte) 0xA9, (byte) 0xFE, 0x64, 0x53, 0x69, 0x7A};
    private static final int PERMISSIONS = -4;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key, o, u, id = new byte[16];

    PdfCrypt(String password) throws IOException, GeneralSecurityException {
        RANDOM.nextBytes(id);
        byte[] pw = pad(password);
        MessageDigest md5 = MessageDigest.getInstance("MD5");

        // Owner entry (algorithm 3). The owner password is the same as the user password.
        byte[] h = md5.digest(pw);
        for (int i = 0; i < 50; i++) h = md5.digest(h);
        byte[] ok = Arrays.copyOf(h, 16);
        byte[] r = rc4(ok, pw);
        for (int i = 1; i <= 19; i++) r = rc4(xor(ok, i), r);
        o = r;

        // File key (algorithm 2).
        md5.reset();
        md5.update(pw);
        md5.update(o);
        md5.update(new byte[]{(byte) PERMISSIONS, (byte) (PERMISSIONS >> 8), (byte) (PERMISSIONS >> 16), (byte) (PERMISSIONS >> 24)});
        md5.update(id);
        h = md5.digest();
        for (int i = 0; i < 50; i++) h = md5.digest(Arrays.copyOf(h, 16));
        key = Arrays.copyOf(h, 16);

        // User entry (algorithm 5).
        md5.reset();
        md5.update(PAD);
        md5.update(id);
        r = rc4(key, md5.digest());
        for (int i = 1; i <= 19; i++) r = rc4(xor(key, i), r);
        u = Arrays.copyOf(r, 32);
    }

    private static byte[] pad(String s) throws IOException {
        byte[] raw = new byte[Math.min(32, s.length())];
        for (int i = 0; i < raw.length; i++) {
            char c = s.charAt(i);
            if (c > 255) throw new IOException("Use only letters and numbers for the PDF password");
            raw[i] = (byte) c;
        }
        byte[] out = new byte[32];
        System.arraycopy(raw, 0, out, 0, raw.length);
        System.arraycopy(PAD, 0, out, raw.length, 32 - raw.length);
        return out;
    }

    private static byte[] xor(byte[] k, int v) {
        byte[] x = new byte[k.length];
        for (int i = 0; i < k.length; i++) x[i] = (byte) (k[i] ^ v);
        return x;
    }

    private static byte[] rc4(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        for (int i = 0, j = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 255)) & 255;
            int t = s[i]; s[i] = s[j]; s[j] = t;
        }
        byte[] out = new byte[data.length];
        for (int n = 0, i = 0, j = 0; n < data.length; n++) {
            i = (i + 1) & 255;
            j = (j + s[i]) & 255;
            int t = s[i]; s[i] = s[j]; s[j] = t;
            out[n] = (byte) (data[n] ^ s[(s[i] + s[j]) & 255]);
        }
        return out;
    }

    /** Encrypts the data of one stream object. The result starts with a random 16 byte vector. */
    byte[] encrypt(int objectNumber, byte[] data) throws GeneralSecurityException {
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        md5.update(key);
        md5.update(new byte[]{(byte) objectNumber, (byte) (objectNumber >> 8), (byte) (objectNumber >> 16), 0, 0});
        md5.update("sAlT".getBytes(StandardCharsets.ISO_8859_1));
        byte[] k = Arrays.copyOf(md5.digest(), 16);
        byte[] iv = new byte[16];
        RANDOM.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"), new IvParameterSpec(iv));
        byte[] body = c.doFinal(data);
        byte[] out = new byte[16 + body.length];
        System.arraycopy(iv, 0, out, 0, 16);
        System.arraycopy(body, 0, out, 16, body.length);
        return out;
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    String encryptDictionary() {
        return "<< /Filter /Standard /V 4 /R 4 /Length 128 /P " + PERMISSIONS
                + " /CF << /StdCF << /AuthEvent /DocOpen /CFM /AESV2 /Length 16 >> >> /StmF /StdCF /StrF /StdCF"
                + " /O <" + hex(o) + "> /U <" + hex(u) + "> >>";
    }

    String idEntry() { return "[<" + hex(id) + "><" + hex(id) + ">]"; }
}

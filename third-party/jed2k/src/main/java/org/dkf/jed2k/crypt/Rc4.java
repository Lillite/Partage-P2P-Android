package org.dkf.jed2k.crypt;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * RC4 as eMule's protocol obfuscation uses it: key = MD5 of the key material, the first
 * 1024 bytes of keystream thrown away.
 */
public final class Rc4 {
    private final byte[] s = new byte[256];
    private int i = 0, j = 0;

    public Rc4(byte[] key) {
        for (int k = 0; k < 256; k++) s[k] = (byte) k;
        int jj = 0;
        for (int k = 0; k < 256; k++) {
            jj = (jj + (s[k] & 0xFF) + (key[k % key.length] & 0xFF)) & 0xFF;
            byte t = s[k]; s[k] = s[jj]; s[jj] = t;
        }
    }

    /** RC4 keyed with MD5(material), 1024 bytes discarded (eMule's obfuscation). */
    public static Rc4 emule(byte[] material) {
        Rc4 r = md5Keyed(material);
        r.skip(1024);
        return r;
    }

    /**
     * RC4 keyed with MD5(material), nothing discarded (eMule's UDP obfuscation). MD5 is imposed by
     * the eMule protocol (every client derives the same key): it only scrambles, it protects nothing.
     */
    public static Rc4 md5Keyed(byte[] material) {
        try {
            Rc4 r = new Rc4(MessageDigest.getInstance("MD5").digest(material));
            return r;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public void skip(int n) {
        for (int k = 0; k < n; k++) next();
    }

    private byte next() {
        i = (i + 1) & 0xFF;
        j = (j + (s[i] & 0xFF)) & 0xFF;
        byte t = s[i]; s[i] = s[j]; s[j] = t;
        return s[((s[i] & 0xFF) + (s[j] & 0xFF)) & 0xFF];
    }

    public void crypt(byte[] b, int off, int len) {
        for (int k = off; k < off + len; k++) b[k] ^= next();
    }

    /** Encrypts or decrypts bytes [from, to) of [b] in place (absolute indexes). */
    public void crypt(ByteBuffer b, int from, int to) {
        if (b.hasArray()) {
            crypt(b.array(), b.arrayOffset() + from, to - from);
        } else {
            for (int k = from; k < to; k++) b.put(k, (byte) (b.get(k) ^ next()));
        }
    }
}

package org.dkf.jed2k.crypt;

import java.security.MessageDigest;

/**
 * eMule's obfuscated client UDP (EncryptedDatagramSocket), ed2k case: clients that know we
 * support obfuscation answer our UDP packets encrypted with RC4, key = MD5(our user hash,
 * sender's IP, 91, two random bytes from the packet), no keystream discarded; then a magic
 * value, a padding length, the padding and the plain packet.
 */
public final class UdpObfuscation {
    public static final int MAGIC_UDP = 91;
    public static final int MAGIC_SYNC_CLIENT = 0x395F2EC1;
    private static final int HEADER = 8;

    private UdpObfuscation() {}

    /** True for a first byte that plain eD2k or Kad packets never start with. */
    public static boolean maybeEncrypted(byte first) {
        switch (first & 0xFF) {
            case 0xC5: case 0xE5: case 0xE4: case 0xA3: case 0xB2: case 0xD4:
                return false;
            default:
                return true;
        }
    }

    /**
     * Decrypts a client UDP packet sent to us; null when it is not one ([senderIp]: the four
     * bytes of the sender's IPv4 address, in order).
     */
    public static byte[] decryptClient(byte[] in, int len, byte[] ourUserHash, byte[] senderIp) {
        if (len <= HEADER || ourUserHash == null || ourUserHash.length != 16) return null;
        try {
            byte[] key = new byte[23];
            System.arraycopy(ourUserHash, 0, key, 0, 16);
            System.arraycopy(senderIp, 0, key, 16, 4);
            key[20] = (byte) MAGIC_UDP;
            key[21] = in[1];
            key[22] = in[2];
            Rc4 rc4 = new Rc4(MessageDigest.getInstance("MD5").digest(key));
            byte[] head = new byte[5];
            System.arraycopy(in, 3, head, 0, 5);
            rc4.crypt(head, 0, 5);
            int magic = (head[0] & 0xFF) | (head[1] & 0xFF) << 8 | (head[2] & 0xFF) << 16 | (head[3] & 0xFF) << 24;
            if (magic != MAGIC_SYNC_CLIENT) return null;
            int pad = head[4] & 0x0F; // eMule keeps the low four bits only
            int rest = len - HEADER;
            if (rest <= pad) return null;
            rc4.skip(pad);
            byte[] out = new byte[rest - pad];
            System.arraycopy(in, HEADER + pad, out, 0, out.length);
            rc4.crypt(out, 0, out.length);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Decrypts a Kad packet sent to us by eMule with our Kad id as key (EncryptedDatagramSocket,
     * case 0): key = MD5(our Kad id as sent on the wire, two random bytes from the packet); after
     * the padding come the receiver's and sender's verify keys (4 bytes each), then the packet.
     * Null when it is not one.
     */
    public static byte[] decryptKad(byte[] in, int len, byte[] ourKadIdWire) {
        if (ourKadIdWire == null || ourKadIdWire.length != 16) return null;
        byte[] key = new byte[18];
        System.arraycopy(ourKadIdWire, 0, key, 0, 16);
        return decryptKadWith(in, len, key);
    }

    /**
     * Same as [decryptKad] for a packet keyed with the verify key we gave that sender
     * (EncryptedDatagramSocket, case 2): key = MD5(verify key as a little-endian int, random bytes).
     */
    public static byte[] decryptKadVerifyKey(byte[] in, int len, int verifyKey) {
        byte[] key = new byte[6];
        key[0] = (byte) verifyKey;
        key[1] = (byte) (verifyKey >>> 8);
        key[2] = (byte) (verifyKey >>> 16);
        key[3] = (byte) (verifyKey >>> 24);
        return decryptKadWith(in, len, key);
    }

    private static byte[] decryptKadWith(byte[] in, int len, byte[] key) {
        if (len <= HEADER + 8) return null;
        try {
            key[key.length - 2] = in[1];
            key[key.length - 1] = in[2];
            Rc4 rc4 = new Rc4(MessageDigest.getInstance("MD5").digest(key));
            byte[] head = new byte[5];
            System.arraycopy(in, 3, head, 0, 5);
            rc4.crypt(head, 0, 5);
            int magic = (head[0] & 0xFF) | (head[1] & 0xFF) << 8 | (head[2] & 0xFF) << 16 | (head[3] & 0xFF) << 24;
            if (magic != MAGIC_SYNC_CLIENT) return null;
            int pad = head[4] & 0x0F;
            int rest = len - HEADER - pad - 8;
            if (rest <= 0) return null;
            rc4.skip(pad + 8); // the verify keys: we do not use them (we answer in plain)
            byte[] out = new byte[rest];
            System.arraycopy(in, HEADER + pad + 8, out, 0, rest);
            rc4.crypt(out, 0, rest);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Encrypts a Kad packet the way eMule does with the receiver's Kad id ([theirKadIdWire]). */
    public static byte[] encryptKad(byte[] plain, byte[] theirKadIdWire, java.util.Random rnd) {
        try {
            byte[] key = new byte[18];
            System.arraycopy(theirKadIdWire, 0, key, 0, 16);
            byte r1 = (byte) rnd.nextInt(256), r2 = (byte) rnd.nextInt(256);
            key[16] = r1;
            key[17] = r2;
            Rc4 rc4 = new Rc4(MessageDigest.getInstance("MD5").digest(key));
            byte[] out = new byte[HEADER + 8 + plain.length];
            byte marker;
            do {
                marker = (byte) (rnd.nextInt(256) & 0xFC); // Kad marker bits 00: Kad id key
            } while (!maybeEncrypted(marker));
            out[0] = marker;
            out[1] = r1;
            out[2] = r2;
            out[3] = (byte) MAGIC_SYNC_CLIENT;
            out[4] = (byte) (MAGIC_SYNC_CLIENT >>> 8);
            out[5] = (byte) (MAGIC_SYNC_CLIENT >>> 16);
            out[6] = (byte) (MAGIC_SYNC_CLIENT >>> 24);
            out[7] = 0; // no padding; verify keys 0 (none)
            System.arraycopy(plain, 0, out, HEADER + 8, plain.length);
            rc4.crypt(out, 3, out.length - 3);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Encrypts [plain] for a client whose user hash is [theirHash]; [ourIp] as they see us. */
    public static byte[] encryptClient(byte[] plain, byte[] theirHash, byte[] ourIp, java.util.Random rnd) {
        try {
            byte[] key = new byte[23];
            System.arraycopy(theirHash, 0, key, 0, 16);
            System.arraycopy(ourIp, 0, key, 16, 4);
            key[20] = (byte) MAGIC_UDP;
            byte r1 = (byte) rnd.nextInt(256), r2 = (byte) rnd.nextInt(256);
            key[21] = r1;
            key[22] = r2;
            Rc4 rc4 = new Rc4(MessageDigest.getInstance("MD5").digest(key));
            byte[] out = new byte[HEADER + plain.length];
            byte marker;
            do {
                // ed2k marker bits (01) and never a byte a plain packet starts with
                marker = (byte) ((rnd.nextInt(256) & 0xFC) | 0x01);
            } while (!maybeEncrypted(marker));
            out[0] = marker;
            out[1] = r1;
            out[2] = r2;
            out[3] = (byte) MAGIC_SYNC_CLIENT;
            out[4] = (byte) (MAGIC_SYNC_CLIENT >>> 8);
            out[5] = (byte) (MAGIC_SYNC_CLIENT >>> 16);
            out[6] = (byte) (MAGIC_SYNC_CLIENT >>> 24);
            out[7] = 0; // no padding
            System.arraycopy(plain, 0, out, HEADER, plain.length);
            rc4.crypt(out, 3, out.length - 3);
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}

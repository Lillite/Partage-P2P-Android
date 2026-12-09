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
            int pad = head[4] & 0xFF;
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

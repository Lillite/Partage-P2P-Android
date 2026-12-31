package org.dkf.jed2k.crypt;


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
    /** Bytes the Kad obfuscation adds to a packet: the header and both verify keys (no padding). */
    public static final int KAD_OVERHEAD = HEADER + 8;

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
            Rc4 rc4 = Rc4.md5Keyed(key);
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
     * A Kad packet decrypted: the plain packet and the two verify keys eMule puts in front of it
     * (EncryptedDatagramSocket: the key the sender believes we gave it, and its own key for us).
     */
    public static final class KadPlain {
        public final byte[] packet;
        /** The verify key the sender holds for us (0: none); valid when it is ours for its IP. */
        public final int receiverKey;
        /** The sender's verify key for our IP (0: none): we answer with it as receiver key. */
        public final int senderKey;
        /** Keyed with our verify key (marker form 2) rather than our Kad id. */
        public final boolean byReceiverKey;

        KadPlain(byte[] packet, int receiverKey, int senderKey, boolean byReceiverKey) {
            this.packet = packet;
            this.receiverKey = receiverKey;
            this.senderKey = senderKey;
            this.byReceiverKey = byReceiverKey;
        }
    }

    /**
     * Decrypts a Kad packet sent to us by eMule with our Kad id as key (EncryptedDatagramSocket,
     * case 0): key = MD5(our Kad id as sent on the wire, two random bytes from the packet); after
     * the padding come the receiver's and sender's verify keys (4 bytes each), then the packet.
     * Null when it is not one.
     */
    public static byte[] decryptKad(byte[] in, int len, byte[] ourKadIdWire) {
        KadPlain p = decryptKadKeys(in, len, ourKadIdWire);
        return p == null ? null : p.packet;
    }

    /** [decryptKad] with the verify keys read back. */
    public static KadPlain decryptKadKeys(byte[] in, int len, byte[] ourKadIdWire) {
        if (ourKadIdWire == null || ourKadIdWire.length != 16) return null;
        byte[] key = new byte[18];
        System.arraycopy(ourKadIdWire, 0, key, 0, 16);
        return decryptKadWith(in, len, key, false);
    }

    /**
     * Same as [decryptKad] for a packet keyed with the verify key we gave that sender
     * (EncryptedDatagramSocket, case 2): key = MD5(verify key as a little-endian int, random bytes).
     */
    public static byte[] decryptKadVerifyKey(byte[] in, int len, int verifyKey) {
        KadPlain p = decryptKadVerifyKeyKeys(in, len, verifyKey);
        return p == null ? null : p.packet;
    }

    /** [decryptKadVerifyKey] with the verify keys read back. */
    public static KadPlain decryptKadVerifyKeyKeys(byte[] in, int len, int verifyKey) {
        if (verifyKey == 0) return null;
        byte[] key = new byte[6];
        putLe(key, 0, verifyKey);
        return decryptKadWith(in, len, key, true);
    }

    private static KadPlain decryptKadWith(byte[] in, int len, byte[] key, boolean byReceiverKey) {
        if (len <= HEADER + 8) return null;
        try {
            key[key.length - 2] = in[1];
            key[key.length - 1] = in[2];
            Rc4 rc4 = Rc4.md5Keyed(key);
            byte[] head = new byte[5];
            System.arraycopy(in, 3, head, 0, 5);
            rc4.crypt(head, 0, 5);
            if (getLe(head, 0) != MAGIC_SYNC_CLIENT) return null;
            int pad = head[4] & 0x0F;
            int rest = len - HEADER - pad - 8;
            if (rest <= 0) return null;
            rc4.skip(pad);
            byte[] keys = new byte[8];
            System.arraycopy(in, HEADER + pad, keys, 0, 8);
            rc4.crypt(keys, 0, 8);
            byte[] out = new byte[rest];
            System.arraycopy(in, HEADER + pad + 8, out, 0, rest);
            rc4.crypt(out, 0, rest);
            return new KadPlain(out, getLe(keys, 0), getLe(keys, 4), byReceiverKey);
        } catch (Exception e) {
            return null;
        }
    }

    /** Encrypts a Kad packet the way eMule does with the receiver's Kad id ([theirKadIdWire]), no verify keys. */
    public static byte[] encryptKad(byte[] plain, byte[] theirKadIdWire, java.util.Random rnd) {
        return encryptKad(plain, theirKadIdWire, 0, 0, rnd);
    }

    /**
     * eMule's EncryptSendClient for Kad: keyed with the receiver's Kad id when it is given and not
     * zero, else with [receiverKey] (the verify key it gave us; marker bit 1 set); then both verify
     * keys before the packet. Null when there is no key at all (send it plain).
     */
    public static byte[] encryptKad(byte[] plain, byte[] theirKadIdWire, int receiverKey, int senderKey, java.util.Random rnd) {
        try {
            boolean noId = theirKadIdWire == null || theirKadIdWire.length != 16 || allZeros(theirKadIdWire);
            byte[] key;
            int markerBits;
            if (noId && receiverKey != 0) {
                key = new byte[6];
                putLe(key, 0, receiverKey);
                markerBits = 0x02;
            } else if (!noId) {
                key = new byte[18];
                System.arraycopy(theirKadIdWire, 0, key, 0, 16);
                markerBits = 0x00;
            } else {
                return null;
            }
            byte r1 = (byte) rnd.nextInt(256), r2 = (byte) rnd.nextInt(256);
            key[key.length - 2] = r1;
            key[key.length - 1] = r2;
            Rc4 rc4 = Rc4.md5Keyed(key);
            byte[] out = new byte[HEADER + 8 + plain.length];
            byte marker;
            do {
                marker = (byte) ((rnd.nextInt(256) & 0xFC) | markerBits); // Kad: bit 0 clear, bit 1 the key kind
            } while (!maybeEncrypted(marker));
            out[0] = marker;
            out[1] = r1;
            out[2] = r2;
            putLe(out, 3, MAGIC_SYNC_CLIENT);
            out[7] = 0; // no padding (eMule's CRYPT_HEADER_PADDING is 0)
            putLe(out, 8, receiverKey);
            putLe(out, 12, senderKey);
            System.arraycopy(plain, 0, out, HEADER + 8, plain.length);
            rc4.crypt(out, 3, out.length - 3);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Our verify key for [ip] (an Endpoint IP: first octet in the low byte, i.e. eMule's
     * sin_addr.s_addr), from our persistent [secret]. Only we ever compute it: the other client
     * keeps it as an opaque 32-bit value and sends it back (eMule's nReceiverVerifyKey), so the
     * derivation is ours to choose. eMule uses MD5 (CPrefs::GetUDPVerifyKey); we use
     * HMAC-SHA-256 keyed with the secret over the little-endian IP, its first 32-bit word
     * modulo 0xFFFFFFFE, plus 1 (never 0, as eMule). Stable per IP across restarts.
     */
    public static int verifyKey(int secret, int ip) {
        byte[] key = new byte[4];
        putLe(key, 0, secret);
        byte[] msg = new byte[4];
        putLe(msg, 0, ip);
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            byte[] h = mac.doFinal(msg);
            return Integer.remainderUnsigned(getLe(h, 0), 0xFFFFFFFE) + 1;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean allZeros(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static int getLe(byte[] b, int off) {
        return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8 | (b[off + 2] & 0xFF) << 16 | (b[off + 3] & 0xFF) << 24;
    }

    private static void putLe(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    /** eMule's server UDP obfuscation (EncryptedDatagramSocket): sync magic, and the key's direction byte. */
    public static final int MAGIC_SYNC_SERVER = 0x13EF24D5;
    private static final byte MAGIC_TO_SERVER = 0x6B;
    private static final byte MAGIC_FROM_SERVER = (byte) 0xA5;

    private static byte[] serverKey(int udpKey, byte direction, byte r1, byte r2) {
        byte[] key = new byte[7];
        putLe(key, 0, udpKey);
        key[4] = direction;
        key[5] = r1;
        key[6] = r2;
        return key;
    }

    /** Encrypts [plain] for a server that gave us [udpKey] (its status answer). Null without a key. */
    public static byte[] encryptToServer(byte[] plain, int udpKey, java.util.Random rnd) {
        return encryptServerWay(plain, udpKey, MAGIC_TO_SERVER, rnd);
    }

    /** What a server sends ([encryptToServer]'s other direction): for tests and simulated servers. */
    public static byte[] encryptFromServer(byte[] plain, int udpKey, java.util.Random rnd) {
        return encryptServerWay(plain, udpKey, MAGIC_FROM_SERVER, rnd);
    }

    private static byte[] encryptServerWay(byte[] plain, int udpKey, byte direction, java.util.Random rnd) {
        if (udpKey == 0) return null;
        try {
            byte r1 = (byte) rnd.nextInt(256), r2 = (byte) rnd.nextInt(256);
            Rc4 rc4 = Rc4.md5Keyed(serverKey(udpKey, direction, r1, r2));
            byte[] out = new byte[HEADER + plain.length];
            byte marker;
            do {
                marker = (byte) rnd.nextInt(256);
            } while (marker == (byte) 0xE3 || !maybeEncrypted(marker));
            out[0] = marker;
            out[1] = r1;
            out[2] = r2;
            putLe(out, 3, MAGIC_SYNC_SERVER);
            out[7] = 0; // no padding
            System.arraycopy(plain, 0, out, HEADER, plain.length);
            rc4.crypt(out, 3, out.length - 3);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** Decrypts what a server sent us, keyed with [udpKey] (or the challenge of an obfuscated ping); null when it does not fit. */
    public static byte[] decryptFromServer(byte[] in, int len, int udpKey) {
        return decryptServerWay(in, len, udpKey, MAGIC_FROM_SERVER);
    }

    /** The server's side of [encryptToServer], for simulated servers. */
    public static byte[] decryptToServer(byte[] in, int len, int udpKey) {
        return decryptServerWay(in, len, udpKey, MAGIC_TO_SERVER);
    }

    private static byte[] decryptServerWay(byte[] in, int len, int udpKey, byte direction) {
        if (udpKey == 0 || len <= HEADER || in[0] == (byte) 0xE3) return null;
        try {
            Rc4 rc4 = Rc4.md5Keyed(serverKey(udpKey, direction, in[1], in[2]));
            byte[] head = new byte[5];
            System.arraycopy(in, 3, head, 0, 5);
            rc4.crypt(head, 0, 5);
            if (getLe(head, 0) != MAGIC_SYNC_SERVER) return null;
            int pad = head[4] & 0x0F;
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
            Rc4 rc4 = Rc4.md5Keyed(key);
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

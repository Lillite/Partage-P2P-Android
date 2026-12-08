package org.dkf.jed2k.crypt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;

/**
 * eMule's client-to-client protocol obfuscation handshake (see aMule's
 * EncryptedStreamSocket.cpp). Pure state machine: the connection feeds it the bytes it
 * reads and sends what it returns; once {@link #done()} the two ciphers carry the stream.
 *
 * Outgoing (we are A, the remote is B with user hash H):
 *   send  = MD5(H | 34 | R), receive = MD5(H | 203 | R), R = our random key part.
 *   A: marker(clear) R(clear) [magic 4][methods 1][preferred 1][padlen 1][padding]
 *   B: [magic 4][method 1][padlen 1][padding]
 * Incoming: the same with our own user hash and the roles swapped.
 */
public final class Obfuscation {
    public static final int MAGIC_SYNC = 0x835E6FC4;
    private static final byte MAGIC_REQUESTER = 34;
    private static final byte MAGIC_SERVER = (byte) 203;
    private static final byte METHOD_OBFUSCATION = 0;
    private static final SecureRandom RANDOM = new SecureRandom();

    private enum State { A_WAIT_MAGIC, A_WAIT_METHOD, A_WAIT_PADDING, B_WAIT_KEYPART, B_WAIT_MAGIC, B_WAIT_METHODS, B_WAIT_PADDING, DONE, FAILED }

    private State state;
    private final byte[] hash;
    public Rc4 send;
    public Rc4 receive;
    private final byte[] pending = new byte[512];
    private int have = 0;
    private int want;
    private final int maxPadding;

    private Obfuscation(State s, byte[] hash, int want, int maxPadding) {
        this.state = s;
        this.hash = hash;
        this.want = want;
        this.maxPadding = maxPadding;
    }

    /** Incoming connection whose first byte was not a protocol marker; [ourHash] is our user hash. */
    public static Obfuscation incoming(byte[] ourHash, int maxPadding) {
        return new Obfuscation(State.B_WAIT_KEYPART, ourHash.clone(), 4, maxPadding);
    }

    /** Outgoing connection to a client with user hash [theirHash]; {@link #request()} gives the first bytes to send. */
    public static Obfuscation outgoing(byte[] theirHash, int maxPadding) {
        return new Obfuscation(State.A_WAIT_MAGIC, theirHash.clone(), 4, maxPadding);
    }

    private static byte[] keyMaterial(byte[] hash, byte magic, int keyPart) {
        ByteBuffer b = ByteBuffer.allocate(21).order(ByteOrder.LITTLE_ENDIAN);
        b.put(hash, 0, 16).put(magic).putInt(keyPart);
        return b.array();
    }

    /** First byte that is none of the eD2k protocol markers. */
    private static byte marker() {
        while (true) {
            int v = RANDOM.nextInt(256);
            if (v != 0xE3 && v != 0xC5 && v != 0xD4 && v != 0xC6 && v != 0xE4 && v != 0xE5 && v != 0xA3 && v != 0xB2) return (byte) v;
        }
    }

    private byte[] padding() {
        int n = maxPadding <= 0 ? 0 : RANDOM.nextInt(maxPadding + 1);
        byte[] p = new byte[n];
        RANDOM.nextBytes(p);
        return p;
    }

    /** Outgoing: what to send right after connecting (only valid once, before anything is read). */
    public byte[] request() {
        int keyPart = RANDOM.nextInt();
        send = Rc4.emule(keyMaterial(hash, MAGIC_REQUESTER, keyPart));
        receive = Rc4.emule(keyMaterial(hash, MAGIC_SERVER, keyPart));
        byte[] pad = padding();
        ByteBuffer clear = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).put(marker()).putInt(keyPart);
        ByteBuffer enc = ByteBuffer.allocate(7 + pad.length).order(ByteOrder.LITTLE_ENDIAN);
        enc.putInt(MAGIC_SYNC).put(METHOD_OBFUSCATION).put(METHOD_OBFUSCATION).put((byte) pad.length).put(pad);
        byte[] e = enc.array();
        send.crypt(e, 0, e.length);
        byte[] out = new byte[5 + e.length];
        System.arraycopy(clear.array(), 0, out, 0, 5);
        System.arraycopy(e, 0, out, 5, e.length);
        return out;
    }

    public boolean done() { return state == State.DONE; }
    public boolean failed() { return state == State.FAILED; }

    /** How many more bytes the handshake needs now (read no more than that: the rest is payload). */
    public int wanted() { return want - have; }

    /**
     * Feeds handshake bytes (at most {@link #wanted()}). Returns bytes to send back
     * (incoming side, once the request is complete), or null.
     */
    public byte[] feed(byte[] b, int off, int len) {
        System.arraycopy(b, off, pending, have, len);
        have += len;
        byte[] reply = null;
        while (have == want && state != State.DONE && state != State.FAILED) {
            if (state != State.B_WAIT_KEYPART) receive.crypt(pending, 0, have);
            ByteBuffer p = ByteBuffer.wrap(pending, 0, have).order(ByteOrder.LITTLE_ENDIAN);
            switch (state) {
                case B_WAIT_KEYPART: {
                    int keyPart = p.getInt();
                    receive = Rc4.emule(keyMaterial(hash, MAGIC_REQUESTER, keyPart));
                    send = Rc4.emule(keyMaterial(hash, MAGIC_SERVER, keyPart));
                    next(State.B_WAIT_MAGIC, 4);
                    break;
                }
                case B_WAIT_MAGIC:
                case A_WAIT_MAGIC:
                    if (p.getInt() != MAGIC_SYNC) { state = State.FAILED; break; }
                    next(state == State.A_WAIT_MAGIC ? State.A_WAIT_METHOD : State.B_WAIT_METHODS, state == State.A_WAIT_MAGIC ? 2 : 3);
                    break;
                case B_WAIT_METHODS: {
                    p.get(); p.get(); // supported, preferred: obfuscation is the only method
                    int pad = p.get() & 0xFF;
                    if (pad > 0) { next(State.B_WAIT_PADDING, pad); break; }
                    reply = answer();
                    break;
                }
                case B_WAIT_PADDING:
                    reply = answer();
                    break;
                case A_WAIT_METHOD: {
                    p.get(); // selected method
                    int pad = p.get() & 0xFF;
                    if (pad > 0) next(State.A_WAIT_PADDING, pad); else state = State.DONE;
                    break;
                }
                case A_WAIT_PADDING:
                    state = State.DONE;
                    break;
                default:
                    break;
            }
        }
        return reply;
    }

    private void next(State s, int n) {
        state = s;
        have = 0;
        want = n;
    }

    private byte[] answer() {
        byte[] pad = padding();
        ByteBuffer b = ByteBuffer.allocate(6 + pad.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MAGIC_SYNC).put(METHOD_OBFUSCATION).put((byte) pad.length).put(pad);
        byte[] out = b.array();
        send.crypt(out, 0, out.length);
        state = State.DONE;
        have = 0; want = 0;
        return out;
    }
}

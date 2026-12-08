package org.dkf.jed2k.protocol;

import org.dkf.jed2k.exception.JED2KException;

import java.nio.ByteBuffer;

/**
 * A packet with no class registered (secure identification, AICH, source exchange…):
 * its bytes are handed to the connection, which passes them to the application.
 */
public final class UnknownPacket implements Serializable, Dispatchable {
    public final byte protocol;
    public final byte opcode;
    private final int size;
    public byte[] payload;

    UnknownPacket(byte protocol, byte opcode, int size) {
        this.protocol = protocol;
        this.opcode = opcode;
        this.size = Math.max(size, 0);
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        payload = new byte[Math.min(size, src.remaining())];
        src.get(payload);
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        throw new UnsupportedOperationException("incoming only");
    }

    @Override
    public int bytesCount() {
        return size;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onUnknownPacket(this);
    }

    @Override
    public String toString() {
        return String.format("UnknownPacket {%02X:%02X} %d bytes", protocol, opcode, size);
    }
}

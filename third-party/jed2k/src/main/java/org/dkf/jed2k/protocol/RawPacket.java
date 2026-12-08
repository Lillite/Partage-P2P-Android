package org.dkf.jed2k.protocol;

import org.dkf.jed2k.exception.JED2KException;

import java.nio.ByteBuffer;

/**
 * A packet built byte by byte (upload data, queue rank, offered files…): its protocol
 * byte and opcode travel with it, so it needs no class registered in a PacketCombiner.
 */
public final class RawPacket implements Serializable {
    public final PacketKey key;
    private final byte[] payload;

    public RawPacket(final byte protocol, final byte opcode, final byte[] payload) {
        this.key = new PacketKey(protocol, opcode);
        this.payload = payload;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        throw new UnsupportedOperationException("outgoing only");
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return dst.put(payload);
    }

    @Override
    public int bytesCount() {
        return payload.length;
    }

    @Override
    public String toString() {
        return "RawPacket " + key + " " + payload.length + " bytes";
    }
}

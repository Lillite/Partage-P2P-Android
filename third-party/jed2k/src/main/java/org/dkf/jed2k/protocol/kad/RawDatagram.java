package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.ByteBuffer;

/** A UDP packet written as is (eMule client UDP, protocol 0xC5, sent from the Kad socket). */
public class RawDatagram implements Serializable {
    private final byte[] data;

    public RawDatagram(byte protocol, byte opcode, byte[] payload) {
        data = new byte[2 + payload.length];
        data[0] = protocol;
        data[1] = opcode;
        System.arraycopy(payload, 0, data, 2, payload.length);
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException { throw new JED2KException(org.dkf.jed2k.exception.ErrorCode.INTERNAL_ERROR); }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException { return dst.put(data); }

    @Override
    public int bytesCount() { return data.length; }
}

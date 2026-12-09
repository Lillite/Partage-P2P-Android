package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.ByteBuffer;

/**
 * OP_CALLBACK_FAIL: empty from classic servers; ed2k-server and eNode-go add the target LowID and
 * a reason (5 bytes) when they refuse a callback.
 */
public class CallbackRequestFailed extends org.dkf.jed2k.protocol.SoftSerializable {
    public int target = 0;
    public int reason = 0;

    @Override
    public ByteBuffer get(ByteBuffer src, int limit) throws JED2KException {
        if (limit >= 5 && src.remaining() >= 5) {
            target = src.getInt();
            reason = src.get() & 0xFF;
            limit -= 5;
        }
        if (limit > 0) src.position(src.position() + Math.min(limit, src.remaining()));
        return src;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return dst;
    }

    @Override
    public int bytesCount() {
        return 0;
    }
}

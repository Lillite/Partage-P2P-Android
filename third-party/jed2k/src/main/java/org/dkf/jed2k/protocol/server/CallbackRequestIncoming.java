package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.SoftSerializable;

import java.nio.ByteBuffer;

/**
 * OP_CALLBACKREQUESTED: <IP 4><PORT 2>[<crypt options 1><user hash 16>] (the last two from
 * servers that know obfuscation, eMule's ServerSocket.cpp reads them from 23 bytes on).
 */
public class CallbackRequestIncoming extends SoftSerializable {
    public Endpoint point = new Endpoint();
    public int cryptOptions = 0;
    public byte[] userHash = null;

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return point.get(src);
    }

    @Override
    public ByteBuffer get(ByteBuffer src, int limit) throws JED2KException {
        point.get(src);
        int left = limit - point.bytesCount();
        if (left >= 17 && src.remaining() >= 17) {
            cryptOptions = src.get() & 0xFF;
            userHash = new byte[16];
            src.get(userHash);
            left -= 17;
        }
        if (left > 0) src.position(src.position() + Math.min(left, src.remaining()));
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        point.put(dst);
        if (userHash != null) dst.put((byte) cryptOptions).put(userHash);
        return dst;
    }

    @Override
    public int bytesCount() {
        return point.bytesCount() + (userHash != null ? 17 : 0);
    }
}

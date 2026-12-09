package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * OP_FOUNDSOURCES_OBFU (0x44): HASH 16, count 1, then per source ID 4, PORT 2,
 * crypt options 1 (0x01 supported, 0x02 requested, 0x04 required, 0x80 user hash follows)
 * and the user hash when flagged.
 */
public class FoundFileSourcesObfu implements Serializable, Dispatchable {
    public static final class Source {
        public final Endpoint endpoint;
        public final int cryptOptions;
        public final byte[] userHash;

        Source(Endpoint e, int c, byte[] h) { endpoint = e; cryptOptions = c; userHash = h; }
    }

    public Hash hash = new Hash();
    public final List<Source> sources = new ArrayList<>();
    /** IPv6 records (ClientID 0xFFFFFFFF, the 16 address bytes after the obfuscation fields). */
    public final List<Ipv6Source> ipv6 = new ArrayList<>();

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        try {
            hash.get(src);
            int n = src.get() & 0xFF;
            for (int i = 0; i < n; i++) {
                Endpoint e = new Endpoint();
                e.get(src);
                int crypt = src.get() & 0xFF;
                byte[] h = null;
                if ((crypt & 0x80) != 0) {
                    h = new byte[16];
                    src.get(h);
                }
                if (e.getIP() == Ipv6Source.SENTINEL) {
                    byte[] a = new byte[16];
                    src.get(a);
                    ipv6.add(new Ipv6Source(a, e.getPort(), crypt, h));
                    continue;
                }
                sources.add(new Source(e, crypt, h));
            }
            return src;
        } catch (BufferUnderflowException e) {
            // a short read ends the block: what was read stays, nothing after it is guessed
            if (sources.isEmpty() && ipv6.isEmpty()) throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
            return src;
        }
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        throw new UnsupportedOperationException("incoming only");
    }

    @Override
    public int bytesCount() {
        int n = hash.bytesCount() + 1;
        for (Source s : sources) n += 7 + (s.userHash != null ? 16 : 0);
        return n;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onFoundFileSourcesObfu(this);
    }
}

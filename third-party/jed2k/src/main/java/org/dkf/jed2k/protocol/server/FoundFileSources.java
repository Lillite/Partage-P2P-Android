package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.*;

import java.nio.ByteBuffer;

public class FoundFileSources implements Serializable, Dispatchable {
    public Hash hash = new Hash();
    public Container<UInt8, Endpoint> sources = Container.makeByte(Endpoint.class);
    /** IPv6 records (ClientID 0xFFFFFFFF + 16 bytes), kept apart: they are dialled directly. */
    public final java.util.List<Ipv6Source> ipv6 = new java.util.ArrayList<>();

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        hash.get(src);
        try {
            int n = src.get() & 0xFF;
            for (int i = 0; i < n; i++) {
                Endpoint e = new Endpoint();
                e.get(src);
                if (e.getIP() == Ipv6Source.SENTINEL) {
                    // the 16 bytes must be consumed, or every record after this one is misread
                    byte[] a = new byte[16];
                    src.get(a);
                    ipv6.add(new Ipv6Source(a, e.getPort(), 0, null));
                } else {
                    sources.add(e);
                }
            }
        } catch (java.nio.BufferUnderflowException | JED2KException e) {
            // a short read ends the block: what was read stays, nothing after it is guessed
            if (sources.isEmpty() && ipv6.isEmpty()) throw new JED2KException(org.dkf.jed2k.exception.ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
        }
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return sources.put(hash.put(dst));
    }

    @Override
    public int bytesCount() {
        return hash.bytesCount() + sources.bytesCount();
    }


    @Override
    public String toString() {
        return hash + " = " + sources;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onFoundFileSources(this);
    }
}

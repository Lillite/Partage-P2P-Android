package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.ByteBuffer;

/**
 * OP_HASHSETREQUEST2 (OP_EMULEPROT 0xB1): &lt;FileIdentifier&gt;&lt;uint8 options&gt;, bit 0 the MD4 part
 * hashes, bit 1 the AICH part hashes. A request we cannot read is kept with [valid] false and
 * ignored: never a reason to drop the client, which may download something else from us.
 */
public class HashSetRequest2 implements Serializable, Dispatchable {
    public static final int MD4 = 0x01;
    public static final int AICH = 0x02;

    public final FileIdentifier id;
    public int options;
    /** Incoming: false when the identifier was unreadable (mandatory option we do not know…). */
    public boolean valid = true;

    public HashSetRequest2() {
        id = new FileIdentifier();
    }

    public HashSetRequest2(FileIdentifier id, int options) {
        this.id = id;
        this.options = options & 0xFF;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        try {
            id.get(src);
            options = src.get() & 0xFF;
        } catch (JED2KException | RuntimeException e) {
            valid = false;
        }
        // nothing else is defined after the options
        src.position(src.limit());
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        id.put(dst);
        return dst.put((byte) options);
    }

    @Override
    public int bytesCount() {
        return id.bytesCount() + 1;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onClientHashSetRequest2(this);
    }

    @Override
    public String toString() {
        return "HashSetRequest2(" + id + ", " + options + ")";
    }
}

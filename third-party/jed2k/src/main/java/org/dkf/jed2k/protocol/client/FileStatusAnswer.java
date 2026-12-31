package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.*;

import java.nio.ByteBuffer;

public class FileStatusAnswer implements Serializable, Dispatchable {
    public final Hash hash = new Hash();
    public final BitField bitfield = new BitField();

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return bitfield.getEd2k(hash.get(src));
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return bitfield.putEd2k(hash.put(dst), bitfield.size());
    }

    @Override
    public int bytesCount() {
        return hash.bytesCount() + bitfield.bytesCount();
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
       dispatcher.onClientFileStatusAnswer(this);
    }
}

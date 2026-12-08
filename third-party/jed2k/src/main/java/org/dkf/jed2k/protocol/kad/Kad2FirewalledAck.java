package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.ByteBuffer;

/** KADEMLIA_FIREWALLED_ACK_RES (empty): the node we asked reached our TCP port. */
public class Kad2FirewalledAck implements Serializable {
    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException { return src; }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException { return dst; }

    @Override
    public int bytesCount() { return 0; }

    @Override
    public String toString() { return "Kad2FirewalledAck"; }
}

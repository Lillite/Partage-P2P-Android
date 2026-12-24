package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Container;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.UInt8;
import org.dkf.jed2k.protocol.tag.Tag;

import java.nio.ByteBuffer;

/**
 * KADEMLIA2_HELLO_RES_ACK (0x22, Kad 8): {@code <sender's Kad ID 16><tag count 1><tags>}, eMule
 * sends no tag. The third packet of the hello handshake: it answers a KADEMLIA2_HELLO_RES that
 * asked for it (TAG_KADMISCOPTIONS bit 2) and is sent keyed with the verify key that HELLO_RES gave,
 * which proves the sender's IP to the one who asked.
 */
public class Kad2HelloResAck implements Serializable {
    private KadId kid = new KadId();
    private final Container<UInt8, Tag> info = Container.makeByte(Tag.class);

    public Kad2HelloResAck() {
    }

    public Kad2HelloResAck(final KadId kid) {
        this.kid = kid;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return info.get(kid.get(src));
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return info.put(kid.put(dst));
    }

    @Override
    public int bytesCount() {
        return kid.bytesCount() + info.bytesCount();
    }

    public KadId getKid() {
        return kid;
    }

    public Container<UInt8, Tag> getInfo() {
        return info;
    }

    @Override
    public String toString() {
        return "Kad2HelloResAck(kid=" + kid + ")";
    }
}

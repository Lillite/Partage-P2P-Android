package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.UInt16;
import org.dkf.jed2k.protocol.Unsigned;

import java.nio.ByteBuffer;

/**
 * KADEMLIA_FINDBUDDY_REQ (0x51) and, with the same layout, KADEMLIA_FINDBUDDY_RES (0x5A):
 * buddy ID (the firewalled client's Kad ID inverted), user hash, TCP port, connect options
 * (optional, eMule 0.49+).
 */
public class Kad2FindBuddyReq implements Serializable {
    private KadId buddyId = new KadId();
    private KadId userId = new KadId();
    private UInt16 tcpPort = Unsigned.uint16();
    private int options = -1;

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        userId.get(buddyId.get(src));
        tcpPort.get(src);
        options = src.hasRemaining() ? src.get() & 0xFF : -1;
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        tcpPort.put(userId.put(buddyId.put(dst)));
        if (options >= 0) dst.put((byte) options);
        return dst;
    }

    @Override
    public int bytesCount() {
        return 16 + 16 + 2 + (options >= 0 ? 1 : 0);
    }

    public KadId getBuddyId() { return buddyId; }
    public void setBuddyId(KadId id) { buddyId = id; }
    public KadId getUserId() { return userId; }
    public void setUserId(KadId id) { userId = id; }
    public int getTcpPort() { return tcpPort.intValue(); }
    public void setTcpPort(int p) { tcpPort.assign(p); }
    /** -1 when absent. */
    public int getOptions() { return options; }
    public void setOptions(int o) { options = o; }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "(buddy=" + buddyId + ", user=" + userId + ", tcp=" + tcpPort.intValue() + ", options=" + options + ")";
    }
}

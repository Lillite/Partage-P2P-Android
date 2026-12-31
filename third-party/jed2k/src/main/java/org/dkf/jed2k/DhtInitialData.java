package org.dkf.jed2k;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.NodeEntry;
import org.dkf.jed2k.protocol.Container;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.UInt32;
import org.dkf.jed2k.protocol.kad.KadId;

import java.nio.ByteBuffer;

/**
 * Created by inkpot on 18.12.2016.
 */
public class DhtInitialData implements Serializable {
    private KadId target = new KadId();
    private Container<UInt32, NodeEntry> entries = Container.makeInt(NodeEntry.class);
    /**
     * RS-44: the secret of our Kad UDP verify keys (eMule's KadUDPKey), after the contacts; 0 when
     * the file has none (written before it existed), and then a new one is drawn.
     */
    private int udpKeySecret = 0;

    public DhtInitialData() {
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        entries.get(target.get(src));
        udpKeySecret = src.remaining() >= 4 ? src.order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt() : 0;
        readKnown(src);
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        entries.put(target.put(dst)).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(udpKeySecret).putInt(KNOWN_MARK);
        for (final NodeEntry e : entries) dst.putShort((short) e.getPortTcp()).put(e.getVersion());
        return dst;
    }

    /**
     * ED-86: after the secret, a mark then the TCP port and Kad version of each contact, in the same
     * order. A file from before has none, and a version from before ignores them.
     */
    private static final int KNOWN_MARK = 0x4b414432;
    private static final int KNOWN_SIZE = 3;

    private void readKnown(final ByteBuffer src) {
        if (src.remaining() < 4 + entries.size() * KNOWN_SIZE || src.getInt(src.position()) != KNOWN_MARK) return;
        src.getInt();
        for (final NodeEntry e : entries) e.setKnown(src.getShort() & 0xFFFF, src.get());
    }

    @Override
    public int bytesCount() {
        return target.bytesCount() + entries.bytesCount() + 8 + entries.size() * KNOWN_SIZE;
    }

    public int getUdpKeySecret() {
        return udpKeySecret;
    }

    public void setUdpKeySecret(int secret) {
        this.udpKeySecret = secret;
    }

    public KadId getTarget() {
        return this.target;
    }

    public Container<UInt32, NodeEntry> getEntries() {
        return this.entries;
    }

    public void setTarget(KadId target) {
        this.target = target;
    }

    public void setEntries(Container<UInt32, NodeEntry> entries) {
        this.entries = entries;
    }

    public boolean equals(final Object o) {
        if (o == this) return true;
        if (!(o instanceof DhtInitialData)) return false;
        final DhtInitialData other = (DhtInitialData) o;
        if (!other.canEqual((Object) this)) return false;
        final Object this$target = this.getTarget();
        final Object other$target = other.getTarget();
        if (this$target == null ? other$target != null : !this$target.equals(other$target)) return false;
        final Object this$entries = this.getEntries();
        final Object other$entries = other.getEntries();
        if (this$entries == null ? other$entries != null : !this$entries.equals(other$entries)) return false;
        return true;
    }

    protected boolean canEqual(final Object other) {
        return other instanceof DhtInitialData;
    }

    public int hashCode() {
        final int PRIME = 59;
        int result = 1;
        final Object $target = this.getTarget();
        result = result * PRIME + ($target == null ? 43 : $target.hashCode());
        final Object $entries = this.getEntries();
        result = result * PRIME + ($entries == null ? 43 : $entries.hashCode());
        return result;
    }

    public String toString() {
        return "DhtInitialData(target=" + this.getTarget() + ", entries=" + this.getEntries() + ")";
    }
};

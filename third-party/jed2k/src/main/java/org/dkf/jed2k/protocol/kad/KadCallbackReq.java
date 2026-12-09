package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.UInt16;
import org.dkf.jed2k.protocol.Unsigned;

import java.nio.ByteBuffer;

/**
 * KADEMLIA_CALLBACK_REQ (0x52), sent to the buddy of a firewalled source: buddy ID, file hash,
 * TCP port of the downloader. The buddy passes it on over TCP (OP_CALLBACK) with the sender's IP.
 */
public class KadCallbackReq implements Serializable {
    private KadId buddyId = new KadId();
    private KadId fileId = new KadId();
    private UInt16 tcpPort = Unsigned.uint16();

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return tcpPort.get(fileId.get(buddyId.get(src)));
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return tcpPort.put(fileId.put(buddyId.put(dst)));
    }

    @Override
    public int bytesCount() {
        return 16 + 16 + 2;
    }

    public KadId getBuddyId() { return buddyId; }
    public void setBuddyId(KadId id) { buddyId = id; }
    public KadId getFileId() { return fileId; }
    public void setFileId(KadId id) { fileId = id; }
    public int getTcpPort() { return tcpPort.intValue(); }
    public void setTcpPort(int p) { tcpPort.assign(p); }

    @Override
    public String toString() {
        return "KadCallbackReq(buddy=" + buddyId + ", file=" + fileId + ", tcp=" + tcpPort.intValue() + ")";
    }
}

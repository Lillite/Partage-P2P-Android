package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.ByteBuffer;

/**
 * OP_MULTIPACKET_EXT2 (OP_EMULEPROT 0xA9), what eMule 0.50+ sends instead of the separate file
 * requests to a client announcing file identifiers: &lt;FileIdentifier&gt; then sub-packets, each an
 * opcode and its data:
 * <ul>
 * <li>0x58 OP_REQUESTFILENAME + extended info. Its layout follows the extended requests version
 * the <i>uploader</i> announced: ours is 1, so &lt;uint16 ed2k part count&gt;&lt;ceil(count/8) bytes of
 * bits&gt;, or a count of 0 for "nothing yet", never the complete-source count of version 2.</li>
 * <li>0x4F OP_SETREQFILEID (no data), for a file of more than one part.</li>
 * <li>0x83 OP_REQUESTSOURCES2 &lt;uint8 version&gt;&lt;uint16 options&gt;, or 0x81 OP_REQUESTSOURCES (no data).</li>
 * <li>0x9E OP_AICHFILEHASHREQ (no data, eMule never puts it here).</li>
 * </ul>
 * Lenient where eMule throws: an unknown sub-packet ends the parsing and what came before is kept;
 * an unreadable identifier leaves [valid] false and the packet is ignored, the connection kept.
 */
public class MultiPacketExt2 implements Serializable, Dispatchable {
    public static final byte OP_REQUESTFILENAME = 0x58;
    public static final byte OP_SETREQFILEID = 0x4F;
    public static final byte OP_REQUESTSOURCES = (byte) 0x81;
    public static final byte OP_REQUESTSOURCES2 = (byte) 0x83;
    public static final byte OP_AICHFILEHASHREQ = (byte) 0x9E;
    /** Our extended requests version (PeerConnection.prepareHello): how the requester wrote 0x58. */
    public static final int EXT_REQ_VERSION = 1;

    public final FileIdentifier id;
    public boolean valid = true;
    /** 0x58: the name is asked for; [nameRequest] holds the requester's parts (FileRequest.parts / hasNothing). */
    public FileRequest nameRequest;
    /** 0x4F: the part status is asked for. */
    public boolean wantStatus;
    /** -1: no source request; 0: SX1 (0x81); else the SX2 version (0x83). */
    public int sxVersion = -1;
    public int sxOptions;
    public boolean aichRequest;
    /** First sub-packet we did not know (parsing stopped there), -1 when none. */
    public int unknownOpcode = -1;

    public MultiPacketExt2() {
        id = new FileIdentifier();
    }

    /** Outgoing: [nameRequest] built with FileRequest's extended constructor (version 1), or null. */
    public MultiPacketExt2(FileIdentifier id, FileRequest nameRequest, boolean wantStatus, int sxVersion) {
        this.id = id;
        this.nameRequest = nameRequest;
        this.wantStatus = wantStatus;
        this.sxVersion = sxVersion;
    }

    public boolean wantName() { return nameRequest != null; }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        try {
            id.get(src);
        } catch (JED2KException | RuntimeException e) {
            valid = false;
            src.position(src.limit());
            return src;
        }
        while (src.hasRemaining()) {
            byte op = src.get();
            if (op == OP_REQUESTFILENAME) {
                FileRequest r = new FileRequest(id.md4);
                if (!readExtendedInfo(src, r)) {
                    nameRequest = r;
                    break;
                }
                nameRequest = r;
            } else if (op == OP_SETREQFILEID) {
                wantStatus = true;
            } else if (op == OP_REQUESTSOURCES2) {
                if (src.remaining() < 3) break;
                sxVersion = src.get() & 0xFF;
                sxOptions = src.getShort() & 0xFFFF;
            } else if (op == OP_REQUESTSOURCES) {
                sxVersion = 0;
            } else if (op == OP_AICHFILEHASHREQ) {
                aichRequest = true;
            } else {
                unknownOpcode = op & 0xFF;
                break;
            }
        }
        src.position(src.limit());
        return src;
    }

    /**
     * Extended info of version 1 into [r]: count, then the bits, ceil(count/8) bytes as eMule's
     * WritePartStatus puts them or, for an exact multiple of 8 parts, one less as ours does
     * (BitField.ed2kBitBytes picks the one after which a sub-op or the end comes).
     * [r].parts always has count entries. False when the packet ends inside it.
     */
    static boolean readExtendedInfo(ByteBuffer src, FileRequest r) {
        if (src.remaining() < 2) return src.remaining() == 0;
        int n = src.getShort() & 0xFFFF;
        if (n == 0) {
            r.hasNothing = true;
            return true;
        }
        int bytes = org.dkf.jed2k.protocol.BitField.ed2kBitBytes(src, n);
        if (src.remaining() < bytes || bytes * 8 < n - 1) return false;
        boolean[] p = new boolean[n];
        for (int i = 0; i < bytes; i++) {
            int b = src.get() & 0xFF;
            for (int j = 0; j < 8 && i * 8 + j < n; j++) p[i * 8 + j] = (b & (1 << j)) != 0;
        }
        r.parts = p;
        return true;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        id.put(dst);
        if (nameRequest != null) {
            dst.put(OP_REQUESTFILENAME);
            nameRequest.putExtended(dst);
        }
        if (wantStatus) dst.put(OP_SETREQFILEID);
        if (sxVersion > 0) {
            dst.put(OP_REQUESTSOURCES2).put((byte) sxVersion).putShort((short) sxOptions);
        } else if (sxVersion == 0) {
            dst.put(OP_REQUESTSOURCES);
        }
        if (aichRequest) dst.put(OP_AICHFILEHASHREQ);
        return dst;
    }

    @Override
    public int bytesCount() {
        int n = id.bytesCount();
        if (nameRequest != null) n += 1 + nameRequest.extendedBytes();
        if (wantStatus) n += 1;
        if (sxVersion > 0) n += 4;
        else if (sxVersion == 0) n += 1;
        if (aichRequest) n += 1;
        return n;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onClientMultiPacketExt2(this);
    }

    @Override
    public String toString() {
        return "MultiPacketExt2(" + id + (valid ? "" : " invalid") + (wantName() ? " name" : "") + (wantStatus ? " status" : "")
                + (sxVersion >= 0 ? " sx" + sxVersion : "") + (unknownOpcode >= 0 ? " stop@" + unknownOpcode : "") + ")";
    }
}

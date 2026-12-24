package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Hash;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;

/**
 * OP_REQUESTFILENAME. With eMule's extended requests (version 1 and 2, when both sides
 * announce them), the requester adds the parts it has and, from version 2, how many
 * complete sources it knows: what Share Only The Need and Push Rare Files are built on.
 */
public class FileRequest extends Hash implements Dispatchable {
    /** Parts the requester has; null when the request carries none (old client, or it has the whole file). */
    public boolean[] parts;
    /** True when the request said "part count 0": the requester has nothing yet. */
    public boolean hasNothing;
    /** Complete sources the requester knows (version 2), -1 when not given. */
    public int completeSources = -1;
    /** Outgoing: extended version to write (0 = plain request). */
    private int writeVersion;
    /** Outgoing: eMule's part count of the file (size / part + 1), written before the bits. */
    private int ed2kParts;

    /** For PacketCombiner, which builds incoming packets by reflection. */
    public FileRequest() {
        super();
    }

    public FileRequest(Hash h) {
        super(h);
    }

    /** An extended request: [have] is our part status (null = the whole file), [complete] our complete-source count. */
    public FileRequest(Hash h, int version, boolean[] have, int ed2kParts, int complete) {
        super(h);
        this.writeVersion = Math.min(version, 2);
        this.parts = have;
        this.ed2kParts = ed2kParts;
        this.completeSources = complete;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        super.get(src);
        try {
            if (src.remaining() >= 2) {
                int n = src.getShort() & 0xFFFF;
                if (n == 0) {
                    hasNothing = true;
                } else {
                    // eMule writes the count as size / part + 1 but only the bits of the real parts
                    int bytes = Math.min((n + 7) / 8, src.remaining());
                    boolean[] p = new boolean[Math.min(n, bytes * 8)];
                    for (int i = 0; i < bytes; i++) {
                        int b = src.get() & 0xFF;
                        for (int j = 0; j < 8 && i * 8 + j < p.length; j++) p[i * 8 + j] = (b & (1 << j)) != 0;
                    }
                    parts = p;
                }
                if (src.remaining() >= 2) completeSources = src.getShort() & 0xFFFF;
            }
        } catch (BufferUnderflowException e) {
            throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
        }
        // whatever else a newer client adds is not ours to read
        src.position(src.limit());
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        super.put(dst);
        return putExtended(dst);
    }

    /** The extended information alone (what follows the hash), also the body of OP_REQUESTFILENAME in a multipacket. */
    public ByteBuffer putExtended(ByteBuffer dst) {
        if (writeVersion <= 0) return dst;
        if (parts == null) {
            dst.putShort((short) 0);
        } else {
            dst.putShort((short) Math.max(ed2kParts, 1));
            for (int i = 0; i < (parts.length + 7) / 8; i++) {
                int b = 0;
                for (int j = 0; j < 8 && i * 8 + j < parts.length; j++) if (parts[i * 8 + j]) b |= 1 << j;
                dst.put((byte) b);
            }
        }
        if (writeVersion >= 2) dst.putShort((short) Math.max(0, Math.min(completeSources, 0xFFFF)));
        return dst;
    }

    @Override
    public int bytesCount() {
        return super.bytesCount() + extendedBytes();
    }

    /** Size of [putExtended]. */
    public int extendedBytes() {
        if (writeVersion <= 0) return 0;
        int n = 2 + (parts == null ? 0 : (parts.length + 7) / 8);
        return writeVersion >= 2 ? n + 2 : n;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onClientFileRequest(this);
    }

    @Override
    public String toString() {
        return String.format("FileRequest %s", super.toString());
    }
}

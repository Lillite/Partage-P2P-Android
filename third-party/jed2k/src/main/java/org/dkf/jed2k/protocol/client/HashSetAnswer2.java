package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * OP_HASHSETANSWER2 (OP_EMULEPROT 0xB2), eMule's CFileIdentifier::WriteHashSetsToPacket:
 * <pre>
 * &lt;FileIdentifier&gt;&lt;uint8 options&gt;            bit 0 MD4 set present, bit 1 AICH set present
 * MD4:  [16] file hash, uint16 n, [16]*n      n = size / PART + 1 (the last one MD4("") for an exact multiple)
 * AICH: [20] root, uint16 m, [20]*m           m = ceil(size / PART), the hash of each part's subtree
 * </pre>
 * Options 0 (nothing we could give) is a valid answer.
 */
public class HashSetAnswer2 implements Serializable, Dispatchable {
    public final FileIdentifier id;
    public int options;
    public final Hash md4Root = new Hash();
    /** Null when absent. */
    public List<Hash> md4Parts;
    public byte[] aichRoot;
    /** Null when absent. */
    public List<byte[]> aichParts;

    public HashSetAnswer2() {
        id = new FileIdentifier();
    }

    /** Outgoing: [md4Parts] and [aichParts] null when not given (the options follow). */
    public HashSetAnswer2(FileIdentifier id, Hash md4Root, List<Hash> md4Parts, byte[] aichRoot, List<byte[]> aichParts) {
        this.id = id;
        this.md4Root.assign(md4Root);
        this.md4Parts = md4Parts;
        boolean aich = aichRoot != null && aichRoot.length == FileIdentifier.AICH_SIZE && aichParts != null;
        this.aichRoot = aich ? aichRoot : null;
        this.aichParts = aich ? aichParts : null;
        this.options = (md4Parts != null ? HashSetRequest2.MD4 : 0) | (aich ? HashSetRequest2.AICH : 0);
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        id.get(src);
        try {
            options = src.get() & 0xFF;
            md4Parts = null;
            aichRoot = null;
            aichParts = null;
            if ((options & HashSetRequest2.MD4) != 0) {
                md4Root.get(src);
                int n = src.getShort() & 0xFFFF;
                if (src.remaining() < n * 16) throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
                List<Hash> l = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    Hash h = new Hash();
                    h.get(src);
                    l.add(h);
                }
                md4Parts = l;
            }
            if ((options & HashSetRequest2.AICH) != 0) {
                aichRoot = new byte[FileIdentifier.AICH_SIZE];
                src.get(aichRoot);
                int m = src.getShort() & 0xFFFF;
                if (src.remaining() < m * FileIdentifier.AICH_SIZE) throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
                List<byte[]> l = new ArrayList<>(m);
                for (int i = 0; i < m; i++) {
                    byte[] h = new byte[FileIdentifier.AICH_SIZE];
                    src.get(h);
                    l.add(h);
                }
                aichParts = l;
            }
        } catch (BufferUnderflowException e) {
            throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
        }
        // unknown option bits carry no data we could skip: whatever follows is not ours
        src.position(src.limit());
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        id.put(dst);
        dst.put((byte) options);
        if (md4Parts != null) {
            md4Root.put(dst);
            dst.putShort((short) md4Parts.size());
            for (Hash h : md4Parts) h.put(dst);
        }
        if (aichParts != null) {
            dst.put(aichRoot);
            dst.putShort((short) aichParts.size());
            for (byte[] h : aichParts) dst.put(h);
        }
        return dst;
    }

    @Override
    public int bytesCount() {
        int n = id.bytesCount() + 1;
        if (md4Parts != null) n += 16 + 2 + 16 * md4Parts.size();
        if (aichParts != null) n += FileIdentifier.AICH_SIZE + 2 + FileIdentifier.AICH_SIZE * aichParts.size();
        return n;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onClientHashSetAnswer2(this);
    }

    @Override
    public String toString() {
        return "HashSetAnswer2(" + id + ", " + options + ", md4 " + (md4Parts != null ? md4Parts.size() : -1)
                + ", aich " + (aichParts != null ? aichParts.size() : -1) + ")";
    }
}

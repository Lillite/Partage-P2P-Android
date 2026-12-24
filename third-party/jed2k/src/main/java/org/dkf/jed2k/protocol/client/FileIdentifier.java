package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * eMule 0.50's file identifier (CFileIdentifierBase::WriteIdentifier, CFileIdentifierSA::ReadIdentifier),
 * at the head of OP_MULTIPACKET_EXT2, OP_MULTIPACKETANSWER_EXT2, OP_HASHSETREQUEST2 and OP_HASHSETANSWER2:
 * <pre>
 * uint8  desc   bit 0 MD4, bit 1 size, bit 2 AICH root, bits 3-4 mandatory options (must be 0), bits 5-7 optional
 * [16]   MD4                       if bit 0
 * uint64 size (little endian)      if bit 1, 8 bytes even for a small file
 * [20]   AICH root                 if bit 2
 * </pre>
 * Never write an AICH root we did not compute or take from a link: eMule then sees another file.
 */
public class FileIdentifier implements Serializable {
    public static final int AICH_SIZE = 20;
    private static final int DESC_MD4 = 0x01;
    private static final int DESC_SIZE = 0x02;
    private static final int DESC_AICH = 0x04;
    private static final int DESC_MANDATORY = 0x18;

    public final Hash md4 = new Hash();
    /** 0 when absent. */
    public long size;
    /** Null when absent. */
    public byte[] aich;
    /** The description byte as read (or as it will be written). */
    public int desc;

    public FileIdentifier() {}

    public FileIdentifier(Hash md4, long size, byte[] aich) {
        this.md4.assign(md4);
        this.size = size;
        this.aich = aich != null && aich.length == AICH_SIZE ? aich.clone() : null;
        this.desc = DESC_MD4 | (size != 0 ? DESC_SIZE : 0) | (this.aich != null ? DESC_AICH : 0);
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        try {
            desc = src.get() & 0xFF;
            if ((desc & DESC_MANDATORY) != 0 || (desc & DESC_MD4) == 0) throw new JED2KException(ErrorCode.WRONG_FILE_IDENTIFIER);
            md4.get(src);
            size = 0;
            if ((desc & DESC_SIZE) != 0) {
                size = src.getLong();
                // above 2^63: no real file
                if (size < 0) throw new JED2KException(ErrorCode.WRONG_FILE_IDENTIFIER);
            }
            aich = null;
            if ((desc & DESC_AICH) != 0) {
                aich = new byte[AICH_SIZE];
                src.get(aich);
            }
        } catch (BufferUnderflowException e) {
            throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
        }
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        int d = DESC_MD4 | (size != 0 ? DESC_SIZE : 0) | (aich != null ? DESC_AICH : 0);
        dst.put((byte) d);
        md4.put(dst);
        if (size != 0) dst.putLong(size);
        if (aich != null) dst.put(aich);
        return dst;
    }

    @Override
    public int bytesCount() {
        return 1 + 16 + (size != 0 ? 8 : 0) + (aich != null ? AICH_SIZE : 0);
    }

    public boolean hasAich() { return aich != null; }

    /**
     * eMule's CompareRelaxed: the MD4 must be equal; the size too unless either side has none;
     * the AICH root too unless either side has none.
     */
    public boolean matchesRelaxed(Hash otherMd4, long otherSize, byte[] otherAich) {
        if (!md4.equals(otherMd4)) return false;
        if (size != 0 && otherSize != 0 && size != otherSize) return false;
        return aich == null || otherAich == null || Arrays.equals(aich, otherAich);
    }

    @Override
    public String toString() {
        return "FileIdentifier(" + md4 + ", " + size + (aich != null ? ", aich" : "") + ")";
    }
}

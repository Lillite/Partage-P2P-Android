package org.dkf.jed2k.protocol;

import org.dkf.jed2k.Utils;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Iterator;

public class BitField implements Iterable<Boolean>, Serializable {

    byte[]  m_bytes;
    int m_size = 0;

    private int bitsToBytes(int count) {
        return Utils.divCeil(count, 8);
    }

    public BitField() {}

    public BitField(int bits) {
        resize(bits);
    }

    public BitField(int bits, boolean val) {
        resize(bits, val);
    }

    public BitField(byte[] b, int bits) {
        assign(b, bits);
    }

    public BitField(BitField rhs) {
        assign(rhs.bytes(), rhs.size());
    }

    public void assign(byte[] b, int bits) {
        resize(bits);
        System.arraycopy(b, 0, m_bytes, 0, bitsToBytes(bits));
        clear_trailing_bits();
    }

    public boolean getBit(int index) {
        assert(index >= 0);
        assert(index < m_size);
        return (m_bytes[index / 8] & (0x80 >> (index & 7))) != 0;
    }

    public void clearBit(int index) {
        assert(m_bytes != null);
        assert(index >= 0);
        assert(index < m_size);
        m_bytes[index / 8] &= ~(0x80 >> (index & 7));
    }

    public void setBit(int index) {
        assert(m_bytes != null);
        assert(index >= 0);
        assert(index < m_size);
        m_bytes[index / 8] |= (0x80 >> (index & 7));
    }

    public int size() {
        return m_size;
    }

    public boolean empty() {
        return m_size == 0;
    }

    public byte[] bytes() {
        return m_bytes;
    }

    public int count() {
        assert(m_bytes != null);
        int ret = 0;
        int num_bytes = m_size / 8;
        for (int i = 0; i < num_bytes; ++i) {
            // a byte is signed in Java: its first bit must not become a negative index
            ret += Integer.bitCount(m_bytes[i] & 0xff);
        }

        int rest = m_size - num_bytes * 8;
        for (int i = 0; i < rest; ++i) {
            ret += (m_bytes[num_bytes] >> (7-i)) & 1;
        }

        assert(ret <= m_size);
        assert(ret >= 0);
        return ret;
    }

    public void resize(int bits, boolean val) {
        int s = m_size;
        int b = m_size & 7; // bits in last byte, reminder on size/8
        resize(bits);

        if (s >= m_size) return;

        int old_size_bytes = bitsToBytes(s);
        int new_size_bytes = bitsToBytes(m_size);

        if (val) {
            if (old_size_bytes != 0 && b != 0) m_bytes[old_size_bytes - 1] |= (0xff >> b);
            if (old_size_bytes < new_size_bytes) Arrays.fill(m_bytes, old_size_bytes, new_size_bytes, (byte)0xff);
            clear_trailing_bits();
        } else {
            if (old_size_bytes < new_size_bytes) Arrays.fill(m_bytes, old_size_bytes, new_size_bytes, (byte)0x00);
        }
    }

    public void setAll() {
        Arrays.fill(m_bytes, (byte)0xff);
        clear_trailing_bits();
    }

    public void clearAll() {
        Arrays.fill(m_bytes, (byte)0);
    }

    public void resize(int bits) {
        assert(bits >= 0);
        int b = bitsToBytes(bits);

        byte[] new_bytes = new byte[b];
        Arrays.fill(new_bytes, (byte)0);

        if (m_bytes != null) {
            System.arraycopy(m_bytes, 0, new_bytes, 0, Math.min(m_bytes.length, new_bytes.length));
        }

        m_bytes = new_bytes;
        m_size = bits;
        clear_trailing_bits();
    }

    private void clear_trailing_bits() {
        // clear the tail bits in the last byte
        if ((m_size & 7) != 0) m_bytes[bitsToBytes(m_size) - 1] &= 0xff << (8 - (m_size & 7));
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof BitField) {
            BitField bf = (BitField)obj;
            if (m_size != bf.m_size) return false;
            for(int i = 0; i < m_size; ++i) {
                if (bf.getBit(i) != getBit(i)) return false;
            }

            return true;
        }

        return false;
    }

    @Override
    public Iterator<Boolean> iterator() {

        return new Iterator<Boolean>() {
            private int currentIndex = 0;

            @Override
            public boolean hasNext() {
                return currentIndex < size();
            }

            @Override
            public Boolean next() {
                return getBit(currentIndex++);
            }

            @Override
            public void remove() {
                assert(false);
            }
        };
    }

    /** As {@link #put} writes it, in our resume files: first bit highest, every byte there. */
    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException { return read(src, false); }

    /**
     * A part status as eD2k clients send it: the first part is the lowest bit of its byte (eMule's
     * WritePartStatus), and a writer counting only the real parts may put one byte less (see ed2kBitBytes).
     */
    public ByteBuffer getEd2k(ByteBuffer src) throws JED2KException { return read(src, true); }

    /** The part status eD2k clients read (see {@link #getEd2k}), after a count of [count] parts. */
    public ByteBuffer putEd2k(ByteBuffer dst, int count) {
        dst.putShort((short) count);
        for (int i = 0; i < bitsToBytes(m_size); ++i) dst.put(mirrored(m_bytes[i]));
        return dst;
    }

    /**
     * Forgets what comes after the [parts] real parts: for a size that is a multiple of the part size, eMule
     * tells one more, empty and always complete.
     */
    public void onlyFirst(int parts) {
        if (parts > 0 && m_size > parts) resize(parts);
    }

    private static byte mirrored(byte b) { return (byte) (Integer.reverse(b) >>> 24); }

    private ByteBuffer read(ByteBuffer src, boolean ed2k) throws JED2KException {
        int size;
        byte[] temp;
        try {
            // taille non signée : évite un tableau de taille négative
            size = src.getShort() & 0xFFFF;
            temp = new byte[bitsToBytes(size)];
            src.get(temp, 0, ed2k ? ed2kBitBytes(src, size) : temp.length);
            if (ed2k) for (int i = 0; i < temp.length; ++i) temp[i] = mirrored(temp[i]);
        } catch(BufferUnderflowException e) {
            throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
        } catch(Exception e) {
            throw new JED2KException(ErrorCode.BUFFER_GET_EXCEPTION);
        }
        assign(temp, size);
        return src;
    }

    /**
     * Bytes of an ed2k part bitfield of [count] bits starting at src's position. The count is
     * eMule's (size / PART + 1); for a file of exactly k x PART it is k + 1 while only k parts
     * exist, and writers disagree when k is a multiple of 8: eMule's WritePartStatus puts
     * ceil((k+1)/8) bytes, ours and eMule's readers ceil(k/8). Both are accepted: the longer
     * one when it is there and its extra byte holds at most the bit of the empty part (0 or 1;
     * no sub-opcode that may follow is), else the shorter one, never more than what remains.
     */
    public static int ed2kBitBytes(ByteBuffer src, int count) {
        int full = Utils.divCeil(count, 8);
        if (count <= 1 || (count - 1) % 8 != 0) return full;
        int shorter = full - 1;
        if (src.remaining() < full) return Math.min(shorter, src.remaining());
        int extra = src.get(src.position() + shorter) & 0xFF;
        return extra <= 1 ? full : shorter;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        dst.putShort((short)m_size);
        assert(m_bytes != null || m_size == 0);
        if (m_bytes != null) {
            dst.put(m_bytes);
        }
        return dst;
    }

    @Override
    public int bytesCount() {
        short i = 0;
        return Utils.sizeof(i) + ((m_bytes!=null)?m_bytes.length:0);
    }


    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(m_size).append("[");
        for(int i = 0; i < m_size; ++i) {
            sb.append(getBit(i)?"1":"0");
        }

        sb.append("]");
        return sb.toString();
    }
}

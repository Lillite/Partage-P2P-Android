package org.dkf.jed2k.protocol;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.util.HexDump;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

public abstract class PacketCombiner {

    private static Logger log = LoggerFactory.getLogger(PacketCombiner.class);

    public enum ProtocolType {
        OP_EDONKEYHEADER(0xE3),
        OP_EDONKEYPROT(0xE3),
        OP_PACKEDPROT(0xD4),
        OP_EMULEPROT(0xC5),
    	OP_KAD_COMPRESSED_UDP(0xE5),
        OP_KADEMLIAHEADER(0xE4);

        public final byte value;

        ProtocolType(int v) {
            this.value = (byte)v;
        }
    }

    private PacketHeader reusableHeader = new PacketHeader();

    /**
     *
     * @param header - packet header
     * @param src - byte buffer with raw data
     * @return serializable structure according with header
     * @throws JED2KException
     */
    public Serializable unpack(PacketHeader header, ByteBuffer src) throws JED2KException {
        assert(header.isDefined());
        assert(src.remaining() == serviceSize(header));

        // special case for packed protocol - both tcp and KAD udp
        if (header.key().protocol == ProtocolType.OP_PACKEDPROT.value || header.key().protocol == ProtocolType.OP_KAD_COMPRESSED_UDP.value) {
            int memSize = src.remaining();
            byte[] compressedData = null;
            byte[] plainData = null;
            try {
                compressedData = new byte[src.remaining()];
                plainData = new byte[src.remaining() * 10];
            } catch(OutOfMemoryError e) {
                log.error("PacketCombiner out of memory on unpack, memory size {}", memSize*10);
                throw new JED2KException(ErrorCode.NO_MEMORY);
            }

            try {
                src.get(compressedData);
            } catch(BufferUnderflowException e) {
                throw new JED2KException(ErrorCode.BUFFER_UNDERFLOW_EXCEPTION);
            } catch(Exception e) {
                throw new JED2KException(ErrorCode.BUFFER_GET_EXCEPTION);
            }

            Inflater decompresser = new Inflater();
            decompresser.setInput(compressedData, 0, compressedData.length);
            int resultLength;
            try {
                resultLength = decompresser.inflate(plainData);
                // More than our buffer holds: never hand a cut packet to the handlers.
                if (!decompresser.finished()) throw new JED2KException(ErrorCode.INFLATE_ERROR);
                log.trace("Compressed data size {} uncompressed data size {}", compressedData.length, resultLength);
            } catch(DataFormatException e) {
                throw new JED2KException(ErrorCode.INFLATE_ERROR);
            } finally {
                // libère la mémoire native même en cas d'erreur
                decompresser.end();
            }
            src.clear();

            // TODO (apavlov) need mechanism to increase buffer size and set it to originator because now buffer will use only once
            if (src.capacity() < resultLength) {
                log.debug("re-create input buffer due to decompress size to {}", resultLength);
                src = ByteBuffer.allocate(resultLength);
                src.order(ByteOrder.LITTLE_ENDIAN);
            }

            src.put(plainData, 0, resultLength);
            src.flip();
            header.reset(header.key(), resultLength);   // use correct protocol value here to be compatible with HashMap
            // An eD2k header's size counts the opcode byte (sizePacket() = size - 1), a Kad one does
            // not: the payload must be resultLength bytes, or the last byte of every unpacked TCP
            // packet was lost.
            if (header.sizePacket() != resultLength) header.reset(header.key(), resultLength + (resultLength - header.sizePacket()));
        }

        PacketKey key = header.key();
        Class<? extends Serializable> clazz = keyToPacket(key);
        Serializable ph;

        if (clazz != null) {
            try {
                ph = clazz.getDeclaredConstructor().newInstance();
            } catch(InstantiationException e) {
                throw new JED2KException(e, ErrorCode.GENERIC_INSTANTIATION_ERROR);
            } catch (IllegalAccessException e) {
                throw new JED2KException(e, ErrorCode.GENERIC_ILLEGAL_ACCESS);
            } catch(Exception e) {
                throw new JED2KException(e, ErrorCode.INTERNAL_ERROR);
            }
        } else {
            // Handed to the application (secure identification, AICH…), which may ignore it.
            log.debug("[combiner] no class for {}", header);
            ph = new UnknownPacket(plainProtocol(key.protocol), key.packet, serviceSize(header));
        }

        if (ph instanceof SoftSerializable) {
            SoftSerializable ssp = (SoftSerializable)ph;
            assert(ssp != null);
            ssp.get(src, serviceSize(header));
        } else {
            ph.get(src);
        }

        return ph;
    }

    /**
     * The protocol of a packet once unpacked, as eMule sees it (Packet::UnPackPacket): a
     * compressed client packet is an eMule extended packet (0xC5), a compressed Kad datagram a
     * Kad one (0xE4); a server's is an eDonkey packet (0xE3, see the server combiner). Without this, the application got 0xD4 and dropped every compressed
     * packet it handles itself, such as eMule's source exchange answers above 354 bytes.
     */
    protected byte plainProtocol(byte protocol) {
        if (protocol == ProtocolType.OP_PACKEDPROT.value) return ProtocolType.OP_EMULEPROT.value;
        if (protocol == ProtocolType.OP_KAD_COMPRESSED_UDP.value) return ProtocolType.OP_KADEMLIAHEADER.value;
        return protocol;
    }

    /**
     *
     * @param object - serializable structure
     * @param dst - destination byte buffer
     * @return true if buffer has enough space for packing
     * @throws JED2KException
     */
    public boolean pack(Serializable object, ByteBuffer dst) throws JED2KException {
        PacketKey key = object instanceof RawPacket ? ((RawPacket) object).key : classToKey(object.getClass());
        assert(key != null);
        // use appropriate header here
        PacketHeader outgoingHeader = getHeader();
        if ((outgoingHeader.bytesCount() + object.bytesCount()) < dst.remaining()) {
            outgoingHeader.reset(key, object.bytesCount() + 1);
            assert(outgoingHeader.isDefined());
            outgoingHeader.put(dst);
            object.put(dst);
            return true;
        }

        return false;
    }

    protected abstract Class<? extends Serializable> keyToPacket(PacketKey key);
    protected abstract PacketKey classToKey(Class<? extends Serializable> clazz);
    public abstract int serviceSize(PacketHeader ph);

    /**
     * by default returns standard tcp emule packet header
     * @return packet header for generation of new packet
     */
    protected PacketHeader getHeader() {
        return reusableHeader;
    }
}
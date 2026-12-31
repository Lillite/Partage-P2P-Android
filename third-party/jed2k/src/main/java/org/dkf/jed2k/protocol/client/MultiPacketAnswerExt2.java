package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Serializable;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * OP_MULTIPACKETANSWER_EXT2 (OP_EMULEPROT 0xB0): the uploader's &lt;FileIdentifier&gt; (its size and,
 * when it has a trusted one, its AICH root), then sub-answers:
 * <ul>
 * <li>0x59 OP_REQFILENAMEANSWER &lt;uint16 len&gt;&lt;UTF-8 name&gt;</li>
 * <li>0x50 OP_FILESTATUS &lt;uint16 ed2k part count, 0 = complete&gt;&lt;ceil(count/8) bytes, LSB first&gt;</li>
 * <li>0x9D OP_AICHFILEHASHANS &lt;20&gt; (legacy, never with file identifiers)</li>
 * </ul>
 * Incoming, an unknown sub-answer ends the parsing (eMule throws); what came before is kept.
 */
public class MultiPacketAnswerExt2 implements Serializable, Dispatchable {
    public static final byte OP_REQFILENAMEANSWER = 0x59;
    public static final byte OP_FILESTATUS = 0x50;
    public static final byte OP_AICHFILEHASHANS = (byte) 0x9D;

    public final FileIdentifier id;
    /** Null when absent. */
    public String name;
    /** Incoming: the 0x50 status as OP_FILESTATUS would give it (hash = the identifier's MD4), null when absent. */
    public FileStatusAnswer status;
    /** Incoming: a legacy 0x9D root, null when absent. */
    public byte[] aichAnswer;
    public int unknownOpcode = -1;

    /** Outgoing: UTF-8 name, and the 0x50 body after the hash (count + bits), each null when not sent. */
    private byte[] nameBytes;
    private byte[] statusBody;

    public MultiPacketAnswerExt2() {
        id = new FileIdentifier();
    }

    public MultiPacketAnswerExt2(FileIdentifier id, String name, byte[] statusBody) {
        this.id = id;
        this.name = name;
        if (name != null) {
            byte[] b = name.getBytes(StandardCharsets.UTF_8);
            nameBytes = b.length > 0xFFFF ? java.util.Arrays.copyOf(b, 0xFFFF) : b;
        }
        this.statusBody = statusBody;
    }

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        id.get(src);
        try {
            while (src.hasRemaining()) {
                byte op = src.get();
                if (op == OP_REQFILENAMEANSWER) {
                    int n = src.getShort() & 0xFFFF;
                    byte[] b = new byte[n];
                    src.get(b);
                    name = new String(b, StandardCharsets.UTF_8);
                } else if (op == OP_FILESTATUS) {
                    FileStatusAnswer s = new FileStatusAnswer();
                    s.hash.assign(id.md4);
                    s.bitfield.getEd2k(src);
                    status = s;
                } else if (op == OP_AICHFILEHASHANS) {
                    byte[] h = new byte[FileIdentifier.AICH_SIZE];
                    src.get(h);
                    aichAnswer = h;
                } else {
                    unknownOpcode = op & 0xFF;
                    break;
                }
            }
        } catch (BufferUnderflowException | JED2KException e) {
            // a cut sub-answer: keep what was whole
        }
        src.position(src.limit());
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        id.put(dst);
        if (nameBytes != null) dst.put(OP_REQFILENAMEANSWER).putShort((short) nameBytes.length).put(nameBytes);
        if (statusBody != null) dst.put(OP_FILESTATUS).put(statusBody);
        return dst;
    }

    @Override
    public int bytesCount() {
        return id.bytesCount() + (nameBytes != null ? 3 + nameBytes.length : 0) + (statusBody != null ? 1 + statusBody.length : 0);
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onClientMultiPacketAnswerExt2(this);
    }

    @Override
    public String toString() {
        return "MultiPacketAnswerExt2(" + id + (name != null ? " name" : "") + (status != null || statusBody != null ? " status" : "") + ")";
    }
}

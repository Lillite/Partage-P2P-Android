package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.ReqDispatcher;
import org.dkf.jed2k.protocol.Serializable;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/**
 * KADEMLIA2_PUBLISH_NOTES_REQ: file hash, then the publisher's Kad ID and its tags
 * (TAG_FILENAME, TAG_FILERATING, TAG_DESCRIPTION, TAG_FILESIZE), as eMule sends it.
 */
public class Kad2PublishNotesReq implements Serializable, KadDispatchable {
    private KadId fileId = new KadId();
    private KadSearchEntry note = new KadSearchEntry();

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        return note.get(fileId.get(src));
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        return note.put(fileId.put(dst));
    }

    @Override
    public int bytesCount() {
        return fileId.bytesCount() + note.bytesCount();
    }

    @Override
    public void dispatch(ReqDispatcher dispatcher, final InetSocketAddress address) {
        dispatcher.process(this, address);
    }

    public KadId getFileId() { return fileId; }
    public void setFileId(KadId fileId) { this.fileId = fileId; }
    public KadSearchEntry getNote() { return note; }
    public void setNote(KadSearchEntry note) { this.note = note; }

    @Override
    public String toString() {
        return "Kad2PublishNotesReq(fileId=" + fileId + ", note=" + note + ")";
    }
}

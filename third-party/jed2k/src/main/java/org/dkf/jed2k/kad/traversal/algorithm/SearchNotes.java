package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.kad.traversal.observer.SearchObserver;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.kad.Kad2SearchNotesReq;
import org.dkf.jed2k.protocol.kad.KadId;

/** Direct KADEMLIA2_SEARCH_NOTES_REQ to the closest nodes; each result is one note (publisher ID + tags). */
public class SearchNotes extends Direct {
    private final long size;

    public SearchNotes(NodeImpl ni, KadId t, long size, final Listener listener) {
        super(ni, t, listener);
        this.size = size;
    }

    /** RS-34: a close mute node is asked once more. */
    @Override
    protected boolean retriesMute() { return true; }

    @Override
    public Observer newObserver(Endpoint endpoint, KadId id, int portTcp, byte version) {
        return new SearchObserver(this, endpoint, id, portTcp, version);
    }

    @Override
    public boolean invoke(Observer o) {
        Kad2SearchNotesReq req = new Kad2SearchNotesReq();
        req.setKid(target);
        req.getFileSize().assign(size);
        return nodeImpl.invoke(req, o.getEndpoint(), o);
    }

    @Override
    public void writeFailedObserverToRoutingTable(final Observer o) {
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}

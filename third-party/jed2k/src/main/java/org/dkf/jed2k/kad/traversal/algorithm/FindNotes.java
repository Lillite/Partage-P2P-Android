package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.KadId;

/** Looks up the nodes holding the notes (rating and comment) of a file. */
public class FindNotes extends FindData {
    public FindNotes(NodeImpl ni, KadId t, long size, final Listener l) {
        super(ni, t, size, l);
    }

    @Override
    protected void update(Kad2Req req) {
        req.setSearchType(FindData.KADEMLIA_FIND_VALUE);
    }

    @Override
    protected Direct newTraversal() throws JED2KException {
        return new SearchNotes(nodeImpl, target, size, sink);
    }

    @Override
    public void writeFailedObserverToRoutingTable(final Observer o) {
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}

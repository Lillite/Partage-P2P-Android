package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.PublishListener;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.KadId;

/**
 * Kad store, as eMule does it: look up the nodes closest to the target with KADEMLIA_STORE,
 * then send the publish request to the closest live ones (eMule stores on about 10 nodes).
 */
public class FindPublish extends FindData {
    public static final int STORE_NODES = 10;
    private final Serializable request;
    private final PublishListener done;

    public FindPublish(NodeImpl ni, KadId t, Serializable request, PublishListener done) {
        super(ni, t, 0, null);
        this.request = request;
        this.done = done;
    }

    @Override
    protected void update(Kad2Req req) {
        req.setSearchType(FindData.KADEMLIA_STORE);
    }

    @Override
    protected int maxDirectNodes() { return STORE_NODES; }

    @Override
    protected boolean directOnlyAlive() { return true; }

    @Override
    protected Direct newTraversal() throws JED2KException {
        return new Publish(nodeImpl, target, request, done);
    }

    /** Keyword, source and notes stores of one file share a target: the request kind tells them apart. */
    @Override
    public String getName() {
        return "[find-publish " + request.getClass().getSimpleName() + "]";
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}

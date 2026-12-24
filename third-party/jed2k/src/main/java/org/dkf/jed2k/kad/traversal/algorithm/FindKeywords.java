package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.KadId;

/**
 * Created by inkpot on 07.12.2016.
 */
public class FindKeywords extends FindData {

    private final org.dkf.jed2k.protocol.Serializable expression;
    private final int startPosition;

    public FindKeywords(NodeImpl ni, KadId t, final Listener l) {
        this(ni, t, null, l);
    }

    public FindKeywords(NodeImpl ni, KadId t, final org.dkf.jed2k.protocol.Serializable expression, final Listener l) {
        this(ni, t, expression, 0, l);
    }

    public FindKeywords(NodeImpl ni, KadId t, final org.dkf.jed2k.protocol.Serializable expression, final int startPosition, final Listener l) {
        super(ni, t, 0, l);
        this.expression = expression;
        this.startPosition = startPosition;
    }

    @Override
    protected void update(Kad2Req req) {
        req.setSearchType(FindData.KADEMLIA_FIND_VALUE);
    }

    @Override
    protected Direct newTraversal() throws JED2KException {
        return new SearchKeywords(nodeImpl, target, expression, startPosition, sink);
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}

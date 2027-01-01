package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.Utils;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.protocol.kad.Kad2FindBuddyReq;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.KadId;

/**
 * eMule's FINDBUDDY search: look up the nodes closest to our inverted Kad ID, then ask the
 * closest live ones to be our buddy (TM-2: twice as many as eMule, most are busy or closed). Answers (KADEMLIA_FINDBUDDY_RES) come on their own.
 */
public class FindBuddy extends FindData {
    public static final int ASK = 20;
    private final Kad2FindBuddyReq request;

    public FindBuddy(NodeImpl ni, KadId target, Kad2FindBuddyReq request) {
        super(ni, target, 0, null);
        this.request = request;
    }

    @Override
    protected void update(Kad2Req req) {
        req.setSearchType(FindData.KADEMLIA_FIND_VALUE);
    }

    @Override
    protected Direct newTraversal() throws JED2KException {
        throw new JED2KException(org.dkf.jed2k.exception.ErrorCode.INTERNAL_ERROR);
    }

    @Override
    public void done() {
        nodeImpl.removeTraversalAlgorithm(this);
        int asked = 0;
        for (final Observer o : results) {
            if (asked >= ASK) break;
            if (!Utils.isBit(o.getFlags(), Observer.FLAG_ALIVE)) continue;
            try {
                if (nodeImpl.getTracker() != null
                        && nodeImpl.getTracker().write(request, o.getEndpoint().toInetSocketAddress())) asked++;
            } catch (JED2KException e) {
                // next one
            }
        }
        results.clear();
    }
}

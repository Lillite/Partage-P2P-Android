package org.dkf.jed2k.kad.traversal.observer;

import org.dkf.jed2k.kad.traversal.algorithm.Traversal;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.kad.Kad2PublishRes;
import org.dkf.jed2k.protocol.kad.KadId;

/** Waits for the KADEMLIA2_PUBLISH_RES of one store (keywords, source or notes). */
public class PublishObserver extends Observer {
    private int load = -1;

    public PublishObserver(Traversal algorithm, Endpoint ep, KadId id, int portTcp, byte version) {
        super(algorithm, ep, id, portTcp, version);
    }

    @Override
    public void reply(Serializable s, Endpoint endpoint) {
        load = ((Kad2PublishRes) s).getCount().intValue();
        done();
    }

    /** Load the node reported (0-100), -1 without answer. */
    public int getLoad() { return load; }

    @Override
    public boolean isExpectedTransaction(final Serializable s) {
        return s instanceof Kad2PublishRes && ((Kad2PublishRes) s).getFileId().equals(algorithm.getTarget());
    }
}

package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.PublishListener;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.kad.traversal.observer.PublishObserver;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.kad.Kad2PublishKeysReq;
import org.dkf.jed2k.protocol.kad.KadId;

/**
 * Direct step of a Kad store: sends the same publish request (keywords, source or notes)
 * to each of the closest live nodes found, and counts the acknowledgements.
 */
public class Publish extends Direct {
    private final Serializable request;
    private final PublishListener done;
    private int stored = 0;
    private int asked = 0;

    public Publish(NodeImpl ni, KadId t, Serializable request, PublishListener done) {
        super(ni, t, null);
        this.request = request;
        this.done = done;
    }

    @Override
    public Observer newObserver(Endpoint endpoint, KadId id, int portTcp, byte version) {
        return new PublishObserver(this, endpoint, id, portTcp, version);
    }

    @Override
    public boolean invoke(Observer o) {
        asked++;
        return nodeImpl.invoke(requestFor(o.getVersion() & 0xFF), o.getEndpoint(), o);
    }

    /** RS-44: TAG_KADAICHHASHPUB goes only to nodes of Kad 9 or more (eMule's Search.cpp), never in the 0x05 fallback. */
    Serializable requestFor(int targetVersion) {
        if (request instanceof Kad2PublishKeysReq) {
            Kad2PublishKeysReq r = (Kad2PublishKeysReq) request;
            return nodeImpl.legacyKad() ? r.withoutAich() : r.forVersion(targetVersion);
        }
        return request;
    }

    @Override
    public void finished(Observer o) {
        if (o instanceof PublishObserver && ((PublishObserver) o).getLoad() >= 0) stored++;
        super.finished(o);
    }

    @Override
    public void writeFailedObserverToRoutingTable(final Observer o) {
        // a node that does not store is not necessarily dead
    }

    @Override
    public void done() {
        super.done();
        if (done != null) done.published(target, stored, asked);
    }

    /** Keyword, source and notes stores of one file share a target: the request kind tells them apart. */
    @Override
    public String getName() {
        return "[publish " + request.getClass().getSimpleName() + "]";
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}

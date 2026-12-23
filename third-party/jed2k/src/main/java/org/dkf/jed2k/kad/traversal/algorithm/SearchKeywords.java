package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.kad.traversal.observer.SearchObserver;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.kad.Kad2PublishKeysReq;
import org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.KadSearchEntry;
import org.dkf.jed2k.protocol.tag.Tag;

/**
 * Created by inkpot on 08.12.2016.
 * direct search keywords requests
 */
public class SearchKeywords extends Direct {

    private final org.dkf.jed2k.protocol.Serializable expression;
    /** Files the storing nodes skip before answering (0x7FFF at most, the 0x8000 bit flags the expression). */
    private final int startPosition;

    public SearchKeywords(final NodeImpl ni, final KadId t, final Listener listener) {
        this(ni, t, null, listener);
    }

    public SearchKeywords(final NodeImpl ni, final KadId t, final org.dkf.jed2k.protocol.Serializable expression, final Listener listener) {
        this(ni, t, expression, 0, listener);
    }

    public SearchKeywords(final NodeImpl ni, final KadId t, final org.dkf.jed2k.protocol.Serializable expression, final int startPosition, final Listener listener) {
        super(ni, t, listener);
        this.expression = expression;
        this.startPosition = Math.max(0, Math.min(startPosition, 0x7FFF));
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
        Kad2SearchKeysReq ssk = new Kad2SearchKeysReq();
        ssk.setTarget(target);
        ssk.setExpression(expression);
        ssk.setStartPos(new org.dkf.jed2k.protocol.UInt16(startPosition));
        return nodeImpl.invoke(ssk, o.getEndpoint(), o);
    }

    @Override
    public void writeFailedObserverToRoutingTable(final Observer o) {
        // do nothing since peer possibly has no information for us
    }

    @Override
    public void finished(final Observer o) {
        SearchObserver so = (SearchObserver) o;

        // generate publish sources request from search result
        if (so.getEntries() != null) {
            Kad2PublishKeysReq res = new Kad2PublishKeysReq();
            res.setKeywordId(o.getId());
            for(final KadSearchEntry kse: so.getEntries()) {
                // inject endpoint into search result entry - it will be used as source host in KAD storage
                kse.getInfo().add(Tag.tag(Tag.TAG_SOURCEIP, null, o.getEndpoint().getIP()));
                res.getSources().add(kse);
            }

            nodeImpl.process(res, null);
        }

        super.finished(o);
    }

    /** #235: one search of this target at a time (its answers name only the target). */
    @Override
    public boolean exclusiveTarget() { return true; }
}
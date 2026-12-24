package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.Utils;
import org.dkf.jed2k.kad.KadTuning;
import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.kad.traversal.observer.SearchObserver;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.KadSearchEntry;

import java.util.LinkedList;
import java.util.List;

/**
 * Created by apavlov on 09.12.16.
 * non-reqursive algorithms just to send data to target nodes
 */
public abstract class Direct extends Traversal {
    protected List<KadSearchEntry> accum = new LinkedList<>();
    protected Listener sink;

    public Direct(NodeImpl ni, KadId t, final Listener listener) {
        super(ni, t);
        sink = listener;
    }

    /**
     * can't add entry to that algorithm at all
     * @param id
     * @param addr
     * @param flags
     */
    @Override
    public void addEntry(final KadId id, final Endpoint addr, byte flags, int portTcp, byte version) {
        assert false;
    }

    /**
     * directly add nodes to results list to request them
     * @param ep endpoint ip+port
     * @param id kad id of node
     */
    public void addNode(final Endpoint ep, final KadId id, int portTcp, byte version) {
        results.add(newObserver(ep, id, portTcp, version));
        numTargetNodes = results.size();    // make sure we will request all results
    }

    @Override
    public void finished(final Observer o) {
        // TODO - refactor this bad code!
        // avoid search's call specific
        if (o instanceof SearchObserver) {
            SearchObserver so = (SearchObserver) o;
            assert so != null;

            if (so.getEntries() != null) {
                accum.addAll(so.getEntries());
                // results as they come (VF-20): the application may show them before the end
                if (sink instanceof org.dkf.jed2k.kad.PartialListener && !so.getEntries().isEmpty()) {
                    try {
                        ((org.dkf.jed2k.kad.PartialListener) sink).partial(new java.util.ArrayList<>(so.getEntries()));
                    } catch (RuntimeException e) {
                        // a listener's failure must not stop the search
                    }
                }
            }

        }

        super.finished(o);
    }

    @Override
    public boolean isBackground() { return sink != null && sink.isBackground(); }

    @Override
    public void resumed() { if (sink != null) sink.started(); }

    @Override
    public void queued() { if (sink != null) sink.waiting(); }

    @Override
    public void dropped() { if (sink != null) sink.process(new java.util.ArrayList<>()); }

    /** RS-34: nodes of this step asked a second time. */
    private final java.util.Set<KadId> retried = new java.util.HashSet<>();

    /** RS-34: searches (keywords, sources, notes) ask a close mute node once more; a store does not. */
    protected boolean retriesMute() { return false; }

    /**
     * RS-34: one of the closest storing nodes did not answer at all (no late answer either): its
     * request or the answer was lost, so it is asked once more, a single time per node and search.
     */
    @Override
    public void failed(final Observer o, int flags) {
        if (KadTuning.retryMute && retriesMute() && !Utils.isBit(flags, SHORT_TIMEOUT) && !Utils.isBit(flags, PREVENT_REQUEST) && !o.isExtra()
                && retried.size() < KadTuning.RETRY_CLOSEST && closestPosition(o) < KadTuning.RETRY_CLOSEST && retried.add(o.getId())) {
            Observer again = newObserver(o.getEndpoint(), o.getId(), o.getPortTcp(), o.getVersion());
            again.setExtra(true);
            results.add(again);
            // one request more than planned (addNode already plans every node of the step)
            numTargetNodes++;
            KadTuning.muteRetried.incrementAndGet();
        }
        super.failed(o, flags);
    }

    /** Rank of [o] among the first requests of this step (closest first), extra ones left out. */
    private int closestPosition(final Observer o) {
        int i = 0;
        for (final Observer r : results) {
            if (r.isExtra()) continue;
            if (r == o) return i;
            i++;
        }
        return Integer.MAX_VALUE;
    }

    @Override
    public void done() {
        super.done();
        if (sink != null) sink.process(accum);
    }
}

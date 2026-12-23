package org.dkf.jed2k.kad.traversal.algorithm;

import org.dkf.jed2k.Utils;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.Filter;
import org.dkf.jed2k.kad.KadTuning;
import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.kad.NodeEntry;
import org.dkf.jed2k.kad.NodeImpl;
import org.dkf.jed2k.kad.traversal.observer.FindDataObserver;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.ObserverCompareRef;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Created by inkpot on 07.12.2016.
 */
public abstract class FindData extends Traversal {

    public static final byte KADEMLIA_FIND_NODE = (byte)0x0b;
    public static final byte KADEMLIA_FIND_VALUE = (byte)0x02;
    public static final byte KADEMLIA_STORE = (byte)0x04;
    /** RS-3: eMule's KADEMLIA_FIND_VALUE_MORE (opcodes.h: KADEMLIA_FIND_NODE), 11 contacts instead of 2. */
    public static final byte KADEMLIA_FIND_VALUE_MORE = KADEMLIA_FIND_NODE;
    /** eMule asks for more contacts once 3 × KADEMLIA_FIND_VALUE nodes were tried (Search.cpp, JumpStart). */
    private static final int MORE_AFTER_TRIED = 6;
    /** RS-4: fewer nodes than this within the tolerance: the direct step keeps every node, as before. */
    private static final int TOLERANCE_MIN_NODES = 3;
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(FindData.class);

    protected long size = 0;
    protected final Listener sink;
    /** RS-3: KADEMLIA_FIND_VALUE_MORE sent once per lookup, as eMule (pRequestedMoreNodesContact). */
    private boolean askedMore = false;

    public FindData(final NodeImpl ni, final KadId t, long size, final Listener l) {
        super(ni, t);
        this.size = size;
        this.sink = l;
        fillFromTable();
    }

    /** The 50 known nodes closest to the target (again when a search that waited starts, #235). */
    private void fillFromTable() {
        results.clear();
        List<NodeEntry> nodes = nodeImpl.getTable().forEach(new Filter<NodeEntry>() {
            @Override
            public boolean allow(NodeEntry nodeEntry) {
                return true;
            }
        }, null);

        Collections.sort(nodes, new Comparator<NodeEntry>() {
            @Override
            public int compare(NodeEntry o1, NodeEntry o2) {
                return KadId.compareRef(o1.getId(), o2.getId(), target);
            }
        });

        for(int i = 0; i < Math.min(50, nodes.size()); ++i) {
            final NodeEntry e = nodes.get(i);
            results.add(newObserver(e.getEndpoint(), e.getId(), e.getPortTcp(), e.getVersion()));
        }

        boolean sorted = Utils.isSorted(results, new ObserverCompareRef(target));

        assert sorted;

        log.debug("[find data] for {} initial size {}", getTarget(), results.size());
    }

    /**
     *
     * @param req request packet
     */
    protected abstract void update(final Kad2Req req);

    protected abstract Direct newTraversal() throws JED2KException;

    /** Most nodes the direct step contacts (publishing stores on the closest few only). */
    protected int maxDirectNodes() { return Integer.MAX_VALUE; }

    /** Store only on nodes that answered during the lookup. */
    protected boolean directOnlyAlive() { return false; }

    @Override
    public Observer newObserver(final Endpoint endpoint, final KadId id, int portTcp, byte version) {
        return new FindDataObserver(this, endpoint, id, portTcp, version);
    }

    @Override
    public boolean isBackground() { return sink != null && sink.isBackground(); }

    /** #235: the routing table changed while this search waited: start from today's closest nodes. */
    @Override
    public void resumed() {
        fillFromTable();
        if (sink != null) sink.started();
    }

    @Override
    public void queued() { if (sink != null) sink.waiting(); }

    @Override
    public void dropped() { if (sink != null) sink.process(new java.util.ArrayList<>()); }

    /** The lookup asks for values with KADEMLIA_FIND_VALUE (keywords, notes); jed2k source lookups ask with FIND_NODE and are left as before. */
    private boolean findsValue() {
        Kad2Req req = new Kad2Req();
        update(req);
        return req.getSearchType() == KADEMLIA_FIND_VALUE;
    }

    @Override
    protected void addRequests() {
        if (KadTuning.findValueMore && !askedMore && findsValue()) askMoreIfClosestDead();
        super.addRequests();
    }

    /**
     * RS-3, eMule's Search.cpp (JumpStart): once 6 nodes were tried, if the 2 closest tried ones did
     * not answer, the closest one that answered is asked again, for 11 contacts: the closest live
     * nodes may only have been the dead ones' duplicates in the 2-contact answers.
     */
    private void askMoreIfClosestDead() {
        int tried = 0;
        int closestDead = 0;
        Observer closestAlive = null;
        for (final Observer o : results) {
            if (!Utils.isBit(o.getFlags(), Observer.FLAG_QUERIED)) continue;
            tried++;
            boolean alive = Utils.isBit(o.getFlags(), Observer.FLAG_ALIVE);
            boolean dead = Utils.isBit(o.getFlags(), Observer.FLAG_FAILED) || Utils.isBit(o.getFlags(), Observer.FLAG_SHORT_TIMEOUT);
            if (tried <= 2) {
                if (!dead || alive) return;
                closestDead++;
            } else if (alive && closestAlive == null) {
                closestAlive = o;
            }
        }
        if (closestDead < 2 || tried < MORE_AFTER_TRIED || closestAlive == null) return;
        askedMore = true;
        Observer more = newObserver(closestAlive.getEndpoint(), closestAlive.getId(), closestAlive.getPortTcp(), closestAlive.getVersion());
        more.setExtra(true);
        more.setFlags(more.getFlags() | Observer.FLAG_QUERIED);
        Kad2Req req = new Kad2Req();
        req.setReceiver(closestAlive.getId());
        req.setTarget(target);
        req.setSearchType(KADEMLIA_FIND_VALUE_MORE);
        if (nodeImpl.invoke(req, closestAlive.getEndpoint(), more)) {
            ++invokeCount;
            KadTuning.moreAsked.incrementAndGet();
            log.debug("[find data] {} closest nodes dead, asked {} for more contacts", target, closestAlive.getEndpoint());
        }
    }

    /**
     * RS-4: the nodes of the direct step, eMule's way: only those within SEARCHTOLERANCE of the
     * target (Search.cpp, StorePacket), the ones that store the keyword; all of them when fewer than
     * 3 are (a thin routing table), as before.
     */
    private List<Observer> directNodes() {
        if (!KadTuning.directTolerance || !findsValue()) return results;
        List<Observer> within = new java.util.ArrayList<>();
        for (final Observer o : results) {
            if (KadId.distanceTop32(o.getId(), target) <= KadId.SEARCH_TOLERANCE) within.add(o);
        }
        if (within.size() < TOLERANCE_MIN_NODES) return results;
        KadTuning.directOutside.addAndGet(results.size() - within.size());
        return within;
    }

    @Override
    public boolean invoke(final Observer o) {
        assert o != null;
        Kad2Req req = new Kad2Req();
        req.setReceiver(o.getId());
        req.setTarget(target);
        update(req);
        return nodeImpl.invoke(req, o.getEndpoint(), o);
    }

    @Override
    public void done() {
        nodeImpl.removeTraversalAlgorithm(this);

        try {
            Direct d = newTraversal();
            InetSocketAddress sa = nodeImpl.getStoragePoint();

            if (sa != null && !directOnlyAlive()) {
                Endpoint sp = Endpoint.fromInet(sa);
                log.debug("[find data] add router node to search {}", sp);
                d.addNode(sp, target, sp.getPort(), (byte)0);
            }

            int added = 0;
            for(final Observer o: directNodes()) {
                if (added >= maxDirectNodes()) break;
                // do not request failed nodes now (a node only held back by its lookup limit is not dead:
                // its keyword search counter is apart)
                if ((!Utils.isBit(o.getFlags(), Observer.FLAG_FAILED) || o.isHeld())
                        && (!directOnlyAlive() || Utils.isBit(o.getFlags(), Observer.FLAG_ALIVE))) {
                    d.addNode(o.getEndpoint(), o.getId(), o.getPortTcp(), o.getVersion());
                    added++;
                }
            }

            // the step keeps this lookup's turn on the target (#235)
            d.setContinuation();
            d.start();
            log.debug("[find data] direct search started {}", target);
        } catch(JED2KException e) {
            log.error("[find data] unable to start search sources algorithm {}", e);
        } finally {
            results.clear();
        }
    }
}

package org.dkf.jed2k;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Endpoint;
import org.slf4j.Logger;

import java.util.*;

/**
 * peers management class - choose peer for connection
 * extends AbstractCollection for unit testing purposes
 */
public class Policy extends AbstractCollection<Peer> {
    public static final int MAX_PEER_LIST_SIZE = 100;
    public static final int MIN_RECONNECT_TIMEOUT = 10;
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(Policy.class);
    private int roundRobin = 0;
    private ArrayList<Peer> peers = new ArrayList<Peer>();
    private Transfer transfer = null;
    private Random rnd = new Random();

    public Policy(Transfer t) {
        transfer = t;
    }

    public boolean isConnectCandidate(final Peer pe) {
        assert(pe != null);
        // TODO - use fail count parameter here
        return !(pe.hasConnection() || !pe.isConnectable() || pe.getFailCount() > 10 || pe.lowId)
                && (transfer == null || (transfer.canReach(pe) && !transfer.isBlocked(pe) && transfer.mayConnect(pe)));
    }

    public boolean isEraseCandidate(Peer pe) {
        if (pe.hasConnection() || isConnectCandidate(pe)) return false;
        return pe.getFailCount() > 0;
    }

    Peer get(Endpoint endpoint) {
        for(Peer p: peers) {
            if (p.getEndpoint().equals(endpoint)) return p;
        }

        return null;
    }

    public boolean addPeer(Peer p) throws JED2KException {
        assert(p != null);

        int insertPos = Collections.binarySearch(peers, p);
        if (insertPos < 0) {
            // a source dropped a moment ago is not taken back from the next server or exchange answer
            if (transfer != null && transfer.wasDropped(p.getEndpoint())) return false;
            int max = maxPeers();
            boolean full = (max != 0 && peers.size() >= max) || (transfer != null && transfer.globalLimitReached());
            if (full) {
                erasePeers();
                full = (max != 0 && peers.size() >= max) || (transfer != null && transfer.globalLimitReached());
                if (full) throw new JED2KException(ErrorCode.PEER_LIMIT_EXEEDED);
                insertPos = Collections.binarySearch(peers, p);
            }
        }

        // update peer source flag
        if (insertPos >= 0) {
            Peer old = peers.get(insertPos);
            old.setSourceFlag(old.getSourceFlag() | p.getSourceFlag());
            if (p.userHash != null) { old.userHash = p.userHash; old.cryptOptions = p.cryptOptions; }
            if (!p.lowId) old.lowId = false;
            return false;
        }

        peers.add(((insertPos + 1)*-1), p);
        return true;
    }

    /**
     * try to remove some peers from list
     */
    public void erasePeers() {

        int max = maxPeers();
        if (max == 0 || peers.isEmpty()) return;

        int eraseCandidate = -1;

        int roundRobin = rnd.nextInt(peers.size());
        assert roundRobin >=0;
        assert roundRobin < peers.size();

        int lowWatermark = max * 95 / 100;
        if (lowWatermark == max) --lowWatermark;

        for (int iterations = Math.min(peers.size(), 300); iterations > 0; --iterations)
        {
            if (peers.size() < lowWatermark) break;
            if (roundRobin == peers.size()) roundRobin = 0;

            Peer pe = peers.get(roundRobin);
            int current = roundRobin;

            // check pe is erase candidate or we already have erase candidate and it not better than pe for erase
            if (isEraseCandidate(pe) && (eraseCandidate == -1 || !comparePeerErase(peers.get(eraseCandidate), pe))) {
                if (shouldEraseImmediately(pe)) {
                    if (eraseCandidate > current) eraseCandidate--;
                    assert current >= 0;
                    assert current < peers.size();
                    peers.remove(current);
                } else eraseCandidate = current;
            }

            ++roundRobin;
        }

        if (eraseCandidate > -1)
        {
            assert(eraseCandidate >= 0 && eraseCandidate < peers.size());
            peers.remove(eraseCandidate);
        }
    }

    /**
     *
     * @param lhs
     * @param rhs
     * @return true if lhs better connect candidate than rhs
     */
    boolean comparePeers(Peer lhs, Peer rhs) {
        // prefer peers with lower failcount
        if (lhs.getFailCount() != rhs.getFailCount())
            return lhs.getFailCount() < rhs.getFailCount();

        // Local peers should always be tried first
        boolean lhsLocal = Utils.isLocalAddress(lhs.getEndpoint());
        boolean rhsLocal = Utils.isLocalAddress(rhs.getEndpoint());
        if (lhsLocal != rhsLocal) {
            return lhsLocal;
        }

        if (lhs.getLastConnected() != rhs.getLastConnected())
            return lhs.getLastConnected() < rhs.getLastConnected();


        if (lhs.getNextConnection() != rhs.getNextConnection())
            return lhs.getNextConnection() < rhs.getNextConnection();

        // CX-24: among sources otherwise equal (at start: none tried yet), the ones that were fast
        // last time come first, then those that had a better place in their queue. Only the order
        // changes: every source is still tried, and nothing sent to anyone changes.
        if (lhs.knownSpeed != rhs.knownSpeed) return lhs.knownSpeed > rhs.knownSpeed;
        int lhsPlace = lhs.knownRank > 0 ? lhs.knownRank : Integer.MAX_VALUE;
        int rhsPlace = rhs.knownRank > 0 ? rhs.knownRank : Integer.MAX_VALUE;
        if (lhsPlace != rhsPlace) return lhsPlace < rhsPlace;

        int lhsRank = getSourceRank(lhs.getSourceFlag());
        int rhsRank = getSourceRank(rhs.getSourceFlag());
        if (lhsRank != rhsRank) return lhsRank > rhsRank;

        return false;
    }

    /**
     *
     * @param lhs - Peer
     * @param rhs - Peer
     * @return true if lhs better erase candidate than rhs
     */
    boolean comparePeerErase(Peer lhs, Peer rhs) {
        assert(!lhs.hasConnection());
        assert(!rhs.hasConnection());

        // primarily, prefer getting rid of peers we've already tried and failed
        if (lhs.getFailCount() != rhs.getFailCount())
            return lhs.getFailCount() > rhs.getFailCount();

        boolean lhsResumeDataSource = (lhs.getSourceFlag() & PeerInfo.RESUME) == PeerInfo.RESUME;
        boolean rhsResumeDataSource = (rhs.getSourceFlag() & PeerInfo.RESUME) == PeerInfo.RESUME;

        // prefer to drop peers whose only source is resume data
        if (lhsResumeDataSource != rhsResumeDataSource) {
            return lhsResumeDataSource;
        }

        if (lhs.connectable != rhs.connectable) {
            return !lhs.connectable;
        }

        return false;
    }

    /**
     *
     * @param sessionTime - current session time in seconds
     * @return candidate for connection or null if hadn't found candidates
     */
    public Peer findConnectCandidate(long sessionTime) {
        int candidate = -1;
        int eraseCandidate = -1;
        if (roundRobin >= peers.size()) roundRobin = 0;
        for(int iteration = 0; iteration < Math.min(peers.size(), 300); ++iteration) {
            if (roundRobin >= peers.size()) roundRobin = 0;
            Peer pe = peers.get(roundRobin);
            assert(pe != null);
            int current = roundRobin;

            if (peers.size() > maxPeers()) {
                if (isEraseCandidate(pe) && (eraseCandidate == -1 || !comparePeerErase(peers.get(eraseCandidate), pe))) {
                    if (shouldEraseImmediately(pe)) {
                        if (eraseCandidate > current) --eraseCandidate;
                        if (candidate > current) --candidate;
                        peers.remove(current);
                        continue;
                    }
                    else eraseCandidate = current;
                }
            }

            ++roundRobin;
            if (!isConnectCandidate(pe)) continue;
            if (candidate != -1 && comparePeers(peers.get(candidate), pe)) continue;
            // not before the time set for it (a source that queued us is asked again 29 min later)
            if (pe.getNextConnection() != 0 && pe.getNextConnection() > sessionTime) continue;
            // 10 seconds timeout for each fail
            if (pe.getLastConnected() != 0 && (sessionTime < pe.getLastConnected() + Time.seconds(pe.getFailCount() + 1)*MIN_RECONNECT_TIMEOUT)) continue;
            candidate = current;
        }

        if (eraseCandidate != -1) {
            if (candidate > eraseCandidate) --candidate;
            peers.remove(eraseCandidate);
        }

        if (candidate == -1) return null;
        return peers.get(candidate);
    }


    public boolean connectOnePeer(long sessionTime) throws JED2KException {
        Peer peerInfo = findConnectCandidate(sessionTime);
        if (peerInfo != null) {
            log.debug("[policy] connect peer {}", peerInfo);
            assert isConnectCandidate(peerInfo);
            assert peerInfo.isConnectable();
            transfer.connectoToPeer(peerInfo);
            return peerInfo.hasConnection();
        }

        return false;
    }

    /** Sources this file may keep: its own limit, else the session's (tests without a transfer: 100). */
    int maxPeers() {
        return transfer == null ? MAX_PEER_LIST_SIZE : transfer.sourceLimit();
    }

    /**
     * Drops the useless sources (not connected): no needed part for too long, full queue, rank too
     * high, or failing again and again. Returns the endpoints dropped.
     */
    public List<Endpoint> dropUseless(long now, Settings s) { return dropUseless(now, s, -1); }

    /** As above; [noNeededMinutes] ≥ 0 is the file's own delay (0: never), instead of the global one. */
    public List<Endpoint> dropUseless(long now, Settings s, int noNeededMinutes) {
        int nn = noNeededMinutes >= 0 ? noNeededMinutes : s.dropNoNeededMinutes;
        List<Endpoint> dropped = new ArrayList<Endpoint>();
        Iterator<Peer> it = peers.iterator();
        while (it.hasNext()) {
            Peer p = it.next();
            if (p.hasConnection()) continue;
            boolean drop = false;
            if (nn > 0 && p.noNeededSince != 0 && now - p.noNeededSince > Time.minutes(nn)) drop = true;
            if (s.dropFullQueue && p.queueFull) drop = true;
            if (s.dropRankAbove > 0 && p.queueRank > s.dropRankAbove) drop = true;
            if (p.getFailCount() > 10) drop = true;
            if (drop) {
                dropped.add(p.getEndpoint());
                it.remove();
            }
        }
        if (roundRobin >= peers.size()) roundRobin = 0;
        return dropped;
    }

    /** The user's one-gesture drop: every source (not connected) of one kind. */
    public List<Endpoint> dropKind(int kind, int rank) {
        List<Endpoint> dropped = new ArrayList<Endpoint>();
        Iterator<Peer> it = peers.iterator();
        while (it.hasNext()) {
            Peer p = it.next();
            if (p.hasConnection()) continue;
            boolean drop;
            switch (kind) {
                case Transfer.DROP_NO_NEEDED: drop = p.noNeededSince != 0; break;
                case Transfer.DROP_FULL_QUEUE: drop = p.queueFull; break;
                case Transfer.DROP_HIGH_RANK: drop = rank > 0 && p.queueRank > rank; break;
                case Transfer.DROP_FAILING: drop = p.getFailCount() > 0; break;
                default: drop = false;
            }
            if (drop) {
                dropped.add(p.getEndpoint());
                it.remove();
            }
        }
        if (roundRobin >= peers.size()) roundRobin = 0;
        return dropped;
    }

    /** Removes one source (the user's choice, or a ban). */
    public boolean remove(Endpoint ep) {
        int pos = Collections.binarySearch(peers, new Peer(ep));
        if (pos < 0 || peers.get(pos).hasConnection()) return false;
        peers.remove(pos);
        if (roundRobin >= peers.size()) roundRobin = 0;
        return true;
    }

    /**
     * CX-66: the phone is on another network. The sources lost within the last [windowMs], or called
     * in vain meanwhile, were lost with the old one: they may be called at once, without a failure
     * against them, and those that were sending come first. One that set a time for the next ask
     * (queued, turn over) keeps it: eMule bans whoever asks too often.
     */
    void networkChanged(long now, long windowMs) {
        for (Peer p : peers) {
            if (p.hasConnection() || p.getLastConnected() == 0 || now - p.getLastConnected() > windowMs) continue;
            if (p.getNextConnection() > now || !p.mayRecall(now)) continue;
            p.setFailCount(0);
            p.setLastConnected(0);
            if (p.runPeakSpeed > p.knownSpeed) p.knownSpeed = p.runPeakSpeed;
        }
    }

    public void conectionClosed(PeerConnection c, long sessionTime) {
        Peer p = c.getPeer();
        if (p == null) return;
        p.setConnection(null);
        p.setLastConnected(sessionTime);
        if (c.isFailed()) p.setFailCount(p.getFailCount() + 1);
        if (!p.isConnectable()) peers.remove(p);
    }

    public void setConnection(Peer p, PeerConnection c) {
        assert(c != null);
        assert(p != null);
        p.setConnection(c);
    }

    private boolean shouldEraseImmediately(Peer p) {
        return (p.getSourceFlag() & PeerInfo.RESUME) == PeerInfo.RESUME;
    }

    @Override
    public Iterator<Peer> iterator() {
        return peers.iterator();
    }

    @Override
    public int size() {
        return peers.size();
    }

    /**
     * slow version of connect candidates counter O(n)
     * @return
     */
    public int numConnectCandidates() {
        int res = 0;
        if (!transfer.isFinished()) {
            for (final Peer p : peers) {
                if (isConnectCandidate(p) && !isEraseCandidate(p)) ++res;
            }
        }
        return res;
    }

    /** {@link #numConnectCandidates} > 0, without looking at every source. */
    boolean hasConnectCandidate() {
        if (!transfer.isFinished()) for (final Peer p : peers) if (isConnectCandidate(p)) return true;
        return false;
    }

    /** VT-E7: sources never contacted yet, and that can be; counted up to [enough]. */
    int neverTried(int enough) {
        int res = 0;
        for (final Peer p : peers) {
            if (res >= enough) break;
            if (p.getFailCount() == 0 && p.getLastConnected() == 0 && p.getNextConnection() == 0 && isConnectCandidate(p)) ++res;
        }
        return res;
    }

    public void newConnection(PeerConnection c) throws JED2KException {
        Peer p = get(c.getEndpoint());

        if (p != null) {
            // some actions here
            if (p.hasConnection()) {
                // stupid, but simply throw exception here
                throw new JED2KException(ErrorCode.DUPLICATE_PEER_CONNECTION);
            }
        }
        else {
            p = new Peer(c.getEndpoint(), false, 0);
            if (!addPeer(p)) {
                throw new JED2KException(ErrorCode.DUPLICATE_PEER);
            }
        }

        assert(p != null);
        p.cameToUs = true;
        p.setConnection(c);
        c.setPeer(p);
    }

    public int getSourceRank(int sourceBitmask) {
        int ret = 0;
        if (Utils.isBit(sourceBitmask, PeerInfo.SERVER)) ret |= 1 << 5;
        if (Utils.isBit(sourceBitmask, PeerInfo.DHT)) ret |= 1 << 4;
        if (Utils.isBit(sourceBitmask, PeerInfo.INCOMING)) ret |= 1 << 3;
        if (Utils.isBit(sourceBitmask, PeerInfo.RESUME)) ret |= 1 << 2;
        if (Utils.isBit(sourceBitmask, PeerInfo.SX)) ret |= 1 << 1;
        if (Utils.isBit(sourceBitmask, PeerInfo.SAVED)) ret |= 1;
        return ret;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("policy transfer: ").append(transfer!=null?transfer.getHash().toString():"?").append(" peers: ");
        for(final Peer p: peers) {
            sb.append(p.toString());
        }

        return sb.toString();
    }

    public Peer findPeer(final Endpoint ep) {
        int pos = Collections.binarySearch(peers, new Peer(ep));
        if (pos >= 0) return peers.get(pos);
        return null;
    }
}


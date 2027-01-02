package org.dkf.jed2k;

import org.dkf.jed2k.alert.*;
import org.dkf.jed2k.data.PieceBlock;
import org.dkf.jed2k.disk.AsyncHash;
import org.dkf.jed2k.disk.AsyncRelease;
import org.dkf.jed2k.disk.AsyncRestore;
import org.dkf.jed2k.disk.PieceManager;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.BitField;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.TransferResumeData;
import org.slf4j.Logger;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.*;

public class Transfer {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(Transfer.class);
    public static long INVALID_ETA = -1;

    /**
     * transfer's file getHash
     */
    private Hash hash;

    private long createTime;

    /**
     * transfer's file dataSize
     */
    private long size;

    /**
     * num pieces in file
     */
    private int numPieces;

    /**
     * transfer's statistics object
     */
    private Statistics stat = new Statistics();

    /**
     * piece requester
     */
    private PiecePicker picker;

    /**
     * peers selector
     */
    private Policy policy;


    private Session session;

    private boolean pause = false;
    private boolean abort = false;
    private HashSet<PeerConnection> connections = new HashSet<PeerConnection>();

    /**
     * session time when new peers request will be executed
     */
    private long nextTimeForSourcesRequest = 0;

    /**
     * session time when new peers request to KAD will be executed
     */
    private long nextTimeForDhtSourcesRequest = 0;

    /** RS-86: Kad searches made while the file had connections (eMule's 1 h, 2 h... spacing), and when the next may start. */
    private int kadSearchesWithSources = 0;
    private long nextKadSearchWithSources = 0;

    /**
     * disk io
     */
    private PieceManager pm = null;

    /**
     * hashes of file's pieces
     */
    ArrayList<Hash> hashSet = new ArrayList<Hash>();

    /**
     * true if transfer has new state which wasn't written
     */
    private boolean needSaveResumeData = false;

    private TransferStatus.TransferState state = TransferStatus.TransferState.LOADING_RESUME_DATA;

    /** Blocks received before the restart: those whose reading back has not started, and all those not done. */
    private final ArrayDeque<PieceBlock> toRestore = new ArrayDeque<PieceBlock>();
    private final LinkedHashSet<PieceBlock> restoring = new LinkedHashSet<PieceBlock>();
    private boolean restoreFailed = false;

    private SpeedMonitor speedMon = new SpeedMonitor(30);

    // ---- download options (eMule) ----
    public static final int PRIO_LOW = 0, PRIO_NORMAL = 1, PRIO_HIGH = 2;
    /** Download priority: which file gets connections and shared sources first. */
    public volatile int priority = PRIO_NORMAL;
    /** eMule's "auto" priority: high for rare files, low for common ones. */
    public volatile boolean autoPriority = false;
    /** Sources kept for this file (0: the session's limit). */
    public volatile int maxSources = 0;
    /** A4AF: sources that also have other files are asked for this one first. */
    public volatile boolean a4afAuto = false;
    private long nextDropCheck = 0;

    public Transfer(Session s, final AddTransferParams atp) throws JED2KException {
        assert(s != null);
        this.hash = atp.getHash();
        this.createTime = atp.getCreateTime().longValue();
        this.size = atp.getSize().longValue();
        assert(hash != null);
        assert(size != 0);
        numPieces = Utils.divCeil(this.size, Constants.PIECE_SIZE).intValue();
        int blocksInLastPiece = Utils.blocksInLastPiece(size);
        session = s;
        log.debug("created transfer {} dataSize {}", this.hash, this.size);

        pause = (atp.getPaused().byteValue() != 0);
        // create piece picker always now
        picker = new PiecePicker(numPieces, blocksInLastPiece);
        policy = new Policy(this);
        pm = new PieceManager(atp.getHandler(), numPieces, blocksInLastPiece, s.heldBlocks);

        if (atp.resumeData.haveData()) {
            restore(atp.resumeData.getData());
        } else {
            setState(TransferStatus.TransferState.DOWNLOADING);
            /**
             * on start new transfer we need to save resume data to avoid transfer lost if session will interrupted
             */
            needSaveResumeData = true;
        }

        session.pushAlert(new TransferAddedAlert(this.hash));
    }

    /**
     * for testing purposes only
     * @param atp transfer parameters
     * @param picker external picker
     */
    public Transfer(final AddTransferParams atp, final PiecePicker picker) {
        this.hash = atp.getHash();
        this.size = atp.getSize().longValue();
        numPieces = Utils.divCeil(this.size, Constants.PIECE_SIZE).intValue();
        this.session = null;
        this.picker = picker;
    }

    /**
     * restore transfer's state using saved resume data
     * set have pieces directly into picker
     * restore partial pieces using step by step: allocate buffer -> async restore -> precess result
     * @param rd resume data
     */
    void restore(final TransferResumeData rd) throws JED2KException {
        setHashSet(this.hash, rd.hashes);

        for(int i = 0; i < rd.pieces.size(); ++i) {
            if (rd.pieces.getBit(i)) picker.restoreHave(i);
        }

        // every block is taken out of the picker now: none is asked again while it waits its turn
        for(final PieceBlock b: rd.downloadedBlocks) {
            if (picker.havePiece(b.pieceIndex) || !restoring.add(b)) continue;
            picker.downloadPiece(b.pieceIndex);
            picker.markAsWriting(b);
            toRestore.add(b);
        }
        if (toRestore.isEmpty()) setState(TransferStatus.TransferState.DOWNLOADING);
        else setState(TransferStatus.TransferState.LOADING_RESUME_DATA);
        restoreNext();

        if (isFinished()) {
            // for finished transfers no need to save resume data
            setState(TransferStatus.TransferState.FINISHED);
            needSaveResumeData = false;
        }
    }

    /**
     * Reads the blocks already received back from the file, as many at once as there are buffers;
     * called again as buffers come back. Blocks past the pool's size used to be dropped and
     * downloaded again.
     */
    private void restoreNext() {
        // the file could not be read (card taken out...): the rest waits, still known, until the user resumes
        if (abort || (restoreFailed && pause)) return;
        restoreFailed = false;
        while (!toRestore.isEmpty() && session.hasPoolBuffer()) {
            ByteBuffer buffer;
            try {
                buffer = session.allocatePoolBuffer();
            } catch(JED2KException e) {
                log.warn("[transfer] restore waits, no buffer: {}", e.toString());
                return;
            }
            asyncRestoreBlock(toRestore.poll(), buffer);
        }
    }

    /** The file ends before [last]: the blocks after it are not there either, they are downloaded again. */
    private void forgetRestoreAfter(final PieceBlock last) {
        for (Iterator<PieceBlock> it = toRestore.iterator(); it.hasNext(); ) {
            PieceBlock b = it.next();
            if (b.compareTo(last) < 0) continue;
            it.remove();
            restoring.remove(b);
            picker.abortDownload(b, null);
        }
    }

    /** Some block of this piece was received before the restart and is not read back yet. */
    private boolean isRestoring(int pieceIndex) {
        for (PieceBlock b : restoring) if (b.pieceIndex == pieceIndex) return true;
        return false;
    }

    /** Hashes a piece whose blocks all came, unless some still have to be read back (it follows then). */
    void hashWhenRestored(int pieceIndex) {
        if (abort) return; // removed meanwhile: its file is closed
        if (!isRestoring(pieceIndex)) session.submitDiskTask(new AsyncHash(this, pieceIndex));
    }

    public Hash getHash() {
        return hash;
    }

    public long getCreateTime() {
        return createTime;
    }

    public long size() {
        return this.size;
    }

    public int numHave() {
        return (picker != null)?picker.numHave():numPieces;
    }

    /** Our parts as eMule writes them (OP_REASKFILEPING, file status): a bit per part we have. */
    public org.dkf.jed2k.protocol.BitField partStatus() {
        org.dkf.jed2k.protocol.BitField b = new org.dkf.jed2k.protocol.BitField(numPieces());
        if (hasPicker()) {
            for (int i = 0; i != picker.numPieces(); ++i) if (picker.havePiece(i)) b.setBit(i);
        }
        return b;
    }

    /** Complete sources known for the file (eMule's m_nCompleteSourcesCount); 0 when unknown. */
    public int completeSources() {
        return 0;
    }

    public int numPieces() {
        return numPieces;
    }

    /**
     * TODO - possibly this method will be useful for upload mode, but now it is useless since isSeed is equal isFinished
     * transfer in seed mode - it has all pieces
     * @return true if all pieces had been downloaded
     */
    //boolean isSeed() {
    //    return (picker == null) || (picker.numHave() == picker.numPieces());
    //}

    /**
     *
     * @return true if transfer has all pieces
     */
    public boolean isFinished() {
        return (picker == null) || (picker.numHave() == picker.numPieces());
        //return numPieces() - picker.numHave() == 0;
    }

    void weHave(int pieceIndex) {
        assert(picker != null);
        picker.weHave(pieceIndex);
    }

    final boolean isPaused() {
        return pause;
    }

    final boolean isAborted() {
        return abort;
    }

    /** Asks a server that just logged in for sources, whatever the timer says. */
    void requestSourcesFrom(final ServerConnection sc) {
        if (!isPaused() && !isAborted() && !isFinished()) sc.sendFileSourcesRequest(hash, size);
    }

    /** RS-86: a file with connections but fewer sources than its limit, due at [now], with room in the session's pace. */
    boolean wantsKadSourcesWithConnections(long now) {
        boolean active = !isPaused() && !isAborted() && !isFinished() && session != null;
        // the cheap checks first: Kad's state is read only when the file is due
        if (!active || !KadFileSearchPace.due(true, now, nextKadSearchWithSources, numSources(), KadFileSearchPace.udpLimit(sourceLimit()))) return false;
        return session.kadReady() && session.kadFilePace.tryStart(now);
    }

    final boolean wantMorePeers() {
        return !isPaused() && !isFinished() && session.hasNetwork() && policy.hasConnectCandidate();
    }

    /** CX-66, see {@link Policy#networkChanged}. */
    void networkChanged(long now, long windowMs) { policy.networkChanged(now, windowMs); }

    void addStats(Statistics s) {
        stat.add(s);
    }

    final void addPeer(Endpoint endpoint, int sourceFlag, byte[] userHash, int cryptOptions) throws JED2KException {
        if (session.blocked(endpoint)) return;
        Peer p = new Peer(endpoint, true, sourceFlag);
        p.userHash = userHash;
        p.cryptOptions = cryptOptions;
        if (policy.addPeer(p)) session.contactsWaiting = true;
    }

    /** VT-E7: sources that were never contacted, and can be; counted up to [enough]. */
    int neverTried(int enough) { return policy.neverTried(enough); }

    /** Priority used now (auto: from the number of sources, like eMule: ≤ 100 high, < 200 normal). */
    public int effectivePriority() {
        if (!autoPriority) return priority;
        int n = policy.size();
        return n <= 100 ? PRIO_HIGH : n < 200 ? PRIO_NORMAL : PRIO_LOW;
    }

    /** Sources this file may keep: per file limit, lowered so that every file fits in the global one. */
    int sourceLimit() {
        if (session == null) return Policy.MAX_PEER_LIST_SIZE;
        Settings s = session.settings;
        int lim = maxSources > 0 ? maxSources : s.maxSourcesPerFile;
        if (s.autoHardLimit && s.maxSourcesTotal > 0) {
            int active = Math.max(1, session.activeTransfers());
            lim = Math.min(lim, Math.max(50, s.maxSourcesTotal / active));
        }
        return Math.max(1, lim);
    }

    boolean globalLimitReached() {
        return session != null && session.settings.maxSourcesTotal > 0 && session.totalSources() >= session.settings.maxSourcesTotal;
    }

    boolean wasDropped(Endpoint ep) {
        return forbidden.contains(ep) || (session != null && session.wasDropped(hash, ep));
    }

    /** Sources the user removed for good from this file (StulleMule's RemoveSourceAndDontAsk). */
    public final java.util.Set<Endpoint> forbidden = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** This file's own "no needed part" delay in minutes; -1 follows the global setting. */
    public volatile int dropNoNeededMinutes = -1;

    /** Drop kinds for {@link #dropNow}. */
    public static final int DROP_NO_NEEDED = 0, DROP_FULL_QUEUE = 1, DROP_HIGH_RANK = 2, DROP_FAILING = 3;

    /**
     * Drops at once the sources (not connected) of one kind: no part we need, full queue, rank
     * above [rank], or failed connections. They are remembered as dropped. Returns how many went.
     */
    public int dropNow(int kind, int rank) {
        List<Endpoint> eps = policy.dropKind(kind, rank);
        if (!eps.isEmpty() && session != null) session.rememberDropped(hash, eps);
        return eps.size();
    }

    /** Removes a source and never asks it again for this file (connected or not). */
    public void forbid(Endpoint ep) {
        forbidden.add(ep);
        for (PeerConnection c : new ArrayList<>(connections)) {
            if (ep.equals(c.getEndpoint())) c.close(ErrorCode.CHANNEL_CLOSED);
        }
        policy.remove(ep);
    }

    /** Sources dropped as useless a moment ago, with the time left (ms) before they may come back. */
    public java.util.Map<Endpoint, Long> droppedSources() {
        return session == null ? java.util.Collections.<Endpoint, Long>emptyMap() : session.droppedFor(hash);
    }

    /** One connection per client: A4AF sources go to the file chosen for them, and never twice. */
    boolean mayConnect(Peer p) {
        if (forbidden.contains(p.getEndpoint())) return false;
        if (session == null) return true;
        if (session.hasConnectionTo(p.getEndpoint())) return false;
        Transfer owner = session.a4afOwner(p.getEndpoint());
        return owner == null || owner == this;
    }

    /** Known sources (for the A4AF choice): null if [ep] is not one. */
    Peer findSource(Endpoint ep) { return policy.findPeer(ep); }

    int numSources() { return policy.size(); }

    final void addPeer(Endpoint endpoint, int sourceFlag) throws JED2KException {
        if (session.blocked(endpoint)) return;
        if (policy.addPeer(new Peer(endpoint, true, sourceFlag))) session.contactsWaiting = true;
    }

    /** Banned or filtered since it was added. */
    boolean isBlocked(Peer p) { return session.blocked(p.getEndpoint()); }

    /** Obfuscation required and no key for this source: eMule does not even try. */
    boolean canReach(Peer p) {
        return session.obfuscationMode < 3 || ((p.cryptOptions & 0x01) != 0 && p.userHash != null);
    }

    final void removePeerConnection(PeerConnection c) {
        policy.conectionClosed(c, Time.currentTime());
        c.setPeer(null);
        // TODO - can't remove peer from collection due to simultaneous collection modification exception
        //connections.remove(c);
    }

    public PeerConnection connectoToPeer(Peer peerInfo) throws JED2KException {
        peerInfo.setLastConnected(Time.currentTime());
        peerInfo.setNextConnection(0);
        PeerConnection c = PeerConnection.make(session, peerInfo.getEndpoint(), this, peerInfo);
        if ((peerInfo.cryptOptions & 0x01) != 0) c.obfuscateTo(peerInfo.userHash);
        session.connections.add(c);
        connections.add(c);
        policy.setConnection(peerInfo, c);
        session.nowConnectedTo(peerInfo.getEndpoint());
        c.connect();
        return peerInfo.getConnection();
    }

    void attachPeer(PeerConnection c) throws JED2KException {
        assert c != null;
        if (isPaused()) throw new JED2KException(ErrorCode.TRANSFER_PAUSED);
        if (isAborted()) throw new JED2KException(ErrorCode.TRANSFER_ABORTED);
        if (isFinished()) throw new JED2KException(ErrorCode.TRANSFER_FINISHED);
        policy.newConnection(c);
        connections.add(c);
        session.connections.add(c);
        c.setTransfer(this);
    }

    public void callPolicy(Peer peerInfo, PeerConnection c) {
        policy.setConnection(peerInfo, c);
    }

    void disconnectAll(BaseErrorCode ec) {
        if (session != null && Time.currentTime() >= nextDropCheck) {
            nextDropCheck = Time.currentTime() + Time.seconds(10);
            List<Endpoint> dropped = policy.dropUseless(Time.currentTime(), session.settings, dropNoNeededMinutes);
            if (!dropped.isEmpty()) session.rememberDropped(hash, dropped);
        }

        Iterator<PeerConnection> itr = connections.iterator();
        while(itr.hasNext()) {
            PeerConnection c = itr.next();
            c.close(ec);
            if (c.isDisconnecting()) itr.remove();  // TODO - do not remove by iterator, simply call clean
        }

        assert(connections.isEmpty());
    }

    boolean tryConnectPeer(long sessionTime) throws JED2KException {
        assert(wantMorePeers());
        return policy.connectOnePeer(sessionTime);
    }

	void secondTick(final Statistics accumulator, long tickIntervalMS) {
        // other transfers may have held every buffer
        restoreNext();

        if (!isPaused() && !isAborted() && !isFinished()) {
            // eMule's pace (SERVERREASKTIME, 800 s): a server is asked again for a file every
            // 20 min by default, never under 14; faster looks like flooding and gets banned (NF-02).
            if (nextTimeForSourcesRequest < Time.currentTime()) {
                log.debug("[transfer] request peers on server {}", hash);
                session.sendSourcesRequest(hash, size);
                nextTimeForSourcesRequest = Time.currentTime() + Time.minutes(Math.max(14, session.settings.serverSourcesMinutes));
            }
        }

        if (!isPaused() && !isAborted() && !isFinished() && connections.isEmpty()) {

            if (nextTimeForDhtSourcesRequest < Time.currentTime()) {
                log.debug("[transfer] request peers on KAD {}", hash);
                session.sendDhtSourcesRequest(hash, size, this);
                nextTimeForDhtSourcesRequest = Time.currentTime() + Time.minutes(10);
                // RS-86: counted among the file searches alive (eMule counts every one), timing unchanged.
                session.kadFilePace.note(Time.currentTime());
                // RS-86: the next search with sources waits as long as after one of its own (eMule).
                nextKadSearchWithSources = Math.max(nextKadSearchWithSources,
                        Time.currentTime() + KadFileSearchPace.nextDelay(kadSearchesWithSources));
            }
        } else if (!connections.isEmpty() && wantsKadSourcesWithConnections(Time.currentTime())) {
            // RS-86: eMule asks Kad for more sources while the file has fewer than its limit, even
            // with connections open (PartFile.cpp); before, only a file with no connection did.
            log.debug("[transfer] request more peers on KAD {}", hash);
            session.sendDhtSourcesRequest(hash, size, this);
            if (kadSearchesWithSources < KadFileSearchPace.MAX_FACTOR) kadSearchesWithSources++;
            long now = Time.currentTime();
            nextKadSearchWithSources = now + KadFileSearchPace.nextDelay(kadSearchesWithSources);
        }

        Iterator<PeerConnection> itr = connections.iterator();
        while(itr.hasNext()) {
            PeerConnection c = itr.next();
            stat.add(c.statistics());
            c.secondTick(tickIntervalMS);
            // CX-24: the best speed of each source in this run, for the next start's order
            Peer pe = c.getPeer();
            if (pe != null) {
                long rate = (long) c.statistics().downloadPayloadRate();
                if (rate > pe.runPeakSpeed) pe.runPeakSpeed = rate;
            }
            if (c.isDisconnecting()) itr.remove();
        }

        accumulator.add(stat);
        stat.secondTick(tickIntervalMS);
        speedMon.addSample(stat.downloadRate());
    }

    public Statistics statistics() {
        return stat;
    }

    public PiecePicker getPicker() {
        return picker;
    }

    public final boolean hasPicker() {
        return picker != null;
    }

    public PieceManager getPieceManager() { return pm; }

    /**
     * completely stop transfer:
     * abort all connections
     * cancel all disk i/o operations
     * release file
     * @param deleteFile - delete target file on disk
     * @param interruptTasksInOrder - cancel disk tasks already submitted for this transfer. can be cause of buffers leaking
     */
    void abort(boolean deleteFile, boolean interruptTasksInOrder) {
        log.debug("abort transfer {} file {}"
                , hash
                , deleteFile?"delete":"save");

        if (abort) return;
        abort = true;
        disconnectAll(ErrorCode.TRANSFER_ABORTED);
        if (interruptTasksInOrder) session.removeDiskTask(this);
        session.submitDiskTask(new AsyncRelease(this, deleteFile));
    }

    void pause() {
        pause = true;
        disconnectAll(ErrorCode.TRANSFER_PAUSED);
        needSaveResumeData = true;
        session.pushAlert(new TransferPausedAlert(hash));
    }

    void resume() {
        pause = false;
        diskFailed = false;
        needSaveResumeData = true;
        session.pushAlert(new TransferResumedAlert(hash));
    }

    void setHashSet(final Hash hash, final AbstractCollection<Hash> hs) {
        if (hashSet.isEmpty()) {
            log.debug("{} getHash set received {}", getHash(), hs.size());
            hashSet.addAll(hs);
            needSaveResumeData = true;
        }
    }

    /** True once the part hashes are known (from a source or from the link). */
    boolean hasHashSet() { return !hashSet.isEmpty(); }

    /**
     * Part hashes given by an ed2k link (p=): checked against the file hash, then used at once,
     * so sources are not asked for them. False when they do not match.
     */
    public boolean setPartHashes(List<Hash> parts) {
        ArrayList<Hash> list = new ArrayList<Hash>(parts);
        // a size that is an exact multiple of the part size: eMule adds the hash of an empty part
        if (list.size() == numPieces + 1 && size % Constants.PIECE_SIZE == 0) {
            if (!hash.equals(Hash.fromHashSet(list))) return false;
            list.remove(list.size() - 1);
        } else {
            if (list.size() != numPieces) return false;
            if (numPieces > 1 ? !hash.equals(Hash.fromHashSet(list)) : !hash.equals(list.get(0))) return false;
        }
        setHashSet(hash, list);
        return true;
    }

    /** Corrupt pieces waiting for AICH recovery data (kept as they are meanwhile). */
    private final java.util.Set<Integer> aichPending = new java.util.HashSet<>();

    public boolean isAichPending(int pieceIndex) { return aichPending.contains(pieceIndex); }

    /** True when a piece waiting for AICH recovery is one this source has. */
    boolean hasAichPendingIn(org.dkf.jed2k.protocol.BitField parts) {
        return hasAnyOf(aichPending, parts);
    }

    /**
     * True when a source with [parts] has one of [pieces]. An empty part list is a complete
     * source (OP_FILESTATUS with 0 parts, as the picker reads it): it has them all (#152).
     */
    public static boolean hasAnyOf(java.util.Collection<Integer> pieces, org.dkf.jed2k.protocol.BitField parts) {
        if (pieces.isEmpty() || parts == null) return false;
        for (int i : pieces) if (PiecePicker.remoteHas(parts, i)) return true;
        return false;
    }

    /** AICH gave up (no data, timeout…): download the whole piece again. Session thread. */
    public void restorePieceFully(int pieceIndex) {
        if (!aichPending.remove(pieceIndex)) return;
        picker.restorePiece(pieceIndex);
        wakeIdleSources();
        needSaveResumeData = true;
    }

    /** The data of a piece we had is gone from the disk (file deleted or cut): wanted again. Session thread. */
    public void forgetPiece(int pieceIndex) {
        if (picker == null || !picker.havePiece(pieceIndex)) return;
        picker.restorePiece(pieceIndex);
        wakeIdleSources();
        needSaveResumeData = true;
    }

    /**
     * A piece is wanted again (corrupt, or its AICH repair ended): the sources we left because
     * they had nothing more for us are asked again now, not 29 minutes later.
     */
    void wakeIdleSources() {
        for (Peer p : policy) {
            if (p.noNeededSince != 0) {
                p.noNeededSince = 0;
                p.setNextConnection(0);
            }
        }
    }

    /**
     * AICH found the corrupt part of a piece: blocks marked good are read back from disk,
     * the others are downloaded again; the piece hash is then checked as usual. Session thread.
     * @return number of blocks to download again
     */
    public int repairPiece(int pieceIndex, boolean[] goodBlocks) {
        if (!aichPending.remove(pieceIndex)) return -1;
        picker.restorePiece(pieceIndex);
        wakeIdleSources();
        int bad = 0;
        for (boolean g : goodBlocks) if (!g) bad++;
        if (bad == 0 || isPaused() || isAborted()) { needSaveResumeData = true; return goodBlocks.length; }
        picker.downloadPiece(pieceIndex);
        for (int i = 0; i < goodBlocks.length; ++i) {
            if (!goodBlocks[i]) continue;
            PieceBlock b = new PieceBlock(pieceIndex, i);
            ByteBuffer buffer = null;
            try { buffer = session.allocatePoolBuffer(); } catch (JED2KException e) { /* download it again */ }
            if (buffer == null) { bad++; continue; }
            picker.markAsWriting(b);
            asyncRestoreBlock(b, buffer);
        }
        needSaveResumeData = true;
        return bad;
    }

    void piecePassed(int pieceIndex) {
        boolean was_finished = (numPieces == numHave());
        log.debug("piece passed, was finished: {}", was_finished?"true":"false");
        weHave(pieceIndex);
        if (!was_finished && isFinished()) {
            finished();
        }
    }

    /**
     * call this method when transfer becomes "finished" to finalize downloading
     */
    void finished() {
        disconnectAll(ErrorCode.TRANSFER_FINISHED);
        // policy will know transfer is finished automatically via call isFinished on transfer
        // async release file
        setState(TransferStatus.TransferState.FINISHED);
        session.submitDiskTask(new AsyncRelease(this, false));
        needSaveResumeData = true;
        session.pushAlert(new TransferFinishedAlert(getHash()));
    }

    public void returnBuffers(final List<ByteBuffer> buffers) {
        for (ByteBuffer buffer : buffers) session.getBufferPool().deallocate(buffer, Time.currentTime());
    }

    public void onBlockWriteCompleted(final PieceBlock b, final List<ByteBuffer> buffers, final BaseErrorCode ec) {
        log.debug("block {} write completed: {} free buffers: {}",
                b, ec, (buffers!=null)?buffers.size():0);

        // return buffers to pool
        if (buffers != null) {
            returnBuffers(buffers);
            buffers.clear();
        }

        if (ec == ErrorCode.NO_ERROR) {
            picker.markAsFinished(b);
            needSaveResumeData = true;
        } else {
            picker.abortDownload(b, null);  // state of block must be writing!
            DownloadingPiece dp = picker.getDownloadingPiece(b.pieceIndex);
            if (dp != null) dp.blocks[b.pieceBlock].forgetSaved();
            diskFailed = true;
            session.pushAlert(new TransferDiskIOErrorAlert(hash, ec));
            pause();
        }

        if (restoring.remove(b)) {
            if (ec == ErrorCode.END_OF_STREAM) forgetRestoreAfter(b); // shorter file: the rest is not in it
            else if (ec != ErrorCode.NO_ERROR) restoreFailed = true;
            if (ec == ErrorCode.NO_ERROR && picker.isPieceFinished(b.pieceIndex)) hashWhenRestored(b.pieceIndex);
            // last block from resume data, switch state
            if (restoring.isEmpty()) setState(TransferStatus.TransferState.DOWNLOADING);
        }
        restoreNext();
    }

    /** The disk refused data: nothing more is saved until the user resumes. */
    private boolean diskFailed = false;

    /** The start of a block may be saved for later. */
    boolean canSaveParts() { return !abort && !diskFailed; }

    /** The file is only [length] bytes long (deleted or cut meanwhile): starts of blocks past it are gone. Session thread or lock. */
    public void forgetSavedPast(long length) {
        if (picker == null) return;
        for (DownloadingPiece dp : picker.getDownloadingQueue()) {
            for (int i = 0; i < dp.blocks.length; ++i) {
                if (dp.blocks[i].saved() == 0) continue;
                long begin = new PieceBlock(dp.pieceIndex, i).blocksOffset() * Constants.BLOCK_SIZE;
                if (begin + dp.blocks[i].saved() > length) dp.blocks[i].forgetSaved();
            }
        }
    }

    /** Part of a block is in the file, or could not be written (VT-E22, VT-E5). */
    public void onPartWritten(final PieceBlock b, final DownloadingPiece piece, final ByteBuffer buffer, final BaseErrorCode ec) {
        session.getBufferPool().deallocate(buffer, Time.currentTime());
        session.partWritten();
        if (ec == ErrorCode.NO_ERROR || abort) return;
        piece.blocks[b.pieceBlock].forgetSaved();
        if (diskFailed) return;
        diskFailed = true;
        session.pushAlert(new TransferDiskIOErrorAlert(hash, ec));
        pause();
    }

    /**
     * The record of the source on [c] that we connect to. A source that came to us did so from a port of
     * the moment: that record is never used again, and what is decided on it (when to come back) was lost (VT-E20).
     */
    Peer listedPeer(final PeerConnection c) {
        Peer own = c.getPeer();
        if (own != null && own.isConnectable()) return own;
        org.dkf.jed2k.protocol.Endpoint at = c.remoteListenEndpoint();
        Peer p = at == null ? null : policy.get(at);
        return p != null ? p : own;
    }

    public void onPieceHashCompleted(final int pieceIndex, final Hash hash) {
        assert hash != null;
        assert hashSet.size() > pieceIndex;

        if (hash != null && (hashSet.get(pieceIndex).compareTo(hash) != 0)) {
            log.error("restore piece {} due to expected getHash {} != {} was calculated"
                    , pieceIndex
                    , hashSet.get(pieceIndex)
                    , hash);
            ClientExtension ext = session.clientExtension;
            org.dkf.jed2k.protocol.Endpoint[] writers = picker.blockWriters(pieceIndex);
            boolean handled = false;
            if (ext != null) {
                try { handled = ext.onPieceCorrupted(this, pieceIndex, writers); }
                catch (RuntimeException e) { log.error("piece corrupted hook {}", e.toString()); }
            }
            if (handled) {
                aichPending.add(pieceIndex); // data stays on disk until repairPiece / restorePieceFully
            } else {
                picker.restorePiece(pieceIndex);
                wakeIdleSources();
            }
        }
        else {
            piecePassed(pieceIndex);
        }

        needSaveResumeData = true;
    }

    public void onReleaseFile(final BaseErrorCode c, final List<ByteBuffer> buffers, boolean deleteFile) {
        assert buffers != null;
        log.debug("release file completed {} release byte buffers count {} file {}"
                , c
                , buffers.size()
                , deleteFile?"delete":"save");


        returnBuffers(buffers);

        log.debug("buffers status: {}", session.getBufferPool().toString());
    }

    /**
     *
     * @return resume data for transfer restore
     */
    TransferResumeData resumeData() {
        TransferResumeData trd = new TransferResumeData();
        trd.hashes.assignFrom(hashSet);

        if (hasPicker()) {
            trd.pieces.resize(picker.numPieces());
            for(int i = 0; i < numPieces(); ++i) {
                if (picker.havePiece(i)) {
                    trd.pieces.setBit(i);
                }
            }

            List<DownloadingPiece> downloadingQueue = picker.getDownloadingQueue();
            for(final DownloadingPiece dp: downloadingQueue) {
                if (aichPending.contains(dp.pieceIndex)) continue; // corrupt: download again after a restart
                for(int j = 0; j < dp.getBlocksCount(); ++j) {
                    PieceBlock b = new PieceBlock(dp.pieceIndex, j);
                    if (dp.isFinished(j) || restoring.contains(b)) trd.downloadedBlocks.add(b);
                }
            }
        }

        // temporary do not save peers
        needSaveResumeData = false;
        return trd;
    }

    public File getFile() {
        return pm.getFile();
    }

    void setState(final TransferStatus.TransferState state) {
        if (this.state == state) return;
        this.state = state;
    }

    public void getBytesDone(final TransferStatus status) {
        status.totalWanted = size();
        status.totalDone = numHave()*Constants.PIECE_SIZE; //, status.totalWanted);
        int lastPiece = numPieces() - 1;

        // if we have last piece - correct total done since last piece size possibly is not equals whole piece size
        if (picker.havePiece(lastPiece)) {
            // dernière pièce pleine si la taille est un multiple exact
            long rem = size() % Constants.PIECE_SIZE;
            int corr = (rem == 0) ? 0 : (int)(rem - Constants.PIECE_SIZE);
            assert corr <= 0;
            status.totalDone += corr;
        }

        int blocksInLastPiece = Utils.blocksInLastPiece(size);
        PieceBlock lastBlock = new PieceBlock(numPieces - 1, blocksInLastPiece - 1);

        List<DownloadingPiece> dq = picker.getDownloadingQueue();
        for(final DownloadingPiece dp: dq) {
            // skip have pieces since we are already calculated them
            if (picker.havePiece(dp.pieceIndex)) continue;
            status.totalDone += dp.downloadedCount()*Constants.BLOCK_SIZE;

            int corr = 0;
            if (dp.pieceIndex == lastBlock.pieceIndex && dp.isDownloaded(lastBlock.pieceBlock)) {
                corr = lastBlock.size(size) - Constants.BLOCK_SIZE_INT;
            }

            assert corr <= 0;

            status.totalDone += corr;
        }
    }

    public TransferStatus getStatus() {
        TransferStatus status = new TransferStatus();
        getBytesDone(status);

        status.paused = isPaused();
        status.downloadPayload = stat.totalPayloadDownload();
        status.downloadProtocol = stat.totalProtocolDownload();
        status.downloadRate = (int)stat.downloadRate();
        status.downloadPayloadRate = (int)stat.downloadPayloadRate();
        status.upload = stat.totalUpload();
        status.uploadRate = (int)stat.uploadRate();

        if (status.totalWanted == 0)        {
            status.progressPPM = 1000000;
            status.progress = 1.f;
        }
        else {
            status.progressPPM = (int)(status.totalDone * 1000000 / status.totalWanted);
            status.progress = ((float)status.totalDone)/status.totalWanted;
        }

        status.pieces = new BitField(numPieces());

        if (hasPicker()) {
            status.numPeers = policy.size();
            status.pieces = new BitField(picker.numPieces());

            for (int i = 0; i != picker.numPieces(); ++i) {
                if (picker.havePiece(i)) status.pieces.setBit(i);
            }

            status.numPieces = picker.numHave();

            long averageSpeed = speedMon.averageSpeed();
            if (averageSpeed != SpeedMonitor.INVALID_SPEED) {
                if (averageSpeed == 0) {
                    status.eta = SpeedMonitor.INVALID_ETA;
                } else {
                    status.eta = (status.totalWanted - status.totalDone) / averageSpeed;
                }
            }
        }
        else {
            status.pieces.setAll();
        }

        return status;
    }

    public void asyncRestoreBlock(final PieceBlock b, final ByteBuffer buffer) {
        session.submitDiskTask(new AsyncRestore(this, b, size, buffer));
    }

    public final List<PeerInfo> getPeersInfo() {
        List<PeerInfo> res = new ArrayList<>();
        for(final PeerConnection c: connections) {
            // add peers only active peers
            if (c.statistics().downloadPayloadRate() > 0) res.add(c.getInfo());
        }

        return res;
    }

    boolean isNeedSaveResumeData() {
        return needSaveResumeData;
    }

    /** A known source, for the source list and the source saver. */
    public static final class SourceRecord {
        public Endpoint endpoint;
        public byte[] userHash;
        public int cryptOptions;
        public int sourceFlag;
        public long lastSeen;
        /** It answered in this run. */
        public boolean answered;
        public int failCount;
        public boolean connected;
        public boolean lowId;
        public boolean noNeededParts;
        public boolean queueFull;
        public int queueRank;
        public String clientName;
        /** Software and version ("eMule v0.70b"), known once connected. */
        public String software;
        public org.dkf.jed2k.protocol.BitField parts;
        /** Live connection only: speed (bytes/s) and bytes received. */
        public long downloadRate;
        public long downloaded;
        /** Live connection only: the parts asked from it now. */
        public int[] askedParts = new int[0];
        /** Live connection only: obfuscated, and the client's software. */
        public boolean obfuscated;
        /** The source is asked for another file now (A4AF). */
        public boolean a4af;
        /** CX-24: best speed (bytes/s) and queue place known for this source, saved for the next start. */
        public long knownSpeed;
        public int knownRank;
    }

    /** Every known source with its state (on the session thread or under the session lock). */
    public List<SourceRecord> sources() {
        List<SourceRecord> res = new ArrayList<SourceRecord>();
        for (Peer p : policy) {
            SourceRecord r = new SourceRecord();
            r.endpoint = p.getEndpoint();
            r.userHash = p.userHash;
            r.cryptOptions = p.cryptOptions;
            r.sourceFlag = p.getSourceFlag() | (p.cameToUs ? PeerInfo.INCOMING : 0);
            r.lastSeen = p.lastSeen;
            r.answered = p.answered;
            r.failCount = p.getFailCount();
            r.lowId = p.lowId;
            r.noNeededParts = p.noNeededSince != 0;
            r.queueFull = p.queueFull;
            r.queueRank = p.queueRank;
            r.clientName = p.clientName;
            r.software = p.software;
            r.parts = p.parts;
            r.knownSpeed = p.runPeakSpeed > 0 ? p.runPeakSpeed : p.knownSpeed;
            r.knownRank = p.queueRank > 0 ? p.queueRank : p.knownRank;
            PeerConnection c = p.getConnection();
            if (c != null) {
                r.connected = true;
                Hash uh = c.userHash();
                if (uh != null) r.userHash = uh.getValue();
                r.cryptOptions = c.remoteCryptOptions();
                r.downloadRate = (long) c.statistics().downloadPayloadRate();
                r.downloaded = c.statistics().totalPayloadDownload();
                r.obfuscated = c.isObfuscated();
                r.askedParts = c.askedParts();
                if (c.remoteName() != null) r.clientName = c.remoteName();
                if (c.software() != null) r.software = c.software();
                if (c.remotePiecesOrNull() != null) r.parts = c.remotePiecesOrNull();
                if (c.queueRank > 0) { r.queueRank = c.queueRank; r.knownRank = c.queueRank; }
            }
            if (session != null && !r.connected) {
                Transfer owner = session.a4afOwner(p.getEndpoint());
                r.a4af = owner != null && owner != this;
            }
            res.add(r);
        }
        return res;
    }

    /** Sources worth saving for the next run: seen within [maxAgeMs], best first, at most [max]. */
    public List<SourceRecord> sourcesToSave(long now, long maxAgeMs, int max) {
        List<SourceRecord> all = new ArrayList<SourceRecord>();
        for (SourceRecord r : sources()) {
            if (r.lowId || r.lastSeen == 0 || now - r.lastSeen > maxAgeMs) continue;
            all.add(r);
        }
        Collections.sort(all, new Comparator<SourceRecord>() {
            @Override
            public int compare(SourceRecord a, SourceRecord b) { return Long.compare(b.lastSeen, a.lastSeen); }
        });
        return all.size() > max ? new ArrayList<SourceRecord>(all.subList(0, max)) : all;
    }

    /** Sources saved by the previous run (source loader). */
    public void loadSources(List<SourceRecord> saved) {
        for (SourceRecord r : saved) {
            try {
                if (session != null && session.blocked(r.endpoint)) continue;
                Peer p = new Peer(r.endpoint, true, PeerInfo.SAVED);
                p.userHash = r.userHash;
                p.cryptOptions = r.cryptOptions;
                p.lastSeen = r.lastSeen;
                p.knownSpeed = r.knownSpeed;
                p.knownRank = r.knownRank;
                policy.addPeer(p);
            } catch (JED2KException e) {
                break;
            }
        }
    }

    /** Adds a source by hand or from a link. */
    public void addSource(Endpoint ep, int flag) throws JED2KException { addPeer(ep, flag); }

    /** Adds a source whose user hash is known (obfuscation keys on it); [cryptOptions] as in Kad. */
    public void addSource(Endpoint ep, int flag, byte[] userHash, int cryptOptions) throws JED2KException {
        if (userHash == null) addPeer(ep, flag); else addPeer(ep, flag, userHash, cryptOptions);
    }

    /** Forgets a source (not connected). */
    public boolean removeSource(Endpoint ep) { return policy.remove(ep); }

    /** Parts already present here (for the part bar). */
    public boolean[] havePieces() {
        boolean[] res = new boolean[numPieces];
        if (hasPicker()) for (int i = 0; i < numPieces; ++i) res[i] = picker.havePiece(i);
        return res;
    }

    /** Part states for the part bar: 0 missing, 1 downloading, 2 complete, 3 corrupt (AICH repair). */
    public byte[] partStates() {
        byte[] res = new byte[numPieces];
        if (!hasPicker()) return res;
        for (DownloadingPiece dp : picker.getDownloadingQueue()) res[dp.pieceIndex] = 1;
        for (int i = 0; i < numPieces; ++i) {
            if (picker.havePiece(i)) res[i] = 2;
            else if (aichPending.contains(i)) res[i] = 3;
        }
        return res;
    }

    /** Sources having each part (connected ones). */
    public int[] availability() {
        return hasPicker() ? picker.availabilitySnapshot() : new int[numPieces];
    }

    /**
     * Partage P2P (ED-97): every part is here or at a source that answered since {@code since} (ms by the
     * calendar). Unlike {@link #availability()}, the sources that wait for their turn without a connection count.
     */
    public boolean everyPartSeen(long since) {
        if (!hasPicker()) return true;
        boolean[] seen = havePieces();
        int left = 0;
        for (boolean b : seen) if (!b) ++left;
        for (Peer p : policy) {
            if (left == 0) return true;
            BitField parts = p.parts;
            if (parts == null || (p.getConnection() == null && p.lastSeen < since)) continue;
            for (int i = 0; i < seen.length; ++i) {
                if (!seen[i] && PiecePicker.remoteHas(parts, i)) { seen[i] = true; --left; }
            }
        }
        return left == 0;
    }

    /** Download order of this file. */
    public void setOrder(boolean sequential, boolean firstLastFirst) {
        if (!hasPicker()) return;
        picker.sequential = sequential;
        picker.firstLastFirst = firstLastFirst;
    }

    /** eMule's "stop": paused, and the source list is emptied (found again at the next start). */
    public void stopAndForgetSources() {
        pause();
        List<Endpoint> all = new ArrayList<Endpoint>();
        for (Peer p : policy) if (!p.hasConnection()) all.add(p.getEndpoint());
        for (Endpoint e : all) policy.remove(e);
    }

    /** Part hashes (empty until known). */
    public List<Hash> partHashes() { return new ArrayList<Hash>(hashSet); }

    /** True once the first [n] bytes are on disk and checked (for a preview). */
    public boolean hasPrefix(long n) {
        if (!hasPicker()) return false;
        int last = (int) Math.min(numPieces - 1, Math.max(0, (n - 1) / Constants.PIECE_SIZE));
        for (int i = 0; i <= last; ++i) if (!picker.havePiece(i)) return false;
        return true;
    }

    /** Pieces being downloaded now. */
    public boolean[] downloadingPieces() {
        boolean[] res = new boolean[numPieces];
        if (hasPicker()) for (DownloadingPiece dp : picker.getDownloadingQueue()) res[dp.pieceIndex] = true;
        return res;
    }
}

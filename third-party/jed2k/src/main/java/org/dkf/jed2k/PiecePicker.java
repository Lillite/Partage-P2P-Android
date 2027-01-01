package org.dkf.jed2k;

import org.dkf.jed2k.data.PieceBlock;

import java.util.*;

public class PiecePicker extends BlocksEnumerator {

    /**
     * maximum count of downloading pieces at the moment to activate end game mode on piece picker
     */
    public static final int END_GAME_DP_LIMIT = 4;

    private enum PieceState {
        NONE((byte)0),
        DOWNLOADING((byte)1),
        HAVE((byte)2);
        byte value;
        PieceState(byte b) {
            value = b;
        }
    }

    private class PiecePos {
        public int peersCount = 0;
        public int full = 0;
        public int priority = 0;
        public int indx = 0;
    }

    private byte pieceStatus[];
    private LinkedList<DownloadingPiece> downloadingPieces = new LinkedList<DownloadingPiece>();

    public PiecePicker(int pieceCount, int blocksInLastPiece) {
        super(pieceCount, blocksInLastPiece);
    	assert(pieceCount > 0);
        pieceStatus = new byte[pieceCount];
        Arrays.fill(pieceStatus, PieceState.NONE.value);
    }

    /**
     * return piece to picker
     * it might happen when calculated piece getHash doesn't match provided
     * @param index - index of piece
     */
    public DownloadingPiece getDownloadingPiece(int index) {
    	assert(index >=0);
        Iterator<DownloadingPiece> itr = downloadingPieces.iterator();
        while(itr.hasNext()) {
            DownloadingPiece dp = itr.next();
            if (dp.pieceIndex == index) return dp;
        }

        return null;
    }

    /**
     * mark block as finished
     */
    public boolean markAsFinished(PieceBlock b) {
        assert(b.pieceBlock < blocksInPiece(b.pieceIndex));
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);
        if (dp != null) {
            dp.finishBlock(b.pieceBlock);
            return true;
        }

        // piece already finished
    	return false;
    }


    /**
     * for unit tests only!
     * @param b
     * @param peer
     * @return
     */
    public boolean markAsDownloading(PieceBlock b, Peer peer) {
        assert(b.pieceBlock < blocksInPiece(b.pieceIndex));
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);

        if (dp != null) {
            dp.requestBlock(b.pieceBlock, peer, PeerConnection.PeerSpeed.SLOW);
            return true;
        }

        return false;
    }

    public boolean markAsWriting(PieceBlock b) {
        return markAsWriting(b, null);
    }

    public boolean markAsWriting(PieceBlock b, org.dkf.jed2k.protocol.Endpoint writer) {
        assert(b.pieceBlock < blocksInPiece(b.pieceIndex));
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);

        if (dp != null) {
            return dp.writeBlock(b.pieceBlock, writer);
        }

        return false;
    }

    /** Sender of each block of a downloading piece (null where unknown). */
    public org.dkf.jed2k.protocol.Endpoint[] blockWriters(int pieceIndex) {
        DownloadingPiece dp = getDownloadingPiece(pieceIndex);
        org.dkf.jed2k.protocol.Endpoint[] res = new org.dkf.jed2k.protocol.Endpoint[blocksInPiece(pieceIndex)];
        if (dp != null) for (int i = 0; i < res.length && i < dp.blocks.length; ++i) res[i] = dp.blocks[i].writer;
        return res;
    }

    public void abortDownload(PieceBlock b, Peer peer) {
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);
        if (dp != null) {
            dp.abortDownloading(b.pieceBlock, peer);
        }
    }

    /**
     * Aborts a source's request only on the piece it was made on: a part restored meanwhile
     * (AICH repair, hash failure) is a new piece whose blocks belong to other requests (#152).
     */
    public void abortDownload(PieceBlock b, Peer peer, DownloadingPiece requestedFrom) {
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);
        if (dp != null && dp == requestedFrom) {
            dp.abortDownloading(b.pieceBlock, peer);
        }
    }

    public boolean isBlockDownloaded(final PieceBlock b) {
        if (isPieceFinished(b.pieceIndex)) return true;
        DownloadingPiece dp = getDownloadingPiece(b.pieceIndex);
        if (dp != null) return dp.isDownloaded(b.pieceBlock);
        return false;
    }

    /**
     * move piece to download queue directly
     * uses in load fast resume data process to explicitly set download order members
     * @param pieceIndex piece index
     */
    public void downloadPiece(int pieceIndex) {
        assert pieceIndex < pieceStatus.length;
        assert pieceStatus[pieceIndex] != PieceState.HAVE.value;
        if (pieceStatus[pieceIndex] == PieceState.NONE.value) {
            downloadingPieces.add(new DownloadingPiece(pieceIndex, blocksInPiece(pieceIndex)));
            pieceStatus[pieceIndex] = PieceState.DOWNLOADING.value;
        }

        DownloadingPiece dp = getDownloadingPiece(pieceIndex);
        assert dp != null;
    }

    /** How many connected sources have each piece (eMule picks the rarest parts first). */
    private int[] availability;

    /** Download order: false = rarest first (eMule), true = from the first piece to the last. */
    public volatile boolean sequential = false;

    /** First and last parts before the others (previews of videos and archives need them). */
    public volatile boolean firstLastFirst = false;

    /**
     * Intelligent Chunk Selection (eMuleAI): new parts are chosen to be finished, rare ones
     * first, and not those other sources have started (see {@link #icsPick}).
     */
    public volatile boolean ics = false;
    /** Connected sources that have started piece [i] without having it (OP_FILEINCSTATUS). */
    private int[] incomplete;
    private final Random random = new Random();

    public void addIncomplete(org.dkf.jed2k.protocol.BitField bf) { changeIncomplete(bf, 1); }
    public void removeIncomplete(org.dkf.jed2k.protocol.BitField bf) { changeIncomplete(bf, -1); }

    private void changeIncomplete(org.dkf.jed2k.protocol.BitField bf, int delta) {
        if (bf == null) return;
        if (incomplete == null) incomplete = new int[pieceStatus.length];
        for (int i = 0; i < incomplete.length && i < bf.size(); ++i) {
            if (bf.getBit(i)) incomplete[i] = Math.max(0, incomplete[i] + delta);
        }
    }

    private int incompleteOf(int i) { return incomplete == null ? 0 : incomplete[i]; }

    /** We hold data of piece [i] (whole or not): what OP_FILEINCSTATUS tells others. */
    public boolean isStarted(int i) {
        if (pieceStatus[i] == PieceState.HAVE.value) return true;
        DownloadingPiece dp = getDownloadingPiece(i);
        return dp != null && dp.downloadedCount() > 0;
    }

    /**
     * eMuleAI's GetNextRequestedBlockICS for a part nobody of ours has started. Mode from the
     * rarest part's complete sources: RELEASE (10 or fewer) prefers parts few sources have whole,
     * then few have started, then the smallest; SPREAD (25 or fewer) the smallest, then rare, then
     * not started elsewhere; SHARE the smallest. Ties are broken at random.
     */
    private int icsPick(org.dkf.jed2k.protocol.BitField remote) {
        final int n = pieceStatus.length;
        int minSrc = Integer.MAX_VALUE;
        for (int i = 0; i < n; ++i) minSrc = Math.min(minSrc, availabilityOf(i));
        final int mode = minSrc <= 10 ? 1 : minSrc <= 25 ? 2 : 3;
        int best = -1;
        long bestPref = Long.MAX_VALUE;
        int ties = 0;
        for (int i = 0; i < n; ++i) {
            if (pieceStatus[i] != PieceState.NONE.value || !remoteHas(remote, i)) continue;
            long size = Math.min(((long) blocksInPiece(i) * Constants.BLOCK_SIZE + 0xff) >> 8, 0xFFFF);
            long complete = mode == 3 ? 0 : Math.min(availabilityOf(i), 0xFF);
            long started = mode == 3 ? 0 : Math.min(incompleteOf(i), mode == 1 ? 0xFF : 0x3F);
            long pref;
            if (mode == 1) pref = size | (started << 16) | (complete << 24);
            else if (mode == 2) pref = (started << 2) | (complete << 8) | (size << 16);
            else pref = size << 16;
            if (pref < bestPref) { best = i; bestPref = pref; ties = 1; }
            else if (pref == bestPref && random.nextInt(++ties) == 0) best = i;
        }
        return best;
    }

    /** Number of connected sources that have piece [i]. */
    private int availabilityOf(int i) { return availability == null ? 0 : availability[i]; }

    /** A source announced its parts ([bf] null or empty: complete source). */
    public void addAvailability(org.dkf.jed2k.protocol.BitField bf) { changeAvailability(bf, 1); }

    /** A source went away. */
    public void removeAvailability(org.dkf.jed2k.protocol.BitField bf) { changeAvailability(bf, -1); }

    private void changeAvailability(org.dkf.jed2k.protocol.BitField bf, int delta) {
        if (availability == null) availability = new int[pieceStatus.length];
        for (int i = 0; i < availability.length; ++i) {
            if (remoteHas(bf, i)) availability[i] = Math.max(0, availability[i] + delta);
        }
    }

    /** Sources seen for each piece (for the part bar). */
    public int[] availabilitySnapshot() {
        return availability == null ? new int[pieceStatus.length] : availability.clone();
    }

    /** eD2k: an empty part status means a complete source. */
    public static boolean remoteHas(org.dkf.jed2k.protocol.BitField bf, int i) {
        return bf == null || bf.size() == 0 || (i < bf.size() && bf.getBit(i));
    }

    /** True when [bf] has a piece we neither have nor finished downloading. */
    public boolean hasNeededPieces(org.dkf.jed2k.protocol.BitField bf) {
        for (int i = 0; i < pieceStatus.length; ++i) {
            if (remoteHas(bf, i) && !isPieceFinished(i)) return true;
        }
        return false;
    }

    /**
     * choose next piece and add it to download queue
     * @return true if new piece in download queue
     */
    public boolean chooseNextPiece() {
        return chooseNextPiece(null);
    }

    /** Chooses a new piece that [remote] has: sequential, first/last, else the rarest (lowest index on ties). */
    public boolean chooseNextPiece(org.dkf.jed2k.protocol.BitField remote) {
        int n = pieceStatus.length;
        int best = -1;
        if (firstLastFirst) {
            if (pieceStatus[0] == PieceState.NONE.value && remoteHas(remote, 0)) best = 0;
            else if (pieceStatus[n - 1] == PieceState.NONE.value && remoteHas(remote, n - 1)) best = n - 1;
        }
        // ICS works on the middle of the file: eMuleAI takes the first and last parts first
        if (best == -1 && ics && !sequential) {
            if (pieceStatus[0] == PieceState.NONE.value && remoteHas(remote, 0)) best = 0;
            else if (pieceStatus[n - 1] == PieceState.NONE.value && remoteHas(remote, n - 1)) best = n - 1;
            else best = icsPick(remote);
        }
        if (best == -1) {
            for (int i = 0; i < n; ++i) {
                if (pieceStatus[i] != PieceState.NONE.value || !remoteHas(remote, i)) continue;
                if (sequential) { best = i; break; }
                if (best == -1 || availabilityOf(i) < availabilityOf(best)) best = i;
            }
        }
        if (best == -1) return false;
        downloadingPieces.add(new DownloadingPiece(best, blocksInPiece(best)));
        pieceStatus[best] = PieceState.DOWNLOADING.value;
        return true;
    }

    /**
     *
     * @param rq - container for requested blocks
     * @param orderLength - length of request
     * @param peer - Policy peer connection info
     * @param speed - speed of requester
     * @param endGame - can we take already downloading blocks
     */
    private int addDownloadingBlocks(Collection<PieceBlock> rq, int orderLength, final Peer peer, PeerConnection.PeerSpeed speed,
                                      boolean endGame, org.dkf.jed2k.protocol.BitField remote) {
        int res = 0;
        List<DownloadingPiece> order = downloadingPieces;
        if (sequential || firstLastFirst) {
            // finish the pieces the reader needs first
            order = new ArrayList<DownloadingPiece>(downloadingPieces);
            final int last = pieceStatus.length - 1;
            Collections.sort(order, new Comparator<DownloadingPiece>() {
                @Override
                public int compare(DownloadingPiece a, DownloadingPiece b) {
                    return Integer.compare(rank(a.pieceIndex), rank(b.pieceIndex));
                }
                private int rank(int i) {
                    if (firstLastFirst && (i == 0 || i == last)) return -1;
                    return sequential ? i : 0;
                }
            });
        }
        for(final DownloadingPiece dp: order) {
            if (!remoteHas(remote, dp.pieceIndex)) continue;
            res += dp.pickBlocks(rq, orderLength - res, peer, speed, endGame);
            assert res <= orderLength;
            if (res == orderLength) break;
        }

        return res;
    }

    public void pickPieces(Collection<PieceBlock> rq, int orderLength, final Peer peer, PeerConnection.PeerSpeed speed) {
        pickPieces(rq, orderLength, peer, speed, null);
    }

    /**
     *
     * @param rq - request queue
     * @param orderLength - prefer blocks count for request
     * @param peer - PeerConnection's Peer information from policy
     * @param speed - PeerConnection's speed
     * @param remote - the parts the source has (null or empty: all)
     */
    public void pickPieces(Collection<PieceBlock> rq, int orderLength, final Peer peer, PeerConnection.PeerSpeed speed,
                           org.dkf.jed2k.protocol.BitField remote) {
        int numRequested = addDownloadingBlocks(rq, orderLength, peer, speed, false, remote);

        // VT-E3: a new part comes before asking a second source for a block already on its way. The other
        // way round, five parts started were enough to receive the same blocks twice all along the file.
        if (numRequested < orderLength && chooseNextPiece(remote)) {
            pickPieces(rq, orderLength - numRequested, peer, speed, remote);
            return;
        }

        // nothing new left at this source: the blocks of slower sources, and of silent ones (VT-E21)
        if (numRequested < orderLength && isEndGame()) {
            addDownloadingBlocks(rq, orderLength - numRequested, peer, speed, true, remote);
        }
    }

    /**
     * mark piece as new and makes it available for downloading again
     * if piece in downloading stage it will be removed from downloading order
     * @param pieceIndex index of piece
     */
    public final void restorePiece(int pieceIndex) {
        assert(pieceIndex < pieceStatus.length); // correct piece index
        DownloadingPiece dp = getDownloadingPiece(pieceIndex);
        if (dp != null) downloadingPieces.remove(dp);
        pieceStatus[pieceIndex] = PieceState.NONE.value;
    }

    /**
     *
     * @return pieces count we already have
     */
    public final int numHave() {
        int res = 0;
        for(byte b: pieceStatus) {
            if (b == PieceState.HAVE.value) ++res;
        }

        return res;
    }

    public final int totalPieces() {
        return pieceStatus.length;
    }

    /**
     *
     * @return total pieces
     */
    public final int numPieces() {
        return pieceStatus.length;
    }

    /**
     * currently pieces in downloading state
     * @return
     */
    public final int numDowloadingPieces() { return downloadingPieces.size(); }


    public final boolean isEndGame() {
        return totalPieces() - numHave() - numDowloadingPieces() == 0 ||
                numDowloadingPieces() > END_GAME_DP_LIMIT;
    }

    /**
     * mark piece as "we have" - piece flushed to disk and getHash value verified
     * @param pieceIndex index of piece
     */
    public void weHave(int pieceIndex) {
        assert(pieceIndex < pieceStatus.length);
        DownloadingPiece dp = getDownloadingPiece(pieceIndex);
        assert(dp != null);
        downloadingPieces.remove(dp);
        pieceStatus[pieceIndex] = PieceState.HAVE.value;
    }

    public void restoreHave(int pieceIndex) {
        assert(downloadingPieces.isEmpty());
        pieceStatus[pieceIndex] = PieceState.HAVE.value;
    }

    public boolean havePiece(int pieceIndex) {
        assert(pieceIndex < pieceStatus.length);
        return pieceStatus[pieceIndex] == PieceState.HAVE.value;
    }

    /**
     * check network stage for this piece is completed
     * @param pieceIndex index of piece
     * @return true if piece in "we have" state or downloading completed - all blocks are downloaded
     */
    public boolean isPieceFinished(int pieceIndex) {
        assert(pieceIndex < pieceStatus.length);
        if (pieceStatus[pieceIndex] == PieceState.NONE.value) return false;
        if (pieceStatus[pieceIndex] == PieceState.HAVE.value) return true;
        DownloadingPiece dp = getDownloadingPiece(pieceIndex);
        assert(dp != null);
        return dp.getBlocksCount() == (dp.getFinishedBlocksCount() + dp.getWritingBlocksCount());
    }

    /**
     * add piece to downloading list(if not exists) and mark block as finished
     * @param b block information
     */
    public void weHaveBlock(PieceBlock b) {
        DownloadingPiece p = getDownloadingPiece(b.pieceIndex);

        if (p == null) {
            p = new DownloadingPiece(b.pieceIndex, blocksInPiece(b.pieceIndex));
            downloadingPieces.addLast(p);
            pieceStatus[b.pieceIndex] = PieceState.DOWNLOADING.value;
        }

        assert(p != null);
        p.finishBlock(b.pieceBlock);
    }

    public List<DownloadingPiece> getDownloadingQueue() {
        return downloadingPieces;
    }

    /**
     *
     * @return total pieces in this piece manager
     */
    public int getPieceCount() {
        return pieceStatus.length;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("[");
        for(int i = 0; i != pieceStatus.length; ++i) {
            if (pieceStatus[i] == PieceState.NONE.value) sb.append("0");
            else if (pieceStatus[i] == PieceState.DOWNLOADING.value) sb.append("+");
            else if (pieceStatus[i] == PieceState.HAVE.value) sb.append("1");
            else sb.append("?");
        }

        sb.append("]");
        sb.append("\n");
        for(DownloadingPiece dp: downloadingPieces) {
            sb.append(dp).append("\n");
        }

        return sb.toString();
    }
}

package org.dkf.jed2k;

import org.dkf.jed2k.data.PieceBlock;

import java.util.Collection;
import java.util.Iterator;

public class DownloadingPiece implements Iterable<DownloadingPiece.Block> {

    public enum BlockState {
        STATE_NONE((byte)0),
        STATE_REQUESTED((byte)1),
        STATE_WRITING((byte)2),
        STATE_FINISHED((byte)3);
        byte value;

        BlockState(byte b) {
            value = b;
        }
    }

    /** A source that sent nothing for that long may be replaced for the blocks it holds. */
    public static final long SILENT = Time.seconds(8);
    private static final long JUST_ASKED = Time.seconds(1);
    /** A source idle for that long takes over from one half as fast: no faster one came for those blocks. */
    private static final long LEFT_IDLE = Time.seconds(5);

    public class Block {
        private BlockState   state  = BlockState.STATE_NONE;
        private short downloadersCount = 0;
        private Peer lastDownloader = null;
        /** The other source asked for this block (end game), so that it is never given it a second time. */
        private Peer otherDownloader = null;
        /** Who sent the data written for this block (for AICH: ban the sender of corrupt data). */
        public org.dkf.jed2k.protocol.Endpoint writer = null;
        private PeerConnection.PeerSpeed speed = PeerConnection.PeerSpeed.SLOW;
        /** When it was last asked of a source. */
        private long askedAt = 0;
        /** VT-E22: bytes at its start already in the file, received before a source left; only the rest is asked again. */
        private int saved = 0;
        /** Who sent those bytes; null: several sources, or unknown. */
        private org.dkf.jed2k.protocol.Endpoint savedBy = null;

        public int saved() { return saved; }
        public org.dkf.jed2k.protocol.Endpoint savedBy() { return savedBy; }

        /** Its bytes [from] to [to] are in the file, after the ones already there. */
        void save(int from, int to, org.dkf.jed2k.protocol.Endpoint by) {
            assert from <= saved && to > saved;
            savedBy = from == 0 || (by != null && by.equals(savedBy)) ? by : null;
            saved = to;
        }

        /** Those bytes could not be written: the block is asked whole again. */
        void forgetSaved() {
            saved = 0;
            savedBy = null;
        }

        /** The connection it was asked on, while only one source has it; null when not known. */
        private PeerConnection holder() {
            Peer p = lastDownloader != null ? lastDownloader : otherDownloader;
            return p == null ? null : p.getConnection();
        }

        /**
         * VT-E3, VT-E21: may a source of speed [other] be asked for it too, at the end of the file?
         * Yes when it is of a faster class than the one that has it (its speed now, not the one noted when
         * asked, always slow for a source that starts), or when that one is silent. A block has two sources
         * at most: given at once to any source twice as fast, it was closed to the really fast ones, and
         * 50 mixed sources fell from 9.1 to 5.5 MiB/s. Such a source takes over once it has waited a little.
         */
        boolean worthAskingAgain(Peer by, PeerConnection.PeerSpeed other) {
            PeerConnection c = holder();
            // it left without giving the block back: nobody else is going to
            if (c == null) return true;
            long since = Time.currentTime() - askedAt;
            if (since > SILENT && c.getMillisecondSinceLastReceive() > SILENT) return true;
            // asked just now: its speed says nothing yet
            if (since < JUST_ASKED) return false;
            if (c.speed().compareTo(other) < 0) return true;
            PeerConnection asker = by.getConnection();
            return asker != null && since >= LEFT_IDLE && asker.idleFor() >= LEFT_IDLE && asker.usualRate() > 2 * c.usualRate();
        }

        public final boolean isRequested() {    return state == BlockState.STATE_REQUESTED; }
        public final boolean isFinished() { return state == BlockState.STATE_FINISHED; }
        public final boolean isWriting() {  return state == BlockState.STATE_WRITING; }
        public final boolean isFree() { return state == BlockState.STATE_NONE; }

        public void request(Peer p, PeerConnection.PeerSpeed speed) {
            // definitely can't request finished or writing blocks
            assert state != BlockState.STATE_FINISHED;
            assert state != BlockState.STATE_WRITING;
            ++downloadersCount;
            assert downloadersCount <= 2;
            if (otherDownloader == null) otherDownloader = lastDownloader;
            lastDownloader = p;
            state = BlockState.STATE_REQUESTED;
            this.speed = speed;
            askedAt = Time.currentTime();
        }

        public void write() {
            // block can be requested already or none in case it was already requested and rejected before
            assert state == BlockState.STATE_REQUESTED || state == BlockState.STATE_NONE;
            downloadersCount = 0;
            lastDownloader = null;
            otherDownloader = null;
            state = BlockState.STATE_WRITING;
        }

        public void finish() {
            state = BlockState.STATE_FINISHED;
        }

        public void abort(Peer p) {
            // nothing to abort: a request may outlive the block it was made for (#152)
            if (state == BlockState.STATE_NONE) return;
            assert state == BlockState.STATE_WRITING || p != null;
            assert downloadersCount >= 0;

            if (downloadersCount > 0) downloadersCount--;
            if (lastDownloader != null && lastDownloader.equals(p)) lastDownloader = null;
            else if (otherDownloader != null && otherDownloader.equals(p)) otherDownloader = null;

            // A source going away frees only a block still waiting for its data: one another
            // source already wrote (end game: two downloaders) keeps it (#152). A failed disk
            // write (no peer) frees the block being written.
            boolean free = state == BlockState.STATE_REQUESTED || (p == null && state == BlockState.STATE_WRITING);
            if (downloadersCount == 0 && free) {
                state = BlockState.STATE_NONE;
            }
        }

        public int getDownloadersCount() {
            return downloadersCount;
        }

        public Peer getLastDownloader() {
            return lastDownloader;
        }

        /** [p] was asked for this block and did not give it up. */
        boolean isAskedTo(Peer p) {
            return p.equals(lastDownloader) || p.equals(otherDownloader);
        }

        public PeerConnection.PeerSpeed getDownloadingSpeed() {
            return speed;
        }

        public BlockState getState() {
            return state;
        }

        @Override
        public String toString() {
            switch (state) {
                case STATE_NONE: return "n";
                case STATE_REQUESTED: return "r";
                case STATE_WRITING: return "w";
                case STATE_FINISHED: return "f";
            }

            return "?";
        }
    }

    public int pieceIndex;
    private int blocksCount;
    public Block[] blocks;

    /*
    TODO - for future usage
    short requestedBlocksCount;
    short writingBlocksCount;
    short finishedBlocksCount;
    short downloadedBlocksCount;
    */

    public DownloadingPiece(int pieceIndex, int blocksCount) {
        assert(pieceIndex >= 0);
        assert(blocksCount > 0);
        this.pieceIndex = pieceIndex;
        this.blocksCount = blocksCount;
        blocks = new Block[blocksCount];
        for(int i = 0; i != blocksCount; ++i) blocks[i] = new Block();
    }

    private int calculateStatedBlocks(BlockState state) {
        int res = 0;
        for(final Block b: blocks) {
            if (b.getState().equals(state)) res++;
        }

        return res;
    }

    public final int getFinishedBlocksCount() {return calculateStatedBlocks(BlockState.STATE_FINISHED); }
    public final int getDownloadingBlocksCount() { return calculateStatedBlocks(BlockState.STATE_REQUESTED); }
    public final int getWritingBlocksCount() { return calculateStatedBlocks(BlockState.STATE_WRITING); }
    public final int downloadedCount() { return calculateStatedBlocks(BlockState.STATE_WRITING) + calculateStatedBlocks(BlockState.STATE_FINISHED); }
    public final int getTotalBlocks() { return blocks.length; }

    public int getBlocksCount() {
        return blocksCount;
    }

    public void finishBlock(int blockIndex) {
        assert(blockIndex < blocksCount);
        assert !blocks[blockIndex].isFinished();
        blocks[blockIndex].finish();
    }

    public void requestBlock(int blockIndex, Peer p, PeerConnection.PeerSpeed speed) {
        assert(blockIndex < blocksCount);
        blocks[blockIndex].request(p, speed);
    }

    public boolean writeBlock(int blockIndex) {
        return writeBlock(blockIndex, null);
    }

    public boolean writeBlock(int blockIndex, org.dkf.jed2k.protocol.Endpoint writer) {
        assert(blockIndex < blocksCount);
        if (blocks[blockIndex].isFree() || blocks[blockIndex].isRequested()) {
            blocks[blockIndex].write();
            blocks[blockIndex].writer = writer;
            return true;
        }

        // block already finished or written, no need write it again
        return false;
    }

    boolean isDownloaded(int blockIndex) {
        assert(blockIndex < blocksCount);
        return blocks[blockIndex].isFinished() || blocks[blockIndex].isWriting();
    }

    boolean isFinished(int blockIndex) {
        assert(blockIndex < blocksCount);
        return blocks[blockIndex].isFinished();
    }

    public void abortDownloading(int blockIndex, Peer p) {
        blocks[blockIndex].abort(p);
    }

    public int pickBlocks(Collection<PieceBlock> rq
            , int orderLength
            , final Peer peer
            , PeerConnection.PeerSpeed speed
            ,  boolean endGame) {

        int res = 0;
        // not end game mode and have no free blocks
        if (!endGame && getDownloadingBlocksCount() == getTotalBlocks()) {
            return res;
        }

        for(int i = 0; i < getTotalBlocks() && res < orderLength; ++i) {
            if (blocks[i].isFree()) {
                rq.add(new PieceBlock(pieceIndex, i));
                blocks[i].request(peer, speed);
                ++res;
                continue;
            }

            if (endGame && blocks[i].isRequested()) {
                if (blocks[i].getDownloadersCount() < 2 && !blocks[i].isAskedTo(peer) && blocks[i].worthAskingAgain(peer, speed)) {
                    blocks[i].request(peer, speed);
                    rq.add(new PieceBlock(pieceIndex, i));
                    ++res;
                }
            }
        }

        return res;
    }

    public int getPieceIndex() {
        return pieceIndex;
    }

    @Override
    public Iterator<DownloadingPiece.Block> iterator() {

        return new Iterator<Block>() {
            private int currentIndex = 0;

            @Override
            public boolean hasNext() {
                assert(blocks != null);
                return currentIndex < blocks.length;
            }

            @Override
            public Block next() {
                return blocks[currentIndex++];
            }

            @Override
            public void remove() {
                throw new UnsupportedOperationException();
            }
        };
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("[");
        for(Block b: blocks) {
            sb.append(b);
        }
        sb.append("]");
        return sb.toString();
    }
}

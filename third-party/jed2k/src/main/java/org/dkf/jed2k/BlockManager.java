package org.dkf.jed2k;

import org.dkf.jed2k.disk.HeldBlocks;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.hash.MD4;
import org.dkf.jed2k.protocol.Hash;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;

/**
 * Created by inkpot on 17.07.2016.
 * this class designed to store information about dedicated piece
 * and partial getHash
 */
public class BlockManager {
    private static final Logger log = LoggerFactory.getLogger(BlockManager.class);
    private Hash pieceHash;
    private MD4 hasher = new MD4();
    private int lastHashedBlock = -1;
    private ByteBuffer[] buffers;
    private int piece;
    /** Size of the blocks written to disk and not kept in memory (0: none): read back when their turn to be hashed comes. */
    private final int[] onDisk;
    /** Blocks kept in memory out of order, counted against the session's limit (null: no limit). */
    private final HeldBlocks held;
    private int kept = 0;

    /** Reads a block of this piece back from the file: fills the buffer up to its limit, then makes it ready to be read. */
    public interface BlockReader {
        void read(int blockIndex, ByteBuffer into) throws JED2KException;
    }

    public BlockManager(int piece, int buffersCount) {
        this(piece, buffersCount, null);
    }

    public BlockManager(int piece, int buffersCount, HeldBlocks held) {
        this.piece = piece;
        this.held = held;
        onDisk = new int[buffersCount];
        buffers = new ByteBuffer[buffersCount];
        Arrays.fill(buffers, null);
    }

    /**
     * One block written to the file: hashed at once when it follows the last one hashed, with
     * those that follow it. Out of order it stays in memory only within the session's limit;
     * the others are read back with [reader], through [buffer] once it is hashed. A failed read leaves the block for the next call (or for {@link #finish}).
     */
    public List<ByteBuffer> registerBlock(int blockIndex, ByteBuffer buffer, BlockReader reader) {
        log.debug("register block {} last hashed block {}", blockIndex, lastHashedBlock);
        assert pieceHash == null;
        assert(buffer.hasRemaining());
        List<ByteBuffer> freeBuffers = new LinkedList<>();
        if (blockIndex <= lastHashedBlock || buffers[blockIndex] != null || onDisk[blockIndex] != 0) {
            // already counted: nothing to keep
            freeBuffers.add(buffer);
            return freeBuffers;
        }
        if (blockIndex != lastHashedBlock + 1) {
            if (held == null || held.take()) {
                buffers[blockIndex] = buffer;
                if (held != null) kept++;
            } else {
                onDisk[blockIndex] = buffer.remaining();
                freeBuffers.add(buffer);
            }
            return freeBuffers;
        }
        hasher.update(buffer);
        lastHashedBlock = blockIndex;
        freeBuffers.add(buffer);
        hashNext(buffer, reader, freeBuffers);
        return freeBuffers;
    }

    /** Hashes the blocks that follow the last one hashed, as far as they go; [scratch] receives those read back. */
    private void hashNext(ByteBuffer scratch, BlockReader reader, List<ByteBuffer> freeBuffers) {
        for (int i = lastHashedBlock + 1; i < buffers.length; ++i) {
            if (buffers[i] != null) {
                hasher.update(buffers[i]);
                freeBuffers.add(buffers[i]);
                buffers[i] = null;
                if (held != null) { held.release(1); kept--; }
            } else if (onDisk[i] != 0) {
                scratch.clear();
                scratch.limit(onDisk[i]);
                try {
                    reader.read(i, scratch);
                } catch (JED2KException e) {
                    log.error("block {} of piece {} not read back: {}", i, piece, e.toString());
                    break;
                }
                hasher.update(scratch);
                onDisk[i] = 0;
            } else break;
            lastHashedBlock = i;
        }
    }

    /**
     * Every block came: hashes those a failed read left aside. Still unreadable, the hash is not
     * the piece's and the piece is downloaded again, as any corrupt one.
     */
    public List<ByteBuffer> finish(BlockReader reader) {
        List<ByteBuffer> freeBuffers = new LinkedList<>();
        if (lastHashedBlock < buffers.length - 1) hashNext(ByteBuffer.allocate(Constants.BLOCK_SIZE_INT), reader, freeBuffers);
        return freeBuffers;
    }

    /** VT-E4: the memory is short. The blocks kept, all in the file already, are read back when their turn comes. */
    public List<ByteBuffer> giveBack() {
        List<ByteBuffer> res = new LinkedList<>();
        for (int i = 0; i < buffers.length; ++i) {
            if (buffers[i] == null) continue;
            onDisk[i] = buffers[i].remaining();
            res.add(buffers[i]);
            buffers[i] = null;
        }
        forget();
        return res;
    }

    /** This piece is dropped: what it kept no longer counts. */
    public void forget() {
        if (held != null) held.release(kept);
        kept = 0;
    }

    public Hash pieceHash() {
        if (pieceHash == null) {
            assert(lastHashedBlock == buffers.length - 1);
            pieceHash = Hash.fromBytes(hasher.digest());
        }

        return pieceHash;
    }

    public int getPieceIndex() {
        return piece;
    }

    public final int getByteBuffersCount() {
        int res = 0;
        for(ByteBuffer b: buffers) {
            if (b != null) ++res;
        }

        return res;
    }

    /**
     *
     * @return list of active buffers
     */
    public List<ByteBuffer> getBuffers() {
        List<ByteBuffer> res = new LinkedList<>();
        for(ByteBuffer b: buffers) {
            if (b != null) res.add(b);
        }

        return res;
    }
}

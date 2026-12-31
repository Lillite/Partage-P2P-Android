package org.dkf.jed2k.disk;

import org.dkf.jed2k.BlockManager;
import org.dkf.jed2k.BlocksEnumerator;
import org.dkf.jed2k.Constants;
import org.dkf.jed2k.data.PieceBlock;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Hash;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.NonWritableChannelException;
import java.util.LinkedList;
import java.util.List;

/**
 * Created by inkpot on 15.07.2016.
 * executes write data into file on disk
 */
public class PieceManager extends BlocksEnumerator {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(PieceManager.class);
    private final FileHandler handler;
    private LinkedList<BlockManager> blockMgrs = new LinkedList<BlockManager>();

    /** Starts of blocks that could not be written (VT-E22): the rest of such a block is refused. Disk thread only. */
    private final java.util.Set<PieceBlock> lostStarts = new java.util.HashSet<PieceBlock>();

    /** The session's limit of blocks kept in memory out of order (null: none). */
    private final HeldBlocks held;
    /** Buffers of a piece hashed after a failed read: given back with the next block written. */
    private final List<ByteBuffer> leftover = new LinkedList<ByteBuffer>();

    public PieceManager(final FileHandler handler, int pieceCount, int blocksInLastPiece) {
        this(handler, pieceCount, blocksInLastPiece, null);
    }

    public PieceManager(final FileHandler handler, int pieceCount, int blocksInLastPiece, final HeldBlocks held) {
        super(pieceCount, blocksInLastPiece);
        this.handler = handler;
        this.held = held;
        assert handler != null;
    }

    private BlockManager getBlockManager(int piece) {
        for(BlockManager mgr: blockMgrs) {
            if (mgr.getPieceIndex() == piece) return mgr;
        }

        blockMgrs.addLast(new BlockManager(piece, blocksInPiece(piece), held));
        return blockMgrs.getLast();
    }

    /** Reads the blocks of [piece] back from the file, for those not kept in memory. */
    private BlockManager.BlockReader reader(final int piece) {
        return new BlockManager.BlockReader() {
            @Override
            public void read(int blockIndex, ByteBuffer into) throws JED2KException {
                try {
                    FileChannel c = handler.getReadChannel();
                    c.position(new PieceBlock(piece, blockIndex).blocksOffset() * Constants.BLOCK_SIZE);
                    while (into.hasRemaining()) {
                        if (c.read(into) < 0) throw new JED2KException(ErrorCode.END_OF_STREAM);
                    }
                    into.flip();
                } catch (IOException e) {
                    throw new JED2KException(ErrorCode.IO_EXCEPTION);
                }
            }
        };
    }

    /**
     * actual write data to file
     * @param b block
     * @param buffer data source
     */
    public List<ByteBuffer> writeBlock(PieceBlock b, final ByteBuffer buffer) throws JED2KException {
        return writeBlock(b, buffer, 0);
    }

    /**
     * Same, for a block whose first [from] bytes are in the file already (VT-E22): [buffer] holds the
     * rest at its place, and gets the start back from the file for the hash.
     */
    public List<ByteBuffer> writeBlock(PieceBlock b, final ByteBuffer buffer, int from) throws JED2KException {
        if (from == 0) lostStarts.remove(b);
        else if (lostStarts.remove(b)) throw new JED2KException(ErrorCode.IO_EXCEPTION);
        FileChannel c = handler.getWriteChannel();
        assert c != null;
        long bytesOffset = b.blocksOffset()* Constants.BLOCK_SIZE;
        BlockManager mgr = getBlockManager(b.pieceIndex);
        assert(mgr != null);

        // TODO - add error handling here with correct buffer return to requester
        try {
            log.debug("write block {} started", b);
            // stage 1 - write block to disk, possibly error occurred
            // buffer must have remaining data
            assert(buffer.hasRemaining());
            buffer.position(from);
            handler.getWriteChannel().position(bytesOffset + from);
            while(buffer.hasRemaining()) handler.getWriteChannel().write(buffer);
            buffer.rewind();
            if (from > 0) {
                ByteBuffer start = buffer.duplicate();
                start.limit(from);
                FileChannel r = handler.getReadChannel();
                r.position(bytesOffset);
                while (start.hasRemaining()) if (r.read(start) < 0) throw new IOException("start of the block not in the file");
            }
            log.debug("write block {} finished", b);
        }
        catch(IOException e) {
            log.error("i/o error on write block {}", e);
            handler.closeChannels();    // do not use total close since in Android we are not able to open it again
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        } catch(NonWritableChannelException e) {
            log.error("i/o error non writeable channel writing {}", e);
            handler.closeChannels();    // do not use total close since in Android we are not able to open it again
            throw new JED2KException(ErrorCode.NON_WRITEABLE_CHANNEL);
        } catch(Exception e) {
            log.error("common error on write block on disk {}", e);
            handler.closeChannels();    // do not use total close since in Android we are not able to open it again
            throw new JED2KException(ErrorCode.INTERNAL_ERROR);
        }

        // stage 2 - prepare getHash and return obsolete blocks if possible
        List<ByteBuffer> res = mgr.registerBlock(b.pieceBlock, buffer, reader(b.pieceIndex));
        return res;
    }

    /** VT-E22, VT-E5: writes the bytes of [buffer], from its position to its limit, at their place in block [b]; nothing is hashed yet. */
    public void writePart(PieceBlock b, final ByteBuffer buffer) throws JED2KException {
        try {
            FileChannel c = handler.getWriteChannel();
            if (buffer.position() == 0) lostStarts.remove(b);
            c.position(b.blocksOffset() * Constants.BLOCK_SIZE + buffer.position());
            while (buffer.hasRemaining()) c.write(buffer);
        } catch (IOException e) {
            lostStarts.add(b);
            handler.closeChannels();
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        } catch (JED2KException e) {
            lostStarts.add(b);
            throw e;
        } catch (RuntimeException | Error e) {
            lostStarts.add(b);
            handler.closeChannels();
            throw new JED2KException(ErrorCode.INTERNAL_ERROR);
        }
    }

    /** VT-E4: gives back the memory of the blocks kept out of order. */
    public List<ByteBuffer> giveBack() {
        List<ByteBuffer> res = new LinkedList<ByteBuffer>();
        for (BlockManager mgr : blockMgrs) res.addAll(mgr.giveBack());
        return res;
    }

    /**
     * restore block in piece managers after application restart
     * works like write block method but reads data from file to buffer
     *
     * @param b piece block of data
     * @param buffer buffer from common session pool as memory for operation
     * @param fileSize size of file associated with transfer
     * @return free buffers
     * @throws JED2KException
     */
    public List<ByteBuffer> restoreBlock(PieceBlock b, ByteBuffer buffer, long  fileSize) throws JED2KException {
        FileChannel c = handler.getReadChannel();
        assert c != null;
        assert(fileSize > 0);

        long bytesOffset = b.blocksOffset()*Constants.BLOCK_SIZE;
        BlockManager mgr = getBlockManager(b.pieceIndex);

        // prepare buffer for reading from file
        buffer.clear();
        buffer.limit(b.size(fileSize));

        try {
            // read data from file to buffer
            handler.getReadChannel().position(bytesOffset);
            while(buffer.hasRemaining()) {
                // fichier plus court que prévu : erreur au lieu de boucler indéfiniment
                if (handler.getReadChannel().read(buffer) < 0) throw new JED2KException(ErrorCode.END_OF_STREAM);
            }
            buffer.flip();
        }
        catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        }

        // register buffer as usual in blocks manager and return free blocks
        assert(buffer.remaining() == b.size(fileSize));
        List<ByteBuffer> res = mgr.registerBlock(b.pieceBlock, buffer, reader(b.pieceIndex));
        assert res != null;
        return res;
    }

    public Hash hashPiece(int pieceIndex) {
        BlockManager mgr = getBlockManager(pieceIndex);
        assert(mgr != null);
        leftover.addAll(mgr.finish(reader(pieceIndex)));
        leftover.addAll(mgr.getBuffers());
        blockMgrs.remove(mgr);
        mgr.forget();
        return mgr.pieceHash();
    }

    /** Buffers the last hashes freed, to give back to the pool. */
    List<ByteBuffer> takeLeftover() {
        List<ByteBuffer> res = new LinkedList<>(leftover);
        leftover.clear();
        return res;
    }

    /**
     * close file and release resources
     * @return list of ByteBuffers for buffer pool deallocation
     */
    public List<ByteBuffer> releaseFile(boolean deleteFile) {
        handler.close();
        try {
            if (deleteFile) handler.deleteFile();
        } catch(JED2KException e) {
            log.error("unable to delete file {}", e);
        }

        return abort();
    }

    /**
     * abort piece manager - clear all block managers buffers and remove them
     * @return
     */
    public List<ByteBuffer> abort() {
        List<ByteBuffer> res = takeLeftover();
        for(BlockManager mgr: blockMgrs) {
            res.addAll(mgr.getBuffers());
            mgr.forget();
        }

        blockMgrs.clear();

        return res;
    }

    /**
     * delete file on disk
     */
    public void deleteFile() throws JED2KException {
        handler.deleteFile();
    }

    public final File getFile() {
        return handler.getFile();
    }
}

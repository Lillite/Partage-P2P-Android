package org.dkf.jed2k.disk;

import org.dkf.jed2k.Transfer;
import org.dkf.jed2k.data.PieceBlock;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;

import java.nio.ByteBuffer;
import java.util.LinkedList;

/**
 * callable for async write to disk
 * uses transfer's piece manager to execute write from dedicated thread
 * Created by inkpot on 15.07.2016.
 */
public class AsyncWrite extends TransferCallable<AsyncOperationResult> {
    final PieceBlock block;
    final ByteBuffer buffer;
    /** Bytes of the block already in the file, not in the buffer. */
    final int from;

    // TODO - check parameters here, most likely no need peer request, use piece block here
    public AsyncWrite(final PieceBlock block, final ByteBuffer b, final Transfer t) { this(block, b, t, 0); }

    public AsyncWrite(final PieceBlock block, final ByteBuffer b, final Transfer t, final int from) {
        super(t);
        assert b != null;
        assert block != null;
        assert t != null;
        boolean hasRemaining = b.hasRemaining();
        assert hasRemaining;
        this.block = block;
        buffer = b;
        this.from = from;
    }

    @Override
    public AsyncOperationResult call() throws Exception {
        try {
            return new AsyncWriteResult(block
                    , getTransfer().getPieceManager().writeBlock(block, buffer, from)
                    , getTransfer(), ErrorCode.NO_ERROR);
        } catch(JED2KException e) {
            return new AsyncWriteResult(block
                    , new LinkedList<ByteBuffer>(){{addLast(buffer);}}
                    , getTransfer()
                    , e.getErrorCode());
        } catch(Throwable e) {
            // out of memory included: the buffer must come back
            return new AsyncWriteResult(block
                    , new LinkedList<ByteBuffer>(){{addLast(buffer);}}
                    , getTransfer()
                    , ErrorCode.INTERNAL_ERROR);
        }
    }
}

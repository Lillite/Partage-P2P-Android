package org.dkf.jed2k.disk;

import org.dkf.jed2k.DownloadingPiece;
import org.dkf.jed2k.Transfer;
import org.dkf.jed2k.data.PieceBlock;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;

import java.nio.ByteBuffer;

/**
 * Writes the bytes received of a block that is not whole yet, at their place in the file: its source
 * left (VT-E22), or its buffer is needed by another source (VT-E5).
 */
public class AsyncWritePart extends TransferCallable<AsyncOperationResult> {
    private final PieceBlock block;
    private final DownloadingPiece piece;
    private final ByteBuffer buffer;

    public AsyncWritePart(final PieceBlock block, final DownloadingPiece piece, final ByteBuffer buffer, final Transfer t) {
        super(t);
        this.block = block;
        this.piece = piece;
        this.buffer = buffer;
    }

    @Override
    public AsyncOperationResult call() {
        BaseErrorCode ec = ErrorCode.NO_ERROR;
        try {
            getTransfer().getPieceManager().writePart(block, buffer);
        } catch (JED2KException e) {
            ec = e.getErrorCode();
        } catch (Throwable e) {
            // out of memory included: the buffer must come back
            ec = ErrorCode.INTERNAL_ERROR;
        }
        final BaseErrorCode code = ec;
        return new AsyncOperationResult() {
            @Override
            public void onCompleted() { getTransfer().onPartWritten(block, piece, buffer, code); }

            @Override
            public BaseErrorCode getCode() { return code; }
        };
    }
}

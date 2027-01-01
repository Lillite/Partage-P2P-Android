package org.dkf.jed2k.disk;

import org.dkf.jed2k.Transfer;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;

import java.nio.ByteBuffer;
import java.util.List;

/** VT-E4: the memory ran out, the blocks a transfer keeps out of order go back to the pool. */
public class AsyncGiveBack extends TransferCallable<AsyncOperationResult> {
    public AsyncGiveBack(final Transfer t) { super(t); }

    @Override
    public AsyncOperationResult call() {
        final List<ByteBuffer> buffers = getTransfer().getPieceManager().giveBack();
        return new AsyncOperationResult() {
            @Override
            public void onCompleted() { getTransfer().returnBuffers(buffers); }

            @Override
            public BaseErrorCode getCode() { return ErrorCode.NO_ERROR; }
        };
    }
}

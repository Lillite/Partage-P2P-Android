package org.dkf.jed2k.disk;

import org.dkf.jed2k.Transfer;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.protocol.Hash;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Created by ap197_000 on 16.08.2016.
 */
public class AsyncHashResult implements AsyncOperationResult {
    final Hash hash;
    final Transfer transfer;
    final int piece;
    final List<ByteBuffer> buffers;

    public AsyncHashResult(final Hash h, final Transfer t, final int pieceIndex, final List<ByteBuffer> freed) {
        hash = h;
        transfer = t;
        piece = pieceIndex;
        buffers = freed;
    }

    @Override
    public void onCompleted() {
        transfer.returnBuffers(buffers);
        transfer.onPieceHashCompleted(piece, hash);
    }

    @Override
    public BaseErrorCode getCode() {
        return ErrorCode.NO_ERROR;
    }
}

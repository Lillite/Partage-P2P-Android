package org.dkf.jed2k.protocol.kad;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.ReqDispatcher;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.UInt16;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/**
 * Created by inkpot on 15.11.2016.
 */
public class Kad2SearchKeysReq implements Serializable, KadDispatchable {
    private KadId target = new KadId();
    private UInt16 startPos = new UInt16(0);
    /**
     * Search expression (same tree as an eD2k server search) the storing node filters its
     * results with; eMule flags it with bit 0x8000 of the start position.
     */
    private Serializable expression = null;
    /** Expression bytes of a received request. */
    private byte[] rawExpression = null;

    public static final int EXPRESSION_FLAG = 0x8000;

    @Override
    public ByteBuffer get(ByteBuffer src) throws JED2KException {
        target.get(src);
        startPos.get(src);
        if ((startPos.intValue() & EXPRESSION_FLAG) != 0 && src.hasRemaining()) {
            rawExpression = new byte[src.remaining()];
            src.get(rawExpression);
        }
        return src;
    }

    @Override
    public ByteBuffer put(ByteBuffer dst) throws JED2KException {
        target.put(dst);
        if (expression != null) {
            new UInt16(startPos.intValue() | EXPRESSION_FLAG).put(dst);
            return expression.put(dst);
        }
        return startPos.put(dst);
    }

    @Override
    public int bytesCount() {
        return target.bytesCount() + startPos.bytesCount() + (expression != null ? expression.bytesCount() : 0);
    }

    public void setExpression(final Serializable expression) {
        this.expression = expression;
    }

    /** Raw search expression of a received request, or null. */
    public byte[] getRawExpression() {
        return rawExpression;
    }

    @Override
    public void dispatch(ReqDispatcher dispatcher, final InetSocketAddress address) {
        dispatcher.process(this, address);
    }

    public KadId getTarget() {
        return this.target;
    }

    public UInt16 getStartPos() {
        return this.startPos;
    }

    public void setTarget(KadId target) {
        this.target = target;
    }

    public void setStartPos(UInt16 startPos) {
        this.startPos = startPos;
    }
}

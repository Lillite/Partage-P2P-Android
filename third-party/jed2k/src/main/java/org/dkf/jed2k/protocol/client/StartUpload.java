package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.protocol.Hash;

public class StartUpload extends Hash implements org.dkf.jed2k.protocol.Dispatchable {

    public StartUpload() {
        super();
    }

    public StartUpload(Hash h) {
        super(h);
    }

    /** Old clients send the request without the file hash. */
    @Override
    public java.nio.ByteBuffer get(java.nio.ByteBuffer src) throws org.dkf.jed2k.exception.JED2KException {
        return src.remaining() >= org.dkf.jed2k.hash.MD4.HASH_SIZE ? super.get(src) : src;
    }

    @Override
    public void dispatch(org.dkf.jed2k.protocol.Dispatcher dispatcher) throws org.dkf.jed2k.exception.JED2KException {
        dispatcher.onStartUpload(this);
    }

    @Override
    public String toString() {
        return String.format("StartUpload %s", super.toString());
    }
}

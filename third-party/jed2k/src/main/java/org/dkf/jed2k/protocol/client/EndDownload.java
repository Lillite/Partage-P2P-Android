package org.dkf.jed2k.protocol.client;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Dispatchable;
import org.dkf.jed2k.protocol.Dispatcher;
import org.dkf.jed2k.protocol.Hash;

/** OP_END_OF_DOWNLOAD: the remote client finished (or dropped) the file it was downloading from us. */
public class EndDownload extends Hash implements Dispatchable {
    public EndDownload() {
        super();
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onEndDownload(this);
    }
}

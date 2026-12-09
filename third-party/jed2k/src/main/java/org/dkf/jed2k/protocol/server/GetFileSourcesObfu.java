package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.protocol.Hash;

/** OP_GETSOURCES_OBFU (0x23): same body as OP_GETSOURCES, answered with crypt options and user hashes. */
public class GetFileSourcesObfu extends GetFileSources {
    public GetFileSourcesObfu() {
        super();
    }

    public GetFileSourcesObfu(Hash h, int hi, int lo) {
        super(h, hi, lo);
    }
}

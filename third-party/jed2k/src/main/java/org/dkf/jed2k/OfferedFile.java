package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;

/** A file published on the servers (OP_OFFERFILES). */
public final class OfferedFile {
    public final Hash hash;
    public final long size;
    public final String name;
    /** eD2k type ("Audio", "Video", "Image", "Pro", "Doc", "Arc", "Iso") or empty. */
    public final String type;
    public final boolean complete;

    public OfferedFile(Hash hash, long size, String name, String type, boolean complete) {
        this.hash = hash;
        this.size = size;
        this.name = name;
        this.type = type;
        this.complete = complete;
    }
}

package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.kad.KadId;

/** Result of a Kad store: how many of the closest nodes acknowledged it. */
public interface PublishListener {
    void published(KadId target, int stored, int asked);
}

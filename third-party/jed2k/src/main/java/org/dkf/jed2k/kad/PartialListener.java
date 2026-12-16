package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.kad.KadSearchEntry;

import java.util.List;

/**
 * A search listener that also hears each node's answer as it comes (VF-20): the application
 * can show results before the search ends. {@link #process} still gets everything at the end.
 */
public interface PartialListener extends Listener {
    /** The entries one node just returned (the same entries come again in {@link #process}). */
    void partial(final List<KadSearchEntry> data);
}

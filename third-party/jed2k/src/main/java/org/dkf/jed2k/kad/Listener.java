package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.kad.KadSearchEntry;

import java.util.List;

/**
 * Created by apavlov on 09.12.16.
 */
public interface Listener {
    public void process(final List<KadSearchEntry> data);

    /**
     * A background search (the application's harvest), not one a user waits for: it never takes
     * the last request a node allows us in its minute (see {@link KadRequestPace}).
     */
    default boolean isBackground() { return false; }
}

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

    /**
     * #235: the search waits for another search of its target to end (one per target at a time);
     * {@link #started} comes once it really starts. The application counts its delay from then.
     */
    default void waiting() { }

    /** #235: a search that waited really starts now (never called for one that started at once). */
    default void started() { }
}

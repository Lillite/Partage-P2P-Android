package org.dkf.jed2k.kad;

import java.util.concurrent.atomic.AtomicLong;

/**
 * RS-3, RS-4, RS-34: how Kad lookups reach their storing nodes, as eMule does. The application sets
 * them before each search (SearchTuning.applyToKad); the defaults here are the application's: RS-4
 * on, RS-3 and RS-34 off until a bench shows their gain (MesuresRechercheEmuleTest, A/B on the real
 * network). The counters say what each switch did, for the bench and the diagnostic.
 */
public final class KadTuning {
    /** RS-3: the 2 closest nodes asked never answered: the closest one that did is asked for 11 contacts. */
    public static volatile boolean findValueMore = false;
    /** RS-4: the direct step asks the nodes within eMule's SEARCHTOLERANCE (all of them when fewer than 3 are). */
    public static volatile boolean directTolerance = true;
    /** RS-34: a close storing node that stayed mute is asked once more (a lost UDP packet). */
    public static volatile boolean retryMute = false;

    /** Closest nodes of the direct step asked again when mute, at most. */
    public static final int RETRY_CLOSEST = 5;

    public static final AtomicLong moreAsked = new AtomicLong();
    public static final AtomicLong directOutside = new AtomicLong();
    public static final AtomicLong muteRetried = new AtomicLong();

    private KadTuning() {}
}

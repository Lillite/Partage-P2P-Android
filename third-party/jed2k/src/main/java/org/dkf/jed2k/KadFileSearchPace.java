package org.dkf.jed2k;

import java.util.ArrayDeque;

/**
 * RS-86: eMule's pace for Kad source searches of files that already have sources (eMule 0.72a,
 * PartFile.cpp and opcodes.h): one new search a second at most (KADEMLIAASKTIME), at most five at
 * a time (KADEMLIATOTALFILE; a file search lives 45 s, SEARCHFILE_LIFETIME), and for each file
 * 1 h, then 2 h... up to 7 h between two searches (KADEMLIAREASKTIME times the searches made).
 */
public final class KadFileSearchPace {
    public static final long ASK_GAP_MS = 1000;
    public static final int MAX_AT_ONCE = 5;
    public static final long SEARCH_LIFETIME_MS = 45_000;
    public static final long REASK_MS = 3600_000;
    public static final int MAX_FACTOR = 7;

    private final ArrayDeque<Long> started = new ArrayDeque<Long>();

    /** Whether a new file search may start at [now] (ms), counting it as started when it may. */
    public synchronized boolean tryStart(long now) {
        while (!started.isEmpty() && now - started.peekFirst() >= SEARCH_LIFETIME_MS) started.pollFirst();
        if (started.size() >= MAX_AT_ONCE) return false;
        if (!started.isEmpty() && now - started.peekLast() < ASK_GAP_MS) return false;
        started.addLast(now);
        return true;
    }

    /** eMule's MAX_SOURCES_FILE_UDP (opcodes.h): past 50 sources, no more Kad searches for the file. */
    public static final int MAX_SOURCES_UDP = 50;

    /** eMule's GetMaxSourcePerFileUDP (PartFile.cpp): three quarters of the file's limit, 50 at most. */
    public static int udpLimit(int sourceLimit) {
        return (int) Math.min(MAX_SOURCES_UDP, Math.max(1L, sourceLimit * 3L / 4));
    }

    /** Whether a file is due for one: Kad up, its time come, and fewer sources than [limit] (eMule: GetMaxSourcePerFileUDP() > GetSourceCount()). */
    public static boolean due(boolean kadReady, long now, long next, int sources, int limit) {
        return kadReady && now >= next && sources < limit;
    }

    /** A file search started outside this pace (a file with no connection): counted among those alive. */
    public synchronized void note(long now) {
        started.addLast(now);
        while (started.size() > 64) started.pollFirst();
    }

    /** Delay before the file's next search, after its [searches]-th one (1 to 7 h). */
    public static long nextDelay(int searches) {
        return REASK_MS * Math.max(1, Math.min(MAX_FACTOR, searches));
    }
}

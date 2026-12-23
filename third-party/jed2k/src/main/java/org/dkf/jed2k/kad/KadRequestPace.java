package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.kad.Kad2Req;
import org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq;
import org.dkf.jed2k.protocol.kad.Kad2SearchNotesReq;
import org.dkf.jed2k.protocol.kad.Kad2SearchSourcesReq;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Our lookup and search requests to one node never pass the flood limits eMule and aMule apply to
 * each IP (eMule kademlia/net/PacketTracking.cpp, InTrackListIsAllowedPacket): KADEMLIA2_REQ 10 a
 * minute, KADEMLIA2_SEARCH_KEY_REQ, _SOURCE_REQ and _NOTES_REQ 3 a minute each, one more allowed
 * every 60 / limit seconds (here 2 s more, for the time packets take, timed on a monotonic clock).
 * The other tracked packets (hello, publish, ping, firewall, buddy) are paced as before by their
 * own callers. Past the limit the node drops the request (and counts it); past 5 times the
 * limit it bans our IP. Several searches at once (RS-2, RS-6), a node asked again (RS-34) or the
 * next pages could reach a node more often: such a request is not sent, the node is left for this
 * search instead (counted in {@link #held}).
 */
public final class KadRequestPace {
    private static final class Track {
        int count;
        long first;
    }

    private static final long MARGIN_MS = 2_000L;

    private final Map<Long, Track> tracks = new HashMap<>();
    private long lastCleanup = 0;
    /** Requests not sent: the node would have dropped them. */
    public final java.util.concurrent.atomic.AtomicLong held = new java.util.concurrent.atomic.AtomicLong();

    /** Requests per minute eMule accepts from one IP for this packet, 0 for one it does not track. */
    static int perMinute(final Serializable s) {
        if (s instanceof Kad2Req) return 10;
        if (s instanceof Kad2SearchKeysReq || s instanceof Kad2SearchSourcesReq || s instanceof Kad2SearchNotesReq) return 3;
        return 0;
    }

    /** May [s] go to [ip] at [now] (ms)? Counted as sent when it may, as eMule counts it. */
    public boolean allow(final Serializable s, int ip, long now) {
        return allow(s, ip, now, false);
    }

    /**
     * Same, for a [background] search (the harvest): it never takes the node's last allowed request
     * of the minute, kept for the user's own searches.
     */
    public synchronized boolean allow(final Serializable s, int ip, long now, boolean background) {
        final int perMinute = perMinute(s);
        if (perMinute == 0) return true;
        final int limit = background ? Math.max(1, perMinute - 1) : perMinute;
        if (now - lastCleanup > 12 * 60_000L) cleanup(now);
        final long key = ((long) s.getClass().getName().hashCode() << 32) | (ip & 0xFFFFFFFFL);
        Track t = tracks.get(key);
        if (t == null) {
            t = new Track();
            t.first = now;
            tracks.put(key, t);
        }
        // 2 s more than eMule: it times arrivals, we time sends, and packets do not all take as long
        final long step = 60_000L / perMinute + MARGIN_MS;
        // eMule's decay: one request forgotten every 60 / limit seconds since the first one counted
        if (t.count > 0 && now - t.first > step) {
            final long gone = (now - t.first) / step;
            if (gone > t.count) {
                t.count = 0;
                t.first = now;
            } else {
                t.count -= (int) gone;
                t.first += step * gone;
            }
        }
        if (t.count == 0) t.first = now;
        if (t.count + 1 > limit) {
            held.incrementAndGet();
            return false;
        }
        t.count++;
        return true;
    }

    private void cleanup(long now) {
        lastCleanup = now;
        for (Iterator<Track> it = tracks.values().iterator(); it.hasNext();) {
            if (now - it.next().first > 5 * 60_000L) it.remove();
        }
    }
}

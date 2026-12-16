package org.dkf.jed2k.kad;

import org.dkf.jed2k.Time;
import org.dkf.jed2k.protocol.Endpoint;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Kad reachability, as eMule judges it.
 * TCP: we send KADEMLIA_FIREWALLED2_REQ to a few nodes; each answers with the address it
 * sees (KADEMLIA_FIREWALLED_RES) and tries our TCP port; a success comes back as
 * KADEMLIA_FIREWALLED_ACK_RES. Two acknowledgements (one when we could ask only one or two
 * nodes) mean the port is open.
 * UDP: a Kad request from a node we never wrote to can only arrive if our UDP port is open
 * (a NAT drops it otherwise); two such nodes are enough.
 * Not thread safe: used under the tracker's lock.
 */
public class FirewallCheck {
    public static final long WINDOW_MS = 60_000;
    public static final long RECHECK_MS = 3600_000;
    public static final long RECHECK_SMALL_MS = 300_000;
    /** No node could be asked (network just changed, table empty): try again soon. */
    public static final long RECHECK_EMPTY_MS = 30_000;
    public static final int NODES = 4;

    private final Map<Integer, Long> asked = new HashMap<>();
    private final Set<Integer> acks = new HashSet<>();
    private final Map<Integer, Integer> seenAs = new HashMap<>();
    private long started = 0;
    private long finished = 0;
    private Boolean tcpFirewalled = null;
    private int externalIp = 0;

    /** IPs we wrote to (bounded), to tell unsolicited requests apart. */
    private final LinkedHashMap<Integer, Boolean> contacted = new LinkedHashMap<Integer, Boolean>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Boolean> e) { return size() > 20_000; }
    };
    private final Set<Integer> unsolicited = new HashSet<>();

    private Boolean forced = null;

    /** Tests and diagnosis: pretend the TCP port is (not) reachable; null returns to real checks. */
    public void force(Boolean firewalled) {
        forced = firewalled;
        if (firewalled != null) tcpFirewalled = firewalled;
    }

    public boolean running() { return started != 0 && finished < started; }

    public boolean due() {
        long now = Time.currentTime();
        long wait = waitAfter(asked.size());
        return forced == null && !running() && (finished == 0 || now - finished > wait);
    }

    public void begin() {
        asked.clear();
        acks.clear();
        seenAs.clear();
        started = Time.currentTime();
    }

    public void asked(Endpoint ep) {
        asked.put(ep.getIP(), Time.currentTime());
    }

    public int askedCount() { return asked.size(); }

    /** Few nodes asked last time (small table at start): check again sooner; none at all: soon. */
    public static long waitAfter(int askedCount) {
        if (askedCount == 0) return RECHECK_EMPTY_MS;
        return askedCount >= 3 ? RECHECK_MS : RECHECK_SMALL_MS;
    }

    /**
     * CX-56: only a request from the Internet says the box lets Kad in; a node on the same network
     * (an aMule on the home PC) or behind the same carrier's CGNAT (100.64.0.0/10) reaches us without it.
     */
    public static boolean fromInternet(java.net.InetAddress a) {
        if (a == null || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isAnyLocalAddress()) return false;
        byte[] b = a.getAddress();
        return !(b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64);
    }

    /** KADEMLIA_FIREWALLED_RES; false when we did not ask that node. */
    public boolean response(Endpoint from, int ourIp) {
        if (!asked.containsKey(from.getIP())) return false;
        if (ourIp != 0) seenAs.put(from.getIP(), ourIp);
        return true;
    }

    /** KADEMLIA_FIREWALLED_ACK_RES; false when we did not ask that node. */
    public boolean ack(Endpoint from) {
        if (!asked.containsKey(from.getIP())) return false;
        acks.add(from.getIP());
        if (running() && acks.size() >= needed()) finish();
        return true;
    }

    private int needed() { return asked.size() <= 2 ? 1 : 2; }

    public void tick() {
        if (running() && Time.currentTime() - started > WINDOW_MS) finish();
    }

    private void finish() {
        finished = Time.currentTime();
        if (asked.isEmpty()) return;
        tcpFirewalled = acks.size() < needed();
        // The address most nodes saw.
        Map<Integer, Integer> votes = new HashMap<>();
        for (int ip : seenAs.values()) votes.merge(ip, 1, Integer::sum);
        int best = 0, n = 0;
        for (Map.Entry<Integer, Integer> e : votes.entrySet()) if (e.getValue() > n) { best = e.getKey(); n = e.getValue(); }
        if (best != 0) externalIp = best;
    }

    /**
     * CX-56: the phone changed network: what was proved of the old one (TCP reached, UDP requests
     * from unknown nodes) says nothing of the new one. Unknown again until the next check; the nodes
     * we wrote to stay known (a request from them is still no proof).
     */
    public void networkChanged() {
        tcpFirewalled = forced;
        unsolicited.clear();
        // a check under way asked the old network's nodes: the next one starts afresh
        started = 0;
        finished = 0;
    }

    public void wrote(int ip) { contacted.put(ip, Boolean.TRUE); }

    /** A request (not a response) came from this address. */
    public void request(int ip) {
        if (!contacted.containsKey(ip) && unsolicited.size() < 64) unsolicited.add(ip);
    }

    /** null while unknown. */
    public Boolean getTcpFirewalled() { return tcpFirewalled; }

    public boolean isUdpOpen() { return unsolicited.size() >= 2; }

    /** Our address as Kad nodes see it, in Endpoint byte order (0 unknown). */
    public int getExternalIp() { return externalIp; }

    public int getAcks() { return acks.size(); }

    public long getLastCheck() { return finished; }
}

package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.Endpoint;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Kad protections, after eMule's (RoutingBin.cpp, PacketTracking.cpp):
 * <ul>
 * <li>contacts: valid public addresses only (LAN only when allowed), not in the IP filter,
 * not banned; at most {@link #MAX_PER_SUBNET} per /24 in the whole table and
 * {@link #MAX_PER_SUBNET_BUCKET} per /24 in one bucket (one per IP is the table's own rule);</li>
 * <li>requests: per IP and per kind, at most so many a minute; beyond, they are dropped, and an
 * IP sending five times the limit is banned for an hour;</li>
 * <li>index: one source and one note per IP for a file (a new one replaces the old).</li>
 * </ul>
 * All methods run on the Kad thread, except the counters and setters.
 */
public class KadGuard {
    public static final int MAX_PER_SUBNET = 10;
    public static final int MAX_PER_SUBNET_BUCKET = 2;
    public static final long BAN_TIME = 3600_000L;
    private static final long WINDOW = 60_000L;

    /** Kinds of requests, with eMule-like limits per IP and minute. */
    public enum Kind {
        HELLO(6), ROUTING(20), SEARCH(12), PUBLISH(24), FIREWALL(4), PING(6), BOOTSTRAP(3), BUDDY(6), OTHER(30);
        public final int perMinute;
        Kind(int perMinute) { this.perMinute = perMinute; }
    }

    private volatile boolean allowLan = false;
    private volatile int maxPerSubnetBucket = MAX_PER_SUBNET_BUCKET;

    /** Contacts of one /24 allowed in a bucket (eMule: 2); 1 to 10. */
    public void setMaxPerSubnetBucket(int n) { maxPerSubnetBucket = Math.max(1, Math.min(MAX_PER_SUBNET, n)); }
    public int getMaxPerSubnetBucket() { return maxPerSubnetBucket; }
    private volatile Predicate<InetAddress> blocked = null;

    private final Map<Integer, Long> bans = new HashMap<>();
    private final Map<Long, int[]> counts = new HashMap<>();
    private long windowStart = 0;

    private volatile long dropped = 0;
    private volatile long refusedContacts = 0;
    private volatile int banCount = 0;

    public void setAllowLan(boolean allow) { allowLan = allow; }
    public boolean isAllowLan() { return allowLan; }

    /** The IP filter and user bans: true when the address must be ignored. */
    public void setBlocked(Predicate<InetAddress> blocked) { this.blocked = blocked; }

    public long getDropped() { return dropped; }
    public long getRefusedContacts() { return refusedContacts; }
    public synchronized int getBanned() { purge(System.currentTimeMillis()); return bans.size(); }

    /** Endpoint IPs keep the first octet in the low byte. */
    static int octet(int ip, int i) { return (ip >>> (8 * i)) & 0xFF; }

    static int subnet(int ip) { return ip & 0x00FFFFFF; }

    public static boolean isLan(int ip) {
        int a = octet(ip, 0), b = octet(ip, 1);
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
    }

    /** Addresses no Internet contact can have: 0/8, loopback, CGNAT, multicast and reserved. */
    public static boolean isBogon(int ip) {
        int a = octet(ip, 0), b = octet(ip, 1);
        return a == 0 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127) || (a == 192 && b == 0 && octet(ip, 2) == 2);
    }

    private InetAddress inet(int ip) {
        try {
            return InetAddress.getByAddress(new byte[]{(byte) octet(ip, 0), (byte) octet(ip, 1), (byte) octet(ip, 2), (byte) octet(ip, 3)});
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized boolean isBanned(int ip) {
        Long until = bans.get(ip);
        if (until == null) return false;
        if (until < System.currentTimeMillis()) { bans.remove(ip); return false; }
        return true;
    }

    public synchronized void ban(int ip) {
        if (bans.put(ip, System.currentTimeMillis() + BAN_TIME) == null) banCount++;
    }

    private boolean filtered(int ip) {
        Predicate<InetAddress> b = blocked;
        if (b == null) return false;
        InetAddress a = inet(ip);
        try {
            return a != null && b.test(a);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** May this address be a contact of our routing table? */
    public boolean acceptContact(final Endpoint ep) {
        int ip = ep.getIP();
        boolean ok = ep.getPort() > 0 && ep.getPort() <= 65535 && !isBogon(ip) && (allowLan || !isLan(ip)) && !isBanned(ip) && !filtered(ip);
        if (!ok) refusedContacts++;
        return ok;
    }

    /** Is a packet from this address to be read at all (IP filter, ban)? */
    public boolean acceptFrom(final InetSocketAddress address) {
        if (address == null || address.getAddress() == null) return false;
        int ip = Endpoint.fromInet(address).getIP();
        if (isBanned(ip) || filtered(ip)) {
            dropped++;
            return false;
        }
        return true;
    }

    /** Counts one request of [kind] from [address]; false when over the limit (drop it). */
    public synchronized boolean allowRequest(final InetSocketAddress address, final Kind kind) {
        long now = System.currentTimeMillis();
        if (now - windowStart >= WINDOW) {
            counts.clear();
            windowStart = now;
            purge(now);
        }
        int ip = Endpoint.fromInet(address).getIP();
        long key = ((long) ip << 8) | kind.ordinal();
        int[] c = counts.get(key);
        if (c == null) {
            if (counts.size() > 50_000) return true; // never grow without bound under a spoofed flood
            c = new int[1];
            counts.put(key, c);
        }
        c[0]++;
        if (c[0] <= kind.perMinute) return true;
        dropped++;
        if (c[0] > kind.perMinute * 5) ban(ip);
        return false;
    }

    private void purge(long now) {
        Iterator<Map.Entry<Integer, Long>> it = bans.entrySet().iterator();
        while (it.hasNext()) if (it.next().getValue() < now) it.remove();
    }

    /** eMule's kinds for a Kad 2 opcode. */
    public static Kind kindOf(byte opcode) {
        switch (opcode & 0xFF) {
            case 0x11: return Kind.HELLO;              // KADEMLIA2_HELLO_REQ
            case 0x21: return Kind.ROUTING;            // KADEMLIA2_REQ
            case 0x01: return Kind.BOOTSTRAP;          // KADEMLIA2_BOOTSTRAP_REQ
            case 0x33: case 0x34: case 0x35: return Kind.SEARCH;
            case 0x43: case 0x44: case 0x45: return Kind.PUBLISH;
            case 0x50: case 0x53: return Kind.FIREWALL;
            case 0x60: return Kind.PING;
            case 0x51: case 0x52: return Kind.BUDDY;
            default: return Kind.OTHER;
        }
    }
}

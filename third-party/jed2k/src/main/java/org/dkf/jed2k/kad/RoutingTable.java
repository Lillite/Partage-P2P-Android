package org.dkf.jed2k.kad;

import com.google.gson.annotations.SerializedName;
import org.dkf.jed2k.Checker;
import org.dkf.jed2k.Pair;
import org.dkf.jed2k.Time;
import org.dkf.jed2k.Utils;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.kad.KadId;
import org.slf4j.Logger;

import java.util.*;

/**
 * Created by inkpot on 23.11.2016.
 */
public class RoutingTable {

    private static final Logger log = org.slf4j.LoggerFactory.getLogger(RoutingTable.class);
    private static int MAX_FAIL_COUNT = 20;
    /** ED-84: eMule's KBASE and KK (kademlia/Defines.h). */
    static final int FULL_LEVELS = 4;
    static final int CLOSE_ZONES = 5;
    /** ED-87: between two lookups that explore new zones, and between two that refresh known ones. */
    static final long EXPLORE_GAP = Time.seconds(10);
    static final long REFRESH_GAP = Time.seconds(45);
    /** ED-88: a contact silent this long is greeted; the same one again after CHECK_AGAIN at the earliest. */
    static final long CHECK_AFTER = Time.minutes(90);
    static final long CHECK_AGAIN = Time.minutes(10);

    public static class RoutingTableBucket {

        @SerializedName("Replacements")
        private ArrayList<NodeEntry> replacements = new ArrayList<>();

        @SerializedName("Live")
        private ArrayList<NodeEntry> liveNodes = new ArrayList<>();

        @SerializedName("LastActive")
        private long lastActive = Time.currentTime();

        /** ED-84: this zone holds the contacts whose distance to us starts with the [level] bits of [zone]. */
        @SerializedName("Level")
        private final int level;

        @SerializedName("Zone")
        private final long zone;

        /** ED-87: a lookup was already made in this zone. */
        @SerializedName("Explored")
        private boolean explored = false;

        public RoutingTableBucket() {
            this(0, 0);
        }

        RoutingTableBucket(int level, long zone) {
            this.level = level;
            this.zone = zone;
        }

        public int getLevel() {
            return this.level;
        }

        public long getZone() {
            return this.zone;
        }

        void removeEntry(final NodeEntry e) {
            replacements.remove(e);
            liveNodes.remove(e);
        }

        public ArrayList<NodeEntry> getReplacements() {
            return this.replacements;
        }

        public ArrayList<NodeEntry> getLiveNodes() {
            return this.liveNodes;
        }

        public long getLastActive() {
            return this.lastActive;
        }

        public void setReplacements(ArrayList<NodeEntry> replacements) {
            this.replacements = replacements;
        }

        public void setLiveNodes(ArrayList<NodeEntry> liveNodes) {
            this.liveNodes = liveNodes;
        }

        public void setLastActive(long lastActive) {
            this.lastActive = lastActive;
        }

        public boolean equals(final Object o) {
            if (o == this) return true;
            if (!(o instanceof RoutingTableBucket)) return false;
            final RoutingTableBucket other = (RoutingTableBucket) o;
            if (!other.canEqual((Object) this)) return false;
            final Object this$replacements = this.getReplacements();
            final Object other$replacements = other.getReplacements();
            if (this$replacements == null ? other$replacements != null : !this$replacements.equals(other$replacements))
                return false;
            final Object this$liveNodes = this.getLiveNodes();
            final Object other$liveNodes = other.getLiveNodes();
            if (this$liveNodes == null ? other$liveNodes != null : !this$liveNodes.equals(other$liveNodes))
                return false;
            if (this.getLastActive() != other.getLastActive()) return false;
            return true;
        }

        protected boolean canEqual(final Object other) {
            return other instanceof RoutingTableBucket;
        }

        public int hashCode() {
            final int PRIME = 59;
            int result = 1;
            final Object $replacements = this.getReplacements();
            result = result * PRIME + ($replacements == null ? 43 : $replacements.hashCode());
            final Object $liveNodes = this.getLiveNodes();
            result = result * PRIME + ($liveNodes == null ? 43 : $liveNodes.hashCode());
            final long $lastActive = this.getLastActive();
            result = result * PRIME + (int) ($lastActive >>> 32 ^ $lastActive);
            return result;
        }

        public String toString() {
            return "RoutingTable.RoutingTableBucket(replacements=" + this.getReplacements() + ", liveNodes=" + this.getLiveNodes() + ", lastActive=" + this.getLastActive() + ")";
        }
    }

    @SerializedName("Buckets")
    private ArrayList<RoutingTableBucket> buckets = new ArrayList<>();

    /** Contact checks (IP filter, bans, LAN, subnet limits); not saved. */
    private transient KadGuard guard = null;

    public void setGuard(final KadGuard guard) { this.guard = guard; }

    /** eMule's subnet limits: 10 per /24 in the table, 2 per /24 in a bucket (LAN addresses exempt). */
    private boolean subnetAllowed(final RoutingTableBucket bucket, int ip) {
        if (KadGuard.isLan(ip)) return true;
        int net = KadGuard.subnet(ip);
        int inBucket = 0;
        for (NodeEntry n : bucket.getLiveNodes()) if (KadGuard.subnet(n.getEndpoint().getIP()) == net) inBucket++;
        for (NodeEntry n : bucket.getReplacements()) if (KadGuard.subnet(n.getEndpoint().getIP()) == net) inBucket++;
        if (inBucket >= (guard != null ? guard.getMaxPerSubnetBucket() : KadGuard.MAX_PER_SUBNET_BUCKET)) return false;
        int total = 0;
        for (Integer other : ips) if (KadGuard.subnet(other) == net && ++total >= KadGuard.MAX_PER_SUBNET) return false;
        return true;
    }

    @SerializedName("SelfKadId")
    private KadId self;

    // the last time need_bootstrap() returned true
    @SerializedName("LastBootstrap")
    private long lastBootstrap = 0;

    // the last time the routing table was refreshed.
    // this is used to stagger buckets needing refresh
    // to be at least 45 seconds apart.
    @SerializedName("LastRefresh")
    private long lastRefresh = 0;

    // the last time we refreshed our own bucket
    // refreshed every 15 minutes
    @SerializedName("LastSelRefresh")
    private long lastSelfRefresh = 0;

    // this is a set of all the endpoints that have
    // been identified as router nodes. They will
    // be used in searches, but they will never
    // be added to the routing table.
    @SerializedName("RouterNodes")
    Set<Endpoint> routerNodes = new HashSet<>();

    // these are all the IPs that are in the routing
    // table. It's used to only allow a single entry
    // per IP in the whole table. Currently only for
    // IPv4
    @SerializedName("IPs")
    Set<Integer> ips = new HashSet<>();

    @SerializedName("BucketSize")
    private int bucketSize;


    public RoutingTable(final KadId id, int bucketSize) {
        this.self = id;
        this.bucketSize = bucketSize;
    }

    public Pair<Integer, Integer> getSize() {
        int nodes = 0;
        int replacements = 0;
        for (final RoutingTableBucket node: buckets) {
            nodes += node.getLiveNodes().size();
            replacements += node.getReplacements().size();
        }

        return Pair.make(nodes, replacements);
    }

    /** Nodes in the whole network, estimated from how full the zone closest to us is. */
    public long numGlobalNodes() {
        if (buckets.isEmpty()) return 1;
        final RoutingTableBucket closest = buckets.get(buckets.size() - 1);
        return Math.max(1, closest.getLiveNodes().size()) * (1L << Math.min(closest.getLevel(), 40));
    }

    public void touchBucket(final KadId target) {
        buckets.get(findBucket(target)).setLastActive(Time.currentTime());
    }

    /**
     * The zone of [id]. Zones are kept from the farthest to the closest to us, and always cover the
     * whole space without overlap.
     */
    public int findBucket(final KadId id) {
        if (buckets.isEmpty()) buckets.add(new RoutingTableBucket());
        final KadId distance = KadId.distance(self, id);
        for (int i = 0; i < buckets.size(); ++i) {
            final RoutingTableBucket b = buckets.get(i);
            if (topBits(distance, b.level) == b.zone) return i;
        }
        throw new IllegalStateException("no zone for " + id);
    }

    /** The first [bits] bits of [distance]; Long.MAX_VALUE when they do not fit (never a zone's number). */
    static long topBits(final KadId distance, int bits) {
        long v = 0;
        for (int i = 0; i < bits; ++i) {
            if (v >= 1L << 61) return Long.MAX_VALUE;
            v = (v << 1) | ((distance.at(i / 8) >> (7 - i % 8)) & 1);
        }
        return v;
    }

    /** ED-84, eMule's CRoutingZone::CanSplit: every zone down to level 4, then the five closest to us at each level. */
    private boolean canSplit(final RoutingTableBucket b) {
        return b.level < KadId.TOTAL_BITS - 1 && (b.level < FULL_LEVELS || b.zone < CLOSE_ZONES);
    }

    /** Cuts a full zone in two: the half away from us takes its place, the half closer to us follows it. */
    private void split(int index) {
        final RoutingTableBucket old = buckets.get(index);
        final RoutingTableBucket far = new RoutingTableBucket(old.level + 1, old.zone * 2 + 1);
        final RoutingTableBucket near = new RoutingTableBucket(old.level + 1, old.zone * 2);
        far.setLastActive(old.getLastActive());
        near.setLastActive(old.getLastActive());
        for (final NodeEntry e : old.getLiveNodes()) half(e, far, near).getLiveNodes().add(e);
        for (final NodeEntry e : old.getReplacements()) {
            final RoutingTableBucket b = half(e, far, near);
            // a zone that is no longer full takes its reserve in
            if (b.getLiveNodes().size() < bucketSize) b.getLiveNodes().add(e); else b.getReplacements().add(e);
        }
        buckets.set(index, far);
        buckets.add(index + 1, near);
    }

    private RoutingTableBucket half(final NodeEntry e, final RoutingTableBucket far, final RoutingTableBucket near) {
        return topBits(KadId.distance(self, e.getId()), far.level) == far.zone ? far : near;
    }

    /** A random ID in the zone [b]. */
    KadId randomIn(final RoutingTableBucket b) {
        final KadId d = new KadId(KadId.random(false));
        for (int i = 0; i < b.level; ++i) {
            final int mask = 0x80 >> (i % 8);
            final int shift = b.level - 1 - i;
            final boolean one = shift < 63 && ((b.zone >> shift) & 1) != 0;
            d.set(i / 8, (byte) (one ? d.at(i / 8) | mask : d.at(i / 8) & ~mask));
        }
        return KadId.distance(self, d);
    }

    KadId needRefresh() {
        long now = Time.currentTime();

        // refresh our own bucket once every 15 minutes
        if (now - lastSelfRefresh > Time.minutes(15)) {
            lastSelfRefresh = now;
            log.debug("[table] need_refresh [ bucket: self target: {}]", self);
            return self;
        }

        // ED-87, eMule's CRoutingZone timers: a zone never explored first (the closest to us before the
        // others), 10 s after the last lookup; then each zone an hour after it was last looked up.
        final long idle = now - lastRefresh;
        if (idle < EXPLORE_GAP) return null;
        RoutingTableBucket due = null;
        for (int i = buckets.size() - 1; i >= 0 && due == null; --i) {
            if (!buckets.get(i).explored && !buckets.get(i).getLiveNodes().isEmpty()) due = buckets.get(i);
        }
        if (due == null && idle >= REFRESH_GAP) {
            for (final RoutingTableBucket b : buckets) {
                // a zone half empty is looked up again sooner, as before
                final long wait = b.getLiveNodes().size() * 2 < bucketSize ? Time.minutes(15) : Time.hours(1);
                if (now - b.getLastActive() >= wait && (due == null || b.getLastActive() < due.getLastActive())) due = b;
            }
        }
        if (due == null) return null;
        due.explored = true;
        due.setLastActive(now);
        lastRefresh = now;
        final KadId target = randomIn(due);
        log.debug("[table] need_refresh [ level: {} zone: {} target: {} ]", due.level, due.zone, target);
        return target;
    }

    /**
     * ED-88: the live contacts to greet now, at most [count], never two times within [CHECK_AGAIN]:
     * first those that never answered us, then the ones silent for the longest, [CHECK_AFTER] at least.
     */
    List<NodeEntry> toCheck(int count) {
        final long now = Time.currentTime();
        final List<NodeEntry> due = new ArrayList<>();
        for (final RoutingTableBucket b : buckets) {
            for (final NodeEntry e : b.getLiveNodes()) {
                if (e.getLastAsked() != 0 && now - e.getLastAsked() < CHECK_AGAIN) continue;
                if (!e.isConfirmed() || now - e.getLastSeen() >= CHECK_AFTER) due.add(e);
            }
        }
        Collections.sort(due, Comparator.comparing(NodeEntry::isPinged).thenComparing(NodeEntry::getLastSeen));
        final List<NodeEntry> out = new ArrayList<>(due.subList(0, Math.min(count, due.size())));
        for (final NodeEntry e : out) e.setLastAsked(now);
        return out;
    }

    Pair<NodeEntry, RoutingTableBucket> findNode(final Endpoint ep) {
        for (RoutingTableBucket bucket: buckets) {
            for (NodeEntry n: bucket.getReplacements()) {
                if (!n.getEndpoint().equals(ep)) continue;
                return Pair.make(n, bucket);
            }

            for (NodeEntry n: bucket.getLiveNodes()) {
                if (!n.getEndpoint().equals(ep)) continue;
                return Pair.make(n, bucket);
            }
        }

        return null;
    }

    private Pair<NodeEntry, RoutingTableBucket> findIp(int ip) {
        for (final RoutingTableBucket b : buckets) {
            for (final NodeEntry n : b.getLiveNodes()) if (n.getEndpoint().getIP() == ip) return Pair.make(n, b);
            for (final NodeEntry n : b.getReplacements()) if (n.getEndpoint().getIP() == ip) return Pair.make(n, b);
        }
        return null;
    }

    private static class FindByKadId implements Checker<NodeEntry> {
        private final KadId target;

        public FindByKadId(final KadId id) {
            assert id != null;
            target = id;
        }

        @Override
        public boolean check(NodeEntry nodeEntry) {
            return target.equals(nodeEntry.getId());
        }
    }

    public boolean addNode(final NodeEntry e) {
        log.trace("[table] call add node {}", e.getId());
        if (routerNodes.contains(e.getEndpoint())) return false;

        boolean ret = needBootstrap();

        // don't add ourself
        if (e.getId().equals(self)) return ret;

        if (guard != null && !guard.acceptContact(e.getEndpoint())) return ret;

        // do we already have this IP in the table?
        if (ips.contains(e.getEndpoint().getIP())) {
            // this exact IP already exists in the table. It might be the case
            // that the node changed IP. If pinged is true, and the port also
            // matches then we assume it's in fact the same node, and just update
            // the routing table
            // pinged means that we have sent a message to the IP, port and received
            // a response with a correct transaction ID, i.e. it is verified to not
            // be the result of a poisoned routing table

            Pair<NodeEntry, RoutingTableBucket> existing = findNode(e.getEndpoint());
            if (existing == null) {
                // another port of an address we hold: one contact per address, as eMule (the home
                // network aside); the newcomer takes the place only when it answered and the old one no longer does
                if (!KadGuard.isLan(e.getEndpoint().getIP())) {
                    final Pair<NodeEntry, RoutingTableBucket> old = findIp(e.getEndpoint().getIP());
                    if (old != null) {
                        if (!e.isPinged() || old.left.isConfirmed()) return ret;
                        old.right.removeEntry(old.left);
                        ips.remove(old.left.getEndpoint().getIP());
                    }
                }
            }
            else if (!e.isPinged()) {
                // hearing of it again from another node proves nothing (ED-88)
                return ret;
            }
            else if (existing != null && existing.left.getId().equals(e.getId())) {
                // if the node ID is the same, just update the failcount
                // and be done with it
                log.debug("[table] node {} the same, just update it", e);
                existing.left.answered(e);
                // it waited in the reserve of a full zone that may split now that it is proven (ED-84)
                if (canSplit(existing.right) && existing.right.getReplacements().remove(existing.left)) {
                    ips.remove(existing.left.getEndpoint().getIP()); // counted again by insert
                    return insert(existing.left, ret);
                }
                return ret;
            }
            else if (existing != null) {
                assert !existing.left.getId().equals(e.getId());
                log.debug("[table] node {} exists but getHash is not match, remove it", e);
                // this is the same IP and port, but with
                // a new node ID. remove the old entry and
                // replace it with this new ID
                existing.right.removeEntry(existing.left);
                ips.remove(existing.left.getEndpoint().getIP());
            }
        }

        return insert(e, ret);
    }

    /** Puts [e], whose IP is not in the table, in its zone. */
    private boolean insert(final NodeEntry e, final boolean ret) {
        final int bucketIndex = findBucket(e.getId());
        final RoutingTableBucket bucket = buckets.get(bucketIndex);

        int j = Utils.indexOf(bucket.getLiveNodes(), new FindByKadId(e.getId()));

        if (j != -1) {
            // a new IP address just claimed this node-ID
            // ignore it
            NodeEntry n = bucket.getLiveNodes().get(j);
            if (!n.getEndpoint().equals(e.getEndpoint())) return ret;

            // we already have the node in our bucket
            // just move it to the back since it was
            // the last node we had any contact with
            // in this bucket
            assert n.getId().equals(e.getId()) && n.getEndpoint().equals(e.getEndpoint());
            if (e.isPinged()) n.answered(e);
            log.debug("[table] updating node: {}", n);
            return ret;
        }

        if (Utils.indexOf(bucket.getReplacements(), new FindByKadId(e.getId())) != -1) return ret;

        if (guard != null && !subnetAllowed(bucket, e.getEndpoint().getIP())) {
            log.debug("[table] ignoring node (too many in its /24): {}", e);
            return ret;
        }

        // if the node was not present in our list
        // we will only insert it if there is room
        // for it, or if some of our nodes have gone
        // offline
        if (bucket.getLiveNodes().size() < bucketSize) {
            bucket.getLiveNodes().add(e);
            ips.add(e.getEndpoint().getIP());
            log.debug("[table] insert node {} directly to live nodes", e);
            return ret;
        }

        // if there is no room, we look for nodes that are not 'pinged',
        // i.e. we haven't confirmed that they respond to messages.
        // Then we look for nodes marked as stale
        // in the k-bucket. If we find one, we can replace it.

        // can we split the bucket?
        boolean canSplit = false;

        if (e.isPinged() && e.failCount() == 0) {
            // only nodes that are pinged and haven't failed can split the bucket
            canSplit = canSplit(bucket);
            log.trace("[table] can split {} bucket index {} buckets size {}", canSplit?"true":"false", bucketIndex, buckets.size());

            // if the node we're trying to insert is considered pinged,
            // we may replace other nodes that aren't pinged
            j = Utils.indexOf(bucket.getLiveNodes(), new Checker<NodeEntry>() {
                @Override
                public boolean check(NodeEntry nodeEntry) {
                    return !nodeEntry.isPinged();
                }
            });

            if (j != -1 && !bucket.getLiveNodes().get(j).isPinged()) {
                // j points to a node that has not been pinged.
                // Replace it with this new one
                NodeEntry n = bucket.getLiveNodes().get(j);
                log.debug("[table] replacing unpinged node {} with {}", n, e);
                ips.remove(n.getEndpoint().getIP());
                bucket.getLiveNodes().remove(j);
                bucket.getLiveNodes().add(e);
                ips.add(e.getEndpoint().getIP());
                return ret;
            }

            // A node is considered stale if it has failed at least one
            // time. Here we choose the node that has failed most times.
            // If we don't find one, place this node in the replacement-
            // cache and replace any nodes that will fail in the future
            // with nodes from that cache.
            NodeEntry staleNode = Collections.max(bucket.getLiveNodes(), new Comparator<NodeEntry>() {
                @Override
                public int compare(NodeEntry o1, NodeEntry o2) {
                    if (o1.failCount() < o2.failCount()) return -1;
                    if (o1.failCount() > o2.failCount()) return 1;
                    return 0;
                }
            });

            if (staleNode != null && staleNode.failCount() > 0) {
                // i points to a node that has been marked
                // as stale. Replace it with this new one
                log.debug("[table] replacing stale node {} with {}", staleNode, e);
                ips.remove(staleNode.getEndpoint().getIP());
                bucket.getLiveNodes().remove(staleNode);
                bucket.getLiveNodes().add(e);
                ips.add(e.getEndpoint().getIP());
                return ret;
            }
        }

        // if we can't split, try to insert into the replacement bucket

        if (!canSplit) {
            log.debug("can't split");
            // if we don't have any identified stale nodes in
            // the bucket, and the bucket is full, we have to
            // cache this node and wait until some node fails
            // and then replace it.
            j = Utils.indexOf(bucket.getReplacements(), new FindByKadId(e.getId()));

            // if the node is already in the replacement bucket
            // just return.
            if (j != -1) {
                // if the IP address matches, it's the same node
                // make sure it's marked as pinged
                log.debug("[table] node {} already in replacement bucket", e);
                if (bucket.getReplacements().get(j).getEndpoint().equals(e.getEndpoint())) bucket.getReplacements().get(j).setPinged();
                return ret;
            }

            if (bucket.getReplacements().size() >= bucketSize) {
                // if the replacement bucket is full, remove the oldest entry
                // but prefer nodes that haven't been pinged, since they are
                // less reliable than this one, that has been pinged
                j = Utils.indexOf(bucket.getReplacements(), new Checker<NodeEntry>() {
                    @Override
                    public boolean check(NodeEntry nodeEntry) {
                        return !nodeEntry.isPinged();
                    }});

                if (j == -1) j = 0;

                ips.remove(bucket.getReplacements().get(j).getEndpoint().getIP());
                bucket.getReplacements().remove(j);
                log.debug("[table] replacement bucket is full, remove item {}", j);
            }

            bucket.getReplacements().add(e);
            ips.add(e.getEndpoint().getIP());
            log.debug("[table] inserting node in replacement cache: {}", e);
            return ret;
        }

        log.debug("[table] can split = true");
        log.debug("[table] bucket before split {}", bucket);
        split(bucketIndex);
        // its half may be full too: split again, down to where it has room or may split no more
        return insert(e, ret);
    }

    public void nodeFailed(final KadId id, final Endpoint ep) {
        // if messages to ourself fails, ignore it
        if (id.equals(self)) return;

        RoutingTableBucket bucket = buckets.get(findBucket(id));

        assert bucket != null;
        int j = Utils.indexOf(bucket.getLiveNodes(), new FindByKadId(id));

        if (j == -1) {
            log.debug("[table] node {}/{} not found in live nodes", id, ep);
            return;
        }

        // if the endpoint doesn't match, it's a different node
        // claiming the same ID. The node we have in our routing
        // table is not necessarily stale
        NodeEntry failedNode = bucket.getLiveNodes().get(j);
        if (!failedNode.getEndpoint().equals(ep)) {
            log.debug("[table] node in bucket {} have not equal endpoint to target {}", failedNode, ep);
            return;
        }

        // only a proven contact takes its place at the first silence (a lost packet is not a dead node)
        j = Utils.indexOf(bucket.getReplacements(), new Checker<NodeEntry>() {
            @Override
            public boolean check(NodeEntry nodeEntry) {
                return nodeEntry.isPinged();
            }
        });

        if (j == -1) {
            failedNode.timedOut();
            log.debug("[table] NODE FAILED {} uptime {}"
                    , failedNode
                    , Time.currentTime() - failedNode.getFirstSeen());

            // if this node has failed too many times, or if this node
            // has never responded at all, remove it
            if (failedNode.failCount() >= MAX_FAIL_COUNT || !failedNode.isPinged()) {
                ips.remove(failedNode.getEndpoint().getIP());
                bucket.getLiveNodes().remove(failedNode);
                if (!bucket.getReplacements().isEmpty()) bucket.getLiveNodes().add(bucket.getReplacements().remove(0));
            }

            return;
        }

        ips.remove(failedNode.getEndpoint().getIP());
        bucket.getLiveNodes().remove(failedNode);
        bucket.getLiveNodes().add(bucket.getReplacements().get(j));
        bucket.getReplacements().remove(j);
    }

    boolean needBootstrap() {
        if (Time.currentTime() - lastBootstrap < Time.seconds(30)) return false;

        for (RoutingTableBucket bucket: buckets) {
            for (final NodeEntry node: bucket.getLiveNodes()) {
                if (node.isConfirmed()) return false;
            }
        }

        lastBootstrap = Time.currentTime();
        return true;
    }

    void forEach(final NodeEntryFun func) {
        assert func != null;
        for(RoutingTableBucket bucket: buckets) {
            for(final NodeEntry live: bucket.getLiveNodes()) {
                func.fun(live);
            }

            for(final NodeEntry repl: bucket.getReplacements()) {
                func.fun(repl);
            }
        }
    }

    void addRouterNode(final Endpoint ep) {
        routerNodes.add(ep);
    }

    public Set<Endpoint> getRouterNodes() {
        return routerNodes;
    }

    // was spoofed or not (i.e. pinged == false)
    /** ED-86: with the TCP port and version the answer gave (0 when unknown). */
    public void heardAbout(final KadId id, final Endpoint ep, int portTcp, byte version) {
        addNode(new NodeEntry(id, ep, false, portTcp, version));
    }

    // this function is called every time the node sees
    // a sign of a node being alive. This node will either
    // be inserted in the k-buckets or be moved to the top
    // of its bucket.
    // the return value indicates if the table needs a refresh.
    // if true, the node should refresh the table (i.e. do a find_node
    // on its own id)
    /** A contact of this IP (Endpoint order) is in the table. */
    public boolean hasIp(int ip) {
        return ips.contains(ip);
    }

    public boolean nodeSeen(final KadId id, final Endpoint ep, int tcpPort, byte version) {
        return addNode(new NodeEntry(id, ep, true, tcpPort, version));
    }

    /**
     * ED-85: the [count] live contacts (0: a zone's worth) closest to [target] in the whole table,
     * the closest first (eMule's CRoutingZone::GetClosestTo).
     */
    public List<NodeEntry> findNode(final KadId target, boolean includeFailed, int count) {
        final List<NodeEntry> all = new ArrayList<>();
        for (final RoutingTableBucket b : buckets) {
            for (final NodeEntry e : b.getLiveNodes()) if (includeFailed || e.isConfirmed()) all.add(e);
        }
        Collections.sort(all, (a, b) -> KadId.compareRef(a.getId(), b.getId(), target));
        return new ArrayList<>(all.subList(0, Math.min(count == 0 ? bucketSize : count, all.size())));
    }

    public List<NodeEntry> forEach(final Filter<NodeEntry> liveFilter, final Filter<NodeEntry> replacementFilter) {
        List<NodeEntry> res = new ArrayList<>();
        for(final RoutingTableBucket b: buckets) {
            if (liveFilter != null) {
                for (final NodeEntry e: b.getLiveNodes()) {
                    if (liveFilter.allow(e)) res.add(e);
                }
            }

            if (replacementFilter != null) {
                for(final NodeEntry e: b.getReplacements()) {
                    if (replacementFilter.allow(e)) res.add(e);
                }
            }
        }

        return res;
    }

    public int getBucketsCount() {
        return buckets.size();
    }

    public RoutingTableBucket getBucket(int index) {
        assert index >= 0;
        assert index < buckets.size();
        return buckets.get(index);
    }

    public KadId getSelf() {
        return self;
    }

    public int getBucketSize() {
        return bucketSize;
    }
}

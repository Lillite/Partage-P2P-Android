package org.dkf.jed2k.kad;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import org.dkf.jed2k.Pair;
import org.dkf.jed2k.Time;
import org.dkf.jed2k.Utils;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.traversal.algorithm.*;
import org.dkf.jed2k.kad.traversal.observer.NullObserver;
import org.dkf.jed2k.kad.traversal.observer.Observer;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.Unsigned;
import org.dkf.jed2k.protocol.kad.*;
import org.dkf.jed2k.protocol.tag.Tag;
import org.dkf.jed2k.util.EndpointSerializer;
import org.dkf.jed2k.util.HashSerializer;
import org.dkf.jed2k.util.KadIdSerializer;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.*;

/**
 * Created by inkpot on 22.11.2016.
 */
public class NodeImpl implements ReqDispatcher {

    private final static int SEARCH_BRANCHING = 5;
    private final static int BUCKET_SIZE = 10;
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(NodeImpl.class);
    private final RpcManager rpc;
    /** Our requests to each node within eMule's per-IP limits (PacketTracking.cpp). */
    private final KadRequestPace pace = new KadRequestPace();
    private DhtTracker tracker = null;
    private RoutingTable table = null;
    private Set<Traversal> runningRequests = new HashSet<>();
    /**
     * #235: searches waiting for their target. Kad answers (KADEMLIA2_RES, KADEMLIA2_SEARCH_RES,
     * KADEMLIA2_PUBLISH_RES) carry no transaction id, only the target: two searches of one target
     * (a file's notes and its sources) at the same node would take each other's answers. Like
     * eMule (CSearchManager::AlreadySearchingFor), one search per target at a time; the next one
     * waits instead of being refused, and starts once the target is free (see tick()).
     */
    private final Map<KadId, Deque<Traversal>> waitingForTarget = new HashMap<>();
    private final KadId self;
    private int port;
    /** Our eD2k TCP port (Kad advertises it in hellos and firewall checks); the Kad UDP port until set. */
    private volatile int tcpPort;
    private IndexedImpl index = new IndexedImpl();
    private final KadGuard guard = new KadGuard();
    private int localAddress = 0;
    private boolean firewalled = true;
    private long lastFirewalledCheck = 0;
    private InetSocketAddress storagePoint;
    private Set<Endpoint> routerNodes = new TreeSet<>();
    boolean initialBootstrapRequired = true;
    private final FirewallCheck firewall = new FirewallCheck();

    /**
     * eMule and eMuleAI refuse a serving buddy whose IP they asked for a Kad firewall check
     * less than 180 s ago (CClientList::IsKadFirewallCheckIP), but they still accept an answer
     * to their KADEMLIA_FINDBUDDY_REQ for 180 s. So an answer that would fall in that window
     * waits until it ends, when the request is still tracked on their side.
     */
    public static final long FIREWALL_COLLISION_MS = 182_000;
    /**
     * Longest wait after their request. They track it for 180 s, but a firewalled requester sits
     * behind a NAT or firewall whose UDP mapping toward us may not outlive 2 minutes of silence
     * (Linux conntrack: 120 s), so a later answer would most likely be dropped on the way.
     */
    public static final long ANSWER_DEADLINE_MS = 100_000;
    /** Requests remembered at most: forged senders must not fill the memory. */
    static final int MAX_FIREWALL_REQUESTS = 4096;
    private final Map<Integer, Long> firewallRequestAt = new LinkedHashMap<Integer, Long>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Long> eldest) {
            return size() > MAX_FIREWALL_REQUESTS;
        }
    };
    private final List<DelayedAnswer> delayedAnswers = new LinkedList<>();

    private static final class DelayedAnswer {
        final long due;
        final Serializable packet;
        final InetSocketAddress to;
        DelayedAnswer(long due, Serializable packet, InetSocketAddress to) {
            this.due = due; this.packet = packet; this.to = to;
        }
    }

    /** a firewall check request from this IP: remembered so a buddy answer can avoid the collision */
    void firewallRequestFrom(int ip, long now) {
        firewallRequestAt.put(ip, now);
    }

    /**
     * When to send a buddy answer to a request received now from this IP: now, or the end of
     * the collision window; -1 when that would be too late for them to accept it.
     */
    long buddyAnswerTime(int ip, long now) {
        return buddyAnswerTime(firewallRequestAt.get(ip), now);
    }

    public static long buddyAnswerTime(Long at, long now) {
        if (at == null || now - at >= FIREWALL_COLLISION_MS) return now;
        long due = at + FIREWALL_COLLISION_MS;
        return due - now <= ANSWER_DEADLINE_MS ? due : -1;
    }

    private void sendDelayedAnswers(long now) {
        for (Iterator<DelayedAnswer> it = delayedAnswers.iterator(); it.hasNext(); ) {
            DelayedAnswer d = it.next();
            if (d.due > now) continue;
            it.remove();
            log.debug("[node] delayed buddy answer to {}", d.to);
            tracker.write(d.packet, d.to);
        }
    }
    /** Our eD2k user hash and connect options, sent in firewall checks; null disables them. */
    private volatile Hash clientHash = null;
    private volatile byte connectOptions = 0;

    public NodeImpl(final DhtTracker tracker
            , final KadId id
            , int port
            , final InetSocketAddress storagePoint) {
        assert tracker != null;
        assert id != null;
        this.tracker = tracker;
        this.rpc = new RpcManager();
        this.self = id;
        this.table = new RoutingTable(id, BUCKET_SIZE);
        this.table.setGuard(guard);
        this.port = port;
        this.tcpPort = port;
        this.storagePoint = storagePoint;
    }

    public void addRouterNode(final Endpoint ep) {
        routerNodes.add(ep);
    }

    public void addNode(final Endpoint ep, final KadId id) throws JED2KException {
        // its version is unknown: eMule then writes its hello for a node of its own version
        Kad2HelloReq hello = myDetails(new Kad2HelloReq(), kadVersion() & 0xFF, false);
        invoke(hello, ep, new NullObserver(new Single(this, id), ep, id, 0, (byte)0));
    }

    // ---- ED-88, ED-89: greetings, spread out ----

    /** Hellos sent at most each second: a big table is not greeted in one burst (ED-89). */
    public static final int GREET_PER_TICK = 50;
    /** Contacts waiting at most: a nodes.dat of thousands is enough many times over. */
    static final int MAX_GREETINGS = 5_000;
    /** ED-88: every minute, at most this many contacts are checked, together (one radio wake-up). */
    static final int CHECKS_PER_ROUND = 10;
    static final long CHECK_ROUND_MS = Time.minutes(1);
    /** By IP: the same contact is not greeted twice for two lists that both hold it. */
    private final LinkedHashMap<Integer, NodeEntry> greetings = new LinkedHashMap<>();
    private long lastCheckRound = 0;

    /** Says hello to [e] in its turn. */
    public void greet(final NodeEntry e) {
        if (greetings.size() < MAX_GREETINGS && guard.acceptContact(e.getEndpoint())) greetings.putIfAbsent(e.getEndpoint().getIP(), e);
    }

    /** Adds to [all] the contacts still to greet. */
    void addWaiting(final java.util.Collection<NodeEntry> all) {
        final java.util.Set<Integer> known = new java.util.HashSet<>();
        for (final NodeEntry e : all) known.add(e.getEndpoint().getIP());
        for (final NodeEntry e : greetings.values()) if (known.add(e.getEndpoint().getIP())) all.add(e);
    }

    /** Contacts still to greet. */
    public int greetingsCount() { return greetings.size(); }

    private void sendGreetings(long now) {
        if (now - lastCheckRound >= CHECK_ROUND_MS) {
            lastCheckRound = now;
            for (final NodeEntry e : table.toCheck(CHECKS_PER_ROUND)) greet(e);
        }
        final Iterator<NodeEntry> it = greetings.values().iterator();
        for (int i = 0; i < GREET_PER_TICK && it.hasNext(); ++i) {
            final NodeEntry e = it.next();
            it.remove();
            try {
                final Kad2HelloReq hello = myDetails(new Kad2HelloReq(), e.getVersion() == 0 ? kadVersion() & 0xFF : e.getVersion() & 0xFF, false);
                invoke(hello, e.getEndpoint(), new NullObserver(new Single(this, e.getId()), e.getEndpoint(), e.getId(), e.getPortTcp(), e.getVersion()));
            } catch (RuntimeException ex) {
                log.debug("[node] hello to {} failed {}", e.getEndpoint(), ex.getMessage());
            }
        }
    }

    // ---- RS-44: Kad version 0x0a duties (eMule 0.72a) ----

    /** The Kad version we announce (0x0a, or 0x05 in the fallback). */
    public byte kadVersion() {
        final DhtTracker t = tracker;
        return t != null ? t.getKadVersion() : PacketCombiner.KADEMLIA_VERSION;
    }

    /** The 0x05 fallback (KadConfig.legacyKad05): the old packets only. */
    public boolean legacyKad() {
        return (kadVersion() & 0xFF) < PacketCombiner.KADEMLIA_VERSION6_49aBETA;
    }

    /**
     * Our hello (eMule's SendMyDetails) for a node of [targetVersion] (0: unknown): Kad ID, TCP
     * port, version, and for nodes of Kad 8 or more TAG_KADMISCOPTIONS when we are firewalled or
     * ask for a KADEMLIA2_HELLO_RES_ACK: bit 0 UDP firewalled, bit 1 TCP firewalled, bit 2 ACK wanted.
     * Bit 0 stays clear: eMule sets it only from a conclusive UDP firewall test (CUDPFirewallTester,
     * KADEMLIA2_FIREWALLUDP answers to its OP_FWCHECKUDPREQ, or its 6-minute timeout), and we run
     * none; what we know of UDP ({@link FirewallCheck#isUdpOpen}: requests from nodes we never wrote
     * to) can only prove the port open, never closed. Claiming it would also make eMule drop us
     * from its table (AddContact_KADEMLIA2).
     */
    <T extends Kad2Hello> T myDetails(final T h, int targetVersion, boolean requestAck) {
        h.setKid(getSelf());
        h.getPortTcp().assign(tcpPort);
        h.getVersion().assign(kadVersion());
        if (!legacyKad() && targetVersion >= PacketCombiner.KADEMLIA_VERSION_049) {
            final boolean tcpFirewalled = isFirewalled();
            final boolean udpFirewalled = false; // no conclusive UDP test of ours: see above
            if (requestAck || tcpFirewalled || udpFirewalled) {
                int misc = (requestAck ? 0x04 : 0) | (tcpFirewalled ? 0x02 : 0) | (udpFirewalled ? 0x01 : 0);
                h.getInfo().add(Tag.tag(Tag.TAG_KADMISCOPTIONS, null, (byte) misc).kadForm());
            }
        }
        return h;
    }

    /** What a hello says beyond the ID (eMule's AddContact_KADEMLIA2). */
    static final class HelloOptions {
        boolean udpFirewalled;
        boolean tcpFirewalled;
        /** Only from a node of Kad 8 or more. */
        boolean requestsAck;
    }

    static HelloOptions helloOptions(final Kad2Hello h) {
        HelloOptions o = new HelloOptions();
        final int version = h.getVersion().intValue() & 0xFF;
        for (final Tag t : h.getInfo()) {
            if (t.getId() != Tag.TAG_KADMISCOPTIONS || t.isRawValue()) continue;
            int v;
            try {
                v = t.intValue();
            } catch (JED2KException | RuntimeException e) {
                continue;
            }
            o.udpFirewalled = (v & 0x01) != 0;
            o.tcpFirewalled = (v & 0x02) != 0;
            o.requestsAck = (v & 0x04) != 0 && version >= (PacketCombiner.KADEMLIA_VERSION_049 & 0xFF);
        }
        return o;
    }

    /** The Kad ID our request to [o]'s node is keyed with: only for nodes of Kad 6+ whose ID we really know. */
    static KadId cryptTarget(final Observer o) {
        if (o == null || (o.getVersion() & 0xFF) < PacketCombiner.KADEMLIA_VERSION6_49aBETA) return null;
        final KadId id = o.getId();
        return id == null || id.isAllZeros() ? null : id;
    }

    /** A HELLO_RES of ours that asked for a KADEMLIA2_HELLO_RES_ACK: the contact it would add. */
    private static final class AckWanted {
        final KadId id;
        final Endpoint ep;
        final int tcpPort;
        final byte version;
        final long at;
        AckWanted(KadId id, Endpoint ep, int tcpPort, byte version, long at) {
            this.id = id; this.ep = ep; this.tcpPort = tcpPort; this.version = version; this.at = at;
        }
    }

    /** How long a HELLO_RES waits for its ACK (eMule tracks sent packets about as long). */
    public static final long ACK_WAIT_MS = 180_000;
    private final LinkedHashMap<Integer, AckWanted> acksWanted = new LinkedHashMap<Integer, AckWanted>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, AckWanted> e) { return size() > 1024; }
    };

    /** Contacts that HELLO_RES_ACK proved and that are in our table now (tests, Kad screen). */
    private int verifiedByAck = 0;

    public int getVerifiedByAck() { return verifiedByAck; }

    /** KADEMLIA2_HELLO_RES_ACK we sent (nodes of Kad 8+ that asked to verify us). */
    private int helloAcksSent = 0;

    public int getHelloAcksSent() { return helloAcksSent; }

    /**
     * KADEMLIA2_HELLO_RES_ACK: the node we asked for it in our HELLO_RES proves its IP (the packet
     * carries the verify key we gave it), and goes into our table, as eMule's VerifyContact.
     */
    void processHelloResAck(final Kad2HelloResAck ack, final Endpoint ep) {
        final AckWanted w = acksWanted.get(ep.getIP());
        if (w == null || Time.currentTime() - w.at > ACK_WAIT_MS) {
            log.debug("[node] unrequested HELLO_RES_ACK from {}", ep);
            return;
        }
        if (!tracker.currentValidReceiverKey()) {
            log.debug("[node] HELLO_RES_ACK from {} without our verify key, ignored", ep);
            return;
        }
        acksWanted.remove(ep.getIP());
        if (!ack.getKid().equals(w.id)) {
            log.debug("[node] HELLO_RES_ACK from {} for another ID", ep);
            return;
        }
        if (table.nodeSeen(w.id, w.ep, w.tcpPort, w.version) || table.findNode(w.ep) != null) verifiedByAck++;
        log.debug("[node] contact {} verified by HELLO_RES_ACK", ep);
    }

    /**
     * OP_FWCHECKUDPREQ (eMule's CUpDownClient::ProcessFirewallCheckUDPRequest): KADEMLIA2_FIREWALLUDP
     * to the intern port, and to the extern one when it is set and different, keyed with the sender
     * key the request carried; error 1 when the result may be biased (we know that client already).
     */
    void answerUdpFirewallCheck(final java.net.InetAddress ip, int internPort, int externPort, int senderKey, boolean busy) {
        if (legacyKad() || tracker == null || ip == null || internPort <= 0 || internPort > 0xFFFF) return;
        final InetSocketAddress to = new InetSocketAddress(ip, internPort);
        if (!guard.allowRequest(to, KadGuard.Kind.FIREWALL)) {
            log.debug("[node] UDP firewall check of {} over the limit", ip);
            return;
        }
        final boolean known = busy || table.hasIp(Endpoint.fromInet(to).getIP());
        tracker.write(new Kad2FirewalledUdp(known, internPort), to, null, senderKey);
        if (externPort > 0 && externPort <= 0xFFFF && externPort != internPort) {
            tracker.write(new Kad2FirewalledUdp(known, externPort), new InetSocketAddress(ip, externPort), null, senderKey);
        }
        log.debug("[node] answered UDP firewall check of {} ({}/{})", ip, internPort, externPort);
    }

    /** OP_KAD_FWTCPCHECK_ACK over TCP: counted only from a node we asked (eMule's IsKadFirewallCheckIP). */
    void tcpFirewallAck(final java.net.InetAddress ip) {
        if (legacyKad() || ip == null) return;
        if (!firewall.ack(Endpoint.fromInet(new InetSocketAddress(ip, 0)))) log.debug("[node] unrequested TCP firewall ack from {}", ip);
    }

    /**
     * adds new KAD entry to our table with ping(hello request)
     * @param entry - KAD entry item
     * @throws JED2KException
     */
    public void addKadNode(final KadEntry entry) throws JED2KException {
        Kad2HelloReq hello = myDetails(new Kad2HelloReq(), entry.getVersion() & 0xFF, false);
        invoke(hello, entry.getKadEndpoint().getEndpoint()
                , new NullObserver(new Single(this, entry.getKid())
                        , entry.getKadEndpoint().getEndpoint()
                        , entry.getKid()
                        , entry.getKadEndpoint().getPortTcp().intValue()
                        , entry.getVersion()));
    }

    /**
     * Registers a starting search.
     * @return true when it runs now, false when it waits for its target (it is started again later)
     */
    public boolean addTraversalAlgorithm(final Traversal ta) throws JED2KException {
        if (runningRequests.contains(ta)) throw new JED2KException(ErrorCode.DHT_REQUEST_ALREADY_RUNNING);
        if (isAborted()) throw new JED2KException(ErrorCode.DHT_TRACKER_ABORTED);
        assert !runningRequests.contains(ta);
        assert !isAborted();
        if (ta.exclusiveTarget()) {
            final Deque<Traversal> waiting = waitingForTarget.get(ta.getTarget());
            boolean queued = false;
            if (waiting != null) {
                Traversal replaced = null;
                for (final Traversal w : waiting) {
                    if (w == ta) queued = true;
                    // a user's copy of a waiting harvest search takes its place (and its user's turn)
                    else if (w.equals(ta) && w.isBackground() && !ta.isBackground()) replaced = w;
                    // any other second copy of a waiting search is refused like a copy of a running one
                    else if (w.equals(ta)) throw new JED2KException(ErrorCode.DHT_REQUEST_ALREADY_RUNNING);
                }
                if (replaced != null) {
                    log.debug("[node] user's {} of {} replaces the waiting harvest one", ta.getName(), ta.getTarget());
                    final Traversal gone = replaced;
                    waiting.removeIf(w -> w == gone);
                    replaced.dropped();
                }
            }
            // the direct step of a lookup that just ended keeps the lookup's turn (FindData.done())
            final boolean myTurn = ta.isContinuation()
                    || (queued ? waiting.peekFirst() == ta : (waiting == null || waiting.isEmpty()));
            if (targetBusy(ta.getTarget()) || !myTurn) {
                if (!queued) {
                    enqueue(ta);
                    ta.queued();
                }
                log.debug("[node] {} waits: another search of {} is running", ta.getName(), ta.getTarget());
                return false;
            }
            if (queued) {
                waiting.pollFirst();
                if (waiting.isEmpty()) waitingForTarget.remove(ta.getTarget());
            }
        }
        runningRequests.add(ta);
        return true;
    }

    /** A user's search waits ahead of the background ones (the harvest), in arrival order otherwise. */
    private void enqueue(final Traversal ta) {
        final Deque<Traversal> waiting = waitingForTarget.computeIfAbsent(ta.getTarget(), k -> new ArrayDeque<>());
        if (ta.isBackground()) {
            waiting.addLast(ta);
            return;
        }
        final List<Traversal> all = new ArrayList<>(waiting);
        int at = 0;
        while (at < all.size() && !all.get(at).isBackground()) at++;
        all.add(at, ta);
        waiting.clear();
        waiting.addAll(all);
    }

    private boolean targetBusy(final KadId target) {
        for (final Traversal r : runningRequests) {
            if (r.exclusiveTarget() && r.getTarget().equals(target)) return true;
        }
        return false;
    }

    /** Searches waiting for their target (#235), for the Kad screen and the tests. */
    public int waitingSearchesCount() {
        int n = 0;
        for (final Deque<Traversal> d : waitingForTarget.values()) n += d.size();
        return n;
    }

    /**
     * Starts the first waiting search of each free target. Called by tick(), never from
     * removeTraversalAlgorithm(): a lookup that ends hands its target over to its own direct step
     * (FindData.done() removes the lookup, then starts the step), which must not wait.
     */
    private void startWaitingSearches() {
        if (waitingForTarget.isEmpty()) return;
        for (final KadId target : new ArrayList<>(waitingForTarget.keySet())) {
            final Deque<Traversal> waiting = waitingForTarget.get(target);
            if (waiting == null || waiting.isEmpty()) {
                waitingForTarget.remove(target);
                continue;
            }
            if (targetBusy(target)) continue;
            final Traversal next = waiting.peekFirst();
            try {
                log.debug("[node] {} of {} starts after waiting", next.getName(), target);
                next.resumed();
                next.start();
            } catch (JED2KException e) {
                log.error("[node] waiting search of {} could not start: {}", target, e.getMessage());
                waiting.remove(next);
                if (waiting.isEmpty()) waitingForTarget.remove(target);
            }
        }
    }

    public void removeTraversalAlgorithm(final Traversal ta) {
        assert runningRequests.contains(ta);
        runningRequests.remove(ta);
    }

    /** Running searches: class name, target, nodes known, start time (Kad screen). */
    public List<Object[]> runningSearches() {
        List<Object[]> out = new ArrayList<>();
        for (Traversal ta : runningRequests) {
            out.add(new Object[]{ta.getClass().getSimpleName(), ta.getTarget().toString(), ta.getResultsCount(), ta.getStartTime()});
        }
        return out;
    }

    public Hash getClientHash() {
        return clientHash;
    }

    public KadGuard getGuard() {
        return guard;
    }

    public KadRequestPace getPace() {
        return pace;
    }

    public RoutingTable getTable() {
        return table;
    }

    /** eMule purges its Kad index every 30 minutes (CIndexed::Clean). */
    static final long INDEX_CLEAN_MS = Time.minutes(30);
    private long lastIndexClean = Time.currentTime();

    public void tick() {
        assert !isAborted();
        rpc.tick();
        startWaitingSearches();
        sendGreetings(Time.currentTime());
        if (!delayedAnswers.isEmpty()) sendDelayedAnswers(Time.currentTimeHiRes());
        final long now = Time.currentTime();
        if (index != null && now - lastIndexClean >= INDEX_CLEAN_MS) {
            lastIndexClean = now;
            index.clean(now);
        }
        log.trace("[node] routing table size {}", table.getSize());

        if (!runningRequests.isEmpty()) {
            log.trace("[node] running requests {}", runningRequests.size());
        } else {
            if (initialBootstrapRequired) {
                List<Endpoint> endpoints = new LinkedList<>();
                Pair<Integer, Integer> size = table.getSize();
                if ((rpc.getTransactionsCount() == 0) && (size.left > 0) && (size.right < 10)) {
                    table.forEach(e -> {
                        log.info("[table fun] {} {}", e.getId(), e.getEndpoint());
                        endpoints.add(e.getEndpoint());
                    });

                    try {
                        log.info("[node] start initial bootstrapping");
                        bootstrap(endpoints);
                    } catch (JED2KException e) {
                        log.error("[node] initial bootstrap failed {}", e.getMessage());
                    }

                    initialBootstrapRequired = false;
                }
            }
        }

        KadId target = table.needRefresh();
        try {
            if (target != null) refresh(target);
        } catch(JED2KException e) {
            log.error("unable to refresh bucket with target {} due to error {}", target, e);
        }


        firewall.tick();
        if (clientHash != null && firewall.due() && table.getSize().left >= 1) {
            startFirewallCheck();
        }
    }

    public void searchSources(final KadId id, long size, final Listener l) throws JED2KException {
        log.debug("[node] search sources {}", id);
        Traversal ta = new FindSources(this, id, size, l);
        ta.start();
    }

    public void searchKeywords(final KadId id, final Listener l) throws JED2KException {
        searchKeywords(id, null, l);
    }

    public void searchKeywords(final KadId id, final org.dkf.jed2k.protocol.Serializable expression, final Listener l) throws JED2KException {
        searchKeywords(id, expression, 0, l);
    }

    public void searchKeywords(final KadId id, final org.dkf.jed2k.protocol.Serializable expression, final int startPosition, final Listener l) throws JED2KException {
        log.debug("[node] search keywords {} from {}", id, startPosition);
        Traversal ta = new FindKeywords(this, id, expression, startPosition, l);
        ta.start();
    }

    public void searchNotes(final KadId id, long size, final Listener l) throws JED2KException {
        log.debug("[node] search notes {}", id);
        Traversal ta = new FindNotes(this, id, size, l);
        ta.start();
    }

    /**
     * Stores a publish request (keywords, source or notes) on the closest nodes of the target.
     * @param target keyword hash or file hash
     * @param request Kad2PublishKeysReq, Kad2PublishSourcesReq or Kad2PublishNotesReq
     */
    public void publish(final KadId target, final Serializable request, final PublishListener l) throws JED2KException {
        log.debug("[node] publish {} {}", target, request.getClass().getSimpleName());
        Traversal ta = new FindPublish(this, target, request, l);
        ta.start();
    }

    public void refresh(final KadId id) throws JED2KException {
        assert id != null;
        log.debug("[node] refresh on target {}", id);
        Traversal t = new Refresh(this, id);
        t.start();
    }

    public void firewalled() throws JED2KException {
        startFirewallCheck();
    }

    public void setClientInfo(final Hash hash, byte options, int tcpPort) {
        this.clientHash = hash;
        this.connectOptions = options;
        if (tcpPort > 0) this.tcpPort = tcpPort;
    }

    /**
     * Starts eMule's buddy search (we are firewalled) near our inverted Kad ID; [elsewhere]: near a
     * random point (TM-2: the same few nodes were asked each time, busy or closed as before). The
     * request says our inverted ID in both cases, by which the answers are recognised.
     */
    public void findBuddy(boolean elsewhere) throws JED2KException {
        Kad2FindBuddyReq req = buddyRequest();
        if (req != null) new FindBuddy(this, elsewhere ? new KadId(Hash.random(false)) : self.bitsInverse(), req).start();
    }

    /** What we ask of a possible buddy, null before our user hash is known. */
    public Kad2FindBuddyReq buddyRequest() {
        final Hash h = clientHash;
        if (h == null) return null;
        Kad2FindBuddyReq req = new Kad2FindBuddyReq();
        req.setBuddyId(self.bitsInverse());
        req.setUserId(new KadId(h));
        req.setTcpPort(tcpPort);
        req.setOptions(connectOptions & 0xFF);
        return req;
    }

    public FirewallCheck getFirewall() {
        return firewall;
    }

    /** Asks a few random live contacts to connect to our TCP port (KADEMLIA_FIREWALLED2_REQ). */
    void startFirewallCheck() {
        final Hash h = clientHash;
        if (h == null || tracker == null) return;
        List<NodeEntry> nodes = table.forEach(new Filter<NodeEntry>() {
            @Override
            public boolean allow(NodeEntry e) { return true; }
        }, null);
        Collections.shuffle(nodes);
        firewall.begin();
        for (NodeEntry e : nodes) {
            if (firewall.askedCount() >= FirewallCheck.NODES) break;
            Kad2FirewalledReq req = new Kad2FirewalledReq();
            req.getPortTcp().assign(tcpPort);
            req.setId(new KadId(h));
            req.setOptions(connectOptions);
            try {
                if (tracker.write(req, e.getEndpoint().toInetSocketAddress())) firewall.asked(e.getEndpoint());
            } catch (JED2KException ex) {
                log.debug("[node] firewall check request to {} failed {}", e.getEndpoint(), ex);
            }
        }
        log.debug("[node] firewall check asked {} nodes", firewall.askedCount());
    }

    public void abort() {
        tracker = null;
    }

    public boolean isAborted()  {
        return tracker == null;
    }

    public void bootstrap(final List<Endpoint> nodes) throws JED2KException {
        log.debug("[node] bootstrap with {} nodes {} router nodes", nodes.size(), routerNodes.size());
        Traversal t = new Bootstrap(this, self);
        for(Endpoint ep: nodes) {
            t.addEntry(new KadId(), ep, Observer.FLAG_INITIAL, 0, (byte)0);
        }

        for(final Endpoint ep: routerNodes) {
            t.addEntry(new KadId(), ep, Observer.FLAG_INITIAL, 0, (byte)0);
        }

        t.start();
    }

    public int getSearchBranching() {
        return SEARCH_BRANCHING;
    }

    public void response(final Serializable s, final InetSocketAddress address) {
        final Endpoint ep = Endpoint.fromInet(address);
        log.trace("[node] << {}: {}", address, s);

        if (s instanceof Kad2FirewalledRes) {
            // already in Endpoint order (the packet class swaps eMule's host order)
            if (!firewall.response(ep, ((Kad2FirewalledRes) s).getIp())) {
                log.debug("[node] unrequested firewalled response from {}", ep);
            }
            return;
        }

        if (s instanceof Kad2FindBuddyRes || s instanceof Kad2FindBuddyReq || s instanceof KadCallbackReq) {
            KadBuddyListener bl = tracker.buddyListener;
            if (s instanceof Kad2FindBuddyRes) {
                // only answers to our own search: the check is our inverted ID
                if (bl != null && ((Kad2FindBuddyRes) s).getBuddyId().equals(self.bitsInverse())) {
                    bl.onFindBuddyResponse((Kad2FindBuddyRes) s, address);
                }
            } else if (s instanceof Kad2FindBuddyReq) {
                firewall.request(ep.getIP());
                Kad2FindBuddyReq req = (Kad2FindBuddyReq) s;
                long now = Time.currentTimeHiRes();
                long when = buddyAnswerTime(ep.getIP(), now);
                // the listener learns when we answer, so it waits for the connection from then on
                if (bl != null && when >= now && bl.onFindBuddyRequest(req, address, when - now)) {
                    Kad2FindBuddyRes res = new Kad2FindBuddyRes();
                    res.setBuddyId(req.getBuddyId());
                    res.setUserId(new KadId(clientHash));
                    res.setTcpPort(tcpPort);
                    res.setOptions(connectOptions & 0xFF);
                    if (when == now) {
                        tracker.write(res, address);
                    } else {
                        // they asked us for a firewall check moments ago: answering now would be refused
                        log.debug("[node] buddy answer to {} delayed {} ms (firewall check collision)", address, when - now);
                        delayedAnswers.removeIf(d -> d.to.equals(address));
                        delayedAnswers.add(new DelayedAnswer(when, res, address));
                    }
                } else if (when < now) {
                    log.debug("[node] buddy request from {} too close to its firewall check, not answered", address);
                }
            } else if (bl != null) {
                firewall.request(ep.getIP());
                bl.onCallbackRequest((KadCallbackReq) s, address);
            }
            return;
        }

        if (s instanceof KadFirewalledReq) {
            // Kad 1 form (eMule and aMule still send it): same answer as KADEMLIA_FIREWALLED2_REQ
            firewall.request(ep.getIP());
            firewallRequestFrom(ep.getIP(), Time.currentTimeHiRes());
            Kad2FirewalledRes kfr = new Kad2FirewalledRes();
            kfr.setIp(ep.getIP());
            tracker.write(kfr, address);
            tracker.probeTcp(address, ((KadFirewalledReq) s).getPortTcp());
            return;
        }

        if (s instanceof Kad2FirewalledAck) {
            if (!firewall.ack(ep)) log.debug("[node] unrequested firewalled ack from {}", ep);
            return;
        }

        if (s instanceof Kad2HelloResAck) {
            if (!legacyKad()) processHelloResAck((Kad2HelloResAck) s, ep);
            return;
        }

        Observer o = rpc.incoming(s, ep);

        if (o != null) {
            o.reply(s, ep);
            // if we have endpoint's KAD id in packet - use it
            // else use KAD id from observer
            Traversal ta = o.getAlgorithm();
            assert ta != null;

            if (s instanceof Kad2HelloRes) {
                Kad2HelloRes res = (Kad2HelloRes)s;
                final HelloOptions opts = helloOptions(res);
                // eMule adds no UDP firewalled node to its table (AddContact_KADEMLIA2)
                if (legacyKad() || !opts.udpFirewalled) {
                    table.nodeSeen(res.getKid()
                            , o.getEndpoint()
                            , res.getPortTcp().intValue()
                            , res.getVersion().byteValue());
                }
                if (!legacyKad() && opts.requestsAck) {
                    // the three-way handshake: keyed with the sender key of that HELLO_RES only
                    if (tracker.currentSenderKey() == 0) {
                        log.debug("[node] {} asks for HELLO_RES_ACK without a sender key", address);
                    } else {
                        tracker.write(new Kad2HelloResAck(getSelf()), address, null, tracker.currentSenderKey());
                        helloAcksSent++;
                    }
                }
            }
            else if (s instanceof Kad2BootstrapRes) {
                // update self in routing table
                table.nodeSeen(((Kad2BootstrapRes)s).getKid()
                    , o.getEndpoint()
                    , ((Kad2BootstrapRes)s).getPortTcp().intValue()
                    , ((Kad2BootstrapRes)s).getVersion().byteValue());

                // register sources
                for(final KadEntry e: ((Kad2BootstrapRes)s).getContacts()) {
                    // ED-88: only heard about, so never handed on before it answers: greeted at once
                    table.heardAbout(e.getKid()
                            , e.getKadEndpoint().getEndpoint()
                            , e.getKadEndpoint().getPortTcp().intValue()
                            , e.getVersion());
                    greet(new NodeEntry(e.getKid(), e.getKadEndpoint().getEndpoint(), false, e.getKadEndpoint().getPortTcp().intValue(), e.getVersion()));
                }
            } else {
                // update routing table with information from observer due to can't find this information in incoming packet
                table.nodeSeen(o.getId(), o.getEndpoint(), o.getPortTcp(), o.getVersion());
            }
        }
    }

    private void sendSearchResult(final InetSocketAddress address, final KadId target, final Collection<IndexedImpl.Published> publishes) {
        sendSearchResult(address, target, publishes, false);
    }

    /** eMule's limit of results for one keyword or source search (Indexed.cpp, SendValidKeywordResult). */
    static final int MAX_SEARCH_RESULTS = 300;

    /**
     * At most MAX_SEARCH_RESULTS entries after the first [skip], the last published first: what is
     * left out is the oldest, and the asker can still reach it with its start position.
     */
    private static Collection<IndexedImpl.Published> page(final Collection<IndexedImpl.Published> all, final int skip) {
        if (all == null) return null;
        final List<IndexedImpl.Published> newest = new ArrayList<>(all);
        Collections.reverse(newest);
        final int from = Math.min(skip, newest.size());
        return newest.subList(from, Math.min(from + MAX_SEARCH_RESULTS, newest.size()));
    }

    /** [keywords]: keyword answers, with the AICH hashes publishers reported (Kad 9). */
    private void sendSearchResult(final InetSocketAddress address, final KadId target, final Collection<IndexedImpl.Published> publishes, boolean keywords) {
        if (publishes != null) {
            int collected = 0;
            int bytesAllocated = 0;
            Kad2SearchRes keywordsSearchRes = new Kad2SearchRes(self, target);
            // the packet's own bytes (header, both IDs, result count): the limit holds the whole packet
            // (the 0x05 fallback keeps its old count, header only)
            final int head = KadPacketHeader.KAD_SIZE + (legacyKad() ? 0 : keywordsSearchRes.bytesCount());

            // a small request, whose sender may be forged, never empties a whole bucket
            assert publishes.size() <= MAX_SEARCH_RESULTS;
            for(final IndexedImpl.Published p: publishes) {
                final KadSearchEntry e = keywords && !legacyKad() ? index.resultEntry(p) : p.getEntry();
                // limit was reached - send packet
                if (collected > 50 || (bytesAllocated + e.bytesCount() + head) > tracker.getOutputBufferLimit()) {
                    assert bytesAllocated <= tracker.getOutputBufferLimit();
                    tracker.write(keywordsSearchRes, address);
                    keywordsSearchRes = new Kad2SearchRes(self, target);
                    collected = 0;
                    bytesAllocated = 0;
                }

                keywordsSearchRes.getResults().add(e);
                ++collected;
                bytesAllocated += e.bytesCount();
            }

            assert collected >= 0;

            // send remains
            if (collected != 0) {
                assert collected > 0;
                assert bytesAllocated > 0;
                assert bytesAllocated <= tracker.getOutputBufferLimit();
                tracker.write(keywordsSearchRes, address);
            }
        } else {
            log.debug("[node] no data for search request {}", target);
        }
    }

    public boolean invoke(final Serializable s, final Endpoint ep, final Observer o) {
        try {
            assert tracker != null;

            // that shouldn't happen, but still
            if (tracker == null) throw new JED2KException(ErrorCode.INTERNAL_ERROR);

            // never past the flood limits the node applies to our IP (it would drop, then ban)
            final boolean background = o != null && o.getAlgorithm() != null && o.getAlgorithm().isBackground();
            // a monotonic clock: a wall clock set back would freeze the counts
            if (!pace.allow(s, ep.getIP(), System.nanoTime() / 1_000_000L, background)) {
                log.debug("[node] {} held back: {} would pass its per-minute limit", s.getClass().getSimpleName(), ep);
                if (o != null) o.setHeld(true);
                return false;
            }

            if (tracker.write(s, ep.toInetSocketAddress(), legacyKad() ? null : cryptTarget(o))) {
                // register transaction if packet was sent
                rpc.invoke(o);
                o.setWasSent(true);
                o.setFlags(o.getFlags() | Observer.FLAG_QUERIED);
                o.setSentTime(Time.currentTime());
                log.debug("[node] invoked {}", o);
                return true;
            } else {
                log.debug("[node] invoke failed without error {}", o);
            }
        } catch(final JED2KException e) {
            log.error("[node] invoke failed {} with error {}", o, e);
        }

        return false;
    }

    public void logStatus() {
        for(Traversal ta: runningRequests) {
            log.info(ta.toString());
        }
    }

    public String getRoutingTableStatus() {
        Gson gson = new GsonBuilder().setPrettyPrinting()
                .registerTypeAdapter(KadId.class, new KadIdSerializer())
                .registerTypeAdapter(Hash.class, new HashSerializer())
                .registerTypeAdapter(Endpoint.class, new EndpointSerializer())
                .create();

        return gson.toJson(table);
    }

    void setAddress(int localAddress) {
        this.localAddress = localAddress;
    }

    public void processAddresses(int addresses[]) {
        int matches = 0;
        for(final int ip: addresses) {
            log.debug("[node] local/external {}/{}", Utils.ip2String(localAddress), Utils.ip2String(ip));
            if ((ip != 0) && (ip == localAddress)) {
                matches++;
            }
        }

        firewalled = (matches != addresses.length);
        log.debug("[node] firewalled {} matches {}", firewalled?"TRUE":"FALSE", matches);
    }

    /** TCP firewalled for Kad; true until a check says otherwise. */
    public boolean isFirewalled() {
        Boolean fw = firewall.getTcpFirewalled();
        return fw == null || fw;
    }

    @Override
    public void process(Kad2Ping p, InetSocketAddress address) {
        assert tracker != null;
        final Endpoint ep = Endpoint.fromInet(address);
        Kad2Pong pong = new Kad2Pong();
        // the UDP port we see the sender on (lets it learn its external port)
        pong.getPortUdp().assign(address.getPort());
        tracker.write(pong, address);
        log.debug("[node] >> {}: {}", ep, pong);
    }

    @Override
    public void process(Kad2HelloReq p, InetSocketAddress address) {
        assert tracker != null;
        final Endpoint ep = Endpoint.fromInet(address);
        final int version = p.getVersion().intValue() & 0xFF;
        boolean requestAck = false;
        if (!legacyKad() && version >= PacketCombiner.KADEMLIA_VERSION6_49aBETA && !helloOptions(p).udpFirewalled) {
            // eMule's Process_KADEMLIA2_HELLO_REQ: a node whose packet carries the verify key we
            // gave it has proved its IP; one of Kad 8+ that has not is asked for a HELLO_RES_ACK
            final Pair<NodeEntry, RoutingTable.RoutingTableBucket> known = table.findNode(ep);
            final boolean verified = tracker.currentValidReceiverKey()
                    || (known != null && known.left.getId().equals(p.getKid()) && known.left.isPinged());
            if (verified) {
                table.nodeSeen(p.getKid(), ep, p.getPortTcp().intValue(), (byte) version);
            } else if (version >= (PacketCombiner.KADEMLIA_VERSION_049 & 0xFF)) {
                requestAck = true;
                acksWanted.remove(ep.getIP());
                acksWanted.put(ep.getIP(), new AckWanted(p.getKid(), ep, p.getPortTcp().intValue(), (byte) version, Time.currentTime()));
            }
        }
        Kad2HelloRes hello = myDetails(new Kad2HelloRes(), version, requestAck);
        // keyed with its Kad ID (and its sender key) for Kad 6+, as eMule's SendMyDetails
        tracker.write(hello, address, legacyKad() || version < PacketCombiner.KADEMLIA_VERSION6_49aBETA ? null : p.getKid());
        log.debug("[node] >> {}: {}", ep, hello);
    }

    @Override
    public void process(Kad2SearchNotesReq p, InetSocketAddress address) {
        assert tracker != null;
        if (index != null) {
            sendSearchResult(address, p.getKid(), page(index.getNotesByHash(p.getKid()), 0));
        }
    }

    @Override
    public void process(Kad2Req p, InetSocketAddress address) {
        assert tracker != null;
        final Endpoint ep = Endpoint.fromInet(address);
        int searchType = p.getSearchType() & 0x1F;
        if (searchType != FindData.KADEMLIA_FIND_NODE
                && searchType != FindData.KADEMLIA_FIND_VALUE
                && searchType != FindData.KADEMLIA_STORE) {
            log.warn("[node] << {} incorrect search type in packet {} calculated search type is {}", ep, p, searchType);
        }
        else {
            Kad2Res res = new Kad2Res();
            List<NodeEntry> entries = table.findNode(p.getTarget(), false, searchType);
            res.setTarget(p.getTarget());
            for(final NodeEntry e: entries) {
                res.getResults().add(new KadEntry(e.getId()
                        , new KadEndpoint(e.getEndpoint().getIP(), e.getEndpoint().getPort(), e.getPortTcp())
                        , e.getVersion()));
            }

            tracker.write(res, address);
            log.debug("[node] >> {}: {}", ep, res);
        }
    }

    @Override
    public void process(Kad2BootstrapReq p, InetSocketAddress address) {
        assert tracker != null;
        List<NodeEntry> entries = table.forEach(new Filter<NodeEntry>() {
            private int counter = 20;
            @Override
            public boolean allow(NodeEntry nodeEntry) {
                // ED-88: what nobody proved to us is not handed on
                if (!nodeEntry.isConfirmed()) return false;
                --counter;
                return counter >= 0;
            }
        }, new Filter<NodeEntry>() {
            @Override
            public boolean allow(NodeEntry nodeEntry) {
                return false;
            }
        });

        if (!entries.isEmpty()) {
            Kad2BootstrapRes kbr = new Kad2BootstrapRes();
            kbr.setKid(getSelf());
            kbr.setVersion(Unsigned.uint8(kadVersion()));
            kbr.setPortTcp(Unsigned.uint16(tcpPort));

            for (NodeEntry ne : entries) {
                kbr.getContacts().add(new KadEntry(ne.getId()
                        , new KadEndpoint(ne.getEndpoint().getIP(), ne.getEndpoint().getPort(), ne.getPortTcp())
                        , ne.getVersion()));
            }

            tracker.write(kbr, address);
        } else {
            log.debug("[node] entries list is empty, send nothing for bootstrap res");
        }
    }

    @Override
    public void process(Kad2PublishKeysReq p, InetSocketAddress address) {
        assert tracker != null;
        log.debug("[node] publish keys {} distance {}"
                , p.getSources().size()
                , KadId.distance(self, p.getKeywordId()));

        // add source ip if we have originator
        if (address != null) {
            for(final KadSearchEntry kse: p.getSources()) {
                /**
                 * do not rotate anything here since receiver won't rotate bytes to host byte order
                 */
                addSourceIp(kse, Endpoint.fromInet(address));
            }
        }

        // RS-44 (Kad 9): as eMule's storer, result tags (TAG_PUBLISHINFO, TAG_KADAICHHASHRESULT) are
        // filtered, and the publisher's TAG_KADAICHHASHPUB is kept apart, never in the tag list
        final List<byte[]> aichs = new ArrayList<>();
        for (final KadSearchEntry kse : p.getSources()) aichs.add(legacyKad() ? null : takeAich(kse));

        if (storagePoint != null) {
            log.debug("[node] store publish keys request in storage {}"
                    , storagePoint);
            tracker.write(p, storagePoint);
        }

        int count = 0;
        int i = 0;
        final Long publisher = address != null && address.getAddress() instanceof java.net.Inet4Address
                ? (long) Endpoint.fromInet(address).getIP() & 0xFFFFFFFFL : null;
        for(KadSearchEntry kse: p.getSources()) {
            final byte[] aich = aichs.get(i++);
            // real publish request - temporary write it to local index
            if (index != null && address != null) {
                index.addKeyword(p.getKeywordId(), kse, Time.currentTime(), legacyKad() ? null : publisher, aich);
                count++;
                java.util.function.Consumer<KadSearchEntry> listener = tracker.publishListener;
                if (listener != null) {
                    try { listener.accept(kse); } catch (RuntimeException e) { log.debug("[node] publish listener {}", e.toString()); }
                }
            } else {
                log.debug("[node] not added {}", kse);
            }
        }

        // write response only if we have real recipient
        if (count > 0 && address != null) {
            tracker.write(new Kad2PublishRes(p.getKeywordId(), 1), address);
            log.debug("[node] publish result size {}", count);
        }
    }

    @Override
    public void process(Kad2PublishSourcesReq p, InetSocketAddress address) {
        assert tracker != null;
        log.debug("[node] publish sources {} distance {}"
                , p.getFileId()
                , KadId.distance(self, p.getFileId()));

        if (address != null) {
            /**
             * imitate KAD original source IP in network byte order since receiver will rotate bytes
             * to host byte order
             * no need for search results since it already contains IP
             */
            Endpoint ep = Endpoint.fromInet(address);
            ep.setIP(Utils.htonl(ep.getIP()));
            addSourceIp(p.getSource(), ep);
        }

        if (storagePoint != null) {
            log.debug("[node] store publish sources request in storage {}", storagePoint);
            tracker.write(p, storagePoint);
        }

        // for real publish request temporary write it to local index
        if (index != null && address != null) {
            index.addSource(p.getFileId(), p.getSource(), Time.currentTime());
            tracker.write(new Kad2PublishRes(p.getFileId(), 1), address);
            java.util.function.BiConsumer<KadId, Long> listener = tracker.publishSourceListener;
            if (listener != null) {
                try { listener.accept(p.getFileId(), p.getSource().getFileSize()); } catch (RuntimeException e) { log.debug("[node] publish source listener {}", e.toString()); }
            }
        } else {
            log.trace("[node] not indexed source {}", p.getSource());
        }
    }

    @Override
    public void process(Kad2PublishNotesReq p, InetSocketAddress address) {
        assert tracker != null;
        if (storagePoint != null) tracker.write(p, storagePoint);
        if (index == null || address == null) return;
        // the note's source IP, as eMule adds it (TAG_SOURCEIP), lets the index limit notes per IP
        addSourceIp(p.getNote(), Endpoint.fromInet(address));
        int load = index.addNote(p.getFileId(), p.getNote(), Time.currentTime());
        if (load < 100) tracker.write(new Kad2PublishRes(p.getFileId(), Math.max(1, load)), address);
        java.util.function.BiConsumer<KadId, KadSearchEntry> listener = tracker.publishNoteListener;
        if (listener != null) {
            try { listener.accept(p.getFileId(), p.getNote()); } catch (RuntimeException e) { log.debug("[node] publish note listener {}", e.toString()); }
        }
    }

    @Override
    public void process(Kad2FirewalledReq p, InetSocketAddress address) {
        assert tracker != null;
        final Endpoint ep = Endpoint.fromInet(address);
        log.debug("[node] firewalled request received {}", address);
        firewallRequestFrom(ep.getIP(), Time.currentTimeHiRes());
        Kad2FirewalledRes kfr = new Kad2FirewalledRes();
        // the packet class writes it in host order, as eMule does
        kfr.setIp(ep.getIP());
        tracker.write(kfr, address);
        // then try their TCP port; a success is acknowledged over UDP
        tracker.probeTcp(address, p.getPortTcp().intValue());
    }

    @Override
    public void process(Kad2SearchKeysReq p, InetSocketAddress address) {
        assert tracker != null;
        if (index != null) {
            Collection<IndexedImpl.Published> found = index.getFileByHash(p.getTarget());
            KadSearchExpr expr = KadSearchExpr.parse(p.getRawExpression());
            int skip = p.getStartPos().intValue() & 0x7FFF;
            // words we cannot read (or without end): no answer, as eMule, rather than everything
            if (expr == null && p.getRawExpression() != null) return;
            if (found != null && expr != null) {
                List<IndexedImpl.Published> kept = new java.util.ArrayList<>();
                for (IndexedImpl.Published f : found) if (expr.matches(f.getEntry())) kept.add(f);
                found = kept;
            }
            sendSearchResult(address, p.getTarget(), page(found, skip), true);
        } else {
            log.debug("[node] index is not created, unable to answer for search keywords {}", p.getTarget());
        }
    }

    @Override
    public void process(Kad2SearchSourcesReq p, InetSocketAddress address) {
        assert tracker != null;
        if (index != null) {
            sendSearchResult(address, p.getTarget(), page(index.getSourceByHash(p.getTarget()), p.getStartPos().intValue() & 0x7FFF));
        } else {
            log.debug("[node] index is not created, unable to answer for search sources {}", p.getTarget());
        }
    }

    void setStoragePoint(final InetSocketAddress address) {
        storagePoint = address;
    }

    public InetSocketAddress getStoragePoint() {
        return storagePoint;
    }

    /**
     * Takes the result-only tags (TAG_PUBLISHINFO, TAG_KADAICHHASHRESULT) and TAG_KADAICHHASHPUB out
     * of a published keyword entry; returns the first well-formed AICH hash (20 bytes), or null
     * (eMule's Process_KADEMLIA2_PUBLISH_KEY_REQ and CEntry::AddTag).
     */
    static byte[] takeAich(final KadSearchEntry kse) {
        byte[] aich = null;
        for (final Iterator<Tag> it = kse.getInfo().iterator(); it.hasNext(); ) {
            final Tag t = it.next();
            if (t.getId() == Tag.TAG_PUBLISHINFO || t.getId() == Tag.TAG_KADAICHHASHRESULT) {
                it.remove();
            } else if (t.getId() == Tag.TAG_KADAICHHASHPUB) {
                it.remove();
                try {
                    if (aich == null && t.isRawValue() && t.bsobValue().length == 20) aich = t.bsobValue().clone();
                } catch (JED2KException | RuntimeException e) {
                    // a bad tag is dropped
                }
            }
        }
        return aich;
    }

    /**
     * The address seen, never the one a publisher writes in its entry: it could publish someone
     * else's as a source, and escape the limits per address.
     */
    private void addSourceIp(final KadSearchEntry entry, final Endpoint ep) {
        for (final Iterator<Tag> it = entry.getInfo().iterator(); it.hasNext(); ) {
            if (it.next().getId() == Tag.TAG_SOURCEIP) it.remove();
        }
        entry.getInfo().addFirst(Tag.tag(Tag.TAG_SOURCEIP, null, ep.getIP()));
    }

    public Set<Endpoint> getRouterNodes() {
        return routerNodes;
    }

    public RpcManager getRpc() {
        return this.rpc;
    }

    public DhtTracker getTracker() {
        return this.tracker;
    }

    public Set<Traversal> getRunningRequests() {
        return this.runningRequests;
    }

    public KadId getSelf() {
        return this.self;
    }

    public int getPort() {
        return this.port;
    }

    public IndexedImpl getIndex() {
        return this.index;
    }

    public int getLocalAddress() {
        return this.localAddress;
    }

    public long getLastFirewalledCheck() {
        return this.lastFirewalledCheck;
    }
}

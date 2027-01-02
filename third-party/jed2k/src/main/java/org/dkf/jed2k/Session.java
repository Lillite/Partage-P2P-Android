package org.dkf.jed2k;

import org.dkf.jed2k.alert.*;
import org.dkf.jed2k.disk.AsyncOperationResult;
import org.dkf.jed2k.disk.FileHandler;
import org.dkf.jed2k.disk.TransferCallable;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.kad.DhtTracker;
import org.dkf.jed2k.kad.KadSearchEntryDistinct;
import org.dkf.jed2k.kad.Listener;
import org.dkf.jed2k.pool.BufferPool;
import org.dkf.jed2k.pool.Pool;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.SearchEntry;
import org.dkf.jed2k.protocol.kad.KadId;
import org.dkf.jed2k.protocol.kad.KadSearchEntry;
import org.dkf.jed2k.protocol.server.search.SearchRequest;
import org.dkf.jed2k.protocol.tag.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class Session extends Thread {
    private static Logger log = LoggerFactory.getLogger(Session.class);
    Selector selector = null;
    protected ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<Runnable>();
    ServerConnection serverConection = null;
    /** Upload side, set by the application before start(); null = download only. */
    public volatile UploadHandler uploadHandler = null;
    /** Extra servers logged in at the same time, asked for sources too (see ServerConnection.primary). */
    final ArrayList<ServerConnection> secondaryServers = new ArrayList<ServerConnection>();
    private ServerSocketChannel ssc = null;

    Map<Hash, Transfer> transfers = new HashMap<Hash, Transfer>();
    ArrayList<PeerConnection> connections = new ArrayList<PeerConnection>(); // incoming connections
    Settings settings = null;
    long lastTick = Time.currentTime();

    // ---- download rate limit (token bucket refilled on each loop turn) ----
    /** Bytes per second all peers may send us together; 0 = no limit. Set from any thread. */
    public volatile long downloadRateLimit = 0;
    private long downBudget = 0;
    private long lastRefill = Time.currentTime();
    private final java.util.ArrayList<Connection> throttled = new java.util.ArrayList<Connection>();

    /** True when peers must wait before we read more of their data. */
    boolean downloadPaused() { return downloadRateLimit > 0 && downBudget <= 0; }

    /** Counts bytes read from peers against the limit. */
    void consumeDownload(int n) { if (n > 0 && downloadRateLimit > 0) downBudget -= n; }

    /** Stops reading this connection until the bucket refills. */
    void throttle(Connection c) { if (!throttled.contains(c)) throttled.add(c); }

    /** Sources with a block to give and no buffer free for it: read again when one is (see {@link #refillDownload}). */
    private final LinkedHashSet<PeerConnection> waitingBuffer = new LinkedHashSet<PeerConnection>();

    void waitForBuffer(PeerConnection c) { waitingBuffer.add(c); }

    /** True when [c] was waiting for a buffer. */
    boolean noLongerWaiting(PeerConnection c) { return waitingBuffer.remove(c); }

    /** Under the session lock: lending buffers changes what pause and close change too. */
    private synchronized void refillDownload() {
        long now = Time.currentTime();
        long limit = downloadRateLimit;
        long elapsed = Math.max(0, now - lastRefill);
        lastRefill = now;
        if (limit <= 0) downBudget = 0;
        else downBudget = Math.min(downBudget + limit * elapsed / 1000, Math.max(limit / 5, 16 * 1024));
        if (!throttled.isEmpty() && !downloadPaused()) {
            for (Connection c : throttled) c.resumeReading();
            throttled.clear();
        }
        if (!waitingBuffer.isEmpty()) {
            // first come, first served: as many as there are buffers
            int free = bufferPool.availableCount(now);
            for (Iterator<PeerConnection> it = waitingBuffer.iterator(); it.hasNext() && free > 0; free--) {
                PeerConnection c = it.next();
                it.remove();
                // still over the download limit: it waits with the others
                if (downloadPaused()) throttle(c); else c.resumeReading();
            }
            for (PeerConnection c : waitingBuffer) c.stillWaiting();
            if (!waitingBuffer.isEmpty() && now >= nextLending) {
                nextLending = now + 50;
                int wanted = waitingBuffer.size() - partsBeingWritten;
                for (int i = 0; i < connections.size() && wanted > 0; i++) wanted -= connections.get(i).lendBuffers(now);
            }
        }
    }

    /**
     * VT-E5: sources wait for a buffer while slow ones hold theirs for half a minute per block. What the
     * slow ones received goes to the file and their buffers to those who wait, in turn.
     */
    private long nextLending = 0;
    private int partsBeingWritten = 0;

    /** Writes part of a block to the file; its buffer comes back after that. */
    void writePart(org.dkf.jed2k.disk.AsyncWritePart task) {
        partsBeingWritten++;
        submitDiskTask(task);
    }

    void partWritten() {
        partsBeingWritten--;
        partsWritten++;
    }

    /** Starts of blocks written before their end came (tests and diagnostic). */
    public volatile long partsWritten = 0;

    HashMap<Integer, Hash> callbacks = new HashMap<Integer, Hash>();
    /** Kad callbacks (firewalled sources): user hash of the source → file, until it connects. */
    final HashMap<Hash, Hash> hashCallbacks = new HashMap<Hash, Hash>();
    /** Sources that hold us in their waiting queue. */
    public final QueuedSources queued = new QueuedSources(this);
    /** Source exchange with other clients (SX). */
    public final SourceExchange sourceExchange = new SourceExchange(this);
    /** Sources dropped as useless, by file: not taken back before the time stored. */
    private final Map<Hash, Map<Endpoint, Long>> dropped = new HashMap<>();
    /** A4AF forced by the user: shared sources go to this file first (null: automatic). */
    private volatile Hash a4afForced = null;
    private long lastSxPrune = 0;
    private ByteBuffer skipDataBuffer = null;
    private byte[] zBuffer = null;
    long zBufferLastAllocatedTime = 0;
    private BufferPool bufferPool = null;
    /** Limit of blocks received out of order kept in memory, for all the transfers. */
    org.dkf.jed2k.disk.HeldBlocks heldBlocks = null;
    private ExecutorService diskIOService = Executors.newSingleThreadExecutor();
    private AtomicBoolean finished = new AtomicBoolean(false);
    private boolean aborted = false;
    private Statistics accumulator = new Statistics();

    private final ServerConnectionPolicy serverConnectionPolicy = new ServerConnectionPolicy(5, 5);

    /**
     * async disk io futures
     */
    LinkedList<Future<AsyncOperationResult> > aioFutures = new LinkedList<Future<AsyncOperationResult>>();

    /**
     * async originators
     */
    LinkedList<Transfer> aioOrigins = new LinkedList<>();

    /**
     * external DHT tracker object
     */
    private WeakReference<DhtTracker> dhtTracker = new WeakReference<DhtTracker>(null);

    /**
     * sources search result callback
     */
    private static class DhtSourcesCallback implements Listener {
        final Session session;
        final WeakReference<Transfer> weakTransfer;

        public DhtSourcesCallback(final Session session, final Transfer t) {
            this.session = session;
            this.weakTransfer = new WeakReference<Transfer>(t);
        }

        @Override
        public void process(final List<KadSearchEntry> data) {
            session.postNow(new Runnable() {
                @Override
                public void run() {
                    Transfer transfer = weakTransfer.get();
                    if (transfer == null) {
                        log.debug("[session] transfer not exists for searched result, just skip it");
                        return;
                    }

                    for(final KadSearchEntry kse: data) {
                        KadId target = kse.getKid();
                        assert target != null; // actually impossible

                        // The peer list caps itself (Policy.addPeer), so every entry is offered.

                        int ip = 0;
                        int sourceType = 0;
                        int sourcePort = 0;
                        int sourceUPort = 0;
                        int lowId = 0;
                        int serverIp = 0;
                        int serverPort = 0;
                        KadId id = null;
                        int cryptOptions = 0;
                        java.util.Map<String, Tag> named = new java.util.HashMap<>();

                        try {
                            for (final Tag t : kse.getInfo()) {
                                if (t.name() != null && !t.name().isEmpty()) {
                                    if (named.size() < 16) named.put(t.name(), t);
                                    continue;
                                }
                                switch (t.getId()) {
                                    case Tag.TAG_SOURCETYPE:
                                        sourceType = t.intValue();
                                        break;
                                    case Tag.TAG_SOURCEIP:
                                        ip = Utils.ntohl(t.intValue());
                                        break;
                                    case Tag.TAG_SOURCEPORT:
                                        sourcePort = t.intValue();
                                        break;
                                    case Tag.TAG_CLIENTLOWID:
                                        lowId = t.intValue();
                                        break;
                                    case Tag.TAG_SOURCEUPORT:
                                        sourceUPort = t.intValue();
                                        break;
                                    case Tag.TAG_SERVERIP:
                                        serverIp = t.intValue();
                                        break;
                                    case Tag.TAG_SERVERPORT:
                                        serverPort = t.intValue();
                                        break;
                                    case Tag.TAG_BUDDYHASH:
                                        try {
                                            id = new KadId(Hash.fromString(t.stringValue()));
                                        } catch(JED2KException e) {
                                            log.warn("[session] unable to extract buddy getHash {}", e);
                                        }
                                        break;
                                    case Tag.TAG_ENCRYPTION:
                                        cryptOptions = t.intValue();
                                        break;
                                    default:
                                        log.debug("[session] unhandled KAD search tag {}", t);
                                        break;
                                }
                            }
                        } catch(JED2KException e) {
                            log.error("[session] processing kad search sources result failed {}", e);
                        }

                        assert transfer != null;
                        DhtTracker dht = session.dhtTracker.get();
                        // Partage P2P extensions (IPv6, NAT traversal): the application may reach it itself
                        ClientExtension ext = session.clientExtension;
                        if (ext != null && !named.isEmpty()) {
                            try {
                                if (ext.onKadSource(transfer, new Hash(target), ip, sourcePort, sourceUPort, sourceType,
                                        serverIp != 0 ? new Endpoint(serverIp, serverPort) : null, id, named)) continue;
                            } catch (RuntimeException e) {
                                log.warn("[session] extension on kad source {}", e.toString());
                            }
                        }
                        // firewalled source with a buddy: ask the buddy to have it call us
                        if ((sourceType == 3 || sourceType == 5) && serverIp != 0 && serverPort != 0 && id != null && dht != null) {
                            if (ext != null) {
                                try {
                                    // low ID to low ID: eMuleAI's rendezvous through the buddy (uTP NAT traversal)
                                    if (ext.onFirewalledKadSource(transfer, new Hash(target), ip, sourcePort, sourceUPort,
                                            new Endpoint(serverIp, serverPort), id, cryptOptions)) continue;
                                } catch (RuntimeException e) {
                                    log.warn("[session] extension on firewalled kad source {}", e.toString());
                                }
                            }
                            {
                                if (session.hashCallbacks.size() >= 500) session.hashCallbacks.clear();
                                session.hashCallbacks.put(new Hash(target), transfer.getHash());
                                // TAG_SERVERIP is the buddy's address in eD2k (network) order, like Endpoint
                                try {
                                    dht.callback(new Endpoint(serverIp, serverPort).toInetSocketAddress(),
                                            id, transfer.getHash(), session.getAdvertisedPort());
                                } catch (JED2KException e) {
                                    log.debug("[session] kad callback to buddy failed {}", e);
                                }
                            }
                            continue;
                        }
                        // firewalled source reachable over UDP: OP_DIRECTCALLBACKREQ to its Kad port
                        if (sourceType == 6 && ip != 0 && sourceUPort != 0 && dht != null) {
                            if (ext != null) {
                                try {
                                    // TM-10: nobody can connect to us either: a meeting over UDP instead
                                    if (ext.onDirectKadSource(transfer, new Hash(target), ip, sourceUPort, cryptOptions)) continue;
                                } catch (RuntimeException e) {
                                    log.warn("[session] extension on direct kad source {}", e.toString());
                                }
                            }
                            {
                                if (session.hashCallbacks.size() >= 500) session.hashCallbacks.clear();
                                session.hashCallbacks.put(new Hash(target), transfer.getHash());
                                java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(19).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                                b.putShort((short) session.getAdvertisedPort());
                                b.put(session.settings.userAgent.getValue());
                                b.put((byte) session.connectOptions());
                                try {
                                    dht.sendClientUdp((byte) 0x95, b.array(), new Endpoint(ip, sourceUPort).toInetSocketAddress());
                                } catch (JED2KException e) {
                                    log.debug("[session] direct callback failed {}", e);
                                }
                            }
                            continue;
                        }
                        // process here only non-firewalled sources
                        if (ip != 0 && sourcePort != 0 && (sourceType == 1 || sourceType == 4)) {
                            try {
                                // The entry ID is the source's user hash: needed to obfuscate to it.
                                transfer.addPeer(new Endpoint(ip, sourcePort), PeerInfo.DHT, new Hash(target).getValue(), cryptOptions);
                            } catch(JED2KException e) {
                                log.error("[session] unable to add peer {}:{} to transfer {} with error {}", ip, sourcePort, transfer, e);
                            }
                        }
                    }
                }
            });
        }
    }

    private static class DhtDebugCallback implements Listener {

        @Override
        public void process(List<KadSearchEntry> data) {
            log.info("[session] DHT debug callback results size {}", data.size());
            for(final KadSearchEntry e: data) {
                log.info("entry: {}", e);
            }
        }
    }

    private static class DhtKeywordsCallback implements Listener {
        final Session session;
        private final long minSize;
        private final long maxSize;
        private final int sources;
        private final int completeSources;

        public DhtKeywordsCallback(final Session session, long minSize, long maxSize, int sources, int completeSources) {
            this.session = session;
            this.minSize = minSize;
            this.maxSize = maxSize;
            this.sources = sources;
            this.completeSources = completeSources;
        }

        @Override
        public void process(List<KadSearchEntry> data) {
            List<SearchEntry> filtered = new LinkedList<>();
            List<SearchEntry> res = KadSearchEntryDistinct.distinct(data);
            for(final SearchEntry e: res) {
                if (minSize > 0 && e.getFileSize() < minSize) continue;
                if (maxSize > 0 && e.getFileSize() > maxSize) continue;
                if (sources > 0 && e.getSources() < sources) continue;
                if (completeSources > 0 && e.getCompleteSources() < completeSources) continue;
                filtered.add(e);
            }

            session.pushAlert(new SearchResultAlert(filtered, false));
        }
    }

    // from last established server connection
    int clientId    = 0;
    int tcpFlags    = 0;
    int auxPort     = 0;

    private BlockingQueue<Alert> alerts = new LinkedBlockingQueue<Alert>();

    public Session(final Settings st) {
        // TODO - validate settings before usage
        settings = st;
        // VT-E6: whatever the settings ask for, half of the memory stays for the rest of the application
        int buffers = (int) Math.max(Pool.MIN_BUFFERS, Math.min(st.bufferPoolSize, Runtime.getRuntime().maxMemory() / 2 / Constants.BLOCK_SIZE));
        bufferPool = new BufferPool(buffers);
        // the other half always stays for the blocks being received
        heldBlocks = new org.dkf.jed2k.disk.HeldBlocks(buffers / 2);
    }

    void closeListenSocket() {
        try {
            if (ssc != null) {
                ssc.close();
            }
        } catch(IOException e) {
            log.error("unable to close listen socket {}", e);
        } finally {
            ssc = null;
        }
    }

    /** CX-41: the primary server link (diagnostic and tests), null while there is none. */
    public ServerConnection getServerConnection() {
        return serverConection;
    }

    /** TM-11: told of each listening socket once it is bound. Set before the session starts. */
    public volatile java.util.function.Consumer<ServerSocketChannel> onListening = null;

    /** TM-11: told of the address of each client that connects to us. */
    public volatile java.util.function.Consumer<java.net.InetAddress> onIncoming = null;

    /**
     * start listening server socket
     */
    private void listen() {
        closeListenSocket();

        try {
            if (settings.listenPort > 0) {
                assert selector != null;
                log.info("start listening on port {}", settings.listenPort);
                ssc = ServerSocketChannel.open();
                // CX-41: the receive buffer of accepted links is set on the listening socket, before
                // bind, so the window scale offered in the handshake matches it
                if (settings.socketReceiveBuffer > 0) {
                    try {
                        ssc.setOption(java.net.StandardSocketOptions.SO_RCVBUF, settings.socketReceiveBuffer);
                    } catch (IOException | UnsupportedOperationException e) {
                        log.debug("listen buffer not set: {}", e.getMessage());
                    }
                }
                java.net.InetAddress bind = bindAddress;
                ssc.socket().bind(bind != null ? new InetSocketAddress(bind, settings.listenPort) : new InetSocketAddress(settings.listenPort));
                ssc.configureBlocking(false);
                ssc.register(selector, SelectionKey.OP_ACCEPT);
                // TM-11: the app may start connections from this very port
                java.util.function.Consumer<ServerSocketChannel> l = onListening;
                if (l != null) l.accept(ssc);
                pushAlert(new ListenAlert("", settings.listenPort));
            } else {
                log.info("no listen mode, listen port is {}", settings.listenPort);
            }
        }
        catch(IOException e) {
            log.error("[listen] failed {}", e);
            closeListenSocket();
            pushAlert(new ListenAlert(e.getMessage(), settings.listenPort));
        }
        catch(IllegalArgumentException e) {
            log.error("[listen] illegal argument exception {}", e);
            closeListenSocket();
            pushAlert(new ListenAlert(e.getMessage(), settings.listenPort));
        }
        catch(Exception e) {
            log.error("[listen] unexpected exception {}", e);
            closeListenSocket();
            pushAlert(new ListenAlert(e.getMessage(), settings.listenPort));
        }
    }

    /**
     * synchronized session internal processing method
     * @param ec
     * @throws IOException
     */
    private synchronized void on_tick(BaseErrorCode ec, int channelCount) {

        if (channelCount != 0) {
            // process channels
            Set<SelectionKey> selectedKeys = selector.selectedKeys();
            Iterator<SelectionKey> keyIterator = selectedKeys.iterator();

            while(keyIterator.hasNext()) {
                SelectionKey key = keyIterator.next();

                if (key.isValid()) {

                    if(key.isAcceptable()) {
                        // a connection was accepted by a ServerSocketChannel.
                        //log.trace("Key is acceptable");
                        incomingConnection();
                    } else if (key.isConnectable()) {
                        // a connection was established with a remote server/peer.
                        //log.trace("Key is connectable");
                        ((Connection)key.attachment()).onConnectable();
                    } else if (key.isReadable()) {
                        // a channel is ready for reading
                        //log.trace("Key is readable");
                        ((Connection)key.attachment()).onReadable();
                    } else if (key.isWritable()) {
                        // a channel is ready for writing
                        //log.trace("Key is writeable");
                        ((Connection)key.attachment()).onWriteable();
                    }
                }

                keyIterator.remove();
            }
        }

        /**
         * handle user's command and process internal tasks in
         * transfers, peers and other structures every 1 second
         */
        long tickIntervalMs = Time.currentTime() - lastTick;
        if (tickIntervalMs >= 1000) {
            commandsNow = false;
            lastTick = Time.currentTime();
            secondTick(Time.currentTime(), tickIntervalMs);
        } else {
            // CX-66: after a network change, the calls go out on the next turn. Read before the
            // commands: a change posted meanwhile keeps its own turn.
            boolean callNow = commandsNow;
            if (callNow) commandsNow = false;
            // VT-E27: sources just given are contacted now, and a place just freed is used now
            runCommands();
            if (callNow || (contactsWaiting && Time.currentTime() - lastContacts >= CONTACTS_EVERY)) connectNewPeers();
        }
    }

    /** CX-66: the next turn of the loop runs the commands and the calls, without waiting for its second. */
    private volatile boolean commandsNow = false;

    private void runCommands() {
        Runnable r = commands.poll();
        while(r != null) {
            r.run();
            r = commands.poll();
        }
    }

    public void secondTick(long currentSessionTime, long tickIntervalMS) {

        Iterator<Map.Entry<Hash, Transfer>> itr = transfers.entrySet().iterator();

        while(itr.hasNext()) {
            itr.next().getValue().secondTick(accumulator, tickIntervalMS);
        }

        for(final ServerConnection sc: new ArrayList<ServerConnection>(secondaryServers)) {
            sc.secondTick(tickIntervalMS);
        }

        if (Time.currentTime() - lastSxPrune > 60_000L) {
            lastSxPrune = Time.currentTime();
            sourceExchange.prune(lastSxPrune);
        }
        try {
            queued.tick(Time.currentTime());
        } catch (RuntimeException e) {
            log.error("[session] queued sources {}", e.toString());
        }

        final UploadHandler uh = uploadHandler;
        if (uh != null) {
            try {
                uh.secondTick(this, Time.currentTime());
            } catch(RuntimeException e) {
                log.error("upload handler tick {}", e.toString());
            }
        }

        // second tick on server connection or re-connect to server
        if (serverConection != null) {
            serverConection.secondTick(tickIntervalMS);
        } else if (settings.reconnectoToServer && !muted) {
            Pair<String, InetSocketAddress> serverConnectionCandidate = serverConnectionPolicy.getConnectCandidate(currentSessionTime);

            // somehow second(address) is null in rare cases
            if (serverConnectionCandidate != null && serverConnectionCandidate.left != null && serverConnectionCandidate.right != null) {
                try {
                    serverConection = ServerConnection.makeConnection(serverConnectionCandidate.getLeft()
                            , serverConnectionCandidate.getRight()
                            , Session.this);
                    serverConection.connect();
                } catch(JED2KException e) {
                    // emit alert - connect to server failed
                    log.error("server connection failed {}", e);
                }
            }
        }

        // connexions sans transfert (entrantes) : timeout et statistiques ; copie car close() modifie la liste
        for(final PeerConnection c: new ArrayList<PeerConnection>(connections)) {
            if (c.hasNoTransfer()) c.secondTick(tickIntervalMS);
        }

        processDiskTasks();
        bufferPool.secondTick(currentSessionTime);
        heldBlocks.setMax(bufferPool.getMaxBuffersCount() / 2);

        // execute user's commands
        runCommands();

        accumulator.secondTick(tickIntervalMS);
        connectNewPeers();
        //log.trace(bufferPool.toString());
    }

    @Override
    public void run() {
        try {
            log.debug("Session started");
            selector = Selector.open();
            listen();

            while(!aborted && !interrupted()) {
                long pause = throttled.isEmpty() && waitingBuffer.isEmpty() ? 1000 : 50;
                if (contactsWaiting) pause = Math.min(pause, Math.max(1, lastContacts + CONTACTS_EVERY - Time.currentTimeHiRes()));
                int channelCount = selector.select(pause);
                Time.updateCachedTime();
                try {
                    // before anything is read: the buffers just written to disk are free again
                    completeDiskTasks();
                    refillDownload();
                    on_tick(ErrorCode.NO_ERROR, channelCount);
                } catch(RuntimeException e) {
                    // une erreur inattendue ne doit pas arrêter le thread Session
                    log.error("[run] unexpected runtime error in tick", e);
                    try {
                        selector.selectedKeys().clear();
                    } catch(RuntimeException ignored) {
                        // sélecteur déjà fermé
                    }
                }
            }
        }
        catch(IOException e) {
            log.error("[run] session interrupted with error {}", e);
        }
        finally {
            log.info("Session is closing");
            commands.clear();

            try {
                if (selector != null) selector.close();
            }
            catch(IOException e) {
                log.error("[run] close selector failed {}", e);
            }

            // close listen socket
            if (ssc != null) {
                try {
                    ssc.close();
                } catch(IOException e) {
                    log.error("listen socket close error {}", e);
                }
            }

            // stop server connection
            if (serverConection != null) serverConection.close(ErrorCode.SESSION_STOPPING);
            for(final ServerConnection sc: new ArrayList<ServerConnection>(secondaryServers)) {
                sc.close(ErrorCode.SESSION_STOPPING);
            }

            // traverse on local copy of transfers to avoid ConcurrentModificationException
            List<Transfer> transfersCopy = new LinkedList<>();
            transfersCopy.addAll(transfers.values());

            // abort all transfers
            for(final Transfer t: transfersCopy) {
                t.abort(false, true);   // hard abort tasks to exit as soon as possible. buffers leak possible
            }

            transfers.clear();
            transfersCopy.clear();

            // 5 seconds for close all transfers
            for(int i = 0; i < 50; ++i) {
                log.info("process disk tasks {} iteration", i);
                processDiskTasks();
                if (aioFutures.isEmpty()) break;

                try {
                    Thread.sleep(100);
                } catch(Exception e) {
                    log.error("sleep error {}", e);
                }
            }

            if (!aioFutures.isEmpty()) {
                log.warn("not all futures completed");
                for(final Transfer t: transfers.values()) {
                    log.warn("transfer {} is not finished", t.getHash());
                }
            }

            ArrayList<PeerConnection> localConnections = (ArrayList<PeerConnection>) connections.clone();
            for(final PeerConnection c: localConnections) {
                c.close(ErrorCode.SESSION_STOPPING);
            }

            localConnections.clear();
            connections.clear();

            // stop service
            diskIOService.shutdown();
            log.info("Session finished");
            finished.set(true);
        }
    }

    /**
     * create new peer connection for incoming connection
     */
    /** Secure identification and other eMule extensions; null = none. */
    public volatile ClientExtension clientExtension = null;

    /** Protocol obfuscation: 0 off, 1 supported, 2 requested, 3 required (refuse plain incoming). */
    public volatile int obfuscationMode = 1;
    /**
     * Local address every socket is bound to (a VPN's address): traffic never leaves by
     * another interface, and stops if that address goes away. Null: any interface.
     */
    public volatile java.net.InetAddress bindAddress = null;
    /** SOCKS5 proxy for outgoing TCP (servers and clients), null for none. LAN and loopback stay direct. */
    public volatile java.net.InetSocketAddress proxy = null;
    public volatile String proxyUser = null;
    public volatile String proxyPass = null;
    /** Tests only: send loopback and LAN connections through the proxy as well. */
    public volatile boolean proxyLocalToo = false;
    /** Our Kad UDP port, announced in hellos (CT_EMULE_UDPPORTS): Kad callbacks and firewall acks go there. 0 without Kad. */
    public volatile int kadPort = 0;
    /** Most random padding bytes in a handshake (eMule: 128). */
    public volatile int obfuscationPadding = 128;

    /** IP filter and bans; null lets everyone through. */
    public volatile PeerFilter peerFilter = null;

    /** True when the filter refuses this endpoint (an invalid address is not blocked here). */
    boolean blocked(Endpoint point) {
        PeerFilter f = peerFilter;
        if (f == null || point == null) return false;
        try {
            return f.blocked(Utils.int2Address(point.getIP()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private long lastAcceptFailureLog = 0;

    void incomingConnection() {
        try {
            SocketChannel sc = ssc.accept();
            if (sc == null) return;
            if (muted) {
                try { sc.close(); } catch (IOException ignored) { }
                return;
            }
            PeerFilter f = peerFilter;
            if (f != null) {
                java.net.SocketAddress ra = null;
                try { ra = sc.getRemoteAddress(); } catch (IOException ignored) { }
                if (ra instanceof java.net.InetSocketAddress && f.blocked(((java.net.InetSocketAddress) ra).getAddress())) {
                    try { sc.close(); } catch (IOException ignored) { }
                    return;
                }
            }
            if (connections.size() >= settings.sessionConnectionsLimit) {
                // limite atteinte : refuser la connexion entrante
                log.debug("incoming connection rejected, limit {} reached", settings.sessionConnectionsLimit);
                try {
                    sc.close();
                } catch(IOException e) {
                    log.error("unable to close rejected socket {}", e.toString());
                }
                return;
            }
            PeerConnection p = PeerConnection.make(sc, this);
            connections.add(p);
            java.util.function.Consumer<java.net.InetAddress> in = onIncoming;
            if (in != null && sc.getRemoteAddress() instanceof java.net.InetSocketAddress) in.accept(((java.net.InetSocketAddress) sc.getRemoteAddress()).getAddress());
            if (log.isDebugEnabled()) {
                try { log.debug("[session] incoming connection from {} on {}", sc.getRemoteAddress(), sc.getLocalAddress()); } catch (IOException ignored) { }
            }
        }
        catch(IOException e) {
            // no descriptor left: the connection stays waiting and the selector returns at once, so
            // without this pause the thread would spin until one is free
            final long now = Time.currentTimeHiRes();
            if (lastAcceptFailureLog == 0 || now - lastAcceptFailureLog >= 60_000) {
                lastAcceptFailureLog = now;
                log.error("Socket accept failed", e);
            }
            try { Thread.sleep(20); } catch (InterruptedException i) { Thread.currentThread().interrupt(); }
        }
        catch (JED2KException e) {
            log.error("Peer connection creation failed {}", e);
        }
    }

    /**
     * Connects to a client to send it data (a queued client whose slot came up).
     * Must run on the session thread (from the upload handler).
     */
    public void connectForUpload(final Endpoint point) {
        connectForUpload(point, null);
    }

    /** Same, obfuscated when [obfuscateHash] (the client's user hash) is given. */
    public void connectForUpload(final Endpoint point, final byte[] obfuscateHash) {
        try {
            openConnection(point, obfuscateHash);
        } catch(JED2KException e) {
            log.debug("upload connection to {} failed {}", point, e);
        }
    }

    /**
     * What we can share of a file being downloaded: its size, part hashes and the parts
     * already verified. Null if no such transfer, or before the part hashes are known
     * (nobody could check what we send). Session thread only.
     */
    public PartialShare partialShare(final Hash h) {
        final Transfer t = transfers.get(h);
        if (t == null || t.isAborted() || !t.hasPicker()) return null;
        final int n = t.getPicker().getPieceCount();
        if (t.size() >= Constants.PIECE_SIZE && t.hashSet.size() < n) return null;
        final boolean[] have = new boolean[n];
        final boolean[] started = new boolean[n];
        for (int i = 0; i < n; i++) {
            have[i] = t.getPicker().havePiece(i);
            started[i] = t.getPicker().isStarted(i);
        }
        return new PartialShare(t.size(), ed2kPartHashes(t.size(), t.hashSet), have, started, t.getFile());
    }

    /**
     * The part hashes of a download as eMule counts them: the hashset of a transfer has no hash
     * for eMule's empty last part (PeerConnection strips it), so it is put back for a size that is
     * an exact multiple of the part size; eMule refuses a set of size / PART hashes.
     */
    public static List<Hash> ed2kPartHashes(long size, java.util.Collection<Hash> hashSet) {
        final List<Hash> parts = new ArrayList<Hash>(hashSet);
        if (size >= Constants.PIECE_SIZE && size % Constants.PIECE_SIZE == 0 && parts.size() == size / Constants.PIECE_SIZE) {
            parts.add(Hash.TERMINAL);
        }
        return parts;
    }

    /** Hashes of every transfer, finished or not (session thread only). */
    public List<Hash> transferHashes() {
        return new ArrayList<Hash>(transfers.keySet());
    }

    public static final class PartialShare {
        public final long size;
        public final List<Hash> parts;
        public final boolean[] have;
        /** Parts holding some data (ICS: OP_FILEINCSTATUS). */
        public final boolean[] started;
        public final java.io.File file;

        PartialShare(long size, List<Hash> parts, boolean[] have, boolean[] started, java.io.File file) {
            this.size = size;
            this.parts = parts;
            this.have = have;
            this.started = started;
            this.file = file;
        }
    }

    /** Publishes [files] on every server we are logged on to. */
    public void offerFiles(final List<OfferedFile> files) {
        offerFiles(files, java.util.Collections.<String>emptySet());
    }

    /**
     * Publishes [files] on every server we are logged on to, except those whose identifier is in
     * [skip] (Partage P2P: never on a less safe server).
     */
    public void offerFiles(final List<OfferedFile> files, final java.util.Set<String> skip) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (serverReady() && !skip.contains(serverConection.getIdentifier())) serverConection.offerFiles(files);
                for (final ServerConnection sc: secondaryServers) {
                    if (sc.isHandshakeCompleted() && !skip.contains(sc.getIdentifier())) sc.offerFiles(files);
                }
            }
        });
    }

    /** Runs a task on the session thread. */
    /** Closes the peer connections the filter now refuses (after a new ban). Session thread. */
    public void disconnectBlocked() {
        PeerFilter f = peerFilter;
        if (f == null) return;
        for (PeerConnection c : new ArrayList<PeerConnection>(connections)) {
            java.net.InetSocketAddress a = c.socketAddress();
            if (a != null && a.getAddress() != null && f.blocked(a.getAddress())) c.close(ErrorCode.NO_ERROR);
        }
    }

    /**
     * Local address a connection leaves from; null while it is not connected yet (nothing to
     * judge then: a connection still opening picks the new route by itself).
     */
    static InetAddress localAddressOf(Connection c) {
        try {
            if (c.socket == null || !c.socket.isConnected()) return null;
            java.net.SocketAddress a = c.socket.getLocalAddress();
            return a instanceof InetSocketAddress ? ((InetSocketAddress) a).getAddress() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** True when [c] is connected from an address the phone no longer has. */
    static boolean isStale(Connection c, java.util.Set<InetAddress> live) {
        InetAddress a = localAddressOf(c);
        return a != null && !a.isAnyLocalAddress() && !a.isLoopbackAddress() && !live.contains(a);
    }

    /**
     * The phone changed network (Wi-Fi to mobile data, another Wi-Fi): closes the server and
     * client connections that still leave from an address the phone no longer has, at once,
     * instead of waiting for their timeouts. Closed without error, so no source counts a failure
     * and every source stays known; connections from addresses still present are left alone
     * (a new IPv6 privacy address must not cut anything). [done] receives the identifiers of the
     * servers closed and the number of client connections closed. Runs on the session thread.
     */
    public void closeStaleConnections(final java.util.Set<InetAddress> live, final java.util.function.BiConsumer<List<String>, Integer> done) {
        closeStaleConnections(live, live, 0, done);
    }

    /**
     * As above, the clients judged by [clientsLive]; then (CX-66) the sources lost within the last
     * [windowMs] are called again at once (0: none). The calls still waiting for an answer left from
     * the old network: closed too, or they would hold their places for 30 s.
     */
    public void closeStaleConnections(final java.util.Set<InetAddress> live, final java.util.Set<InetAddress> clientsLive, final long windowMs, final java.util.function.BiConsumer<List<String>, Integer> done) {
        post(new Runnable() {
            @Override
            public void run() {
                List<ServerConnection> staleServers = new ArrayList<ServerConnection>();
                if (serverConection != null && isStale(serverConection, live)) staleServers.add(serverConection);
                for (ServerConnection sc : new ArrayList<ServerConnection>(secondaryServers)) {
                    if (isStale(sc, live)) staleServers.add(sc);
                }
                List<PeerConnection> staleClients = new ArrayList<PeerConnection>();
                for (PeerConnection c : new ArrayList<PeerConnection>(connections)) {
                    if (!c.isDisconnecting() && (isStale(c, clientsLive) || (windowMs > 0 && c.isConnecting()))) staleClients.add(c);
                }
                List<String> servers = new ArrayList<String>();
                for (ServerConnection sc : staleServers) servers.add(sc.getIdentifier());
                // Told before the closes: their alerts may be read by another thread right after.
                if (done != null) done.accept(servers, staleClients.size());
                for (ServerConnection sc : staleServers) sc.close(ErrorCode.NO_ERROR);
                for (PeerConnection c : staleClients) c.close(ErrorCode.NO_ERROR);
                if (windowMs <= 0) return;
                for (Transfer t : transfers.values()) t.networkChanged(Time.currentTime(), windowMs);
            }
        });
        if (windowMs <= 0) return;
        commandsNow = true;
        Selector s = selector;
        if (s != null) s.wakeup();
    }

    /** CX-66: false while the phone has no network: nobody is called then, and no source is to blame. */
    public volatile java.util.function.BooleanSupplier online = null;

    boolean hasNetwork() {
        java.util.function.BooleanSupplier o = online;
        return o == null || o.getAsBoolean();
    }

    /** Partage P2P (VP-4): no connection any more, in or out, until this session ends. */
    private volatile boolean muted = false;

    /** Closes every server and client connection and opens none again. The transfers stay, to be saved. Any thread. */
    public void mute() {
        muted = true;
        post(new Runnable() {
            @Override
            public void run() {
                if (serverConection != null) serverConection.close(ErrorCode.NO_ERROR);
                for (ServerConnection sc : new ArrayList<ServerConnection>(secondaryServers)) sc.close(ErrorCode.NO_ERROR);
                for (PeerConnection c : new ArrayList<PeerConnection>(connections)) c.close(ErrorCode.NO_ERROR);
            }
        });
        Selector s = selector;
        if (s != null) s.wakeup();
    }

    /** Open client connections, for the statistics. */
    public int connectionCount() { return connections.size(); }

    public void post(final Runnable r) {
        commands.add(r);
    }

    /** VT-E27: as {@link #post}, without waiting for the next second. Any thread. */
    void postNow(final Runnable r) {
        commands.add(r);
        Selector s = selector;
        if (s != null) s.wakeup();
    }

    void closeConnection(PeerConnection p) {
        connections.remove(p);
    }

    void openConnection(Endpoint point) throws JED2KException {
        openConnection(point, null);
    }

    void openConnection(Endpoint point, byte[] obfuscateHash) throws JED2KException {
        if (muted || blocked(point)) return;
        if (findPeerConnection(point) == null) {
            PeerConnection p = PeerConnection.make(Session.this, point, null, null);
            if (p != null) {
                if (obfuscateHash != null) p.obfuscateTo(obfuscateHash);
                connections.add(p);
                p.connect();
            } else {
                log.error("unable to open connection {}", point);
            }
        }
    }

    public void connectoTo(final String identifier
            , final InetSocketAddress address) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (muted) return;
                serverConnectionPolicy.removeConnectCandidates();

                if (serverConection != null) {
                    serverConection.close(ErrorCode.NO_ERROR);
                }

                try {
                    serverConection = ServerConnection.makeConnection(identifier
                            , address
                            , Session.this);
                    serverConection.connect();
                } catch(JED2KException e) {
                    // emit alert - connect to server failed
                    log.error("server connection failed {}", e);
                }
            }
        });
    }

    public void connectoTo(final String identifier, final String host, final int port) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (muted) return;
                try {
                    serverConnectionPolicy.removeConnectCandidates();

                    final InetSocketAddress address = new InetSocketAddress(host, port);

                    if (serverConection != null) {
                        serverConection.close(ErrorCode.NO_ERROR);
                    }

                    try {
                        serverConection = ServerConnection.makeConnection(identifier, address , Session.this);
                        serverConection.connect();
                        pushAlert(new ServerConnectionAlert(identifier));
                    } catch(JED2KException e) {
                        // emit alert - connect to server failed
                        log.error("server connection failed {}", e);
                    }
                }
                catch(Exception e) {
                    log.error("Illegal input parameters {} or {}", host, port);
                }
            }
        });
    }

    /**
     * Logs in to one more server, used for sources and callbacks only. Does nothing
     * if that server is already the primary or a secondary one.
     */
    public void connectSecondary(final String identifier, final String host, final int port) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (muted || serverConection != null && identifier.equals(serverConection.getIdentifier())) return;
                for(final ServerConnection sc: secondaryServers) {
                    if (identifier.equals(sc.getIdentifier())) return;
                }
                try {
                    final InetSocketAddress address = new InetSocketAddress(host, port);
                    if (address.isUnresolved()) {
                        log.warn("secondary server {} unresolved", host);
                        pushAlert(new ServerConectionClosed(identifier, ErrorCode.INTERNAL_ERROR));
                        return;
                    }
                    final ServerConnection sc = ServerConnection.makeConnection(identifier, address, Session.this, false);
                    secondaryServers.add(sc);
                    sc.connect();
                    pushAlert(new ServerConnectionAlert(identifier));
                } catch(Exception e) {
                    log.error("secondary server connection failed {}", e);
                    pushAlert(new ServerConectionClosed(identifier, ErrorCode.INTERNAL_ERROR));
                }
            }
        });
    }

    /** Closes a secondary server connection. */
    public void disconnectSecondary(final String identifier) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                for(final ServerConnection sc: new ArrayList<ServerConnection>(secondaryServers)) {
                    if (identifier.equals(sc.getIdentifier())) sc.close(ErrorCode.NO_ERROR);
                }
            }
        });
    }

    /** Identifiers of the secondary servers whose login is complete. */
    public synchronized List<String> getSecondaryServerIds() {
        final List<String> res = new ArrayList<String>();
        for(final ServerConnection sc: secondaryServers) {
            if (sc.isHandshakeCompleted()) res.add(sc.getIdentifier());
        }
        return res;
    }

    void onSecondaryServerClosed(final ServerConnection sc) {
        secondaryServers.remove(sc);
    }

    /**
     * disconnect from last connected server if connection exists
     */
    public void disconnectFrom() {
        commands.add(new Runnable() {
            @Override
            public void run() {
                serverConnectionPolicy.removeConnectCandidates();
                if (serverConection != null) {
                    serverConection.close(ErrorCode.NO_ERROR);
                }
            }
        });
    }

    synchronized public String getConnectedServerId() {
        if (serverConection != null && serverConection.isHandshakeCompleted()) return serverConection.getIdentifier();
        return "";
    }


    protected void onServerConnectionClosed(ServerConnection sc, BaseErrorCode ec) {
        if (settings.reconnectoToServer && ec.getCode() != ErrorCode.NO_ERROR.getCode()) {
            serverConnectionPolicy.setServerConnectionFailed(serverConection.getIdentifier()
                    , serverConection.getAddress()
                    , Time.currentTime());
        }

        serverConection = null;
        // les rappels demandés via ce serveur ne sont plus valides
        callbacks.clear();
    }

    // n'écrire au serveur qu'après la poignée de main
    private boolean serverReady() {
        return serverConection != null && serverConection.isHandshakeCompleted();
    }

    public void search(final SearchRequest value) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (serverReady()) {
                    serverConection.search(value);
                }
            }
        });
    }

    public void searchDhtKeyword(final String keyword, final long minSize, final long maxSize, final int sources, final int completeSources) {
        searchDhtKeyword(keyword, null, minSize, maxSize, sources, completeSources);
    }

    /** Kad keyword search; [expression] is sent with it so the storing nodes filter their answers. */
    public void searchDhtKeyword(final String keyword, final org.dkf.jed2k.protocol.Serializable expression, final long minSize, final long maxSize, final int sources, final int completeSources) {
        final Session s = this;
        commands.add(new Runnable() {
            @Override
            public void run() {
                DhtTracker tracker = dhtTracker.get();
                if (tracker != null && !tracker.isAborted()) {
                    try {
                        tracker.searchKeywords(keyword, expression, new DhtKeywordsCallback(s, minSize, maxSize, sources, completeSources));
                    } catch(JED2KException e) {
                        log.error("[session] unable to start search keyword {} in DHT {}", keyword, e);
                    }
                }
            }
        });
    }


    /**
     * RS-1: a search on one logged-in server, the primary one or a secondary one ([identifier]);
     * each server has its own files, its answer carries its identifier.
     */
    public void searchOn(final String identifier, final SearchRequest value, final boolean more) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                ServerConnection sc = serverByIdentifier(identifier);
                if (sc == null || !sc.isHandshakeCompleted()) return;
                if (more) sc.searchMore(); else sc.search(value);
            }
        });
    }

    private ServerConnection serverByIdentifier(final String identifier) {
        if (serverConection != null && identifier.equals(serverConection.getIdentifier())) return serverConection;
        for (final ServerConnection sc : secondaryServers) {
            if (identifier.equals(sc.getIdentifier())) return sc;
        }
        return null;
    }

    public void searchMore() {
        commands.add(new Runnable() {
            @Override
            public void run() {
                if (serverReady()) {
                    serverConection.searchMore();
                }
            }
        });
    }

    // TODO - remove only
    public void connectToPeer(final Endpoint point) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                    if (muted) return;
                    try {
                        PeerConnection pc = PeerConnection.make(Session.this, point, null, null);
                        connections.add(pc);
                        pc.connect(point.toInetSocketAddress());
                    } catch(JED2KException e) {
                        log.error("new peer connection failed {}", e);
                    }
            }
        });
    }

    public PeerConnection findPeerConnection(Endpoint endpoint) {
        for(PeerConnection p: connections) {
            if (p.hasEndpoint() && endpoint.compareTo(p.getEndpoint()) == 0) return p;
        }

        return null;
    }

    /**
     * A connection to this client that finished its Hello, whichever side opened it (VF-10):
     * by the endpoint we dialled, then by the address and listen port of its Hello (a client
     * that connected to us, a low ID one included), then by its user hash. Session thread.
     */
    public PeerConnection findLivePeer(Endpoint listen, Hash userHash) {
        if (listen != null) {
            for (PeerConnection p : connections) {
                if (!p.isClosed() && p.remote().handshake && p.hasEndpoint() && listen.compareTo(p.getEndpoint()) == 0) return p;
            }
            for (PeerConnection p : connections) {
                if (!p.isClosed() && p.remote().handshake && listen.compareTo(p.remoteListenEndpoint()) == 0) return p;
            }
        }
        if (userHash != null) {
            for (PeerConnection p : connections) {
                if (!p.isClosed() && p.remote().handshake && userHash.equals(p.remote().userHash)) return p;
            }
        }
        return null;
    }

    /** Peer connections open now, both directions (tests, diagnosis). Session thread. */
    public int peerConnectionCount() {
        return connections.size();
    }

    /**
     *
     * @param s contains configuration parameters for session
     */
    public void configureSession(final Settings s) {
    	commands.add(new Runnable() {
			@Override
			public void run() {
				settings = s;
				listen();
			}
    	});
    }

    public void pushAlert(Alert alert) {
        assert(alert != null);
        try {
            alerts.put(alert);
        }
        catch (InterruptedException e) {
            log.error("push alert interrupted {}", e);
            //throw new JED2KException(ErrorCode.INTERRUPTED);
        }
    }

    public Alert  popAlert() {
        return alerts.poll();
    }

    public long getCurrentTime() {
        return lastTick;
    }

    /**
     * create new transfer in session or return previous
     * method synchronized with session second tick method
     * @param h getHash of file(transfer)
     * @param size of file
     * @return TransferHandle with valid transfer of without
     */
    public final synchronized TransferHandle addTransfer(Hash h, long size, File file) throws JED2KException {
        Transfer t = transfers.get(h);

        if (t == null) {
            t = new Transfer(this, new AddTransferParams(h, Time.currentTimeMillis(), size, file, false));
            transfers.put(h, t);
        }

        return new TransferHandle(this, t);
    }

    /**
     * the same as previous instead of external file handler
     * @param h
     * @param size
     * @param handler
     * @return
     * @throws JED2KException
     */
    public final synchronized TransferHandle addTransfer(Hash h, long size, FileHandler handler) throws JED2KException {
        Transfer t = transfers.get(h);

        if (t == null) {
            t = new Transfer(this, new AddTransferParams(h, Time.currentTimeMillis(), size, handler, false));
            transfers.put(h, t);
        }

        return new TransferHandle(this, t);
    }

    /**
     * create new transfer in session or return previously created transfer
     * using add transfer parameters structure with or without resume data block
     * @param atp transfer parameters with or without resume data
     * @return transfer handle
     * @throws JED2KException
     */
    public final synchronized  TransferHandle addTransfer(final AddTransferParams atp) throws JED2KException {
        Transfer t = transfers.get(atp.getHash());

        if (t == null) {
            t = new Transfer(this, atp);
            transfers.put(atp.getHash(), t);
        }

        return new TransferHandle(this, t);
    }

    public final synchronized TransferHandle findTransfer(final Hash h) {
        return new TransferHandle(this, transfers.get(h));
    }

    public void removeTransfer(final Hash h, final boolean deleteFile) {
        commands.add(new Runnable() {
            @Override
            public void run() {
                    Transfer t = transfers.get(h);
                    if (t != null) {
                        t.abort(deleteFile, false); // abort transfer, but do not cancel disk tasks to avoid buffers leaking
                        transfers.remove(t.getHash());
                        pushAlert(new TransferRemovedAlert(h));
                    }
            }
        });
    }

    public final synchronized List<TransferHandle> getTransfers() {
        LinkedList<TransferHandle> handles = new LinkedList<TransferHandle>();
        for(final Transfer t: transfers.values()) {
            /*if (!t.isAborted())*/ handles.add(new TransferHandle(this, t));
        }

        return handles;
    }

    void sendSourcesRequest(final Hash h, final long size) {
        if (serverReady()) serverConection.sendFileSourcesRequest(h, size);
        for(final ServerConnection sc: secondaryServers) {
            if (sc.isHandshakeCompleted()) sc.sendFileSourcesRequest(h, size);
        }
    }

    /** RS-86: eMule's pace for the Kad source searches of files that already have sources. */
    final KadFileSearchPace kadFilePace = new KadFileSearchPace();

    /** RS-86: Kad is up (a tracker that is not closed and needs no bootstrap): searching makes sense. */
    boolean kadReady() {
        DhtTracker dht = dhtTracker != null ? dhtTracker.get() : null;
        return dht != null && !dht.isAborted() && !dht.needBootstrap();
    }

    void sendDhtSourcesRequest(final Hash h, final long size, final Transfer t) {
        if (dhtTracker != null) {
            try {
                DhtTracker dht = dhtTracker.get();
                if (dht != null) dht.searchSources(h, size, new DhtSourcesCallback(this, t));
            } catch(JED2KException e) {
                log.error("[session] dht search sources error {}", e);
            }
        }
    }

    /**
     * executes each second
     * traverse transfers list and try to connect new peers if limits not exceeded and transfer want more peers
     */
    /** Files that look for sources now (not paused, not finished). */
    int activeTransfers() {
        int n = 0;
        for (Transfer t : transfers.values()) if (!t.isPaused() && !t.isAborted() && !t.isFinished()) n++;
        return n;
    }

    /** Sources known for all files. */
    int totalSources() {
        int n = 0;
        for (Transfer t : transfers.values()) n += t.numSources();
        return n;
    }

    void rememberDropped(Hash h, List<Endpoint> eps) {
        long until = Time.currentTime() + Time.minutes(Math.max(0, settings.droppedMemoryMinutes));
        Map<Endpoint, Long> m = dropped.get(h);
        if (m == null) dropped.put(h, m = new HashMap<>());
        for (Endpoint e : eps) m.put(e, until);
    }

    /** Dropped sources of a file still kept out, with the time (ms) left before they may come back. */
    java.util.Map<Endpoint, Long> droppedFor(Hash h) {
        Map<Endpoint, Long> m = dropped.get(h);
        if (m == null) return java.util.Collections.emptyMap();
        long now = Time.currentTime();
        Map<Endpoint, Long> out = new HashMap<>();
        for (Map.Entry<Endpoint, Long> e : m.entrySet()) if (e.getValue() >= now) out.put(e.getKey(), e.getValue() - now);
        return out;
    }

    boolean wasDropped(Hash h, Endpoint ep) {
        Map<Endpoint, Long> m = dropped.get(h);
        if (m == null) return false;
        Long until = m.get(ep);
        if (until == null) return false;
        if (until < Time.currentTime()) { m.remove(ep); return false; }
        return true;
    }

    /** A connection to this client exists already (for any file, or an upload). */
    boolean hasConnectionTo(Endpoint ep) {
        if (connectedTo != null) return connectedTo.contains(ep);
        for (PeerConnection c : connections) {
            if (c.isDisconnecting()) continue;
            if (ep.equals(c.getEndpoint())) return true;
            if (!c.hasNoTransfer() || c.userHash() != null) {
                Endpoint l = c.remoteListenEndpoint();
                if (ep.equals(l)) return true;
            }
        }
        return false;
    }

    /**
     * A4AF: the file a source shared by several downloads is asked for. Forced file first, then
     * files with "A4AF auto", then the highest priority, then the rarest; a file where the source
     * has nothing we need comes last. Null when only one file knows the source.
     */
    Transfer a4afOwner(Endpoint ep) {
        Transfer best = null;
        int count = 0;
        Hash forced = a4afForced;
        for (Transfer t : transfers.values()) {
            if (t.isPaused() || t.isAborted() || t.isFinished()) continue;
            Peer p = t.findSource(ep);
            if (p == null) continue;
            count++;
            if (best == null || a4afBetter(t, p, best, best.findSource(ep), forced, settings.a4afMode)) best = t;
        }
        return count > 1 ? best : null;
    }

    private static boolean a4afBetter(Transfer a, Peer pa, Transfer b, Peer pb, Hash forced, int mode) {
        boolean ua = pa.noNeededSince == 0, ub = pb == null || pb.noNeededSince == 0;
        if (ua != ub) return ua;
        if (forced != null && (a.getHash().equals(forced) != b.getHash().equals(forced))) return a.getHash().equals(forced);
        if (a.a4afAuto != b.a4afAuto) return a.a4afAuto;
        if (mode == 0 && a.effectivePriority() != b.effectivePriority()) return a.effectivePriority() > b.effectivePriority();
        if (mode != 2 && a.numSources() != b.numSources()) return a.numSources() < b.numSources();
        return a.getHash().compareTo(b.getHash()) < 0;
    }

    /** Sends every shared source to [h] first (null: back to automatic). */
    public void forceA4af(Hash h) { a4afForced = h; }

    public Hash getA4afForced() { return a4afForced; }

    /**
     * A low ID client waits in our upload queue and its slot is free: the server it is
     * logged on (if we are on it too, with a high ID) asks it to connect to us. Session thread.
     */
    public boolean requestUploadCallback(Endpoint server, int lowId) {
        if (server == null || server.getIP() == 0 || !Utils.isLowId(lowId)) return false;
        List<ServerConnection> all = new ArrayList<>(secondaryServers);
        if (serverConection != null) all.add(0, serverConection);
        for (ServerConnection sc : all) {
            Endpoint se = sc.serverEndpoint();
            if (se != null && se.getIP() == server.getIP() && sc.isHighId()) {
                sc.sendCallbackRequest(lowId);
                return true;
            }
        }
        return false;
    }

    /**
     * TM-1: the same when nobody can connect to us either: the server introduces the two of us (hole
     * punch), whether we are logged in there or not. Session thread.
     */
    public boolean requestUploadPunch(Endpoint server, int lowId) {
        final ServerNatTHook natt = serverNatT;
        if (natt == null || server == null || server.getIP() == 0 || !Utils.isLowId(lowId) || lowId == 0) return false;
        List<ServerConnection> all = new ArrayList<>(secondaryServers);
        if (serverConection != null) all.add(0, serverConection);
        for (ServerConnection sc : all) {
            Endpoint se = sc.serverEndpoint();
            if (se != null && se.getIP() == server.getIP() && sc.isHandshakeCompleted()) {
                return sc.getClientId() != 0 && Utils.isLowId(sc.getClientId()) && natt.lowToLowUpload(sc, lowId);
            }
        }
        return natt.foreignLowId(server, lowId, null);
    }

    /** TM-1: the client [user] will connect to us, and we want [file] from it. Any thread. */
    public void expectCallback(final Hash user, final Hash file) {
        commands.add(() -> {
            if (hashCallbacks.size() >= 500) hashCallbacks.clear();
            hashCallbacks.put(user, file);
        });
    }

    /** LowID to LowID NAT traversal through servers that coordinate it; null: off. */
    public volatile ServerNatTHook serverNatT = null;
    /** eMule Qt's IPv6 extension on the server link; null: off. */
    public volatile ServerIpv6Hook serverIpv6 = null;

    private final java.util.Map<Integer, Long> serverCallbacks = new java.util.HashMap<>();
    private long serverCallbackWindow = 0;
    private int serverCallbackCount = 0;

    /**
     * A server forwards a callback request: connect, unless the address is blocked, was called
     * back less than 30 s ago, or more than 60 such calls came in the last minute (a server
     * could otherwise aim our connections at anyone). Session thread.
     */
    boolean acceptServerCallback(final Endpoint point) {
        if (point == null || point.getIP() == 0 || point.getPort() == 0 || Utils.isLowId(point.getIP())) return false;
        final long now = Time.currentTime();
        if (now - serverCallbackWindow > 60_000) {
            serverCallbackWindow = now;
            serverCallbackCount = 0;
        }
        if (++serverCallbackCount > 60) return false;
        final Long last = serverCallbacks.get(point.getIP());
        if (last != null && now - last < 30_000) return false;
        if (serverCallbacks.size() > 2048) serverCallbacks.clear();
        serverCallbacks.put(point.getIP(), now);
        return true;
    }

    /** Low ID source from an exchange while we are low ID on its server: IPv6 callback or punch. */
    boolean requestLowToLow(Endpoint server, int lowId, Hash h) {
        if ((serverNatT == null && serverIpv6 == null) || server == null || server.getIP() == 0) return false;
        List<ServerConnection> all = new ArrayList<>(secondaryServers);
        if (serverConection != null) all.add(0, serverConection);
        for (ServerConnection sc : all) {
            Endpoint se = sc.serverEndpoint();
            if (se != null && se.getIP() == server.getIP() && sc.isHandshakeCompleted()
                    && sc.getClientId() != 0 && Utils.isLowId(sc.getClientId())) {
                return sc.lowToLow(lowId, h);
            }
        }
        // TM-1: on another server, which may introduce us all the same
        final ServerNatTHook natt = serverNatT;
        return natt != null && natt.foreignLowId(server, lowId, h);
    }

    /** Low ID source from an exchange: a callback through its server, if we are on it with a high ID. */
    boolean requestCallback(Endpoint server, int lowId, Hash h) {
        if (server == null || server.getIP() == 0 || callbacks.containsKey(lowId)) return false;
        List<ServerConnection> all = new ArrayList<>(secondaryServers);
        if (serverConection != null) all.add(0, serverConection);
        for (ServerConnection sc : all) {
            Endpoint se = sc.serverEndpoint();
            if (se != null && se.getIP() == server.getIP() && sc.isHighId()) {
                sc.sendCallbackRequest(lowId);
                callbacks.put(lowId, h);
                return true;
            }
        }
        return false;
    }

    /** VT-E24: when the contacts of the last {@link #CONTACT_WINDOW} ms were started, oldest first. */
    private final java.util.ArrayDeque<Long> contactTimes = new java.util.ArrayDeque<>();
    /** eMule counts its new connections over five seconds (MaxConperFive), and so does the app's setting. */
    static final long CONTACT_WINDOW = 5000;
    /** VT-E7: how long a first contact, then a later one, keeps its place while sources never tried wait for one. */
    static final long FIRST_TRY_KEPT = 4000;
    static final long LATER_TRY_KEPT = 10_000;
    /** VT-E27: between two turns of contacts within a second. */
    static final long CONTACTS_EVERY = 200;
    private long lastContacts = 0;
    /** Sources came, or some wait for a place among the contacts being opened. */
    boolean contactsWaiting = false;

    /** VT-E24: contacts that may start now: as many as the pace allows in five seconds, at once if none was. */
    private int contactsAllowed(long now) {
        while (!contactTimes.isEmpty() && now - contactTimes.peekFirst() >= CONTACT_WINDOW) contactTimes.pollFirst();
        return (int) Math.max(0, settings.maxConnectionsPerSecond * CONTACT_WINDOW / 1000 - contactTimes.size());
    }

    /**
     * VT-E7: a source that does not answer held its place for 30 s, and a hundred of them kept every good one
     * waiting. When all places are taken and sources never tried wait, the oldest contacts give theirs: after
     * 4 s for a first contact (three tries of TCP), 10 s later on. They are tried again in their turn, and with
     * the whole delay when nobody waits. Through a proxy, which answers for them late, nothing changes, and
     * a user who allows more than 30 s for an answer has these delays longer in proportion.
     */
    private int givePlaces(int wanted) {
        if (proxy != null) return 0;
        long now = Time.currentTime();
        long patience = Math.max(30, settings.connectTimeout);
        List<PeerConnection> old = new ArrayList<PeerConnection>();
        for (PeerConnection c : connections) {
            if (!c.isConnecting() || c.isDisconnecting() || c.getPeer() == null) continue;
            long kept = (c.getPeer().getFailCount() == 0 ? FIRST_TRY_KEPT : LATER_TRY_KEPT) * patience / 30;
            if (now - c.lastReceive >= kept) old.add(c);
        }
        if (old.isEmpty()) return 0;
        // counted only now, and no further than needed: it looks at every source
        wanted = Math.min(wanted, neverTried(Math.min(wanted, old.size())));
        Collections.sort(old, new Comparator<PeerConnection>() {
            @Override
            public int compare(PeerConnection a, PeerConnection b) { return Long.compare(a.lastReceive, b.lastReceive); }
        });
        int given = Math.min(wanted, old.size());
        for (int i = 0; i < given; i++) old.get(i).close(ErrorCode.CONNECTION_TIMEOUT);
        return given;
    }

    /** Sources never tried, of the files that may open contacts; counted up to [enough]. */
    private int neverTried(int enough) {
        int n = 0;
        for (Transfer t : transfers.values()) {
            if (n >= enough) break;
            if (!t.isPaused() && !t.isFinished()) n += t.neverTried(enough - n);
        }
        return n;
    }

    /** Addresses we have a connection with, during a turn of contacts: each candidate looked at every connection. */
    private Set<Endpoint> connectedTo = null;

    /** A connection was opened in this turn. */
    void nowConnectedTo(Endpoint ep) { if (connectedTo != null) connectedTo.add(ep); }

    private Set<Endpoint> connectedEndpoints() {
        Set<Endpoint> res = new java.util.HashSet<Endpoint>();
        for (PeerConnection c : connections) {
            if (c.isDisconnecting()) continue;
            if (c.getEndpoint() != null) res.add(c.getEndpoint());
            if (!c.hasNoTransfer() || c.userHash() != null) res.add(c.remoteListenEndpoint());
        }
        return res;
    }

    /** The file that goes first changes at every turn: with one place to give at a time, the same took them all. */
    private int contactTurn = 0;

    void connectNewPeers() {
        try {
            openContacts();
        } finally {
            connectedTo = null;
        }
    }

    private void openContacts() {
        contactsWaiting = false;
        lastContacts = Time.currentTime();
        if (muted) return;
        int stepsSinceLastConnect = 0;
        int maxConnectionsPerSecond = contactsAllowed(lastContacts);
        if (maxConnectionsPerSecond == 0) return;
        int numTransfers = transfers.size();
        boolean enumerateCandidates = true;

        int halfOpen = 0;
        for (PeerConnection c : connections) if (c.isConnecting()) halfOpen++;
        int given = 0;
        if (halfOpen > 0 && (halfOpen >= settings.maxHalfOpen || connections.size() >= settings.sessionConnectionsLimit)) {
            given = givePlaces(maxConnectionsPerSecond);
            halfOpen -= given;
        }
        if (numTransfers > 0 && connections.size() < settings.sessionConnectionsLimit && halfOpen < settings.maxHalfOpen) {
            //log.finest("connectNewPeers with transfers count " + numTransfers);
            // high priority files get the connections first (eMule's download priority)
            connectedTo = connectedEndpoints();
            List<Transfer> ordered = new ArrayList<Transfer>(transfers.values());
            Collections.rotate(ordered, contactTurn++);
            if (given > 0) {
                // places given for sources never tried: not for another file's second tries
                for (Iterator<Transfer> i = ordered.iterator(); i.hasNext(); ) if (i.next().neverTried(1) == 0) i.remove();
            }
            Collections.sort(ordered, new Comparator<Transfer>() {
                @Override
                public int compare(Transfer a, Transfer b) { return Integer.compare(b.effectivePriority(), a.effectivePriority()); }
            });
            while (enumerateCandidates) {
                for (Transfer t : ordered) {
                    if (connections.size() >= settings.sessionConnectionsLimit) { enumerateCandidates = false; break; }

                    if (t.wantMorePeers()) {
                        try {
                            if (t.tryConnectPeer(Time.currentTime())) {
                                --maxConnectionsPerSecond;
                                contactTimes.addLast(lastContacts);
                                if (++halfOpen >= settings.maxHalfOpen) { contactsWaiting = true; enumerateCandidates = false; break; }
                                stepsSinceLastConnect = 0;
                            }
                        } catch (JED2KException e) {
                            log.error("exception on connect new peer {}", e);
                        }
                    }

                    ++stepsSinceLastConnect;

                    // if we have gone two whole loops without
                    // handing out a single connection, break
                    if (stepsSinceLastConnect > numTransfers*2) {
                        enumerateCandidates = false;
                        break;
                    }

                    // if we should not make any more connections
                    // attempts this tick, abort
                    if (maxConnectionsPerSecond == 0) {
                        enumerateCandidates = false;
                        break;
                    }
                }

                // must not happen :) but still
                if (ordered.isEmpty()) break;
            }
        }
    }

    /**
     * allocate new fixed size byte buffer from session's buffer pool
     * @return byte buffer from common session buffer pool
     */
    public ByteBuffer allocatePoolBuffer() throws JED2KException {
        try {
            return bufferPool.allocate();
        } catch (JED2KException e) {
            if (e.getErrorCode() == ErrorCode.NO_MEMORY && bufferPool.getAllocatedBuffersCount() < bufferPool.getMaxBuffersCount()) memoryIsShort();
            throw e;
        }
    }

    /** VT-E4: no memory for one more buffer, though the settings allow it: go on with those we have. */
    private void memoryIsShort() {
        bufferPool.outOfMemory(Time.currentTime());
        log.warn("memory is short: {}", bufferPool);
        heldBlocks.setMax(bufferPool.getMaxBuffersCount() / 2);
        // blocks kept out of order could hold every buffer left, waiting for one that has none to come in
        if (heldBlocks.tooMany()) {
            for (Transfer t : transfers.values()) if (!t.isFinished() && !t.isAborted()) submitDiskTask(new org.dkf.jed2k.disk.AsyncGiveBack(t));
        }
    }

    /** The buffers and their state (tests and diagnostic). */
    public BufferPool buffers() { return bufferPool; }

    /** A buffer is free for one more block. */
    boolean hasPoolBuffer() {
        return bufferPool.available(Time.currentTime());
    }

    /**
     * sometimes we need to skip some data received from peer
     * skip data buffer is one shared data buffer for all connections
     * @return byte buffer
     */
    ByteBuffer allocateSkipDataBufer() {
        if (skipDataBuffer == null) {
            skipDataBuffer = ByteBuffer.allocate(Constants.BLOCK_SIZE_INT);
        }

        return skipDataBuffer.duplicate();
    }

    Pool<ByteBuffer> getBufferPool() {
        return bufferPool;
    }

    /**
     * provide one per session temporary buffer for inflate z data
     * @return common z buffer for decompress compressed data
     */
    byte[] allocateTemporaryInflateBuffer() {
        zBufferLastAllocatedTime = Time.currentTime();
        if (zBuffer == null) zBuffer = new byte[Constants.BLOCK_SIZE_INT];
        return zBuffer;
    }

    private java.util.zip.Inflater inflater = null;

    /** The same one for every compressed block (session thread): its native memory is not taken again each time. */
    java.util.zip.Inflater inflater() {
        if (inflater == null) inflater = new java.util.zip.Inflater();
        inflater.reset();
        return inflater;
    }

    /**
     * execute async disk operation
     * @param task special task
     * @return future
     */
    public void submitDiskTask(TransferCallable<AsyncOperationResult> task) {
        assert task.getTransfer() != null;
        // VT-E1: the session wakes up as soon as the task is done. Its result (and its buffer) used to
        // wait for the next second, which held all of eMule to one pool of buffers per second.
        FutureTask<AsyncOperationResult> f = new FutureTask<AsyncOperationResult>(task) {
            @Override
            protected void done() {
                Selector s = selector;
                if (s != null) s.wakeup();
            }
        };
        diskIOService.execute(f);
        aioFutures.add(f);
        aioOrigins.add(task.getTransfer());
        assert aioFutures.size() == aioOrigins.size();
    }

    public void removeDiskTask(final Transfer t) {
        assert aioFutures.size() == aioOrigins.size();

        Iterator<Transfer> trItr = aioOrigins.iterator();
        Iterator<Future<AsyncOperationResult>> fItr = aioFutures.iterator();
        while(trItr.hasNext()) {
            Future<AsyncOperationResult> future = fItr.next();
            Transfer tran = trItr.next();

            if (tran == t) {
                future.cancel(false);
                trItr.remove();
                fItr.remove();
            }
        }
    }

    private synchronized void completeDiskTasks() {
        if (!aioFutures.isEmpty()) processDiskTasks();
    }

    private void processDiskTasks() {
        assert aioOrigins.size() == aioFutures.size();

        while(!aioFutures.isEmpty()) {
            Future<AsyncOperationResult> res = aioFutures.peek();
            if (!res.isDone()) break;
            res = aioFutures.poll();
            Transfer t = aioOrigins.poll();

            try {
                res.get().onCompleted();
            } catch (InterruptedException e) {
                log.warn("second tick aio InterruptedException {}", e);
            } catch (ExecutionException e) {
                log.warn("second tick aio ExecutionException {}", e);
            } catch(Exception e) {
                log.error("general error on processing async operation result {}", e);
            }
        }

        assert aioFutures.size() == aioOrigins.size();
    }

    @Override
    public String toString() {
        return "Session";
    }

    public Hash getUserAgent() { return settings.userAgent; }
    public int getClientId() { return clientId; }

    /** Live settings (the fields are read at each use; change them under the session lock). */
    public Settings getSettings() { return settings; }

    /** Applies [f] to the settings under the session lock. */
    public synchronized void configure(java.util.function.Consumer<Settings> f) { f.accept(settings); }
    public int getListenPort() { return settings.listenPort; }

    /**
     * TCP port given to the server, to Kad callbacks and to other clients (CX-36): the public port the
     * router forwards to {@link #getListenPort()} when it chose another one (NAT-PMP, PCP, or a UPnP
     * conflict with another device), else the listening port itself. 0 = the listening port.
     */
    private volatile int advertisedPort = 0;

    public int getAdvertisedPort() { final int a = advertisedPort; return a > 0 ? a : settings.listenPort; }

    public void setAdvertisedPort(final int port) { advertisedPort = (port > 0 && port <= 0xFFFF) ? port : 0; }

    /** eMule connect options: bit 0 crypt supported, 1 requested, 2 required. */
    public int connectOptions() {
        int m = obfuscationMode, o = 0;
        if (m >= 1) o |= 0x01;
        if (m >= 2) o |= 0x02;
        if (m >= 3) o |= 0x04;
        return o;
    }
    public String getClientName() { return settings.clientName; }
    public String getModName() { return settings.modName; }
    public int getAppVersion() { return settings.version; }
    public int getCompressionVersion() { return settings.compressionVersion; }
    public int getModMajorVersion() { return settings.modMajor; }
    public int getModMinorVersion() { return settings.modMinor; }
    public int getModBuildVersion() { return settings.modBuild; }

    /**
     * thread safe
     * @return status of session
     */
    public final boolean isFinished() {
        return finished.get();
    }

    /**
     * stop main session cycle
     * guarantees all previous commands were completed
     */
    public void abort() {
        commands.add(new Runnable() {
            @Override
            public void run() {
                aborted = true;
            }
        });
    }

    /**
     * save resume data on all transfers needs to save resume data
     */
    public void saveResumeData() {
        commands.add(new Runnable() {
            @Override
            public void run() {
                for(final Transfer t: transfers.values()) {
                    if (t.isNeedSaveResumeData()) {
                        try {
                            AddTransferParams atp = new AddTransferParams(t.getHash(), t.getCreateTime(), t.size(), t.getFile(), t.isPaused());
                            atp.resumeData.setData(t.resumeData());
                            pushAlert(new TransferResumeDataAlert(t.getHash(), atp));
                        } catch(JED2KException e) {
                            log.error("prepare resume data for {} failed {}", t.getHash(), e);
                        }
                    }
                }
            }
        });
    }

    synchronized  public Pair<Long, Long> getDownloadUploadRate() {
        long dr = accumulator.downloadRate();
        long ur = accumulator.uploadRate();
        return Pair.make(dr, ur);
    }

    /**
     * Adds known sources (from an ed2k link, a saved source list…) to a transfer.
     * Port mapping lives outside the engine now (see fr.lillite.partage.core.net.PortMapper).
     */
    /** One source whose user hash is known (obfuscation keys on it). */
    public void addPeer(final Hash h, final Endpoint ep, final byte sourceFlag, final byte[] userHash, final int cryptOptions) {
        postNow(() -> {
            Transfer t = transfers.get(h);
            if (t == null) return;
            try {
                t.addSource(ep, sourceFlag, userHash, cryptOptions);
            } catch (JED2KException e) {
                log.debug("[session] source {} not added: {}", ep, e);
            }
        });
    }

    public void addPeers(final Hash h, final List<Endpoint> points, final byte sourceFlag) {
        postNow(new Runnable() {
            @Override
            public void run() {
                Transfer t = transfers.get(h);
                if (t == null) return;
                for (Endpoint ep : points) {
                    try {
                        t.addPeer(ep, sourceFlag);
                    } catch (JED2KException e) {
                        log.debug("[session] source {} not added: {}", ep, e);
                    }
                }
            }
        });
    }

    /**
     * debug only method to run search source from external process
     * @param h getHash of file
     * @param size size of file
     */
    public synchronized void dhtDebugSearch(final Hash h, long size) {
        try {
            DhtTracker tracker = dhtTracker.get();
            if (tracker != null) {
                tracker.searchSources(h, size, new DhtDebugCallback());
            } else {
                log.warn("[session] DHT is not running, but search sources requested");
            }
        } catch(JED2KException e) {
            log.error("[session] unable to start debug search {}", e);
        }
    }

    /**
     * add or remove DHT tracker from session
     * @param tracker external DHT tracker object or null
     */
    public synchronized void setDhtTracker(final DhtTracker tracker) {
        dhtTracker = new WeakReference<DhtTracker>(tracker);
        // client UDP (reasks) arrives on the Kad socket, which is our announced UDP port
        if (tracker != null) tracker.clientUdpHandler = this::onClientUdp;
    }

    /** OP_REASKFILEPING and its answers, from the Kad thread: handled on the session thread. */
    private boolean onClientUdp(final byte opcode, final byte[] payload, final java.net.InetSocketAddress from) {
        if (opcode < QueuedSources.OP_REASKFILEPING || opcode > QueuedSources.OP_QUEUEFULL) return false;
        if (blocked(Endpoint.fromInet(from))) return true;
        post(() -> {
            if (opcode == QueuedSources.OP_REASKFILEPING) {
                UploadHandler u = uploadHandler;
                if (u != null) u.onUdpReask(this, from, payload);
            } else {
                queued.onUdp(opcode, payload, from);
            }
        });
        return true;
    }

    /** Can other clients connect to us: a high ID on a server, or Kad says our TCP port is open. */
    public boolean isReachable() {
        if (clientId != 0 && !Utils.isLowId(clientId)) return true;
        for (ServerConnection sc : new ArrayList<ServerConnection>(secondaryServers)) {
            if (sc.getClientId() != 0 && !Utils.isLowId(sc.getClientId())) return true;
        }
        DhtTracker t = dhtTracker.get();
        return t != null && !t.isFirewalled();
    }

    public synchronized DhtTracker getDhtTracker() {
        return dhtTracker.get();
    }
}

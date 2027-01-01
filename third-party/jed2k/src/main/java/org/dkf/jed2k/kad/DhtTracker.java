package org.dkf.jed2k.kad;

import org.dkf.jed2k.Pair;
import org.dkf.jed2k.Time;
import org.dkf.jed2k.Utils;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.hash.MD4;
import org.dkf.jed2k.protocol.*;
import org.dkf.jed2k.protocol.PacketCombiner;
import org.dkf.jed2k.protocol.kad.*;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Created by inkpot on 21.11.2016.
 */
public class DhtTracker extends Thread {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(DhtTracker.class);
    private NodeImpl node;
    private ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<Runnable>();
    private Selector selector = null;
    private volatile DatagramChannel channel = null;
    private SelectionKey key = null;
    private int listenPort;
    private volatile boolean aborted = false;
    private long lastTick = Time.currentTimeHiRes();
    private ByteBuffer incomingBuffer = null;
    private ByteBuffer outgoingBuffer = null;
    private LinkedList<Serializable> outgoingOrder = null;
    private LinkedList<InetSocketAddress> outgoingAddresses = null;
    /** RS-44: per queued packet, its obfuscation: null (plain) or {receiver's Kad ID on the wire or null, receiver key}. */
    private LinkedList<Object[]> outgoingCrypt = null;
    private PacketCombiner combiner = null;
    private PacketHeader incomingHeader = null;
    private int localAddress = 0;

    private static int OUTPUT_BUFFER_LIMIT = 8128;
    /** eMule's client UDP receive buffer (CClientUDPSocket::OnReceive): room for 8128 bytes plus Kad obfuscation. */
    private static int INPUT_BUFFER_LIMIT = 8192;

    /** Local address to bind to (a VPN's), null for any. Set before start. */
    public volatile InetAddress bindAddress = null;
    /** Buddy and callback packets go there (the application owns the TCP side). */
    public volatile KadBuddyListener buddyListener = null;

    // ---- RS-44: Kad version and UDP verify keys (eMule 0.49a+) ----

    private volatile byte kadVersion = org.dkf.jed2k.protocol.kad.PacketCombiner.KADEMLIA_VERSION;
    private volatile int udpKeySecret = 0;
    private final java.util.Random cryptRandom = new java.security.SecureRandom();
    /** Sender keys other nodes gave us, per IP (Endpoint order): {key, our external IP when received}. */
    private final java.util.Map<Integer, int[]> theirKeys = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<Integer, int[]>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<Integer, int[]> e) { return size() > 20_000; }
            });
    /** Obfuscated packets: {received keyed with our Kad ID, with our verify key, sent obfuscated}. */
    private final java.util.concurrent.atomic.AtomicLongArray obfuscated = new java.util.concurrent.atomic.AtomicLongArray(3);

    /** RS-44 diagnosis: {Kad packets received keyed with our Kad ID, with our verify key, Kad packets sent obfuscated}. */
    public long[] getObfuscationCounts() {
        return new long[]{obfuscated.get(0), obfuscated.get(1), obfuscated.get(2)};
    }

    /** The packet being dispatched (tracker thread): its source and its verify keys. */
    private InetSocketAddress currentFrom = null;
    private int currentSenderKey = 0;
    private boolean currentValidReceiverKey = false;

    /**
     * The Kad version we announce (hellos, bootstrap answers, the TCP hello's misc options 2):
     * {@link org.dkf.jed2k.protocol.kad.PacketCombiner#KADEMLIA_VERSION} with every duty it implies,
     * or {@link org.dkf.jed2k.protocol.kad.PacketCombiner#KADEMLIA_VERSION_LEGACY} (0x05): the old
     * behaviour, all plain, no keys. Set before start.
     */
    public void setKadVersion(byte version) { kadVersion = version; }

    public byte getKadVersion() { return kadVersion; }

    /** The 0x05 fallback: no obfuscation of ours, no verify keys, no TCP Kad opcodes, no AICH. */
    public boolean isLegacyKad() { return (kadVersion & 0xFF) < org.dkf.jed2k.protocol.kad.PacketCombiner.KADEMLIA_VERSION6_49aBETA; }

    /**
     * Our persistent secret for the UDP verify keys (eMule's KadUDPKey in preferences.ini): kept
     * with the Kad state so the key we give each IP stays the same across restarts (eMule refuses an
     * update of our contact with another key). Set before start; 0 draws a new one.
     */
    public void setUdpKeySecret(int secret) { udpKeySecret = secret; }

    public int getUdpKeySecret() {
        int s = udpKeySecret;
        if (s == 0) {
            synchronized (cryptRandom) {
                s = udpKeySecret;
                while (s == 0) s = cryptRandom.nextInt();
                udpKeySecret = s;
            }
        }
        return s;
    }

    /** Our verify key for [ip] (Endpoint order), as eMule's CPrefs::GetUDPVerifyKey but HMAC-SHA-256 ([UdpObfuscation#verifyKey]). */
    public int ourVerifyKey(int ip) {
        return org.dkf.jed2k.crypt.UdpObfuscation.verifyKey(getUdpKeySecret(), ip);
    }

    /**
     * The sender key [ip] gave us, as eMule's CKadUDPKey::GetKeyValue: 0 when none, or when our
     * external IP now is not the one we had when we got it (known or not, 0 included).
     */
    int theirKey(int ip) {
        int[] k = theirKeys.get(ip);
        if (k == null) return 0;
        return k[1] == node.getFirewall().getExternalIp() ? k[0] : 0;
    }

    /**
     * Keeps the sender key a packet from [ip] carried, by eMule's rule for a contact's UDP key
     * (CRoutingZone::Add): a key we hold (valid for our current IP) is only replaced by a packet
     * that proves the IP (it carries the verify key we gave it); otherwise a packet may store a key
     * only where we hold none, so a spoofed packet cannot take a victim's key over.
     */
    void keepSenderKey(int ip, int senderKey, boolean validReceiverKey) {
        if (ip == 0 || senderKey == 0) return;
        final int held = theirKey(ip);
        if (held != 0 && held != senderKey && !validReceiverKey) {
            log.debug("[tracker] sender key change from {} without our verify key, kept the old one", ip);
            return;
        }
        theirKeys.put(ip, new int[]{senderKey, node.getFirewall().getExternalIp()});
    }

    /** The packet being dispatched came with this sender key (0: plain or none). */
    int currentSenderKey() { return currentSenderKey; }

    /** The packet being dispatched carried the verify key we gave its IP: the IP is proved. */
    boolean currentValidReceiverKey() { return currentValidReceiverKey; }

    private static int ipOf(final InetSocketAddress a) {
        return a != null && a.getAddress() instanceof java.net.Inet4Address ? Endpoint.fromInet(a).getIP() : 0;
    }

    private byte[] ourIdWire() {
        try {
            ByteBuffer idWire = ByteBuffer.allocate(16);
            node.getSelf().put(idWire);
            return idWire.array();
        } catch (JED2KException e) {
            return null;
        }
    }

    private static byte[] idWire(final KadId id) {
        if (id == null || id.isAllZeros()) return null;
        try {
            ByteBuffer b = ByteBuffer.allocate(16);
            id.put(b);
            return b.array();
        } catch (JED2KException e) {
            return null;
        }
    }

    /**
     * An obfuscated packet: the client form (our user hash) or the two Kad forms (our Kad ID,
     * the verify key we gave the sender), tried in eMule's order, the marker bits first
     * (DecryptReceivedClient). Null when none fits; for Kad, [keys] gets the verify keys.
     */
    private byte[] decryptIncoming(final byte[] raw, final InetSocketAddress address, final org.dkf.jed2k.crypt.UdpObfuscation.KadPlain[] keys) {
        int ip = ipOf(address);
        int start = (raw[0] & 0x01) != 0 ? 1 : (raw[0] & 0x02);
        for (int t = 0; t < 3; t++) {
            switch ((start + t) % 3) {
                case 0: {
                    org.dkf.jed2k.crypt.UdpObfuscation.KadPlain k = org.dkf.jed2k.crypt.UdpObfuscation.decryptKadKeys(raw, raw.length, ourIdWire());
                    if (k != null) { keys[0] = k; return k.packet; }
                    break;
                }
                case 1: {
                    byte[] plain = decryptClientFrom(raw, node.getClientHash(), address);
                    if (plain != null) return plain;
                    break;
                }
                default: {
                    if (ip == 0) break;
                    org.dkf.jed2k.crypt.UdpObfuscation.KadPlain k = org.dkf.jed2k.crypt.UdpObfuscation.decryptKadVerifyKeyKeys(raw, raw.length, ourVerifyKey(ip));
                    if (k != null) { keys[0] = k; return k.packet; }
                    break;
                }
            }
        }
        return null;
    }

    public DhtTracker(int listenPort
            , final KadId id
            , final InetSocketAddress storagePoint) {
        assert listenPort > 0 && listenPort <= 65535;
        this.listenPort = listenPort;
        this.node = new NodeImpl(this, id, listenPort, storagePoint);
    }

    @Override
    public void run() {
        // TODO - remove this incorrect code for obtain our address since it won't work on more than one interfaces
        String host = "";
        try {
            host = InetAddress.getLocalHost().getHostAddress();
            localAddress = Utils.string2Ip(host);
        }
        catch (UnknownHostException e) {
            log.error("[tracker] unknown host exception");
        }
        catch(JED2KException e) {
            log.error("[tracker] unable to parse host {} {}", host, e);
        }

        log.debug("[tracker] local host {}", Utils.ip2String(localAddress));
        node.setAddress(localAddress);

        try {
            InetSocketAddress addr = bindAddress != null ? new InetSocketAddress(bindAddress, listenPort) : new InetSocketAddress(listenPort);
            log.debug("[tracker] starting {}", addr.getAddress().getHostAddress());
            selector = Selector.open();
            channel = DatagramChannel.open();
            channel.socket().bind(addr);
            channel.configureBlocking(false);
            key = channel.register(selector, SelectionKey.OP_READ);
            incomingBuffer = ByteBuffer.allocate(INPUT_BUFFER_LIMIT);
            outgoingBuffer = ByteBuffer.allocate(OUTPUT_BUFFER_LIMIT);
            incomingBuffer.order(ByteOrder.LITTLE_ENDIAN);
            outgoingBuffer.order(ByteOrder.LITTLE_ENDIAN);
            outgoingOrder = new LinkedList<>();
            outgoingAddresses = new LinkedList<>();
            outgoingCrypt = new LinkedList<>();
            combiner = new org.dkf.jed2k.protocol.kad.PacketCombiner();
            incomingHeader = new KadPacketHeader();

            while (!aborted && !interrupted()) {
                int channelCount = selector.select(1000);
                if (aborted) break; // no last round: its packets would still go out
                // TODO - do not update global time here when we work in main session scope
                Time.updateCachedTime();
                tick(channelCount);
            }
        } catch (IOException e) {
            log.error("[tracker] I/O exception on DHT starting {}", e);
        } catch (Throwable e) {
            // an Error (assertion, stack overflow…) must not end Kad silently
            log.error("[tracker] unexpected error", e);
        }
        finally {
            log.debug("[tracker] stopping");

            try {
                if (channel != null) channel.close();
            } catch(IOException e) {
                log.error("[tracker] datagram channel close error {}", e);
            }

            try {
                if (selector != null) selector.close();
            } catch(IOException e) {
                log.error("[tracker] selector close exception {}", e);
            }

            node.abort();
            probes.shutdownNow();

            log.debug("[tracker] tracker finished");
        }
    }

    synchronized private void tick(int channelCount) {
        if (channelCount != 0) {
            assert selector != null;
            Set<SelectionKey> selectedKeys = selector.selectedKeys();
            Iterator<SelectionKey> keyIterator = selectedKeys.iterator();

            while (keyIterator.hasNext()) {
                SelectionKey key = keyIterator.next();

                if (key.isValid()) {
                    if (key.isReadable()) {
                        onReadable();
                    } else if (key.isWritable()) {
                        onWriteable();
                    }
                }

                keyIterator.remove();
            }
        }

        // process user's command every second
        long tickIntervalMs = Time.currentTime() - lastTick;
        if (tickIntervalMs >= 1000) {
            // set first: a failing round is not tried again before its second
            lastTick = Time.currentTime();
            guarded(node::tick);
            Runnable r = commands.poll();
            while(r != null) {
                guarded(r);
                r = commands.poll();
            }
        }
    }

    private long lastFailureLog = 0;

    /**
     * One round of the node, or one command (some come from strangers' packets): its failure is
     * logged (once a minute at most) and Kad goes on, instead of stopping until the next start.
     */
    private void guarded(final Runnable work) {
        try {
            work.run();
        } catch (Exception | AssertionError | StackOverflowError e) {
            final long now = Time.currentTimeHiRes();
            if (lastFailureLog == 0 || now - lastFailureLog >= 60_000) {
                lastFailureLog = now;
                log.error("[tracker] unexpected error in a Kad round, Kad goes on", e);
            }
        }
    }

    /**
     * The most a Kad packet of ours may hold before obfuscation: our buffer, less the 16 bytes
     * obfuscation adds (unless {@link #isLegacyKad()}: never obfuscated), so the datagram stays
     * within what we (8192) and eMule receive.
     */
    public int getOutputBufferLimit() {
        return isLegacyKad() ? OUTPUT_BUFFER_LIMIT : OUTPUT_BUFFER_LIMIT - org.dkf.jed2k.crypt.UdpObfuscation.KAD_OVERHEAD;
    }

    public int getInputBufferLimit() {
        return INPUT_BUFFER_LIMIT;
    }

    /**
     * Addresses a sender that does not know its public address keys its client UDP with: eMule's
     * GetPublicIP falls back to 0.0.0.0, aMule's to its host name's address (m_localip): 127.0.0.1,
     * or 127.0.1.1 where the host name is mapped as Debian and Ubuntu do in /etc/hosts (#127).
     */
    private static final byte[][] FALLBACK_IPS = { new byte[4], { 127, 0, 0, 1 }, { 127, 0, 1, 1 } };

    /**
     * An obfuscated client UDP packet from [from], decrypted with our user hash [ours]; null when
     * no candidate key fits. The key holds the address the sender believes it has: the one it
     * sends from, else one of {@link #FALLBACK_IPS}, else (a sender on our machine or network)
     * one of this machine's addresses.
     */
    public static byte[] decryptClientFrom(final byte[] raw, final Hash ours, final InetSocketAddress from) {
        if (ours == null || from == null || from.getAddress() == null) return null;
        byte[] plain = org.dkf.jed2k.crypt.UdpObfuscation.decryptClient(raw, raw.length, ours.getValue(), from.getAddress().getAddress());
        for (int i = 0; plain == null && i < FALLBACK_IPS.length; i++) {
            plain = org.dkf.jed2k.crypt.UdpObfuscation.decryptClient(raw, raw.length, ours.getValue(), FALLBACK_IPS[i]);
        }
        if (plain == null && (from.getAddress().isSiteLocalAddress() || from.getAddress().isLoopbackAddress())) {
            byte[][] local = localIps();
            for (int i = 0; plain == null && i < local.length; i++) {
                plain = org.dkf.jed2k.crypt.UdpObfuscation.decryptClient(raw, raw.length, ours.getValue(), local[i]);
            }
        }
        return plain;
    }
    /**
     * This machine's own IPv4 addresses: an aMule on the same machine or network without a
     * public address keys with its host name's address (m_localip), not the one it sends from.
     */
    private static volatile byte[][] localIps;
    private static byte[][] localIps() {
        byte[][] l = localIps;
        if (l != null) return l;
        java.util.List<byte[]> out = new java.util.ArrayList<>();
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) out.add(a.getAddress());
                }
            }
        } catch (Exception ignored) {
            // no interface list: the fixed fallbacks only
        }
        l = out.toArray(new byte[0][]);
        localIps = l;
        return l;
    }

    private void onReadable() {
        try {
            assert incomingBuffer.remaining() == incomingBuffer.capacity();
            InetSocketAddress address = (InetSocketAddress) channel.receive(incomingBuffer);
            log.debug("[tracker] receive {} bytes from {}", incomingBuffer.capacity() - incomingBuffer.remaining(), address);
            incomingBuffer.flip();
            final KadGuard guard = node.getGuard();
            if (!guard.acceptFrom(address)) return;
            currentFrom = address;
            currentSenderKey = 0;
            currentValidReceiverKey = false;
            if (incomingBuffer.hasRemaining() && org.dkf.jed2k.crypt.UdpObfuscation.maybeEncrypted(incomingBuffer.get(incomingBuffer.position()))) {
                // an obfuscated packet: client UDP (eMule's answers to clients that support it) or Kad,
                // keyed with our Kad ID (the one in our hello) or with the verify key we gave the sender
                byte[] raw = new byte[incomingBuffer.remaining()];
                incomingBuffer.get(raw);
                final ServerDatagramHandler sh = serverDatagramHandler;
                if (sh != null && sh.onServerDatagram(raw, address)) return;
                org.dkf.jed2k.crypt.UdpObfuscation.KadPlain[] keys = new org.dkf.jed2k.crypt.UdpObfuscation.KadPlain[1];
                byte[] plain = decryptIncoming(raw, address, keys);
                if (plain == null) {
                    log.debug("[tracker] undecodable packet from {} hash {} raw {}", address, node.getClientHash(), org.dkf.jed2k.Utils.byte2String(raw));
                    return;
                }
                if (keys[0] != null) {
                    obfuscated.incrementAndGet(keys[0].byReceiverKey ? 1 : 0);
                    int ip = ipOf(address);
                    currentSenderKey = keys[0].senderKey;
                    currentValidReceiverKey = ip != 0 && keys[0].receiverKey != 0 && keys[0].receiverKey == ourVerifyKey(ip);
                    keepSenderKey(ip, keys[0].senderKey, currentValidReceiverKey);
                }
                incomingBuffer.clear();
                incomingBuffer.put(plain);
                incomingBuffer.flip();
            }
            // eMuleAI NAT traversal frames (uTP, capabilities, key): bulk data, no request limit.
            // Read before the header: frame type 0x00 (uTP) is the header's "undefined" opcode.
            if (incomingBuffer.remaining() >= 2 && incomingBuffer.get(incomingBuffer.position()) == (byte) 0xB2) {
                byte frame = incomingBuffer.get(incomingBuffer.position() + 1);
                incomingBuffer.position(incomingBuffer.position() + 2);
                NatFrameHandler nh = natFrameHandler;
                if (nh != null) {
                    byte[] payload = new byte[incomingBuffer.remaining()];
                    incomingBuffer.get(payload);
                    nh.onNatFrame(frame, payload, address);
                }
                return;
            }
            incomingHeader.get(incomingBuffer);
            if (incomingHeader.key().protocol == (byte) 0xC5) {
                // eMuleAI's hole punches come in bursts (12 and a port sweep) and only open NATs:
                // they must not use up the client's allowance (its reasks, its endpoint hint)
                byte op = incomingHeader.key().packet;
                boolean natt = op == (byte) 0xA1 || op == (byte) 0xAA;
                if (!natt && !guard.allowRequest(address, KadGuard.Kind.BUDDY)) return;
                // eMule client UDP (we announce the Kad port as our UDP port): not Kad
                byte[] payload = new byte[incomingBuffer.remaining()];
                incomingBuffer.get(payload);
                ClientUdpHandler cu = clientUdpHandler;
                if (cu != null && cu.onClientUdp(incomingHeader.key().packet, payload, address)) return;
                KadBuddyListener bl = buddyListener;
                if (bl != null) bl.onClientUdp(incomingHeader.key().packet, payload, address);
                return;
            }
            if (!incomingHeader.isDefined()) throw new JED2KException(ErrorCode.PACKET_HEADER_UNDEFINED);

            incomingHeader.reset(incomingHeader.key(), incomingBuffer.remaining());
            Serializable s = combiner.unpack(incomingHeader, incomingBuffer);
            assert s != null;
            log.debug("[tracker] packet {}: {}", s.bytesCount(), s);

            if (s instanceof KadDispatchable) {
                if (!guard.allowRequest(address, KadGuard.kindOf(incomingHeader.key().packet))) {
                    log.debug("[tracker] request over the limit from {}, dropped", address);
                    return;
                }
                if (FirewallCheck.fromInternet(address.getAddress())) node.getFirewall().request(Endpoint.fromInet(address).getIP());
                ((KadDispatchable)s).dispatch(node, address);
            } else {
                node.response(s, address);
            }
        } catch (IOException e) {
            log.error("[tracker] I/O exception {} on reading packet {}", e, incomingHeader);
            // logged above or harmless: no stack trace on stderr (logcat noise)
        } catch (JED2KException e) {
            // logged above or harmless: no stack trace on stderr (logcat noise)
            log.error("[tracker] exception {} on parse packet {}", e, incomingHeader);
            //log.error("packet dump \n{}", HexDump.dump(incomingBuffer.array()));
        } catch (Exception | AssertionError | StackOverflowError e) {
            // one bad packet must never stop Kad (an AssertionError ended the tracker in a test)
            log.error("[tracker] unexpected error on parse packet {} {}", incomingHeader, e);
            //log.error("packet dump \n{}", HexDump.dump(incomingBuffer.array()));
        } finally {
            incomingBuffer.clear();
            currentFrom = null;
            currentSenderKey = 0;
            currentValidReceiverKey = false;

            if (outgoingOrder.isEmpty()) {
                log.debug("[tracker] set interests to OP_READ since outgoing order is empty");
                key.interestOps(SelectionKey.OP_READ);
            }
        }
    }

    private boolean onWriteable() {
        log.debug("[tracker] onWriteable, order size {}", outgoingOrder.size());
        if (outgoingOrder.isEmpty()) return false;

        Serializable packet = outgoingOrder.poll();
        InetSocketAddress ep = outgoingAddresses.poll();
        Object[] crypt = outgoingCrypt.poll();
        assert packet != null;
        outgoingBuffer.clear();
        assert outgoingBuffer.remaining() == outgoingBuffer.capacity();

        try {
            log.debug("[tracker] send packet size {} to {}", packet.bytesCount(), ep);
            if (packet instanceof RawDatagram) packet.put(outgoingBuffer);
            else combiner.pack(packet, outgoingBuffer);
            outgoingBuffer.flip();
            if (crypt != null) {
                byte[] plain = new byte[outgoingBuffer.remaining()];
                outgoingBuffer.get(plain);
                byte[] enc = org.dkf.jed2k.crypt.UdpObfuscation.encryptKad(plain, (byte[]) crypt[0], (Integer) crypt[1], ourVerifyKey(ipOf(ep)), cryptRandom);
                channel.send(ByteBuffer.wrap(enc != null ? enc : plain), ep);
                if (enc != null) obfuscated.incrementAndGet(2);
                return true;
            }
            channel.send(outgoingBuffer, ep);
            return true;
        }
        catch(JED2KException e) {
            log.error("[tracker] pack packet {} error {}", packet, e);
        }
        catch (IOException e) {
            log.error("[tracker] I/O exception on send packet {}", packet);
        }
        catch(Exception e) {
            log.error("[tracker] unexpected error {}", e);
            // logged above or harmless: no stack trace on stderr (logcat noise)
        }
        finally {
            // go to wait bytes mode when output order becomes empty
            if (outgoingOrder.isEmpty()) {
                log.debug("[tracker] set interests to OP_READ");
                key.interestOps(SelectionKey.OP_READ);
            }
        }

        return false;
    }

    /**
     *
     * @param packet data block
     * @param ep target endpoint
     * @return true if packet was written to socket and in case of deferred sending
     * expect this method will write data immediately - need to be verified
     */
    public boolean write(final Serializable packet, final InetSocketAddress ep) {
        final Object[] c = nextCrypt.get();
        nextCrypt.remove();
        return enqueue(packet, ep, c == null ? null : (KadId) c[0], c == null ? null : (Integer) c[1]);
    }

    /** The obfuscation [write] applies to its packet, given by the overloads below (they go through it). */
    private final ThreadLocal<Object[]> nextCrypt = new ThreadLocal<>();

    /**
     * [write] obfuscated as eMule's Kad does (unless {@link #isLegacyKad()}): keyed with
     * [cryptTarget], the receiver's Kad ID (a node of Kad 6 or more whose ID we know), else with
     * the verify key it gave us (the one of the packet being answered, when [ep] sent it); both
     * verify keys go along. Plain when there is neither.
     */
    public boolean write(final Serializable packet, final InetSocketAddress ep, final KadId cryptTarget) {
        return write(packet, ep, cryptTarget, null);
    }

    /** [write] with the receiver key given ([receiverKey] null: the one we know for [ep]). */
    boolean write(final Serializable packet, final InetSocketAddress ep, final KadId cryptTarget, final Integer receiverKey) {
        nextCrypt.set(new Object[]{cryptTarget, receiverKey});
        try {
            return write(packet, ep);
        } finally {
            nextCrypt.remove();
        }
    }

    private boolean enqueue(final Serializable packet, final InetSocketAddress ep, final KadId cryptTarget, final Integer receiverKey) {
        if (outgoingOrder == null) {
            log.error("outgoing order is null! tracker is not started");
            return false;
        }

        if (ep.getAddress() != null) node.getFirewall().wrote(Endpoint.fromInet(ep).getIP());
        Object[] crypt = null;
        int ip = ipOf(ep);
        if (!isLegacyKad() && !(packet instanceof RawDatagram) && ip != 0) {
            int rk = receiverKey != null ? receiverKey : (ep.equals(currentFrom) ? currentSenderKey : theirKey(ip));
            byte[] id = idWire(cryptTarget);
            if (id != null || rk != 0) crypt = new Object[]{id, rk};
        }
        boolean wasInProgress = !outgoingOrder.isEmpty();
        log.debug("[tracker] write was in progress {}", wasInProgress);
        outgoingOrder.add(packet);
        outgoingAddresses.add(ep);
        outgoingCrypt.add(crypt);

        // writing in progress, no need additional actions here
        if (wasInProgress) return true;

        // in writeable case start writing immediately
        // otherwise wait write able state
        if (key.isWritable()) {
            // return actual write result
            boolean res = onWriteable();
            log.debug("[tracker] actual write to {} is {}", ep, res);
        } else {
            log.debug("[tracker] set interests to OP_WRITE");
            key.interestOps(SelectionKey.OP_WRITE);
        }

        return true;
    }

    /**
     * soft stop dht thread
     */
    public synchronized void abort() {
        if (aborted) return;
        aborted = true;
        // closed here and not by the thread, which may wait a second more: nothing goes out after this
        try {
            if (channel != null) channel.close();
            java.net.Socket p = probing;
            if (p != null) p.close();
        } catch (IOException e) {
            log.error("[tracker] socket close error {}", e);
        }
        if (selector != null) selector.wakeup();
    }

    public synchronized boolean isAborted() {
        return aborted;
    }

    public synchronized void addNode(final Endpoint endpoint, final KadId id) throws JED2KException {
        node.addNode(endpoint, id);
    }

    public synchronized void addRouterNodes(final Endpoint ep) {
        log.trace("[tracker] add router node {}", ep);
        node.addRouterNode(ep);
    }

    /**
     * adds initial nodes
     * @param entries
     */
    public void addEntries(final List<NodeEntry> entries) {
        assert entries != null;
        commands.add(() -> {
            for (final NodeEntry e : entries) node.greet(e);
        });
    }

    /**
     * add initial nodes
     * @param entries - KAD entries from nodes.dat file usually
     */
    public void addKadEntries(final List<KadEntry> entries) {
        assert entries != null;
        commands.add(() -> {
            for (final KadEntry e : entries) {
                node.greet(new NodeEntry(e.getKid(), e.getKadEndpoint().getEndpoint(), false, e.getKadEndpoint().getPortTcp().intValue(), e.getVersion()));
            }
        });
    }

    public synchronized void bootstrapTest(final InetSocketAddress ep) {
        write(new Kad2BootstrapReq(), ep);
    }

    /** Kad keyword hash as eMule computes it: MD4 of the lower-cased keyword in UTF-8. */
    public static KadId keywordId(final String key) {
        MD4 md4 = new MD4();
        md4.update(key.toLowerCase(java.util.Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return KadId.fromBytes(md4.digest());
    }

    public synchronized void searchKeywords(final String key, final Listener l) throws JED2KException {
        searchKeywords(key, null, l);
    }

    /** Keyword search; [expression] (an eD2k search tree) lets the storing nodes filter. */
    public synchronized void searchKeywords(final String key, final org.dkf.jed2k.protocol.Serializable expression, final Listener l) throws JED2KException {
        searchKeywords(key, expression, 0, l);
    }

    /**
     * Keyword search from [startPosition]: storing nodes answer at most 300 files per request
     * (eMule and aMule), skipping the first [startPosition] ones; 0 to 0x7FFF.
     */
    public synchronized void searchKeywords(final String key, final org.dkf.jed2k.protocol.Serializable expression, final int startPosition, final Listener l) throws JED2KException {
        log.debug("[tracker] search keyword {} from {}", key, startPosition);
        node.searchKeywords(keywordId(key), expression, startPosition, l);
    }

    public synchronized void searchNotes(final Hash hash, final long fileSize, final Listener l) throws JED2KException {
        if (aborted) l.process(new LinkedList<KadSearchEntry>());
        else node.searchNotes(new KadId(hash), fileSize, l);
    }

    /** Publishes up to 50 files under one keyword (KADEMLIA2_PUBLISH_KEY_REQ). */
    public synchronized void publishKeyword(final String keyword, final List<KadSearchEntry> files, final PublishListener l) throws JED2KException {
        KadId id = keywordId(keyword);
        org.dkf.jed2k.protocol.kad.Kad2PublishKeysReq req = new org.dkf.jed2k.protocol.kad.Kad2PublishKeysReq();
        req.setKeywordId(id);
        for (KadSearchEntry e : files) req.getSources().add(e);
        node.publish(id, req, l);
    }

    /** Publishes us as a source of a file (KADEMLIA2_PUBLISH_SOURCE_REQ); the entry's ID is our client hash. */
    public synchronized void publishSource(final Hash file, final KadSearchEntry source, final PublishListener l) throws JED2KException {
        org.dkf.jed2k.protocol.kad.Kad2PublishSourcesReq req = new org.dkf.jed2k.protocol.kad.Kad2PublishSourcesReq();
        KadId id = new KadId(file);
        req.setFileId(id);
        req.setSource(source);
        node.publish(id, req, l);
    }

    /** Publishes our rating and comment of a file (KADEMLIA2_PUBLISH_NOTES_REQ); the entry's ID is our Kad ID. */
    public synchronized void publishNotes(final Hash file, final KadSearchEntry note, final PublishListener l) throws JED2KException {
        org.dkf.jed2k.protocol.kad.Kad2PublishNotesReq req = new org.dkf.jed2k.protocol.kad.Kad2PublishNotesReq();
        KadId id = new KadId(file);
        req.setFileId(id);
        req.setNote(note);
        node.publish(id, req, l);
    }

    public KadId getSelf() {
        return node.getSelf();
    }

    /** Contacts per bucket of the routing table: {live, replacements}, closest bucket last. */
    public synchronized int[][] getBuckets() {
        RoutingTable t = node.getTable();
        int n = t.getBucketsCount();
        int[][] out = new int[n][2];
        for (int i = 0; i < n; i++) {
            RoutingTable.RoutingTableBucket b = t.getBucket(i);
            out[i][0] = b.getLiveNodes().size();
            out[i][1] = b.getReplacements().size();
        }
        return out;
    }

    /** Searches running now: class name, target, nodes known, start time. */
    public synchronized List<Object[]> getRunningSearches() {
        return node.runningSearches();
    }

    /** What our index stores for others: keyword files, sources, notes. */
    public synchronized int[] getIndexCounts() {
        IndexedImpl idx = node.getIndex();
        return idx == null ? new int[3] : new int[]{idx.getTotalFiles(), idx.getTotalSources(), idx.getTotalNotes()};
    }

    /** eD2k client UDP (0xC5) other than buddy traffic: the session's reasks. */
    public interface ClientUdpHandler {
        boolean onClientUdp(byte opcode, byte[] payload, InetSocketAddress from);
    }

    public volatile ClientUdpHandler clientUdpHandler = null;

    /** Files that other clients publish at our node (keyword publishes we keep for them). */
    public volatile java.util.function.Consumer<org.dkf.jed2k.protocol.kad.KadSearchEntry> publishListener = null;

    /** RS-78: a source published at our node (file id and size, no name), from Kad's thread. */
    public volatile java.util.function.BiConsumer<org.dkf.jed2k.protocol.kad.KadId, Long> publishSourceListener = null;

    /** RS-78: a note published at our node (file id and the note, which carries the file's name), from Kad's thread. */
    public volatile java.util.function.BiConsumer<org.dkf.jed2k.protocol.kad.KadId, org.dkf.jed2k.protocol.kad.KadSearchEntry> publishNoteListener = null;

    /** eMuleAI NAT traversal (protocol 0xB2 on the client UDP port): [type] is the frame type. */
    public interface NatFrameHandler {
        void onNatFrame(byte type, byte[] payload, InetSocketAddress from);
    }

    public volatile NatFrameHandler natFrameHandler = null;

    /**
     * Sends an eMuleAI NAT traversal frame (protocol 0xB2, never obfuscated) from the Kad socket,
     * at once from the caller's thread: queued commands only run once a second, far too slow
     * for a uTP stream. A full socket buffer drops the datagram (uTP resends). False when not sent.
     */
    public boolean sendNatFrame(final byte type, final byte[] payload, final InetSocketAddress to) {
        return sendNow((byte) 0xB2, type, payload, to);
    }

    /** Sends an eMule client UDP packet (0xC5) at once (hole punching cannot wait a second). */
    public boolean sendClientUdpNow(final byte opcode, final byte[] payload, final InetSocketAddress to) {
        return sendNow((byte) 0xC5, opcode, payload, to);
    }

    /** TM-1: a server packet (0xE3 keepalive) that must leave from the client UDP port, at once. */
    public boolean sendServerUdpNow(final byte opcode, final byte[] payload, final InetSocketAddress to) {
        return sendNow((byte) 0xE3, opcode, payload, to);
    }

    /** TM-1: a whole datagram as it is (already obfuscated), from the client UDP port, at once. */
    public boolean sendRawNow(final byte[] datagram, final InetSocketAddress to) {
        return sendBytes(datagram, to);
    }

    /**
     * TM-1: datagrams from eD2k servers on the client UDP port (NAT callbacks, obfuscated with the
     * server's key). Offered each datagram first; true when it was the server's, and was handled.
     */
    public interface ServerDatagramHandler {
        boolean onServerDatagram(byte[] datagram, InetSocketAddress from);
    }

    public volatile ServerDatagramHandler serverDatagramHandler = null;

    private boolean sendNow(final byte protocol, final byte opcode, final byte[] payload, final InetSocketAddress to) {
        final byte[] b = new byte[2 + payload.length];
        b[0] = protocol;
        b[1] = opcode;
        System.arraycopy(payload, 0, b, 2, payload.length);
        return sendBytes(b, to);
    }

    private boolean sendBytes(final byte[] datagram, final InetSocketAddress to) {
        DatagramChannel c = channel;
        if (c == null || !c.isOpen() || to == null || to.isUnresolved()) return false;
        try {
            return c.send(ByteBuffer.wrap(datagram), to) > 0;
        } catch (IOException | RuntimeException e) {
            log.debug("[tracker] direct send to {} failed {}", to, e.toString());
            return false;
        }
    }

    /** RS-44: hello ACKs: {contacts we verified by their HELLO_RES_ACK, HELLO_RES_ACK we sent}. */
    public synchronized int[] getHelloAckCounts() {
        return new int[]{node.getVerifiedByAck(), node.getHelloAcksSent()};
    }

        /** Kad protections: IP filter, bans, LAN contacts, request limits. */
    public KadGuard getGuard() {
        return node.getGuard();
    }

    /**
     * Joins Kad through one node: a hello (each side adds the other) then a bootstrap
     * request for its contacts. Runs on the tracker thread.
     */
    public void bootstrapFrom(final Endpoint ep) {
        commands.add(() -> {
            try {
                // its ID is unknown until it answers: any non-zero placeholder
                node.addNode(ep, new KadId(Hash.random(false)));
                node.bootstrap(java.util.Collections.singletonList(ep));
            } catch (JED2KException e) {
                log.warn("[tracker] bootstrap from {} failed {}", ep, e);
            }
        });
    }

    // ---- buddies and callbacks ----

    /** eMule's buddy search; the answers reach {@link #buddyListener}. */
    public void findBuddy(final boolean elsewhere) {
        commands.add(() -> {
            try {
                node.findBuddy(elsewhere);
            } catch (JED2KException e) {
                log.debug("[tracker] find buddy failed {}", e);
            }
        });
    }

    /** TM-2: asks a node that was a good buddy before to be ours again. */
    public void askBuddy(final InetSocketAddress node) {
        commands.add(() -> {
            Kad2FindBuddyReq req = this.node.buddyRequest();
            if (req != null) write(req, node);
        });
    }

    /** Asks the buddy of a firewalled source to have it connect to us (KADEMLIA_CALLBACK_REQ). */
    public void callback(final InetSocketAddress buddy, final KadId buddyId, final Hash file, final int ourTcpPort) {
        commands.add(() -> {
            KadCallbackReq req = new KadCallbackReq();
            req.setBuddyId(buddyId);
            req.setFileId(new KadId(file));
            req.setTcpPort(ourTcpPort);
            write(req, buddy);
        });
    }

    /** Sends an eMule client UDP packet (protocol 0xC5) from the Kad socket. */
    public void sendClientUdp(final byte opcode, final byte[] payload, final InetSocketAddress to) {
        commands.add(() -> write(new RawDatagram((byte) 0xC5, opcode, payload), to));
    }

    // ---- firewall checks ----

    /** The connection of the probe under way, closed by {@link #abort}. */
    private volatile java.net.Socket probing = null;

    private final java.util.concurrent.ExecutorService probes = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kad-tcp-probe");
        t.setDaemon(true);
        return t;
    });
    public static final long PROBE_EVERY_MS = 240_000;
    private final java.util.Map<InetAddress, Long> lastProbe = new java.util.HashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger pendingProbes = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Someone asked us to test its TCP port: connect (no data is needed to prove it is open),
     * then acknowledge to its Kad address. At most one test per address every PROBE_EVERY_MS:
     * shorter than our own recheck on a small network (FirewallCheck.RECHECK_SMALL_MS), else a
     * node that asked us 5 minutes ago would get no acknowledgement and believe its port closed.
     */
    void probeTcp(final InetSocketAddress kadAddress, final int tcpPort) {
        final InetAddress ip = kadAddress.getAddress();
        if (ip == null || tcpPort <= 0) return;
        long now = Time.currentTime();
        Long last = lastProbe.get(ip);
        if (last != null && now - last < PROBE_EVERY_MS) return;
        if (pendingProbes.get() >= 8) return;
        if (lastProbe.size() > 4096) lastProbe.clear();
        lastProbe.put(ip, now);
        pendingProbes.incrementAndGet();
        final InetAddress bind = bindAddress;
        probes.execute(() -> {
            boolean ok = false;
            try (java.net.Socket sock = new java.net.Socket()) {
                probing = sock;
                if (aborted) return;
                if (bind != null) sock.bind(new InetSocketAddress(bind, 0));
                sock.connect(new InetSocketAddress(ip, tcpPort), 10_000);
                ok = true;
            } catch (IOException e) {
                log.debug("[tracker] tcp probe {}:{} failed {}", ip, tcpPort, e.getMessage());
            } finally {
                probing = null;
                pendingProbes.decrementAndGet();
            }
            if (ok) commands.add(() -> write(new org.dkf.jed2k.protocol.kad.Kad2FirewalledAck(), kadAddress));
        });
    }

    /**
     * RS-44: OP_FWCHECKUDPREQ (TCP, Kad 6+) from a client connected to us from [ip]: answer with
     * KADEMLIA2_FIREWALLUDP to its intern and (when other) extern Kad port, keyed with [senderKey]
     * as eMule's CUpDownClient::ProcessFirewallCheckUDPRequest; [busy]: we already transfer with it.
     */
    public void answerUdpFirewallCheck(final InetAddress ip, final int internPort, final int externPort, final int senderKey, final boolean busy) {
        commands.add(() -> node.answerUdpFirewallCheck(ip, internPort, externPort, senderKey, busy));
    }

    /** RS-44: OP_KAD_FWTCPCHECK_ACK (TCP, Kad 7+) from [ip]: our TCP port was reached by a node we asked. */
    public void tcpFirewallAck(final InetAddress ip) {
        commands.add(() -> node.tcpFirewallAck(ip));
    }

    /** Our eD2k user hash and connect options: enables the periodic firewall check. */
    public synchronized void setClientInfo(final Hash clientHash, byte connectOptions, int tcpPort) {
        node.setClientInfo(clientHash, connectOptions, tcpPort);
    }

    /** Starts a firewall check now (the next one comes an hour later). */
    public void checkFirewall() {
        commands.add(node::startFirewallCheck);
    }

    /** TM-11: others reach us by another TCP port: what was proved of the old one is forgotten, and checked again now. */
    public void tcpPortChanged() {
        commands.add(() -> {
            node.getFirewall().tcpPortChanged();
            node.startFirewallCheck();
        });
    }

    /** CX-56: new network: Kad's reachability is unknown again, and checked again now. */
    public void networkChanged() {
        commands.add(() -> {
            node.getFirewall().networkChanged();
            node.startFirewallCheck();
        });
    }

    /** Tests and diagnosis: pretend our TCP port is (not) reachable; null for real checks. */
    public synchronized void forceFirewalled(final Boolean firewalled) {
        node.getFirewall().force(firewalled);
    }

    /** null while unknown, else whether our TCP port is closed to Kad nodes. */
    public synchronized Boolean getTcpFirewalled() {
        return node.getFirewall().getTcpFirewalled();
    }

    public synchronized boolean isUdpOpen() {
        return node.getFirewall().isUdpOpen();
    }

    /** AE-1: enough nodes wrote to us first for our UDP port to be announced as open. */
    public synchronized boolean isUdpProven() {
        return node.getFirewall().isUdpProven();
    }

    /** Our UDP port as the nodes see it, 0 when unknown. */
    public synchronized int getExternalUdpPort() {
        return node.getFirewall().externalUdpPort();
    }

    public synchronized boolean isFirewallCheckRunning() {
        return node.getFirewall().running();
    }

    /** Our address as Kad nodes see it, or null. */
    public synchronized String getExternalAddress() {
        int ip = node.getFirewall().getExternalIp();
        return ip == 0 ? null : Utils.ip2String(ip);
    }

    /**
     * search file sources by getHash
     * if tracker aborted simply returns empty list
     * @param hash of file
     * @param fileSize size of file
     * @param l callback interface
     * @throws JED2KException when problems occurred during start
     */
    public synchronized void searchSources(final Hash hash, final long fileSize, final Listener l) throws JED2KException {
        if (aborted) l.process(new LinkedList<KadSearchEntry>());
        else node.searchSources(new KadId(hash), fileSize, l);  // TODO - check this code for running algorithm when tracker is not started!
    }

    public synchronized void hello(final InetSocketAddress ep) {
        Kad2HelloReq hello = new Kad2HelloReq();
        hello.setKid(node.getSelf());
        hello.getVersion().assign(kadVersion);
        hello.getPortTcp().assign(listenPort);
        write(hello, ep);
    }

    public synchronized void bootstrap(final List<Endpoint> endpoints) throws JED2KException {
        node.bootstrap(endpoints);
    }

    /**
     * just for test firewalled request/response
     * @throws JED2KException
     */
    public synchronized void firewalled() throws JED2KException {
        node.firewalled();
    }

    public void status() {
        commands.add(new Runnable() {
            @Override
            public void run() {
                node.logStatus();
            }
        });
    }

    public synchronized String getRoutingTableStatus() {
        return node.getRoutingTableStatus();
    }

    /**
     *
     * @return current routing table status
     */
    public synchronized Container<UInt32, NodeEntry> getTrackerState() {
        DhtState stateCollector = new DhtState();
        node.getTable().forEach(stateCollector);
        // stopped before every saved contact was greeted: they are kept for the next start
        node.addWaiting(stateCollector.getEntries());
        return stateCollector.getEntries();
    }

    /**
     *
     * @return routing table size of alive and replacements nodes
     */
    public synchronized Pair<Integer, Integer> getRoutingTableSize() {
        return node.getTable().getSize();
    }

    public synchronized boolean needBootstrap() {
        return node.getTable().needBootstrap();
    }

    public synchronized boolean isFirewalled() {
        return node.isFirewalled();
    }

    /**
     * set storage point for store and use search results
     * @param address of kad storage point
     */
    public synchronized void setStoragePoint(final InetSocketAddress address) {
        node.setStoragePoint(address);
    }
}

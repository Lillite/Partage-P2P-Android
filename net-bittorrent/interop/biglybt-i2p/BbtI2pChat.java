package com.vuze.plugins.azmsgsync;

import com.biglybt.core.dht.DHTLogger;
import com.biglybt.core.util.BDecoder;
import com.biglybt.core.util.BEncoder;
import com.biglybt.pif.utils.LocaleUtilities;
import net.i2p.I2PAppContext;
import net.i2p.client.I2PClientFactory;
import net.i2p.client.I2PSession;
import net.i2p.client.I2PSessionMuxedListener;
import net.i2p.client.datagram.I2PDatagramDissector;
import net.i2p.client.datagram.I2PDatagramMaker;
import net.i2p.crypto.SigType;
import net.i2p.data.Base64;
import net.i2p.data.Destination;
import net.i2p.data.Hash;
import net.i2p.data.PrivateKey;
import net.i2p.data.SigningPrivateKey;
import org.parg.azureus.plugins.networks.i2p.I2PHelperAdapter;
import org.parg.azureus.plugins.networks.i2p.I2PHelperPlugin;
import org.parg.azureus.plugins.networks.i2p.plugindht.I2PHelperDHTPluginInterface;
import org.parg.azureus.plugins.networks.i2p.router.I2PHelperRouter;
import org.parg.azureus.plugins.networks.i2p.router.I2PSMHolder;
import org.parg.azureus.plugins.networks.i2p.snarkdht.NID;
import org.parg.azureus.plugins.networks.i2p.snarkdht.NodeInfo;
import org.parg.azureus.plugins.networks.i2p.vuzedht.DHTI2P;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One real BiglyBT anonymous chat node for the interoperability test of Partage P2P's anonymous
 * chat (LF-19): the I2P DHT of BiglyBT's I2P extension (azneti2phelper: DHTI2P, its AZ DHT and its
 * DHTPluginInterface, compiled from their sources, unchanged) and the real azmsgsync MsgSyncHandler
 * of one room on it. Only the I2P router is simulated: real destinations, real signed datagrams
 * (I2PDatagramMaker / I2PDatagramDissector), delivered between BiglyBT's I2PSession and a small
 * SAM 3.3 bridge that Partage P2P's own SAM client (SamPrimarySession) opens its destination on.
 * Never shipped. Arguments: SAM port (its UDP port is one less), room. Lines on stdin:
 *   send <nick> <text>   → posts a chat message, then SENT
 *   nodes                → NODES <count>
 * First line out: « READY <nid hex> <hash hex> <port> <destination> », the BiglyBT node to start from.
 * Each message received prints « MSG <nick> <text> ».
 */
public class BbtI2pChat {
    static final PrintStream out = utf8();
    static final int PORT = 10_200;

    static PrintStream utf8() {
        try { return new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    /** A destination with its keys. */
    static final class Keys {
        final Destination dest; final PrivateKey priv; final SigningPrivateKey signing; final byte[] blob;

        Keys(byte[] blob) throws Exception {
            this.blob = blob;
            ByteArrayInputStream in = new ByteArrayInputStream(blob);
            dest = Destination.create(in);
            priv = new PrivateKey(); priv.readBytes(in);
            signing = new SigningPrivateKey(dest.getSigningPublicKey().getType()); signing.readBytes(in);
        }

        static Keys create() throws Exception {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            I2PClientFactory.createClient().createDestination(b, SigType.EdDSA_SHA512_Ed25519);
            return new Keys(b.toByteArray());
        }
    }

    // BiglyBT's side
    static Keys bbt;
    static final Map<Long, I2PSessionMuxedListener> listeners = new ConcurrentHashMap<>();
    static final Map<Integer, byte[]> inbox = new ConcurrentHashMap<>();
    static final AtomicInteger ids = new AtomicInteger();
    static I2PSession bbtSession;
    // Partage P2P's side, behind the SAM bridge
    static volatile Keys ours;
    static volatile I2PSession ourSession;
    static volatile int ourQueryPort, signedTo, rawTo;
    static DatagramSocket udp;

    static long key(int proto, int port) { return ((long) proto << 32) | port; }

    /** An I2PSession that only carries datagrams; what it sends to [ours] goes out of the SAM bridge. */
    static I2PSession session(Keys k, boolean biglybt) {
        return (I2PSession) Proxy.newProxyInstance(BbtI2pChat.class.getClassLoader(), new Class<?>[]{I2PSession.class}, (p, m, a) -> {
            switch (m.getName()) {
                case "getMyDestination": return k.dest;
                case "getPrivateKey": return k.signing;
                case "getDecryptionKey": return k.priv;
                case "isClosed": return false;
                case "addMuxedSessionListener": listeners.put(key((Integer) a[1], (Integer) a[2]), (I2PSessionMuxedListener) a[0]); return null;
                case "receiveMessage": return inbox.remove((Integer) a[0]);
                case "lookupDest":
                    if (a[0] instanceof Hash) return lookup((Hash) a[0]);
                    return null;
                case "sendMessage":
                    if (!biglybt || a.length < 7) return m.getReturnType() == boolean.class ? false : null;
                    byte[] payload = Arrays.copyOfRange((byte[]) a[1], (Integer) a[2], (Integer) a[2] + (Integer) a[3]);
                    boolean sent = toOurs((Destination) a[0], payload, (Integer) a[4], (Integer) a[5], (Integer) a[6]);
                    return m.getReturnType() == long.class ? (Object) 1L : (Object) sent;
                case "toString": return biglybt ? "BiglyBT" : "Partage P2P";
                case "hashCode": return System.identityHashCode(k);
                case "equals": return p == a[0];
                default:
                    Class<?> r = m.getReturnType();
                    if (r == boolean.class) return false;
                    if (r == int.class) return 0;
                    if (r == long.class) return 0L;
                    return null;
            }
        });
    }

    static Destination lookup(Hash h) {
        if (h.equals(bbt.dest.calculateHash())) return bbt.dest;
        Keys o = ours;
        return o != null && h.equals(o.dest.calculateHash()) ? o.dest : null;
    }

    /** BiglyBT → us: what the router hands to the SAM forward ports (signed: « destination FROM_PORT TO_PORT\n » then the data). */
    static boolean toOurs(Destination to, byte[] payload, int proto, int fromPort, int toPort) {
        Keys o = ours;
        if (o == null || !to.equals(o.dest)) return false;
        try {
            if (proto == I2PSession.PROTO_DATAGRAM && toPort == ourQueryPort) {
                I2PDatagramDissector d = new I2PDatagramDissector();
                d.loadI2PDatagram(payload);
                byte[] data = d.getPayload();
                byte[] head = (d.getSender().toBase64() + " FROM_PORT=" + fromPort + " TO_PORT=" + toPort + "\n").getBytes(StandardCharsets.US_ASCII);
                byte[] b = concat(head, data);
                udp.send(new DatagramPacket(b, b.length, InetAddress.getLoopbackAddress(), signedTo));
                return true;
            }
            if (proto == I2PSession.PROTO_DATAGRAM_RAW && toPort == ourQueryPort + 1) {
                udp.send(new DatagramPacket(payload, payload.length, InetAddress.getLoopbackAddress(), rawTo));
                return true;
            }
            System.err.println("LOG BiglyBT → nous : proto " + proto + " port " + toPort + " inattendus");
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    /** Us → BiglyBT, through its muxed listeners like the router does. */
    static void toBiglybt(String sub, String dest, int fromPort, int toPort, byte[] data) {
        try {
            if (!dest.equals(bbt.dest.toBase64()) && !dest.startsWith(Base32Hash.of(bbt.dest))) {
                System.err.println("LOG nous → destination inconnue");
                return;
            }
            int proto = sub.endsWith("q") ? I2PSession.PROTO_DATAGRAM : I2PSession.PROTO_DATAGRAM_RAW;
            byte[] payload = proto == I2PSession.PROTO_DATAGRAM ? new I2PDatagramMaker(ourSession).makeI2PDatagram(data) : data;
            I2PSessionMuxedListener l = listeners.get(key(proto, toPort));
            if (l == null) {
                System.err.println("LOG nous → BiglyBT : proto " + proto + " port " + toPort + " sans écoute");
                return;
            }
            int id = ids.incrementAndGet();
            inbox.put(id, payload);
            l.messageAvailable(bbtSession, id, payload.length, proto, fromPort, toPort);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** « <b32>.b32.i2p » of a destination. */
    static final class Base32Hash {
        static String of(Destination d) { return net.i2p.data.Base32.encode(d.calculateHash().getData()); }
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    static String value(String line, String key) {
        for (String w : line.split(" ")) if (w.startsWith(key + "=")) return w.substring(key.length() + 1);
        return null;
    }

    /** The SAM 3.3 bridge for Partage P2P's PRIMARY session: the commands SamPrimarySession sends. */
    static void control(Socket s) {
        try (Socket c = s) {
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream o = c.getOutputStream();
            String l;
            while ((l = in.readLine()) != null) {
                String reply;
                if (l.startsWith("HELLO VERSION")) {
                    reply = "HELLO REPLY RESULT=OK VERSION=3.3";
                } else if (l.startsWith("SESSION CREATE")) {
                    String d = value(l, "DESTINATION");
                    Keys k = "TRANSIENT".equals(d) ? Keys.create() : new Keys(Base64.decode(d));
                    ours = k;
                    ourSession = session(k, false);
                    reply = "SESSION STATUS RESULT=OK DESTINATION=" + Base64.encode(k.blob);
                } else if (l.startsWith("SESSION ADD")) {
                    int forward = Integer.parseInt(value(l, "PORT"));
                    if (l.contains(" STYLE=DATAGRAM ")) {
                        signedTo = forward;
                        ourQueryPort = Integer.parseInt(value(l, "LISTEN_PORT"));
                    } else {
                        rawTo = forward;
                    }
                    reply = "SESSION STATUS RESULT=OK";
                } else if (l.equals("NAMING LOOKUP NAME=ME")) {
                    reply = "NAMING REPLY RESULT=OK NAME=ME VALUE=" + ours.dest.toBase64();
                } else {
                    reply = "UNKNOWN RESULT=I2P_ERROR";
                }
                o.write((reply + "\n").getBytes(StandardCharsets.US_ASCII));
                o.flush();
            }
        } catch (Exception e) {
            System.err.println("LOG SAM : " + e);
        }
        ours = null;
    }

    /** Datagrams Partage P2P sends to the bridge: « 3.3 <id> <destination> FROM_PORT=n TO_PORT=n\n » then the data. */
    static void datagrams() {
        byte[] buf = new byte[65_536];
        while (true) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                udp.receive(p);
                int nl = 0;
                while (nl < p.getLength() && buf[nl] != '\n') nl++;
                String[] w = new String(buf, 0, nl, StandardCharsets.US_ASCII).split(" ");
                int from = Integer.parseInt(value(String.join(" ", w), "FROM_PORT"));
                int to = Integer.parseInt(value(String.join(" ", w), "TO_PORT"));
                toBiglybt(w[1], w[2], from, to, Arrays.copyOfRange(buf, nl + 1, p.getLength()));
            } catch (Exception e) {
                if (udp.isClosed()) return;
                e.printStackTrace();
            }
        }
    }

    public static void main(String[] a) throws Exception {
        int samPort = Integer.parseInt(a[0]);
        String room = a[1];
        Class.forName("com.biglybt.core.util.AEDiagnostics");
        Class.forName("com.biglybt.core.util.Debug");
        com.biglybt.core.config.COConfigurationManager.initialise();
        File dir = Files.createTempDirectory("bbt-i2p").toFile();
        Properties props = new Properties();
        for (String k : new String[]{"i2p.dir.base", "i2p.dir.config", "i2p.dir.app", "i2p.dir.router"}) props.setProperty(k, dir.getAbsolutePath());
        I2PAppContext ctx = new I2PAppContext(props);

        udp = new DatagramSocket(samPort - 1, InetAddress.getLoopbackAddress());
        ServerSocket sam = new ServerSocket(samPort, 4, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> { while (true) { try { Socket s = sam.accept(); new Thread(() -> control(s)).start(); } catch (Exception e) { return; } } });
        t.setDaemon(true);
        t.start();
        Thread d = new Thread(BbtI2pChat::datagrams);
        d.setDaemon(true);
        d.start();

        bbt = Keys.create();
        bbtSession = session(bbt, true);
        I2PSMHolder holder = new I2PSMHolder(bbtSession);
        NID nid = NodeInfo.generateNID(bbt.dest.calculateHash(), PORT, ctx.random());
        NodeInfo me = new NodeInfo(nid, bbt.dest, PORT);
        I2PHelperAdapter adapter = (I2PHelperAdapter) Proxy.newProxyInstance(BbtI2pChat.class.getClassLoader(), new Class<?>[]{I2PHelperAdapter.class}, (p, m, args) -> {
            switch (m.getName()) {
                case "isDHTEnabled": return true;
                case "log": System.err.println("LOG " + args[0]); return null;
                case "getMessageText": return String.valueOf(args[0]);
                default:
                    Class<?> r = m.getReturnType();
                    if (r == boolean.class) return false;
                    if (r == int.class) return 0;
                    if (r == long.class) return 0L;
                    return null;
            }
        });
        DHTI2P dht = new DHTI2P(dir, I2PHelperRouter.DHT_NON_MIX, false, holder, me, null, adapter);
        I2PHelperDHTPluginInterface plugin_dht = new I2PHelperDHTPluginInterface(new I2PHelperPlugin(), I2PHelperRouter.DHT_NON_MIX, dht.getHelperAZDHT(), "test");

        MsgSyncPlugin plugin = new MsgSyncPlugin();
        set(plugin, "data_dir", Files.createTempDirectory("azmsgsync").toFile());
        set(plugin, "loc_utils", Proxy.newProxyInstance(BbtI2pChat.class.getClassLoader(), new Class<?>[]{LocaleUtilities.class},
            (p, m, args) -> m.getReturnType() == String.class ? (args != null && args.length > 0 ? String.valueOf(args[0]) : "") : null));
        MsgSyncHandler h = new MsgSyncHandler(plugin, plugin_dht, room.getBytes("UTF-8"), new HashMap<>());
        h.addListener(new MsgSyncListener() {
            public void messageReceived(MsgSyncMessage m) {
                try {
                    Map<String, Object> p = BDecoder.decode(m.getContent());
                    String nick = p.get("nick") == null ? "" : new String((byte[]) p.get("nick"), "UTF-8");
                    String msg = p.get("msg") == null ? "" : new String((byte[]) p.get("msg"), "UTF-8");
                    synchronized (out) { out.println("MSG " + nick + " " + msg); out.flush(); }
                } catch (Exception e) {
                    synchronized (out) { out.println("BAD " + e); out.flush(); }
                }
            }
            public String chatRequested(byte[] pk, MsgSyncHandler x) { return null; }
        });
        Thread timer = new Thread(() -> {
            int count = 0;
            while (true) {
                try { Thread.sleep(MsgSyncPlugin.TIMER_PERIOD); } catch (InterruptedException e) { return; }
                try { h.timerTick(++count); } catch (Throwable e) { e.printStackTrace(); }
            }
        });
        timer.setDaemon(true);
        timer.start();

        out.println("READY " + hex(nid.getData()) + " " + hex(bbt.dest.calculateHash().getData()) + " " + PORT + " " + bbt.dest.toBase64());
        out.flush();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        String line;
        while ((line = in.readLine()) != null) {
            String[] w = line.trim().split(" ", 3);
            if (w[0].equals("send")) {
                Map<String, Object> payload = new HashMap<>();
                payload.put("msg", w[2].getBytes("UTF-8"));
                payload.put("nick", w[1].getBytes("UTF-8"));
                h.sendMessage(BEncoder.encode(payload), null, new HashMap<>());
                synchronized (out) { out.println("SENT"); }
            } else if (w[0].equals("nodes")) {
                synchronized (out) { out.println("NODES " + h.getNodeCounts(false)[0]); }
            }
            out.flush();
        }
        h.destroy(false);
        sam.close();
        udp.close();
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }
}

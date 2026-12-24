package com.vuze.plugins.azmsgsync;

import com.biglybt.core.dht.DHT;
import com.biglybt.core.dht.DHTFactory;
import com.biglybt.core.dht.DHTLogger;
import com.biglybt.core.dht.DHTOperationAdapter;
import com.biglybt.core.dht.transport.DHTTransportContact;
import com.biglybt.core.dht.transport.DHTTransportFactory;
import com.biglybt.core.dht.transport.DHTTransportProgressListener;
import com.biglybt.core.dht.transport.DHTTransportTransferHandler;
import com.biglybt.core.dht.transport.DHTTransportValue;
import com.biglybt.core.dht.transport.udp.DHTTransportUDP;
import com.biglybt.core.util.AENetworkClassifier;
import com.biglybt.core.util.BDecoder;
import com.biglybt.core.util.BEncoder;
import com.biglybt.plugin.dht.DHTPluginContact;
import com.biglybt.plugin.dht.DHTPluginInterface;
import com.biglybt.plugin.dht.DHTPluginKeyStats;
import com.biglybt.plugin.dht.DHTPluginListener;
import com.biglybt.plugin.dht.DHTPluginOperationListener;
import com.biglybt.plugin.dht.DHTPluginProgressListener;
import com.biglybt.plugin.dht.DHTPluginTransferHandler;
import com.biglybt.plugin.dht.DHTPluginValue;
import com.biglybt.pif.utils.LocaleUtilities;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * One real BiglyBT chat node for the interoperability test of Partage P2P's chat (LF-18): BiglyBT's
 * own DHT on 127.0.0.1:port, and the real azmsgsync MsgSyncHandler of one room on it, behind a thin
 * DHTPluginInterface over the DHT (what BiglyBT's DHTPluginImpl does inside the full client). Never
 * shipped: BiglyBT and azmsgsync are compiled from their sources in CI. Lines on stdin:
 * (the DHT learns the other node from its requests: it pings this one first)
 *   send <nick> <text>   → posts a chat message (BiglyBT's payload: msg, nick), then SENT
 *   nodes                → NODES <count>
 * Each message received prints « MSG <nick> <text> » (text with spaces kept).
 */
public class BbtChat {
    // UTF-8 whatever the machine's default: the test compares accented texts
    static final PrintStream out = utf8();

    static PrintStream utf8() {
        try { return new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] a) throws Exception {
        int port = Integer.parseInt(a[0]);
        String room = a[1];
        Class.forName("com.biglybt.core.util.AEDiagnostics");
        Class.forName("com.biglybt.core.util.Debug");
        com.biglybt.core.config.COConfigurationManager.initialise();
        DHTLogger log = new DHTLogger() {
            public void log(String s) { System.err.println("LOG " + s); }
            public void log(Throwable t) { t.printStackTrace(); }
            public void log(int type, String s) { System.err.println("LOG " + s); }
            public boolean isEnabled(int t) { return true; }
            public com.biglybt.pif.PluginInterface getPluginInterface() { return null; }
        };
        DHTTransportUDP t = (DHTTransportUDP) DHTTransportFactory.createUDP(DHTTransportUDP.PROTOCOL_VERSION_BIGLYBT, DHT.NW_AZ_MAIN, false,
            "127.0.0.1", "127.0.0.1", port, 3, 1, 10000, 25, 25, false, true, log);
        DHT dht = DHTFactory.create(t, new Properties(), null, null, log);

        MsgSyncPlugin plugin = new MsgSyncPlugin();
        set(plugin, "data_dir", Files.createTempDirectory("azmsgsync").toFile());
        set(plugin, "loc_utils", Proxy.newProxyInstance(BbtChat.class.getClassLoader(), new Class<?>[]{LocaleUtilities.class},
            (p, m, args) -> m.getReturnType() == String.class ? (args != null && args.length > 0 ? String.valueOf(args[0]) : "") : null));

        MsgSyncHandler h = new MsgSyncHandler(plugin, new Dht(dht, t), room.getBytes("UTF-8"), new HashMap<>());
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
        // the plugin's 2.5 s timer (MsgSyncPlugin.initialize), for this one handler
        Thread timer = new Thread(() -> {
            int count = 0;
            while (true) {
                try { Thread.sleep(MsgSyncPlugin.TIMER_PERIOD); } catch (InterruptedException e) { return; }
                try { h.timerTick(++count); } catch (Throwable e) { e.printStackTrace(); }
            }
        });
        timer.setDaemon(true);
        timer.start();

        out.println("READY " + port);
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
        dht.destroy();
    }

    static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    /** The parts of DHTPluginInterface azmsgsync uses, over BiglyBT's DHT (as DHTPluginImpl). */
    static final class Dht implements DHTPluginInterface {
        final DHT dht;
        final DHTTransportUDP t;

        Dht(DHT dht, DHTTransportUDP t) { this.dht = dht; this.t = t; }

        public String getNetwork() { return AENetworkClassifier.AT_PUBLIC; }
        public boolean isEnabled() { return true; }
        public boolean isInitialising() { return false; }
        public boolean isSleeping() { return false; }
        public boolean isExtendedUseAllowed() { return true; }
        public DHTInterface[] getDHTInterfaces() { return new DHTInterface[0]; }
        public List<DHTPluginValue> getValues() { return new ArrayList<>(); }
        public List<DHTPluginValue> getValues(byte[] key) { return new ArrayList<>(); }
        public DHTPluginContact getLocalAddress() { return new Contact(t.getLocalContact()); }
        public InetSocketAddress getConnectionOrientedEndpoint() { return t.getLocalContact().getAddress(); }
        public DHTPluginKeyStats decodeStats(DHTPluginValue v) { return null; }
        public void addListener(DHTPluginListener l) { }
        public void removeListener(DHTPluginListener l) { }
        public void log(String s) { System.err.println("LOG " + s); }
        public void remove(byte[] key, String d, DHTPluginOperationListener l) { }
        public void remove(DHTPluginContact[] targets, byte[] key, String d, DHTPluginOperationListener l) { }

        public void get(byte[] key, String d, byte flags, int max, long timeout, boolean exhaustive, boolean high, DHTPluginOperationListener l) {
            dht.get(key, d, flags, max, timeout, exhaustive, high, new DHTOperationAdapter() {
                public boolean diversified(String desc) { return l.diversified(); }
                public void read(DHTTransportContact c, DHTTransportValue v) { l.valueRead(new Contact(v.getOriginator()), new Value(v)); }
                public void complete(boolean timeout) { l.complete(key, timeout); }
            });
        }

        public void put(byte[] key, String d, byte[] value, byte flags, DHTPluginOperationListener l) {
            dht.put(key, d, value, (short) flags, true, new DHTOperationAdapter() {
                public boolean diversified(String desc) { return l.diversified(); }
                public void wrote(DHTTransportContact c, DHTTransportValue v) { l.valueWritten(new Contact(c), new Value(v)); }
                public void complete(boolean timeout) { l.complete(key, timeout); }
            });
        }

        public void registerHandler(byte[] key, DHTPluginTransferHandler h, Map<String, Object> options) {
            t.registerTransferHandler(key, new DHTTransportTransferHandler() {
                public String getName() { return h.getName(); }
                public byte[] handleRead(DHTTransportContact c, byte[] k) { return h.handleRead(new Contact(c), k); }
                public byte[] handleWrite(DHTTransportContact c, byte[] k, byte[] v) { return h.handleWrite(new Contact(c), k, v); }
            }, options);
        }

        public void unregisterHandler(byte[] key, DHTPluginTransferHandler h) { }

        public DHTPluginContact importContact(InetSocketAddress a) { return importContact(a, DHTTransportUDP.PROTOCOL_VERSION_BIGLYBT); }
        public DHTPluginContact importContact(InetSocketAddress a, byte v) { return importContact(a, v, false); }

        public DHTPluginContact importContact(InetSocketAddress a, byte v, boolean cvs) {
            try { return new Contact(t.importContact(a, v, false)); } catch (Exception e) { return null; }
        }

        public DHTPluginContact importContact(Map<String, Object> map) {
            try { return new Contact(t.importContact(map)); } catch (Exception e) { return null; }
        }
    }

    static final class Value implements DHTPluginValue {
        final DHTTransportValue v;

        Value(DHTTransportValue v) { this.v = v; }

        public byte[] getValue() { return v.getValue(); }
        public long getCreationTime() { return v.getCreationTime(); }
        public long getVersion() { return v.getVersion(); }
        public boolean isLocal() { return v.isLocal(); }
        public int getFlags() { return v.getFlags(); }
    }

    static final class Contact implements DHTPluginContact {
        final DHTTransportContact c;

        Contact(DHTTransportContact c) { this.c = c; }

        public byte[] getID() { return c.getID(); }
        public String getName() { return c.getName(); }
        public InetSocketAddress getAddress() { return c.getAddress(); }
        public byte getProtocolVersion() { return c.getProtocolVersion(); }
        public int getNetwork() { return DHT.NW_AZ_MAIN; }
        public Map<String, Object> exportToMap() { return c.exportContactToMap(); }
        public boolean isAlive(long timeout) { return true; }
        public void isAlive(long timeout, DHTPluginOperationListener l) { }
        public boolean isOrHasBeenLocal() { return false; }
        public Map openTunnel() { return null; }
        public String getString() { return c.getString(); }

        public byte[] read(DHTPluginProgressListener l, byte[] hk, byte[] key, long timeout) {
            try { return c.getTransport().readTransfer(progress(), c, hk, key, timeout); } catch (Exception e) { return null; }
        }

        public void write(DHTPluginProgressListener l, byte[] hk, byte[] key, byte[] data, long timeout) {
            try { c.getTransport().writeTransfer(progress(), c, hk, key, data, timeout); } catch (Exception e) { }
        }

        public byte[] call(DHTPluginProgressListener l, byte[] hk, byte[] data, long timeout) {
            try { return c.getTransport().writeReadTransfer(progress(), c, hk, data, timeout); } catch (Exception e) { return null; }
        }

        static DHTTransportProgressListener progress() {
            return new DHTTransportProgressListener() {
                public void reportSize(long size) { }
                public void reportActivity(String str) { }
                public void reportCompleteness(int percent) { }
            };
        }

        @Override public boolean equals(Object o) { return o instanceof Contact && ((Contact) o).c.getAddress().equals(c.getAddress()); }
        @Override public int hashCode() { return c.getAddress().hashCode(); }
    }
}

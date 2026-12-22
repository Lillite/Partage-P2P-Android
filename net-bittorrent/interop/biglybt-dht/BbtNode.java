import com.biglybt.core.dht.*;
import com.biglybt.core.dht.router.DHTRouterContact;
import com.biglybt.core.dht.transport.*;
import com.biglybt.core.dht.transport.udp.DHTTransportUDP;
import java.io.*;
import java.util.*;

/**
 * One real BiglyBT DHT node (network 0, IPv4) on 127.0.0.1:port, driven by lines on stdin:
 *   put <hex key> <text> <flags>   → WROTE <address> per node written, then PUT-DONE
 *   get <hex key>                  → VALUE <text> <flags> <originator address> per value, then GET-DONE
 *   contacts                       → CONTACT <address> <version> per routing-table entry, then CONTACTS-DONE
 * Used by the interoperability test of Partage P2P's Vuze DHT (LD-40); never shipped.
 */
public class BbtNode {
    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    public static void main(String[] a) throws Exception {
        int port = Integer.parseInt(a[0]);
        // BiglyBT's own start order: these two initialise each other (class-init cycle otherwise)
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
        DHTTransport t = DHTTransportFactory.createUDP(DHTTransportUDP.PROTOCOL_VERSION_BIGLYBT, DHT.NW_AZ_MAIN, false,
            "127.0.0.1", "127.0.0.1", port, 3, 1, 10000, 25, 25, false, true, log);
        final DHT dht = DHTFactory.create(t, new Properties(), null, null, log);
        final PrintStream out = System.out;
        out.println("READY " + port);
        out.flush();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null) {
            String[] w = line.trim().split(" ");
            if (w[0].equals("put")) {
                final Object done = new Object();
                final boolean[] over = {false};
                dht.put(hex(w[1]), "test", w[2].getBytes("ISO-8859-1"), Short.parseShort(w[3]), true, new DHTOperationAdapter() {
                    public void wrote(DHTTransportContact c, DHTTransportValue v) { synchronized (out) { out.println("WROTE " + c.getAddress()); } }
                    public void complete(boolean timeout) { synchronized (done) { over[0] = true; done.notifyAll(); } }
                });
                synchronized (done) { while (!over[0]) done.wait(); }
                out.println("PUT-DONE");
            } else if (w[0].equals("get")) {
                final Object done = new Object();
                final boolean[] over = {false};
                dht.get(hex(w[1]), "test", (short) 0, 64, 30000, true, true, new DHTOperationAdapter() {
                    public void read(DHTTransportContact c, DHTTransportValue v) {
                        try {
                            synchronized (out) { out.println("VALUE " + new String(v.getValue(), "ISO-8859-1") + " " + v.getFlags() + " " + v.getOriginator().getAddress()); }
                        } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
                    }
                    public void complete(boolean timeout) { synchronized (done) { over[0] = true; done.notifyAll(); } }
                });
                synchronized (done) { while (!over[0]) done.wait(); }
                out.println("GET-DONE");
            } else if (w[0].equals("contacts")) {
                for (DHTRouterContact c : dht.getRouter().getAllContacts()) {
                    DHTTransportContact tc = ((com.biglybt.core.dht.control.DHTControlContact) c.getAttachment()).getTransportContact();
                    out.println("CONTACT " + tc.getAddress() + " " + tc.getProtocolVersion());
                }
                out.println("CONTACTS-DONE");
            }
            out.flush();
        }
        dht.destroy();
    }
}

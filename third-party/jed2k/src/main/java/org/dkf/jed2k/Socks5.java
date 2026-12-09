package org.dkf.jed2k;

import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** SOCKS5 messages (RFC 1928, login RFC 1929) for a client connection: no BIND, no UDP. */
final class Socks5 {
    private Socks5() {}

    static byte[] greeting(boolean withLogin) {
        return withLogin ? new byte[] {5, 2, 0, 2} : new byte[] {5, 1, 0};
    }

    /** The method the proxy picked (0 none, 2 login); fails if it refused every one. */
    static int method(byte[] answer) throws org.dkf.jed2k.exception.JED2KException {
        if (answer[0] != 5 || (answer[1] != 0 && answer[1] != 2)) throw new org.dkf.jed2k.exception.JED2KException(org.dkf.jed2k.exception.ErrorCode.NOT_CONNECTED);
        return answer[1];
    }

    static byte[] login(String user, String pass) {
        byte[] u = (user == null ? "" : user).getBytes(StandardCharsets.UTF_8);
        byte[] p = (pass == null ? "" : pass).getBytes(StandardCharsets.UTF_8);
        int ul = Math.min(u.length, 255), pl = Math.min(p.length, 255);
        byte[] out = new byte[3 + ul + pl];
        out[0] = 1; out[1] = (byte) ul;
        System.arraycopy(u, 0, out, 2, ul);
        out[2 + ul] = (byte) pl;
        System.arraycopy(p, 0, out, 3 + ul, pl);
        return out;
    }

    static byte[] connect(InetSocketAddress target) {
        byte[] ip = target.getAddress().getAddress();
        byte[] out = new byte[4 + ip.length + 2];
        out[0] = 5; out[1] = 1; out[2] = 0; out[3] = (byte) (target.getAddress() instanceof Inet6Address ? 4 : 1);
        System.arraycopy(ip, 0, out, 4, ip.length);
        out[4 + ip.length] = (byte) (target.getPort() >> 8);
        out[5 + ip.length] = (byte) target.getPort();
        return out;
    }

    /** Bytes left in a connect answer after its first 4, by address type; -1 if unknown. */
    static int addressLength(byte atyp) {
        switch (atyp) {
            case 1: return 4 + 2;
            case 4: return 16 + 2;
            default: return -1; // a domain name (3) would need one more read; servers answer with an IP
        }
    }
}

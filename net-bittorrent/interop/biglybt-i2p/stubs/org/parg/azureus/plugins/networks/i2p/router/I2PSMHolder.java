package org.parg.azureus.plugins.networks.i2p.router;

import net.i2p.client.I2PSession;
import net.i2p.client.I2PSessionMuxedListener;
import net.i2p.client.SendMessageOptions;
import net.i2p.client.datagram.I2PDatagramMaker;
import net.i2p.data.Destination;
import net.i2p.data.Hash;

/**
 * Interoperability test of Partage P2P only (LF-19), never shipped: stands in for the plugin's
 * I2PSMHolder (which opens a socket manager on BiglyBT's own I2P router) with the methods its DHT
 * uses, all handed to one I2PSession. The DHT code itself is the plugin's, unchanged.
 */
public class I2PSMHolder {
    private final I2PSession session;

    public I2PSMHolder(I2PSession session) { this.session = session; }

    public boolean isSessionClosed() { return session.isClosed(); }

    public Destination getMyDestination() throws Exception { return session.getMyDestination(); }

    public Destination lookupDest(String address, long timeout) throws Exception { return session.lookupDest(address, timeout); }

    public Destination lookupDest(Hash address, long timeout) throws Exception { return session.lookupDest(address, timeout); }

    public byte[] makeI2PDatagram(byte[] payload) { return new I2PDatagramMaker(session).makeI2PDatagram(payload); }

    public boolean sendMessage(Destination dest, byte[] payload, int offset, int size, int proto, int fromPort, int toPort, SendMessageOptions options) throws Exception {
        return session.sendMessage(dest, payload, offset, size, proto, fromPort, toPort, options);
    }

    public void addMuxedSessionListener(I2PSessionMuxedListener l, int proto, int port) { session.addMuxedSessionListener(l, proto, port); }
}

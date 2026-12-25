package org.parg.azureus.plugins.networks.i2p;

import java.net.InetSocketAddress;

import com.biglybt.plugin.dht.DHTPluginOperationListener;
import org.parg.azureus.plugins.networks.i2p.plugindht.I2PHelperDHTPluginInterface;
import org.parg.azureus.plugins.networks.i2p.router.I2PHelperRouter;

/**
 * Interoperability test of Partage P2P only (LF-19), never shipped: the four methods of the
 * plugin that its DHTPluginInterface calls (no secondary endpoint, no bridge to the mix DHT).
 */
public class I2PHelperPlugin {
    public I2PHelperRouter getRouter() { return null; }

    public InetSocketAddress getSecondaryEndpoint(int dhtIndex) { return null; }

    public void handleBridgePut(I2PHelperDHTPluginInterface dht, byte[] key, String description, byte[] value, short flags, DHTPluginOperationListener listener) { }

    public void log(String s) { System.err.println("LOG " + s); }
}

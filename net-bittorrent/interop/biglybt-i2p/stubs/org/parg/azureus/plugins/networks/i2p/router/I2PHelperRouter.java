package org.parg.azureus.plugins.networks.i2p.router;

/**
 * Interoperability test of Partage P2P only (LF-19), never shipped: the parts of the plugin's
 * router that its DHT and its DHTPluginInterface name. No router runs: the test hands the DHT
 * a ready I2PSMHolder.
 */
public class I2PHelperRouter {
    public static final int DHT_MIX = 0;
    public static final int DHT_NON_MIX = 1;

    public I2PHelperRouterDHT selectDHT(int index) { return null; }
}

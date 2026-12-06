import org.libtorrent4j.*;
import org.libtorrent4j.swig.settings_pack;

// Run against the two independent BEP 5 responders in dht_fixture.py.
public class DhtLookup {
    public static void main(String[] args) throws Exception {
        SettingsPack settings = new SettingsPack();
        settings.listenInterfaces("127.0.0.1:0");
        settings.setEnableDht(true);
        settings.setEnableLsd(false);
        settings.setDhtBootstrapNodes(args[0]+":"+args[1]);
        for (var option : new settings_pack.bool_types[]{settings_pack.bool_types.dht_restrict_routing_ips,
                settings_pack.bool_types.dht_enforce_node_id, settings_pack.bool_types.enable_upnp,
                settings_pack.bool_types.enable_natpmp, settings_pack.bool_types.enable_ip_notifier}) {
            settings.setBoolean(option.swigValue(), false);
        }
        SessionParams parameters = new SessionParams(settings);
        parameters.setPosixDiskIO();
        SessionManager engine = new SessionManager();
        engine.start(parameters);
        try {
            var target = Sha1Hash.parseHex("077f07def00d0000123400000000000000000000");
            for (int attempt=0; attempt<12; ++attempt) {
                Thread.sleep(700);
                var peers=engine.dhtGetPeers(target,2);
                for (var endpoint:peers) if(endpoint.port()==4567) {
                    System.out.println("OK · get_peers BEP 5, pair découvert sans tracker "+endpoint);
                    return;
                }
            }
            throw new AssertionError("Aucun pair fourni par la DHT");
        } finally { engine.stop(); }
    }
}

import java.nio.file.*;
import java.util.Random;
import java.util.function.BooleanSupplier;
import org.libtorrent4j.*;

// Integration test with the same libtorrent4j revision as the APK, using its Linux binary.
public class OnePeer {
    static void await(BooleanSupplier pass,String what) throws Exception {
        long end=System.nanoTime()+90_000_000_000L;
        while(!pass.getAsBoolean()){if(System.nanoTime()>end)throw new AssertionError(what);Thread.sleep(100);}
    }
    static SessionManager local(int port){
        SettingsPack settings=new SettingsPack();
        settings.listenInterfaces("127.0.0.1:"+port);settings.setEnableDht(false);settings.setEnableLsd(false);
        settings.setDhtBootstrapNodes("");
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_ip_notifier.swigValue(),false);
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_outgoing_utp.swigValue(),false);
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_incoming_utp.swigValue(),false);
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_upnp.swigValue(),false);
        settings.setBoolean(org.libtorrent4j.swig.settings_pack.bool_types.enable_natpmp.swigValue(),false);
        SessionParams params=new SessionParams(settings);params.setPosixDiskIO();
        SessionManager engine=new SessionManager();engine.start(params);engine.resume();return engine;
    }
    static TorrentHandle add(SessionManager session,TorrentInfo info,Path path) throws Exception {
        session.download(info,path.toFile());await(()->session.find(info.infoHash())!=null,"ajout torrent");
        TorrentHandle h=session.find(info.infoHash());h.unsetFlags(TorrentFlags.AUTO_MANAGED);h.resume();return h;
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("partage-peer"),a=Files.createDirectory(root.resolve("source")),b=Files.createDirectory(root.resolve("reception"));
        Path original=a.resolve("temoin.bin"),copy=b.resolve("temoin.bin");
        byte[] bytes=new byte[4*1024*1024];new Random(24).nextBytes(bytes);Files.write(original,bytes);
        var torrent=new TorrentBuilder().path(original.toFile()).pieceSize(16384).generate();
        TorrentInfo info=new TorrentInfo(torrent.entry().bencode());
        SessionManager seed=local(49181),client=local(49182);
        try{
            var upload=add(seed,info,a);await(()->upload.status().isSeeding(),"initialisation de la source");
            var down=add(client,info,b);down.setDownloadLimit(384*1024);
            var peer=new TcpEndpoint("127.0.0.1",49181);
            await(()->down.status(true).state()==TorrentStatus.State.DOWNLOADING,"file prête");
            down.swig().connect_peer(peer.swig());
            await(()->down.status(true).totalDone()>0,"premières pièces");
            long partial=down.status(true).totalDone();
            if(partial>=bytes.length)throw new AssertionError("Coupure arrivée après la fin");
            client.stop();client=local(49182);
            var resumed=add(client,info,b);
            await(()->resumed.status(true).state()==TorrentStatus.State.DOWNLOADING,"reprise prête");
            resumed.swig().connect_peer(peer.swig());
            await(()->resumed.status(true).isSeeding(),"reprise depuis une seule source");
            if(Files.mismatch(original,copy)!=-1)throw new AssertionError("fichier différent");
            System.out.println("OK — un pair, "+partial+" octets validés avant interruption, "+Files.size(copy)+" octets identiques après redémarrage.");
        }finally{client.stop();seed.stop();}
    }
}

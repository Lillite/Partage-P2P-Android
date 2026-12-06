package fr.lillite.partage;

import android.net.Uri;
import android.widget.*;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.libtorrent4j.AddTorrentParams;
import org.libtorrent4j.Entry;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.swig.libtorrent;

/** Text navigation through the local I2P router. The proxy also resolves the destination. */
final class I2pIndex implements AutoCloseable {
    private static final String DEFAULT = "http://tracker2.postman.i2p/index.php?view=Main&search={q}";
    private final PeerActivity page;
    private final EditText catalog, term;
    private final TextView status;
    private final LinearLayout links;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Deque<String> history = new ArrayDeque<>();
    private int generation;

    I2pIndex(PeerActivity page) {
        this.page = page;
        var settings = page.getSharedPreferences("i2p-catalog", 0);
        var box = page.card("Recherche sur I2P", "Le routeur du téléphone transmet la recherche au catalogue .i2p choisi. Ses tunnels peuvent demander quelques minutes au premier démarrage.");
        catalog = page.field(box,"Adresse du catalogue avec {q}");
        catalog.setText(settings.getString("template",DEFAULT));
        term = page.field(box,"Titre du fichier");
        status = page.label(box,"",16,false);
        status.setAccessibilityLiveRegion(1);
        links = page.column();
        page.button(box,"Rechercher sur I2P",()-> {
            String template=catalog.getText().toString().trim(), q=term.getText().toString().trim();
            if (!template.contains("{q}")) { catalog.setError("Il faut un emplacement {q}");return; }
            if (q.isEmpty()) { term.setError("Saisis un titre");return; }
            String url=template.replace("{q}", Uri.encode(q));
            try { requireI2p(url); } catch (IOException e) { catalog.setError(e.getMessage());return; }
            settings.edit().putString("template",template).apply();
            history.clear();
            load(url);
        });
        page.button(box,"Page précédente du catalogue",()->{
            if(history.size()>1){history.removeLast();load(history.removeLast());}
        });
        page.add(box,links,6);
    }
    private static URI requireI2p(String raw) throws IOException {
        try {
            URI u=URI.create(raw);
            String host=u.getHost();
            if(host!=null && host.toLowerCase(Locale.ROOT).endsWith(".i2p") && u.getUserInfo()==null &&
                ("http".equals(u.getScheme()) || "https".equals(u.getScheme())))return u;
        }catch(IllegalArgumentException ignored){}
        throw new IOException("Une adresse HTTP(S) du réseau .i2p est nécessaire");
    }
    private static Uri magnet(String url) throws IOException {
        if(!SearchEngine.torrentMagnet(url))throw new IOException("Magnet invalide");
        Uri parsed=Uri.parse(url.replaceFirst("(?i)^magnet:\\?","https://magnet.invalid/?"));
        List<String> trackers=parsed.getQueryParameters("tr");
        if(trackers.isEmpty())throw new IOException("Ce magnet ne fournit pas de tracker I2P");
        List<String> query=new ArrayList<>();
        for(String xt:parsed.getQueryParameters("xt")) if(SearchEngine.torrentMagnet("magnet:?xt="+xt))query.add("xt="+Uri.encode(xt));
        for(String tr:trackers){requireI2p(tr);query.add("tr="+Uri.encode(tr));}
        String name=parsed.getQueryParameter("dn");if(name!=null)query.add("dn="+Uri.encode(name));
        return Uri.parse("magnet:?"+String.join("&",query));
    }
    private void load(String url) {
        MobileService.Session session=MobileService.sessions.get(MobileService.key("i2p",""));
        if(session==null || !session.connected || session.proxyPort==0){page.message("Démarre le routeur I2P dans cet écran.");return;}
        if(url.regionMatches(true,0,"magnet:?",0,8)){
            try{page.torrent(magnet(url));}catch(IOException e){page.message(e.getMessage());}
            return;
        }
        int id=++generation;
        links.removeAllViews();status.setText("Lecture par le routeur I2P du téléphone…");
        io.submit(()->{try{
            URI current=requireI2p(url);
            var proxy=new Proxy(Proxy.Type.HTTP,new InetSocketAddress("127.0.0.1",session.proxyPort));
            for(int i=0;i<5;i++){
                HttpURLConnection con=(HttpURLConnection)current.toURL().openConnection(proxy);
                con.setConnectTimeout(15000);con.setReadTimeout(60000);con.setInstanceFollowRedirects(false);
                try{
                    int code=con.getResponseCode();
                    if(code>=300 && code<400 && con.getHeaderField("Location")!=null){
                        current=requireI2p(current.resolve(con.getHeaderField("Location")).toString());continue;
                    }
                    if(code!=200)throw new IOException("Le catalogue I2P a répondu HTTP "+code);
                    byte[] data;
                    try(InputStream in=con.getInputStream()){data=in.readNBytes(8*1024*1024+1);}
                    if(data.length>8*1024*1024)throw new IOException("Document trop grand");
                    if(data.length>0 && data[0]=='d'){
                        Uri local=metadata(data);
                        show(id,()->{status.setText("Métadonnées I2P reçues");page.torrent(local);});return;
                    }
                    var doc=Jsoup.parse(new ByteArrayInputStream(data),null,current.toString());
                    var targets=new LinkedHashMap<String,String>();
                    for(Element a:doc.select("a[href]")){
                        String href=a.attr("abs:href"), label=a.text();
                        if(href.isEmpty() || href.length()>8192)continue;
                        if(!SearchEngine.torrentMagnet(href)){try{requireI2p(href);}catch(IOException e){continue;}}
                        if(label.isBlank())label=a.attr("title");
                        if(label.isBlank() && a.selectFirst("img[alt]")!=null)label=a.selectFirst("img[alt]").attr("alt");
                        if(label.isBlank())label=SearchEngine.torrentMagnet(href)?"Télécharger le magnet":Uri.parse(href).getLastPathSegment();
                        if(label!=null && !label.isBlank())targets.putIfAbsent(href,label.substring(0,Math.min(190,label.length())));
                        if(targets.size()>=200)break;
                    }
                    String visited=current.toString();
                    show(id,()->{
                        if(history.size()==12)history.removeFirst();history.addLast(visited);
                        status.setText(doc.title()+" · "+targets.size()+" lien(s)");
                        targets.forEach((href,name)->page.button(links,name,()->load(href)));
                    });return;
                }finally{con.disconnect();}
            }throw new IOException("Trop de redirections du catalogue");
        }catch(Exception e){show(id,()->status.setText(MobileService.explain(e)));}});
    }
    private Uri metadata(byte[] data)throws Exception {
        new TorrentInfo(data);
        var root=Entry.bdecode(data).dictionary();
        for(String external:List.of("nodes","url-list","httpseeds","similar","collections"))
            if(root.containsKey(external))throw new IOException("Cette fiche contient des sources supplémentaires dont le routage I2P ne peut pas être vérifié");
        File dir=new File(page.getCacheDir(),"imports");Files.createDirectories(dir.toPath());
        File f=File.createTempFile("i2p-",".torrent",dir);
        try{
            Files.write(f.toPath(),data);
            var p=new AddTorrentParams(libtorrent.load_torrent_file(f.getAbsolutePath()));
            if(p.getTrackers().isEmpty())throw new IOException("Aucun tracker I2P dans les métadonnées");
            for(String tr:p.getTrackers())requireI2p(tr);
            return FileProvider.getUriForFile(page,page.getPackageName()+".provider",f);
        }catch(Exception e){Files.deleteIfExists(f.toPath());throw e;}
    }
    private void show(int id,Runnable action){page.runOnUiThread(()->{if(!page.isDestroyed() && id==generation)action.run();});}
    public void close(){generation++;io.shutdownNow();}
}

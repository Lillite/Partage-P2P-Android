package fr.lillite.partage;

import android.app.*;
import android.content.*;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.IBinder;
import android.provider.MediaStore;
import androidx.core.app.NotificationCompat;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;

public final class MobileService extends Service {
    static final class Session {
        final String key,kind,address;
        final HubState hub=new HubState();
        final Map<String,JSONObject> hits=new LinkedHashMap<>();
        final Set<Process> children=ConcurrentHashMap.newKeySet();
        final AtomicLong rev=new AtomicLong();
        final ExecutorService commands=Executors.newSingleThreadExecutor();
        final AtomicBoolean stopped=new AtomicBoolean();
        volatile String status="Connexion en cours…",lastFile="",lastQuery="";
        volatile boolean connected=false;
        volatile Process main;
        volatile String openRequest;
        volatile String rpcSecret;volatile int rpcPort,proxyPort;
        volatile BufferedWriter pipe;
        Session(String k,String n,String a){key=k;kind=n;address=a;}
        void state(String value){status=value;rev.incrementAndGet();}
        synchronized List<JSONObject> results(){return new ArrayList<>(hits.values());}
        synchronized void clear(){hits.clear();rev.incrementAndGet();}
        synchronized void put(JSONObject e){if(hits.size()<500){hits.put(e.optString("id"),e);rev.incrementAndGet();}}
        synchronized void write(JSONObject obj)throws IOException{if(pipe==null)throw new IOException("Connexion en cours");pipe.write(obj.toString());pipe.newLine();pipe.flush();}
        synchronized void stop(){stopped.set(true);connected=false;for(Process child:children)child.destroy();children.clear();commands.shutdownNow();state("Déconnecté");}
    }
    static final ConcurrentMap<String,Session> sessions=new ConcurrentHashMap<>();
    private final ExecutorService work=Executors.newCachedThreadPool();
    private static final String CHANNEL="partage-local-transfer";
    static String key(String kind,String address){return kind+"|"+address;}
    static void send(Context c,JSONObject command) {
        Intent i=new Intent(c,MobileService.class).putExtra("message",command.toString());
        c.startForegroundService(i);
    }
    private void foreground(){
        var manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Partage de fichiers sur le téléphone",NotificationManager.IMPORTANCE_LOW));
        var pending=PendingIntent.getActivity(this,41,new Intent(this,NodesActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        var stop=PendingIntent.getService(this,42,new Intent(this,MobileService.class).setAction("stop.all"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        startForeground(781,new NotificationCompat.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Partage P2P").setContentText("Réseaux et téléchargements en cours sur cet appareil").setOngoing(true)
            .setContentIntent(pending).addAction(0,"Tout arrêter",stop).build());
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        foreground();if(intent==null || "stop.all".equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        try{
            JSONObject cmd=new JSONObject(intent.getStringExtra("message"));String k=cmd.getString("network"),a=cmd.optString("address"),key=key(k,a),op=cmd.getString("op");
            Session s=sessions.get(key);
            if(op.equals("stop")){if(s!=null){sessions.remove(key,s);s.stop();}if(sessions.isEmpty())stopSelf();return START_NOT_STICKY;}
            if(op.equals("open")){
                if(s!=null && !s.stopped.get())return START_NOT_STICKY;
                if(s!=null){sessions.remove(key,s);s.stop();}
                s=new Session(key,k,a);if(k.equals("dc"))s.openRequest=cmd.toString();sessions.put(key,s);Session active=s;work.execute(()->launch(active,cmd));
            }else if(s!=null&&!s.stopped.get()){
                Session active=s;active.commands.execute(()->{try{
                    if(active.kind.equals("ipfs")||active.kind.equals("hyphanet")){if(op.equals("get"))content(active,cmd.getString("id"),cmd.optString("name"));return;}
                    if(op.equals("search")){active.lastQuery=cmd.getString("query");active.clear();}active.write(cmd);
                }catch(Exception e){active.state(explain(e));}});
            }else if(sessions.isEmpty())stopSelf();
        }catch(Exception e){if(sessions.isEmpty())stopSelf();}
        return START_NOT_STICKY;
    }
    static String explain(Exception e){String m=e.getMessage();return m==null?"Opération interrompue":m.substring(0,Math.min(260,m.length()));}
    private File staging()throws IOException{File d=new File(getFilesDir(),"transferts-locaux");Files.createDirectories(d.toPath());return d;}
    private Process start(Session s,String lib,List<String> args,File stdout)throws Exception{
        List<String> call=new ArrayList<>();call.add(new File(getApplicationInfo().nativeLibraryDir,lib).getPath());call.addAll(args);
        ProcessBuilder b=new ProcessBuilder(call).directory(getFilesDir());var env=b.environment();
        env.put("HOME",getFilesDir().toString());env.put("TMPDIR",getCacheDir().toString());env.put("IPFS_PATH",new File(getFilesDir(),"kubo").toString());
        env.put("SSL_CERT_DIR","/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");
        var cm=getSystemService(ConnectivityManager.class);var lp=cm.getLinkProperties(cm.getActiveNetwork());
        if(lp!=null){List<String> dns=new ArrayList<>();for(var ip:lp.getDnsServers())dns.add(ip.getHostAddress());env.put("PARTAGE_DNS",String.join(" ",dns));}
        b.redirectError(ProcessBuilder.Redirect.to(new File("/dev/null")));if(stdout!=null)b.redirectOutput(ProcessBuilder.Redirect.to(stdout));
        synchronized(s){if(s.stopped.get())throw new IOException("Session arrêtée");Process p=b.start();s.children.add(p);return p;}
    }
    private void launch(Session s,JSONObject cmd){
        try{
            switch(s.kind){
                case "ipfs" -> ipfs(s);
                case "i2p" -> i2p(s);
                case "hyphanet" -> {hyphanet(s);return;}
                default -> {
                    if(s.kind.equals("dc")){
                        s.state("Résolution du nom du hub par Android…");
                        cmd.put("hubIPs",HubDns.resolve(getSystemService(ConnectivityManager.class),s.address));
                        cmd.put("share",DcShares.folder(this).toString());
                        s.state("Démarrage du client Direct Connect…");
                    }
                    s.main=start(s,"libpartage_reseaux.so",List.of(staging().toString()),null);
                    s.pipe=new BufferedWriter(new OutputStreamWriter(s.main.getOutputStream(),StandardCharsets.UTF_8));s.write(cmd);
                    try(var reader=new BufferedReader(new InputStreamReader(s.main.getInputStream(),StandardCharsets.UTF_8))){
                        for(String line;(line=reader.readLine())!=null;)if(line.startsWith("{"))event(s,new JSONObject(line));}
                }
            }
            if(s.main!=null){int exit=s.main.waitFor();if(!s.stopped.get() && (s.kind.equals("dc") || s.connected || s.status.startsWith("Connexion")))s.state("Moteur arrêté ("+exit+")");}
        }catch(Exception e){if(!s.stopped.get())s.state(explain(e));}
        finally{if(!s.kind.equals("hyphanet") || !s.connected){s.connected=false;s.stopped.set(true);s.rev.incrementAndGet();
            for(Process child:s.children)child.destroy();s.children.clear();s.commands.shutdown();
            new Handler(Looper.getMainLooper()).post(()->{if(sessions.values().stream().allMatch(v->v.stopped.get()))stopForeground(STOP_FOREGROUND_REMOVE);});}}
    }
    private void event(Session s,JSONObject e){
        if(s.kind.equals("dc") && s.hub.accept(e))return;
        switch(e.optString("type")){
            case "connected" -> {s.connected=true;s.state("Connecté · "+e.optString("detail"));}
            case "hit" -> s.put(e);
            case "queued" -> {s.hub.transfer(e.optString("id"),"En file · "+e.optString("name"));s.state("En file · "+e.optString("name"));}
            case "file" -> work.execute(()->{try{publish(s,new File(e.getString("path")),e.getString("name"),e.getLong("size"));s.hub.transfer(e.optString("id"),"Enregistré · "+e.optString("name"));}catch(Exception ex){s.state(explain(ex));}});
            case "phase" -> {if(!s.stopped.get() && !s.connected)s.state(e.optString("detail"));}
            case "disconnected" -> {
                if(s.kind.equals("dc")){synchronized(s){if(!s.stopped.get()){s.stop();s.state("Connexion interrompue · "+e.optString("detail"));}}}
                else{s.connected=false;s.state(e.optString("detail"));}
            }
            case "error" -> {if(s.kind.equals("dc") && !s.connected && !s.stopped.get()){s.stop();}if(e.has("id"))s.hub.transfer(e.optString("id"),"Échec · "+e.optString("name"));s.state(e.optString("detail"));}
        }
    }
    private void publish(Session s,File f,String label,long length)throws Exception{
        if(!f.getCanonicalFile().getParentFile().equals(staging().getCanonicalFile())||!f.isFile()||length!=f.length())throw new IOException("Fichier reçu incomplet");
        String name=label.replaceAll("[\\p{Cntrl}/\\\\]","_").trim();if(name.isEmpty()||name.equals(".")||name.equals(".."))name="fichier";name=name.substring(0,Math.min(150,name.length()));
        var values=new ContentValues();values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);values.put(MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/Partage P2P");values.put(MediaStore.MediaColumns.IS_PENDING,1);
        var resolver=getContentResolver();Uri uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);if(uri==null)throw new IOException("Création du téléchargement impossible");
        try{try(OutputStream out=resolver.openOutputStream(uri)){if(out==null||Files.copy(f.toPath(),out)!=length)throw new IOException("Copie incomplète");}
            values.clear();values.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(uri,values,null,null)!=1)throw new IOException("Enregistrement impossible");
        }catch(Exception e){resolver.delete(uri,null,null);throw e;}
        Files.deleteIfExists(f.toPath());s.lastFile=uri.toString();s.state("Enregistré dans Téléchargements/Partage P2P · "+name);
    }
    private void shortCommand(Session s,String...args)throws Exception{
        Process p=start(s,"libpartage_ipfs.so",List.of(args),new File("/dev/null"));
        try{if(!p.waitFor(50,TimeUnit.SECONDS)||p.exitValue()!=0)throw new IOException("Échec IPFS · "+args[0]);}finally{p.destroy();s.children.remove(p);}
    }
    private void ipfs(Session s)throws Exception{
        File folder=new File(getFilesDir(),"kubo");if(!new File(folder,"config").exists())shortCommand(s,"init","--profile=lowpower");
        try(ServerSocket reserve=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){s.rpcPort=reserve.getLocalPort();}
        s.rpcSecret=UUID.randomUUID().toString()+UUID.randomUUID();
        var grants=new JSONObject().put("phone",new JSONObject().put("AuthSecret","bearer:"+s.rpcSecret).put("AllowedPaths",new JSONArray().put("/api/v0/id").put("/api/v0/cat")));
        shortCommand(s,"config","Addresses.API","/ip4/127.0.0.1/tcp/"+s.rpcPort);
        shortCommand(s,"config","--json","API.Authorizations",grants.toString());
        shortCommand(s,"config","--json","Addresses.Gateway","[]");
        s.main=start(s,"libpartage_ipfs.so",List.of("daemon","--enable-gc=false","--migrate=true"),new File("/dev/null"));
        for(int i=0;i<120 && !s.stopped.get() && s.main.isAlive();i++){
            HttpURLConnection probe=rpc(s,"id");try{if(probe.getResponseCode()==200){s.connected=true;s.state("Nœud IPFS démarré sur le téléphone");return;}}catch(IOException ignored){}
            finally{probe.disconnect();}
            Thread.sleep(250);
        }throw new IOException("Le nœud IPFS n’a pas ouvert son interface privée");
    }
    private static HttpURLConnection rpc(Session s,String path)throws IOException{
        var conn=(HttpURLConnection)new URL("http://127.0.0.1:"+s.rpcPort+"/api/v0/"+path).openConnection(Proxy.NO_PROXY);
        conn.setRequestMethod("POST");conn.setConnectTimeout(500);conn.setReadTimeout(180000);conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Authorization","Bearer "+s.rpcSecret);return conn;
    }
    private void assets(String folder,File out)throws IOException{
        Files.createDirectories(out.toPath());for(String name:getAssets().list(folder)){String key=folder+"/"+name;File target=new File(out,name);
            if(getAssets().list(key).length>0)assets(key,target);else if(!target.exists())try(var in=getAssets().open(key)){Files.copy(in,target.toPath());}}
    }
    private void i2p(Session s)throws Exception{
        File home=new File(getFilesDir(),"i2pd");assets("i2pd/certificates",new File(home,"certificates"));int port;
        try(ServerSocket reserve=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){port=reserve.getLocalPort();}
        try(ServerSocket reserve=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){s.proxyPort=reserve.getLocalPort();}
        if(s.proxyPort==port){try(ServerSocket guard=new ServerSocket(port,1,InetAddress.getByName("127.0.0.1"));ServerSocket alternate=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){s.proxyPort=alternate.getLocalPort();}}
        s.main=start(s,"libpartage_i2pd.so",List.of("--datadir="+home,"--notransit","--loglevel=error","--http.enabled=false","--httpproxy.enabled=true","--httpproxy.address=127.0.0.1","--httpproxy.port="+s.proxyPort,"--httpproxy.outproxy=","--socksproxy.enabled=false","--sam.enabled=true","--sam.address=127.0.0.1","--sam.port="+port,"--i2pcontrol.enabled=false","--upnp.enabled=false"),new File("/dev/null"));
        for(int i=0;i<720 && !s.stopped.get() && s.main.isAlive();i++){
            try(Socket probe=new Socket()){probe.connect(new InetSocketAddress("127.0.0.1",port),300);probe.setSoTimeout(2000);probe.getOutputStream().write("HELLO VERSION MIN=3.0 MAX=3.3\n".getBytes(StandardCharsets.US_ASCII));
                String response=new BufferedReader(new InputStreamReader(probe.getInputStream(),StandardCharsets.US_ASCII)).readLine();if(response==null||!response.contains("RESULT=OK"))continue;
                var settings=RepositoryHelper.getSettingsRepository(this);settings.i2pHostname("127.0.0.1");settings.i2pPort(port);settings.allowI2pMixed(false);settings.i2pEnabled(true);settings.applyI2p(true);
                s.connected=true;s.state("Routeur I2P local · SAM prêt · construction des tunnels");return;
            }catch(IOException e){Thread.sleep(250);}
        }throw new IOException("Le routeur I2P n’a pas ouvert SAM");
    }
    private void hyphanet(Session s)throws Exception{
        URL address=new URL("http://127.0.0.1:8888/");
        boolean verified=false;
        for(int i=0;i<3;i++){
            HttpURLConnection proxy=(HttpURLConnection)address.openConnection(Proxy.NO_PROXY);
            proxy.setConnectTimeout(2000);proxy.setReadTimeout(5000);proxy.setInstanceFollowRedirects(false);
            try{
                int code=proxy.getResponseCode();String next=proxy.getHeaderField("Location");
                if(code>=300 && code<400 && next!=null){
                    URL moved=new URL(address,next);
                    if(!moved.getProtocol().equals("http") || !moved.getHost().equals("127.0.0.1") || moved.getPort()!=8888)break;
                    address=moved;continue;
                }
                if(code==200)try(var in=proxy.getInputStream()){
                    String root=new String(in.readNBytes(128*1024),StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                    verified=root.contains("freenet")||root.contains("hyphanet")||root.contains("fproxy");
                }
            }finally{proxy.disconnect();}
            break;
        }
        if(!verified)throw new IOException("Le nœud Hyphanet du téléphone ne répond pas avec une page FProxy");
        s.connected=true;s.state("FProxy disponible sur ce téléphone");
    }
    private void content(Session s,String id,String name)throws Exception{
        if(!s.connected)throw new IOException("Démarre le nœud avant le téléchargement");
        File f=File.createTempFile("contenu-",".part",staging());s.state("Téléchargement en cours · "+id);
        try{
            if(s.kind.equals("ipfs")){
                if(!id.matches("(Qm[1-9A-HJ-NP-Za-km-z]{44}|[bBzZkKfF][a-zA-Z0-9]{10,180})(/[a-zA-Z0-9 ._~%-]+)*")||id.contains("/.."))throw new IOException("CID ou chemin IPFS invalide");
                var con=rpc(s,"cat?arg="+Uri.encode("/ipfs/"+id));
                try{if(con.getResponseCode()!=200)throw new IOException("IPFS · HTTP "+con.getResponseCode());
                    try(var in=con.getInputStream();var out=new FileOutputStream(f)){in.transferTo(out);}
                    if(con.getHeaderField("X-Stream-Error")!=null)throw new IOException("Flux IPFS incomplet");
                }finally{con.disconnect();}
            }else{
                if(!id.matches("(CHK|SSK|USK|KSK)@[^\\s?#]{1,2048}")||id.contains("/../"))throw new IOException("Clé Hyphanet invalide");
                var url=new URL("http://127.0.0.1:8888/"+Uri.encode(id,"@,~-./")+"?forcedownload=true");
                HttpURLConnection con=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);con.setInstanceFollowRedirects(false);con.setConnectTimeout(5000);con.setReadTimeout(180000);
                try{if(con.getResponseCode()!=200)throw new IOException("FProxy · HTTP "+con.getResponseCode());try(var in=con.getInputStream();var out=new FileOutputStream(f)){in.transferTo(out);}}finally{con.disconnect();}
            }publish(s,f,name.isBlank()?id.substring(id.lastIndexOf('/')+1):name,f.length());
        }finally{Files.deleteIfExists(f.toPath());}
    }
    @Override public void onDestroy(){for(Session s:sessions.values())s.stop();sessions.clear();work.shutdownNow();super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}
}

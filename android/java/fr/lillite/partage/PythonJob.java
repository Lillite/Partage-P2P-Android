package fr.lillite.partage;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import okhttp3.*;

final class PythonJob implements AutoCloseable {
    private static final Set<String> ASSETS=Set.of("index.html","page.js","worker.mjs","pyodide.mjs","pyodide.asm.mjs","pyodide.asm.wasm","pyodide-lock.json","python_stdlib.zip","modules.zip","runner.py");
    private static final String POLICY="default-src 'none'; script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval'; connect-src 'self'; worker-src 'self' blob:; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'";
    private final Context app;
    private final JSONObject job;
    private final Set<String> hosts;
    private final ServerSocket server;
    private final String origin,path;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final CompletableFuture<JSONObject> result=new CompletableFuture<>();
    private final ExecutorService io=new ThreadPoolExecutor(2,4,10,TimeUnit.SECONDS,new ArrayBlockingQueue<>(20));
    private final AtomicBoolean closed=new AtomicBoolean();
    private final AtomicInteger requests=new AtomicInteger();
    private final AtomicLong traffic=new AtomicLong();
    private WebView view;
    private final OkHttpClient http=publicClient();
    static OkHttpClient publicClient(){return new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(host->{
        List<InetAddress> addresses=Arrays.asList(InetAddress.getAllByName(host));
        for(InetAddress ip:addresses)if(!publicAddress(ip))throw new UnknownHostException("Adresse privée");
        return addresses;
    }).followRedirects(false).followSslRedirects(false).callTimeout(14,TimeUnit.SECONDS).build();}

    PythonJob(Context c,JSONObject payload,Set<String> sites) throws IOException {
        app=c.getApplicationContext();job=payload;hosts=sites;server=new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1",0));
        origin="http://127.0.0.1:"+server.getLocalPort();path="/"+UUID.randomUUID()+"/";
    }
    static boolean publicAddress(InetAddress ip){
        if(ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||ip.isSiteLocalAddress()||ip.isMulticastAddress())return false;
        byte[] b=ip.getAddress();int a=b[0]&255,n=b[1]&255;
        if(b.length==16)return (a&0xe0)==0x20 && !(a==0x20 && n==0x02) && !(a==0x20 && n==0x01 && b[2]==0 && b[3]==0);
        return a!=0 && a<224 && !(a==100 && n>=64 && n<=127) && !(a==198 && (n==18 || n==19)) && !(a==192 && n==0);
    }
    JSONObject run() throws Exception {
        Thread t=new Thread(()->{
            while(!closed.get())try{Socket cl=server.accept();try{io.execute(()->handle(cl));}catch(RejectedExecutionException e){cl.close();}}
              catch(IOException e){if(!closed.get())result.completeExceptionally(e);}
        },"Python-local");t.setDaemon(true);t.start();
        ui.post(()->{if(closed.get())return;try{
            view=new WebView(app);WebSettings s=view.getSettings();s.setJavaScriptEnabled(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setDomStorageEnabled(false);s.setJavaScriptCanOpenWindowsAutomatically(false);
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);s.setMediaPlaybackRequiresUserGesture(true);
            view.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
                @Override public boolean onRenderProcessGone(WebView w,RenderProcessGoneDetail d){result.completeExceptionally(new IOException("Moteur Python interrompu"));return true;}
            });view.loadUrl(origin+path+"index.html");
        }catch(Exception e){result.completeExceptionally(e);}});
        try{JSONObject out=result.get(75,TimeUnit.SECONDS);if(out.has("error"))throw new IOException("Python · "+out.optString("error"));return out;}
        catch(TimeoutException e){throw new IOException("Délai dépassé pour le script Python");}
        finally{close();}
    }
    @Override public void close(){if(!closed.compareAndSet(false,true))return;try{server.close();}catch(IOException ignored){}
        io.shutdownNow();http.dispatcher().cancelAll();http.connectionPool().evictAll();ui.post(()->{if(view!=null){view.stopLoading();view.destroy();view=null;}});}
    private static String line(InputStream in) throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();int n;
        while(b.size()<8192 && (n=in.read())!=-1){if(n==10)return b.toString("ISO-8859-1").replace("\r","");b.write(n);}
        throw new IOException("Requête incomplète");
    }
    private void handle(Socket socket){
        try(socket){
            socket.setSoTimeout(12000);
            InputStream in=new BufferedInputStream(socket.getInputStream());OutputStream out=socket.getOutputStream();
            String[] first=line(in).split(" ",3);Map<String,String> hdr=new HashMap<>();
            for(int i=0;i<64;i++){String l=line(in);if(l.isEmpty())break;int split=l.indexOf(':');if(split<1)throw new IOException();hdr.put(l.substring(0,split).toLowerCase(Locale.ROOT),l.substring(split+1).trim());}
            if(first.length!=3 || !first[1].startsWith(path) || !("127.0.0.1:"+server.getLocalPort()).equals(hdr.get("host"))){reply(out,403,"text/plain",new byte[0]);return;}
            String key=first[1].substring(path.length());
            if(first[0].equals("GET") && ASSETS.contains(key)){
                String type=key.endsWith("wasm")?"application/wasm":key.endsWith(".js")||key.endsWith(".mjs")?"application/javascript":key.endsWith("html")?"text/html":key.endsWith("json")?"application/json":"application/octet-stream";
                try(InputStream asset=app.getAssets().open("python/"+key)){reply(out,200,type,asset.readAllBytes());}return;
            }
            if(first[0].equals("GET") && key.equals("job")){reply(out,200,"application/json",utf(job.toString()));return;}
            if(!first[0].equals("POST") || !origin.equals(hdr.get("origin")) || !(key.equals("result")||key.equals("network"))){reply(out,403,"text/plain",new byte[0]);return;}
            int len=Integer.parseInt(hdr.getOrDefault("content-length","-1"));int limit=key.equals("result")?12*1024*1024:180000;
            if(len<0 || len>limit){reply(out,413,"text/plain",new byte[0]);return;}
            byte[] data=in.readNBytes(len);if(data.length!=len)throw new EOFException();
            JSONObject msg=new JSONObject(new String(data,StandardCharsets.UTF_8));
            if(key.equals("result")){reply(out,200,"text/plain",new byte[0]);result.complete(msg);}
            else try{reply(out,200,"application/json",utf(network(msg).toString()));}
              catch(Exception e){reply(out,403,"text/plain",utf("Domaine non autorisé ou requête impossible"));}
        }catch(Exception ignored){}
    }
    private static byte[] utf(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static void reply(OutputStream out,int code,String type,byte[] bytes)throws IOException{
        out.write(utf("HTTP/1.1 "+code+" Response\r\nContent-Type: "+type+"\r\nContent-Length: "+bytes.length+"\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: "+POLICY+"\r\nConnection: close\r\n\r\n"));out.write(bytes);out.flush();
    }
    private JSONObject network(JSONObject msg)throws Exception{
        if(requests.incrementAndGet()>64 || traffic.get()>48L*1024*1024)throw new IOException("Limite atteinte");
        String raw=msg.getString("url");URI u=SearchEngine.endpoint(raw);
        if(!"https".equals(u.getScheme()) || !LocalPython.permitted(hosts,u.getHost()))throw new IOException("Domaine non autorisé");
        String method=msg.optString("method","GET");if(!Set.of("GET","HEAD","POST").contains(method))throw new IOException("Méthode refusée");
        Request.Builder req=new Request.Builder().url(raw);JSONObject headers=msg.optJSONObject("headers");
        if(headers!=null)for(var it=headers.keys();it.hasNext();){String k=it.next();if(Set.of("accept","accept-language","user-agent","referer","content-type","cookie","authorization","x-requested-with").contains(k.toLowerCase(Locale.ROOT)))req.header(k,headers.getString(k));}
        byte[] body=msg.isNull("body")?new byte[0]:Base64.decode(msg.getString("body"),Base64.DEFAULT);
        req.method(method,method.equals("POST")?RequestBody.create(body,null):null);
        try(Response r=http.newCall(req.build()).execute()){
            JSONObject h=new JSONObject();for(String k:r.headers().names())h.put(k,new JSONArray(r.headers(k)));
            byte[] bytes=r.body()==null?new byte[0]:SearchEngine.read(r.body().byteStream(),8*1024*1024);
            traffic.addAndGet(bytes.length);
            return new JSONObject().put("status",r.code()).put("url",raw).put("message",r.message()).put("headers",h).put("body",Base64.encodeToString(bytes,Base64.NO_WRAP));
        }
    }
}

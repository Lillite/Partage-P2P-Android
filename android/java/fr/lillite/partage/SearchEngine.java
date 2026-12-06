package fr.lillite.partage;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

/** All I/O runs on a bounded worker pool. No indexer can install executable code. */
final class SearchEngine {
    static final int PAGE_SIZE=50, MAX_BODY=2*1024*1024;
    private static final Pattern HASH=Pattern.compile("(?i)urn:btih:([0-9a-f]{40}|[a-z2-7]{32})|urn:btmh:1220[0-9a-f]{64}");
    private static final String AGENT="Partage-P2P/0.1";
    record Result(String name,String url,String provider,long bytes,int seeds,String hash) {
        String key(){ return hash.isEmpty()?url:hash; }
    }
    static String enc(String s){ return URLEncoder.encode(s,StandardCharsets.UTF_8); }
    static String magnetHash(String text){
        if(!text.regionMatches(true,0,"magnet:?",0,8) || text.length()>16384)return "";
        String candidate="";
        for(String param:text.substring(8).split("&")){
            if(!param.regionMatches(true,0,"xt=",0,3))continue;
            try {
                String xt=URLDecoder.decode(param.substring(3),StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if(HASH.matcher(xt).matches()){
                    if(xt.startsWith("urn:btih:")){
                        String hash=xt.substring(9);
                        if(hash.length()==32){
                            int buf=0,bits=0;var out=new StringBuilder(40);
                            for(char c:hash.toCharArray()){buf=(buf<<5)|"abcdefghijklmnopqrstuvwxyz234567".indexOf(c);bits+=5;if(bits>=8){bits-=8;out.append(String.format(Locale.ROOT,"%02x",(buf>>bits)&255));}}
                            hash=out.toString();
                        }
                        return "btih:"+hash;
                    }
                    candidate="btmh:"+xt.substring(9);
                }
            }catch(IllegalArgumentException ignored){}
        }
        return candidate;
    }
    static boolean torrentMagnet(String text){return !magnetHash(text).isEmpty();}
    static URI endpoint(String value) throws IOException {
        try {
            URI u=new URI(value);
            String h=u.getHost();
            if(h==null || u.getUserInfo()!=null || u.getFragment()!=null || value.length()>16384)throw new IOException("Adresse invalide");
            h=h.toLowerCase(Locale.ROOT);
            if(h.endsWith("."))h=h.substring(0,h.length()-1);
            if(h.endsWith(".i2p") || h.endsWith(".onion"))throw new IOException("Cette adresse exige son propre routeur");
            boolean loop=h.equals("127.0.0.1") || h.equals("localhost");
            if(!"https".equalsIgnoreCase(u.getScheme()) && !(loop && "http".equalsIgnoreCase(u.getScheme())))throw new IOException("HTTPS requis hors du téléphone");
            return u;
        }catch(URISyntaxException e){throw new IOException("Adresse invalide");}
    }
    static boolean sameOrigin(URI a,URI b){
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && port(a)==port(b);
    }
    private static int port(URI u){return u.getPort()!=-1?u.getPort():("https".equalsIgnoreCase(u.getScheme())?443:80);}
    static String urlParam(String url,String query){ return url+(url.contains("?")?"&":"?")+query; }
    static byte[] read(InputStream in,int max) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];
        for(int n;(n=in.read(buf))!=-1;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(out.size()+n>max)throw new IOException("Réponse trop volumineuse");out.write(buf,0,n);
        }
        return out.toByteArray();
    }
    record Response(byte[] body,String cookie,String location,int code) {
        String text(){return new String(body,StandardCharsets.UTF_8);}
    }
    static Response request(URI uri,String post,String cookie,int limit,boolean redirect) throws IOException {
        HttpURLConnection c=(HttpURLConnection)uri.toURL().openConnection();
        c.setConnectTimeout(5000);c.setReadTimeout(9000);c.setUseCaches(false);c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent",AGENT);c.setRequestProperty("Accept-Encoding","identity");
        if(cookie!=null)c.setRequestProperty("Cookie",cookie);
        if(post!=null){
            c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
            c.setRequestProperty("Referer",uri.getScheme()+"://"+uri.getRawAuthority()+"/");
        }
        try {
            if(post!=null)try(OutputStream out=c.getOutputStream()){out.write(post.getBytes(StandardCharsets.UTF_8));}
            int code=c.getResponseCode();
            if(redirect && code>=300 && code<400)return new Response(new byte[0],null,c.getHeaderField("Location"),code);
            if(code<200 || code>=300)throw new IOException("HTTP "+code);
            try(InputStream in=c.getInputStream()){return new Response(read(in,limit),c.getHeaderField("Set-Cookie"),null,code);}
        }finally{c.disconnect();}
    }
    static URI validProfile(JSONObject p) throws Exception {
        String type=p.getString("type"),name=p.getString("name").trim(),address=p.getString("url");
        if(name.isEmpty() || name.length()>100 || address.length()>4096)throw new IOException("Nom ou adresse invalide");
        if(!Set.of("archive","torznab","html","qbittorrent").contains(type))throw new IOException("Type de source inconnu");
        URI origin=endpoint(address.replace("{q}","test").replace("{page}","1"));
        if(type.equals("archive") && !address.equals("https://archive.org/advancedsearch.php"))throw new IOException("Adresse Archive invalide");
        if(type.equals("html")){
            if(!address.contains("{q}"))throw new IOException("Le modèle doit contenir {q}");
            for(String k:List.of("rows","title","link")){
                String css=p.getString(k);
                if(css.length()>100 || !css.matches("[A-Za-z0-9._# >-]+"))throw new IOException("Sélecteur CSS simple requis");
            }
        }
        return origin;
    }
    static List<Result> search(JSONObject p,String q,int page) throws Exception {
        URI base=validProfile(p);
        String type=p.getString("type"),name=p.getString("name"),address=p.getString("url");
        ArrayList<Result> rows=new ArrayList<>();
        if(type.equals("archive")){
            // Quote the words as data in the Archive.org query language.
            String term=q.replaceAll("[^\\p{L}\\p{N} _'-]"," ").trim();
            if(term.isEmpty())return rows;
            String url=urlParam(address,"q="+enc("("+term+") AND NOT mediatype:collection AND NOT access-restricted-item:true")+"&fl[]=identifier&fl[]=title&output=json&rows="+PAGE_SIZE+"&page="+page);
            JSONArray docs=new JSONObject(request(endpoint(url),null,null,MAX_BODY,false).text()).getJSONObject("response").getJSONArray("docs");
            for(int i=0;i<docs.length();i++){
                JSONObject d=docs.getJSONObject(i);String id=d.optString("identifier");
                if(id.matches("[A-Za-z0-9._-]{1,160}") && !id.equals(".") && !id.equals(".."))
                    rows.add(new Result(d.optString("title",id),"https://archive.org/download/"+id+"/"+id+"_archive.torrent",name,-1,-1,""));
            }
        }else if(type.equals("torznab")){
            String query="t=search&q="+enc(q)+"&limit="+PAGE_SIZE+"&offset="+((page-1)*PAGE_SIZE);
            String token=p.optString("key");if(!token.isEmpty())query+="&apikey="+enc(token);
            String xml=request(endpoint(urlParam(address,query)),null,null,MAX_BODY,false).text();
            var doc=Jsoup.parse(xml,address,Parser.xmlParser());
            if(!doc.select("error").isEmpty() || doc.selectFirst("channel")==null)throw new IOException("Réponse Torznab invalide ou accès refusé");
            for(Element item:doc.select("item")){
                String link=txt(item,"link"),hash="";int seeds=-1;long size=number(txt(item,"size"));
                for(Element e:item.getAllElements()){
                    if(!e.tagName().endsWith(":attr"))continue;
                    switch(e.attr("name").toLowerCase(Locale.ROOT)){
                        case "magneturl" -> {if(torrentMagnet(e.attr("value")))link=e.attr("value");}
                        case "seeders" -> seeds=(int)Math.min(Integer.MAX_VALUE,number(e.attr("value")));
                        case "infohash" -> {String v=e.attr("value");if(v.matches("(?i)[0-9a-f]{40}"))hash="btih:"+v.toLowerCase(Locale.ROOT);}
                    }
                }
                Element enclosure=item.selectFirst("enclosure");if(enclosure!=null){
                    if(link.isEmpty())link=enclosure.attr("url");
                    if(size<0)size=number(enclosure.attr("length"));
                }
                add(rows,name,txt(item,"title"),link,base,size,seeds,hash);
                if(rows.size()>=PAGE_SIZE)break;
            }
        }else if(type.equals("html")){
            if(page>1 && !address.contains("{page}"))return rows;
            URI url=endpoint(address.replace("{q}",enc(q)).replace("{page}",String.valueOf(page)));
            if(!sameOrigin(base,url))throw new IOException("Le modèle change de domaine");
            var doc=Jsoup.parse(request(url,null,null,MAX_BODY,false).text(),url.toString());
            for(Element row:doc.select(p.getString("rows"))){
                Element title=row.selectFirst(p.getString("title")),link=row.selectFirst(p.getString("link"));
                if(title!=null && link!=null)add(rows,name,title.text(),link.attr("href"),url,-1,-1,"");
                if(rows.size()>=PAGE_SIZE)break;
            }
        }else{
            rows.addAll(qbit(p,q,page));
        }
        return rows;
    }
    private static long number(String s){try{return Long.parseLong(s);}catch(NumberFormatException e){return -1;}}
    private static String txt(Element parent,String selector){Element e=parent.selectFirst(selector);return e==null?"":e.text().trim();}
    private static void add(List<Result> list,String provider,String title,String link,URI base,long bytes,int seeds,String reportedHash){
        if(title.isBlank() || link.isBlank())return;
        String hash=magnetHash(link);
        if(hash.isEmpty()){
            try{
                URI u=endpoint(base.resolve(link).toString());
                String host=u.getHost().toLowerCase(Locale.ROOT);
                if(!sameOrigin(base,u) && (host.equals("localhost") || host.equals("127.0.0.1") || !"https".equalsIgnoreCase(u.getScheme())))return;
                link=u.toString();
            }
            catch(Exception e){return;}
        }
        list.add(new Result(title.length()>500?title.substring(0,500):title,link,provider,bytes,seeds,hash.isEmpty()?reportedHash:hash));
    }
    private static List<Result> qbit(JSONObject p,String q,int page) throws Exception {
        String base=p.getString("url").replaceAll("/+$","")+"/api/v2/";
        String user=p.optString("user"),pass=p.optString("password"),cookie=null;
        if(!user.isBlank()){
            Response reply=request(endpoint(base+"auth/login"),"username="+enc(user)+"&password="+enc(pass),null,4096,false);
            if(!"Ok.".equals(reply.text().trim()) || reply.cookie==null)throw new IOException("Connexion qBittorrent refusée");
            cookie=reply.cookie.split(";",2)[0];
        }
        int id=-1;
        try{
            String plugins=p.optString("plugins","enabled");
            id=new JSONObject(request(endpoint(base+"search/start"),"pattern="+enc(q)+"&plugins="+enc(plugins)+"&category=all",cookie,8192,false).text()).getInt("id");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(25);
            boolean complete=false;
            do{
                JSONArray states=new JSONArray(request(endpoint(base+"search/status?id="+id),null,cookie,32768,false).text());
                if(states.length()>0 && "Stopped".equalsIgnoreCase(states.getJSONObject(0).optString("status"))){complete=true;break;}
                Thread.sleep(900);
            }while(System.nanoTime()<deadline);
            JSONObject out=new JSONObject(request(endpoint(base+"search/results?id="+id+"&limit="+PAGE_SIZE+"&offset="+((page-1)*PAGE_SIZE)),null,cookie,MAX_BODY,false).text());
            JSONArray found=out.getJSONArray("results");List<Result> rows=new ArrayList<>();
            for(int i=0;i<found.length();i++){
                var d=found.getJSONObject(i);
                add(rows,p.getString("name"),d.optString("fileName"),d.optString("fileUrl"),endpoint(base),d.optLong("fileSize",-1),d.optInt("nbSeeders",-1),"");
            }
            if(!complete && rows.isEmpty())throw new IOException("Délai dépassé sans résultat");
            return rows;
        }finally{
            if(id>=0){for(String action:List.of("stop","delete"))try{request(endpoint(base+"search/"+action),"id="+id,cookie,8192,false);}catch(IOException ignored){}}
            if(cookie!=null)try{request(endpoint(base+"auth/logout"),"",cookie,4096,false);}catch(IOException ignored){}
        }
    }
}

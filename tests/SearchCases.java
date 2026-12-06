package fr.lillite.partage;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.*;
import org.json.*;

public class SearchCases {
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    static void send(HttpExchange e,String data) throws java.io.IOException {
        byte[] bytes=data.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,bytes.length);try(var out=e.getResponseBody()){out.write(bytes);}
    }
    public static void main(String[] args) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String h="0123456789abcdef0123456789abcdef01234567",m="magnet:?xt=urn:btih:"+h;
        String uri="http://127.0.0.1:"+server.getAddress().getPort();
        AtomicInteger cleanup=new AtomicInteger();AtomicReference<String> query=new AtomicReference<>("");
        server.createContext("/feed",e->{query.set(e.getRequestURI().getQuery());send(e,"<rss xmlns:torznab='urn:torznab'><channel><item><title>Essai</title><link>https://example.org/a</link><torznab:attr name='magneturl' value='"+m+"'/><torznab:attr name='seeders' value='2'/><size>400</size></item></channel></rss>");});
        server.createContext("/html",e->send(e,"<div class='row'><strong>Film</strong><a href='"+m+"'>torrent</a></div>"));
        server.createContext("/api/v2/auth/login",e->{e.getResponseHeaders().add("Set-Cookie","SID=test; Path=/; HttpOnly");send(e,"Ok.");});
        server.createContext("/api/v2/search/start",e->{check("SID=test".equals(e.getRequestHeaders().getFirst("Cookie")),"cookie");send(e,"{\"id\":12}");});
        server.createContext("/api/v2/search/status",e->send(e,"[{\"status\":\"Stopped\"}]"));
        server.createContext("/api/v2/search/results",e->send(e,"{\"results\":[{\"fileName\":\"Exemple\",\"fileUrl\":\""+m+"\",\"fileSize\":512,\"nbSeeders\":1}]}"));
        for(String route:new String[]{"search/stop","search/delete","auth/logout"})server.createContext("/api/v2/"+route,e->{cleanup.incrementAndGet();send(e,"Ok.");});
        server.start();
        try{
            var t=new JSONObject().put("name","T").put("url",uri+"/feed").put("type","torznab").put("key","clé");
            var a=SearchEngine.search(t,"essai & été",2).get(0);
            check(a.seeds()==2&&a.bytes()==400&&a.url().equals(m)&&a.key().equals("btih:"+h),"Torznab");
            check(query.get().contains("offset=50")&&query.get().contains("apikey=clé"),"pagination");
            var html=new JSONObject().put("name","H").put("url",uri+"/html?q={q}").put("type","html").put("rows","div.row").put("title","strong").put("link","a");
            check(SearchEngine.search(html,"test",1).get(0).key().equals(a.key()),"même hash");
            check(SearchEngine.search(html,"test",2).isEmpty(),"pagination sans modèle");
            var qb=new JSONObject().put("name","Q").put("url",uri).put("type","qbittorrent").put("user","u").put("password","p");
            check(SearchEngine.search(qb,"test",1).get(0).seeds()==1&&cleanup.get()==3,"qBittorrent et nettoyage");
            check(SearchEngine.torrentMagnet("magnet:?xt=urn:btmh:1220"+"a".repeat(64)),"v2");
            check(SearchEngine.magnetHash("magnet:?xt=urn:btih:"+"A".repeat(32)).equals("btih:"+"0".repeat(40)),"base32");
            for(String u:new String[]{"http://example.org/a","https://example.i2p/a","https://example.onion/a","https://user:pass@example.org","file:///tmp/x"}){
                try{SearchEngine.endpoint(u);throw new AssertionError(u);}catch(java.io.IOException expected){}
            }
            System.out.println("OK — Torznab, HTML déclaratif, qBittorrent, pagination, cookies, identités et règles réseau.");
        }finally{server.stop(0);}
    }
}

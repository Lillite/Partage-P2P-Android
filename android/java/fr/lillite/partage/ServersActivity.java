package fr.lillite.partage;

import android.net.Uri;
import android.os.Bundle;
import android.text.*;
import android.widget.*;
import java.util.*;
import org.json.*;

public final class ServersActivity extends Page {
    private LinearLayout list;
    private JSONArray records;
    private TextView stamp;
    private EditText filter;
    private Button refresh;
    private final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private android.util.AtomicFile cache(){return new android.util.AtomicFile(new java.io.File(getFilesDir(),"public-servers.json"));}
    private String pretty(String date){return date.replace("T"," ").replace("Z"," UTC");}
    static boolean publicV4(String ip,String port) {
        try {
            if(!ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))return false;
            String[] parts=ip.split("\\.");
            for(String s:parts)if(Integer.parseInt(s)>255 || (s.length()>1 && s.startsWith("0")))return false;
            int a=Integer.parseInt(parts[0]),b=Integer.parseInt(parts[1]);
            int p=Integer.parseInt(port);
            return p>0 && p<=65535 && a>0 && a<224 && a!=127 && a!=10 && !(a==169&&b==254)
                    && !(a==172&&b>=16&&b<=31) && !(a==192&&b==168) && !(a==100&&b>=64&&b<=127);
        } catch(NumberFormatException e){return false;}
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);title("Serveurs eMule");
        try(var in=getAssets().open("serveurs.json")) {
            JSONObject data=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            try(var local=cache().openRead()){
                JSONObject saved=new JSONObject(new String(SearchEngine.read(local,1024*1024),java.nio.charset.StandardCharsets.UTF_8));
                if(saved.getString("date").compareTo(data.getString("date"))>=0 && saved.getJSONArray("serveurs").length()>0)data=saved;
            }catch(Exception ignored){/* A first launch uses the bundled snapshot. */}
            records=data.getJSONArray("serveurs");
            stamp=label(body,"Mesure de la sonde publique · "+pretty(data.getString("date")),16,false);
        }catch(Exception e){message("Relevé illisible.");return;}
        refresh=button(body,"Actualiser les mesures",this::refresh);
        button(body,"Voir la source du relevé",()->web(Uri.parse("https://www.emule.co.uk/servidores/servidores-emule.html")));
        filter=field(body,"Filtrer par nom, IP ou état");
        list=column();add(body,list,10);show("");
        filter.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){show(s.toString());}
            public void afterTextChanged(Editable s){}
        });
    }
    private void refresh(){
        refresh.setEnabled(false);refresh.setText("Actualisation…");
        worker.submit(()->{try{
            var uri=SearchEngine.endpoint("https://www.emule.co.uk/servidores/servidores-emule.html");
            String html=SearchEngine.request(uri,null,null,1024*1024,false).text();
            var tag=org.jsoup.Jsoup.parse(html).getElementById("native-server-snapshot");
            if(tag==null)throw new java.io.IOException();
            JSONObject feed=new JSONObject(tag.data());
            if(feed.getInt("schema_version")!=1)throw new java.io.IOException();
            String date=feed.getString("generated_at"); java.time.Instant.parse(date);
            JSONArray source=feed.getJSONArray("servers"),out=new JSONArray();
            if(source.length()>1024)throw new java.io.IOException();
            for(int i=0;i<source.length();i++){
                JSONObject row=source.getJSONObject(i);
                if(!publicV4(row.optString("ip"),row.optString("port")))continue;
                String state=switch(row.optString("status")){
                    case "responding" -> "Réponse UDP eD2k"; case "tcp_only" -> "TCP seul";
                    case "no_response" -> "Sans réponse"; default -> "État inconnu";
                };
                out.put(new JSONObject().put("nom",row.optString("name")).put("ip",row.getString("ip"))
                    .put("port",row.getInt("port")).put("etat",state).put("annuaires","Sonde publique"));
            }
            if(out.length()==0)throw new java.io.IOException();
            byte[] data=new JSONObject().put("date",date).put("serveurs",out).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            android.util.AtomicFile store=cache();var stream=store.startWrite();
            try{stream.write(data);store.finishWrite(stream);}catch(Exception failed){store.failWrite(stream);throw failed;}
            runOnUiThread(()->{if(isDestroyed())return;records=out;stamp.setText("Mesure de la sonde publique · "+pretty(date));show(filter.getText().toString());});
        }catch(Exception e){runOnUiThread(()->{if(!isDestroyed())message("Actualisation indisponible. Le dernier relevé reste affiché.");});}
        finally{runOnUiThread(()->{if(!isDestroyed()){refresh.setEnabled(true);refresh.setText("Actualiser les mesures");}});}
        });
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
    private void show(String q){
        list.removeAllViews();q=q.toLowerCase(Locale.ROOT);
        for(int i=0;i<records.length();i++){
            JSONObject row=records.optJSONObject(i);
            String name=row.optString("nom"), ip=row.optString("ip"), port=row.optString("port"), state=row.optString("etat");
            String title=(name.isEmpty()?"Serveur":name)+" · "+ip+":"+port;
            if(!(title+" "+state).toLowerCase(Locale.ROOT).contains(q))continue;
            label(list,title,18,true);label(list,state+" · "+row.optString("annuaires",""),15,false);
            if(publicV4(ip,port))button(list,"Ajouter "+ip+" à eMule",()->startActivity(mule().putExtra("partage.server",ip+":"+port).putExtra("partage.name",name)));
        }
    }
}

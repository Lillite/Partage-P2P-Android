package fr.lillite.partage;

import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class SearchActivity extends Page {
    private final ExecutorService workers=Executors.newFixedThreadPool(3);
    private final List<Future<?>> searches=new ArrayList<>();
    private final Map<String,List<SearchEngine.Result>> groups=new LinkedHashMap<>();
    private final Map<String,String> progress=new LinkedHashMap<>();
    private JSONArray profiles;
    private LinearLayout choices,results;
    private TextView status;
    private EditText query;
    private Button more;
    private int generation,page,pending;
    private String previous="";
    private final androidx.activity.result.ActivityResultLauncher<String[]> importer=registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),u->{if(u!=null)importProfile(u);});
    private final androidx.activity.result.ActivityResultLauncher<String[]> pythonImporter=registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),u->{if(u!=null)installPython(u);});
    private PeerSearch peerSearch;
    private void installPython(Uri u){
        try{
            var script=LocalPython.read(this,u);var form=column();form.setPadding(dp(20),0,dp(20),0);
            label(form,"Ce script s’exécute sur ton téléphone. Seuls les domaines HTTPS que tu autorises ci-dessous peuvent recevoir ses requêtes.",16,false);
            var domains=field(form,"Domaines autorisés, par exemple site.fr, *.site.fr");domains.setText(script.sites());
            new MaterialAlertDialogBuilder(this).setTitle("Installer "+script.module()+".py").setView(form).setNegativeButton("Annuler",null)
                .setPositiveButton("Installer sur ce téléphone",(d,w)->{try{
                    var profile=LocalPython.install(this,script,domains.getText().toString());JSONArray copy=new JSONArray(profiles.toString());
                    for(int i=copy.length()-1;i>=0;i--)if(profile.getString("name").equals(copy.getJSONObject(i).optString("name")))copy.remove(i);
                    if(copy.length()>=24)throw new IOException("Maximum 24 sources");copy.put(profile);Profiles.save(this,copy);profiles=copy;invalidateSearch();sources();
                }catch(Exception e){message("Installation impossible · "+e.getMessage());}}).show();
        }catch(Exception e){message("Script illisible · "+e.getMessage());}
    }
    private JSONObject pythonProfile(String name){
        for(int i=0;i<profiles.length();i++){var p=profiles.optJSONObject(i);if("python".equals(p.optString("type"))&&name.equals(p.optString("name")))return p;}return null;
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);title("Recherche");
        try{profiles=Profiles.load(this);}catch(Exception e){message("Les sources chiffrées du téléphone sont illisibles.");return;}
        query=field(body,"Nom du fichier, titre ou mots-clés");
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        var mule=card("Recherche eMule","Les résultats s’ouvrent dans le moteur eMule du téléphone.");
        button(mule,"Interroger Kad",()->muleSearch("kad"));
        button(mule,"Interroger les serveurs eD2k",()->muleSearch("global"));
        peerSearch=new PeerSearch(this,query);
        var indexes=card("Recherche BitTorrent","Chaque source cochée reçoit la requête.");
        choices=column();add(indexes,choices,4);sources();
        button(indexes,"Rechercher sur les sources cochées",()->search(false));
        button(indexes,"Importer un script Python (.py) sur ce téléphone",()->pythonImporter.launch(new String[]{"*/*"}));
        button(indexes,"Ajouter une source",this::configure);
        query.setOnEditorActionListener((v,id,e)->{if(id!=EditorInfo.IME_ACTION_SEARCH)return false;search(false);return true;});
        status=label(body,"",16,false);status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        results=column();add(body,results,4);
        more=button(body,"Charger la page suivante",()->search(true));more.setVisibility(android.view.View.GONE);
    }
    private String term(){
        String q=query.getText().toString().trim();
        if(q.length()<2 || q.length()>240){query.setError("Saisis entre 2 et 240 caractères.");return "";}
        return q;
    }
    private void muleSearch(String kind){
        String q=term();
        if(!q.isEmpty())startActivity(mule().putExtra("partage.query",q).putExtra("partage.type",kind));
    }
    private void sources(){
        choices.removeAllViews();
        for(int i=0;i<profiles.length();i++){
            int index=i;
            JSONObject p=profiles.optJSONObject(i);
            CheckBox b=new CheckBox(this);b.setText(p.optString("name"));b.setMinHeight(dp(48));b.setChecked(p.optBoolean("on",false));
            b.setOnCheckedChangeListener((v,on)->{try{p.put("on",on);Profiles.save(this,profiles);invalidateSearch();}catch(Exception e){message("Échec de l’enregistrement.");}});
            add(choices,b,0);
            b.setOnLongClickListener(v->{new MaterialAlertDialogBuilder(this).setMessage("Retirer « "+p.optString("name")+" » de la recherche ?")
                .setNegativeButton("Garder",null).setPositiveButton("Retirer",(d,w)->remove(index)).show();return true;});
        }
    }
    private void remove(int i){
        profiles.remove(i);try{Profiles.save(this,profiles);}catch(Exception e){message("Échec de l’enregistrement.");}
        invalidateSearch();sources();
    }
    private void configure(){
        String[] items={"Torznab · Jackett ou Prowlarr","Scripts Python de mon qBittorrent","Importer une extension JSON","Retirer une source","Essayer le script local Internet Archive","Importer un script Python (.py) sur ce téléphone"};
        new MaterialAlertDialogBuilder(this).setTitle("Sources de recherche").setItems(items,(d,i)->{
            if(i==4){installPython(null);return;}
            if(i==5){pythonImporter.launch(new String[]{"*/*"});return;}
            if(i==2){importer.launch(new String[]{"application/json","text/plain","*/*"});return;}
            if(i==3){
                String[] names=new String[profiles.length()];for(int j=0;j<names.length;j++)names[j]=profiles.optJSONObject(j).optString("name");
                new MaterialAlertDialogBuilder(this).setTitle("Retirer une source").setItems(names,(di,ix)->remove(ix)).show();return;
            }
            boolean qb=i==1;
            var form=column();form.setPadding(dp(20),0,dp(20),0);
            EditText name=field(form,"Nom de la source");
            EditText url=field(form,qb?"URL de l’interface Web qBittorrent":"URL Torznab complète (…/api)");
            EditText user=qb?field(form,"Utilisateur qBittorrent"):null;
            EditText key=field(form,qb?"Mot de passe":"Clé API");
            key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            new MaterialAlertDialogBuilder(this).setTitle(items[i]).setView(form).setNegativeButton("Annuler",null)
                .setPositiveButton("Enregistrer",(di,w)->{
                    try{var p=new JSONObject().put("type",qb?"qbittorrent":"torznab").put("name",name.getText().toString().trim()).put("url",url.getText().toString().trim());
                        if(qb)p.put("user",user.getText().toString()).put("password",key.getText().toString());else p.put("key",key.getText().toString());
                        addProfile(p);
                    }catch(Exception e){message("Source invalide. Vérifie le nom et l’adresse HTTPS.");}
                }).show();
        }).show();
    }
    private void addProfile(JSONObject p) throws Exception {
        SearchEngine.validProfile(p);
        if(profiles.length()>=24)throw new IOException("Maximum atteint");
        for(int i=0;i<profiles.length();i++)if(profiles.getJSONObject(i).getString("name").equalsIgnoreCase(p.getString("name")))
            throw new IOException("Nom déjà utilisé");
        p.put("on",true);JSONArray updated=new JSONArray(profiles.toString()).put(p);Profiles.save(this,updated);profiles=updated;
        invalidateSearch();sources();
    }
    private void importProfile(Uri uri){
        workers.submit(()->{try(var input=getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException();
            var p=new JSONObject(new String(SearchEngine.read(input,32768),StandardCharsets.UTF_8));
            var origin=SearchEngine.validProfile(p);
            runOnUiThread(()->{if(isDestroyed() || isFinishing())return;
                new MaterialAlertDialogBuilder(this).setTitle("Activer cette source ?")
                        .setMessage(p.optString("name")+"\n"+origin.getHost()+"\nType : "+p.optString("type"))
                        .setNegativeButton("Annuler",null).setPositiveButton("Activer",(d,w)->{
                            try{addProfile(p);}catch(Exception e){message("Impossible d’ajouter cette source. Vérifie son nom et son format.");}
                        }).show();});
        }catch(Exception e){runOnUiThread(()->{if(!isDestroyed())message("Fichier d’extension invalide.");});}});
    }
    private void invalidateSearch(){
        generation++;
        for(Future<?> f:searches)f.cancel(true);
        searches.clear();groups.clear();progress.clear();pending=0;page=0;previous="";
        if(results!=null){results.removeAllViews();status.setText("");more.setVisibility(android.view.View.GONE);}
    }
    private void search(boolean next) {
        String q=term();if(q.isEmpty())return;
        if(!next || !q.equals(previous))invalidateSearch();
        else if(pending>0)return;
        int token=generation;previous=q;int requestedPage=++page;
        progress.clear();more.setVisibility(android.view.View.GONE);
        List<JSONObject> selected=new ArrayList<>();
        for(int i=0;i<profiles.length();i++){
            var p=profiles.optJSONObject(i);if(p.optBoolean("on"))selected.add(p);
        }
        pending=selected.size();
        if(pending==0){status.setText("Sélectionne au moins une source.");return;}
        for(var p:selected){
            String name=p.optString("name");progress.put(name,"en cours");
            searches.add(workers.submit(()->{
                List<SearchEngine.Result> found=List.of();String detail;
                try{found="python".equals(p.optString("type"))?LocalPython.search(this,p,q,requestedPage):SearchEngine.search(p,q,requestedPage);detail=found.size()+" résultat(s)";}
                catch(InterruptedException e){Thread.currentThread().interrupt();return;}
                catch(Exception e){String m=e.getMessage();detail=(m!=null && (m.startsWith("HTTP ")||m.startsWith("Délai dépassé")||m.startsWith("Python ·"))) ? m : "source indisponible ou réponse illisible";}
                final var items=found;final var note=detail;
                runOnUiThread(()->{if(isDestroyed()||generation!=token)return;
                    for(var item:items){
                        var links=groups.computeIfAbsent(item.key(),k->new ArrayList<>());
                        if(links.stream().noneMatch(r->r.provider().equals(item.provider())&&r.url().equals(item.url())))links.add(item);
                    }
                    progress.put(name,note);pending--;render();
                });
            }));
        }
        render();
    }
    private void render(){
        var text=new StringBuilder();progress.forEach((s,t)->text.append(s).append(" · ").append(t).append("\n"));
        text.append(groups.size()).append(" résultat(s) distinct(s)");status.setText(text);
        results.removeAllViews();
        var ordered=new ArrayList<>(groups.values());
        ordered.sort(Comparator.comparingInt((List<SearchEngine.Result> list)->list.stream().mapToInt(SearchEngine.Result::seeds).max().orElse(-1)).reversed()
                .thenComparing(list->list.get(0).name(),String.CASE_INSENSITIVE_ORDER));
        for(var links:ordered){
            var best=links.get(0);int seeds=links.stream().mapToInt(SearchEngine.Result::seeds).max().orElse(-1);
            String size=best.bytes()>=0?" · "+android.text.format.Formatter.formatShortFileSize(this,best.bytes()):"";
            button(results,best.name(),()->choose(links));
            label(results,(seeds<0?"Sources complètes inconnues":seeds+" source(s) complète(s) annoncée(s)")+size+" · "+
                    String.join(", ",links.stream().map(SearchEngine.Result::provider).distinct().toArray(String[]::new)),14,false);
        }
        more.setVisibility(pending==0 && !groups.isEmpty()?android.view.View.VISIBLE:android.view.View.GONE);
    }
    private void choose(List<SearchEngine.Result> links){
        String[] names=links.stream().map(r->r.provider()+" · "+(SearchEngine.torrentMagnet(r.url())?"magnet":Uri.parse(r.url()).getHost())).toArray(String[]::new);
        new MaterialAlertDialogBuilder(this).setTitle(links.get(0).name()).setItems(names,(d,i)->open(links.get(i))).setNegativeButton("Annuler",null).show();
    }
    private final okhttp3.OkHttpClient metadataHttp=PythonJob.publicClient();
    private void open(SearchEngine.Result row){
        if(SearchEngine.torrentMagnet(row.url())){torrent(Uri.parse(row.url()));return;}
        status.setText("Lecture des métadonnées du torrent…");
        workers.submit(()->{
            try{
                String address=row.url();byte[] bytes=null;JSONObject plugin=pythonProfile(row.provider());
                if(plugin!=null){JSONObject reply=LocalPython.resolve(this,plugin,address);
                    if(reply.has("torrent"))bytes=android.util.Base64.decode(reply.getString("torrent"),android.util.Base64.DEFAULT);
                    else{address=reply.getString("url");if(SearchEngine.torrentMagnet(address)){Uri m=Uri.parse(address);runOnUiThread(()->{if(!isDestroyed())torrent(m);});return;}
                    }
                }
                URI u=bytes==null?SearchEngine.endpoint(address):null;
                for(int i=0;bytes==null && i<5;i++){
                    SearchEngine.Response r;
                    if(plugin!=null){
                        if(!"https".equals(u.getScheme())||!LocalPython.permitted(LocalPython.hosts(plugin),u.getHost()))
                            throw new IOException("Domaine du téléchargement non autorisé");
                        try(var response=metadataHttp.newCall(new okhttp3.Request.Builder().url(u.toString()).build()).execute()){
                            if(response.isRedirect())r=new SearchEngine.Response(new byte[0],null,response.header("Location"),response.code());
                            else if(response.isSuccessful() && response.body()!=null)r=new SearchEngine.Response(SearchEngine.read(response.body().byteStream(),12*1024*1024),null,null,response.code());
                            else throw new IOException("Téléchargement HTTP "+response.code());
                        }
                    }else r=SearchEngine.request(u,null,null,12*1024*1024,true);
                    if(r.location()==null){bytes=r.body();break;}
                    if(SearchEngine.torrentMagnet(r.location())){Uri m=Uri.parse(r.location());runOnUiThread(()->{if(!isDestroyed())torrent(m);});return;}
                    URI target=SearchEngine.endpoint(u.resolve(r.location()).toString());

                    if(!SearchEngine.sameOrigin(u,target) && (!"https".equals(target.getScheme()) || target.getHost().equals("localhost") || target.getHost().equals("127.0.0.1")))
                        throw new IOException("Redirection refusée");
                    u=target;
                }
                if(bytes==null || bytes.length<2 || bytes[0]!='d')throw new IOException("Métadonnées indisponibles");
                new org.libtorrent4j.TorrentInfo(bytes);
                File dir=new File(getCacheDir(),"imports");if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                File[] old=dir.listFiles();if(old!=null)for(File f:old)if(f.lastModified()<System.currentTimeMillis()-86400000L)f.delete();
                File file=File.createTempFile("metadata-",".torrent",dir);Files.write(file.toPath(),bytes);
                Uri uri=FileProvider.getUriForFile(this,getPackageName()+".provider",file);
                runOnUiThread(()->{if(!isDestroyed())torrent(uri);});
            }catch(Exception e){runOnUiThread(()->{if(!isDestroyed())message("Ce résultat ne fournit pas de métadonnées BitTorrent accessibles. Tu peux essayer une autre source du résultat.");});}
        });
    }
    @Override protected void onResume(){super.onResume();if(peerSearch!=null)peerSearch.resume();}
    @Override protected void onPause(){if(peerSearch!=null)peerSearch.pause();super.onPause();}
    @Override protected void onDestroy(){generation++;workers.shutdownNow();super.onDestroy();}
}

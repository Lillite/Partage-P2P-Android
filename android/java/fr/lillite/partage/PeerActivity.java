package fr.lillite.partage;

import android.os.*;
import android.content.*;
import android.text.InputType;
import android.widget.*;
import java.util.*;
import org.json.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class PeerActivity extends Page {
    static final Map<String,String> TITLES=Map.of("dc","Hubs Direct Connect","g1","Gnutella","g2","Gnutella2","soul","Soulseek","ipfs","IPFS","i2p","Routeur I2P","hyphanet","Hyphanet");
    private String kind,key="",lastView="";
    private SharedPreferences prefs;
    private I2pIndex index;
    private EditText address,nick,password,publicIP,port,query,filename;
    private TextView status;private LinearLayout list;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){public void run(){render();timer.postDelayed(this,850);}};
    private final androidx.activity.result.ActivityResultLauncher<String[]> sharePicker=registerForActivityResult(
        new androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),files->{
            if(files.isEmpty())return;
            var context=getApplicationContext();
            new Thread(()->{
                int added=0;String error="";
                for(var file:files)try{DcShares.copy(context,file);added++;}catch(Exception e){error=MobileService.explain(e);break;}
                DcShares.refresh(context);String result=added+" fichier(s) ajouté(s) au partage DC"+(error.isEmpty()?"":" · "+error);
                runOnUiThread(()->{if(!isDestroyed())message(result);});
            },"Copie-partage-DC").start();
        });
    private void sharedFiles(){
        try{
            var dir=DcShares.folder(this);String[] files=dir.list();
            if(files==null || files.length==0){message("Aucun fichier partagé sur les hubs DC.");return;}
            Arrays.sort(files,String.CASE_INSENSITIVE_ORDER);
            new MaterialAlertDialogBuilder(this).setTitle("Fichiers partagés sur les hubs DC").setItems(files,(dialog,position)->{
                String name=files[position];new MaterialAlertDialogBuilder(this).setTitle(name)
                    .setMessage("Retirer la copie partagée du téléphone ? Le fichier choisi lors de l’importation est conservé.")
                    .setNegativeButton("Annuler",null).setPositiveButton("Retirer",(d,w)->{
                        try{java.nio.file.Files.delete(new java.io.File(dir,name).toPath());DcShares.refresh(this);}
                        catch(Exception e){message(MobileService.explain(e));}
                    }).show();
            }).setNegativeButton("Fermer",null).show();
        }catch(Exception e){message(MobileService.explain(e));}
    }
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);kind=getIntent().getStringExtra("network");if(kind==null||!TITLES.containsKey(kind)){finish();return;}
        title(TITLES.get(kind));prefs=getSharedPreferences("partage_mobile_hubs",0);
        String preset=switch(kind){case "g1","g2"->"https://skulls.gwc.dyslexicfish.net/skulls.php";case "soul"->"server.slsknet.org:2242";default->"";};
        String summary=switch(kind){
            case "dc"->"Rejoins un hub ADC, ADCS, NMDC ou NMDCS. Le mode passif convient aux téléphones derrière un routeur.";
            case "g1","g2"->"Indique un cache HTTPS ou l’adresse hôte:port d’un pair. Les résultats proviennent des requêtes envoyées sur ce réseau.";
            case "soul"->"Utilise ton identifiant Soulseek. Ce réseau transmet les identifiants au serveur selon son protocole.";
            case "ipfs"->"Le nœud Kubo du téléphone cherche les fournisseurs du CID et récupère les blocs.";
            case "hyphanet"->"Démarre le nœud Hyphanet sur ce téléphone. Une clé ou un index publié permet de retrouver un fichier.";
            default->"Le routeur i2pd s’exécute ici. Son démarrage configure le port SAM de BitTorrent et désactive les connexions mixtes.";};
        var c=card("Connexion",summary);
        if(Set.of("dc","g1","g2","soul").contains(kind)){
            address=field(c,kind.equals("dc")?"Adresse du hub, par exemple adcs://hôte:port":"Adresse de connexion");address.setText(prefs.getString(kind+".address",preset));
            if(kind.equals("dc")){
                button(c,"Hubs mémorisés",()->{var names=new TreeSet<>(prefs.getStringSet("dc.bookmarks",Set.of()));String[] a=names.toArray(new String[0]);if(a.length==0){message("Aucun hub mémorisé.");return;}new MaterialAlertDialogBuilder(this).setItems(a,(d,i)->{address.setText(a[i]);key=MobileService.key(kind,a[i]);lastView="";render();}).show();});
            }
            if(kind.equals("dc")||kind.equals("soul")){
                nick=field(c,"Pseudonyme");nick.setText(prefs.getString(kind+".nick",kind.equals("dc")?"Partage"+Integer.toHexString(UUID.randomUUID().hashCode()):""));
                password=field(c,kind.equals("soul")?"Mot de passe Soulseek":"Mot de passe du hub, si requis");password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            }
            if(kind.equals("dc")){
                button(c,"Choisir des fichiers à partager sur mes hubs DC",()->sharePicker.launch(new String[]{"*/*"}));
                button(c,"Gérer les copies partagées",this::sharedFiles);
                var mode=new CheckBox(this);mode.setText("Mode actif · ports entrants accessibles");mode.setMinHeight(dp(48));add(c,mode,4);
                publicIP=field(c,"IPv4 publique annoncée");port=field(c,"Port TCP et UDP (TLS utilise le suivant)");port.setInputType(InputType.TYPE_CLASS_NUMBER);port.setText("41000");publicIP.setVisibility(8);port.setVisibility(8);
                mode.setOnCheckedChangeListener((v,on)->{publicIP.setVisibility(on?0:8);port.setVisibility(on?0:8);});
            }
        }
        key=MobileService.key(kind,address==null?"":address.getText().toString().trim());
        if(kind.equals("hyphanet"))button(c,"Ouvrir le nœud Hyphanet sur ce téléphone",()->{
            var intent=getPackageManager().getLaunchIntentForPackage("org.freenetproject.mobile");
            if(intent!=null)startActivity(intent);else web(android.net.Uri.parse("https://f-droid.org/packages/org.freenetproject.mobile/"));});
        button(c,kind.equals("dc")?"Se connecter à ce hub":kind.equals("ipfs")||kind.equals("i2p")?"Démarrer sur ce téléphone":"Se connecter",this::connect);
        button(c,"Déconnecter",()->issue("stop",null,null));
        status=label(c,"",16,false);status.setAccessibilityLiveRegion(1);
        if(kind.equals("ipfs")||kind.equals("hyphanet")){
            var f=card("Télécharger dans le téléphone","Les fichiers terminés apparaissent dans Téléchargements/Partage P2P.");
            query=field(f,kind.equals("ipfs")?"CID ou CID/chemin":"Clé CHK, SSK, USK ou KSK");filename=field(f,"Nom du fichier à enregistrer, facultatif");
            button(f,"Télécharger le fichier",()->issue("get","id",query.getText().toString().trim()));
            if(kind.equals("hyphanet"))button(f,"Ouvrir les index locaux dans FProxy",()->web(android.net.Uri.parse("http://127.0.0.1:8888/")));
        }else if(kind.equals("dc")){
            button(c,"Ouvrir le salon du hub",()->{var s=MobileService.sessions.get(key);if(s==null){connect();}else room(s.address);});
        }else if(!kind.equals("i2p")){
            var f=card("Recherche sur le réseau","Sélectionne un résultat pour l’enregistrer dans Téléchargements/Partage P2P.");
            query=field(f,"Nom du fichier");button(f,"Rechercher",()->{
                String term=query.getText().toString().trim();if(term.length()<2||term.length()>180){query.setError("De 2 à 180 caractères");return;}issue("search","query",term);});
        }else {index=new I2pIndex(this);button(c,"Ouvrir mes torrents",()->torrent(null));}
        list=column();add(body,list,8);
        if(kind.equals("dc") && b==null){var s=MobileService.sessions.get(key);if(s!=null && s.connected)room(s.address);}
    }
    private static String base32(byte[] bytes){
        String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";StringBuilder out=new StringBuilder();int value=0,bits=0;
        for(byte b:bytes){value=(value<<8)|(b&255);bits+=8;while(bits>=5){bits-=5;out.append(alphabet.charAt((value>>bits)&31));}}
        if(bits>0)out.append(alphabet.charAt((value<<(5-bits))&31));return out.toString();
    }
    private void room(String address){
        startActivity(new Intent(this,HubRoomActivity.class).putExtra("address",address));
    }
    private void connect(){
        try{
            String a=address==null?"":address.getText().toString().trim();
            if(address!=null && (a.isEmpty()||a.length()>1024)){address.setError("Adresse requise");return;}
            if(kind.equals("dc") && !a.contains("://")){a="dchub://"+a;address.setText(a);}
            if(kind.equals("dc")&&!a.matches("(?i)(adc|adcs|dchub|nmdc|nmdcs)://[^/?#@\\s]+/?")){address.setError("Utilise adc://, adcs://, dchub://, nmdc:// ou nmdcs://");return;}
            var cmd=new JSONObject().put("op","open").put("network",kind).put("address",a);
            if(nick!=null){String n=nick.getText().toString().trim();if(!n.matches("[^\\s|$<>]{1,60}")){nick.setError("Pseudonyme invalide");return;}String pw=password.getText().toString();
                if(kind.equals("soul")&&pw.isBlank()){password.setError("Mot de passe requis");return;}cmd.put("nick",n).put("password",pw);prefs.edit().putString(kind+".nick",n).apply();}
            if(kind.equals("dc")){
                String pid=prefs.getString("dc.pid",null);if(pid==null){byte[] b=new byte[24];new java.security.SecureRandom().nextBytes(b);pid=base32(b);prefs.edit().putString("dc.pid",pid).apply();}
                cmd.put("pid",pid);if(publicIP.getVisibility()==0){String ip=publicIP.getText().toString().trim();int p=Integer.parseInt(port.getText().toString());if(!android.util.Patterns.IP_ADDRESS.matcher(ip).matches()||p<1024||p>65534)throw new IllegalArgumentException();cmd.put("publicIP",ip).put("port",p);}
                Set<String> hubs=new HashSet<>(prefs.getStringSet("dc.bookmarks",Set.of()));if(hubs.size()<100)hubs.add(a);prefs.edit().putStringSet("dc.bookmarks",hubs).apply();
            }
            if(address!=null)prefs.edit().putString(kind+".address",a).apply();key=MobileService.key(kind,a);lastView="";MobileService.send(this,cmd);if(kind.equals("dc"))room(a);
        }catch(Exception e){message("Paramètres de connexion invalides · "+MobileService.explain(e));}
    }
    private void issue(String op,String field,String value){
        try{
            var s=MobileService.sessions.get(key);if(s==null){message("Démarre d’abord la connexion.");return;}
            JSONObject cmd=new JSONObject().put("op",op).put("network",kind).put("address",s.address);
            if(field!=null)cmd.put(field,value);if(filename!=null)cmd.put("name",filename.getText().toString().trim());MobileService.send(this,cmd);
        }catch(Exception e){message(MobileService.explain(e));}
    }
    private void render(){
        var s=MobileService.sessions.get(key);String drawn=s==null?key+"-":key+" "+System.identityHashCode(s)+" "+s.rev.get();
        if(drawn.equals(lastView))return;lastView=drawn;list.removeAllViews();status.setText(s==null?"Déconnecté":s.status);
        if(s==null || kind.equals("dc"))return;if(!s.lastFile.isEmpty())button(list,"Ouvrir le dernier fichier enregistré",()->{try{startActivity(new Intent(Intent.ACTION_VIEW).setData(android.net.Uri.parse(s.lastFile)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));}catch(ActivityNotFoundException e){message("Le fichier est dans Téléchargements/Partage P2P.");}});
        var hits=s.results();if(!hits.isEmpty())label(list,hits.size()+" résultat(s)",18,true);
        for(JSONObject hit:hits){String name=hit.optString("name");button(list,name+" · "+android.text.format.Formatter.formatShortFileSize(this,hit.optLong("size"))+" · "+hit.optString("peer"),()->new MaterialAlertDialogBuilder(this).setTitle(name).setMessage("Enregistrer ce fichier dans Téléchargements/Partage P2P ?").setNegativeButton("Annuler",null).setPositiveButton("Télécharger",(d,w)->issue("get","id",hit.optString("id"))).show());}
    }
    @Override protected void onResume(){super.onResume();timer.post(tick);}
    @Override protected void onDestroy(){if(index!=null)index.close();super.onDestroy();}
    @Override protected void onPause(){timer.removeCallbacks(tick);super.onPause();}
}

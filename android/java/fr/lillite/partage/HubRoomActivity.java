package fr.lillite.partage;

import android.os.*;
import android.content.*;
import android.graphics.Typeface;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.text.*;
import android.widget.*;
import androidx.activity.OnBackPressedCallback;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import org.json.*;
import java.util.*;

public final class HubRoomActivity extends Page {
    private static final String[] TABS={"Hub","Membres","Fichiers","Discussion","Recherche"};
    private record Row(String title,String detail,Runnable action){}
    private final ArrayList<Row> rows=new ArrayList<>();
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable(){public void run(){render(false);timer.postDelayed(this,550);}};
    private String address,key,filter="",privatePeer="",browsed="",searchDraft="",publicDraft="",privateDraft="",stamp="";
    private int section;
    private long opened;
    private TabLayout tabs;
    private TextView heading,state,empty;
    private LinearLayout tools;
    private EditText input;
    private ListView list;
    private BaseAdapter adapter;
    @Override boolean useFixedPane(){return true;}
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        address=getIntent().getStringExtra("address");if(address==null){finish();return;}
        key=MobileService.key("dc",address);opened=SystemClock.elapsedRealtime();
        if(b!=null){section=b.getInt("section");filter=b.getString("filter","");privatePeer=b.getString("private","");browsed=b.getString("browsed","");searchDraft=b.getString("search","");publicDraft=b.getString("publicDraft","");privateDraft=b.getString("privateDraft","");}
        setTitle("Salon Direct Connect");heading=label(body,address,23,true);heading.setAccessibilityHeading(true);
        state=label(body,"Connexion au hub…",15,false);state.setAccessibilityLiveRegion(1);
        tabs=new TabLayout(this);tabs.setTabMode(TabLayout.MODE_SCROLLABLE);tabs.setTabGravity(TabLayout.GRAVITY_START);add(body,tabs,4);
        for(String text:TABS)tabs.addTab(tabs.newTab().setText(text),false);
        tools=column();add(body,tools,0);
        empty=label(body,"",16,false);
        list=new ListView(this);list.setDividerHeight(dp(1));body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        adapter=new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Object getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public boolean areAllItemsEnabled(){return false;}
            public boolean isEnabled(int i){return rows.get(i).action()!=null;}
            public View getView(int i,View old,ViewGroup parent){
                LinearLayout item=(LinearLayout)old;
                if(item==null){item=column();item.setPadding(dp(10),dp(8),dp(10),dp(8));item.setMinimumHeight(dp(54));label(item,"",17,true);label(item,"",15,false);}
                Row row=rows.get(i);TextView title=(TextView)item.getChildAt(0),detail=(TextView)item.getChildAt(1);
                title.setText(row.title());detail.setText(row.detail());detail.setVisibility(row.detail().isEmpty()?View.GONE:View.VISIBLE);
                return item;
            }
        };
        list.setAdapter(adapter);list.setOnItemClickListener((v,row,i,id)->{Runnable action=rows.get(i).action();if(action!=null)action.run();});
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener(){
            public void onTabSelected(TabLayout.Tab tab){section=tab.getPosition();controls();render(true);list.setSelection(0);}
            public void onTabUnselected(TabLayout.Tab tab){}
            public void onTabReselected(TabLayout.Tab tab){}
        });
        tabs.getTabAt(section).select();
        getOnBackPressedDispatcher().addCallback(this,new OnBackPressedCallback(true){public void handleOnBackPressed(){
            var s=session();
            if(section==2 && s!=null && !s.hub.folder.equals("/"))browse(browsed,parent(s.hub.folder),0,false);
            else if(section==2)tab(1);
            else if(section==3 && !privatePeer.isEmpty())discussion("");
            else if(section!=0)tab(0);else finish();
        }});
    }
    private void tab(int n){tabs.getTabAt(n).select();}
    private MobileService.Session session(){return MobileService.sessions.get(key);}
    private static String parent(String path){int slash=path.lastIndexOf('/');return slash<=0?"/":path.substring(0,slash);}
    private String size(long n){return android.text.format.Formatter.formatShortFileSize(this,n);}
    private void controls(){
        tools.removeAllViews();input=null;
        if(section==1 || section==3 || section==4){
            String hint=section==1?"Filtrer les pseudonymes":section==4?"Nom du fichier":privatePeer.isEmpty()?"Message public":"Message privé à "+privatePeer;
            input=field(tools,hint);input.setText(section==1?filter:section==4?searchDraft:privatePeer.isEmpty()?publicDraft:privateDraft);
            input.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int a,int c,int f){}
                public void afterTextChanged(Editable s){}
                public void onTextChanged(CharSequence value,int a,int b,int c){
                    if(section==1){filter=value.toString();render(true);}
                    else if(section==4)searchDraft=value.toString();
                    else if(privatePeer.isEmpty())publicDraft=value.toString();else privateDraft=value.toString();
                }
            });
            if(section!=1){
                button(tools,section==4?"Rechercher dans ce hub":privatePeer.isEmpty()?"Envoyer au salon":"Envoyer en privé",this::submit);
                input.setImeOptions(section==4?EditorInfo.IME_ACTION_SEARCH:EditorInfo.IME_ACTION_SEND);
                input.setOnEditorActionListener((v,id,e)->{if(id!=EditorInfo.IME_ACTION_SEARCH && id!=EditorInfo.IME_ACTION_SEND)return false;submit();return true;});
            }
        }
        stamp="";
    }
    private boolean issue(String op,String...args){
        var s=session();if(s==null || !s.connected){message("La connexion au hub doit être établie.");return false;}
        try{JSONObject c=new JSONObject().put("network","dc").put("address",address).put("op",op);
            for(int i=0;i<args.length;i+=2)c.put(args[i],args[i+1]);
            MobileService.send(this,c);return true;
        }catch(Exception e){message(MobileService.explain(e));return false;}
    }
    private void submit(){
        String value=input.getText().toString().trim();if(value.isEmpty()){input.setError("Saisis un texte");return;}
        if(section==4){if(value.length()<2 || value.length()>180){input.setError("De 2 à 180 caractères");return;}issue("search","query",value);}
        else if(issue(privatePeer.isEmpty()?"say":"pm","peer",privatePeer,"message",value))input.setText("");
    }
    private void browse(String peer,String folder,int offset,boolean refresh){
        var s=session();if(s==null || !s.connected){message("Connexion interrompue");return;}
        try{
            var cmd=new JSONObject().put("network","dc").put("op","browse").put("address",address)
                .put("peer",peer).put("folder",folder).put("offset",offset).put("refresh",refresh);
            browsed=peer;MobileService.send(this,cmd);
            if(section!=2)tab(2);else render(true);
        }catch(Exception e){message(MobileService.explain(e));}
    }
    private void findAction(String exclude){
        row("Trouver un partage accessible","Essayer jusqu’à quatre membres de ce hub et ouvrir la première liste contenant des fichiers ou dossiers.",()->issue("findlist","peer",exclude));
    }
    private void discussion(String peer){if(!peer.equals(privatePeer))privateDraft="";privatePeer=peer;if(section!=3)tab(3);else{controls();render(true);}}
    private void row(String title,String detail,Runnable action){rows.add(new Row(title,detail,action));}
    private void member(String peer){
        var s=session();if(s==null)return;
        new MaterialAlertDialogBuilder(this).setTitle(peer).setItems(new String[]{"Parcourir les fichiers partagés","Écrire en privé"},(d,i)->{
            if(i==0)browse(peer,"/",0,false);else discussion(peer);
        }).setNegativeButton("Fermer",null).show();
    }
    private void download(String name,Runnable action){
        new MaterialAlertDialogBuilder(this).setTitle(name).setMessage("Enregistrer dans Téléchargements/Partage P2P ?")
            .setPositiveButton("Télécharger",(d,w)->action.run()).setNegativeButton("Annuler",null).show();
    }
    private void render(boolean force){
        var s=session();
        if(s==null){
            boolean waiting=SystemClock.elapsedRealtime()-opened<4000;String mark="absent"+waiting+section;
            if(!force && mark.equals(stamp))return;stamp=mark;rows.clear();
            state.setText(waiting?"Connexion en cours…":"Session fermée");empty.setText(waiting?"En attente de la réponse du hub…":"Reviens aux paramètres pour te reconnecter.");empty.setVisibility(View.VISIBLE);
            if(!waiting)row("Paramètres de connexion",address,this::finish);adapter.notifyDataSetChanged();return;
        }
        HubState h=s.hub;
        synchronized(h){
            long part=switch(section){case 0->h.rosterRev+h.chatRev+h.transfersRev;case 1->h.rosterRev;case 2->h.filesRev;case 3->h.chatRev;default->s.rev.get();};
            String mark=section+"|"+part+"|"+h.infoRev+"|"+s.rev.get()+"|"+s.connected+"|"+s.stopped.get()+"|"+System.identityHashCode(s);
            if(!force && mark.equals(stamp))return;stamp=mark;
            String title=h.info.getOrDefault("name",address);
            if(!heading.getText().toString().equals(title))heading.setText(title);
            String line=s.connected?(s.status.startsWith("Connecté")?"Connecté · "+h.members.size()+" membre(s)":s.status):s.status;
            if(!state.getText().toString().equals(line))state.setText(line);
            rows.clear();String fallback="";
            if(!s.connected){
                boolean ended=s.stopped.get();
                fallback=address;
                if(ended && s.openRequest!=null)row("Réessayer la connexion","Reprendre avec les mêmes paramètres",()->{
                    try{MobileService.send(this,new JSONObject(s.openRequest));}catch(Exception e){message(MobileService.explain(e));}
                });
                if(!ended)row("Annuler la connexion","Arrêter cette tentative",()->{
                    try{MobileService.send(this,new JSONObject().put("network","dc").put("address",address).put("op","stop"));finish();}
                    catch(Exception e){message(MobileService.explain(e));}
                });
                row("Paramètres de connexion",address,this::finish);
            }else switch(section){
                case 0 -> {
                    String topic=h.info.getOrDefault("topic",h.info.getOrDefault("description",""));
                    if(!topic.isBlank())row("Sujet du hub",topic,null);
                    row("Membres · "+h.members.size(),"Voir les utilisateurs et parcourir leurs fichiers",()->tab(1));
                    row("Rechercher un fichier","Interroger les membres de ce hub",()->tab(4));
                    JSONObject last=null;for(JSONObject m:h.chat)if(m.optString("type").equals("chat"))last=m;
                    row("Discussion publique",last==null?"Ouvrir le salon":last.optString("peer")+" · "+last.optString("detail"),()->discussion(""));
                    LinkedHashSet<String> correspondents=new LinkedHashSet<>();
                    for(var it=h.chat.descendingIterator();it.hasNext();){var m=it.next();if(!m.optString("type").equals("chat"))correspondents.add(m.optString("peer"));}
                    for(String nick:correspondents)row("Conversation · "+nick,"Messages privés",()->discussion(nick));
                    for(String transfer:h.transfers.values())row(transfer,"",null);
                    if(!s.lastFile.isEmpty())row("Ouvrir le dernier téléchargement","Téléchargements/Partage P2P",()->{try{startActivity(new Intent(Intent.ACTION_VIEW).setData(android.net.Uri.parse(s.lastFile)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));}catch(ActivityNotFoundException e){message("Le fichier est dans Téléchargements/Partage P2P.");}});
                    row("Adresse du hub",address+"  "+h.info.getOrDefault("software",""),null);
                    row("Quitter le hub","Fermer cette connexion",()->new MaterialAlertDialogBuilder(this).setMessage("Te déconnecter de ce hub ?")
                        .setNegativeButton("Annuler",null).setPositiveButton("Quitter",(d,w)->{issue("stop");finish();}).show());
                }
                case 1 -> {
                    String needle=filter.toLowerCase(Locale.ROOT);
                    for(var item:h.members.entrySet()){String nick=item.getKey();if(!nick.toLowerCase(Locale.ROOT).contains(needle))continue;
                        var m=item.getValue();row(nick,(m.optString("role")+"  "+m.optString("mode")+"  "+size(m.optLong("size"))+" partagés").trim(),()->member(nick));}
                    fallback=filter.isEmpty()?"Le hub n’a encore annoncé aucun membre.":"Aucun pseudonyme ne correspond.";
                }
                case 2 -> {
                    browsed=h.owner;
                    if(h.info.containsKey("warning"))row("Dernier avertissement du hub",h.info.get("warning"),null);
                    if(!h.findStatus.isEmpty())row(h.findStatus,"",null);
                    if(h.finding){row("Arrêter la recherche","",()->issue("stopfind"));break;}
                    if(browsed.isEmpty()){findAction("");row("Choisir un membre","Ouvrir sa liste de fichiers",()->tab(1));break;}
                    boolean current=browsed.equals(h.owner);
                    row(browsed,current?h.folder:"Réception de la liste…",null);
                    if(current && !h.folder.equals("/"))row("Dossier parent",parent(h.folder),()->browse(browsed,parent(h.folder),0,false));
                    if(current && !h.fileStatus.isEmpty())row(h.fileStatus,"",null);
                    if(current && h.fileStatus.isEmpty()){
                        if(h.total==0)row("Ce dossier est vide","",null);
                        String folder=h.folder,nick=browsed;int offset=h.offset;
                        if(offset>0)row("Page précédente","",()->browse(nick,folder,Math.max(0,offset-80),false));
                        for(int i=0;i<h.rows.length();i++){var e=h.rows.optJSONObject(i);if(e==null)continue;String n=e.optString("name");
                            if(e.optBoolean("dir"))row(n,"Dossier",()->browse(nick,(folder.equals("/")?"/":folder+"/")+n,0,false));
                            else row(n,size(e.optLong("size"))+" · Télécharger",()->download(n,()->issue("getlisted","peer",nick,"folder",folder,"name",n,"id",e.optString("hash"))));}
                        if(offset+h.rows.length()<h.total)row("Page suivante",(offset+h.rows.length())+" sur "+h.total,()->browse(nick,folder,offset+80,false));
                    }
                    if(current && !h.fileStatus.isEmpty() && !h.fileStatus.startsWith("Réception"))findAction(browsed);
                    row("Actualiser la liste",browsed,()->browse(browsed,"/",0,true));
                }
                case 3 -> {
                    if(!privatePeer.isEmpty())row("Revenir à la discussion publique","Conversation privée avec "+privatePeer,()->discussion(""));
                    for(var it=h.chat.descendingIterator();it.hasNext();){var m=it.next();String chatType=m.optString("type"),who=m.optString("peer");
                        if(privatePeer.isEmpty()?!chatType.equals("chat"):chatType.equals("chat")||!who.equals(privatePeer))continue;
                        row(chatType.equals("sentpm")?"Moi":who,m.optString("detail"),null);}
                    fallback="Aucun message public reçu depuis ta connexion.";
                }
                case 4 -> {
                    for(var hit:s.results()){String n=hit.optString("name");row(n,hit.optString("peer")+" · "+size(hit.optLong("size")),()->download(n,()->issue("get","id",hit.optString("id"))));}
                    fallback=s.lastQuery.isEmpty()?"Saisis un titre ou un nom de fichier.":"Aucun résultat reçu pour « "+s.lastQuery+" » pour le moment.";
                }
            }
            empty.setText(fallback);empty.setVisibility((!s.connected || rows.isEmpty())?View.VISIBLE:View.GONE);adapter.notifyDataSetChanged();
        }
    }
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putInt("section",section);b.putString("filter",filter);b.putString("private",privatePeer);b.putString("browsed",browsed);b.putString("search",searchDraft);b.putString("publicDraft",publicDraft);b.putString("privateDraft",privateDraft);}
    @Override protected void onResume(){super.onResume();timer.post(tick);}
    @Override protected void onPause(){timer.removeCallbacks(tick);super.onPause();}
}

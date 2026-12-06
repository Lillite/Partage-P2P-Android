package fr.lillite.partage;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.*;
import java.util.*;
import org.json.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Federate the user's query only across the peer sessions already opened on the phone. */
final class PeerSearch {
    private final SearchActivity page;
    private final EditText term;
    private final TextView summary;
    private final LinearLayout matches;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Map<String,MobileService.Session> targets=new LinkedHashMap<>();
    private String current="",stamp="";
    private final Runnable tick=new Runnable(){
        public void run(){render();timer.postDelayed(this,900);}
    };
    PeerSearch(SearchActivity page,EditText term){
        this.page=page;this.term=term;
        var box=page.card("Recherche sur les réseaux connectés","Envoie le titre aux hubs DC et aux sessions Gnutella, Gnutella2 et Soulseek que tu as ouverts.");
        page.button(box,"Rechercher sur mes réseaux connectés",this::search);
        page.button(box,"Choisir ou connecter un réseau",()->page.startActivity(new Intent(page,NodesActivity.class)));
        summary=page.label(box,"",16,false);summary.setAccessibilityLiveRegion(1);
        matches=page.column();page.add(box,matches,4);
    }
    void resume(){timer.removeCallbacks(tick);timer.post(tick);}
    void pause(){timer.removeCallbacks(tick);}
    private void search(){
        String value=term.getText().toString().trim();
        if(value.length()<2 || value.length()>180){term.setError("De 2 à 180 caractères");return;}
        targets.clear();stamp="";current=value;
        for(var s:MobileService.sessions.values())if(s.connected && Set.of("dc","g1","g2","soul").contains(s.kind))targets.put(s.key,s);
        if(targets.isEmpty()){matches.removeAllViews();summary.setText("Aucun de ces réseaux n’est connecté. Ouvre « Choisir ou connecter un réseau ».");return;}
        for(var s:targets.values())try{command(s,"search","query",value);}catch(Exception e){page.message(MobileService.explain(e));}
        render();
    }
    private void command(MobileService.Session s,String op,String field,String value)throws Exception{
        MobileService.send(page,new JSONObject().put("op",op).put("network",s.kind).put("address",s.address).put(field,value));
    }
    private void render(){
        if(targets.isEmpty())return;
        StringBuilder state=new StringBuilder();for(var s:targets.values())state.append(s.rev.get()).append('/').append(s.connected).append(' ');
        if(stamp.contentEquals(state))return;stamp=state.toString();
        matches.removeAllViews();int count=0;
        for(var s:targets.values()){
            String network=PeerActivity.TITLES.get(s.kind)+" · "+s.address;
            if(!s.connected){page.label(matches,network+" · "+s.status,15,false);continue;}
            if(!s.lastQuery.equals(current))continue;
            var rows=s.results();count+=rows.size();
            if(rows.isEmpty())continue;
            page.label(matches,network+" · "+rows.size()+" résultat(s)",17,true);
            for(JSONObject r:rows){
                String name=r.optString("name");String description=name+" · "+android.text.format.Formatter.formatShortFileSize(page,r.optLong("size"))+" · "+r.optString("peer");
                page.button(matches,description,()->new MaterialAlertDialogBuilder(page).setTitle(name)
                    .setMessage("Télécharger depuis "+network+" dans Téléchargements/Partage P2P ?")
                    .setPositiveButton("Télécharger",(d,w)->{
                        try{command(s,"get","id",r.getString("id"));}catch(Exception e){page.message(MobileService.explain(e));}
                    }).setNegativeButton("Annuler",null).show());
            }
        }
        summary.setText(count+" résultat(s) sur "+targets.size()+" session(s) interrogée(s)");
    }
}

package fr.lillite.partage;

import java.util.*;
import org.json.*;

/** One live room per connection. No chat or peer history is written to storage. */
final class HubState {
    final TreeMap<String,JSONObject> members=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    final Map<String,String> info=new HashMap<>();
    final ArrayDeque<JSONObject> chat=new ArrayDeque<>();
    final LinkedHashMap<String,String> transfers=new LinkedHashMap<>();
    long rosterRev, chatRev, filesRev, infoRev, transfersRev;
    String owner="",folder="/",fileStatus="";
    String findStatus="";
    boolean finding;
    int offset,total;
    JSONArray rows=new JSONArray();
    synchronized boolean accept(JSONObject e){
        String peer=e.optString("peer"),type=e.optString("type"),msg=e.optString("detail");
        switch(type){
            case "member" -> {members.put(peer,e);rosterRev++;}
            case "left" -> {members.remove(peer);rosterRev++;}
            case "hubinfo" -> {info.put(e.optString("name"),msg);infoRev++;}
            case "chat","private","sentpm" -> {if(chat.size()>=300)chat.removeFirst();chat.addLast(e);chatRev++;}
            case "finding","findend" -> {
                finding=type.equals("finding");findStatus=msg;
                if(finding){owner=peer;fileStatus="Réception de la liste…";folder="/";rows=new JSONArray();total=offset=0;}
                else if(!msg.isEmpty()){owner="";folder="/";rows=new JSONArray();fileStatus="";total=offset=0;}
                filesRev++;
            }
            case "listwait","listfail","folder" -> {
                if(!finding && !type.equals("listfail"))findStatus="";
                owner=peer;fileStatus=type.equals("listwait")?"Réception de la liste de "+peer+"…":type.equals("listfail")?msg:"";
                folder=e.optString("path","/");offset=e.optInt("offset");total=e.optInt("total");
                rows=e.optJSONArray("rows");if(rows==null)rows=new JSONArray();filesRev++;
            }
            default -> {return false;}
        }
        return true;
    }
    synchronized void transfer(String id,String text){
        transfers.put(id,text);while(transfers.size()>100)transfers.remove(transfers.keySet().iterator().next());transfersRev++;
    }
}

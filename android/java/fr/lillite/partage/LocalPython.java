package fr.lillite.partage;

import android.content.Context;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import org.json.*;

final class LocalPython {
    record Script(String module,byte[] code,String digest,String sites){}
    private static File dir(Context c){return new File(c.getFilesDir(),"python_sources");}
    static Script read(Context c,Uri uri) throws Exception {
        String name="archive_locale.py";
        if(uri!=null)try(var cursor=c.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor==null||!cursor.moveToFirst())throw new IOException("Nom du script illisible");name=cursor.getString(0);
        }
        if(!name.matches("[a-zA-Z_][a-zA-Z_0-9]{0,80}\\.py"))throw new IOException("Le fichier doit porter le nom de la classe du plugin, suivi de .py");
        byte[] code;try(var in=uri==null?c.getAssets().open("python/archive_locale.py"):c.getContentResolver().openInputStream(uri)){if(in==null)throw new IOException();code=SearchEngine.read(in,384*1024);}
        String content=new String(code,StandardCharsets.UTF_8);String mod=name.substring(0,name.length()-3);
        if(!Pattern.compile("(?m)^class\\s+"+mod+"\\s*[:(]").matcher(content).find())throw new IOException("Classe "+mod+" introuvable");
        Set<String> hosts=new LinkedHashSet<>();
        Matcher matcher=Pattern.compile("https://([a-zA-Z0-9.-]+)").matcher(content);
        while(matcher.find() && hosts.size()<8){String host=matcher.group(1).toLowerCase(Locale.ROOT);if(host.endsWith("."))continue;hosts.add(host);}
        StringBuilder hash=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(code))hash.append(String.format(Locale.ROOT,"%02x",b&255));
        if(uri==null)hosts.add("*.archive.org");
        return new Script(mod,code,hash.toString(),String.join(", ",hosts));
    }
    static Set<String> domains(String input)throws IOException{
        Set<String> out=new LinkedHashSet<>();for(String candidate:input.split("[,;\\s]+")){if(candidate.isBlank())continue;
            String entry=candidate.toLowerCase(Locale.ROOT);String h=entry.startsWith("*.")?entry.substring(2):entry;
            if(!h.matches("(?=.{1,253}$)([a-z0-9][a-z0-9-]*\\.)+[a-z]{2,63}")||h.endsWith(".local")||h.endsWith(".localhost")||h.endsWith(".onion")||h.endsWith(".i2p"))throw new IOException("Domaine non valide");
            out.add(entry);}
        if(out.size()>24)throw new IOException("Maximum 24 domaines par plugin");return out;
    }
    static boolean permitted(Set<String> allowed,String host){
        if(host==null)return false;
        String h=host.toLowerCase(Locale.ROOT);
        if(allowed.contains(h))return true;
        for(String suffix:allowed)if(suffix.startsWith("*.") && h.endsWith(suffix.substring(1)))return true;
        return false;
    }
    static Set<String> hosts(JSONObject plugin)throws JSONException{
        Set<String> allowed=new HashSet<>();var hs=plugin.getJSONArray("hosts");
        for(int i=0;i<hs.length();i++)allowed.add(hs.getString(i));
        return allowed;
    }
    static JSONObject install(Context c,Script s,String allowed)throws Exception{
        Set<String> hosts=domains(allowed);Files.createDirectories(dir(c).toPath());
        Path target=dir(c).toPath().resolve(s.digest()+".py");
        if(!Files.exists(target)){Path temp=Files.createTempFile(dir(c).toPath(),"import",".tmp");
            try{Files.write(temp,s.code());Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE);}finally{Files.deleteIfExists(temp);}}
        return new JSONObject().put("name","Python · "+s.module()).put("module",s.module()).put("digest",s.digest()).put("hosts",new JSONArray(hosts)).put("type","python").put("on",true);
    }
    private static JSONObject run(Context c,JSONObject p,JSONObject task)throws Exception{
        String hash=p.getString("digest");if(!hash.matches("[a-f0-9]{64}"))throw new IOException("Script invalide");
        String code=new String(Files.readAllBytes(dir(c).toPath().resolve(hash+".py")),StandardCharsets.UTF_8);task.put("code",code).put("module",p.getString("module"));
        Set<String> allowed=new HashSet<>();JSONArray hs=p.getJSONArray("hosts");for(int i=0;i<hs.length();i++)allowed.add(hs.getString(i));
        try(var job=new PythonJob(c,task,allowed)){return job.run();}
    }
    static List<SearchEngine.Result> search(Context c,JSONObject p,String q,int page)throws Exception{
        if(page!=1)return List.of();
        JSONArray found=run(c,p,new JSONObject().put("action","search").put("query",q)).getJSONArray("rows");
        List<SearchEngine.Result> out=new ArrayList<>();
        for(int i=0;i<Math.min(500,found.length());i++){var row=found.getJSONObject(i);String u=row.optString("url");
            if(!SearchEngine.torrentMagnet(u)){try{if(!"https".equals(SearchEngine.endpoint(u).getScheme()))continue;}catch(IOException e){continue;}}
            out.add(new SearchEngine.Result(row.optString("name"),u,p.getString("name"),row.optLong("bytes",-1),row.optInt("seeds",-1),SearchEngine.magnetHash(u)));}
        return out;
    }
    static JSONObject resolve(Context c,JSONObject p,String u)throws Exception{
        return run(c,p,new JSONObject().put("action","download").put("url",u));
    }
}

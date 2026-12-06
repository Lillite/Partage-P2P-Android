package fr.lillite.partage;

import android.content.Context;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.JSONObject;

final class DcShares {
    static File folder(Context c)throws IOException {
        var dir=new File(c.getFilesDir(),"partage-dc");Files.createDirectories(dir.toPath());return dir;
    }
    static void copy(Context c,Uri uri)throws Exception {
        String name=null;
        try(var cursor=c.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null && cursor.moveToFirst())name=cursor.getString(0);
        }
        if(name==null || name.isBlank())throw new IOException("Nom de fichier illisible");
        name=name.replaceAll("[\\p{Cntrl}/\\\\]","_").trim();
        if(name.isEmpty() || name.equals(".") || name.equals("..") || name.length()>220)throw new IOException("Nom de fichier non accepté");
        Path dir=folder(c).toPath(), out=dir.resolve(name), temp=Files.createTempFile(c.getFilesDir().toPath(),"copie-dc-",".part");
        try{
            try(InputStream in=c.getContentResolver().openInputStream(uri)){if(in==null)throw new IOException();Files.copy(in,temp,StandardCopyOption.REPLACE_EXISTING);}
            // Hard-link atomically, retaining both files when another import wins the same name.
            for(int i=1;;i++)try{Files.createLink(out,temp);break;}
                catch(FileAlreadyExistsException exists){out=dir.resolve(i+"-"+name);}
        }finally{Files.deleteIfExists(temp);}
    }
    static void refresh(Context c){
        for(var s:MobileService.sessions.values())if(s.kind.equals("dc") && s.connected)try{
            MobileService.send(c,new JSONObject().put("network","dc").put("address",s.address).put("op","refresh"));
        }catch(Exception ignored){}
    }
}

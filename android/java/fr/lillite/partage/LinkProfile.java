package fr.lillite.partage;

import android.content.Context;
import android.content.SharedPreferences;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.settings.SettingsRepository;

final class LinkProfile {
    private static int cap(int value,int ceiling){return value<=0?ceiling:Math.min(value,ceiling);}
    static boolean active(Context c){return c.getSharedPreferences("partage_link",0).getBoolean("enabled",false);}
    static void set(Context c,boolean on){
        SettingsRepository p=RepositoryHelper.getSettingsRepository(c);
        SharedPreferences backup=c.getSharedPreferences("partage_link",0);
        if(on && !active(c)){
            int downloads=p.maxActiveDownloads(),connections=p.maxConnections(),per=p.maxConnectionsPerTorrent();
            // Commit the recovery values before updating the engine.
            if(!backup.edit().putBoolean("enabled",true).putInt("downloads",downloads)
                    .putInt("connections",connections).putInt("per",per).commit())throw new IllegalStateException();
            p.maxActiveDownloads(cap(downloads,1));p.maxConnections(cap(connections,64));p.maxConnectionsPerTorrent(cap(per,32));
        }else if(!on && active(c)){
            int d=backup.getInt("downloads",1),n=backup.getInt("connections",64),t=backup.getInt("per",32);
            if(p.maxActiveDownloads()==cap(d,1))p.maxActiveDownloads(d);
            if(p.maxConnections()==cap(n,64))p.maxConnections(n);
            if(p.maxConnectionsPerTorrent()==cap(t,32))p.maxConnectionsPerTorrent(t);
            backup.edit().clear().apply();
        }
    }
}

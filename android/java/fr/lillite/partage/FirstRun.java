package fr.lillite.partage;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Only seed empty first-run state. An existing queue, identity or server list belongs to the user. */
public final class FirstRun {
    private FirstRun() {}

    public static synchronized void prepare(Context context, File config) throws IOException {
        var prefs = context.getSharedPreferences("partage_init", Context.MODE_PRIVATE);
        if (prefs.getBoolean("seeded", false)) return;
        File conf = new File(config, "amule.conf");
        if (!conf.exists()) {
            File tmp = File.createTempFile("settings", ".tmp", config);
            try {
                Files.write(tmp.toPath(), "[eMule]\nAutoconnect=1\nConnectToED2K=1\nConnectToKad=1\nNewVersionCheck=0\n[ExternalConnect]\nECAddress=127.0.0.1\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                Files.move(tmp.toPath(), conf.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } finally { tmp.delete(); }
        }
        seed(context,config,"server.met","amorce.met");
        seed(context,config,"nodes.dat","amorce-kad.dat");
        prefs.edit().putBoolean("seeded", true).apply();
    }
    private static void seed(Context context,File directory,String filename,String asset) throws IOException {
        File target=new File(directory,filename);
        if(target.exists())return;
        File tmp=File.createTempFile("initial",".tmp",directory);
        try(InputStream in=context.getAssets().open(asset)){
            Files.copy(in,tmp.toPath(),StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
        }finally{ tmp.delete(); }
    }
}

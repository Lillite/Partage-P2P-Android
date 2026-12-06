package fr.lillite.partage;

import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.widget.SwitchCompat;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.proninyaroslav.libretorrent.core.RepositoryHelper;
import org.proninyaroslav.libretorrent.core.model.TorrentInfoProvider;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;

public final class NetworkActivity extends Page {
    private Disposable stats;
    private TextView nodeCount;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);title("Réseau BitTorrent");
        var pref=RepositoryHelper.getSettingsRepository(this);
        var discovery=card("Découverte des pairs","Ces réglages s’appliquent au moteur du téléphone. Les trackers privés gardent leurs propres règles.");
        toggle(discovery,"DHT · trouver des pairs par empreinte",pref::enableDht,pref::enableDht);
        nodeCount=label(discovery,"Nœuds DHT · en attente des statistiques du moteur",16,false);
        toggle(discovery,"LSD · chercher des pairs sur le réseau local",pref::enableLsd,pref::enableLsd);
        label(discovery,"PEX échange des adresses avec les pairs déjà connectés des torrents publics.",16,false);
        var transport=card("Connexions et routeur","");
        toggle(transport,"µTP · adapter le débit à la congestion",pref::enableUtp,pref::enableUtp);
        toggle(transport,"UPnP · demander un port entrant",pref::enableUpnp,pref::enableUpnp);
        toggle(transport,"NAT-PMP · demander un port entrant",pref::enableNatPmp,pref::enableNatPmp);
        toggle(transport,"Afficher les erreurs NAT",pref::showNatErrors,pref::showNatErrors);
        toggle(transport,"Connexions sortantes pendant le partage",pref::seedingOutgoingConnections,pref::seedingOutgoingConnections);
        toggle(transport,"Valider les certificats des trackers HTTPS",pref::validateHttpsTrackers,pref::validateHttpsTrackers);
        button(transport,"Ouvrir les torrents, les pairs et les trackers",()->torrent(null));
    }
    private void toggle(LinearLayout parent,String name,BooleanSupplier get,Consumer<Boolean> set) {
        SwitchCompat s=new SwitchCompat(this);s.setText(name);s.setTextSize(17);s.setMinHeight(dp(56));s.setChecked(get.getAsBoolean());add(parent,s,5);
        s.setOnCheckedChangeListener((b,on)->set.accept(on));
    }
    @Override protected void onStart(){
        super.onStart();
        org.proninyaroslav.libretorrent.core.model.TorrentEngine.getInstance(getApplicationContext()).start();
        stats=TorrentInfoProvider.getInstance(getApplicationContext()).observeSessionStats().observeOn(AndroidSchedulers.mainThread())
            .subscribe(s->nodeCount.setText("Nœuds DHT connus du moteur · "+s.dhtNodes),e->nodeCount.setText("Statistiques DHT indisponibles"));
    }
    @Override protected void onStop(){if(stats!=null)stats.dispose();super.onStop();}
}

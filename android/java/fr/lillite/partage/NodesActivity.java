package fr.lillite.partage;
import android.os.Bundle;
import android.content.Intent;
import java.util.List;
public final class NodesActivity extends Page {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);title("Réseaux sur ce téléphone");
        var peers=card("Rechercher et télécharger","Les hubs, les pairs et les serveurs sont contactés par les moteurs du téléphone.");
        for(String kind:List.of("dc","soul","g1","g2"))net(peers,kind);
        var files=card("Fichiers par identifiant","IPFS utilise un CID. Hyphanet utilise une clé et le nœud Android Freenet Mobile.");
        net(files,"ipfs");net(files,"hyphanet");
        var anon=card("BitTorrent sur I2P","Démarre le routeur intégré avant d’ajouter un torrent I2P.");net(anon,"i2p");
    }
    private void net(android.widget.LinearLayout box,String kind){button(box,PeerActivity.TITLES.get(kind),()->startActivity(new Intent(this,PeerActivity.class).putExtra("network",kind)));}
}

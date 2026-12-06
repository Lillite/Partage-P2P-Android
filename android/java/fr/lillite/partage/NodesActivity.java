package fr.lillite.partage;

import android.net.Uri;
import android.os.Bundle;
import java.net.URI;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Client-side links to the user's own nodes. External Web interfaces are labelled explicitly. */
public final class NodesActivity extends Page {
    record Node(String name,String help,String initial){}
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);title("Réseaux supplémentaires");
        var i2p=card("BitTorrent sur I2P","Le moteur BitTorrent sait utiliser SAM. Démarre ton routeur I2P, puis règle son hôte et son port dans les préférences I2P. Le mélange des pairs publics et I2P est désactivé par défaut.");
        button(i2p,"Ouvrir BitTorrent",()->torrent(null));
        Node[] nodes={
            new Node("IPFS","Ouvre un fichier par CID dans la passerelle de ton propre nœud.","http://127.0.0.1:8080/"),
            new Node("Hyphanet","Ouvre une clé CHK, SSK, USK ou KSK dans FProxy.","http://127.0.0.1:8888/"),
            new Node("I2PSnark","Interface Web de ton instance I2PSnark, si ce composant est installé sur ton routeur.","http://127.0.0.1:7657/i2psnark/"),
            new Node("Soulseek · slskd","Recherche et transferts dans l’interface Web de ton serveur slskd.",""),
            new Node("Direct Connect · AirDC++","Accès aux hubs ADC ou NMDC depuis ton instance AirDC++ Web.",""),
            new Node("Gnutella et G2 · Shareaza","Recherche et transferts dans Shareaza Remote. Les fichiers sont reçus sur la machine qui exécute Shareaza.","")
        };
        var prefs=getSharedPreferences("partage_nodes",MODE_PRIVATE);
        for(Node n:nodes){
            var box=card(n.name(),n.help());
            var address=field(box,"Adresse de mon nœud");address.setText(prefs.getString(n.name(),n.initial()));
            var key=n.name().equals("IPFS")||n.name().equals("Hyphanet")?field(box,n.name().equals("IPFS")?"CID":"Clé Hyphanet"):null;
            button(box,key==null?"Ouvrir l’interface de mon nœud":"Ouvrir le fichier sur mon nœud",()->{
                try{
                    String a=address.getText().toString().trim();URI base=SearchEngine.endpoint(a);
                    if(base.getRawQuery()!=null)throw new IllegalArgumentException();
                    String dest=a;
                    if(key!=null){
                        String k=key.getText().toString().trim();String root=a.replaceAll("/+$","")+"/";
                        if(n.name().equals("IPFS")){
                            if(!k.matches("(Qm[1-9A-HJ-NP-Za-km-z]{44}|[bBzZkKfF][a-zA-Z0-9]{10,180})")){key.setError("CID invalide");return;}
                            dest=root+"ipfs/"+k;
                        }else{
                            if(!k.matches("(CHK|SSK|USK|KSK)@[^\\s?#]{1,2048}") || k.contains("/../")){key.setError("Clé Hyphanet invalide");return;}
                            dest=root+Uri.encode(k,"@,~-./");
                        }
                    }
                    prefs.edit().putString(n.name(),a).apply();web(Uri.parse(dest));
                }catch(Exception e){message("Indique l’adresse HTTPS de ton nœud, ou son adresse HTTP sur 127.0.0.1.");}
            });
        }
    }
}

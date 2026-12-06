package fr.lillite.partage;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import androidx.activity.result.contract.ActivityResultContracts;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class HomeActivity extends Page {
    private final androidx.activity.result.ActivityResultLauncher<String[]> pick =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> { if(uri!=null)torrent(uri); });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        title("Partage P2P");
        var search = card("Rechercher un fichier","Choisis les réseaux auxquels envoyer les mots de ta recherche.");
        button(search,"Ouvrir la recherche",() -> startActivity(new Intent(this,SearchActivity.class)));
        var transfers = card("Transferts","");
        button(transfers,"Réseau BitTorrent · DHT, PEX, LSD et ports",()->startActivity(new Intent(this,NetworkActivity.class)));
        button(transfers,"Hubs Direct Connect · salons et fichiers",()->startActivity(new Intent(this,PeerActivity.class).putExtra("network","dc")));
        button(transfers,"BitTorrent · transferts et réglages",() -> torrent(null));
        button(transfers,"eMule · eD2k et Kad",() -> startActivity(mule()));
        android.widget.CheckBox weak = new android.widget.CheckBox(this);
        weak.setText("Connexion instable · limiter les transferts simultanés BitTorrent");
        weak.setMinHeight(dp(52)); weak.setChecked(LinkProfile.active(this)); add(transfers,weak,6);
        weak.setOnCheckedChangeListener((v,on)->{
            try{LinkProfile.set(this,on);}catch(RuntimeException e){message("Impossible d’enregistrer le profil réseau.");}
        });
        label(transfers,"Ce profil réserve la liaison à un téléchargement automatique, avec au plus 64 connexions et 32 par torrent. Le désactiver restaure tes réglages.",15,false);
        var links = card("Ajouter un téléchargement","");
        var link = field(links,"Lien magnet ou ed2k");
        button(links,"Ouvrir le lien",() -> route(link.getText().toString().trim()));
        button(links,"Choisir un fichier .torrent",() -> pick.launch(new String[]{"application/x-bittorrent","application/octet-stream","*/*"}));
        var networks = card("Réseaux et serveurs","");
        button(networks,"Annuaire des serveurs eMule",() -> startActivity(new Intent(this,ServersActivity.class)));
        button(networks,"I2P, IPFS, Hyphanet et autres réseaux",() -> startActivity(new Intent(this,NodesActivity.class)));
        button(networks,"Version et logiciels intégrés",()->message("Partage P2P 0.3.2 · ARM64\n\nBitTorrent utilise LibreTorrent et libtorrent4j. eD2k et Kad utilisent aMule. Le téléphone embarque aussi Python, i2pd, Kubo et les clients DC, Gnutella, Gnutella2 et Soulseek. Le code de cette distribution est disponible sous GPL v3 ou ultérieure. Les textes de licence des moteurs se trouvent dans assets/licences.\n\nCode source et notices : Lillite/Partage-P2P-Android sur GitHub."));
        if (state==null && Intent.ACTION_VIEW.equals(getIntent().getAction()) && getIntent().getData()!=null) {
            String fromLink = getIntent().getData().toString();
            new MaterialAlertDialogBuilder(this).setTitle("Ouvrir ce lien eMule ?")
                    .setMessage(fromLink.length()>500 ? fromLink.substring(0,500)+"…" : fromLink)
                    .setNegativeButton("Annuler",null).setPositiveButton("Continuer",(d,w)->route(fromLink)).show();
        }
    }

    private void route(String value) {
        if(value.length()>16384){message("Lien trop long.");return;}
        if(value.regionMatches(true,0,"ed2k://|file|",0,13) ||
            (value.startsWith("magnet:?") && value.toLowerCase(java.util.Locale.ROOT).contains("urn:ed2k:"))) {
            startActivity(mule().putExtra("partage.link",value)); return;
        }
        if(value.regionMatches(true,0,"ed2k://|server|",0,15)) {
            String[] parts=value.split("\\|",-1);
            if(parts.length==5 && "/".equals(parts[4]) && ServersActivity.publicV4(parts[2],parts[3])) {
                startActivity(mule().putExtra("partage.server",parts[2]+":"+parts[3]).putExtra("partage.name",""));return;
            }
        }
        if(SearchEngine.torrentMagnet(value)){torrent(Uri.parse(value));return;}
        message("Il faut un magnet BitTorrent BTIH ou BTMH, ou un lien eD2k de fichier ou de serveur valide.");
    }
}

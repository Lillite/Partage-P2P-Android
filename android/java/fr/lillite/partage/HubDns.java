package fr.lillite.partage;

import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.InetAddresses;
import android.os.CancellationSignal;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.*;
import org.json.JSONArray;

final class HubDns {
    static JSONArray resolve(ConnectivityManager manager,String address)throws Exception {
        String host=URI.create(address).getHost();
        if(host==null)throw new IOException("Nom de hub invalide");
        if(host.startsWith("[") && host.endsWith("]"))host=host.substring(1,host.length()-1);
        JSONArray result=new JSONArray();
        if(InetAddresses.isNumericAddress(host))return result.put(host);
        var network=manager.getActiveNetwork();
        if(network==null)throw new IOException("Aucun réseau disponible sur le téléphone.");
        var answer=new CompletableFuture<List<InetAddress>>();
        var signal=new CancellationSignal();
        try {
            DnsResolver.getInstance().query(network,host,DnsResolver.FLAG_EMPTY,Runnable::run,signal,new DnsResolver.Callback<List<InetAddress>>(){
                public void onAnswer(List<InetAddress> ips,int code){
                    if(code==0 && !ips.isEmpty())answer.complete(ips);
                    else answer.completeExceptionally(new IOException("Aucune adresse renvoyée (code DNS "+code+")"));
                }
                public void onError(DnsResolver.DnsException error){answer.completeExceptionally(error);}
            });
            for(InetAddress ip:answer.get(8,TimeUnit.SECONDS))result.put(ip.getHostAddress());
            return result;
        }catch(TimeoutException e){throw new IOException("Le DNS du téléphone ne répond pas pour "+host+" (8 s).",e);}
        catch(ExecutionException e){throw new IOException("Échec du DNS pour "+host+" · "+e.getCause().getMessage(),e);}
        finally{signal.cancel();}
    }
}

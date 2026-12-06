package fr.lillite.partage;

import android.app.Application;
import android.content.Intent;
import android.widget.*;
import android.view.*;
import com.google.android.material.tabs.TabLayout;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,application=Application.class)
public class HubRoomTest {
    private static <T extends View> T find(View root,Class<T> wanted){
        if(wanted.isInstance(root))return wanted.cast(root);
        if(root instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++){T v=find(g.getChildAt(i),wanted);if(v!=null)return v;}
        return null;
    }
    @After public void closeSessions(){MobileService.sessions.clear();}
    @Test public void failedHubShowsReasonAndRetryWithoutOpeningSettings()throws Exception{
        String a="adc://test.invalid:1515",key=MobileService.key("dc",a);
        var s=new MobileService.Session(key,"dc",a);
        s.openRequest=new JSONObject().put("op","open").put("network","dc").put("address",a).toString();
        s.stop();s.state("Connexion interrompue · délai dépassé");
        MobileService.sessions.put(key,s);
        var context=RuntimeEnvironment.getApplication();
        var ctl=Robolectric.buildActivity(HubRoomActivity.class,new Intent(context,HubRoomActivity.class).putExtra("address",a)).setup();
        try{
            var act=ctl.get();assertTrue(((TextView)act.body.getChildAt(1)).getText().toString().contains("délai dépassé"));
            assertTrue(find(act.body,ListView.class).getAdapter().getItem(0).toString().contains("Réessayer"));
        }finally{ctl.pause().stop().destroy();}
    }
    @Test public void showsRoomWithoutSearchAndSwitchesToMembersAndFiles()throws Exception{
        String a="adc://exemple.invalid:1511",key=MobileService.key("dc",a);
        var s=new MobileService.Session(key,"dc",a);s.connected=true;s.state("Connecté · test");
        s.hub.accept(new JSONObject().put("type","hubinfo").put("name","name").put("detail","Mon salon"));
        for(String nick:new String[]{"Archiviste","Lectrice"})s.hub.accept(new JSONObject().put("type","member").put("peer",nick));
        s.hub.accept(new JSONObject().put("type","folder").put("peer","Archiviste").put("path","/").put("total",1)
            .put("rows",new JSONArray().put(new JSONObject().put("dir",true).put("name","Cinéma"))));
        MobileService.sessions.put(key,s);
        var context=RuntimeEnvironment.getApplication();
        var ctl=Robolectric.buildActivity(HubRoomActivity.class,new Intent(context,HubRoomActivity.class).putExtra("address",a)).setup();
        try{
            var act=ctl.get();assertEquals("Mon salon",((TextView)act.body.getChildAt(0)).getText().toString());
            var tabs=find(act.body,TabLayout.class);var list=find(act.body,ListView.class);
            assertTrue(list.getCount()>0);
            tabs.getTabAt(1).select();assertEquals(2,list.getCount());
            find(act.body,EditText.class).setText("arch");assertEquals(1,list.getCount());
            tabs.getTabAt(2).select();
            assertTrue(list.getAdapter().getItem(1).toString().contains("Cinéma"));
            tabs.getTabAt(4).select();assertNotNull(find(act.body,EditText.class));
        }finally{ctl.pause().stop().destroy();}
    }
}

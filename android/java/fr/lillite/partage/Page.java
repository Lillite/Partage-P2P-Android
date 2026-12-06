package fr.lillite.partage;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

abstract class Page extends AppCompatActivity {
    LinearLayout body;
    int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    int color(int attr) { return MaterialColors.getColor(this, attr, getClass().getName()); }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        body = column();
        body.setPadding(dp(20),dp(12),dp(20),dp(28));
        View root;
        if(useFixedPane()){root=body;root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));}else{scroll.addView(body);root=scroll;}
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, i) -> {
            Insets b = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            if(useFixedPane())v.setPadding(b.left+dp(12),b.top+dp(6),b.right+dp(12),b.bottom+dp(6));
            else v.setPadding(b.left,b.top,b.right,b.bottom);
            return i;
        });
        setContentView(root);
    }
    boolean useFixedPane(){return false;}
    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    void add(LinearLayout parent, View v, int margin) {
        var lp = new LinearLayout.LayoutParams(-1,-2); lp.topMargin = dp(margin); parent.addView(v,lp);
    }
    TextView label(LinearLayout host,String text,int size,boolean bold) {
        TextView v = new TextView(this);
        v.setText(text); v.setTextSize(size); v.setGravity(Gravity.START);
        v.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(host,v,5);
        return v;
    }
    void title(String name) {
        setTitle(name);
        TextView h = label(body,name,32,true);
        h.setAccessibilityHeading(true);
    }
    LinearLayout card(String title,String summary) {
        MaterialCardView c = new MaterialCardView(this);
        c.setRadius(dp(20)); c.setCardElevation(0); c.setStrokeWidth(dp(1));
        c.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        c.setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        LinearLayout l = column(); l.setPadding(dp(16),dp(10),dp(16),dp(14)); c.addView(l); add(body,c,14);
        label(l,title,21,true).setAccessibilityHeading(true);
        if (!summary.isEmpty()) label(l,summary,16,false);
        return l;
    }
    MaterialButton button(LinearLayout l,String text,Runnable action) {
        MaterialButton b = new MaterialButton(this); b.setText(text); b.setAllCaps(false);
        b.setSingleLine(false); b.setMinHeight(dp(52)); b.setOnClickListener(v -> action.run());
        add(l,b,6); return b;
    }
    EditText field(LinearLayout l,String hint) {
        EditText e = new EditText(this); e.setHint(hint); e.setSingleLine(); e.setMinHeight(dp(52));
        add(l,e,5); return e;
    }
    void message(String text) {
        new MaterialAlertDialogBuilder(this).setMessage(text).setPositiveButton("Fermer",null).show();
    }
    void web(Uri url) {
        try {startActivity(new Intent(Intent.ACTION_VIEW,url));}
        catch(android.content.ActivityNotFoundException e) {message("Aucun navigateur disponible.");}
    }
    void torrent(Uri uri) {
        Intent i = new Intent(this, org.proninyaroslav.libretorrent.MainActivity.class);
        if (uri != null) {
            i.setAction(Intent.ACTION_VIEW);
            if ("content".equals(uri.getScheme())) i.setDataAndType(uri,"application/x-bittorrent");
            else i.setData(uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        startActivity(i);
    }
    Intent mule() { return new Intent(this,uk.xgdl.amuleprobe.MainActivity.class); }
}

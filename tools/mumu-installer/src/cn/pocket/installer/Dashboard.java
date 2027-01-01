package cn.pocket.installer;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;
import static cn.pocket.installer.MainActivity.*;

/** Home, preferences and the local install log. No persistent storage of picked URIs. */
final class Dashboard {
    final MainActivity a;
    final LinearLayout panel;
    final SharedPreferences prefs;
    boolean inSettings, inAbout;
    private static final int[] LIMITS={0,10,20,50};
    private static final String[] LIMIT_TEXT={"不保存","最近 10 条","最近 20 条","最近 50 条"};
    private static final String[] SORT={"时间优先","大小优先","名称优先"};

    Dashboard(MainActivity activity) {
        a=activity;
        panel=a.panel;
        prefs=a.getSharedPreferences(PREF,0);
    }
    int dp(int n){return a.dp(n);}
    TextView text(String title,int sz,int color,boolean bold) {
        TextView t=new TextView(a);
        t.setText(title);t.setTextSize(sz);t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if(bold)t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }
    void divider(int margin,int top) {
        View v=new View(a); v.setBackgroundColor(0xffe9e9e8);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,Math.max(dp(1)/2,1));
        p.topMargin=dp(top);p.leftMargin=dp(margin);
        panel.addView(v,p);
    }
    void centered(LinearLayout r,int icon,String title,Runnable action) {
        LinearLayout box=a.row();box.setGravity(Gravity.CENTER);box.setMinimumHeight(dp(62));
        box.addView(a.image(icon,INK,0),dp(22),dp(22));
        TextView label=text(title,15,INK,true);label.setPadding(dp(9),0,0,0);box.addView(label);
        a.click(box,WHITE,10,action);a.flex(r,box,0);
    }
    void home() {
        a.header();
        a.showingHome=true;
        a.page.setBackgroundColor(WHITE);
        ImageView hero=a.image(R.drawable.stack_art,0,0);
        hero.setAdjustViewBounds(true);hero.setMaxHeight(dp(205));hero.setScaleType(ImageView.ScaleType.FIT_CENTER);
        a.add(panel,hero,12);
        LinearLayout open=a.row();
        open.setGravity(Gravity.CENTER);open.setMinimumHeight(dp(54));
        open.addView(a.image(R.drawable.i_folder,WHITE,0),dp(22),dp(22));
        TextView label=text("选择安装包",16,WHITE,true);
        label.setPadding(dp(10),0,0,0);open.addView(label);
        a.click(open,INK,12,a::pick);a.add(panel,open,10);
        a.line(panel,"APK   /   APK.1   /   APKS   /   APKM   /   XAPK",12,SUB,false,12).setGravity(Gravity.CENTER);
        LinearLayout actions=a.row();
        centered(actions,R.drawable.i_search,"本地搜索",()->
                a.startActivityForResult(new Intent(a,LocalSearch.class),SEARCH));
        View mid=new View(a);mid.setBackgroundColor(0xffeaeaea);actions.addView(mid,dp(1),dp(24));
        centered(actions,R.drawable.i_out,"导出应用",a::exportApps);
        a.add(panel,actions,14);
        divider(0,7);
        LinearLayout title=a.row();title.setMinimumHeight(dp(48));
        a.flex(title,text("最近安装",18,INK,true),0);
        title.addView(text("全部",13,SUB,false));
        title.addView(a.image(R.drawable.i_right,SUB,3),dp(23),dp(23));
        a.click(title,WHITE,8,this::history);a.add(panel,title,12);
        records(3);
    }
    void records(int max) {
        JSONArray all=a.recent();
        if(all.length()==0) {
            TextView hint=a.line(panel,limit()==0?"已关闭安装记录，可在设置中开启":"安装完成后，最近的应用会出现在这里",14,SUB,false,17);
            hint.setGravity(Gravity.CENTER);
            return;
        }
        SimpleDateFormat fmt=new SimpleDateFormat("MM/dd  HH:mm",Locale.CHINA);
        PackageManager pm=a.getPackageManager();
        for(int i=0;i<Math.min(max,all.length());i++){
            JSONArray entry=all.optJSONArray(i);
            if(entry==null)continue;
            String id=entry.optString(1);
            LinearLayout r=a.row();r.setPadding(0,dp(13),0,dp(13));r.setMinimumHeight(dp(72));
            ImageView icon=a.image(R.drawable.i_box,INK,0);
            try {
                Drawable d=pm.getApplicationIcon(id);icon.clearColorFilter();icon.setImageDrawable(d);
            }catch(Exception ignored){}
            r.addView(icon,dp(42),dp(42));
            LinearLayout labels=a.stack(null);a.flex(r,labels,14);labels.setPadding(0,0,dp(9),0);
            TextView app=a.line(labels,entry.optString(0),16,INK,true,0);
            app.setSingleLine(true);app.setEllipsize(TextUtils.TruncateAt.END);
            long at=entry.optLong(3);
            if(max>3)a.line(labels,id,12,SUB,false,3).setTextIsSelectable(true);
            a.line(labels,entry.optString(2)+"   ·   "+fmt.format(new Date(at)),12,SUB,false,5);
            Intent launch=pm.getLaunchIntentForPackage(id);
            if(launch!=null) {
                TextView open=text("打开",13,INK,false);
                open.setMinHeight(dp(36));open.setMinWidth(dp(60));open.setGravity(Gravity.CENTER);
                a.click(open,MINT,9,()->{
                    try{a.startActivity(launch);}
                    catch(RuntimeException e){Toast.makeText(a,"应用暂时无法打开",Toast.LENGTH_SHORT).show();}
                });
                r.addView(open);
            }
            a.add(panel,r,0);
        }
    }
    int limit(){return prefs.getInt("limit",20);}
    void history(){
        a.bar("安装记录",true);a.page.setBackgroundColor(WHITE);
        if(a.recent().length()>0) {
            a.line(panel,"仅保存在这台设备上",13,SUB,false,14);
            records(50);
            a.button(panel,"清空记录",false,18,()->new AlertDialog.Builder(a)
                    .setTitle("清空记录？").setMessage("不会卸载应用或删除安装包。")
                    .setNegativeButton("取消",null).setPositiveButton("清空",(d,w)->{
                        prefs.edit().remove("history").apply();history();
                    }).show());
        }else{
            records(50);
            a.button(panel,"选择安装包",true,24,a::pick);
        }
    }
    private TextView setting(String name,String value,Runnable action) {
        LinearLayout r=a.row();r.setMinimumHeight(dp(59));
        a.flex(r,text(name,16,INK,false),0);
        TextView current=text(value,14,SUB,false); r.addView(current);
        r.addView(a.image(R.drawable.i_right,0xff878887,3),dp(24),dp(24));
        a.click(r,WHITE,8,action);a.add(panel,r,0);
        return current;
    }
    void group(String name,int space) {a.line(panel,name,13,ACCENT,true,space);}
    void settings(){
        a.bar("设置",true);inSettings=true;a.page.setBackgroundColor(WHITE);
        group("安装",24);
        LinearLayout r=a.row();r.setPadding(0,dp(14),0,dp(18));
        LinearLayout left=a.stack(null);a.flex(r,left,0);
        a.line(left,"快捷安装",16,INK,false,0);
        a.line(left,"从其他应用打开文件时，校验后由系统确认",13,SUB,false,7);
        Switch toggle=new Switch(a);
        toggle.setContentDescription("快捷安装");
        toggle.setChecked(prefs.getBoolean("quick",true));
        toggle.setThumbTintList(ColorStateList.valueOf(WHITE));
        toggle.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{0xffff5b2a,0xffb9baba}));
        toggle.setSwitchMinWidth(dp(47));
        toggle.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean("quick",on).apply());
        r.addView(toggle);a.click(r,WHITE,8,toggle::toggle);a.add(panel,r,0);
        divider(0,0);
        int index=0; for(int i=0;i<LIMITS.length;i++) if(LIMITS[i]==limit())index=i;
        final int current=index;
        setting("安装记录",LIMIT_TEXT[current],()->new AlertDialog.Builder(a).setTitle("保留安装记录")
            .setSingleChoiceItems(LIMIT_TEXT,current,(d,n)->{
                d.dismiss();
                if(a.recent().length()>LIMITS[n]) {
                    new AlertDialog.Builder(a).setTitle("移除超出数量的记录？").setMessage("已安装的应用不会受到影响。")
                        .setNegativeButton("取消",null).setPositiveButton("确定",(dialog,button)->applyLimit(LIMITS[n])).show();
                }else applyLimit(LIMITS[n]);
            }).setNegativeButton("取消",null).show());
        divider(0,0);
        int sort=Math.min(2,Math.max(0,prefs.getInt("sort",0)));
        setting("搜索排序",SORT[sort],()->new AlertDialog.Builder(a).setTitle("搜索排序")
            .setSingleChoiceItems(SORT,sort,(d,n)->{d.dismiss();prefs.edit().putInt("sort",n).apply();settings();})
            .setNegativeButton("取消",null).show());
        group("权限与存储",25);
        setting("安装未知应用",a.getPackageManager().canRequestPackageInstalls()?"已允许":"未允许",
                ()->manage(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
        divider(0,0);
        if(Build.VERSION.SDK_INT>=30) {
            setting("管理所有文件",Environment.isExternalStorageManager()?"已允许":"未允许",
                    ()->manage(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION));
            divider(0,0);
        }
        TextView cache=setting("清理临时文件","计算中",()->new AlertDialog.Builder(a)
            .setTitle("清理安装临时文件？").setMessage("只清理木木的闲置缓存，不会删除下载或导出的原文件。")
            .setNegativeButton("取消",null).setPositiveButton("清理",(d,w)->a.pool.execute(()->{
                clean(true);a.runOnUiThread(()->{if(inSettings && !a.isDestroyed())settings();});
            })).show());
        a.pool.execute(()->{long n=clean(false);a.runOnUiThread(()->cache.setText(size(n)));});
        group("更多",25);
        setting("使用帮助","",a::help);divider(0,0);
        setting("关于我",VERSION,a::about);
    }
    void applyLimit(int count) {
        JSONArray list=a.recent(), keep=new JSONArray();
        for(int i=0;i<Math.min(count,list.length());i++)keep.put(list.opt(i));
        prefs.edit().putString("history",keep.toString()).putInt("limit",count).apply();
        settings();
    }
    long clean(boolean clear) {
        long n=0;
        File[] dirs=a.getCacheDir().listFiles();
        if(dirs!=null)for(File dir:dirs) {
            if(!dir.getName().startsWith("import-")||activeImports.contains(dir))continue;
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)n+=f.length();
            if(clear)Sources.clear(dir);
        }
        return n;
    }
    void manage(String key){
        Uri id=Uri.parse("package:"+a.getPackageName());
        try{a.startActivity(new Intent(key,id));}
        catch(RuntimeException ex){
            try{a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,id));}
            catch(RuntimeException e){Toast.makeText(a,"请从系统设置打开应用权限",Toast.LENGTH_SHORT).show();}
        }
    }
}

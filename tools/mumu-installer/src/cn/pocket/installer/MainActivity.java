package cn.pocket.installer;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.text.Editable;
import org.json.*;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    static final int INK=0xff17382f, SUB=0xff597369, GREEN=0xff17644d, MINT=0xffe4f4e9,
            BG=0xfff5f8f4, WHITE=0xffffffff, RED=0xffad452f, SAND=0xfffcefd9, GOLD=0xffa96121;
    private static final int SAVE=11, SEARCH=12;
    private static final String VERSION="1.2.0", WEB="https://github.com/CherryRum/MumuTools";
    private boolean compact,quick,quickSubmitted,showingHome;
    private String restoreChosen;
    private Drawable appIcon;
    private Export.Item chosen;
    private String appName="";

    private String taskPackage="";
    private String taskVersion="";
    private boolean sameCert;
    private String installedCert="";
    static final String PREF="local";
    private static final int PICK=10;
    private final ExecutorService pool=Executors.newSingleThreadExecutor();
    private LinearLayout panel;
    private ScrollView page;
    private TextView progressTitle,progressText;
    private ProgressBar progress;
    private Sources.Result result;
    private File cache;
    private boolean foreground,fromSettings,submitted;
    private volatile int generation;
    private Intent pending;
    volatile int sessionId=-1;

    @Override public void onCreate(Bundle state) {
        Intent in=getIntent();
        boolean external=Intent.ACTION_VIEW.equals(in.getAction()) || Intent.ACTION_SEND.equals(in.getAction())
                || Intent.ACTION_SEND_MULTIPLE.equals(in.getAction());
        compact=external && getSharedPreferences(PREF,0).getBoolean("quick",true);
        quick=compact && state==null && !Intent.ACTION_SEND_MULTIPLE.equals(in.getAction());
        if (compact) setTheme(android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        super.onCreate(state);
        if (compact) {
            getWindow().setBackgroundDrawable(round(WHITE,20));
            setFinishOnTouchOutside(false);
        }
        if (!compact && Build.VERSION.SDK_INT>=30) getWindow().setDecorFitsSystemWindows(false);
        page=new ScrollView(this);
        page.setFillViewport(!compact);
        page.setBackgroundColor(compact?Color.TRANSPARENT:WHITE);
        page.setClipToPadding(false);
        if (!compact && Build.VERSION.SDK_INT>=30) page.setOnApplyWindowInsetsListener((v,wi)->{
            android.graphics.Insets i=wi.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(i.left,i.top,i.right,i.bottom);
            return wi;
        });
        LinearLayout outer=stack(null);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        page.addView(outer,new ScrollView.LayoutParams(-1,-2));
        panel=stack(null);
        panel.setPadding(dp(20),dp(16),dp(20),dp(20));
        outer.addView(panel,new LinearLayout.LayoutParams(-1,-2));
        outer.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int width=Math.min(r-l,dp(560));
            if(width>0 && panel.getLayoutParams().width!=width) {
                ViewGroup.LayoutParams lp=panel.getLayoutParams(); lp.width=width;panel.setLayoutParams(lp);
            }
        });
        setContentView(page);
        if(Build.VERSION.SDK_INT>=33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,this::back);
        if(compact) getWindow().setLayout(Math.min(dp(460),getResources().getDisplayMetrics().widthPixels-dp(32)),-2);
        pool.execute(()->{
            File[] dirs=getCacheDir().listFiles();
            if (dirs!=null) for (File dir:dirs)
                if (dir.getName().startsWith("import-") && System.currentTimeMillis()-dir.lastModified()>3600000L)
                    Sources.clear(dir);
        });
        if(state!=null) {
            restoreChosen=state.getString("app");
            int id=state.getInt("session",-1);
            if(id>=0) {
                taskPackage=state.getString("package","");
                taskVersion=state.getString("version","");
                appName=state.getString("label",taskPackage);
                quickSubmitted=state.getBoolean("fast");
                submitted=true;sessionId=id;busy("等待系统确认");
                if(!InstallStatus.restore(this,id)) {
                    sessionId=-1;submitted=false;
                    error("安装会话已结束，请检查是否已经安装。");
                }
                return;
            }
        }
        if (external && state==null) receive(in);
        else if(compact) finish();
        else home();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (chosen!=null) state.putString("app",chosen.id);
        if (sessionId>=0) {
            state.putInt("session",sessionId);
            state.putString("package",taskPackage);state.putString("version",taskVersion);
            state.putString("label",appName);state.putBoolean("fast",quickSubmitted);
        }
    }
    private void back() {
        if(showingHome || compact || submitted) finish(); else reset();
    }
    @Override public void onBackPressed(){ back(); }
    int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    void add(LinearLayout p,View v,int margin) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(margin);
        p.addView(v,lp);
    }
    GradientDrawable round(int color,int r) {
        GradientDrawable d=new GradientDrawable();
        d.setCornerRadius(dp(r)); d.setColor(color);
        return d;
    }
    LinearLayout stack(LinearLayout parent) {
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        if(parent!=null) add(parent,box,0);
        return box;
    }
    LinearLayout card(int color,int top) {
        LinearLayout box=stack(null);
        box.setBackground(round(color,22));
        box.setPadding(dp(20),dp(19),dp(20),dp(20));
        add(panel,box,top);
        return box;
    }
    TextView line(LinearLayout box,String s,int sp,int color,boolean bold,int top) {
        TextView v=new TextView(this);
        v.setText(s); v.setTextSize(sp); v.setTextColor(color);
        v.setLineSpacing(dp(2),1.04f); v.setIncludeFontPadding(false);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        add(box,v,top); return v;
    }
    TextView button(LinearLayout p,String label,boolean major,int top,Runnable fn) {
        TextView b=line(p,label,16,major?WHITE:GREEN,true,top);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(54));
        b.setPadding(dp(12),dp(11),dp(12),dp(11));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30000000),round(major?GREEN:MINT,18),null));
        b.setClickable(true); b.setFocusable(true);
        b.setOnClickListener(v->fn.run());
        b.setFilterTouchesWhenObscured(true);
        b.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host,info);
                info.setClassName(Button.class.getName());
            }
        });
        return b;
    }

    LinearLayout row() {
        LinearLayout r=new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }
    void flex(LinearLayout p,View v,int left) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1f);
        lp.leftMargin=dp(left); p.addView(v,lp);
    }
    ImageView image(int res,int tint,int pad) {
        ImageView v=new ImageView(this);
        v.setImageResource(res);
        if (tint!=0) v.setColorFilter(tint);
        v.setPadding(dp(pad),dp(pad),dp(pad),dp(pad));
        return v;
    }
    void click(View v,int color,int radius,Runnable f) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2415694a),round(color,radius),null));
        v.setFocusable(true);
        v.setOnClickListener(x->f.run());
    }
    void symbol(TextView v,int icon,int color,int sz) {
        Drawable d=getDrawable(icon).mutate();
        d.setTint(color); d.setBounds(0,0,dp(sz),dp(sz));
        v.setCompoundDrawables(d,null,null,null); v.setCompoundDrawablePadding(dp(8));
    }
    void header() { bar("木木安装器",false); }
    void bar(String name,boolean back) {
        panel.removeAllViews();page.scrollTo(0,0);showingHome=false;
        if(!compact) page.setBackgroundColor(BG);
        LinearLayout r=row();
        ImageView logo=back ? image(R.drawable.i_back,INK,9) : image(R.drawable.pocket,0,0);
        if(back) {click(logo,WHITE,20,this::reset);logo.setContentDescription("返回首页");}
        r.addView(logo,dp(39),dp(39));
        LinearLayout tt=stack(null);
        flex(r,tt,10);
        line(tt,name,20,INK,true,0);
        ImageView help=image(R.drawable.i_question,INK,9);
        help.setContentDescription("使用帮助");
        click(help,WHITE,24,this::help);
        r.addView(help,dp(41),dp(41));
        add(panel,r,0);
    }
    void reset() { discard(); if(compact) finish(); else home(); }
    void help() {
        new AlertDialog.Builder(this).setTitle("使用帮助")
            .setMessage("从微信或 QQ 打开\n先下载文件，再点“其他应用打开”或“分享”，选择木木安装器。没有授权时，先保存到“下载”，再从首页选取。\n\n支持的文件\nAPK、APK.1 及重复 .1 后缀，无需改名。APKS 可直接选整份文件，也能多选同一套分包。支持只有一套 APK 的 ZIP、未加密 APKM 和 XAPK。暂不支持 OBB 资源或多套设备变体。\n\n导出应用\n单包保存为 APK，分包保存为 APKS。保留原签名，不包含账号和应用数据。分包只适合配置兼容的手机。\n\n隐私\n打开与安装无需联网。搜索指定目录只读取授权范围，扫描共享存储需要单独允许管理所有文件。最近 20 条安装记录保存在手机上，可清空。")
            .setPositiveButton("知道了",null).show();
    }

    void divider(LinearLayout box) {
        View v=new View(this); v.setBackgroundColor(0xffe6ece9);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)));
        lp.leftMargin=dp(38);box.addView(v,lp);
    }
    void entry(String text,String subtitle,int icon,Runnable action) {
        LinearLayout r=row();r.setPadding(0,dp(16),0,dp(16));
        r.addView(image(icon,GREEN,0),dp(23),dp(23));
        LinearLayout fields=stack(null);flex(r,fields,15);
        line(fields,text,16,INK,false,0);
        if(!subtitle.isEmpty())line(fields,subtitle,13,SUB,false,4);
        r.addView(image(R.drawable.i_right,SUB,1),dp(18),dp(18));
        click(r,WHITE,8,action);add(panel,r,0);
    }
    void home() {
        if(compact){finish();return;}
        header();showingHome=true;page.setBackgroundColor(WHITE);
        ImageView hero=image(R.drawable.grove,0,0);
        hero.setAdjustViewBounds(true);hero.setMaxHeight(dp(156));hero.setScaleType(ImageView.ScaleType.CENTER_CROP);
        hero.setBackground(round(MINT,15));hero.setClipToOutline(true);
        add(panel,hero,20);
        button(panel,"选择安装包",true,16,this::pick);
        line(panel,"APK / APK.1 / APKS / APKM / XAPK / ZIP",12,SUB,false,9).setGravity(Gravity.CENTER);
        add(panel,new Space(this),11);
        entry("本地搜索","按文件名或格式筛选",R.drawable.i_search,()->
                startActivityForResult(new Intent(this,LocalSearch.class),SEARCH));
        divider(panel);
        entry("导出应用","保存原签名 APK 或 APKS",R.drawable.i_out,this::exportApps);
        divider(panel);
        entry("安装记录","",R.drawable.i_history,this::history);
        divider(panel);
        LinearLayout r=row();r.setPadding(0,dp(15),0,dp(15));
        r.addView(image(R.drawable.i_box,GREEN,0),dp(23),dp(23));
        LinearLayout txt=stack(null);flex(r,txt,15);
        line(txt,"快捷安装",16,INK,false,0);
        line(txt,"从其他应用打开时，校验后直接由系统确认",13,SUB,false,5);
        Switch toggle=new Switch(this);
        toggle.setContentDescription("快捷安装");
        toggle.setChecked(getSharedPreferences(PREF,0).getBoolean("quick",true));
        toggle.setOnCheckedChangeListener((v,on)->getSharedPreferences(PREF,0).edit().putBoolean("quick",on).apply());
        r.addView(toggle);click(r,WHITE,8,toggle::toggle);add(panel,r,0);
        divider(panel);
        entry("关于我与项目","",R.drawable.i_info,this::about);
    }
    void link(String url) {
        try {startActivity(new Intent(url.startsWith("mailto:")?Intent.ACTION_SENDTO:Intent.ACTION_VIEW,Uri.parse(url)));}
        catch(RuntimeException e){copy(url.replace("mailto:",""));}
    }
    void about() {
        bar("关于我",true);page.setBackgroundColor(WHITE);
        line(panel,"木木  /  CherryRum",23,INK,true,28);
        line(panel,"我把平时在手机上常用的小工具放在 MumuTools 里。第一个是木木安装器，起因是微信收到的 APK 要改名，分包也不好分享。",15,SUB,false,10);
        line(panel,"木木安装器  "+VERSION,13,GREEN,true,13);
        entry("GitHub","github.com/CherryRum",R.drawable.i_info,()->link("https://github.com/CherryRum"));
        divider(panel);
        entry("邮箱","yulin.1996@foxmail.com",R.drawable.i_chat,()->link("mailto:yulin.1996@foxmail.com"));
        divider(panel);
        entry("个人网站","api.oldletter.cn",R.drawable.i_out,()->link("https://api.oldletter.cn"));
        divider(panel);
        entry("项目源码","CherryRum / MumuTools",R.drawable.i_folder,()->link(WEB));
        divider(panel);
        entry("反馈问题","GitHub Issues",R.drawable.i_chat,()->link(WEB+"/issues"));
    }
    void pick() {
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(pick,PICK); }
        catch (ActivityNotFoundException e) {
            try { startActivityForResult(pick.setAction(Intent.ACTION_GET_CONTENT),PICK); }
            catch(RuntimeException ex){ error("请在文件管理器里选中安装包，点“分享”并选择木木安装器。"); }
        }
    }
    @Override protected void onActivityResult(int request,int code,Intent data) {
        super.onActivityResult(request,code,data);
        if ((request==PICK || request==SEARCH) && code==RESULT_OK) {quick=false;receive(data);}
        if (request==SAVE && code==RESULT_OK && data!=null) {
            if(chosen!=null) writeExport(chosen,data.getData());
            else {
                int ticket=++generation;
                busy("恢复导出");
                pool.execute(()->{
                    Export.Item found=restoreChosen==null?null:Export.find(this,restoreChosen);
                    runOnUiThread(()->{
                        if(ticket!=generation || isDestroyed())return;
                        if(found==null) error("未能恢复导出，请重新选择应用。");
                        else writeExport(found,data.getData());
                    });
                });
            }
        }
    }
    static String size(long n) {
        return n>=1048576 ? String.format(Locale.ROOT,"%.1f MB",n/1048576.0) :
                String.format(Locale.ROOT,"%.0f KB",n/1024.0);
    }
    void busy(String label) {
        if(compact){panel.removeAllViews();line(panel,"木木安装器",16,GREEN,true,0);} else header();
        LinearLayout box=compact?stack(panel):card(WHITE,28);
        progressTitle=line(box,label,18,INK,true,compact?15:0);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);progress.setMax(1000);add(box,progress,20);
        progressText=line(box,"请稍候，文件仅在本机处理。",14,SUB,false,10);
        if (!submitted && !"准备导出".equals(label)) button(panel,"取消",false,16,this::reset);
    }
    Packages.Reporter reporter(int ticket) {
        return (stage,n,total)->{
            if (ticket!=generation || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            runOnUiThread(()->{
                if (ticket!=generation || isDestroyed()) return;
                progressTitle.setText(stage);
                progress.setIndeterminate(total<=0);
                if (total>0) progress.setProgress((int)Math.min(1000,n*1000/total));
                if (total>512 || n>512) progressText.setText(size(n)+(total>0?" / "+size(total):""));
                else progressText.setText(stage.startsWith("等待") ? "请在系统弹窗中确认或取消。" : "请稍候，文件仅在本机处理。");
            });
        };
    }
    void discard() {
        generation++;
        File old=cache;
        result=null; cache=null; appIcon=null;
        if (old!=null && !pool.isShutdown()) pool.execute(()->Sources.clear(old));
    }
    void receive(Intent input) {
        discard();
        final List<Uri> files;
        try { files=Sources.extract(input); }
        catch(Packages.Problem p) { error(p.getMessage());return; }
        catch(RuntimeException ex){ error(Sources.RETRY);return; }
        busy("正在接收文件");
        int ticket=generation;
        pool.execute(()->{
            File folder=null;
            try {
                folder=Files.createTempDirectory(getCacheDir().toPath(),"import-").toFile();
                final File tmp=folder;
                Sources.Result found=Sources.open(this,files,tmp,reporter(ticket));
                Packages.Part base=found.plan.base;
        PackageManager pm=getPackageManager();
        String name=base.id;
        Drawable icon=null;
        try {
            PackageInfo info=pm.getPackageArchiveInfo(base.file.getPath(),0);
            if(info!=null && info.applicationInfo!=null) {
                info.applicationInfo.sourceDir=info.applicationInfo.publicSourceDir=base.file.getPath();
                String label=Sources.safe(info.applicationInfo.loadLabel(pm).toString());
                if(!label.isEmpty()) name=label;
                icon=info.applicationInfo.loadIcon(pm);
            }
        } catch(RuntimeException ignored) {}
                final String resolved=name;
                final Drawable artwork=icon;
                runOnUiThread(()->{
                    if(ticket!=generation || isDestroyed()) {Sources.clear(tmp);return;}
                    cache=tmp; result=found; appName=resolved; appIcon=artwork; preview();
                });
            } catch(Exception | LinkageError e) {
                Sources.clear(folder);
                String hint=e instanceof Packages.Problem ? e.getMessage() :
                    "无法解析或验证这个文件。请检查文件是否完整，并确认来源可信。";
                android.util.Log.w("PocketInstall","import: "+e.getClass().getSimpleName()+
                        (e.getStackTrace().length>0 ? " "+e.getStackTrace()[0]:""));
                runOnUiThread(()->{if(ticket==generation && !isDestroyed()) error(hint);});
            }
        });
    }

    static String hex(byte[] bytes) throws Exception {
        StringBuilder sb=new StringBuilder();
        for (byte x:MessageDigest.getInstance("SHA-256").digest(bytes)) sb.append(String.format(Locale.ROOT,"%02X",x & 255));
        return sb.toString();
    }
    PackageInfo installed(Packages.Part base) {
        sameCert=false; installedCert="";
        try {
            PackageInfo existing=getPackageManager().getPackageInfo(base.id,PackageManager.GET_SIGNING_CERTIFICATES);
            Set<String> certs=new TreeSet<>();
            if (existing.signingInfo!=null)
                for (android.content.pm.Signature sig:existing.signingInfo.getApkContentsSigners()) certs.add(hex(sig.toByteArray()));
            sameCert=certs.equals(base.certs);
            installedCert=String.join("\n",certs);
            return existing;
        } catch(Exception e) { return null; }
    }
    void infoRow(LinearLayout box,String label,String hint,int icon,Runnable action) {
        LinearLayout r=row(); r.setPadding(0,dp(12),0,dp(12));
        r.addView(image(icon,GREEN,0),dp(21),dp(21));
        LinearLayout tt=stack(null);flex(r,tt,11);
        line(tt,label,15,INK,true,0);
        if(!hint.isEmpty()) line(tt,hint,12,SUB,false,4);
        if(action!=null) {
            r.addView(image(R.drawable.i_right,SUB,1),dp(19),dp(19));
            click(r,WHITE,10,action);
        }
        add(box,r,0);
    }
    void hashDialog() {
        if(result==null)return;
        String current=String.join("\n",result.plan.base.certs);
        StringBuilder b=new StringBuilder("安装包签名证书\n").append(current);
        if(!installedCert.isEmpty()) b.append("\n\n已安装应用证书\n").append(installedCert);
        if(!result.sha256.isEmpty()) b.append("\n\n所选文件\n").append(result.sha256);
        TextView t=new TextView(this); t.setTextSize(14);t.setTextIsSelectable(true);
        t.setTypeface(Typeface.MONOSPACE);t.setText(b.toString());t.setPadding(dp(23),dp(18),dp(23),dp(8));
        ScrollView scroll=new ScrollView(this);scroll.addView(t);
        AlertDialog.Builder dlg=new AlertDialog.Builder(this).setTitle("SHA-256").setView(scroll)
                .setPositiveButton("关闭",null).setNeutralButton("复制证书",(d,w)->copy(current));
        String file=result.sha256;
        if(!file.isEmpty()) dlg.setNegativeButton("复制文件值",(d,w)->copy(file));
        dlg.show();
    }
    void copy(String s) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("SHA-256",s));
        if(Build.VERSION.SDK_INT<33) Toast.makeText(this,"已复制",Toast.LENGTH_SHORT).show();
    }
    void splitDialog() {
        if(result==null) return;
        StringBuilder b=new StringBuilder();
        for (Packages.Part p:result.plan.selected)
            b.append(p.title()).append("   ·   ").append(size(p.file.length())).append("\n");
        if (result.plan.skipped>0) b.append("\n已略过 ").append(result.plan.skipped).append(" 个其他设备配置。");
        new AlertDialog.Builder(this).setTitle("本次安装的文件").setMessage(b.toString()).setPositiveButton("关闭",null).show();
    }
    void preview() {
        if (result==null) {home(); return;}

        Packages.Plan plan=result.plan;
        Packages.Part base=plan.base;
        PackageManager pm=getPackageManager();
        PackageInfo old=installed(base);
        boolean different=old!=null && !installedCert.isEmpty() && !sameCert;
        boolean lower=old!=null && old.getLongVersionCode()>base.code;
        boolean equal=old!=null && old.getLongVersionCode()==base.code;
        boolean blocked=different || lower;
        Drawable icon=appIcon;
        taskPackage=base.id;
        taskVersion=Sources.safe(base.version);
        if(taskVersion.isEmpty())taskVersion=String.valueOf(base.code);
        boolean launch=quick && !blocked && pm.canRequestPackageInstalls() && (old==null || sameCert);
        quick=false;
        if(launch && foreground) {
            quickSubmitted=true;
            install();
            return;
        }
        bar("确认安装",true);
        LinearLayout app=card(WHITE,22);
        LinearLayout head=row();
        ImageView logo=image(R.drawable.i_box,GREEN,0);
        if(icon!=null) {logo.clearColorFilter();logo.setImageDrawable(icon);}
        head.addView(logo,dp(57),dp(57));
        LinearLayout tt=stack(null);flex(head,tt,14);
        TextView name=line(tt,appName,20,INK,true,0);
        name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);
        line(tt,base.id,13,SUB,false,5).setTextIsSelectable(true);
        add(app,head,0);
        LinearLayout meta=row();
        String[] heads={"版本","安装文件","总大小"};
        String[] vals={taskVersion,plan.selected.size()+" 个 APK",size(plan.bytes)};
        for(int i=0;i<3;i++){
            LinearLayout col=stack(null);
            line(col,heads[i],12,SUB,false,0);
            line(col,vals[i],14,INK,true,5);
            flex(meta,col,i==0?0:6);
        }
        add(app,meta,19);
        String headline=different ? "已装版本的证书不同" : lower ? "已安装更高版本" :
                old==null?"签名验证通过":equal?"同版本覆盖安装":"可更新此应用";
        String note=different ? "可能是重新签名或证书轮换。请先核对来源，系统无法直接覆盖不同签名的应用。" :
                lower ? "手机当前版本为 "+Sources.safe(old.versionName)+"，请选择相同或更高版本。" :
                sameCert ? "与已安装的 "+Sources.safe(old.versionName)+" 签名一致" :
                plan.selected.size()>1 ? "所有分包签名一致，请确认文件来源可信。" : "请确认安装文件来自可信的发布者。";
        LinearLayout status=card(blocked?SAND:MINT,14);
        TextView sign=line(status,headline,16,blocked?RED:GREEN,true,0);
        symbol(sign,blocked?R.drawable.i_info:R.drawable.i_shield,blocked?RED:GREEN,20);
        line(status,note,14,INK,false,7);
        LinearLayout details=card(WHITE,14);details.setPadding(dp(17),dp(5),dp(16),dp(5));
        infoRow(details,"安装文件",result.name,R.drawable.i_box,this::splitDialog);
        infoRow(details,"证书与文件校验","查看或复制 SHA-256",R.drawable.i_shield,this::hashDialog);
        boolean allowed=pm.canRequestPackageInstalls();
        if(!lower) {
            if(!allowed) line(panel,"首次使用请允许木木安装器安装应用，返回后再点安装。",14,SUB,false,15);
            button(panel,!allowed?"设置安装权限":equal?"覆盖安装":old!=null?"更新应用":"开始安装",true,18,()->{
                if(!pm.canRequestPackageInstalls()) {
                    fromSettings=true;
                    try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:"+getPackageName()))); }
                    catch (RuntimeException e) {
                        fromSettings=false;
                        Toast.makeText(this,"请在系统设置中搜索“安装未知应用”。",Toast.LENGTH_LONG).show();
                    }
                } else if(different) {
                    new AlertDialog.Builder(this).setTitle("签名证书不同")
                        .setMessage("这可能是开发者轮换了证书，也可能是重新签名。只有确认来源可靠时才继续，系统会再检查是否允许更新。")
                        .setNegativeButton("返回",null).setPositiveButton("交给系统检查",(d,w)->install()).show();
                } else install();
            });
        }
        button(panel,"取消并清除缓存",false,10,this::reset);
    }
    void install() {
        if (submitted || result==null) return;
        submitted=true; busy("准备系统安装");
        final int ticket=++generation;
        Packages.Plan plan=result.plan;
        pool.execute(()->{
            try { InstallStatus.submit(this,plan,reporter(ticket)); }
            catch(Exception | LinkageError e) {
                String text=e instanceof SecurityException ? "系统未允许此来源安装，请核对安装权限。" :
                        "未能提交给系统，请确认存储空间充足并重试。";
                runOnUiThread(()->{ if(ticket==generation && !isDestroyed()) finished(false,text); });
            }
        });
    }
    void confirm(Intent action) {
        pending=action;
        if (foreground) launchConfirmation();
    }
    void launchConfirmation() {
        Intent confirm=pending;
        pending=null;
        try { startActivity(confirm);InstallStatus.confirmationLaunched(this); }
        catch(RuntimeException e) {
            InstallStatus.cancel(this,sessionId);
            finished(false,"无法打开系统安装确认页，请检查系统安装器是否可用。");
        }
    }
    @Override protected void onResume() {
        super.onResume();
        foreground=true;
        if (fromSettings) { fromSettings=false; preview(); }
        if (pending!=null) launchConfirmation();
    }
    @Override protected void onPause() { foreground=false; super.onPause(); }
    void error(String text) {
        header();
        LinearLayout msg=card(WHITE,28);
        line(msg,"未能打开安装包",20,RED,true,0);
        line(msg,text,15,SUB,false,12);
        button(panel,"从手机选择文件",true,18,this::pick);
        button(panel,"返回首页",false,10,this::home);
    }

    void finished(boolean success,String text) {
        if (success && !taskPackage.isEmpty()) remember();
        submitted=false; sessionId=-1; pending=null;
        discard();
        if(quickSubmitted && (success || text.contains("已取消"))) {finish();return;}
        header();
        LinearLayout msg=card(WHITE,28);
        TextView status=line(msg,success?"安装完成":"未安装",22,success?GREEN:INK,true,0);
        symbol(status,success?R.drawable.i_tick:R.drawable.i_info,GREEN,25);
        line(msg,success?appName+"    "+taskVersion:text,15,SUB,false,12);
        Intent start=success?getPackageManager().getLaunchIntentForPackage(taskPackage):null;
        if (start!=null) button(panel,"打开应用",true,18,()->{
            try { startActivity(start);finish(); }
            catch(RuntimeException e){Toast.makeText(this,"请从桌面启动应用",Toast.LENGTH_SHORT).show();}
        });
        button(panel,"返回首页",start==null,14,this::home);
    }
    JSONArray recent() {
        try {return new JSONArray(getSharedPreferences(PREF,0).getString("history","[]"));}
        catch(JSONException e){return new JSONArray();}
    }
    void remember() {
        JSONArray a=new JSONArray(), old=recent();
        for(int i=0;i<old.length();i++) if(old.optJSONArray(i)!=null && sessionId>=0 && old.optJSONArray(i).optInt(4,-2)==sessionId) return;
        a.put(new JSONArray().put(appName).put(taskPackage).put(taskVersion).put(System.currentTimeMillis()).put(sessionId));
        for(int i=0;i<old.length() && a.length()<20;i++) a.put(old.opt(i));
        getSharedPreferences(PREF,0).edit().putString("history",a.toString()).apply();
    }
    void history() {
        bar("安装记录",true);
        JSONArray a=recent();
        if(a.length()==0){
            LinearLayout card=card(WHITE,22);
            line(card,"还没有安装记录",18,INK,true,0);
            line(card,"通过木木安装成功后，应用名称、版本和时间会显示在这里。",14,SUB,false,10);
            button(card,"选择安装包",true,18,this::pick);return;
        }
        line(panel,"仅在本机保留最近 20 条成功记录",13,SUB,false,18);
        SimpleDateFormat fmt=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA);
        for(int i=0; i<a.length();i++){
            JSONArray entry=a.optJSONArray(i);
            if(entry==null) continue;
            LinearLayout box=card(WHITE,12);
            String id=entry.optString(1);
            line(box,entry.optString(0)+"   "+entry.optString(2),16,INK,true,0);
            line(box,id,13,SUB,false,5).setTextIsSelectable(true);
            line(box,fmt.format(new Date(entry.optLong(3))),12,GREEN,false,6);
        }
        button(panel,"清空记录",false,16,()->new AlertDialog.Builder(this).setTitle("清空本机安装记录？")
                .setMessage("不会卸载应用，也不会删除安装文件。")
                .setNegativeButton("取消",null).setPositiveButton("清空",(d,w)->{
                    getSharedPreferences(PREF,0).edit().remove("history").apply(); history();
                }).show());
    }
    void exportApps() {
        int ticket=++generation;
        busy("正在读取可导出的应用");
        pool.execute(()->{
            try {
                List<Export.Item> apps=Export.apps(this);
                runOnUiThread(()->{if(ticket==generation && !isDestroyed()){ home(); chooseApp(apps); }});
            } catch(Exception e) {
                runOnUiThread(()->{if(ticket==generation && !isDestroyed()){home();
                    Toast.makeText(this,"无法读取应用列表",Toast.LENGTH_SHORT).show();}});
            }
        });
    }
    void chooseApp(List<Export.Item> all) {
        AlertDialog dialog=new AlertDialog.Builder(this).create();
        LinearLayout root=stack(null);
        root.setPadding(dp(18),dp(20),dp(18),dp(5));
        line(root,"导出应用",21,INK,true,0);
        line(root,"只保存安装文件，不包含账号和应用数据。",13,SUB,false,6);
        EditText search=new EditText(this);
        search.setSingleLine(true);search.setHint("搜索名称或包名");search.setTextSize(15);search.setTextColor(INK);
        search.setBackground(round(BG,15));search.setPadding(dp(12),dp(13),dp(12),dp(13));
        symbol(search,R.drawable.i_search,SUB,19); add(root,search,14);
        List<Export.Item> shown=new ArrayList<>(all);
        ListView list=new ListView(this);list.setDividerHeight(0);
        list.setBackgroundColor(WHITE);
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return shown.size();}
            public Export.Item getItem(int i){return shown.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View v,ViewGroup p){
                Export.Item item=getItem(i);
                LinearLayout row=stack(null);
                row.setPadding(dp(4),dp(11),dp(4),dp(11));
                LinearLayout labelBar=MainActivity.this.row();
                LinearLayout title=stack(null);
                flex(labelBar,title,0);
                TextView name=line(title,item.label,16,INK,true,0);
                name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
                TextView tag=new TextView(MainActivity.this);
                tag.setText(item.count>1?"APKS":"APK");tag.setTextSize(11);
                tag.setTextColor(GREEN);tag.setBackground(round(MINT,9));
                tag.setPadding(dp(8),dp(3),dp(8),dp(3));labelBar.addView(tag);
                add(row,labelBar,0);
                line(row,item.id,12,SUB,false,3);
                line(row,item.version+"   ·   "+size(item.bytes)+(item.system?"   ·   系统应用":""),12,SUB,false,3);
                return row;
            }
        };
        list.setAdapter(adapter);
        root.addView(list,new LinearLayout.LayoutParams(-1,Math.min(dp(430),getResources().getDisplayMetrics().heightPixels/2)));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int n,int m){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable txt){
                String q=txt.toString().trim().toLowerCase(Locale.ROOT);
                shown.clear();
                for(Export.Item item:all) if((item.label+" "+item.id).toLowerCase(Locale.ROOT).contains(q)) shown.add(item);
                search.setError(shown.isEmpty()?"找不到匹配的可启动应用":null);
                adapter.notifyDataSetChanged();list.setSelection(0);
            }
        });
        list.setOnItemClickListener((p,v,i,l)->{
            chosen=shown.get(i); dialog.dismiss();
            Intent save=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(chosen.count>1?"application/octet-stream":"application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_TITLE,chosen.filename());
            try {startActivityForResult(save,SAVE);}
            catch(RuntimeException e){ Toast.makeText(this,"系统文件选择器不可用。",Toast.LENGTH_LONG).show(); }
        });
        dialog.setView(root);dialog.setButton(AlertDialog.BUTTON_NEGATIVE,"关闭",(DialogInterface.OnClickListener)null);
        dialog.show();
    }
    void writeExport(Export.Item item,Uri uri) {
        int ticket=++generation;
        busy("准备导出");
        pool.execute(()->{
            try {
                Export.write(this,item,uri,reporter(ticket));
                runOnUiThread(()->{
                    if(ticket!=generation || isDestroyed())return;
                    header();LinearLayout box=card(WHITE,22);
                    line(box,"导出完成",22,GREEN,true,0);
                    line(box,item.label+"   ·   "+item.count+" 个 APK",16,INK,true,12);
                    line(box,item.count==1?"已保存原签名 APK。":"已保存为一个 APKS 文件，里面的分包保留原始签名。对方需使用支持分包的安装器。",14,SUB,false,8);
                    button(panel,"分享文件",true,18,()->{
                        Intent send=new Intent(Intent.ACTION_SEND).setType(item.count>1?"application/octet-stream":"application/vnd.android.package-archive")
                            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        send.setClipData(ClipData.newRawUri("安装包",uri));
                        try { startActivity(Intent.createChooser(send,"分享安装文件")); }
                        catch(RuntimeException e){ Toast.makeText(this,"请从保存位置分享文件。",Toast.LENGTH_SHORT).show(); }
                    });
                    button(panel,"返回首页",false,12,this::home);
                });
            } catch(Exception e) {
                runOnUiThread(()->{
                    if(ticket!=generation || isDestroyed())return;
                    header();LinearLayout box=card(WHITE,24);
                    line(box,"导出未完成",19,RED,true,0);
                    line(box,e instanceof Packages.Problem ? e.getMessage():"请换一个保存位置，并删除未完成的文件。",14,SUB,false,10);
                    button(panel,"返回首页",true,16,this::home);
                });
            }
        });
    }
    @Override protected void onDestroy() {
        generation++;
        InstallStatus.detach(this);
        pool.shutdownNow();
        Sources.clear(cache);
        super.onDestroy();
    }
}

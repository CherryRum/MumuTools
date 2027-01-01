package cn.pocket.installer;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.Settings;
import android.text.*;
import android.text.format.Formatter;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static cn.pocket.installer.MainActivity.*;

/** Search on request only. The directory index lives only for this screen. */
public final class LocalSearch extends Activity {
    private static final int TREE=21, PICK=22, ACCESS=23;
    private static final int MAX_HITS=4000, MAX_DIRS=20000, MAX_ENTRIES=300000;
    private static final String[] TABS={"全部","APK","APK.1","APKS","其他"};
    private static final Pattern ONE=Pattern.compile(".*\\.apk(?:\\.1)+$");
    private static final Pattern SET=Pattern.compile(".*\\.apks(?:\\.1)*$");
    private static final Pattern OTHER=Pattern.compile(".*\\.(?:xapk|apkm|zip)(?:\\.1)*$");
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final List<Hit> all=new ArrayList<>(), shown=new ArrayList<>();
    private final TextView[] tabs=new TextView[TABS.length];
    private final SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
    private EditText query;
    private TextView status,empty,stop;
    private ListView list;
    private int tab;
    private String message="";
    private Scan active;
    private Future<?> job;

    private static int kind(String raw) {
        String name=raw.toLowerCase(Locale.ROOT);
        if (name.endsWith(".apk")) return 1;
        if (ONE.matcher(name).matches()) return 2;
        if (SET.matcher(name).matches()) return 3;
        if (OTHER.matcher(name).matches()) return 4;
        return -1;
    }
    private static final class Hit {
        final String name, folder;
        final Uri uri;
        final long bytes,time;
        final int type;
        Hit(String name,String folder,Uri uri,long bytes,long time,int type) {
            this.name=name; this.folder=folder; this.uri=uri;
            this.bytes=bytes; this.time=time; this.type=type;
        }
    }

    int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    GradientDrawable shape(int color,int radius) {
        GradientDrawable g=new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    LinearLayout row() {
        LinearLayout p=new LinearLayout(this); p.setGravity(Gravity.CENTER_VERTICAL);return p;
    }
    TextView text(String s,int size,int color,boolean bold) {
        TextView v=new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }
    TextView action(String label,boolean primary,Runnable run) {
        TextView b=text(label,14,primary?WHITE:GREEN,true);
        b.setGravity(Gravity.CENTER); b.setMinHeight(dp(46)); b.setFocusable(true);
        b.setPadding(dp(10),dp(7),dp(10),dp(7));
        b.setBackground(shape(primary?GREEN:WHITE,14));
        b.setOnClickListener(v->run.run()); return b;
    }
    void weight(LinearLayout row, View v,int left) {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);
        p.leftMargin=dp(left); row.addView(v,p);
    }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root=row();root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16),dp(10),dp(16),dp(12));
        if(Build.VERSION.SDK_INT>=30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,w)->{
                android.graphics.Insets i=w.getInsets(WindowInsets.Type.systemBars()|
                        WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(i.left+dp(16),i.top+dp(10),i.right+dp(16),i.bottom+dp(12));
                return w;
            });
        }
        LinearLayout top=row();
        ImageView back=new ImageView(this); back.setImageResource(R.drawable.i_back);
        back.setColorFilter(INK);back.setContentDescription("返回");
        back.setPadding(dp(10),dp(10),dp(10),dp(10)); back.setBackground(shape(WHITE,22));
        back.setOnClickListener(v->finish()); top.addView(back,dp(42),dp(42));
        weight(top,text("本地安装包",20,INK,true),12);
        top.addView(action("直接选文件",false,()->pick(false)));
        root.addView(top,-1,-2);
        query=new EditText(this); query.setHint("搜索文件名或文件夹"); query.setTextSize(16);
        query.setSingleLine();query.setTextColor(INK);query.setHintTextColor(SUB);
        query.setPadding(dp(14),dp(13),dp(14),dp(13));query.setBackground(shape(WHITE,15));
        Drawable search=getDrawable(R.drawable.i_search).mutate(); search.setTint(SUB);
        search.setBounds(0,0,dp(20),dp(20));query.setCompoundDrawables(search,null,null,null);
        query.setCompoundDrawablePadding(dp(9));query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v,action,e)->{hideKeyboard();return true;});
        LinearLayout.LayoutParams field=new LinearLayout.LayoutParams(-1,-2);
        field.topMargin=dp(13);root.addView(query,field);
        HorizontalScrollView strip=new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout filters=row();filters.setPadding(0,dp(10),0,0);
        for(int k=0;k<TABS.length;k++) {
            final int pos=k;
            tabs[k]=action(TABS[k],false,()->{tab=pos; filter();list.setSelection(0);});
            TextView v=tabs[k];v.setMinHeight(dp(37));v.setMinWidth(dp(60));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
            lp.rightMargin=dp(6);filters.addView(v,lp);
        }
        strip.addView(filters);root.addView(strip,-1,-2);
        LinearLayout summary=row();summary.setMinimumHeight(dp(44));
        status=text("",13,SUB,false);weight(summary,status,0);
        stop=action("停止",false,()->{cancel();message="已停止";filter();});
        summary.addView(stop);root.addView(summary,-1,-2);
        FrameLayout body=new FrameLayout(this);
        list=new ListView(this);list.setDivider(new ColorDrawable(0xffdce7e0));list.setDividerHeight(1);
        list.setAdapter(adapter);list.setOnItemClickListener((p,v,pos,id)->choose(shown.get(pos).uri));
        list.setOnTouchListener((v,e)->{if (e.getAction()==MotionEvent.ACTION_DOWN) hideKeyboard();return false;});
        empty=text("",15,SUB,false);empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(5),1);empty.setPadding(dp(12),0,dp(12),0);
        body.addView(list);body.addView(empty);list.setEmptyView(empty);
        root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout actions=row();actions.setPadding(0,dp(10),0,0);
        weight(actions,action("选择文件夹",Build.VERSION.SDK_INT<30,()->pick(true)),0);
        if(Build.VERSION.SDK_INT>=30) weight(actions,action("扫描手机",true,this::phone),9);
        root.addView(actions,-1,-2);
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable text) {filter();list.setSelection(0);}
        });
        root.setFocusableInTouchMode(true);root.requestFocus();setContentView(root);filter();
    }
    void hideKeyboard() {
        if (query.hasFocus()) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(),0);
            query.clearFocus();
        }
    }
    void filter() {
        for (int i=0;i<tabs.length;i++) {
            tabs[i].setTextColor(i==tab?WHITE:GREEN);
            tabs[i].setBackground(shape(i==tab?GREEN:MINT,18));tabs[i].setSelected(i==tab);
        }
        String q=query.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for(Hit h:all) if ((tab==0 || tab==h.type) && (q.isEmpty() ||
                h.name.toLowerCase(Locale.ROOT).contains(q) || h.folder.toLowerCase(Locale.ROOT).contains(q)))
            shown.add(h);
        stop.setVisibility(active==null?View.GONE:View.VISIBLE);
        status.setText(message.isEmpty()?"按修改时间排序":message+"  ·  "+shown.size()+" / "+all.size()+" 个文件");
        String hint=Build.VERSION.SDK_INT>=30 ?
                "选择文件夹，只搜索你授权的目录。\n也可扫描手机，需允许管理所有文件。" :
                "选择文件夹，搜索你授权的目录。";
        if(active!=null) hint="正在查找安装包…";
        else if(!all.isEmpty()) hint="没有匹配的文件，请更换关键词或格式。";
        else if(!message.isEmpty()) hint="没有找到可读的安装包。\n请换一个文件夹，或直接选择文件。";
        if(tab==4) hint+="\n其他格式包括 ZIP、APKM 和 XAPK。";
        empty.setText(hint);adapter.notifyDataSetChanged();
    }
    final BaseAdapter adapter=new BaseAdapter() {
        public int getCount(){ return shown.size(); }
        public Hit getItem(int p){return shown.get(p);}
        public long getItemId(int p){return p;}
        public View getView(int pos, View old, ViewGroup parent) {
            LinearLayout box=(LinearLayout)old;
            if(box==null) {
                box=row();box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(3),dp(13),dp(3),dp(13));
                for(int i=0;i<3;i++) {
                    TextView v=text("",i==0?16:13,i==0?INK:SUB,i==0);
                    v.setSingleLine();v.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    if(i>0) v.setPadding(0,dp(3),0,0);
                    box.addView(v,-1,-2);
                }
            }
            Hit h=getItem(pos);
            ((TextView)box.getChildAt(0)).setText(Sources.safe(h.name));
            ((TextView)box.getChildAt(1)).setText(Sources.safe(h.folder));
            ((TextView)box.getChildAt(2)).setText((h.bytes<0?"大小未知":Formatter.formatFileSize(LocalSearch.this,h.bytes))+
                    "     "+(h.time<=0?"时间未知":date.format(new Date(h.time))));
            return box;
        }
    };
    void choose(Uri uri) {
        cancel();
        Intent result=new Intent(this,MainActivity.class).setData(uri);
        if("content".equals(uri.getScheme())) result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(RESULT_OK,result);finish();
    }
    void pick(boolean tree) {
        hideKeyboard();
        Intent i=new Intent(tree?Intent.ACTION_OPEN_DOCUMENT_TREE:Intent.ACTION_OPEN_DOCUMENT);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(!tree) i.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {startActivityForResult(i,tree?TREE:PICK);}
        catch(RuntimeException ex){notice("系统文件选择器不可用，请在文件管理器中分享文件给木木。");}
    }
    void notice(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    void phone() {
        hideKeyboard();
        if(Build.VERSION.SDK_INT<30) {pick(true);return;}
        if(Environment.isExternalStorageManager()){start(null);return;}
        new AlertDialog.Builder(this).setTitle("扫描手机存储")
            .setMessage("需要在系统设置中允许木木管理所有文件。此权限可读写共享存储，扫描只读取文件名、路径、大小和时间。将跳过隐藏目录和受限目录。\n\n可以跳过授权，改为选择文件夹或直接选文件。")
            .setNegativeButton("取消",null).setNeutralButton("选择文件夹",(d,w)->pick(true))
            .setPositiveButton("前往设置",(d,w)->{
                try {startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:"+getPackageName())),ACCESS);}
                catch(RuntimeException e) {
                    try {startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),ACCESS);}
                    catch(RuntimeException unavailable){notice("系统未提供此设置，请选择文件夹。");}
                }
            }).show();
    }
    @Override protected void onActivityResult(int code,int status,Intent data) {
        super.onActivityResult(code,status,data);
        if(code==ACCESS && Build.VERSION.SDK_INT>=30) {
            if(Environment.isExternalStorageManager()) start(null);
            else notice("未授权，仍可选择文件夹或直接选择文件。");
        } else if(status==RESULT_OK && data!=null && data.getData()!=null) {
            Uri uri=data.getData();
            if(!"content".equals(uri.getScheme())) {notice("请选择系统文件管理器提供的文件。");return;}
            if(code==TREE && DocumentsContract.isTreeUri(uri)) start(uri);
            if(code==PICK) choose(uri);
        }
    }
    void start(Uri tree) {
        cancel();all.clear();message="正在搜索";
        active=new Scan(tree);filter();job=executor.submit(active);
    }
    void cancel() {
        Scan old=active;active=null;
        if(job!=null) job.cancel(true);
        if(old!=null) old.signal.cancel();
    }
    @Override protected void onDestroy(){cancel();executor.shutdownNow();super.onDestroy();}

    final class Scan implements Runnable {
        final Uri tree;
        final CancellationSignal signal=new CancellationSignal();
        final List<Hit> pending=new ArrayList<>();
        int count,entries,dirs;
        long last;
        boolean limited,skipped;
        Scan(Uri tree){this.tree=tree;}
        boolean running(){
            if(signal.isCanceled() || Thread.currentThread().isInterrupted()) return false;
            if(count>=MAX_HITS || entries>=MAX_ENTRIES){limited=true;return false;}
            return true;
        }
        void add(Hit hit) {
            pending.add(hit);count++;
            if(SystemClock.uptimeMillis()-last>600) publish(false,"正在搜索");
        }
        void publish(boolean done,String label) {
            last=SystemClock.uptimeMillis();
            List<Hit> batch=new ArrayList<>(pending);pending.clear();
            runOnUiThread(()->{
                if(active!=this || isDestroyed()) return;
                all.addAll(batch);
                all.sort((a,b)->Long.compare(b.time,a.time));
                if(done) active=null;
                message=label;filter();
            });
        }
        @Override public void run() {
            try {
                if(tree==null) disk();else directory();
                publish(true,limited?"已达上限，请缩小范围":skipped?"完成，已略过受限目录":"搜索完成");
            } catch(Exception e) {publish(true,"读取受限，请重新选择");}
        }
        void disk() throws IOException {
            Path root=Environment.getExternalStorageDirectory().getCanonicalFile().toPath();
            Deque<Path> todo=new ArrayDeque<>();todo.add(root);
            while(!todo.isEmpty() && running()) {
                Path dir=todo.removeFirst();
                try(DirectoryStream<Path> paths=Files.newDirectoryStream(dir)) {
                    for(Path file:paths) {
                        if(!running()) return;
                        entries++;
                        String name=file.getFileName().toString();
                        if(name.startsWith(".") || Files.isSymbolicLink(file)) continue;
                        if(Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS)) {
                            if(dir.equals(root.resolve("Android")) &&
                                    ("data".equalsIgnoreCase(name)||"obb".equalsIgnoreCase(name))) continue;
                            if(++dirs>MAX_DIRS){limited=true;continue;}
                            todo.addLast(file);
                        } else {
                            int type=kind(name);
                            if(type<0) continue;
                            File f=file.toFile();
                            if(!f.isFile() || !f.canRead()) continue;
                            String folder=dir.equals(root)?"手机存储":root.relativize(dir).toString();
                            add(new Hit(name,folder,Uri.fromFile(f),f.length(),f.lastModified(),type));
                        }
                    }
                } catch(IOException | SecurityException | DirectoryIteratorException e){skipped=true;}
            }
        }
        void directory() {
            String root=DocumentsContract.getTreeDocumentId(tree);
            String label=root.substring(Math.max(root.lastIndexOf(':'),root.lastIndexOf('/'))+1);
            Deque<String[]> todo=new ArrayDeque<>();
            Set<String> seen=new HashSet<>();seen.add(root);
            todo.add(new String[]{root,label.isEmpty()?"所选文件夹":label});
            String[] fields={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
            while(!todo.isEmpty() && running()) {
                String[] dir=todo.removeFirst();
                Uri child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,dir[0]);
                try(Cursor c=getContentResolver().query(child,fields,null,null,null,signal)) {
                    if(c==null){skipped=true;continue;}
                    int idCol=c.getColumnIndexOrThrow(fields[0]),nameCol=c.getColumnIndexOrThrow(fields[1]),
                            mimeCol=c.getColumnIndexOrThrow(fields[2]),bytes=c.getColumnIndex(fields[3]),time=c.getColumnIndex(fields[4]);
                    while(running() && c.moveToNext()) {
                        entries++;
                        String id=c.getString(idCol),name=c.getString(nameCol);
                        if(id==null || name==null || name.startsWith(".")) continue;
                        if(Document.MIME_TYPE_DIR.equals(c.getString(mimeCol))) {
                            if(seen.size()>=MAX_DIRS){limited=true;continue;}
                            if(seen.add(id)) todo.addLast(new String[]{id,Sources.safe(dir[1]+"/"+name)});
                        } else {
                            int type=kind(name);if(type<0) continue;
                            add(new Hit(name,dir[1],DocumentsContract.buildDocumentUriUsingTree(tree,id),
                                    bytes<0 || c.isNull(bytes)?-1:c.getLong(bytes),
                                    time<0 || c.isNull(time)?0:c.getLong(time),type));
                        }
                    }
                } catch(RuntimeException e){skipped=true;}
            }
        }
    }
}

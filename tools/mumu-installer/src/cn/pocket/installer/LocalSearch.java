package cn.pocket.installer;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Paint;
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

/** Search on request only. The directory index lives only for this screen. */
public final class LocalSearch extends Activity {
    private static final int TREE=21, ACCESS=23;
    private static final int WHITE=0xffffffff, INK=0xff202122, SUB=0xff717276,
            ACCENT=0xffd94b1e, MARK=0xffff5b2a, FIELD=0xfff3f3f2;
    private static final int MAX_HITS=4000, MAX_DIRS=20000, MAX_ENTRIES=300000;
    private static final String[] TABS={"全部","APK","APK.1","APKS","其他"};
    private static final String[] ORDER={"时间 ↓","大小 ↓","名称"};
    private static final Pattern ONE=Pattern.compile(".*\\.apk(?:\\.1)+$");
    private static final Pattern SET=Pattern.compile(".*\\.apks(?:\\.1)*$");
    private static final Pattern OTHER=Pattern.compile(".*\\.(?:xapk|apkm)(?:\\.1)*$");
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final List<Hit> all=new ArrayList<>(), shown=new ArrayList<>();
    private final TextView[] tabs=new TextView[TABS.length];
    private final View[] marks=new View[TABS.length];
    private final SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
    private EditText query;
    private TextView status,empty,sortButton,scanButton;
    private ListView list;
    private int tab,sort;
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
    TextView action(String label,int color,Runnable run) {
        TextView b=text(label,14,color,false);
        b.setGravity(Gravity.CENTER); b.setMinHeight(dp(46)); b.setFocusable(true);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x15000000),null,shape(WHITE,4)));
        b.setOnClickListener(v->run.run()); return b;
    }
    void weight(LinearLayout row, View v,int left) {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);
        p.leftMargin=dp(left); row.addView(v,p);
    }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sort=getSharedPreferences("local",0).getInt("sort",0);
        if(sort<0 || sort>=ORDER.length) sort=0;
        getWindow().setStatusBarColor(WHITE);
        getWindow().setNavigationBarColor(WHITE);
        LinearLayout root=row();root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(WHITE);
        root.setPadding(dp(20),dp(6),dp(20),dp(14));
        LinearLayout top=row();
        ImageView back=new ImageView(this); back.setImageResource(R.drawable.i_back);
        back.setColorFilter(INK);back.setContentDescription("返回");
        back.setPadding(0,dp(11),dp(14),dp(11));back.setFocusable(true);
        back.setOnClickListener(v->finish()); top.addView(back,dp(40),dp(48));
        weight(top,text("本地搜索",20,INK,true),0);
        TextView folder=action("选择文件夹",ACCENT,this::pick);
        folder.setPadding(dp(8),0,0,0);top.addView(folder);
        root.addView(top,-1,-2);
        query=new EditText(this); query.setHint("搜索文件名或文件夹"); query.setTextSize(15);
        query.setSingleLine();query.setTextColor(INK);query.setHintTextColor(SUB);
        query.setPadding(dp(13),dp(11),dp(13),dp(11));query.setBackground(shape(FIELD,10));
        query.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        Drawable search=getDrawable(R.drawable.i_search).mutate(); search.setTint(SUB);
        search.setBounds(0,0,dp(20),dp(20));query.setCompoundDrawables(search,null,null,null);
        query.setCompoundDrawablePadding(dp(9));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setOnEditorActionListener((v,action,e)->{hideKeyboard();return true;});
        LinearLayout.LayoutParams field=new LinearLayout.LayoutParams(-1,-2);
        field.topMargin=dp(9);root.addView(query,field);
        LinearLayout filters=row();filters.setPadding(0,dp(4),0,0);
        for(int k=0;k<TABS.length;k++) {
            final int pos=k;
            LinearLayout cell=row();cell.setOrientation(LinearLayout.VERTICAL);cell.setGravity(Gravity.CENTER);
            tabs[k]=action(TABS[k],SUB,()->{tab=pos;filter();list.setSelection(0);});
            tabs[k].setSingleLine();
            tabs[k].setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            cell.addView(tabs[k],-1,-2);
            marks[k]=new View(this);marks[k].setBackground(shape(MARK,2));
            cell.addView(marks[k],dp(20),dp(3));weight(filters,cell,0);
        }
        root.addView(filters,-1,-2);
        View divider=new View(this);divider.setBackgroundColor(0xffeeeeee);root.addView(divider,-1,1);
        LinearLayout summary=row();summary.setMinimumHeight(dp(44));
        status=text("",13,SUB,false);weight(summary,status,0);
        sortButton=action(ORDER[sort],SUB,()->{
            sort=(sort+1)%ORDER.length;
            getSharedPreferences("local",0).edit().putInt("sort",sort).apply();
            sortResults();filter();list.setSelection(0);
        });
        sortButton.setPadding(dp(14),0,0,0);
        summary.addView(sortButton);root.addView(summary,-1,-2);
        FrameLayout body=new FrameLayout(this);
        list=new ListView(this);list.setDivider(new ColorDrawable(0xffeeeeee));list.setDividerHeight(1);
        list.setAdapter(adapter);list.setOnItemClickListener((p,v,pos,id)->choose(shown.get(pos).uri));
        list.setOnTouchListener((v,e)->{if (e.getAction()==MotionEvent.ACTION_DOWN) hideKeyboard();return false;});
        empty=text("",15,SUB,false);empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(5),1);empty.setPadding(dp(12),0,dp(12),0);
        body.addView(list);body.addView(empty);list.setEmptyView(empty);
        root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        scanButton=action("扫描手机",WHITE,()->{
            if(active==null) phone();
            else {cancel();message="已停止";filter();}
        });
        scanButton.setTextSize(16);scanButton.setTypeface(Typeface.DEFAULT_BOLD);scanButton.setMinHeight(dp(52));
        scanButton.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),shape(INK,12),null));
        LinearLayout.LayoutParams actionParams=new LinearLayout.LayoutParams(-1,-2);
        actionParams.topMargin=dp(10);root.addView(scanButton,actionParams);
        if(Build.VERSION.SDK_INT>=30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,w)->{
                android.graphics.Insets i=w.getInsets(WindowInsets.Type.systemBars()|
                        WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(i.left+dp(20),i.top+dp(6),i.right+dp(20),i.bottom+dp(14));
                boolean tight=w.isVisible(WindowInsets.Type.ime()) &&
                        getResources().getDisplayMetrics().heightPixels-i.top-i.bottom<dp(370);
                top.setVisibility(tight?View.GONE:View.VISIBLE);
                scanButton.setVisibility(tight?View.GONE:View.VISIBLE);
                return w;
            });
        }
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
    void sortResults() {
        java.text.Collator collator=java.text.Collator.getInstance(Locale.CHINA);
        all.sort((a,b)->{
            int order=sort==0?Long.compare(b.time,a.time):sort==1?Long.compare(b.bytes,a.bytes):0;
            if(order!=0) return order;
            int names=collator.compare(a.name,b.name);
            return names!=0?names:a.folder.compareToIgnoreCase(b.folder);
        });
    }
    void filter() {
        for (int i=0;i<tabs.length;i++) {
            tabs[i].setTextColor(i==tab?INK:SUB);
            tabs[i].setTypeface(i==tab?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
            tabs[i].setSelected(i==tab);
            marks[i].setVisibility(i==tab?View.VISIBLE:View.INVISIBLE);
        }
        String q=query.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for(Hit h:all) if ((tab==0 || tab==h.type) && (q.isEmpty() ||
                h.name.toLowerCase(Locale.ROOT).contains(q) || h.folder.toLowerCase(Locale.ROOT).contains(q)))
            shown.add(h);
        scanButton.setText(active==null?"扫描手机":"停止扫描");
        sortButton.setText(ORDER[sort]);
        sortButton.setContentDescription("排序方式，"+ORDER[sort]+"，点按切换");
        String counter=shown.size()+" 个文件";
        status.setText(message.isEmpty()?counter:counter+"  ·  "+message);
        String hint=Build.VERSION.SDK_INT>=30 ?
                "选择文件夹，或扫描手机查找安装包" :
                "选择文件夹，搜索你授权的目录";
        if(active!=null) hint="正在查找安装包…";
        else if(!all.isEmpty()) hint="没有匹配的文件，请更换关键词或格式。";
        else if(job!=null) hint="没有找到可读的安装包，请换一个文件夹。";
        if(tab==4) hint+="\n其他格式包括 APKM 和 XAPK。";
        empty.setText(hint);adapter.notifyDataSetChanged();
    }
    /** A folded document with a format marker, drawn on a 44 x 50 grid. */
    final class DocumentMark extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Path paper=new android.graphics.Path(),fold=new android.graphics.Path();
        String label="APK";
        int color=MARK;
        DocumentMark(){
            super(LocalSearch.this);
            paper.moveTo(10,2);paper.lineTo(30,2);paper.lineTo(42,14);paper.lineTo(42,43);
            paper.quadTo(42,48,37,48);paper.lineTo(10,48);paper.quadTo(5,48,5,43);
            paper.lineTo(5,7);paper.quadTo(5,2,10,2);paper.close();
            fold.moveTo(30,2);fold.lineTo(42,14);fold.lineTo(34,14);fold.quadTo(30,14,30,10);fold.close();
            paint.setTypeface(Typeface.DEFAULT_BOLD);paint.setTextAlign(Paint.Align.CENTER);
        }
        void show(Hit h){
            label=h.type==1?"APK":h.type==2?".1":h.type==3?"APKS":
                    h.name.toLowerCase(Locale.ROOT).matches(".*\\.apkm(?:\\.1)*$")?"APKM":"XAPK";
            color=h.type<=2?MARK:INK;
            invalidate();
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.save();c.scale(getWidth()/44f,getHeight()/50f);
            paint.setColor(0xffe8e8e7);c.drawPath(paper,paint);
            paint.setColor(0xffc6c7c9);c.drawPath(fold,paint);
            float w=label.length()==2?21:label.length()==3?29:35;
            paint.setColor(color);c.drawRoundRect(0,26,w,42,3,3,paint);
            paint.setColor(WHITE);paint.setTextSize(label.length()==2?12:10);
            c.drawText(label,w/2,34-(paint.ascent()+paint.descent())/2,paint);
            c.restore();
        }
    }
    final class ItemRow extends LinearLayout {
        final DocumentMark mark=new DocumentMark();
        final TextView name=text("",15,INK,true), meta=text("",12,SUB,false), path=text("",12,SUB,false);
        ItemRow(){
            super(LocalSearch.this);
            setGravity(Gravity.CENTER_VERTICAL);setPadding(0,dp(13),0,dp(13));
            addView(mark,dp(44),dp(50));
            LinearLayout info=row();info.setOrientation(VERTICAL);
            for(TextView line:new TextView[]{name,meta,path}){
                line.setSingleLine();line.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                if(line!=name) line.setPadding(0,dp(3),0,0);
                info.addView(line,-1,-2);
            }
            weight(this,info,13);
            ImageView arrow=new ImageView(LocalSearch.this);
            arrow.setImageResource(R.drawable.i_right);arrow.setColorFilter(0xffa5a6a8);
            arrow.setPadding(dp(8),0,0,0);addView(arrow,dp(25),dp(17));
        }
        void bind(Hit h){
            mark.show(h);name.setText(Sources.safe(h.name));path.setText(Sources.safe(h.folder));
            meta.setText((h.bytes<0?"大小未知":Formatter.formatFileSize(LocalSearch.this,h.bytes))+
                    "  ·  "+(h.time<=0?"时间未知":date.format(new Date(h.time))));
        }
    }
    final BaseAdapter adapter=new BaseAdapter() {
        public int getCount(){ return shown.size(); }
        public Hit getItem(int p){return shown.get(p);}
        public long getItemId(int p){return p;}
        public View getView(int pos, View old, ViewGroup parent) {
            ItemRow line=old==null?new ItemRow():(ItemRow)old;
            line.bind(getItem(pos));return line;
        }
    };
    void choose(Uri uri) {
        cancel();
        Intent result=new Intent();
        if("file".equals(uri.getScheme())) result.putExtra("local_file",uri.getPath());
        else if("content".equals(uri.getScheme())) result.setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        else return;
        setResult(RESULT_OK,result);finish();
    }
    void pick() {
        hideKeyboard();
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {startActivityForResult(i,TREE);}
        catch(RuntimeException ex){notice("系统文件选择器不可用，请在文件管理器中分享文件给木木。");}
    }
    void notice(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    void phone() {
        hideKeyboard();
        if(Build.VERSION.SDK_INT<30) {pick();return;}
        if(Environment.isExternalStorageManager()){start(null);return;}
        new AlertDialog.Builder(this).setTitle("扫描手机存储")
            .setMessage("请在系统设置中允许木木管理所有文件。此权限可读写共享存储，扫描只读取文件名、路径、大小和时间，并跳过隐藏和受限目录。\n\n也可以跳过授权，只选择一个文件夹。")
            .setNegativeButton("取消",null).setNeutralButton("选择文件夹",(d,w)->pick())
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
            else notice("未授权，仍可选择文件夹。");
        } else if(status==RESULT_OK && data!=null && data.getData()!=null) {
            Uri uri=data.getData();
            if(!"content".equals(uri.getScheme())) {notice("请选择系统文件管理器提供的文件。");return;}
            if(code==TREE && DocumentsContract.isTreeUri(uri)) start(uri);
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
                sortResults();
                if(done) active=null;
                message=label;filter();
            });
        }
        @Override public void run() {
            try {
                if(tree==null) disk();else directory();
                publish(true,limited?"已达上限，请缩小范围":skipped?"已略过受限目录":"");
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

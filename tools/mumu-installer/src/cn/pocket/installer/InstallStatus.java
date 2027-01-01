package cn.pocket.installer;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import static android.content.pm.PackageInstaller.*;

public final class InstallStatus extends BroadcastReceiver {
    private static final ConcurrentHashMap<Integer,WeakReference<MainActivity>> live=new ConcurrentHashMap<>();
    // Keep the system's confirmation Intent in memory only. Never serialize its grants.
    private static final ConcurrentHashMap<Integer,Intent> pending=new ConcurrentHashMap<>();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final int NONE=0, WAITING=1, CONFIRM=2, LAUNCHED=3, OK=4, FAILED=5;
    private static final long TIMEOUT=10*60_000L, KEEP=24*60*60_000L;

    private static SharedPreferences store(Context ctx) {
        return ctx.getSharedPreferences("install_sessions",Context.MODE_PRIVATE);
    }
    private static void forget(SharedPreferences.Editor edit,int id) {
        edit.remove("state/"+id).remove("until/"+id).remove("message/"+id);
    }
    private static void begin(MainActivity activity,int id) throws IOException {
        SharedPreferences prefs=store(activity);
        SharedPreferences.Editor edit=prefs.edit();
        long now=System.currentTimeMillis();
        for (String key:prefs.getAll().keySet()) {
            if (key.startsWith("until/") && prefs.getLong(key,0)<now-KEEP)
                forget(edit,Integer.parseInt(key.substring(6)));
        }
        // Write before commit, so a receiver started in a new process can find its session.
        if (!edit.putInt("state/"+id,WAITING).putLong("until/"+id,now+TIMEOUT)
                .remove("message/"+id).commit()) throw new IOException("session storage unavailable");
        activity.sessionId=id;
        live.put(id,new WeakReference<>(activity));
        watch(activity.getApplicationContext(),id,TIMEOUT);
    }
    private static MainActivity bound(int id) {
        WeakReference<MainActivity> ref=live.get(id);
        MainActivity a=ref==null ? null : ref.get();
        return a!=null && !a.isDestroyed() && !a.isFinishing() && a.sessionId==id ? a : null;
    }
    static void detach(MainActivity a) {
        int id=a.sessionId;
        WeakReference<MainActivity> ref=live.get(id);
        if (ref!=null && ref.get()==a) live.remove(id,ref);
    }
    static void confirmationLaunched(MainActivity a) {
        int id=a.sessionId;
        if (pending.remove(id)!=null) store(a).edit().putInt("state/"+id,LAUNCHED).apply();
    }
    static boolean restore(MainActivity a,int id) {
        if (id<0) return false;
        SharedPreferences prefs=store(a);
        int state=prefs.getInt("state/"+id,NONE);
        long remaining=prefs.getLong("until/"+id,0)-System.currentTimeMillis();
        if (state==NONE) return false;
        if (state==OK || state==FAILED) {
            if (remaining < -KEEP) return false;
            a.sessionId=id;
            a.finished(state==OK,prefs.getString("message/"+id,""));
            return true;
        }
        Intent prompt=pending.get(id);
        if (remaining<=0 || (state==CONFIRM && prompt==null)) {
            // A launched system installer owns the user's decision, even after our UI times out.
            if (state!=LAUNCHED) cancel(a,id);
            return false;
        }
        try {
            // A final broadcast can still be queued after the system removes the session.
            if (a.getPackageManager().getPackageInstaller().getSessionInfo(id)==null) return false;
        } catch (RuntimeException e) { return false; }
        a.sessionId=id;
        live.put(id,new WeakReference<>(a));
        watch(a.getApplicationContext(),id,Math.min(remaining,TIMEOUT));
        if (state==CONFIRM) a.confirm(prompt);
        return true;
    }
    private static void watch(Context app,int id,long delay) {
        main.postDelayed(()->{
            int state=store(app).getInt("state/"+id,NONE);
            if (state!=WAITING && state!=CONFIRM && state!=LAUNCHED) return;
            if (state!=LAUNCHED) abandon(app,id);
            finish(app,id,false,state==LAUNCHED ? "未收到系统结果，请先查看应用是否已安装。" :
                    "确认已超时，请重新选择安装包。");
        },delay);
    }
    private static void finish(Context ctx,int id,boolean success,String message) {
        // Retain terminal results if an Activity was recreated after saving its state.
        store(ctx).edit().putInt("state/"+id,success?OK:FAILED)
                .putString("message/"+id,message).putLong("until/"+id,System.currentTimeMillis()).apply();
        MainActivity a=bound(id);
        live.remove(id);
        pending.remove(id);
        if (a!=null) a.finished(success,message);
    }

    static void submit(MainActivity activity, Packages.Plan plan, Packages.Reporter cb) throws Exception {
        PackageInstaller installer=activity.getPackageManager().getPackageInstaller();
        SessionParams params=new SessionParams(SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(plan.base.id);
        params.setSize(plan.bytes);
        if (Build.VERSION.SDK_INT>=31) params.setRequireUserAction(SessionParams.USER_ACTION_REQUIRED);
        int id=installer.createSession(params);
        boolean committed=false;
        try (Session session=installer.openSession(id)) {
            int i=0;
            for (Packages.Part part:plan.selected) {
                String name = i==0 ? "base.apk" : "split_"+i+".apk";
                String label="写入系统安装器 · "+(++i)+" / "+plan.selected.size();
                cb.note(label,0,part.file.length());
                try (InputStream in=new FileInputStream(part.file);
                     OutputStream out=session.openWrite(name,0,part.file.length())) {
                    long n=Packages.copy(in,out,part.file.length(),part.file.length(),label,cb);
                    Packages.require(n==part.file.length(),"缓存文件不完整，请重新选择。");
                    session.fsync(out);
                }
            }
            cb.note("等待系统确认",0,0);
            Intent reply=new Intent(activity,InstallStatus.class)
                    .setAction("cn.pocket.installer.RESULT").setData(Uri.parse("pocket:session/"+id));
            int flags=PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT>=31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent status=PendingIntent.getBroadcast(activity,id,reply,flags);
            begin(activity,id);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            session.commit(status.getIntentSender());
            committed=true;
        } finally {
            if (!committed) cancel(activity,id);
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        int id=intent.getIntExtra(EXTRA_SESSION_ID,-1);
        if (id<0 || !"cn.pocket.installer.RESULT".equals(intent.getAction()) ||
                !("pocket:session/"+id).equals(intent.getDataString())) return;
        int state=store(context).getInt("state/"+id,NONE);
        if (state==NONE || state==OK || state==FAILED) return;
        int code=intent.getIntExtra(EXTRA_STATUS, STATUS_FAILURE);
        if (code==STATUS_PENDING_USER_ACTION) {
            if (state!=WAITING) return;
            Intent confirm=intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm==null) {
                abandon(context,id);
                finish(context,id,false,"系统没有返回确认页面，请重新操作。");
                return;
            }
            pending.put(id,confirm);
            store(context).edit().putInt("state/"+id,CONFIRM).apply();
            MainActivity activity=bound(id);
            if (activity!=null) activity.confirm(confirm);
            else watch(context.getApplicationContext(),id,TIMEOUT);
            return;
        }
        String detail=intent.getStringExtra(EXTRA_STATUS_MESSAGE);
        finish(context,id,code==STATUS_SUCCESS,describe(code,detail==null?"":detail));
    }
    static void cancel(Context ctx,int id) {
        if (id<0) return;
        live.remove(id);
        pending.remove(id);
        SharedPreferences.Editor edit=store(ctx).edit();
        forget(edit,id);
        edit.apply();
        abandon(ctx,id);
    }
    private static void abandon(Context ctx,int id) {
        try { ctx.getPackageManager().getPackageInstaller().abandonSession(id); }
        catch (RuntimeException ignored) {}
    }
    static String describe(int code,String detail) {
        if (detail.contains("VERSION_DOWNGRADE")) return "已安装的版本更新。请选择相同或更高版本。";
        if (detail.contains("NO_MATCHING_ABIS")) return "处理器架构不匹配，请换适合本机的版本。";
        if (detail.contains("MISSING_SPLIT")) return "缺少必需分包。请重新导出完整 APKS。";
        if (detail.contains("UPDATE_INCOMPATIBLE")) return "已装版本的签名可能不同。请使用原发布者的更新包。";
        switch (code) {
            case STATUS_SUCCESS: return "系统已完成安装，可以从桌面打开应用。";
            case STATUS_FAILURE_ABORTED: return "本次安装已取消。";
            case STATUS_FAILURE_BLOCKED: return "系统阻止了安装。请查看系统安全提示和安装来源设置。";
            case STATUS_FAILURE_CONFLICT: return "与手机上的应用冲突，请核对包名、版本和签名。";
            case STATUS_FAILURE_INCOMPATIBLE: return "安装包与本机的安卓版本或硬件不兼容。";
            case STATUS_FAILURE_INVALID: return "系统判定安装包无效，请检查签名和必需分包是否齐全。";
            case STATUS_FAILURE_STORAGE: return "手机空间不足，请腾出空间后重试。";
            default: return "系统未完成安装（状态 "+code+"）。请查看系统提示。";
        }
    }
}

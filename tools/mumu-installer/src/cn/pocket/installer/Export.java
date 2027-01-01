package cn.pocket.installer;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import java.io.*;
import java.text.Collator;
import java.util.*;
import java.util.zip.ZipEntry;

/** Exports the installed APK set for this Android user, never an app's private data. */
final class Export {
    private static final String CHANGED = "应用或分包已发生变化，请刷新应用列表后重新导出。";
    private static final String MISSING = "系统未提供完整可读的安装文件，无法导出这个应用。";

    static final class Item {
        final String id, label, version;
        final long bytes;
        final int count;
        final boolean system;
        private final long code, updated;
        private final File[] files;
        private final String[] names;
        private final long[] lengths;

        private Item(PackageInfo pkg, String displayName) throws Packages.Problem {
            ApplicationInfo app=pkg.applicationInfo;
            Packages.require(app!=null && app.sourceDir!=null, MISSING);
            id=pkg.packageName;
            label=displayName.isEmpty() ? id : displayName;
            code=pkg.getLongVersionCode();
            updated=pkg.lastUpdateTime;
            String v=Sources.safe(pkg.versionName);
            version=v.isEmpty() ? String.valueOf(code) : v;
            system=(app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0;
            String[] splits=app.splitSourceDirs;
            count=1+(splits==null ? 0 : splits.length);
            Packages.require((pkg.splitNames==null ? 0 : pkg.splitNames.length)==count-1, MISSING);
            files=new File[count];
            names=new String[count];
            lengths=new long[count];
            Set<String> seen=new HashSet<>();
            long total=0;
            for (int i=0; i<count; i++) {
                String path=i==0 ? app.sourceDir : splits[i-1];
                Packages.require(path!=null && !path.isEmpty(), MISSING);
                files[i]=new File(path);
                lengths[i]=files[i].length();
                Packages.require(lengths[i]>0 && Long.MAX_VALUE-total>=lengths[i], MISSING);
                total+=lengths[i];
                String split=i==0 ? "" : pkg.splitNames[i-1];
                Packages.require(split!=null && (i==0 || split.matches("[a-zA-Z0-9_.-]{1,255}")), MISSING);
                names[i]=i==0 ? "base.apk" : "split_"+split+".apk";
                Packages.require(seen.add(names[i].toLowerCase(Locale.ROOT)), MISSING);
            }
            bytes=total;
        }

        String filename() {
            String title=clean(label,42), v=clean(version,20);
            return (title.isEmpty() ? clean(id,42) : title)+"-"+(v.isEmpty() ? code : v)+
                    (count==1 ? ".apk" : ".apks");
        }

        private static String clean(String raw,int limit) {
            String s=raw.replaceAll("[^\\p{L}\\p{N}._-]+","_").replaceAll("^[_.-]+|[_.-]+$","");
            int n=Math.min(limit,s.codePointCount(0,s.length()));
            return s.substring(0,s.offsetByCodePoints(0,n));
        }

        private void check(PackageManager pm) throws Packages.Problem {
            try {
                Item now=new Item(pm.getPackageInfo(id,0),label);
                Packages.require(now.code==code && now.updated==updated && Arrays.equals(now.files,files)
                        && Arrays.equals(now.names,names) && Arrays.equals(now.lengths,lengths), CHANGED);
            } catch (PackageManager.NameNotFoundException e) {
                throw new Packages.Problem(CHANGED);
            }
        }
    }

    /** Application lookup for restoring a pending save. Use on a worker thread. */
    static Item find(Context ctx,String id) {
        if (id==null || id.isEmpty()) return null;
        PackageManager pm=ctx.getPackageManager();
        try {
            PackageInfo pkg=pm.getPackageInfo(id,0);
            if (pkg.applicationInfo==null) return null;
            String label=id;
            try { label=Sources.safe(pkg.applicationInfo.loadLabel(pm).toString()); }
            catch (RuntimeException ignored) { /* Fall back to the package name. */ }
            return new Item(pkg,label);
        } catch (PackageManager.NameNotFoundException | Packages.Problem | SecurityException ignored) {
            // Apps can disappear or be archived while the user selects a destination.
            return null;
        }
    }

    static List<Item> apps(Context ctx) throws Exception {
        PackageManager pm=ctx.getPackageManager();
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<Item> items=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        for (ResolveInfo match:pm.queryIntentActivities(launcher,0)) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (match.activityInfo==null) continue;
            String id=match.activityInfo.packageName;
            if (!ids.add(id)) continue;
            Item item=find(ctx,id);
            if (item!=null) items.add(item);
        }
        Collator byName=Collator.getInstance(Locale.CHINA);
        items.sort(Comparator.comparing((Item i)->i.system)
                .thenComparing(i->i.label,byName).thenComparing(i->i.id));
        return items;
    }

    static void write(Context ctx, Item item, Uri destination, Packages.Reporter cb) throws Exception {
        Packages.require(destination!=null && "content".equals(destination.getScheme())
                && DocumentsContract.isDocumentUri(ctx,destination), "请在系统文件选择器中指定保存位置。");
        Packages.require(item.count<=Packages.COUNT && item.bytes<=Packages.MAX,
                "这套分包超出安装器支持的大小或数量限制，无法完整导出。");
        PackageManager pm=ctx.getPackageManager();
        item.check(pm);
        cb.note("准备导出",0,item.bytes);
        try (ParcelFileDescriptor fd=ctx.getContentResolver().openFileDescriptor(destination,"wt")) {
            Packages.require(fd!=null,"无法打开保存位置，请换一个目录。");
            try (OutputStream out=new BufferedOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(fd),131072)) {
                try {
                    if (item.count==1) {
                        copy(item,0,0,out,cb);
                        item.check(pm);
                    } else {
                        // Stream directly to SAF, but only finalize a complete, unchanged set.
                        Packages.writeBundle(out,zip->{
                            long done=0;
                            for (int i=0; i<item.count; i++) {
                                zip.putNextEntry(new ZipEntry(item.names[i]));
                                copy(item,i,done,zip,cb);
                                zip.closeEntry();
                                done+=item.lengths[i];
                            }
                            item.check(pm);
                            cb.note("正在完成导出",done,item.bytes);
                        });
                    }
                    out.flush();
                    fd.checkError();
                } catch (IOException | RuntimeException failure) {
                    try { fd.closeWithError("Export incomplete"); } catch (IOException ignored) {}
                    throw failure;
                }
            }
        } catch (Packages.Problem | InterruptedIOException e) {
            throw e;
        } catch (IOException | SecurityException e) {
            throw new Packages.Problem("未能完整导出。请检查剩余空间和保存位置，勿使用未完成的文件。");
        }
        cb.note("导出完成",item.bytes,item.bytes);
    }

    private static void copy(Item item,int i,long done,OutputStream out,Packages.Reporter cb) throws IOException {
        String stage="正在导出 · "+(i+1)+" / "+item.count;
        cb.note(stage,done,item.bytes);
        try (InputStream in=new FileInputStream(item.files[i])) {
            long n=Packages.copy(in,out,item.lengths[i],item.lengths[i],stage,
                    (s,written,expected)->cb.note(s,done+written,item.bytes));
            Packages.require(n==item.lengths[i],CHANGED);
        }
    }
}

package cn.pocket.installer;

import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import java.io.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;

final class Sources {
    static final String RETRY = "请在 QQ 或微信中下载完成，保存到手机的“下载”目录，再点下方按钮选取。";
    // Keep the sender's MIME hint alongside the selection until provider metadata is
    // queried on the worker thread. A multi-select MIME may refer to only one item.
    private static final class Selection extends ArrayList<Uri> {
        final String mime;
        Selection(Set<Uri> items,String type) {
            super(items);
            mime=items.size()==1 ? type : null;
        }
    }

    private static void add(Set<Uri> all, Object item) throws Packages.Problem {
        if (!(item instanceof Uri)) return;
        Uri uri = ((Uri)item).normalizeScheme();
        if ("content".equals(uri.getScheme()) && uri.getAuthority()!=null && !uri.getAuthority().isEmpty()
                || "file".equals(uri.getScheme()) && uri.getPath()!=null && uri.getPath().startsWith("/")) {
            all.add(uri);
            Packages.require(all.size()<=Packages.COUNT,"请一次选择一套安装包，最多 128 个文件。");
        }
    }

    private static boolean contentOnly(Set<Uri> items) {
        for (Uri uri : items) if (!"content".equals(uri.getScheme())) return false;
        return !items.isEmpty();
    }

    static List<Uri> extract(Intent intent) throws Packages.Problem {
        Packages.require(intent!=null, "来源没有提供文件。"+RETRY);
        LinkedHashSet<Uri> streams=new LinkedHashSet<>(), clips=new LinkedHashSet<>(), data=new LinkedHashSet<>();
        String action=intent.getAction();
        boolean multi=Intent.ACTION_SEND_MULTIPLE.equals(action);
        int streamCount=0;
        add(data,intent.getData());
        ClipData clip=intent.getClipData();
        int clipCount=clip==null ? 0 : clip.getItemCount();
        Packages.require(clipCount<=Packages.COUNT,"请一次选择一套安装包，最多 128 个文件。");
        for (int i=0;i<clipCount;i++) add(clips,clip.getItemAt(i).getUri());
        try {
            if (multi) {
                List<?> files = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (files!=null) {
                    streamCount=files.size();
                    Packages.require(streamCount<=Packages.COUNT,"请一次选择一套安装包，最多 128 个文件。");
                    for (Object obj:files) add(streams,obj);
                }
            } else if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_VIEW.equals(action)) {
                add(streams, intent.getParcelableExtra(Intent.EXTRA_STREAM));
                streamCount=streams.size();
            }
        } catch (BadParcelableException | ClassCastException ignored) {
            // Some senders put a String in EXTRA_STREAM but grant a real URI in ClipData.
            streams.clear();
        }
        // Prefer one complete set. Don't mix alternative representations of the same file.
        Set<Uri> items;
        if ((multi || clipCount>1) && (streamCount>0 || clipCount>0)) {
            // Some senders mirror just the first file in EXTRA_STREAM. Never install a
            // subset if the complete list is available, or combine unrelated URI sets.
            int count=Math.max(streamCount,clipCount);
            if (clips.size()==count && clips.containsAll(streams)) items=clips;
            else if (streams.size()==count && streams.containsAll(clips)) items=streams;
            else throw new Packages.Problem("分享的文件不完整或列表不一致。请保存到手机后重新多选同一套分包。");
        } else if (Intent.ACTION_VIEW.equals(action) && !data.isEmpty()) items=data;
        else if (!streams.isEmpty()) items=streams;
        else if (!clips.isEmpty()) items=clips;
        else items=data;
        if (!contentOnly(items)) {
            if (contentOnly(clips) && clips.size()==items.size()) items=clips;
            else if (contentOnly(data) && items.size()==1) items=data;
            else if (contentOnly(streams) && streams.size()==items.size()) items=streams;
        }
        Packages.require(!items.isEmpty(),"来源没有提供可读取的文件。"+RETRY);
        return new Selection(items,intent.getType());
    }

    static String safe(String raw) {
        if (raw==null) return "";
        String s=raw.replaceAll("[\\p{Cc}\\p{Cf}]","").trim();
        return s.length()>110 ? s.substring(0,70)+"…"+s.substring(s.length()-26) : s;
    }

    static final class Result {
        String name;
        String sha256="";
        Packages.Plan plan;
    }

    private static InputStream stream(ContentResolver resolver,Uri uri) throws IOException {
        try {
            InputStream in=resolver.openInputStream(uri);
            if (in!=null) return in;
        } catch (FileNotFoundException | UnsupportedOperationException e) {
            if (!"content".equals(uri.getScheme())) throw e;
        }
        // Some document providers only expose a typed asset, rather than a file descriptor.
        if ("content".equals(uri.getScheme())) {
            AssetFileDescriptor fd=resolver.openTypedAssetFileDescriptor(uri,"*/*",null);
            if (fd!=null) {
                try { return fd.createInputStream(); }
                catch (IOException | RuntimeException e) { fd.close(); throw e; }
            }
        }
        throw new FileNotFoundException();
    }

    static Result open(Context ctx, List<Uri> uris, File dir, Packages.Reporter cb) throws Exception {
        Result result = new Result();
        MessageDigest hash=uris.size()==1 ? MessageDigest.getInstance("SHA-256") : null;
        ContentResolver resolver=ctx.getContentResolver();
        List<File> inputs = new ArrayList<>();
        String senderType=uris instanceof Selection ? ((Selection)uris).mime : null;
        boolean allowBundle=false;
        long left=Packages.MAX;
        for (Uri uri:uris) {
            long size=-1;
            String name="";
            String stage="正在接收文件"+(uris.size()>1 ? " · "+(inputs.size()+1)+" / "+uris.size() : "");
            cb.note(stage,0,0);
            if ("content".equals(uri.getScheme())) {
                String[] projection={OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
                try (Cursor c=resolver.query(uri,projection,null,null,null)) {
                    if (c!=null && c.moveToFirst()) {
                        int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME), b=c.getColumnIndex(OpenableColumns.SIZE);
                        if (n>=0) name=safe(c.getString(n));
                        if (b>=0 && !c.isNull(b)) size=c.getLong(b);
                    }
                } catch (RuntimeException ignored) { /* Some providers offer a stream only. */ }
            } else {
                // A file path from another app must never grant access to internal storage.
                String root=Environment.getExternalStorageDirectory().getCanonicalPath()+File.separator;
                Packages.require(uri.getPath()!=null && new File(uri.getPath()).getCanonicalPath().startsWith(root),
                        "来源传来的是受限路径。"+RETRY);
            }
            String last=uri.getLastPathSegment();
            String leaf=last==null ? "" : safe(last.substring(last.lastIndexOf('/')+1));
            String providerType=null;
            if ("content".equals(uri.getScheme()) && uris.size()==1) {
                try { providerType=resolver.getType(uri); }
                catch (RuntimeException ignored) { /* The display name can still be usable. */ }
            }
            allowBundle=Packages.allowBundle(name,leaf,senderType,providerType);
            if (name.isEmpty()) name=leaf;
            result.name = uris.size()==1 ? (name.isEmpty() ? "收到的文件" : name) : uris.size()+" 个文件";
            File input=new File(dir,"input"+inputs.size()+".apk");
            long capacity = Math.min(left, dir.getUsableSpace()-Packages.RESERVE);
            Packages.require(capacity>0,"可用空间不足。请先清理手机存储。");
            try (InputStream source=stream(resolver,uri); OutputStream out=new FileOutputStream(input)) {
                InputStream bytes=hash==null ? source : new DigestInputStream(source,hash);
                left-=Packages.copy(bytes,out,capacity,size,stage,cb);
            } catch(Packages.Problem | InterruptedIOException e) {
                throw e;
            } catch(SecurityException e) {
                throw new Packages.Problem("来源未授予文件读取权限，或临时授权已过期。"+RETRY);
            } catch(IOException | UnsupportedOperationException | IllegalArgumentException | IllegalStateException e) {
                throw new Packages.Problem("文件无法读取，可能已过期、未授权或存储空间不足。"+RETRY);
            }
            inputs.add(input);
        }
        if (hash!=null) {
            StringBuilder hex=new StringBuilder(64);
            for (byte b : hash.digest()) hex.append(String.format(Locale.ROOT,"%02X",b & 255));
            result.sha256=hex.toString();
        }
        result.plan=Packages.read(inputs,dir,Build.VERSION.SDK_INT,Build.SUPPORTED_ABIS,
                ctx.getResources().getDisplayMetrics().densityDpi,cb,allowBundle);
        return result;
    }

    static void clear(File dir) {
        if (dir==null) return;
        File[] files=dir.listFiles();
        if (files!=null) for (File f:files) f.delete();
        dir.delete();
    }
}

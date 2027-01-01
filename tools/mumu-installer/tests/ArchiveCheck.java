package cn.pocket.installer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Desktop test. Pass one small, signed, stand-alone APK as the first argument. */
public final class ArchiveCheck {
    static byte[] apk;
    static int checks;

    private static void source(String display, String leaf, String mime, Boolean expected) throws Exception {
        try {
            boolean allowed=Packages.allowBundle(display,leaf,mime);
            if (expected==null || allowed!=expected) throw new AssertionError("Unexpected source "+display+" "+mime);
        } catch (Packages.Problem blocked) {
            if (expected!=null || !blocked.getMessage().contains("普通 ZIP")) throw blocked;
        }
        checks++;
        System.out.println("PASS source "+display+" "+leaf+" "+mime);
    }

    private static void opaqueSource() throws Exception {
        Path dir=Files.createTempDirectory("mumu-source-");
        try {
            Path input=dir.resolve("input0.apk");
            boolean allow=Packages.allowBundle("","6798","application/octet-stream");
            Files.write(input,apk);
            List<File> selection=Collections.singletonList(input.toFile());
            Packages.read(selection,dir.toFile(),37,new String[]{"arm64-v8a"},480,(s,n,t)->{},allow);
            try (ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(input))) {
                zip.putNextEntry(new ZipEntry("base.apk"));zip.write(apk);zip.closeEntry();
            }
            try {
                Packages.read(selection,dir.toFile(),37,new String[]{"arm64-v8a"},480,(s,n,t)->{},allow);
                throw new AssertionError("Unidentified archive accepted");
            } catch (Packages.Problem e) {
                if (!e.getMessage().contains("普通 ZIP")) throw e;
            }
            checks++;
            System.out.println("PASS opaque source accepts real APK only");
        } finally {
            try (DirectoryStream<Path> stream=Files.newDirectoryStream(dir)) {
                for (Path file:stream) Files.delete(file);
            }
            Files.delete(dir);
        }
    }

    static void check(String label, String refusal, String... entries) throws Exception {
        Path temp=Files.createTempDirectory("mumu-archive-");
        try {
            Path bundle=temp.resolve("input0.apk");
            try (ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(bundle))) {
                for (int i=0;i<entries.length;i+=2) {
                    zip.putNextEntry(new ZipEntry(entries[i]));
                    zip.write(entries[i+1]==null ? apk : entries[i+1].getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            try {
                Packages.Plan plan=Packages.read(Collections.singletonList(bundle.toFile()),temp.toFile(),
                        37,new String[]{"arm64-v8a"},480,(s,n,t)->{});
                if (refusal!=null || plan.selected.size()!=1 || plan.base.certs.isEmpty() ||
                        !Arrays.equals(Files.readAllBytes(plan.base.file.toPath()),apk))
                    throw new AssertionError("Unexpected plan: "+label);
            } catch (Packages.Problem ex) {
                if (refusal==null || !ex.getMessage().contains(refusal))
                    throw new AssertionError(label+": "+ex.getMessage(),ex);
                if (!refusal.equals("主包") && Files.exists(temp.resolve("part0.apk")))
                    throw new AssertionError("Preflight did not reject "+label+" before extracting");
            }
            checks++;
            System.out.println("PASS "+label);
        } finally {
            try (DirectoryStream<Path> stream=Files.newDirectoryStream(temp)) {
                for (Path file:stream) Files.delete(file);
            }
            Files.delete(temp);
        }
    }

    private static void bundle(int failAt) throws Exception {
        ByteArrayOutputStream sink=new ByteArrayOutputStream();
        Path path=Files.createTempFile("mumu-", ".apks");
        try {
            try {
                Packages.writeBundle(sink,zip->{
                    zip.putNextEntry(new ZipEntry("base.apk"));
                    zip.write(apk);
                    zip.closeEntry();
                    if (failAt==1) throw new IOException("stopped between APKs");
                    zip.putNextEntry(new ZipEntry("split_config.zh.apk"));
                    zip.write(apk,0,apk.length/2);
                    if (failAt==2) throw new IOException("stopped inside APK");
                    zip.write(apk,apk.length/2,apk.length-apk.length/2);
                    zip.closeEntry();
                    if (failAt==3) Thread.currentThread().interrupt();
                });
                if (failAt!=0) throw new AssertionError("Expected failure at "+failAt);
            } catch (IOException expected) {
                if (failAt==0) throw expected;
            } finally {
                Thread.interrupted();
            }
            Files.write(path,sink.toByteArray());
            try (ZipFile zip=new ZipFile(path.toFile())) {
                if (failAt!=0 || zip.size()!=2) throw new AssertionError("Incomplete ZIP was accepted");
                for (String name:new String[]{"base.apk","split_config.zh.apk"}) {
                    try (InputStream in=zip.getInputStream(zip.getEntry(name))) {
                        if (!Arrays.equals(in.readAllBytes(),apk)) throw new AssertionError("Changed bytes");
                    }
                }
            } catch (ZipException invalid) {
                if (failAt==0) throw invalid;
            }
        } finally {
            Files.deleteIfExists(path);
        }
        checks++;
        System.out.println("PASS export completion mode "+failAt);
    }

    private static void architectures(String expected,String... splitNames) throws Exception {
        List<Packages.Part> parts=new ArrayList<>();
        for (String name:splitNames) {
            Packages.Part part=new Packages.Part(new File("unused.apk"));
            part.split=name;
            parts.add(part);
        }
        try {
            Packages.Plan plan=Packages.choose(parts,new String[]{"arm64-v8a","armeabi-v7a"},480);
            if (expected==null || plan.selected.size()!=4) throw new AssertionError("Unexpected ABI selection");
            for (Packages.Part part:plan.selected) if (part.split.contains("config.") && !part.split.endsWith(expected))
                throw new AssertionError("Mixed ABI selection: "+part.split);
        } catch (Packages.Problem ex) {
            if (expected!=null || !ex.getMessage().contains("处理器")) throw ex;
        }
        checks++;
        System.out.println("PASS ABI "+expected);
    }

    public static void main(String[] args) throws Exception {
        apk=Files.readAllBytes(Paths.get(args[0]));
        source("backup.zip","319","application/octet-stream",null);
        source("demo.ZIP.1.1","319","application/x-apks",null);
        source("","file.zip.1",null,null);
        source("","319","application/x-zip-compressed",null);
        source("","319","application/zip; charset=UTF-8",null);
        source("demo.apks","319","application/zip",true);
        source("","demo.apks.1","application/x-zip",true);
        source("demo.APKM.1","319","application/zip",true);
        source("demo.xapk","319","application/octet-stream",true);
        source("","319","application/x-apks",true);
        source("base.apk.1","319","application/zip",false);
        opaqueSource();
        for (int i=0;i<4;i++) bundle(i);
        architectures("arm64_v8a","","feature","config.arm64_v8a","feature.config.arm64_v8a",
                "config.armeabi_v7a","feature.config.armeabi_v7a");
        architectures("armeabi_v7a","","feature","config.arm64_v8a","config.armeabi_v7a","feature.config.armeabi_v7a");
        architectures(null,"","feature","config.arm64_v8a","feature.config.armeabi_v7a");
        check("APKS nested APK.1",null,"backup/f.APK.1.1",null,"README.txt","OK","__MACOSX/._f.apk","meta");
        check("APKM layout",null,"base.apk",null,"info.json","{\"package\":\"demo\"}",
                "icon.png","image","META-INF/BNDLTOOL.RSA","metadata");
        check("XAPK layout",null,"cn.demo.apk",null,"manifest.json","{\"expansions\":[  ]}","icon.png","image");
        check("SAI APKS layout",null,"base.apk",null,"meta.sai_v2.json","{}","toc.pb","metadata");
        check("trailing OBB","OBB","base.apk",null,"main.10.demo.OBB","file");
        check("data path","OBB","base.apk",null,"Android/data/demo/files/anything.txt","stuff");
        check("declared expansion","OBB","base.apk",null,"manifest.json","{\"expansions\": [ {\"size\":42} ]}");
        check("missing OBB","OBB","manifest.json","{\"file\":\"Android\\/obb\\/demo\\/a.obb\"}","base.apk",null);
        check("unknown payload","额外文件","base.apk",null,"assets.pak","resources");
        check("duplicate filenames","异常文件名","base.apk",null,"BASE.APK",null);
        check("two base APKs","主包","first.apk",null,"second.apk",null);
        check("traversal","异常文件名","base.apk",null,"../outside.txt","bad");
        check("no APK","没有 APK","readme.txt","readme only");
        System.out.println(checks+" tests passed");
    }
}

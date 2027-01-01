package cn.pocket.installer;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
public class Check {
    static void run(Path original, String arch, String problem, int expect) throws Exception {
        Path dir=Files.createTempDirectory("pocket-");
        try {
            File copy=Files.copy(original,dir.resolve("sample.apk.1")).toFile();
            Packages.Plan p=Packages.read(Collections.singletonList(copy),dir.toFile(),37,new String[]{arch},480,(s,n,m)->{});
            if (problem!=null || p.selected.size()!=expect) throw new AssertionError("unexpected result");
            System.out.println("OK "+p.base.id+" "+p.base.version+" "+p.base.certs.iterator().next());
            for(Packages.Part a:p.selected)System.out.println(a.title()+" "+a.file.length());
            System.out.println("skipped "+p.skipped);
        } catch(Packages.Problem ex) {
            if (problem==null || !ex.getMessage().contains(problem)) throw ex;
            System.out.println("OK rejected "+ex.getMessage());
        } finally {
            for (File f:dir.toFile().listFiles()) f.delete();
            Files.delete(dir);
        }
    }
    public static void main(String[] args) throws Exception {
        run(Paths.get(args[0]),"arm64-v8a",null,4);
        run(Paths.get(args[1]),"arm64-v8a",null,4);
        run(Paths.get(args[2]),"arm64-v8a","分包",0);
        run(Paths.get(args[3]),"arm64-v8a",null,1);
        run(Paths.get(args[0]),"x86_64","处理器",0);
        Path bad=Files.createTempFile("bad",".apks");
        try {
            try(ZipOutputStream z=new ZipOutputStream(Files.newOutputStream(bad))) {
                z.putNextEntry(new ZipEntry("../evil.apk"));
                z.write(1); z.closeEntry();
            }
            run(bad,"arm64-v8a","异常文件名",0);
        } finally { Files.delete(bad); }
    }
}

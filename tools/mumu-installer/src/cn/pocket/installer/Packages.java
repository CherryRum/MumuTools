package cn.pocket.installer;

import com.android.apksig.ApkVerifier;
import com.android.apksig.apk.ApkUtils;
import com.android.apksig.internal.apk.AndroidBinXmlParser;
import com.android.apksig.util.DataSources;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/** Pure Java, shared by the Android app and the desktop tests. */
final class Packages {
    static final int COUNT = 128;
    static final long MAX = 3L << 30, RESERVE = 96L << 20;
    static final class Problem extends IOException {
        Problem(String text) { super(text); }
    }
    static void require(boolean valid, String hint) throws Problem {
        if (!valid) throw new Problem(hint);
    }
    interface Reporter { void note(String stage, long done, long total) throws IOException; }

    interface BundleWriter { void write(ZipOutputStream zip) throws IOException; }

    /** ZipOutputStream.close() normally finalizes even a failed write. Detach its output
     * before closing so a cancelled export never publishes the index of a partial set.
     * The caller owns and flushes out. No secondary copy of the APKS is required.
     */
    static void writeBundle(OutputStream out, BundleWriter writer) throws IOException {
        class Gate extends OutputStream {
            boolean open=true;
            @Override public void write(int b) throws IOException { if (open) out.write(b); }
            @Override public void write(byte[] b,int off,int n) throws IOException {
                if (open) out.write(b,off,n);
            }
        }
        Gate gate=new Gate();
        try (ZipOutputStream zip=new ZipOutputStream(gate)) {
            try {
                zip.setLevel(Deflater.BEST_SPEED);
                writer.write(zip);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                zip.finish();
            } finally {
                gate.open=false;
            }
        }
    }

    static long copy(InputStream in, OutputStream out, long left, long expected,
                     String stage, Reporter status) throws IOException {
        byte[] buf = new byte[128 * 1024];
        int count; long n = 0, last = 0;
        while ((count = in.read(buf)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (count == 0) throw new Problem("来源中断了传输，请先将文件保存到“下载”再试。");
            n += count;
            require(n <= left, "文件超过大小或可用空间限制。请腾出空间，单次最多处理 3 GB。");
            out.write(buf, 0, count);
            if (n - last >= 2*1024*1024) {
                status.note(stage, n, expected);
                last = n;
            }
        }
        require(n > 0, "文件为空，请先在原应用里下载完整。");
        return n;
    }

    static final class Part {
        final File file;
        String id = "", split = "", version = "", required = "", types = "", parent = "";
        long code;
        boolean needsSplits;
        final Set<String> certs = new TreeSet<>();
        final Set<String> depends = new HashSet<>();
        Part(File f) { file = f; }
        String title() { return split.isEmpty() ? "主包" : split; }
    }
    static final class Plan {
        final List<Part> selected = new ArrayList<>();
        Part base;
        long bytes;
        int skipped;
    }

    private static String attr(AndroidBinXmlParser parser, String key) throws Exception {
        for (int i=0; i<parser.getAttributeCount(); i++) {
            if (key.equals(parser.getAttributeName(i))) {
                int type = parser.getAttributeValueType(i);
                if (type == AndroidBinXmlParser.VALUE_TYPE_BOOLEAN)
                    return String.valueOf(parser.getAttributeBooleanValue(i));
                if (type == AndroidBinXmlParser.VALUE_TYPE_STRING)
                    return parser.getAttributeStringValue(i);
            }
        }
        return "";
    }

    private static String fingerprint(X509Certificate c) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(c.getEncoded()))
            text.append(String.format(Locale.ROOT,"%02X",b & 255));
        return text.toString();
    }

    private static Part inspect(File f, int api) throws Exception {
        Part p = new Part(f);
        try (ZipFile zip = new ZipFile(f)) {
            ZipEntry manifest = zip.getEntry("AndroidManifest.xml");
            require(manifest != null && manifest.getSize() > 0 && manifest.getSize() < 12L*1024*1024,
                    "找不到有效的 Android 清单，请检查 APK 是否完整。");
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            ByteBuffer data = ApkUtils.getAndroidManifest(DataSources.asDataSource(raf));
            p.id = ApkUtils.getPackageNameFromBinaryAndroidManifest(data.duplicate());
            p.code = ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(data.duplicate());
            require(ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(data.duplicate()) <= api,
                    "这个安装包需要更高版本的安卓系统。");
            AndroidBinXmlParser xml = new AndroidBinXmlParser(data.duplicate());
            while (xml.next() != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
                if (xml.getEventType() != AndroidBinXmlParser.EVENT_START_ELEMENT) continue;
                if (xml.getDepth()==1 && "manifest".equals(xml.getName())) {
                    p.split = attr(xml, "split");
                    p.version = attr(xml, "versionName");
                    p.required = attr(xml, "requiredSplitTypes");
                    p.types = attr(xml, "splitTypes");
                    p.parent = attr(xml, "configForSplit");
                    p.needsSplits = "true".equals(attr(xml, "isSplitRequired"));
                } else if ("uses-split".equals(xml.getName())) {
                    p.depends.add(attr(xml, "name"));
                } else if ("application".equals(xml.getName())) {
                    p.needsSplits |= "true".equals(attr(xml, "isSplitRequired"));
                } else if ("meta-data".equals(xml.getName()) &&
                    "com.android.vending.splits.required".equals(attr(xml,"name"))) {
                    p.needsSplits |= "true".equals(attr(xml,"value"));
                }
            }
        }
        require(p.id != null && p.id.matches("[A-Za-z0-9_.]{1,255}") &&
                p.split.matches("[A-Za-z0-9_.-]{0,255}"), "包名或分包标识无效。");
        ApkVerifier.Result check = new ApkVerifier.Builder(f).setMinCheckedPlatformVersion(api)
                .setMaxCheckedPlatformVersion(api).build().verify();
        require(check.isVerified() && !check.getSignerCertificates().isEmpty(),
                "签名验证失败，文件可能已损坏。请从可信来源重新下载。");
        for (X509Certificate c : check.getSignerCertificates()) p.certs.add(fingerprint(c));
        return p;
    }

    private static final String DATA_WARNING =
            "此包还需要 OBB 或其他外部数据，单装 APK 会缺少资源。请改用发布方的完整安装方式。";
    private static final int META_LIMIT = 1024 * 1024;
    private static final Pattern DATA_KEYS = Pattern.compile(
            "\"(?:expansions?|expansion_files|obb(?:_files?)?|additional_files|asset_packs|data_files)\"\\s*:\\s*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NO_DATA = Pattern.compile(
            "(?:\\[\\s*\\]|\\{\\s*\\}|null|false|0|\"\")\\s*[,}]");
    private static final Pattern APK_NAME = Pattern.compile(".*\\.apk(?:\\.1)*");
    private static final String PACKAGE_ONLY =
            "木木不打开普通 ZIP 压缩包。请选择 APK、APK.1、APKS、APKM 或 XAPK，或多选同一套 APK 分包。";

    private static String sourceKind(String raw) {
        String value=raw==null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        int end=value.length();
        while (end>=2 && value.startsWith(".1",end-2)) end-=2;
        return value.substring(0,end);
    }

    /** Check the actual source, not the generated cache name. Plain APKs can also be
     * recognized by their own manifest when the provider only sends an opaque ID.
     */
    static boolean allowBundle(String displayName, String uriName, String... mimeTypes) throws Problem {
        String name=sourceKind(displayName), path=sourceKind(uriName);
        require(!name.endsWith(".zip") && !path.endsWith(".zip"), PACKAGE_ONLY);
        for (String value:new String[]{name,path}) {
            if (value.endsWith(".apks") || value.endsWith(".apkm") || value.endsWith(".xapk")) return true;
            if (value.endsWith(".apk")) return false;
        }
        boolean bundle=false;
        for (String raw:mimeTypes) {
            if (raw==null) continue;
            String type=sourceKind(raw.split(";",2)[0]);
            require(!type.equals("application/zip") && !type.equals("application/x-zip") &&
                    !type.equals("application/x-zip-compressed") && !type.equals("application/zip-compressed"),
                    PACKAGE_ONLY);
            if (type.equals("application/vnd.apkmirror.apk-bundle") ||
                    type.matches("application/(?:x-)?(?:apks|apkm|xapk)")) bundle=true;
        }
        return bundle;
    }

    // Some XAPK manifests declare data files that are absent in a partial download.
    // Inspect only metadata. We never follow its URLs or use its paths for extraction.
    private static void checkMetadata(ZipFile zip, ZipEntry e) throws IOException {
        require(e.getSize()>=0 && e.getSize()<=META_LIMIT,"安装包的描述文件过大，无法核对所需资源。");
        byte[] data = new byte[(int)e.getSize()];
        CRC32 crc = new CRC32();
        try (DataInputStream in = new DataInputStream(new CheckedInputStream(zip.getInputStream(e),crc))) {
            in.readFully(data);
            require(in.read()==-1 && crc.getValue()==e.getCrc(),"安装包描述文件已损坏，请重新下载。");
        }
        String json = new String(data,StandardCharsets.UTF_8).replace("\\/","/").toLowerCase(Locale.ROOT);
        require(!json.contains(".obb\"") && !json.contains("android/obb/") && !json.contains("android/data/"),
                DATA_WARNING);
        Matcher keys = DATA_KEYS.matcher(json);
        while (keys.find())
            require(NO_DATA.matcher(json).region(keys.end(),json.length()).lookingAt(), DATA_WARNING);
    }

    /** Single-set APKS, unencrypted APKM, and APK-only XAPK use the same ZIP layout.
     *  Validate the complete directory before writing any files, including trailing entries.
     */
    private static List<ZipEntry> archiveParts(ZipFile zip) throws IOException {
        require(zip.size()<=2048,"压缩包条目太多，无法安全读取。");
        List<ZipEntry> parts = new ArrayList<>();
        Set<String> names = new HashSet<>();
        long metadata=0, bytes=0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            ZipEntry e = entries.nextElement();
            String name = e.getName().toLowerCase(Locale.ROOT);
            require(name.length()<=1024 && !name.startsWith("/") && !name.contains("\\") &&
                    !name.contains(":") && !("/"+name+"/").contains("/../") && names.add(name),
                    "压缩包存在重复或异常文件名。");
            if (e.isDirectory()) continue;
            String file=name.substring(name.lastIndexOf('/')+1);
            String path="/"+name;
            require(!path.contains("/obb/") && !path.contains("/android/data/") &&
                    !path.contains("/assetpacks/") && !path.contains("/asset_packs/") &&
                    !file.endsWith(".obb") && !file.contains(".obb."), DATA_WARNING);
            if (name.startsWith("__macosx/") || file.startsWith("._") || file.equals(".ds_store")) continue;
            if (APK_NAME.matcher(file).matches()) {
                require(parts.size()<COUNT,"这套安装包超过 128 个分包。");
                require(e.getSize()>0 && e.getSize()<=MAX-bytes,"分包为空，或解压后合计超过 3 GB。");
                bytes+=e.getSize();
                parts.add(e);
            } else if (file.endsWith(".json")) {
                require(e.getSize()>=0 && e.getSize()<=4L*META_LIMIT-metadata,"安装包附带的描述文件过多。");
                metadata+=e.getSize();
                checkMetadata(zip,e);
            } else {
                // Only ignorable packaging metadata, artwork and readme files are allowed.
                boolean auxiliary = name.startsWith("meta-inf/") || file.equals("toc.pb") ||
                        file.equals("apkm_version") || file.equals("manifest.mf") ||
                        file.matches(".*\\.(txt|md|png|webp|jpe?g|sha1|sha256|md5|idsig|dm|sf|rsa|dsa|ec)");
                require(auxiliary,"压缩包里包含无法处理的额外文件。请选只含一套 APK 和说明信息的包。");
            }
        }
        require(!parts.isEmpty(),"文件里没有 APK。请发来安装文件本身，或先保存到本机。");
        return parts;
    }

    /** Never use the archive's paths as output paths. No nested archives or mixed groups. */
    private static List<File> unpack(List<File> inputs, File dir, Reporter cb, boolean allowBundle) throws Exception {
        List<File> apks = new ArrayList<>();
        long left = MAX;
        require(!inputs.isEmpty() && inputs.size() <= COUNT, "请一次选择一套安装包，最多 128 个文件。");
        for (File input : inputs) {
            try (ZipFile z = new ZipFile(input)) {
                if (z.getEntry("AndroidManifest.xml") != null) {
                    left -= input.length();
                    require(left >= 0, "文件合计超过 3 GB。");
                    apks.add(input);
                    continue;
                }
                require(inputs.size()==1, "请单独选择一个分包压缩文件，或同时选择一套原始 APK。");
                require(allowBundle, PACKAGE_ONLY);
                List<ZipEntry> entries = archiveParts(z);
                for (ZipEntry e : entries) {
                    long allowance = Math.min(left, dir.getUsableSpace() - RESERVE);
                    require(e.getSize()>0 && e.getSize()<=allowance, "解压空间不足，或分包为空、超过 3 GB。");
                    File part = new File(dir,"part"+apks.size()+".apk");
                    String stage = "正在解包 · " + (apks.size()+1) + " / " + entries.size();
                    cb.note(stage,0,e.getSize());
                    CRC32 crc = new CRC32();
                    try (InputStream in = new CheckedInputStream(z.getInputStream(e),crc);
                         OutputStream out = new FileOutputStream(part)) {
                        long n = copy(in,out,e.getSize(),e.getSize(),stage,cb);
                        require(n == e.getSize() && crc.getValue()==e.getCrc(), "分包校验失败，文件可能没有下载完整。");
                        left -= n;
                    }
                    apks.add(part);
                }
            } catch (ZipException | EOFException ex) {
                throw new Problem("读不到完整安装包。请确认下载完成。暂不支持加密 APKM 或加密压缩包。");
            }
            // Only Sources' private staging copy may be discarded.
            if (dir.equals(input.getParentFile()) && input.getName().equals("input0.apk")) input.delete();
        }
        require(!apks.isEmpty(), "文件里没有 APK。请发来安装文件本身，或先保存到本机。");
        return apks;
    }

    static Plan read(List<File> inputs, File dir, int api, String[] abis, int dpi, Reporter cb) throws Exception {
        return read(inputs,dir,api,abis,dpi,cb,true);
    }

    static Plan read(List<File> inputs, File dir, int api, String[] abis, int dpi, Reporter cb,
                     boolean allowBundle) throws Exception {
        List<File> files = unpack(inputs,dir,cb,allowBundle);
        List<Part> parts = new ArrayList<>();
        for (File f : files) {
            cb.note("正在验证签名 · "+(parts.size()+1)+" / "+files.size(),parts.size(),files.size());
            parts.add(inspect(f,api));
        }
        return choose(parts,abis,dpi);
    }

    private static final List<String> ARCH = Arrays.asList("arm64_v8a","armeabi_v7a","armeabi","x86","x86_64","riscv64","mips","mips64");
    private static final List<String> DENSITY = Arrays.asList("ldpi","mdpi","tvdpi","hdpi","xhdpi","xxhdpi","xxxhdpi");
    private static final int[] DPI = {120,160,213,240,320,480,640};

    static Plan choose(List<Part> parts, String[] abis, int dpi) throws Problem {
        Plan plan = new Plan();
        Set<String> names = new HashSet<>();
        for (Part p:parts) {
            require(names.add(p.split), p.split.isEmpty() ?
                    "含多个主包，请选择一套适合本机的分包。暂不支持多套设备变体。" : "发现了重复分包。");
            if (p.split.isEmpty()) plan.base = p;
        }
        Part base = plan.base;
        require(base!=null, "缺少主包 base.apk。请选完整的 APKS，或同时选中主包和分包。");
        List<String> device = new ArrayList<>();
        for (String abi : abis) device.add(abi.replace('-','_'));
        Map<String,Map<String,Part>> architectures = new LinkedHashMap<>();
        Map<String,Part> best = new LinkedHashMap<>();
        Map<String,Integer> scores = new HashMap<>();
        for (Part p:parts) {
            require(base.id.equals(p.id) && base.code==p.code,"不同应用或版本的分包不能一起安装。");
            require(base.certs.equals(p.certs),"分包的签名证书不一致，已停止安装。");
            int cut = p.split.lastIndexOf("config.");
            if (cut>0 && p.split.charAt(cut-1)!='.') cut=-1;
            String opt = cut < 0 ? "" : p.split.substring(cut+7).replace('-','_');
            String group = cut < 0 ? "" : p.split.substring(0,cut);
            String key; int score;
            if (ARCH.contains(opt)) {
                Map<String,Part> choices=architectures.computeIfAbsent(group,k->new LinkedHashMap<>());
                require(choices.put(opt,p)==null,"同一模块包含重复的处理器架构分包。");
                continue;
            } else if (DENSITY.contains(opt)) {
                key = group+"dpi";
                int d = DPI[DENSITY.indexOf(opt)];
                score = 2*Math.abs(dpi-d) + (d<dpi ? 1 : 0);
            } else {
                plan.selected.add(p);
                continue;
            }
            if (!scores.containsKey(key) || score < scores.get(key)) {
                scores.put(key,score);
                best.put(key,p);
            }
        }
        // All native modules in one process have to use the same instruction set.
        if (!architectures.isEmpty()) {
            for (Map<String,Part> choices:architectures.values()) device.retainAll(choices.keySet());
            require(!device.isEmpty(),"各模块没有共同支持的本机处理器架构，请选匹配的完整分包。");
            for (Map<String,Part> choices:architectures.values()) plan.selected.add(choices.get(device.get(0)));
        }
        plan.selected.addAll(best.values());
        plan.selected.remove(base);
        plan.selected.add(0,base);
        plan.skipped = parts.size()-plan.selected.size();
        Set<String> types = new HashSet<>(), selected = new HashSet<>();
        for (Part p : plan.selected) {
            plan.bytes += p.file.length();
            selected.add(p.split);
            types.addAll(Arrays.asList(p.types.split(",")));
        }
        require(!base.needsSplits || plan.selected.size()>1, "这个主包必须搭配分包安装。请直接选完整的 APKS。");
        for (Part p : plan.selected) {
            require(p.parent.isEmpty() || "base".equals(p.parent) || selected.contains(p.parent),
                    "缺少分包依赖的功能模块。请使用完整备份。");
            require(selected.containsAll(p.depends),"安装包缺少依赖的功能模块。");
            for (String need : p.required.split(",")) if (!need.trim().isEmpty())
                require(types.contains(need.trim()), "缺少必要分包 " + need.trim() + "。请使用完整的 APKS。");
        }
        return plan;
    }
}

package jp.ngt.ngtlib.io;

import jp.kaiz.kaizpatch.fixrtm.modelpack.FIXFileLoader;
import jp.ngt.ngtlib.NGTCore;
import net.minecraft.util.ResourceLocation;
import org.apache.commons.io.IOUtils;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.*;
import java.lang.ref.SoftReference;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class NGTFileLoader {
    public static final String NO_ZIP = "no_zip";
    private static final String[] EXCEPT_WORD = {"lang", "block", "item", "gui"};

    private static volatile List<File> MODS_DIR;
    private static File PREV_OPENED_FOLDER;

    public static void log(String par1, Object... par2) {
        if (NGTCore.debugLog) {
            NGTLog.debug(par1, par2);
        }
    }

    /**
     * modsフォルダ以下にあるファイルを探す
     */
    public static List<File> findFile(FileMatcher matcher) {
        ScanResult result = findFile(new FileMatcher[]{matcher});
        return result.asList();
    }

    public static ScanResult findFile(FileMatcher... matchers) {
        ScanResult findFiles = new ScanResult();
        List<File> modsDir = getModsDir();
        modsDir.forEach(dir -> {
            log("[NGTFL] Set search path : " + dir.getAbsolutePath());
            if (!USE_LISTING_CACHE) {
                findFileInDirectory(findFiles, dir, matchers);
                return;
            }
            TreeListing listing = getListing(dir);
            for (int i = 0, n = listing.files.size(); i < n; ++i) {
                File file = listing.files.get(i);
                for (FileMatcher matcher : matchers) {
                    if (matcher.match(file)) {
                        findFiles.add(listing.keys.get(i), matcher, file);
                    }
                }
            }
        });
        return findFiles;
    }

    /**
     * mods以下のファイルとzipの中身の一覧。<br>
     * 元はfindFileのたびにmods以下を全部たどり、zipを全部開いて中の名前を数え直していた
     * (起動中に7回。1回およそ1秒で、うち3回はメインスレッド)。<br>
     * 一覧を覚えておき、フォルダーの更新時刻とzipの大きさ・更新時刻が同じ間は使い回す。
     */
    private static final boolean USE_LISTING_CACHE = !"false".equals(System.getProperty("kaizpatch.fileListingCache"));
    private static final Map<String, SoftReference<TreeListing>> LISTINGS = new HashMap<>();
    /** 一覧の中のzipを確かめ直す間隔 (秒: -Dkaizpatch.fileListingRecheckSeconds、0なら毎回) */
    private static final long ARCHIVE_RECHECK_NANOS = Long.getLong("kaizpatch.fileListingRecheckSeconds", 60L) * 1000000000L;

    private static final class TreeListing {
        final List<String> keys = new ArrayList<>();
        final List<File> files = new ArrayList<>();
        private final List<File> watched = new ArrayList<>();
        private final List<long[]> stamps = new ArrayList<>();
        private final java.util.BitSet watchedDirs = new java.util.BitSet();
        private long archivesCheckedAt = System.nanoTime();

        void add(String key, File file) {
            this.keys.add(key);
            this.files.add(file);
        }

        void watch(File file, boolean directory) {
            if (directory) {
                this.watchedDirs.set(this.watched.size());
            }
            this.watched.add(file);
            this.stamps.add(stamp(file));
        }

        void built() {
            this.archivesCheckedAt = System.nanoTime();
        }

        void truncate(int size) {
            while (this.files.size() > size) {
                this.files.remove(this.files.size() - 1);
                this.keys.remove(this.keys.size() - 1);
            }
        }

        /**
         * フォルダーは毎回確かめる (ファイルの追加・削除・入れ替えで更新時刻が変わる)。<br>
         * zipのほうは千個単位になることがあるので (VoxelMapの地図キャッシュもzip)、
         * 前に確かめてから{@link #ARCHIVE_RECHECK_NANOS}の間は確かめ直さない。
         */
        boolean upToDate() {
            long time = System.nanoTime();
            boolean checkArchives = time - this.archivesCheckedAt > ARCHIVE_RECHECK_NANOS;
            for (int i = 0, n = this.watched.size(); i < n; ++i) {
                if (!checkArchives && !this.watchedDirs.get(i)) {
                    continue;
                }
                long[] now = stamp(this.watched.get(i));
                long[] old = this.stamps.get(i);
                if (now[0] != old[0] || now[1] != old[1]) {
                    return false;
                }
            }
            if (checkArchives) {
                this.archivesCheckedAt = time;
            }
            return true;
        }

        private static long[] stamp(File file) {
            return new long[]{file.lastModified(), file.length()};
        }
    }

    private static synchronized TreeListing getListing(File dir) {
        String key = dir.getAbsolutePath();
        SoftReference<TreeListing> ref = LISTINGS.get(key);
        TreeListing listing = ref == null ? null : ref.get();
        if (listing == null || !listing.upToDate()) {
            listing = new TreeListing();
            listDirectory(listing, dir);
            listing.built();
            ZipListingCache.save();
            LISTINGS.put(key, new SoftReference<>(listing));
        }
        return listing;
    }

    /**
     * findFileInDirectoryと同じ順・同じ除外でたどって、一覧にする
     */
    private static void listDirectory(TreeListing listing, File dir) {
        listing.watch(dir, true);
        String[] files = dir.list();
        if (files == null || files.length == 0) {
            return;
        }

        for (String entryName : files) {
            File entry = new File(dir, entryName);
            if (entry.isFile()) {
                String name = entry.getName();
                if (FileType.ZIP.match(name) || FileType.JAR.match(name)) {
                    listing.watch(entry, false);
                    listZip(listing, entry, "");
                } else {
                    listing.add(NO_ZIP, entry);
                }
            } else if (entry.isDirectory() && !isExeptFolder(entry)) {
                listDirectory(listing, entry);
            }
        }
    }

    private static void listZip(TreeListing listing, File archive, String encoding) {
        log("[NGTFL] Scan zip : " + archive.getName());

        int mark = listing.files.size();
        long size = archive.length();
        long modified = archive.lastModified();
        boolean jar = FileType.JAR.match(archive.getName());

        //前に読んだときからzipが変わっていなければ、開かずに、覚えている名前の一覧を使う
        //(jarは元からUTF-8でしか読まないので、UTF-8で読めた覚え書きだけ使う)
        if (encoding.isEmpty()) {
            ZipListingCache.Listing known = ZipListingCache.get(archive, size, modified);
            if (known != null && (known.encoding.isEmpty() || !jar)) {
                String zipPath = archive.getAbsolutePath();
                Map<String, String> entryByFileName = new HashMap<>();
                for (String name : known.names) {
                    if (!name.endsWith("/")) {
                        File file = new File(zipPath, name);
                        listing.add(archive.getName(), file);
                        entryByFileName.putIfAbsent(file.getName(), name);
                    }
                }
                String suffix = getArchiveSuffix(zipPath);
                if (USE_ARCHIVE_INDEX && !suffix.isEmpty() && getArchivePath(zipPath, suffix).equals(zipPath)) {
                    ARCHIVE_INDEX.put(zipPath, new ArchiveIndex(size, modified, known.encoding, entryByFileName));
                }
                return;
            }
        }

        try (ZipFile zip = getArchive(archive, encoding)) {
            String zipPath = zip.getName();
            Map<String, String> entryByFileName = new HashMap<>();
            List<String> names = new ArrayList<>();
            Enumeration<? extends ZipEntry> enu = zip.entries();
            while (enu.hasMoreElements()) {
                ZipEntry ze = enu.nextElement();
                names.add(ze.getName());
                if (!ze.isDirectory()) {
                    File file = new File(zipPath, ze.getName());
                    listing.add(archive.getName(), file);
                    entryByFileName.putIfAbsent(file.getName(), ze.getName());
                }
            }

            //ついでに、中身を読むとき用の表 (ARCHIVE_INDEX) も作っておく
            String abs = archive.getAbsolutePath();
            String suffix = getArchiveSuffix(abs);
            if (USE_ARCHIVE_INDEX && zipPath.equals(abs) && !suffix.isEmpty() && getArchivePath(abs, suffix).equals(abs)) {
                ARCHIVE_INDEX.put(abs, new ArchiveIndex(size, modified, encoding, entryByFileName));
            }
            if (zipPath.equals(abs) && (encoding.isEmpty() || !jar)) {
                ZipListingCache.put(archive, size, modified, encoding, names.toArray(new String[0]));
            }
        } catch (IOException e) {
            e.printStackTrace();
            NGTLog.debug("[NGTFL] IOException:" + archive.getName());
        } catch (IllegalArgumentException e) {
            //途中まで足したぶんは取り消す (元は取り消さずに読み直していたので、同じファイルが2回見つかっていた)
            listing.truncate(mark);
            if (encoding.isEmpty()) {
                listZip(listing, archive, "MS932");//SJISで再読込
                return;
            }
            e.printStackTrace();
            NGTLog.debug("[NGTFL] IllegalArgumentException:" + archive.getName());
        }
    }

    /**
     * 起動中に、裏で一覧を先に作っておく
     */
    public static void prepareListing() {
        if (!USE_LISTING_CACHE) {
            return;
        }
        Thread thread = new Thread(() -> {
            try {
                getModsDir().forEach(NGTFileLoader::getListing);
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }, "NGT file listing");
        thread.setDaemon(true);
        thread.start();
    }

    public static List<File> findFileInDirectory(File dir, FileMatcher matcher) {
        ScanResult result = new ScanResult();
        findFileInDirectory(result, dir, matcher);
        return result.asList();
    }

    /**
     * Map<ZipPath, Map<Matcher, List<File>>>
     */
    public static void findFileInDirectory(ScanResult result, File dir, FileMatcher... matchers) {
        String[] files = dir.list();

        if (files == null || files.length == 0) {
            //log("[NGTFL] There is no file in " + dir.getAbsolutePath());
            return;
        }

        Arrays.stream(files).map(entryName -> new File(dir, entryName)).forEach(entry -> {
            if (entry.isFile()) {
                String name = entry.getName();
                if (FileType.ZIP.match(name) || FileType.JAR.match(name)) {
                    findFileInZip(result, entry, "", matchers);
                } else {
                    Arrays.stream(matchers).filter(matcher -> matcher.match(entry)).forEach(matcher -> result.add(NO_ZIP, matcher, entry));
                }
            } else if (entry.isDirectory() && !isExeptFolder(entry)) {
                findFileInDirectory(result, entry, matchers);
            }
        });
    }

    private static void findFileInZip(ScanResult result, File archive, String encoding, FileMatcher... matchers) {
        log("[NGTFL] Scan zip : " + archive.getName());

        try {
            ZipFile zip = getArchive(archive, encoding);
            zip.stream()
                    .filter(x -> !x.isDirectory())
                    .map(zipEntry -> new File(zip.getName(), zipEntry.getName()))
                    .forEach(file -> Arrays.stream(matchers).filter(matcher -> matcher.match(file))
                            .forEach(matcher -> result.add(archive.getName(), matcher, file)));
            zip.close();
        } catch (IOException e) {
            e.printStackTrace();
            NGTLog.debug("[NGTFL] IOException:" + archive.getName());
        } catch (IllegalArgumentException e) {
            if (encoding.isEmpty()) {
                findFileInZip(result, archive, "MS932", matchers);//SJISで再読込
                return;
            }
            e.printStackTrace();
            NGTLog.debug("[NGTFL] IllegalArgumentException:" + archive.getName());
        }
    }

    /**
     * 次の除外対象フォルダに該当するか (lang, block, item, gui)
     */
    private static boolean isExeptFolder(File folder) {
        if (folder.getAbsolutePath().contains("sounds")) {
            return false;//sounds以下のblock, itemフォルダは除外しないため
        }

        return Arrays.stream(EXCEPT_WORD).anyMatch(word -> folder.getName().equals(word));
    }

    public static byte[] readBytes(File par1) throws IOException {
        InputStream is = new FileInputStream(par1);
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        for (int len; (len = is.read(buffer)) > 0; bout.write(buffer, 0, len)) {
        }
        is.close();
        return bout.toByteArray();
    }

    /**
     * modsフォルダの場所を取得
     *
     * @return modsフォルダの場所 (開発環境の場合、run以下とbin以下の2つ)
     */
    public static synchronized List<File> getModsDir()//cpw.mods.fml.common.Loader
    {
        if (MODS_DIR != null) {
            return MODS_DIR;
        }

        List<File> dirs = new ArrayList<>();

        for (File jarOrDir : FIXFileLoader.INSTANCE.getModsOrJars()) {
            if (jarOrDir.isDirectory())
                dirs.add(jarOrDir);
            else
                dirs.add(jarOrDir.getParentFile());
        }

        NGTLog.debug("[NGTFL] Add mods dir : " + dirs);

        MODS_DIR = dirs;
        return MODS_DIR;
    }

    // cache pattern (String#replace compiles regex every time)
    private static final Pattern dotSlashModRegex
            = Pattern.compile(Pattern.quote(File.separator + "." + File.separator + "mods"));
    private static final String slashMod = getEscapedSeparator() + "mods";

    private static String getEscapedSeparator() {
        return File.separator.equals("\\") ? File.separator + File.separator : File.separator;
    }

    private static String normalizePath(String file) {
        return dotSlashModRegex.matcher(file).replaceAll(slashMod);
    }

    private static JFileChooser getCustomChooser(String title) {
        JFileChooser chooser = new JFileChooser(PREV_OPENED_FOLDER) {
            @Override
            protected JDialog createDialog(Component parent) throws HeadlessException {
                JDialog dialog = super.createDialog(parent);
                dialog.setAlwaysOnTop(true);//常に前面に表示
                return dialog;
            }
        };

        chooser.setDialogTitle(title);
        chooser.requestFocusInWindow();
        return chooser;
    }

    //MCTE互換
    @Deprecated
    public static synchronized File selectFile(String[][] extensions) {
        FileType[] types = new FileType[extensions.length];
        for (int i = 0; i < extensions.length; ++i) {
            types[i] = FileType.getType(extensions[i][1]);
            if (types[i] == null) {
                return null;
            }
        }
        return selectFile(types);
    }

    //MCTE互換
    @Deprecated
    public static synchronized File saveFile(String[] extension) {
        FileType type = FileType.getType(extension[1]);
        if (type != null) {
            return saveFile(type);
        }
        return null;
    }

    /**
     * ファイル選択画面を開く
     *
     * @param types {ファイルの種類, 拡張子}
     */
    public static synchronized File selectFile(FileType... types) {
        final JFileChooser chooser = getCustomChooser("Select File");
        chooser.setAcceptAllFileFilterUsed(false);//フィルタ:全てのファイル
        Arrays.stream(types).map(type -> new FileNameExtensionFilter(type.getDescription(), type.getExtension())).forEach(chooser::addChoosableFileFilter);

        int state = chooser.showOpenDialog(null);
        if (state == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            PREV_OPENED_FOLDER = file.getParentFile();
            return file;
        }

        return null;
    }

    /**
     * ファイル保存画面を開く
     *
     * @param types {{ファイルの種類, 拡張子}}
     */
    public static synchronized File saveFile(FileType... types) {
        final JFileChooser chooser = getCustomChooser("Save File");
        chooser.setAcceptAllFileFilterUsed(false);
        Arrays.stream(types).map(type -> new FileNameExtensionFilter(type.getDescription(), type.getExtension())).forEach(chooser::addChoosableFileFilter);

        int state = chooser.showSaveDialog(null);
        if (state == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            PREV_OPENED_FOLDER = file.getParentFile();
            if (!file.getName().contains("."))//拡張子がない場合
            {
                FileNameExtensionFilter filter = (FileNameExtensionFilter) chooser.getFileFilter();
                file = new File(file.getAbsolutePath() + "." + filter.getExtensions()[0]);
            }
            return file;
        }

        return null;
    }

    public static InputStream getInputStream(ResourceLocation par1) throws IOException {
        return FIXFileLoader.INSTANCE.getInputStream(par1);
    }

    public static InputStream getInputStreamFromFile(File file) throws IOException {
        String suffix = getArchiveSuffix(file.getAbsolutePath());
        if (!suffix.isEmpty()) {
            return getStreamFromArchive(file, suffix);
        } else {
            return new FileInputStream(file);
        }
    }

    /**
     * zipごとの「ファイル名 → 中のパス」の表。<br>
     * 元は呼ばれるたびにzipの中身を先頭から順に見て探していた (モデルのjsonを1つ読むたびに1周。
     * 起動時のモデル読み込みで、読み込みスレッドの時間の4割がこれだった)。<br>
     * 同じ名前が複数あるときは、元と同じく最初に出てくるものを指す。
     */
    private static final Map<String, ArchiveIndex> ARCHIVE_INDEX = new ConcurrentHashMap<>();
    /** falseなら毎回順に探す元の動き (比べるためのスイッチ: -Dkaizpatch.archiveIndex=false) */
    private static final boolean USE_ARCHIVE_INDEX = !"false".equals(System.getProperty("kaizpatch.archiveIndex"));

    private static final class ArchiveIndex {
        final long size;
        final long modified;
        final String encoding;
        final Map<String, String> entryByFileName;

        ArchiveIndex(long size, long modified, String encoding, Map<String, String> entryByFileName) {
            this.size = size;
            this.modified = modified;
            this.encoding = encoding;
            this.entryByFileName = entryByFileName;
        }
    }

    private static ArchiveIndex getArchiveIndex(File archive, String zipPath) throws IOException {
        long size = archive.length();
        long modified = archive.lastModified();
        ArchiveIndex index = ARCHIVE_INDEX.get(zipPath);
        if (index != null && index.size == size && index.modified == modified) {
            return index;
        }

        String encoding = "";
        Map<String, String> map;
        try {
            map = scanArchive(archive, zipPath, encoding);
        } catch (IllegalArgumentException e) {
            //ファイル名がUTF-8でないzip: SJISで読み直す (findFileInZipと同じ)
            encoding = "MS932";
            map = scanArchive(archive, zipPath, encoding);
        }
        index = new ArchiveIndex(size, modified, encoding, map);
        ARCHIVE_INDEX.put(zipPath, index);
        return index;
    }

    private static Map<String, String> scanArchive(File archive, String zipPath, String encoding) throws IOException {
        Map<String, String> map = new HashMap<>();
        try (ZipFile zip = openArchive(archive, encoding)) {
            Enumeration<? extends ZipEntry> enu = zip.entries();
            while (enu.hasMoreElements()) {
                ZipEntry ze = enu.nextElement();
                if (!ze.isDirectory()) {
                    //元と同じ比べ方 (Fileにしてから名前を取る)。先に出てきたものを優先
                    map.putIfAbsent(new File(zipPath, ze.getName()).getName(), ze.getName());
                }
            }
        }
        return map;
    }

    private static ZipFile openArchive(File archive, String encoding) throws IOException {
        if (!encoding.isEmpty()) {
            return new ZipFile(archive.getAbsolutePath(), Charset.forName(encoding));
        }
        ZipFile zip = getArchive(archive, "");
        if (zip == null) {
            throw new FileNotFoundException("On get stream : " + archive.getName());
        }
        return zip;
    }

    public static InputStream getStreamFromArchive(File file, String suffix) throws IOException {
        String zipPath = getArchivePath(file.getAbsolutePath(), suffix);
        if (!USE_ARCHIVE_INDEX) {
            return getStreamFromArchiveByScan(file, zipPath);
        }

        File archive = new File(zipPath);
        ArchiveIndex index = getArchiveIndex(archive, zipPath);
        String entryName = index.entryByFileName.get(file.getName());
        if (entryName == null) {
            throw new FileNotFoundException("On get stream : " + file.getName());
        }

        //中身は丸ごと読んでzipは閉じる (元は開いたままだった)
        try (ZipFile zip = openArchive(archive, index.encoding)) {
            ZipEntry ze = zip.getEntry(entryName);
            if (ze == null) {
                ARCHIVE_INDEX.remove(zipPath);
                return getStreamFromArchiveByScan(file, zipPath);
            }
            try (InputStream is = zip.getInputStream(ze)) {
                return new ByteArrayInputStream(IOUtils.toByteArray(is));
            }
        }
    }

    private static InputStream getStreamFromArchiveByScan(File file, String zipPath) throws IOException {
        ZipFile zip = getArchive(new File(zipPath), "");
        Enumeration<? extends ZipEntry> enu = zip.entries();
        while (enu.hasMoreElements()) {
            ZipEntry ze = enu.nextElement();
            if (!ze.isDirectory()) {
                File fileInZip = new File(zipPath, ze.getName());
                if (fileInZip.getName().equals(file.getName())) {
                    InputStream is = zip.getInputStream(ze);
                    return new BufferedInputStream(is);
                }
            }
        }
        zip.close();

        throw new FileNotFoundException("On get stream : " + file.getName());
    }

    public static String getArchivePath(String absPath, String suffix) {
        int index = absPath.indexOf(suffix);
        return absPath.substring(0, index + 4);
    }

    public static ZipFile getArchive(File file, String encoding) throws IOException {
        if (FileType.JAR.match(file.getName())) {
            return new JarFile(file.getAbsolutePath());
        } else if (FileType.ZIP.match(file.getName())) {
            return new ZipFile(file.getAbsolutePath(), Charset.forName(encoding.isEmpty() ? "UTF-8" : encoding));
        }
        return null;
    }

    public static String getArchiveSuffix(String absPath) {
        if (absPath.contains(".zip")) {
            return ".zip";
        } else if (absPath.contains(".jar")) {
            return ".jar";
        }
        return "";
    }

    public static File createTempFile(InputStream is, String name) throws IOException {
        //final File tempFile = File.createTempFile(prefix, suffix);
        File tempDir = new File(System.getProperty("java.io.tmpdir"));
        final File tempFile = new File(tempDir, name);
        tempFile.deleteOnExit();
        FileOutputStream out = new FileOutputStream(tempFile);
        IOUtils.copy(is, out);
        return tempFile;
    }
}

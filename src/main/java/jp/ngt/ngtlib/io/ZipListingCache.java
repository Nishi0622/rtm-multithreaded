package jp.ngt.ngtlib.io;

import cpw.mods.fml.common.Loader;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * zip・jarの「中のファイル名の一覧」の覚え書き。
 * <p>
 * mods以下のzip・jarは、起動のたびに全部開いて中の名前を読んでいた (モデルパックかどうかを見るのと、
 * ファイル探しの一覧を作るのとで2回)。VoxelMapの地図キャッシュのような小さいzipが千個単位であると、
 * 時間を置いた起動ではそれだけで十数秒かかる。<br>
 * zipの「大きさ+更新時刻」が前回と同じなら、前回読んだ名前の一覧をそのまま使い、zipは開かない。
 * 違えば開いて読み直す。<br>
 * 覚え書きは fixrtm-cache/zip-listing.bin (消しても次の起動で作り直すだけ)。
 * -Dkaizpatch.zipListingCache=false で使わない (毎回開く元の動き)。
 */
public final class ZipListingCache {
    private static final boolean ENABLED = !"false".equals(System.getProperty("kaizpatch.zipListingCache"));
    private static final int MAGIC = 0x5A4C4331;
    /** 書きかけかもしれないzipは覚えない (更新からこの時間が過ぎるまで) */
    private static final long SETTLE_MILLIS = 5000L;

    private static final Map<String, Listing> LOADED = new HashMap<>();
    private static final Map<String, Listing> USED = new ConcurrentHashMap<>();
    private static volatile boolean dirty;

    public static final class Listing {
        public final long size;
        public final long modified;
        /** 名前を読んだ文字コード。"" はUTF-8、それ以外はその名前 (MS932) */
        public final String encoding;
        /** zipの中の順のまま。フォルダーの項目 (末尾が/) も入っている */
        public final String[] names;

        Listing(long size, long modified, String encoding, String[] names) {
            this.size = size;
            this.modified = modified;
            this.encoding = encoding;
            this.names = names;
        }
    }

    static {
        if (ENABLED) {
            try {
                File file = indexFile();
                if (file.isFile()) {
                    read(Files.readAllBytes(file.toPath()));
                }
            } catch (Throwable e) {
                LOADED.clear();
            }
        }
    }

    private ZipListingCache() {
    }

    private static File indexFile() {
        return new File(new File(Loader.instance().getConfigDir().getParentFile(), "fixrtm-cache"), "zip-listing.bin");
    }

    private static void read(byte[] bytes) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC) {
                return;
            }
            int count = in.readInt();
            for (int i = 0; i < count; ++i) {
                String path = in.readUTF();
                long size = in.readLong();
                long modified = in.readLong();
                String encoding = in.readUTF();
                String[] names = new String[in.readInt()];
                for (int j = 0; j < names.length; ++j) {
                    names[j] = in.readUTF();
                }
                LOADED.put(path, new Listing(size, modified, encoding, names));
            }
        }
    }

    /**
     * @return 覚えている一覧 (zipの大きさ・更新時刻が覚えたときと同じ場合だけ)。無ければnull
     */
    public static Listing get(File archive, long size, long modified) {
        if (!ENABLED) {
            return null;
        }
        String key = archive.getAbsolutePath();
        Listing listing = USED.get(key);
        if (listing == null) {
            listing = LOADED.get(key);
        }
        if (listing == null || listing.size != size || listing.modified != modified) {
            return null;
        }
        USED.put(key, listing);
        return listing;
    }

    /**
     * 開いて読んだ結果を覚える。size・modified は、開く前に調べた値を渡す
     */
    public static void put(File archive, long size, long modified, String encoding, String[] names) {
        if (!ENABLED || size <= 0L || modified <= 0L) {
            return;
        }
        if (System.currentTimeMillis() - modified < SETTLE_MILLIS) {
            return;
        }
        for (String name : names) {
            if (name.length() > 16000) {
                return;//writeUTFに入らない
            }
        }
        USED.put(archive.getAbsolutePath(), new Listing(size, modified, encoding, names));
        dirty = true;
    }

    /**
     * 変わっていれば書き出す (変わっていなければ何もしない)。
     * 今回使われなかった行は、そのzipがもう無ければ消す
     */
    public static synchronized void save() {
        if (!ENABLED || !dirty) {
            return;
        }
        dirty = false;
        try {
            File file = indexFile();
            File dir = file.getParentFile();
            if (dir != null) {
                dir.mkdirs();
            }
            File temp = new File(dir, file.getName() + ".tmp");
            Map<String, Listing> snapshot = new HashMap<>();
            for (Map.Entry<String, Listing> entry : LOADED.entrySet()) {
                if (!USED.containsKey(entry.getKey()) && new File(entry.getKey()).isFile()) {
                    snapshot.put(entry.getKey(), entry.getValue());
                }
            }
            snapshot.putAll(USED);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp.toPath()), 1 << 16))) {
                out.writeInt(MAGIC);
                out.writeInt(snapshot.size());
                for (Map.Entry<String, Listing> entry : snapshot.entrySet()) {
                    Listing listing = entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeLong(listing.size);
                    out.writeLong(listing.modified);
                    out.writeUTF(listing.encoding);
                    out.writeInt(listing.names.length);
                    for (String name : listing.names) {
                        out.writeUTF(name);
                    }
                }
            }
            file.delete();
            if (!temp.renameTo(file)) {
                temp.delete();
            }
        } catch (Throwable e) {
            //書けなくても困らない (次の起動でまた開いて読むだけ)
        }
    }
}

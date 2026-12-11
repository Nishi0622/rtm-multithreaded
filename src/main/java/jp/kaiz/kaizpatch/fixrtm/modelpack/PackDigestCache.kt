package jp.kaiz.kaizpatch.fixrtm.modelpack

import jp.kaiz.kaizpatch.fixrtm.directoryDigestBaseStream
import jp.kaiz.kaizpatch.fixrtm.fixCacheDir
import jp.kaiz.kaizpatch.fixrtm.util.DigestUtils
import jp.kaiz.kaizpatch.fixrtm.util.sortedWalk
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * モデルパックのSHA-1を、起動のたびに全部読んで計算し直さないための覚え書き。
 *
 * zipは「大きさ+更新時刻」、フォルダーは「中のファイルの名前・大きさ・更新時刻の一覧」が
 * 前回と同じなら、前回のSHA-1をそのまま使う。違えば計算し直す。
 * 覚え書きは fixrtm-cache/pack-digests.txt (消しても次の起動で作り直すだけ)。
 */
object PackDigestCache {
    /** falseなら毎回計算する元の動き (比べるためのスイッチ: -Dkaizpatch.packDigestCache=false) */
    private val enabled = System.getProperty("kaizpatch.packDigestCache", "true") != "false"
    private val indexFile = fixCacheDir.resolve("pack-digests.txt")
    private val loaded = HashMap<String, Entry>()
    private val used = ConcurrentHashMap<String, Entry>()

    @Volatile
    private var dirty = false

    @Volatile
    private var savedOnce = false

    private class Entry(val fingerprint: String, val sha1: String)

    init {
        if (enabled) {
            try {
                if (indexFile.isFile) {
                    indexFile.forEachLine(Charsets.UTF_8) { line ->
                        val parts = line.split('\t')
                        if (parts.size == 3 && parts[1].length == 40) {
                            loaded[parts[2]] = Entry(parts[0], parts[1])
                        }
                    }
                }
            } catch (_: Throwable) {
                loaded.clear()
            }
        }
    }

    fun zipDigest(file: File): String {
        if (!enabled) return DigestUtils.sha1Hex(file.inputStream().buffered())
        return digest(file, "f:${file.length()}:${file.lastModified()}") {
            file.inputStream().buffered().use { DigestUtils.sha1Hex(it) }
        }
    }

    fun directoryDigest(dir: File): String {
        if (!enabled) return DigestUtils.sha1Hex(dir.directoryDigestBaseStream())
        return digest(dir, "d:" + listingFingerprint(dir)) {
            DigestUtils.sha1Hex(dir.directoryDigestBaseStream())
        }
    }

    private inline fun digest(file: File, fingerprint: String, compute: () -> String): String {
        val key = file.absolutePath
        val known = loaded[key]
        val entry = if (known != null && known.fingerprint == fingerprint) {
            known
        } else {
            dirty = true
            Entry(fingerprint, compute())
        }
        if (used.put(key, entry) == null && savedOnce) {
            // 保存のあとで初めて使われた (フォルダーのSHA-1は後から求める) → もう一度書き出す
            dirty = true
        }
        return entry.sha1
    }

    /** フォルダーの中身を読まずに、名前・大きさ・更新時刻の一覧だけから作る目印 */
    private fun listingFingerprint(dir: File): String {
        val sb = StringBuilder(4096)
        for (file in dir.sortedWalk()) {
            sb.append(file.toRelativeString(dir)).append('|')
                .append(file.length()).append('|')
                .append(file.lastModified()).append('\n')
        }
        return DigestUtils.sha1Hex(sb.toString())
    }

    /** 今回使ったぶんだけを書き出す (無くなったパックの行は消える) */
    @Synchronized
    fun save() {
        if (!enabled) return
        val wasSaved = savedOnce
        savedOnce = true
        if (!dirty && (wasSaved || used.size == loaded.size)) return
        try {
            indexFile.parentFile?.mkdirs()
            val temp = File(indexFile.parentFile, indexFile.name + ".tmp")
            temp.bufferedWriter(Charsets.UTF_8).use { writer ->
                for ((path, entry) in used) {
                    if (path.indexOf('\t') >= 0 || path.indexOf('\n') >= 0) continue
                    writer.write(entry.fingerprint)
                    writer.write("\t")
                    writer.write(entry.sha1)
                    writer.write("\t")
                    writer.write(path)
                    writer.write("\n")
                }
            }
            indexFile.delete()
            if (!temp.renameTo(indexFile)) {
                temp.delete()
            }
            dirty = false
        } catch (_: Throwable) {
        }
    }
}

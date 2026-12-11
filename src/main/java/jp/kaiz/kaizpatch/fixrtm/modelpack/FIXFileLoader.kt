/// Copyright (c) 2020 anatawa12 and other contributors
/// This file is/was part of fixRTM, released under GNU LGPL v3 with few exceptions
/// See LICENSE at https://github.com/fixrtm/fixRTM for more details

package jp.kaiz.kaizpatch.fixrtm.modelpack

import jp.kaiz.kaizpatch.fixrtm.MS932
import jp.kaiz.kaizpatch.fixrtm.minecraftDir
import jp.kaiz.kaizpatch.rtm.modelpack.ModelPackResourceCollisionDetector
import jp.ngt.ngtlib.io.ZipListingCache
import jp.ngt.rtm.RTMCore
import net.minecraft.crash.CrashReport
import net.minecraft.launchwrapper.Launch
import net.minecraft.util.ResourceLocation
import org.apache.logging.log4j.LogManager
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.URI
import java.nio.charset.Charset
import java.util.stream.Collectors
import java.util.zip.ZipFile

object FIXFileLoader {
    val allModelPacks: Set<FIXModelPack>
    private val packs: Map<String, Set<FIXModelPack>>
    private val resourceCollisionDetector: ModelPackResourceCollisionDetector

    private val logger = LogManager.getLogger("FIXFileLoader")

    init {
        val startNanos = System.nanoTime()
        val packs = HashMap<String, MutableSet<FIXModelPack>>()

        // mods以下のzip・jarを全部開いて中を見る (VoxelMapの地図キャッシュのような小さいzipが千個単位であると、
        // 1個ずつでは時間を置いた起動で十数秒かかる)。開くのは並べて行い、表に入れるのは元と同じ順で1個ずつ。
        // (開く処理はこのオブジェクトの外=PackOpenerに置く。ここの初期化中に別スレッドからこのオブジェクトを触ると、
        //  初期化の完了待ちどうしで固まるため)
        val files = getFiles()
        val walkedNanos = System.nanoTime()
        val loaded: List<FIXModelPack?> = PackOpener.open(files)
        val openedNanos = System.nanoTime()
        for (pack in loaded) {
            if (pack == null) continue

            for (domain in pack.domains) {
                packs.computeIfAbsent(domain) { HashSet() }.add(pack)
            }
        }

        PackDigestCache.save()
        ZipListingCache.save()

        this.packs = packs
        this.resourceCollisionDetector = ModelPackResourceCollisionDetector(packs)

        allModelPacks = packs.flatMapTo(mutableSetOf()) { it.value }
        logger.trace("FIXFileLoader loads model packs:")
        for (pack in allModelPacks) {
            logger.trace("${pack.file.name}: ${pack.domains}")
        }
        logger.info(
            "FIXFileLoader: ${allModelPacks.size} packs, ${(System.nanoTime() - startNanos) / 1000000} ms" +
                    " (list ${(walkedNanos - startNanos) / 1000000}, open ${(openedNanos - walkedNanos) / 1000000}," +
                    " prepare ${PackOpener.prepareNanos / 1000000})"
        )
    }

    fun getFiles(): List<File> {
        return getModsOrJars().flatMap { it.walk() }
    }

    fun getModsOrJars(): List<File> {
        val files = mutableListOf<File>()
        files += minecraftDir.resolve("mods")
        files += minecraftDir.resolve("jar-mods-cache/v1/mods")
        if (Launch.blackboard["fml.deobfuscatedEnvironment"] as Boolean) {
            val loader = FIXFileLoader::class.java.classLoader
            fun zipUrlToFile(loader: ClassLoader, relative: String): File {
                val url = loader.getResource(relative)
                    ?: error("resource $relative not found")
                return when (url.protocol) {
                    "zip", "jar" -> File(URI(url.path.substringBefore('!')))
                    "file" -> File(URI(url.toString().dropLast(relative.length)))
                    else -> error("unsupported protocol: ${url.protocol}")
                }
            }
            // add fixRTM, rtm and
            files += zipUrlToFile(loader, FIXFileLoader::class.java.name.replace('.', '/') + ".class")
            files += zipUrlToFile(loader, "assets/rtm/lang/ja_JP.lang")
            files += zipUrlToFile(loader, "assets/ngtlib/lang/ja_JP.lang")
        }
        return files
    }

    fun getResource(location: ResourceLocation): FIXResource {
        packs[location.resourceDomain].orEmpty().forEach { fixModelPack ->
            fixModelPack.getFile(location)?.let { resource ->
                resourceCollisionDetector.inspect(location, fixModelPack)
                return resource
            }
        }
        throw FileNotFoundException("$location")
    }

    fun getPack(location: ResourceLocation): FIXModelPack {
        packs[location.resourceDomain].orEmpty().forEach { fixModelPack ->
            if (fixModelPack.hasFile(location)) {
                resourceCollisionDetector.inspect(location, fixModelPack)
                return fixModelPack
            }
        }
        throw FileNotFoundException("$location")
    }

    fun getInputStream(location: ResourceLocation): InputStream = getResource(location).inputStream

    fun load() {}
}

/**
 * mods以下のファイルを「モデルパックかもしれないもの」として開く係。
 * FIXFileLoader の初期化中に、別スレッドから安全に呼べるよう、FIXFileLoader には触らない。
 */
private object PackOpener {
    private val logger = LogManager.getLogger("FIXFileLoader")

    /** falseなら1個ずつ開く元の動き (比べるためのスイッチ: -Dkaizpatch.parallelPackOpen=false) */
    private val parallelOpen = System.getProperty("kaizpatch.parallelPackOpen", "true") != "false"

    /** 覚え書きを読むのにかかった時間 (ログ用) */
    @Volatile
    var prepareNanos = 0L

    /** 結果は files と同じ順 (パックでないものは null) */
    fun open(files: List<File>): List<FIXModelPack?> {
        // 別スレッドで初めて触って初期化が重ならないよう、先にこのスレッドで用意しておく
        val t0 = System.nanoTime()
        PackDigestCache.hashCode()
        ZipListingCache.get(File("."), -1L, -1L)
        MS932.name()
        prepareNanos = System.nanoTime() - t0
        return if (parallelOpen && files.size > 8)
            files.parallelStream().map { loadModelPack(it) }.collect(Collectors.toList())
        else
            files.map { loadModelPack(it) }
    }

    private fun loadModelPack(file: File): FIXModelPack? {
        try {
            try {
                if (file.isFile) {
                    if (file.extension != "jar" && file.extension != "zip") return null
                    // 前に読んだときからzipが変わっていなければ、開かずに、覚えている名前の一覧を使う
                    val known = ZipListingCache.get(file, file.length(), file.lastModified())
                    if (known != null) {
                        return ZipModelPack(file, if (known.encoding.isEmpty()) Charsets.UTF_8 else MS932, known.names)
                    }
                    return ZipModelPack(file)
                } else {
                    return DirectoryModelPack(file)
                }
            } catch (e: IllegalArgumentException) {
                if (file.isFile) {
                    return ZipModelPack(file, MS932)
                } else {
                    throw e
                }
            }
        } catch (e: NoClassDefFoundError) {
            CrashReport.makeCrashReport(
                e,
                "Please try preload-newer-kotlin. The mod may fix this crash.\n" +
                        "(https://github.com/anatawa12/preload-newer-kotlin/releases/latest)"
            )
                .apply { makeCategory("Initialization") }
                .let { RTMCore.proxy.reportCrash(it) }
            throw e
        } catch (e: Throwable) {
            logger.error("trying to construct model pack: ${file.name}", e)
            return null
        }
    }
}

private class ZipModelPack(
    override val file: File,
    private val charset: Charset = Charsets.UTF_8,
    knownNames: Array<String>? = null,
) : FIXModelPack {
    // 中の名前の一覧を覚えていれば (knownNames)、起動時には開かない。開くのは中身を実際に読むとき
    private val zipFile: ZipFile by lazy { ZipFile(file, charset) }

    // 一覧を覚えていないときは、元と同じくここで開いて名前を全部読む
    // (開けないzip・名前が読めないzipは、元と同じくここで例外になる)
    private val names: Array<String> = knownNames ?: run {
        val size = file.length()
        val modified = file.lastModified()
        val list = ArrayList<String>()
        zipFile.stream().forEach { entry -> list.add(entry.name) }
        list.toTypedArray().also {
            ZipListingCache.put(file, size, modified, if (charset == Charsets.UTF_8) "" else "MS932", it)
        }
    }

    override val sha1Hash: String = PackDigestCache.zipDigest(file)

    override val domains: Set<String>
    private val ignoreCaseMap: Map<String, String>

    init {
        val domains = mutableSetOf<String>()
        val ignoreCaseMap = mutableMapOf<String, String>()
        for (name in names) {
            val parts = name.split("/")
            if (parts[0] == "assets" && parts.size >= 2 && parts[1].isNotEmpty())
                domains.add(parts[1])
            ignoreCaseMap[name.lowercase()] = name
        }
        this.domains = domains
        this.ignoreCaseMap = ignoreCaseMap
    }

    override fun hasFile(location: ResourceLocation): Boolean {
        var path = "assets/${location.resourceDomain}/${location.resourcePath}"
        path = ignoreCaseMap[path.lowercase()] ?: path
        return zipFile.getEntry(path) != null
    }

    override fun getFile(location: ResourceLocation): FIXResource? {
        var path = "assets/${location.resourceDomain}/${location.resourcePath}"
        path = ignoreCaseMap[path.lowercase()] ?: path
        val file = zipFile.getEntry(path) ?: return null
        return FIXResource(this, zipFile.getInputStream(file))
    }
}

private class DirectoryModelPack(override val file: File) : FIXModelPack {
    // フォルダーのSHA-1は、そのフォルダーのモデルを実際に読むときまで計算しない。
    // (mods自体もフォルダーのパックとして数えられるので、元は起動のたびにmods全体を読んで計算していた。
    //  値の決め方は元と同じ)
    override val sha1Hash: String by lazy {
        PackDigestCache.directoryDigest(file).also { PackDigestCache.save() }
    }

    override val domains: Set<String>

    init {
        val domains = mutableSetOf<String>()
        file.resolve("assets").listFiles()?.forEach { assetDir ->
            if (assetDir.isDirectory)
                domains.add(assetDir.name)
        }
        this.domains = domains
    }

    override fun hasFile(location: ResourceLocation): Boolean {
        val path = "assets/${location.resourceDomain}/${location.resourcePath}"
        return file.resolve(path).isFile
    }

    override fun getFile(location: ResourceLocation): FIXResource? {
        val path = "assets/${location.resourceDomain}/${location.resourcePath}"
        try {
            return FIXResource(this, file.resolve(path).inputStream())
        } catch (e: FileNotFoundException) {
            return null
        }
    }
}

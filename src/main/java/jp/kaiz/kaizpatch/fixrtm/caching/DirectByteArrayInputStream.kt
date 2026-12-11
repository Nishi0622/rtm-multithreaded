package jp.kaiz.kaizpatch.fixrtm.caching

import java.io.ByteArrayInputStream

/**
 * 丸ごと読んだキャッシュファイルの中身。読む側が配列をじかに引けるようにしたもの
 * (1バイトずつ同期つきの read() を呼ぶと、モデルのキャッシュ読みが起動時間の大半を占めていた)。
 */
class DirectByteArrayInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
    /** 中身の配列 (書き換えないこと) */
    fun array(): ByteArray = buf

    /** まだ読んでいない位置 */
    fun position(): Int = pos

    /** 中身の終わりの位置 */
    fun limit(): Int = count
}

package jp.ngt.rtm.world

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import net.minecraft.world.ChunkCoordIntPair
import java.util.Random

/**
 * forceChunk を呼ばずに済ませる判定が、実際に呼んだ結果と必ず一致すること。
 * Forge の Ticket と同じ動き (登録順に並び、上限を超えたら古い順に外す) をここで再現して比べる。
 */
class ForceChunksTest : FunSpec({
    /** ForgeChunkManager.forceChunk がチケットの中身に対してすること */
    fun forgeForce(ticket: LinkedHashSet<ChunkCoordIntPair>, depth: Int, chunk: ChunkCoordIntPair) {
        ticket.add(chunk)
        if (depth > 0 && ticket.size > depth) {
            ticket.remove(ticket.iterator().next())
        }
    }

    fun around(cx: Int, cz: Int, radius: Int): Set<ChunkCoordIntPair> {
        val set = HashSet<ChunkCoordIntPair>()
        for (x in cx - radius..cx + radius) for (z in cz - radius..cz + radius) set.add(ChunkCoordIntPair(x, z))
        return set
    }

    test("skips exactly when calling forceChunk would leave the ticket unchanged") {
        val random = Random(7)
        var skipped = 0
        var called = 0
        repeat(300) {
            val depth = random.nextInt(30)
            val radius = random.nextInt(4)
            val ticket = LinkedHashSet<ChunkCoordIntPair>()
            var cx = random.nextInt(20) - 10
            var cz = random.nextInt(20) - 10
            var chunks = around(cx, cz, radius)
            repeat(60) {
                if (random.nextInt(5) == 0) {
                    cx += random.nextInt(3) - 1
                    cz += random.nextInt(3) - 1
                    if (random.nextBoolean()) chunks = around(cx, cz, radius)
                }
                val myChunk = ChunkCoordIntPair(cx, cz)
                val expected = LinkedHashSet(ticket)
                for (chunk in chunks) forgeForce(expected, depth, chunk)
                forgeForce(expected, depth, myChunk)

                val upToDate = RTMChunkManager.isForcedChunksUpToDate(ticket, depth, chunks, myChunk)
                upToDate shouldBe (expected.toList() == ticket.toList())
                if (upToDate) ++skipped else ++called

                ticket.clear()
                ticket.addAll(expected)
            }
        }
        // 止まっている間は呼ばずに済んでいること
        (skipped > called) shouldBe true
    }

    test("empty ticket always needs the real call") {
        val chunks = around(0, 0, 1)
        RTMChunkManager.isForcedChunksUpToDate(LinkedHashSet(), 25, chunks, ChunkCoordIntPair(0, 0)) shouldBe false
    }
})

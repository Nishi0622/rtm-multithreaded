package jp.ngt.rtm.rail.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import jp.kaiz.kaizpatch.rtm.rail.util.RailMapSection
import jp.kaiz.kaizpatch.rtm.rail.util.RailTransitionResolver
import jp.ngt.ngtlib.math.BezierCurve
import jp.ngt.ngtlib.math.LinePoint
import jp.ngt.ngtlib.math.NearestPointSearch
import java.util.Random

/**
 * 台車がレール上の位置を探す処理が、速くした後も同じ位置を選ぶこと。
 */
class RailPosScanTest : FunSpec({
    val splitsPerMeter = 360

    fun curvedRail(random: Random): RailMapBasic {
        val start = RailPosition(0, 64, 0, 0.toByte())
        val x = 20 + random.nextInt(120)
        val z = 20 + random.nextInt(120)
        val end = RailPosition(x, 64 + random.nextInt(4), z, (2 + random.nextInt(3) * 2).toByte())
        return RailMapBasic(start, end, RailMapBasic.fixRTMRailMapVersionCurrent)
    }

    /** 変更前の EntityBogie の後台車探索 */
    fun rearSearchOld(rm: RailMap, split: Int, prev: Int, speed: Float, fp: DoubleArray, tlSq: Double, py: Double): Int {
        val indexInc = ((Math.abs(speed) + 0.25f) * splitsPerMeter.toFloat()).toInt()
        val indexMin = Math.max(prev - indexInc, 0)
        val indexMax = Math.min(prev + indexInc, split)
        var dif = Double.MAX_VALUE
        var pIndex = 0
        for (i in indexMin..indexMax) {
            val pxz = rm.getRailPos(split, i)
            val dx = fp[0] - pxz[1]
            val dy = fp[1] - py
            val dz = fp[2] - pxz[0]
            val difTemp = Math.abs(dx * dx + dy * dy + dz * dz - tlSq)
            if (difTemp < dif) {
                dif = difTemp
                pIndex = i
            }
        }
        return pIndex
    }

    /** 変更後 (EntityBogie と同じ呼び方) */
    fun rearSearchNew(rm: RailMap, split: Int, prev: Int, speed: Float, fp: DoubleArray, tlSq: Double, py: Double, pxz: LinePoint): Int {
        val indexInc = ((Math.abs(speed) + 0.25f) * splitsPerMeter.toFloat()).toInt()
        val indexMin = Math.max(prev - indexInc, 0)
        val indexMax = Math.min(prev + indexInc, split)
        return NearestPointSearch.search(
            { index, out -> rm.getRailPos(split, index, out) },
            indexMin, indexMax, fp[0], fp[1], fp[2], py, tlSq, 0, rm.getRailPosStep(split), pxz
        )
    }

    /** 変更前の RailTransitionResolver.findNearestPointAround */
    fun nearestOld(map: RailMap, split: Int, previousIndex: Int, x: Double, z: Double, movement: Float): Int {
        val indexMargin = Math.ceil((Math.abs(movement) + 0.25) * 360.0).toInt().coerceAtLeast(1)
        val indexMin = Math.max(0, previousIndex - indexMargin)
        val indexMax = Math.min(split, previousIndex + indexMargin)
        var nearest = previousIndex
        var nearestDistance = Double.MAX_VALUE
        for (index in indexMin..indexMax) {
            val point = map.getRailPos(split, index)
            val dx = x - point[1]
            val dz = z - point[0]
            val distance = dx * dx + dz * dz
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearest = index
            }
        }
        return nearest
    }

    test("getRailPos into LinePoint equals getRailPos for basic rails and sections") {
        val random = Random(11)
        repeat(60) {
            val rm = curvedRail(random)
            val section = RailMapSection(rm, rm.startRP, rm.endRP, 0.2, 0.7)
            for (map in listOf<RailMap>(rm, section)) {
                val split = (map.getLength() * splitsPerMeter).toInt()
                val point = LinePoint()
                var index = 0
                while (index <= split) {
                    val expected = map.getRailPos(split, index)
                    map.getRailPos(split, index, point)
                    point.x.toRawBits() shouldBe expected[0].toRawBits()
                    point.y.toRawBits() shouldBe expected[1].toRawBits()
                    index += 1 + random.nextInt(40)
                }
            }
        }
    }

    test("a train driven along the rail picks the same indexes as before") {
        val random = Random(12)
        repeat(30) {
            val rm = curvedRail(random)
            val split = (rm.getLength() * splitsPerMeter).toInt()
            val speed = 0.05f + random.nextFloat() * 2.0f
            val trainLength = 14.0
            val buf = LinePoint()
            var front = (trainLength * splitsPerMeter).toInt() + 10
            var rear = 10
            while (front < split) {
                // 先頭台車: 進んだ先の座標に一番近い点
                val target = rm.getRailPos(split, Math.min(split, front + (speed * splitsPerMeter).toInt()))
                val frontOld = nearestOld(rm, split, front, target[1], target[0], speed)
                val frontNew = RailTransitionResolver.findNearestPointAround(rm, split, front, target[1], target[0], speed)
                frontNew shouldBe frontOld
                front = frontNew

                // 後台車: 先頭台車から車両長だけ離れた点
                val fpos = rm.getRailPos(split, front)
                val fp = doubleArrayOf(fpos[1], 64.0, fpos[0])
                val rearOld = rearSearchOld(rm, split, rear, speed, fp, trainLength * trainLength, 64.0)
                val rearNew = rearSearchNew(rm, split, rear, speed, fp, trainLength * trainLength, 64.0, buf)
                rearNew shouldBe rearOld
                rear = rearNew
            }
        }
    }


    /** 全点を順に調べる、基準の実装 */
    fun brute(rm: RailMap, split: Int, min: Int, max: Int, fx: Double, fy: Double, fz: Double, py: Double, targetSq: Double, def: Int): Int {
        var best = Double.MAX_VALUE
        var index = def
        for (i in min..max) {
            val p = rm.getRailPos(split, i)
            val dx = fx - p[1]
            val dy = fy - py
            val dz = fz - p[0]
            val value = Math.abs(dx * dx + dy * dy + dz * dz - targetSq)
            if (value < best) {
                best = value
                index = i
            }
        }
        return index
    }

    /** 急カーブ・ループ・折り返しなど、わざと意地の悪い形のレール */
    fun nastyRail(random: Random): RailMapBasic {
        val start = RailPosition(0, 64, 0, random.nextInt(8).toByte())
        val end = RailPosition(random.nextInt(60) - 30, 64, random.nextInt(60) - 30, random.nextInt(8).toByte())
        start.anchorLengthHorizontal = random.nextFloat() * 120.0f
        end.anchorLengthHorizontal = random.nextFloat() * 120.0f
        start.anchorYaw = random.nextFloat() * 360.0f - 180.0f
        end.anchorYaw = random.nextFloat() * 360.0f - 180.0f
        return RailMapBasic(start, end, RailMapBasic.fixRTMRailMapVersionCurrent)
    }

    test("adjacent points are never farther apart than getRailPosStep") {
        val random = Random(21)
        repeat(300) { n ->
            val rm = if (n % 2 == 0) curvedRail(random) else nastyRail(random)
            val maps = listOf<RailMap>(rm, RailMapSection(rm, rm.startRP, rm.endRP, 0.1, 0.9))
            for (map in maps) {
                val split = Math.max(1, (map.getLength() * (1 + random.nextInt(360))).toInt())
                val step = map.getRailPosStep(split)
                if (step.isNaN() || step.isInfinite()) continue
                var prev = map.getRailPos(split, 0)
                var worst = 0.0
                for (i in 1..Math.min(split, 20000)) {
                    val p = map.getRailPos(split, i)
                    worst = Math.max(worst, Math.hypot(p[0] - prev[0], p[1] - prev[1]))
                    prev = p
                }
                (worst <= step * 1.0000001) shouldBe true
            }
        }
    }

    test("pruned search returns exactly the brute-force index (random targets, nasty rails)") {
        val random = Random(22)
        var pruned = 0
        repeat(400) { n ->
            val rm = if (n % 3 == 0) curvedRail(random) else nastyRail(random)
            val maps = listOf<RailMap>(rm, RailMapSection(rm, rm.startRP, rm.endRP, 0.25, 0.8))
            for (map in maps) {
                val split = (map.getLength() * splitsPerMeter).toInt()
                if (split < 10) continue
                val buf = LinePoint()
                repeat(25) {
                    val a = random.nextInt(split + 1)
                    val b = random.nextInt(split + 1)
                    val min = Math.min(a, b)
                    val max = if (random.nextInt(4) == 0) Math.max(a, b) else Math.min(split, min + random.nextInt(3000))
                    // 目標点: レール上の点の近く、またはでたらめな場所
                    val near = map.getRailPos(split, random.nextInt(split + 1))
                    val fx = if (random.nextBoolean()) near[1] + (random.nextDouble() - 0.5) * 6 else (random.nextDouble() - 0.5) * 200
                    val fz = if (random.nextBoolean()) near[0] + (random.nextDouble() - 0.5) * 6 else (random.nextDouble() - 0.5) * 200
                    val fy = 64.0 + random.nextDouble() * 2
                    val py = 64.0 + random.nextDouble() * 2
                    val targetSq = when (random.nextInt(4)) {
                        0 -> 0.0
                        1 -> random.nextDouble() * 4.0
                        else -> Math.pow(random.nextDouble() * 25.0, 2.0)
                    }
                    val def = random.nextInt(5) - 2
                    val expected = brute(map, split, min, max, fx, fy, fz, py, targetSq, def)
                    var samples = 0
                    val actual = NearestPointSearch.search(
                        { index, out -> ++samples; map.getRailPos(split, index, out) },
                        min, max, fx, fy, fz, py, targetSq, def, map.getRailPosStep(split), buf
                    )
                    actual shouldBe expected
                    if (samples < max - min + 1) ++pruned
                }
            }
        }
        // 枝刈りが実際に働いていること
        (pruned > 1000) shouldBe true
    }

    test("getNearlestPoint of basic rails and sections equals the brute-force scan") {
        val random = Random(23)
        repeat(200) { n ->
            val rm = if (n % 2 == 0) curvedRail(random) else nastyRail(random)
            val section = RailMapSection(rm, rm.startRP, rm.endRP, 0.3, 0.9)
            val x = (random.nextDouble() - 0.5) * 150
            val z = (random.nextDouble() - 0.5) * 150
            val split = 128 + random.nextInt(5000)
            // ベジェ曲線のレールは 0 until split を調べ、該当なしは -1
            if (rm.lineHorizontal is BezierCurve) {
                var best = Double.MAX_VALUE
                var expected = -1
                for (i in 0 until split) {
                    val p = rm.getRailPos(split, i)
                    val d = (x - p[1]) * (x - p[1]) + (z - p[0]) * (z - p[0])
                    if (d < best) {
                        best = d
                        expected = i
                    }
                }
                rm.getNearlestPoint(split, x, z) shouldBe expected
            }
            section.getNearlestPoint(split, x, z) shouldBe brute(section, split, 0, split, x, 0.0, z, 0.0, 0.0, 0)
        }
    }

    test("benchmark: rear bogie search, old vs new") {
        val random = Random(13)
        val rails = List(20) { curvedRail(random) }
        val speed = 1.67f // 120km/h
        val fp = doubleArrayOf(30.0, 64.0, 30.0)
        val buf = LinePoint()
        var sink = 0L
        fun runOld(): Long {
            val t0 = System.nanoTime()
            for (rm in rails) {
                val split = (rm.getLength() * splitsPerMeter).toInt()
                var prev = 700
                while (prev < split - 700) {
                    sink += rearSearchOld(rm, split, prev, speed, fp, 196.0, 64.0)
                    prev += 600
                }
            }
            return System.nanoTime() - t0
        }

        fun runNew(): Long {
            val t0 = System.nanoTime()
            for (rm in rails) {
                val split = (rm.getLength() * splitsPerMeter).toInt()
                var prev = 700
                while (prev < split - 700) {
                    sink += rearSearchNew(rm, split, prev, speed, fp, 196.0, 64.0, buf)
                    prev += 600
                }
            }
            return System.nanoTime() - t0
        }
        var searches = 0
        for (rm in rails) {
            val split = (rm.getLength() * splitsPerMeter).toInt()
            var prev = 700
            while (prev < split - 700) {
                ++searches
                prev += 600
            }
        }
        println("[bench] rails: " + rails.joinToString { "%.1f".format(it.getLength()) } + " searches=$searches")
        repeat(30) { runOld(); runNew() } // JIT を温める
        var oldNs = Long.MAX_VALUE
        var newNs = Long.MAX_VALUE
        repeat(15) {
            oldNs = Math.min(oldNs, runOld())
            newNs = Math.min(newNs, runNew())
        }
        println("[bench] bogie search x$searches (120km/h): old=${oldNs / 1000}us new=${newNs / 1000}us " +
                "-> ${"%.2f".format(oldNs.toDouble() / newNs)}x, per search old=${oldNs / Math.max(1, searches)}ns new=${newNs / Math.max(1, searches)}ns (sink=$sink)")
    }
})

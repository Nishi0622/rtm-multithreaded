package jp.ngt.ngtlib.math

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.Random

/**
 * 配列を作らない経路 (LinePoint) が、従来の getPoint と1ビットも違わない値を返すこと。
 * 列車の位置はこの値で決まるので、近似ではなく完全一致を確かめる。
 */
class LinePointTest : FunSpec({
    fun randomCurve(random: Random): BezierCurve {
        fun v() = (random.nextDouble() - 0.5) * 400.0
        return BezierCurve(v(), v(), v(), v(), v(), v(), v(), v())
    }

    fun assertSame(line: ILine, ratio: Double, point: LinePoint) {
        val expected = line.getPoint(ratio)
        line.getPoint(ratio, point)
        point.x.toRawBits() shouldBe expected[0].toRawBits()
        point.y.toRawBits() shouldBe expected[1].toRawBits()
    }

    test("bezier: forward scan matches getPoint exactly") {
        val random = Random(1)
        repeat(200) {
            val curve = randomCurve(random)
            val split = (curve.length * 360.0).toInt().coerceAtLeast(1)
            val point = LinePoint()
            var index = 0
            while (index <= split) {
                assertSame(curve, index.toDouble() / split, point)
                index += 1 + random.nextInt(3)
            }
        }
    }

    test("bezier: backward scan and random jumps match getPoint exactly") {
        val random = Random(2)
        repeat(200) {
            val curve = randomCurve(random)
            val split = (curve.length * 360.0).toInt().coerceAtLeast(1)
            val point = LinePoint()
            for (index in split downTo 0 step 7) {
                assertSame(curve, index.toDouble() / split, point)
            }
            repeat(2000) {
                assertSame(curve, random.nextDouble() * 1.2 - 0.1, point)
            }
        }
    }

    test("bezier: a stale or broken cursor does not change the result") {
        val random = Random(3)
        repeat(100) {
            val curve = randomCurve(random)
            val point = LinePoint()
            repeat(500) {
                point.segment = random.nextInt(200000) - 100
                assertSame(curve, random.nextDouble(), point)
            }
        }
    }

    test("bezier: degenerate curves (zero length, straight, repeated points)") {
        val curves = listOf(
            BezierCurve(1.0, 2.0, 1.0, 2.0, 1.0, 2.0, 1.0, 2.0),
            BezierCurve(0.0, 0.0, 10.0, 0.0, 20.0, 0.0, 30.0, 0.0),
            BezierCurve(0.0, 0.0, 0.0, 0.0, 30.0, 5.0, 30.0, 5.0),
            BezierCurve(0.0, 0.0, 50.0, 50.0, -50.0, 50.0, 0.0, 0.0),
        )
        for (curve in curves) {
            val point = LinePoint()
            for (index in 0..5000) {
                assertSame(curve, index / 5000.0, point)
            }
        }
    }

    test("bezier: getNearlestPoint is unchanged") {
        val random = Random(4)
        repeat(100) {
            val curve = randomCurve(random)
            val split = 128 + random.nextInt(2000)
            val x = (random.nextDouble() - 0.5) * 400.0
            val y = (random.nextDouble() - 0.5) * 400.0
            var expected = -1
            var shortest = Double.MAX_VALUE
            for (index in 0 until split) {
                val p = curve.getPoint(split, index)
                val dx = x - p[0]
                val dy = y - p[1]
                val distance = dx * dx + dy * dy
                if (distance < shortest) {
                    shortest = distance
                    expected = index
                }
            }
            curve.getNearlestPoint(split, y, x) shouldBe expected
        }
    }

    test("straight line matches getPoint exactly") {
        val random = Random(5)
        repeat(200) {
            val line = StraightLine(
                random.nextDouble() * 100, random.nextDouble() * 100,
                random.nextDouble() * 100, random.nextDouble() * 100
            )
            val point = LinePoint()
            repeat(200) {
                assertSame(line, random.nextDouble() * 1.2 - 0.1, point)
            }
        }
    }
})

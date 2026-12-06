package jp.ngt.ngtlib.math

import kotlin.math.hypot
import kotlin.math.max

class CubicBezier2D(
    private val startX: Double, private val startY: Double,
    firstX: Double, firstY: Double, secondX: Double, secondY: Double,
    private val endX: Double, private val endY: Double,
) {
    private val first = BezierVector(firstX - startX, firstY - startY)
    private val middle = BezierVector(secondX - firstX, secondY - firstY)
    private val last = BezierVector(endX - secondX, endY - secondY)
    val controlPolygonLength: Double = first.length + middle.length + last.length
    val tangentScale: Double = 3.0 * max(first.length, max(middle.length, last.length))
    private val thirdDerivative = (last - middle * 2.0 + first) * 6.0

    // offsetAt を成分ごとに計算するための係数。式と演算の順序は offsetAt と同じ (結果を1ビットも変えない)
    private val first3X = first.x * 3.0
    private val first3Y = first.y * 3.0
    private val middle3X = (middle.x - first.x) * 3.0
    private val middle3Y = (middle.y - first.y) * 3.0
    private val thirdX = thirdDerivative.x
    private val thirdY = thirdDerivative.y

    fun pointAt(parameter: Double): DoubleArray {
        val t = parameter.coerceIn(0.0, 1.0)
        if (t == 0.0) return doubleArrayOf(startX, startY)
        if (t == 1.0) return doubleArrayOf(endX, endY)
        val offset = offsetAt(t)
        return doubleArrayOf(startX + offset.x, startY + offset.y)
    }

    /**
     * [pointAt] と同じ値を、配列やオブジェクトを作らずに out へ入れる。
     */
    fun pointAt(parameter: Double, out: LinePoint) {
        val t = parameter.coerceIn(0.0, 1.0)
        if (t == 0.0) {
            out.x = startX
            out.y = startY
        } else if (t == 1.0) {
            out.x = endX
            out.y = endY
        } else {
            val t6 = t / 6.0
            out.x = startX + (first3X + (middle3X + thirdX * t6) * t) * t
            out.y = startY + (first3Y + (middle3Y + thirdY * t6) * t) * t
        }
    }

    /** 2階微分の大きさの上限 */
    val secondDerivativeMax: Double = 6.0 * max((middle - first).length, (last - middle).length)

    /** 媒介変数tでの接線ベクトル(1階微分)の大きさ */
    fun tangentLengthAt(t: Double): Double = tangentAt(t).length

    internal fun offsetAt(t: Double): BezierVector =
        (first * 3.0 + ((middle - first) * 3.0 + thirdDerivative * (t / 6.0)) * t) * t

    internal fun tangentAt(t: Double): BezierVector {
        val u = 1.0 - t
        return (first * (u * u) + middle * (2.0 * t * u) + last * (t * t)) * 3.0
    }

    internal fun meanTangent(from: Double, to: Double): BezierVector {
        val width = to - from
        return tangentAt((from + to) * 0.5) + thirdDerivative * (width * width / 24.0)
    }
}

internal data class BezierVector(val x: Double, val y: Double) {
    val length: Double get() = hypot(x, y)
    operator fun plus(other: BezierVector) = BezierVector(x + other.x, y + other.y)
    operator fun minus(other: BezierVector) = BezierVector(x - other.x, y - other.y)
    operator fun times(scale: Double) = BezierVector(x * scale, y * scale)
}

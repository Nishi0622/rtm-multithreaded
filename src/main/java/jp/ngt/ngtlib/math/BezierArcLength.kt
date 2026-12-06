package jp.ngt.ngtlib.math

import kotlin.math.ceil
import kotlin.math.max

class BezierArcLength(private val curve: CubicBezier2D, samplesPerUnit: Int) {
    private val distances: DoubleArray
    val length: Double

    init {
        val segments = max(16, ceil(curve.controlPolygonLength * samplesPerUnit).toInt())
        distances = DoubleArray(segments + 1)
        var previous = curve.offsetAt(0.0)
        for (index in 1..segments) {
            val parameter = index.toDouble() / segments
            val point = curve.offsetAt(parameter)
            distances[index] = distances[index - 1] + (point - previous).length
            previous = point
        }
        length = distances.last()
    }

    fun parameterAt(ratio: Double): Double {
        if (ratio <= 0.0) return 0.0
        if (ratio >= 1.0) return 1.0
        if (length == 0.0) return ratio
        val distance = ratio * length
        if (distance >= length) return 1.0
        var lower = 0
        var upper = distances.lastIndex
        while (upper - lower > 1) {
            val middle = (lower + upper) ushr 1
            if (distances[middle] <= distance) lower = middle else upper = middle
        }
        val weight = (distance - distances[lower]) / (distances[upper] - distances[lower])
        return (lower + weight) / distances.lastIndex
    }

    /**
     * [parameterAt] と同じ値を返す。前回見つけた区間 (cursor.segment) の近くから探すので、
     * 同じ曲線を少しずつずらして調べるときは二分探索をしない。
     */
    fun parameterAt(ratio: Double, cursor: LinePoint): Double {
        if (ratio <= 0.0) return 0.0
        if (ratio >= 1.0) return 1.0
        if (length == 0.0) return ratio
        val distance = ratio * length
        if (distance >= length) return 1.0
        val last = distances.lastIndex
        // 求めるのは distances[lower] <= distance < distances[lower + 1] となる lower (1つに決まる)
        var lower = cursor.segment
        var steps = 0
        if (lower < 0 || lower >= last) {
            steps = MAX_WALK
        } else if (distances[lower] <= distance) {
            while (distances[lower + 1] <= distance && steps < MAX_WALK) {
                ++lower
                ++steps
            }
        } else {
            do {
                --lower
                ++steps
            } while (distances[lower] > distance && steps < MAX_WALK)
        }
        if (steps >= MAX_WALK) {
            lower = 0
            var upper = last
            while (upper - lower > 1) {
                val middle = (lower + upper) ushr 1
                if (distances[middle] <= distance) lower = middle else upper = middle
            }
        }
        cursor.segment = lower
        val weight = (distance - distances[lower]) / (distances[lower + 1] - distances[lower])
        return (lower + weight) / last
    }

    /**
     * 割合(0.0～1.0)を1動かしたときに点が動く距離の上限。求められない曲線では無限大。<br>
     * 表の区間kの中では、点の速さ = |B'(t)| / (区間数 × 区間kの長さ) × 全長。
     * |B'(t)| は区間の始点の値 + (2階微分の上限 × 区間の幅) を超えない。
     */
    val maxPointSpeed: Double by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val segments = distances.lastIndex
        val secondDerivativeMax = curve.secondDerivativeMax
        var max = 0.0
        for (index in 0 until segments) {
            val chord = distances[index + 1] - distances[index]
            if (!(chord > 0.0)) {
                max = Double.POSITIVE_INFINITY
                break
            }
            val tangent = curve.tangentLengthAt(index.toDouble() / segments) + secondDerivativeMax / segments
            val speed = tangent / (segments * chord)
            if (speed > max) max = speed
        }
        if (max.isNaN()) Double.POSITIVE_INFINITY else max * length
    }

    private companion object {
        /** 前回の区間からこれ以上離れていたら二分探索に切り替える */
        const val MAX_WALK = 8
    }
}

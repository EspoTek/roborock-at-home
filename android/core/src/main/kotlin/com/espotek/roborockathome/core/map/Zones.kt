package com.espotek.roborockathome.core.map

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// The page's zones: a loop drawn on the plan, as the rectangles a robot can clean. A Roborock robot
// cleans rectangles only, ZONE_MAX at most in one job. The floor inside the loop (rooms and floor in
// no room, not walls or space the robot never drove) is covered by up to ZONE_MAX bands, all across
// the plan or all down it, whichever covers less floor in all. Each band is the narrowest rectangle
// holding the loop's floor in its rows (or columns). A further band is used only when it saves at
// least ZONE_SPLIT_PX pixels of floor, so a wobbly loop is not cut into slivers the robot would
// criss-cross between. Ported from the page's `zoneMask`, `zoneBands` and `fitZones`, ties included,
// and checked against its answers by the golden tests.

/** The most rectangles one zone job takes. */
const val ZONE_MAX = 5

// 400 pixels is 1 m².
internal const val ZONE_SPLIT_PX = 400

/**
 * A rectangle of the plan in map pixels, edges between pixels: it holds pixels x0 until x1 and y0
 * until y1, as `clean_zones` takes it.
 */
data class ZoneRect(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

private fun cleanable(v: Int) = v == 2 || v >= ROOM_CLASS

/**
 * 1 for each pixel of [plan] whose centre is inside [loop] (even-odd, the loop closed from its last
 * point to its first) and that is floor. [loop] is flat: x0, y0, x1, y1, ... in map pixels.
 */
internal fun zoneMask(plan: FloorPlan, loop: DoubleArray): ByteArray {
    require(loop.size % 2 == 0) { "A loop is x, y pairs, but it has ${loop.size} numbers" }
    val w = plan.width
    val h = plan.height
    val mask = ByteArray(w * h)
    val n = loop.size / 2
    if (n < 3) return mask
    val xs = DoubleArray(n)
    for (j in 0 until h) {
        val yc = j + .5
        var count = 0
        for (k in 0 until n) {
            val ax = loop[2 * k]
            val ay = loop[2 * k + 1]
            val bx = loop[(2 * k + 2) % (2 * n)]
            val by = loop[(2 * k + 3) % (2 * n)]
            if ((ay <= yc) != (by <= yc)) xs[count++] = ax + (yc - ay) * (bx - ax) / (by - ay)
        }
        xs.sort(0, count)
        var k = 0
        while (k + 1 < count) {
            // Pixels whose centre x + 0.5 lies in [xs[k], xs[k + 1]).
            val i0 = max(0.0, ceil(xs[k] - .5))
            val i1 = min(w.toDouble(), ceil(xs[k + 1] - .5))
            var i = i0
            while (i < i1) {
                val o = j * w + i.toInt()
                if (cleanable(plan.classAt(o))) mask[o] = 1
                i++
            }
            k += 2
        }
    }
    return mask
}

/** Bands for a loop, and what they cost: the floor they cover plus ZONE_SPLIT_PX for each. */
internal class Bands(val rects: List<ZoneRect>, val cost: Double)

/**
 * Bands across the rows of a [w] x [h] [mask], top to bottom. [floor] counts floor:
 * `floor[y * (w + 1) + x]` is the floor in [0, x) x [0, y).
 */
internal fun zoneBands(mask: ByteArray, w: Int, h: Int, floor: IntArray): Bands {
    val lo = IntArray(h) { -1 }
    val hi = IntArray(h) { -1 }
    var j0 = -1
    var j1 = -1
    for (j in 0 until h) for (i in 0 until w) {
        if (mask[j * w + i].toInt() != 0) {
            if (lo[j] < 0) lo[j] = i
            hi[j] = i
            if (j0 < 0) j0 = j
            j1 = j
        }
    }
    if (j0 < 0) return Bands(emptyList(), 0.0)
    val n = j1 - j0 + 1
    val stride = w + 1
    val k = ZONE_MAX
    fun floorIn(x0: Int, y0: Int, x1: Int, y1: Int) =
        floor[y1 * stride + x1] - floor[y0 * stride + x1] - floor[y1 * stride + x0] + floor[y0 * stride + x0]
    // f[b][i]: the least floor covering the loop's floor in the first i rows (from j0) with b bands;
    // from[b][i]: where the last band starts, or -1 when row i - 1 is skipped (it has no loop floor).
    val f = Array(k + 1) { DoubleArray(n + 1) { Double.POSITIVE_INFINITY } }
    val from = Array(k + 1) { IntArray(n + 1) }
    f[0][0] = 0.0
    for (i in 1..n) {
        val last = j0 + i - 1
        if (lo[last] < 0) {
            for (b in 0..k) {
                f[b][i] = f[b][i - 1]
                from[b][i] = -1
            }
            continue
        }
        // A band runs from a row with loop floor to this one.
        var a = w
        var z = -1
        for (j in i - 1 downTo 0) {
            val row = j0 + j
            if (lo[row] < 0) continue
            a = min(a, lo[row])
            z = max(z, hi[row])
            val c = floorIn(a, row, z + 1, last + 1)
            for (b in 1..k) {
                if (f[b - 1][j] + c < f[b][i]) {
                    f[b][i] = f[b - 1][j] + c
                    from[b][i] = j
                }
            }
        }
    }
    var best = 1
    for (b in 2..k) if (f[b][n] + ZONE_SPLIT_PX * b < f[best][n] + ZONE_SPLIT_PX * best) best = b
    val rects = ArrayList<ZoneRect>()
    var b = best
    var i = n
    while (i > 0) {
        val j = from[b][i]
        if (j < 0) {
            i--
            continue
        }
        var a = w
        var z = -1
        for (r in j0 + j until j0 + i) {
            if (lo[r] >= 0) {
                a = min(a, lo[r])
                z = max(z, hi[r])
            }
        }
        rects.add(ZoneRect(a, j0 + j, z + 1, j0 + i))
        i = j
        b--
    }
    return Bands(rects.reversed(), f[best][n] + ZONE_SPLIT_PX * best)
}

/**
 * The zones for [loop] drawn on [plan]: at most [ZONE_MAX] rectangles in map pixels, empty when
 * there is no floor inside the loop. [loop] is flat: x0, y0, x1, y1, ... in map pixels.
 */
fun fitZones(plan: FloorPlan, loop: DoubleArray): List<ZoneRect> {
    val (across, down) = bandsBothWays(plan, zoneMask(plan, loop))
    return if (down.rects.isNotEmpty() && down.cost < across.cost) {
        down.rects.map { ZoneRect(it.y0, it.x0, it.y1, it.x1) }
    } else {
        across.rects
    }
}

/**
 * The bands across [plan]'s rows for [mask], and the bands down its columns, these still with x and
 * y swapped: what [fitZones] chooses between.
 */
internal fun bandsBothWays(plan: FloorPlan, mask: ByteArray): Pair<Bands, Bands> {
    val w = plan.width
    val h = plan.height
    val sw = w + 1
    val sh = h + 1
    val floor = IntArray(sw * sh)
    val floorT = IntArray(sh * sw)
    val maskT = ByteArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val v = if (cleanable(plan.classAt(y * w + x))) 1 else 0
        floor[(y + 1) * sw + x + 1] = v + floor[y * sw + x + 1] + floor[(y + 1) * sw + x] - floor[y * sw + x]
        floorT[(x + 1) * sh + y + 1] = v + floorT[x * sh + y + 1] + floorT[(x + 1) * sh + y] - floorT[x * sh + y]
        maskT[x * h + y] = mask[y * w + x]
    }
    return zoneBands(mask, w, h, floor) to zoneBands(maskT, h, w, floorT)
}

/*
 * Copyright 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:Suppress("NOTHING_TO_INLINE", "KotlinRedundantDiagnosticSuppress")

package androidx.compose.ui.graphics

import androidx.annotation.RestrictTo
import androidx.collection.FloatFloatPair
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// All geometry arithmetic is performed in Double, including coordinate subtraction.
// No coordinate-sized epsilon or approximate cube root is used for winding.
private const val Roundoff = 8.881784197001252e-16 // 4 * 2^-52

internal inline fun Double.closeTo(b: Double): Boolean = abs(this - b) < 1e-7
internal inline fun Float.closeTo(b: Float): Boolean = abs(this - b) < 1.05e-6f

// Bernstein evaluation. Translate before evaluating when comparing with a query point.
private fun bernstein(p: DoubleArray, t: Double, weight: Double = 1.0): Double {
    if (t == 0.0) return p[0]
    if (t == 1.0) return p[p.lastIndex]
    val s = 1.0 - t
    return when (p.size) {
        2 -> s * p[0] + t * p[1]
        3 -> {
            val a = s * s
            val b = 2.0 * weight * s * t
            val c = t * t
            (a * p[0] + b * p[1] + c * p[2]) / (a + b + c)
        }
        4 -> s * (s * (s * p[0] + t * p[1]) + t * (s * p[1] + t * p[2])) +
            t * (s * (s * p[1] + t * p[2]) + t * (s * p[2] + t * p[3]))
        else -> p[0]
    }
}

private fun quadraticRoots(a: Double, b: Double, c: Double): DoubleArray {
    // Scale coefficients before computing the discriminant. The q formulation avoids
    // cancellation for a small root. Do not classify nonzero coefficients as zero by epsilon.
    val scale = max(abs(a), max(abs(b), abs(c)))
    if (scale == 0.0 || !scale.isFinite()) return doubleArrayOf()
    val aa = a / scale
    val bb = b / scale
    val cc = c / scale
    if (aa == 0.0) return if (bb == 0.0) doubleArrayOf() else doubleArrayOf(-cc / bb)
    val d = bb * bb - 4.0 * aa * cc
    if (d < 0.0) return doubleArrayOf()
    if (d == 0.0) return doubleArrayOf(-bb / (2.0 * aa))
    val q = -0.5 * (bb + if (bb >= 0.0) sqrt(d) else -sqrt(d))
    val r0 = q / aa
    val r1 = cc / q
    return if (r0 <= r1) doubleArrayOf(r0, r1) else doubleArrayOf(r1, r0)
}

// Roots of a quadratic in the Bernstein basis, NOT power-basis coefficients.
private fun bernsteinQuadraticRoots(a: Double, b: Double, c: Double): DoubleArray {
    val d0 = b - a
    val d1 = c - b
    return quadraticRoots(d1 - d0, 2.0 * d0, a)
}

private fun extrema(p: DoubleArray, weight: Double): DoubleArray {
    val roots = when (p.size) {
        3 -> {
            // Derivative numerator of a rational quadratic, in Bernstein form.
            // For w == 1 this also handles an ordinary quadratic.
            val d0 = p[1] - p[0]
            val d1 = p[2] - p[1]
            bernsteinQuadraticRoots(weight * d0, (d0 + d1) * 0.5, weight * d1)
        }
        4 -> bernsteinQuadraticRoots(p[1] - p[0], p[2] - p[1], p[3] - p[2])
        else -> doubleArrayOf()
    }
    return roots.filter { it.isFinite() && it > 0.0 && it < 1.0 }.distinct().toDoubleArray()
}

private fun breaks(p: DoubleArray, weight: Double): DoubleArray {
    val e = extrema(p, weight)
    return DoubleArray(e.size + 2) { i -> when (i) { 0 -> 0.0; e.size + 1 -> 1.0; else -> e[i - 1] } }
}

// Isolate a root on a monotonic interval. Stop only when no representable midpoint
// remains, or when the evaluated residual is zero. No approximate t clamping.
private fun isolate(p: DoubleArray, weight: Double, start: Double, end: Double): Double {
    var lo = start
    var hi = end
    val flo = bernstein(p, lo, weight)
    val fhi = bernstein(p, hi, weight)
    if (flo == 0.0) return lo
    if (fhi == 0.0) return hi
    if ((flo < 0.0) == (fhi < 0.0)) return Double.NaN
    repeat(384) {
        val mid = lo + (hi - lo) * 0.5
        if (mid == lo || mid == hi) {
            return if (abs(bernstein(p, lo, weight)) <= abs(bernstein(p, hi, weight))) lo else hi
        }
        val f = bernstein(p, mid, weight)
        if (f == 0.0) return mid
        if ((f < 0.0) == (flo < 0.0)) lo = mid else hi = mid
    }
    return lo + (hi - lo) * 0.5
}

private fun axis(segment: PathSegment, offset: Int): DoubleArray =
    DoubleArray(segment.points.size / 2) { segment.points[it * 2 + offset].toDouble() }

private fun weight(segment: PathSegment): Double =
    if (segment.type == PathSegment.Type.Conic) segment.weight.toDouble() else 1.0

private fun shifted(p: DoubleArray, value: Double): DoubleArray =
    DoubleArray(p.size) { p[it] - value }

private fun firstRoot(p: DoubleArray, weight: Double = 1.0): Float {
    if (p.size < 2 || !p.all { it.isFinite() } || !weight.isFinite() || weight < 0.0) return Float.NaN
    if (p.all { it == 0.0 }) return 0f
    val ts = breaks(p, weight)
    for (i in 0 until ts.lastIndex) {
        val t = isolate(p, weight, ts[i], ts[i + 1])
        if (!t.isNaN()) return t.toFloat()
        // A repeated root can coincide with a numerically evaluated extremum.
        val e = ts[i + 1]
        if (e < 1.0 && nearZero(p, e, weight, bernstein(p, e, weight))) return e.toFloat()
    }
    return Float.NaN
}

// A floating-point evaluation error estimate, NOT a fixed geometric hit radius.
// Scale by the weighted magnitude of the actual terms, rather than absolute world coordinates.
private fun nearZero(p: DoubleArray, t: Double, w: Double, value: Double): Boolean {
    if (value == 0.0) return true
    if (t == 0.0 || t == 1.0) return false
    val s = 1.0 - t
    val magnitude = when (p.size) {
        2 -> s * abs(p[0]) + t * abs(p[1])
        3 -> {
            val a = s * s; val b = 2.0 * w * s * t; val c = t * t
            (a * abs(p[0]) + b * abs(p[1]) + c * abs(p[2])) / (a + b + c)
        }
        4 -> s * s * s * abs(p[0]) + 3.0 * s * s * t * abs(p[1]) +
            3.0 * s * t * t * abs(p[2]) + t * t * t * abs(p[3])
        else -> abs(p[0])
    }
    return abs(value) <= Roundoff * magnitude
}

@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun evaluateY(segment: PathSegment, t: Float): Float {
    if (segment.points.isEmpty()) return Float.NaN
    return bernstein(axis(segment, 1), t.toDouble(), weight(segment)).toFloat()
}

/** Evaluates a cubic from 0 to 1 with the specified inner control coordinates. */
@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun evaluateCubic(p1: Float, p2: Float, t: Float): Float {
    val u = t.toDouble()
    val s = 1.0 - u
    return (3.0 * s * s * u * p1 + 3.0 * s * u * u * p2 + u * u * u).toFloat()
}

@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun findFirstRoot(segment: PathSegment, fraction: Float): Float =
    firstRoot(shifted(axis(segment, 0), fraction.toDouble()), weight(segment))

@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun findFirstCubicRoot(p0: Float, p1: Float, p2: Float, p3: Float): Float =
    firstRoot(doubleArrayOf(p0.toDouble(), p1.toDouble(), p2.toDouble(), p3.toDouble()))

private fun bounds(p: DoubleArray, w: Double, roots: FloatArray, index: Int): FloatFloatPair {
    if (p.isEmpty()) return FloatFloatPair(Float.NaN, Float.NaN)
    var low = min(p.first(), p.last())
    var high = max(p.first(), p.last())
    val es = extrema(p, w)
    for (i in es.indices) {
        roots[index + i] = es[i].toFloat()
        val v = bernstein(p, es[i], w)
        low = min(low, v)
        high = max(high, v)
    }
    return FloatFloatPair(low.toFloat(), high.toFloat())
}

@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun computeHorizontalBounds(segment: PathSegment, roots: FloatArray, index: Int = 0): FloatFloatPair =
    bounds(axis(segment, 0), weight(segment), roots, index)

internal fun computeVerticalBounds(segment: PathSegment, roots: FloatArray, index: Int = 0): FloatFloatPair =
    bounds(axis(segment, 1), weight(segment), roots, index)

@Suppress("BanRestrictTo")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP_PREFIX)
public fun computeCubicVerticalBounds(p0y: Float, p1y: Float, p2y: Float, p3y: Float, roots: FloatArray, index: Int = 0): FloatFloatPair =
    bounds(doubleArrayOf(p0y.toDouble(), p1y.toDouble(), p2y.toDouble(), p3y.toDouble()), 1.0, roots, index)

internal const val OnPathBoundary = Int.MIN_VALUE

/** Cached curve data. A positive-weight rational quadratic lies in its control hull. */
internal class HitCurve(segment: PathSegment) {
    private val px = axis(segment, 0)
    private val py = axis(segment, 1)
    private val w = weight(segment)
    val valid = px.all { it.isFinite() } && py.all { it.isFinite() } && w.isFinite() && w >= 0.0
    val minY = py.minOrNull()!!.toFloat()
    val maxY = py.maxOrNull()!!.toFloat()
    private val ts = if (valid) breaks(py, w) else doubleArrayOf(0.0, 1.0)
    // Reuse query-relative scratch storage: PathHitTester is not thread-safe.
    private val qpx = DoubleArray(px.size)
    private val qpy = DoubleArray(py.size)
    private val minX = px.minOrNull()!!
    private val maxX = px.maxOrNull()!!
    private val horizontal = py.all { it == py[0] }
    private val xExtrema = if (valid && horizontal) extrema(px, w) else doubleArrayOf()

    fun winding(x: Double, y: Double): Int {
        if (!valid || y < minY || y > maxY) return 0
        // Line orientation via cross product; no division or root solve.
        if (px.size == 2) {
            val dx = px[1] - px[0]; val dy = py[1] - py[0]
            val qx = x - px[0]; val qy = y - py[0]
            val cross = dx * qy - dy * qx
            if (cross == 0.0 && x >= minX && x <= maxX) return OnPathBoundary
            if (y < minY || y >= maxY || dy == 0.0) return 0
            return if (dy > 0.0 && cross < 0.0) 1 else if (dy < 0.0 && cross > 0.0) -1 else 0
        }
        if (x < minX) return 0
        if (horizontal) {
            if (y != py[0] || x > maxX) return 0
            for (i in px.indices) qpx[i] = px[i] - x
            val localX = qpx
            var lo = min(localX.first(), localX.last())
            var hi = max(localX.first(), localX.last())
            for (t in xExtrema) {
                val v = bernstein(localX, t, w)
                if (nearZero(localX, t, w, v)) return OnPathBoundary
                lo = min(lo, v); hi = max(hi, v)
            }
            return if (lo <= 0.0 && hi >= 0.0) OnPathBoundary else 0
        }
        // Compare query-relative values at the SAME parameter endpoints used by the
        // solver. This avoids inconsistent half-open decisions near rounded extrema.
        val needX = x <= maxX
        for (i in py.indices) qpy[i] = py[i] - y
        if (needX) for (i in px.indices) qpx[i] = px[i] - x
        var result = 0
        var a = bernstein(qpy, ts[0], w)
        if (needX && nearZero(qpy, ts[0], w, a) &&
            nearZero(qpx, ts[0], w, bernstein(qpx, ts[0], w))) return OnPathBoundary
        for (i in 0 until ts.lastIndex) {
            val b = bernstein(qpy, ts[i + 1], w)
            if (needX && nearZero(qpy, ts[i + 1], w, b) &&
                nearZero(qpx, ts[i + 1], w, bernstein(qpx, ts[i + 1], w))) return OnPathBoundary
            // Half-open interval [minY, maxY): tangencies cancel, shared endpoints
            // are counted once, and horizontal pieces contribute no winding.
            if (min(a, b) <= 0.0 && max(a, b) > 0.0) {
                val direction = if (b > a) 1 else -1
                if (!needX) {
                    result += direction
                } else {
                    val t = isolate(qpy, w, ts[i], ts[i + 1])
                    if (!t.isNaN()) {
                        val vx = bernstein(qpx, t, w)
                        if (nearZero(qpx, t, w, vx)) return OnPathBoundary
                        if (vx < 0.0) result += direction
                    }
                }
            }
            a = b
        }
        return result
    }
}

// Retain the internal helper signatures for existing callers/tests. Boundary is reported
// separately by HitCurve; these legacy winding-only functions return zero on the boundary.
private fun legacyWinding(type: PathSegment.Type, points: FloatArray, count: Int, x: Float, y: Float): Int {
    if (points.size < count) return 0
    val value = HitCurve(PathSegment(type, points.copyOf(count), 0f)).winding(x.toDouble(), y.toDouble())
    return if (value == OnPathBoundary) 0 else value
}
internal fun lineWinding(points: FloatArray, x: Float, y: Float): Int =
    legacyWinding(PathSegment.Type.Line, points, 4, x, y)
@Suppress("UNUSED_PARAMETER")
internal fun quadraticWinding(points: FloatArray, x: Float, y: Float, tmpQuadratics: FloatArray, tmpRoots: FloatArray): Int =
    legacyWinding(PathSegment.Type.Quadratic, points, 6, x, y)
@Suppress("UNUSED_PARAMETER")
internal fun cubicWinding(points: FloatArray, x: Float, y: Float, tmpCubics: FloatArray, tmpRoots: FloatArray): Int =
    legacyWinding(PathSegment.Type.Cubic, points, 8, x, y)

/** Signed area contribution of a cubic segment. */
internal fun cubicArea(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float): Float {
    val a = x0.toDouble(); val b = y0.toDouble(); val c = x1.toDouble(); val d = y1.toDouble()
    val e = x2.toDouble(); val f = y2.toDouble(); val g = x3.toDouble(); val h = y3.toDouble()
    return (((h-b)*(c+e)-(g-a)*(d+f)+d*(a-e)-c*(b-f)+h*(e+a/3.0)-g*(f+b/3.0))*3.0/20.0).toFloat()
}

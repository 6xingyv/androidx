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

package androidx.compose.ui.graphics

import androidx.annotation.FloatRange
import androidx.compose.ui.geometry.Offset

/**
 * Creates a hit tester for the filled path. Call [PathHitTester.updatePath] after mutation.
 * Conics are evaluated directly; [tolerance] is retained for source and binary compatibility.
 */
public fun PathHitTester(path: Path, @FloatRange(from = 0.0) tolerance: Float = 0.5f): PathHitTester =
    PathHitTester().apply { updatePath(path, tolerance) }

/**
 * Cached point containment for a filled path, with implicit contour closing and both fill rules.
 * A point on a path segment is considered contained, including horizontal edges. As with Path,
 * input coordinates are Float; geometric calculations use Double. Not safe for concurrent use.
 */
public class PathHitTester {
    private val intervals = IntervalTree<HitCurve>()
    private var fillType = PathFillType.NonZero
    private var valid = true

    /** Rebuilds cached geometry. The tolerance parameter no longer controls conic approximation. */
    public fun updatePath(path: Path, @FloatRange(from = 0.0) tolerance: Float = 0.5f) {
        require(tolerance >= 0f)
        intervals.clear()
        fillType = path.fillType
        valid = true
        var active = false
        var startX = 0f; var startY = 0f
        var endX = 0f; var endY = 0f
        fun add(segment: PathSegment) {
            val curve = HitCurve(segment)
            if (!curve.valid) { valid = false; return }
            // Control hull bounds are conservative even when extrema are rounded.
            intervals.addInterval(curve.minY, curve.maxY, curve)
        }
        fun closeContour() {
            if (active && (endX != startX || endY != startY)) {
                add(PathSegment(PathSegment.Type.Line, floatArrayOf(endX, endY, startX, startY), 0f))
            }
            active = false
        }
        for (segment in path.iterator(PathIterator.ConicEvaluation.AsConic, tolerance)) {
            val p = segment.points
            when (segment.type) {
                PathSegment.Type.Move -> {
                    closeContour()
                    startX = p[0]; startY = p[1]; endX = startX; endY = startY
                    active = true
                }
                PathSegment.Type.Line, PathSegment.Type.Quadratic, PathSegment.Type.Cubic, PathSegment.Type.Conic -> {
                    if (!active) { startX = p[0]; startY = p[1]; active = true }
                    add(segment)
                    endX = p[p.size - 2]; endY = p[p.size - 1]
                }
                PathSegment.Type.Close -> closeContour()
                PathSegment.Type.Done -> break
            }
        }
        closeContour()
    }

    /** Returns true for filled interior or segment boundary. */
    public operator fun contains(position: Offset): Boolean {
        if (!valid || !position.x.isFinite() || !position.y.isFinite()) return false
        var winding = 0L
        var boundary = false
        intervals.forEach(position.y) { interval ->
            if (!boundary) {
                val value = interval.data!!.winding(position.x.toDouble(), position.y.toDouble())
                if (value == OnPathBoundary) boundary = true else winding += value
            }
        }
        return boundary || if (fillType == PathFillType.EvenOdd) (winding and 1L) != 0L else winding != 0L
    }
}

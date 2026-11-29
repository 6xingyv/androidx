/*
 * Copyright 2021 The Android Open Source Project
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

package androidx.compose.ui.platform

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathHitTester
import androidx.compose.ui.graphics.PathFillType

/** Tests a point against the actual outline, without PathOps or a touch rectangle. */
@Suppress("UNUSED_PARAMETER")
internal fun isInOutline(
    outline: Outline,
    x: Float,
    y: Float,
    tmpTouchPointPath: Path? = null,
    tmpOpPath: Path? = null,
): Boolean = containsOutline(outline, x, y, null)

/**
 * One cache per layer, used on the UI thread. Outlines are snapshots: callers must invalidate
 * after mutating an already-published Path, or publish a fresh Outline.Generic.
 */
internal class OutlineHitTestCache {
    private var cachedOutline: Outline? = null
    private var cachedFillType: PathFillType? = null
    private var tester: PathHitTester? = null

    fun clear() {
        cachedOutline = null
        cachedFillType = null
        tester = null
    }

    fun contains(outline: Outline, x: Float, y: Float): Boolean =
        containsOutline(outline, x, y, this)

    internal fun containsPath(outline: Outline, x: Float, y: Float): Boolean {
        val fillType = (outline as? Outline.Generic)?.path?.fillType
        // Generic has identity semantics, whereas Rounded is structurally immutable.
        if (cachedOutline != outline || cachedFillType != fillType || tester == null) {
            val path = when (outline) {
                is Outline.Generic -> outline.path
                is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
                is Outline.Rectangle -> error("Rectangle does not need a path hit tester")
            }
            val newTester = PathHitTester(path)
            cachedOutline = outline
            cachedFillType = fillType
            tester = newTester
        }
        return Offset(x, y) in checkNotNull(tester)
    }
}

private fun containsOutline(
    outline: Outline,
    x: Float,
    y: Float,
    cache: OutlineHitTestCache?,
): Boolean {
    if (!x.isFinite() || !y.isFinite()) return false
    return when (outline) {
        is Outline.Rectangle -> {
            cache?.clear()
            with(outline.rect) { left <= x && x < right && top <= y && y < bottom }
        }
        is Outline.Rounded -> {
            val r = outline.roundRect
            if (r.cornersFit()) {
                cache?.clear()
                isInRoundedRect(r, x, y)
            } else {
                if (x < r.left || x >= r.right || y < r.top || y >= r.bottom) false
                else containsPathOutline(outline, x, y, cache)
            }
        }
        is Outline.Generic -> containsPathOutline(outline, x, y, cache)
    }
}

private fun containsPathOutline(
    outline: Outline,
    x: Float,
    y: Float,
    cache: OutlineHitTestCache?,
): Boolean = (cache ?: OutlineHitTestCache()).containsPath(outline, x, y)

private fun isInRoundedRect(r: RoundRect, x: Float, y: Float): Boolean {
    if (x < r.left || x >= r.right || y < r.top || y >= r.bottom) return false
    val px = x.toDouble(); val py = y.toDouble()
    val l = r.left.toDouble(); val t = r.top.toDouble()
    val rr = r.right.toDouble(); val b = r.bottom.toDouble()
    val tl = r.topLeftCornerRadius; val tr = r.topRightCornerRadius
    val bl = r.bottomLeftCornerRadius; val br = r.bottomRightCornerRadius
    return when {
        px < l + tl.x && py < t + tl.y -> inEllipse(px, py, tl, l + tl.x, t + tl.y)
        px > rr - tr.x && py < t + tr.y -> inEllipse(px, py, tr, rr - tr.x, t + tr.y)
        px < l + bl.x && py > b - bl.y -> inEllipse(px, py, bl, l + bl.x, b - bl.y)
        px > rr - br.x && py > b - br.y -> inEllipse(px, py, br, rr - br.x, b - br.y)
        else -> true
    }
}

private fun RoundRect.cornersFit(): Boolean {
    val w = right.toDouble() - left; val h = bottom.toDouble() - top
    return topLeftCornerRadius.x.toDouble() + topRightCornerRadius.x <= w &&
        bottomLeftCornerRadius.x.toDouble() + bottomRightCornerRadius.x <= w &&
        topLeftCornerRadius.y.toDouble() + bottomLeftCornerRadius.y <= h &&
        topRightCornerRadius.y.toDouble() + bottomRightCornerRadius.y <= h
}

private fun inEllipse(x: Double, y: Double, radius: CornerRadius, cx: Double, cy: Double): Boolean {
    if (radius.x <= 0f || radius.y <= 0f) return true
    val dx = (x - cx) / radius.x
    val dy = (y - cy) / radius.y
    return dx * dx + dy * dy <= 1.0
}

/*
 * Copyright 2026 The Android Open Source Project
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

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as PlatformCanvas
import android.graphics.Paint
import android.graphics.Path as PlatformPath
import android.graphics.PathIterator
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Trace
import androidx.annotation.RequiresApi
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Clips large curved rectangles with a small alpha mask for their four corners. */
@RequiresApi(35)
internal object LargeOutlineClip {
    private data class Mask(
        val generation: Int,
        val bounds: RectF,
        val corners: BitmapShader,
        val edges: RectF,
        val cut: RectF,
    )

    private class Geometry {
        val edges = RectF(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        val cut =
            RectF(
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                Float.POSITIVE_INFINITY,
                Float.POSITIVE_INFINITY,
            )
    }

    private val masks = ThreadLocal.withInitial { WeakHashMap<PlatformPath, Mask>() }
    private val shaders = ThreadLocal.withInitial { RuntimeShader(ClipShader) }

    fun apply(canvas: PlatformCanvas, path: PlatformPath): Boolean {
        val cache = masks.get()!!
        val mask =
            cache[path]?.takeIf { it.generation == path.generationId }
                ?: createMask(path)?.also { cache[path] = it }
                ?: return false
        // Keep the bounds of the clip tight even though Canvas treats a shader as unbounded.
        val shader = shaders.get()!!
        shader.setInputShader("corners", mask.corners)
        shader.setFloatUniform(
            "bounds",
            mask.bounds.left,
            mask.bounds.top,
            mask.bounds.right,
            mask.bounds.bottom,
        )
        shader.setFloatUniform(
            "edges",
            mask.edges.left,
            mask.edges.top,
            mask.edges.right,
            mask.edges.bottom,
        )
        shader.setFloatUniform("cut", mask.cut.left, mask.cut.top, mask.cut.right, mask.cut.bottom)
        canvas.clipRect(mask.bounds)
        canvas.clipShader(shader)
        return true
    }

    private fun createMask(path: PlatformPath): Mask? {
        val bounds = RectF()
        @Suppress("DEPRECATION") path.computeBounds(bounds, true)
        if (
            bounds.width() !in 512f..8192f ||
                bounds.height() !in 512f..8192f ||
                path.isInverseFillType
        )
            return null
        val geometry = findGeometry(path, bounds) ?: return null

        val left = floor(bounds.left).toInt() - 1
        val right = ceil(bounds.right).toInt() + 1
        val top = floor(bounds.top).toInt() - 1
        val bottom = ceil(bounds.bottom).toInt() + 1
        val leftEnd = ceil(geometry.cut.left).toInt() + 1
        val topEnd = ceil(geometry.cut.top).toInt() + 1
        val rightStart = floor(geometry.cut.right).toInt() - 1
        val bottomStart = floor(geometry.cut.bottom).toInt() - 1
        if (leftEnd >= rightStart || topEnd >= bottomStart) return null
        val leftWidth = leftEnd - left
        val topHeight = topEnd - top
        val width = leftWidth + right - rightStart
        val height = topHeight + bottom - bottomStart
        if (width.toLong() * height > 262144) return null

        val tracing = Trace.isEnabled()
        if (tracing) Trace.beginSection("Compose.OutlineClip.Corners ${width}x$height")
        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
            val maskCanvas = PlatformCanvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun corner(
                x: Int,
                y: Int,
                destLeft: Int,
                destTop: Int,
                destRight: Int,
                destBottom: Int,
            ) {
                maskCanvas.save()
                maskCanvas.clipRect(destLeft, destTop, destRight, destBottom)
                maskCanvas.translate((destLeft - x).toFloat(), (destTop - y).toFloat())
                maskCanvas.drawPath(path, paint)
                maskCanvas.restore()
            }
            corner(left, top, 0, 0, leftWidth, topHeight)
            corner(rightStart, top, leftWidth, 0, width, topHeight)
            corner(left, bottomStart, 0, topHeight, leftWidth, height)
            corner(rightStart, bottomStart, leftWidth, topHeight, width, height)

            Mask(
                path.generationId,
                RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()),
                BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP),
                geometry.edges,
                RectF(
                    leftEnd.toFloat(),
                    topEnd.toFloat(),
                    rightStart.toFloat(),
                    bottomStart.toFloat(),
                ),
            )
        } finally {
            if (tracing) Trace.endSection()
        }
    }

    private fun findGeometry(path: PlatformPath, bounds: RectF): Geometry? {
        val geometry = Geometry()
        val edges = geometry.edges
        val cut = geometry.cut
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        val iterator = path.pathIterator
        val points = FloatArray(8)
        var startX = 0f
        var startY = 0f
        var endX = 0f
        var endY = 0f
        var contour = false
        var closed = false
        var curved = false

        // Accept one closed contour with four straight sides. The convexity classifier is
        // sensitive to rounding at smooth joins, so prove that all remaining segments are
        // confined to a corner using their control points.
        while (iterator.hasNext()) {
            if (closed) return null
            val verb = iterator.next(points, 0)
            val count =
                when (verb) {
                    PathIterator.VERB_MOVE -> {
                        if (contour) return null
                        contour = true
                        startX = points[0]
                        startY = points[1]
                        endX = startX
                        endY = startY
                        continue
                    }
                    PathIterator.VERB_CLOSE -> {
                        closed = true
                        if (endX == startX && endY == startY) continue
                        points[0] = endX
                        points[1] = endY
                        points[2] = startX
                        points[3] = startY
                        2
                    }
                    PathIterator.VERB_LINE -> 2
                    PathIterator.VERB_QUAD,
                    PathIterator.VERB_CONIC -> 3
                    PathIterator.VERB_CUBIC -> {
                        curved = true
                        4
                    }
                    else -> return null
                }
            endX = points[(count - 1) * 2]
            endY = points[(count - 1) * 2 + 1]
            var minX = points[0]
            var maxX = minX
            var minY = points[1]
            var maxY = minY
            for (i in 1 until count) {
                minX = minOf(minX, points[i * 2])
                maxX = maxOf(maxX, points[i * 2])
                minY = minOf(minY, points[i * 2 + 1])
                maxY = maxOf(maxY, points[i * 2 + 1])
            }
            when {
                count == 2 && minX == maxX && minY < centerY && maxY > centerY -> {
                    if (abs(minX - bounds.left) <= 0.5f && edges.left.isNaN()) edges.left = minX
                    else if (abs(minX - bounds.right) <= 0.5f && edges.right.isNaN())
                        edges.right = minX
                    else return null
                }
                count == 2 && minY == maxY && minX < centerX && maxX > centerX -> {
                    if (abs(minY - bounds.top) <= 0.5f && edges.top.isNaN()) edges.top = minY
                    else if (abs(minY - bounds.bottom) <= 0.5f && edges.bottom.isNaN())
                        edges.bottom = minY
                    else return null
                }
                else -> {
                    if (maxX <= centerX) cut.left = maxOf(cut.left, maxX)
                    else if (minX >= centerX) cut.right = minOf(cut.right, minX) else return null
                    if (maxY <= centerY) cut.top = maxOf(cut.top, maxY)
                    else if (minY >= centerY) cut.bottom = minOf(cut.bottom, minY) else return null
                }
            }
        }
        // Capsule's G2 outline returns to the move point with a line but has no CLOSE verb.
        if (
            !curved ||
                (!closed && (endX != startX || endY != startY)) ||
                !edges.left.isFinite() ||
                !edges.top.isFinite() ||
                !edges.right.isFinite() ||
                !edges.bottom.isFinite() ||
                !cut.left.isFinite() ||
                !cut.top.isFinite() ||
                !cut.right.isFinite() ||
                !cut.bottom.isFinite()
        )
            return null
        return geometry
    }

    private const val ClipShader =
        """
        uniform shader corners;
        uniform float4 bounds;
        uniform float4 edges;
        uniform float4 cut;

        half4 main(float2 p) {
            if ((p.x < cut.x || p.x >= cut.z) && (p.y < cut.y || p.y >= cut.w)) {
                float2 a = p - bounds.xy;
                if (p.x >= cut.z) a.x -= cut.z - cut.x;
                if (p.y >= cut.w) a.y -= cut.w - cut.y;
                return corners.eval(a);
            }
            float2 a = min(p - edges.xy, edges.zw - p);
            float edge = min(a.x, a.y);
            return half4(clamp(edge + 0.5, 0.0, 1.0));
        }
    """
}

package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Fractions for one ring. Completed rings keep their full loop and continue with a brighter second lap. */
internal data class RingProgress(val primaryFraction: Float, val overFraction: Float)

internal data class RingOffset(val dx: Float, val dy: Float)

internal data class RingLayoutSpec(
    val center: Float,
    val stroke: Float,
    val inset: Float,
    val spacing: Float,
    val outerRadius: Float,
    val middleRadius: Float,
    val innerRadius: Float,
)

/** Pure JVM-testable geometry for Activity Rings layout, progress, and clockwise tangent shadow. */
internal object RingGeometry {
    internal const val MIN_OVERLAY = 0.34
    internal const val MAX_OVERLAY = 0.48
    internal const val OVERLAY_GROWTH_PER_LAP = 0.14
    internal const val SHADOW_OFFSET_FACTOR = 0.14f
    internal const val SHADOW_BLUR_FACTOR = 0.22f
    internal const val MIN_BLUR_RADIUS_PX = 0.5f

    fun progress(value: Number?, goal: Number?, paused: Boolean): RingProgress? {
        if (paused) return null
        val current = value?.toDouble() ?: return null
        val target = goal?.toDouble() ?: return null
        if (!current.isFinite() || !target.isFinite() || current <= 0.0 || target <= 0.0) {
            return null
        }
        val ratio = current / target
        if (!ratio.isFinite() || ratio <= 0.0) return null
        if (ratio < 1.0) {
            return RingProgress(primaryFraction = ratio.toFloat(), overFraction = 0f)
        }
        val overlay = min(
            MAX_OVERLAY,
            MIN_OVERLAY + (ratio - 1.0).coerceAtLeast(0.0) * OVERLAY_GROWTH_PER_LAP,
        )
        return RingProgress(primaryFraction = 1f, overFraction = overlay.toFloat())
    }

    fun computeRingSpec(sizeDp: Int, bitmapPx: Int): RingLayoutSpec {
        val safeDp = sizeDp.coerceAtLeast(1)
        val safePx = bitmapPx.coerceAtLeast(1)
        val unit = safePx / safeDp.toFloat()
        val center = safePx / 2f
        val stroke = safeDp * 0.12f * unit
        val inset = safeDp * 0.012f * unit
        val spacing = stroke + safeDp * 0.022f * unit
        val outerRadius = center - inset - stroke / 2f
        return RingLayoutSpec(
            center = center,
            stroke = stroke,
            inset = inset,
            spacing = spacing,
            outerRadius = outerRadius,
            middleRadius = outerRadius - spacing,
            innerRadius = outerRadius - 2f * spacing,
        )
    }

    /**
     * Offset along the clockwise forward unit tangent `(-sin(θ), +cos(θ))` in
     * Canvas coordinates (`+x` right, `+y` down), where `-90°` is 12 o'clock.
     */
    fun computeShadowOffset(endAngleDeg: Float, stroke: Float): RingOffset {
        val radians = Math.toRadians(endAngleDeg.toDouble())
        val distance = stroke * SHADOW_OFFSET_FACTOR
        return RingOffset(
            dx = (-sin(radians) * distance).toFloat(),
            dy = (cos(radians) * distance).toFloat(),
        )
    }

    fun computeBlurRadius(stroke: Float): Float =
        (stroke * SHADOW_BLUR_FACTOR).coerceAtLeast(MIN_BLUR_RADIUS_PX)

    fun bitmapPxFor(sizeDp: Int, density: Float, maxPx: Int = ActivityRingsWidgetRenderer.MAX_BITMAP_PX): Int {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val desiredPx = ceil(sizeDp * safeDensity).toInt().coerceAtLeast(1)
        return desiredPx.coerceAtMost(maxPx)
    }
}

/** Draws the three Activity rings into a transparent ARGB_8888 bitmap with uninterrupted tracks. */
internal object ActivityRingsWidgetRenderer {
    const val STANDARD_SIZE_DP = 110
    const val MEDIUM_SIZE_DP = 84
    const val COMPACT_SIZE_DP = 74
    const val MAX_BITMAP_PX = 336
    private const val START_ANGLE = -90f
    private const val FULL_SWEEP = 360f
    private const val OVERLAP_FADE_FRACTION = 0.08f

    fun bitmapPxFor(sizeDp: Int, density: Float): Int =
        RingGeometry.bitmapPxFor(sizeDp, density, MAX_BITMAP_PX)

    fun render(
        context: Context,
        snapshot: ActivityRingsSnapshot?,
        sizeDp: Int,
        targetPx: Int = bitmapPxFor(sizeDp, context.resources.displayMetrics.density),
    ): Bitmap {
        val px = targetPx.coerceIn(1, MAX_BITMAP_PX)
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val spec = RingGeometry.computeRingSpec(sizeDp, px)
        val center = spec.center
        val stroke = spec.stroke

        val cardColor = context.getColor(R.color.activity_widget_background)
        val moveColor = context.getColor(R.color.activity_widget_move)
        val exerciseColor = context.getColor(R.color.activity_widget_exercise)
        val standColor = context.getColor(R.color.activity_widget_stand)

        val rings = listOf(
            RingSpec(
                radius = spec.outerRadius,
                color = moveColor,
                progress = RingGeometry.progress(
                    snapshot?.activeEnergyKcal,
                    snapshot?.activeEnergyGoalKcal,
                    snapshot?.ringsPaused == true,
                ),
            ),
            RingSpec(
                radius = spec.middleRadius,
                color = exerciseColor,
                progress = RingGeometry.progress(
                    snapshot?.exerciseMinutes,
                    snapshot?.exerciseGoalMinutes,
                    snapshot?.ringsPaused == true,
                ),
            ),
            RingSpec(
                radius = spec.innerRadius,
                color = standColor,
                progress = RingGeometry.progress(
                    snapshot?.standHours,
                    snapshot?.standHourGoal,
                    snapshot?.ringsPaused == true,
                ),
            ),
        )

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        val continuationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            // Starts flush at 12 o'clock so the brighter arc reads as a continuation
            // of the completed ring; the rounded end cap is drawn separately.
            strokeCap = Paint.Cap.BUTT
        }
        val endCapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val overlapShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(185, 0, 0, 0)
            maskFilter = BlurMaskFilter(
                RingGeometry.computeBlurRadius(stroke),
                BlurMaskFilter.Blur.NORMAL,
            )
        }

        for (ring in rings) {
            if (ring.radius <= stroke / 2f) continue
            trackPaint.color = blend(cardColor, ring.color, 0.25f)
            canvas.drawArc(ring.rect(center), START_ANGLE, FULL_SWEEP, false, trackPaint)
            val progress = ring.progress ?: continue
            if (progress.primaryFraction > 0f) {
                fillPaint.color = ring.color
                canvas.drawArc(
                    ring.rect(center),
                    START_ANGLE,
                    FULL_SWEEP * progress.primaryFraction,
                    false,
                    fillPaint,
                )
            }
            if (progress.overFraction > 0f) {
                val overlapSweep = FULL_SWEEP * progress.overFraction
                val highlight = blend(ring.color, Color.WHITE, 0.55f)
                val endAngle = START_ANGLE + overlapSweep
                val endRadians = Math.toRadians(endAngle.toDouble())
                val endX = center + ring.radius * cos(endRadians).toFloat()
                val endY = center + ring.radius * sin(endRadians).toFloat()
                val shadowOffset = RingGeometry.computeShadowOffset(endAngle, stroke)

                // Shadow along the clockwise forward tangent clipped to the ring band
                // so the brighter arc reads as a lifted continuation.
                val shadowStart = overlapSweep * 0.35f
                canvas.save()
                canvas.clipPath(ring.bandPath(center, stroke))
                canvas.save()
                canvas.translate(shadowOffset.dx, shadowOffset.dy)
                canvas.drawArc(
                    ring.rect(center),
                    START_ANGLE + shadowStart,
                    overlapSweep - shadowStart,
                    false,
                    overlapShadowPaint,
                )
                canvas.restore()
                canvas.restore()

                val fade = SweepGradient(
                    center,
                    center,
                    intArrayOf(ring.color, highlight, highlight),
                    floatArrayOf(0f, OVERLAP_FADE_FRACTION, 1f),
                ).apply {
                    // SweepGradient starts at 3 o'clock; rotate it to 12 o'clock.
                    val matrix = Matrix()
                    matrix.setRotate(START_ANGLE, center, center)
                    setLocalMatrix(matrix)
                }
                continuationPaint.shader = fade
                canvas.drawArc(
                    ring.rect(center),
                    START_ANGLE,
                    overlapSweep,
                    false,
                    continuationPaint,
                )
                continuationPaint.shader = null
                endCapPaint.color = highlight
                canvas.drawCircle(endX, endY, stroke / 2f, endCapPaint)
            }
        }

        return bitmap
    }

    private data class RingSpec(
        val radius: Float,
        val color: Int,
        val progress: RingProgress?,
    ) {
        fun rect(center: Float): RectF =
            RectF(center - radius, center - radius, center + radius, center + radius)

        fun bandPath(center: Float, stroke: Float): Path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(center, center, radius + stroke / 2f, Path.Direction.CW)
            addCircle(center, center, radius - stroke / 2f, Path.Direction.CW)
        }
    }

    private fun blend(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val inv = 1f - f
        return Color.rgb(
            (Color.red(from) * inv + Color.red(to) * f).roundToInt(),
            (Color.green(from) * inv + Color.green(to) * f).roundToInt(),
            (Color.blue(from) * inv + Color.blue(to) * f).roundToInt(),
        )
    }
}

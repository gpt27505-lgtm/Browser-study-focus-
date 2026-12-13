package com.focuslock.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import kotlin.math.ceil

data class ChartBarItem(
    val label: String,
    val studyMs: Long,
    val geminiMs: Long
) {
    val totalMs: Long
        get() = studyMs + geminiMs
}

/**
 * Lightweight, zero-dependency Canvas stacked bar chart showing StudyParcham (cyan)
 * and Gemini/Google (purple) screen time across Daily, Weekly, Monthly, or Yearly buckets.
 */
class StudyBarChartView(context: Context) : View(context) {

    private var items: List<ChartBarItem> = emptyList()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }

    private val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = sp(10.5f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val valueLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = sp(9.5f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val xLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = sp(10f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val studyBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }

    private val geminiBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A78BFA")
        style = Paint.Style.FILL
    }

    private val emptyTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E293B")
        style = Paint.Style.FILL
    }

    private val rect = RectF()

    fun setData(newItems: List<ChartBarItem>) {
        items = newItems
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val leftPad = dp(42f)
        val rightPad = dp(10f)
        val topPad = dp(20f)
        val bottomPad = dp(28f)

        val chartW = (w - leftPad - rightPad).coerceAtLeast(1f)
        val chartH = (h - topPad - bottomPad).coerceAtLeast(1f)
        val baselineY = topPad + chartH

        if (items.isEmpty()) {
            axisLabelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("No study data recorded yet", w / 2f, h / 2f, axisLabelPaint)
            return
        }

        val rawMaxMs = items.maxOfOrNull { it.totalMs } ?: 0L
        val maxScaleMs = computeNiceScaleMs(rawMaxMs)

        // Draw 4 horizontal grid lines (0%, 33%, 66%, 100%)
        axisLabelPaint.textAlign = Paint.Align.RIGHT
        val gridSteps = 3
        for (step in 0..gridSteps) {
            val fraction = step.toFloat() / gridSteps.toFloat()
            val y = baselineY - chartH * fraction
            canvas.drawLine(leftPad, y, w - rightPad, y, gridPaint)

            val labelMs = (maxScaleMs * fraction).toLong()
            val yText = if (step == 0) "0m" else StudyHistoryManager.formatShortHours(labelMs)
            canvas.drawText(yText, leftPad - dp(6f), y + dp(3.5f), axisLabelPaint)
        }

        val count = items.size
        val slotW = chartW / count.toFloat()
        val barW = (slotW * 0.56f).coerceIn(dp(6f), dp(34f))
        val corner = dp(4f)
        val labelStep = if (count > 10) 2 else 1

        for (i in items.indices) {
            val item = items[i]
            val centerX = leftPad + slotW * (i + 0.5f)
            val barLeft = centerX - barW / 2f
            val barRight = centerX + barW / 2f

            // Subtle background track for zero-activity slots
            rect.set(barLeft, baselineY - dp(3f), barRight, baselineY)
            canvas.drawRoundRect(rect, dp(2f), dp(2f), emptyTrackPaint)

            val totalRatio = (item.totalMs.toFloat() / maxScaleMs.toFloat()).coerceIn(0f, 1f)
            val totalHeight = chartH * totalRatio

            if (item.totalMs > 0L && totalHeight > 0f) {
                val visibleTotalH = totalHeight.coerceAtLeast(dp(3f))
                val studyRatio = item.studyMs.toFloat() / item.totalMs.toFloat()
                val studyH = visibleTotalH * studyRatio
                val geminiH = visibleTotalH - studyH

                // Bottom segment: StudyParcham Lock (cyan)
                if (item.studyMs > 0L) {
                    val studyTop = baselineY - studyH
                    rect.set(barLeft, studyTop, barRight, baselineY)
                    canvas.drawRoundRect(rect, corner, corner, studyBarPaint)
                }

                // Top segment: Gemini / Google (purple)
                if (item.geminiMs > 0L) {
                    val topY = baselineY - visibleTotalH
                    val bottomY = (baselineY - studyH).coerceAtLeast(topY + dp(2f))
                    rect.set(barLeft, topY, barRight, bottomY)
                    canvas.drawRoundRect(rect, corner, corner, geminiBarPaint)
                }

                // Value label above bar if space allows
                if (count <= 14) {
                    val topLabel = StudyHistoryManager.formatShortHours(item.totalMs)
                    if (topLabel.isNotEmpty() && (count <= 8 || i % 2 == 0 || item.totalMs == rawMaxMs)) {
                        val labelY = (baselineY - visibleTotalH - dp(5f)).coerceAtLeast(dp(11f))
                        canvas.drawText(topLabel, centerX, labelY, valueLabelPaint)
                    }
                }
            }

            // X-axis label
            if (i % labelStep == 0 || i == count - 1) {
                canvas.drawText(item.label, centerX, baselineY + dp(16f), xLabelPaint)
            }
        }
    }

    private fun computeNiceScaleMs(maxMs: Long): Long {
        if (maxMs <= 0L) return 60L * 60_000L // Default 1h ceiling when empty
        val minutes = maxMs / 60_000.0
        return when {
            minutes <= 30.0 -> 30L * 60_000L
            minutes <= 60.0 -> 60L * 60_000L
            minutes <= 120.0 -> 120L * 60_000L
            minutes <= 240.0 -> 240L * 60_000L
            minutes <= 480.0 -> 480L * 60_000L
            minutes <= 720.0 -> 720L * 60_000L
            else -> {
                val hours = ceil(minutes / 60.0)
                val step = when {
                    hours <= 24.0 -> 3.0
                    hours <= 100.0 -> 15.0
                    hours <= 300.0 -> 50.0
                    else -> 100.0
                }
                (ceil(hours / step) * step).toLong() * 3_600_000L
            }
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}

package dev.badalab.yeonfeel.settings

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.style.ReplacementSpan
import kotlin.math.ceil

/** 제목 옆에 붙이는 작은 태그. 둥근 배경 위에 글자를 작게 그리고, 줄 높이는 바꾸지 않는다. */
internal class TagSpan(
    private val textColor: Int,
    private val backgroundColor: Int,
    density: Float,
) : ReplacementSpan() {
    private val marginStart = 8 * density
    private val padH = 8 * density
    private val padV = 3 * density
    private val radius = 6 * density
    private val rect = RectF()
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun tagPaint(paint: Paint) = Paint(paint).apply {
        textSize = paint.textSize * TEXT_SCALE
        isFakeBoldText = false
        typeface = android.graphics.Typeface.DEFAULT
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        // 줄 높이는 제목 글자를 따르므로 fm은 손대지 않는다.
        fm?.let { paint.getFontMetricsInt(it) }
        return ceil(marginStart + padH * 2 + tagPaint(paint).measureText(text, start, end)).toInt()
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val tag = tagPaint(paint).apply { color = textColor }
        val main = paint.fontMetrics
        val small = tag.fontMetrics
        // 태그를 제목 글자의 세로 가운데에 맞춘다.
        val centerY = y + (main.ascent + main.descent) / 2
        val halfHeight = (small.descent - small.ascent) / 2 + padV
        val left = x + marginStart
        rect.set(left, centerY - halfHeight, left + padH * 2 + tag.measureText(text, start, end), centerY + halfHeight)
        background.color = backgroundColor
        canvas.drawRoundRect(rect, radius, radius, background)
        canvas.drawText(text, start, end, left + padH, centerY - (small.ascent + small.descent) / 2, tag)
    }

    private companion object {
        const val TEXT_SCALE = 0.7f
    }
}

package com.example.textureoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View

/** Прозрачный слой поверх экрана: рамки и названия. Без анимаций, рисуется ровно то, что пришло. */
class OverlayView(context: Context) : View(context) {
    @Volatile
    private var dets: List<Det> = emptyList()

    @Volatile
    private var mapW = 1

    @Volatile
    private var mapH = 1

    @Volatile
    private var info = ""

    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val fillPaint = Paint().apply { style = Paint.Style.FILL }
    private val textPaint = Paint().apply {
        color = Color.BLACK
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
    }
    private val colors = IntArray(150) {
        Color.HSVToColor(floatArrayOf(((it * 47) % 360).toFloat(), 0.75f, 1f))
    }

    fun update(d: List<Det>, w: Int, h: Int, text: String) {
        dets = d
        mapW = w
        mapH = h
        info = text
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val sx = width / mapW.toFloat()
        val sy = height / mapH.toFloat()
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val pad = 6f

        for (d in dets) {
            val color = colors[d.cls.coerceIn(0, colors.size - 1)]
            val l = d.left * sx
            val t = d.top * sy
            val r = d.right * sx
            val b = d.bottom * sy
            boxPaint.color = color
            canvas.drawRect(l, t, r, b, boxPaint)

            val label = Labels.name(d.cls)
            val tw = textPaint.measureText(label) + pad * 2
            val th = textHeight + pad
            val ty = if (t - th >= 0f) t - th else t
            fillPaint.color = color
            fillPaint.alpha = 215
            canvas.drawRect(l, ty, l + tw, ty + th, fillPaint)
            canvas.drawText(label, l + pad, ty + pad / 2 - fm.ascent, textPaint)
        }

        val text = info
        if (text.isNotEmpty()) {
            val tw = textPaint.measureText(text) + pad * 2
            fillPaint.color = Color.BLACK
            fillPaint.alpha = 160
            canvas.drawRect(0f, 0f, tw, textHeight + pad, fillPaint)
            textPaint.color = Color.WHITE
            canvas.drawText(text, pad, pad / 2 - fm.ascent, textPaint)
            textPaint.color = Color.BLACK
        }
    }
}

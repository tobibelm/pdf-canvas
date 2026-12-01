package de.belm.pdfcanvas

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Reiht Kinder nebeneinander und bricht in die nächste Zeile um, wenn der Platz endet –
 * statt einer Leiste, die man seitlich schieben muss. Jede Zeile ist so hoch wie ihr höchstes Kind (mittig ausgerichtet).
 */
class FlowLayout(ctx: Context, private val vGap: Int = 0) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec).let { if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else it }
        var x = 0; var y = 0; var lineH = 0; var widest = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val lp = c.layoutParams as? MarginLayoutParams
            val w = c.measuredWidth + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
            val h = c.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            if (x > 0 && x + w > maxW) { y += lineH + vGap; x = 0; lineH = 0 }
            x += w; lineH = maxOf(lineH, h); widest = maxOf(widest, x)
        }
        val totalH = y + lineH
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) maxW else minOf(widest, maxW)
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(totalH, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l
        var x = 0; var y = 0
        var i = 0
        while (i < childCount) {
            // eine Zeile sammeln, dann mittig ausrichten
            val line = ArrayList<View>(); var lw = 0; var lh = 0
            while (i < childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) { i++; continue }
                val lp = c.layoutParams as? MarginLayoutParams
                val w = c.measuredWidth + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
                if (line.isNotEmpty() && lw + w > maxW) break
                line.add(c); lw += w; lh = maxOf(lh, c.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)); i++
            }
            x = 0
            for (c in line) {
                val lp = c.layoutParams as? MarginLayoutParams
                val left = x + (lp?.leftMargin ?: 0)
                val top = y + (lh - c.measuredHeight) / 2
                c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
                x = left + c.measuredWidth + (lp?.rightMargin ?: 0)
            }
            y += lh + vGap
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = MarginLayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
}

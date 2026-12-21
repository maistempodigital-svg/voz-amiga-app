package digital.maistempo.olharfala

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View

/** Painel grande (esquerda ou direita) com as letras e a barra de "segurar o olhar". */
class PanelView(ctx: Context) : View(ctx) {
    var text: String = ""
        set(v) { field = v; cacheKey = ""; invalidate() }
    var progress: Float = 0f
        set(v) { field = v; invalidate() }
    var highlight: Boolean = false
        set(v) { field = v; invalidate() }
    var dim: Boolean = false
        set(v) { field = v; invalidate() }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
    }
    private var layoutCache: StaticLayout? = null
    private var cacheKey = ""

    private fun buildLayout(w: Int, h: Int): StaticLayout? {
        val key = "$text|$w|$h"
        if (key == cacheKey) return layoutCache
        if (w <= 0 || h <= 0) return null
        var size = h * 0.42f
        var lay: StaticLayout
        while (true) {
            tp.textSize = size
            lay = StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.05f)
                .build()
            if ((lay.height <= h && widestWordFits(w)) || size < 20f) break
            size *= 0.9f
        }
        layoutCache = lay
        cacheKey = key
        return lay
    }

    private fun widestWordFits(w: Int): Boolean =
        text.split(" ").all { tp.measureText(it) <= w }

    override fun onDraw(c: Canvas) {
        val pad = 8f * resources.displayMetrics.density
        val r = RectF(pad, pad, width - pad, height - pad)
        val rad = 22f * resources.displayMetrics.density
        bg.color = when {
            highlight -> Color.parseColor("#F59E0B")
            dim -> Color.parseColor("#1F2937")
            else -> Color.parseColor("#1E3A8A")
        }
        c.drawRoundRect(r, rad, rad, bg)
        if (progress > 0f) {
            fill.color = Color.argb(170, 34, 197, 94)
            val top = r.bottom - r.height() * progress.coerceIn(0f, 1f)
            c.save()
            c.clipRect(r.left, top, r.right, r.bottom)
            c.drawRoundRect(r, rad, rad, fill)
            c.restore()
        }
        val inner = (16 * resources.displayMetrics.density).toInt()
        val lay = buildLayout((r.width() - 2 * inner).toInt(), (r.height() - 2 * inner).toInt()) ?: return
        c.save()
        c.translate(r.left + inner, r.top + (r.height() - lay.height) / 2f)
        lay.draw(c)
        c.restore()
    }
}

/** Barrinha que mostra para onde o olho está indo (-1 = esquerda, +1 = direita). */
class GazeBar(ctx: Context) : View(ctx) {
    var value: Float = 0f
        set(v) { field = v; invalidate() }
    var threshold: Float = 0.5f
    var active: Boolean = false
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cy = height / 2f
        val left = 20 * d
        val right = width - 20 * d
        val mid = (left + right) / 2f
        val half = (right - left) / 2f
        p.color = Color.parseColor("#374151")
        p.strokeWidth = 6 * d
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(left, cy, right, cy, p)
        p.color = Color.parseColor("#F59E0B")
        p.strokeWidth = 2 * d
        c.drawLine(mid - half * threshold, cy - 12 * d, mid - half * threshold, cy + 12 * d, p)
        c.drawLine(mid + half * threshold, cy - 12 * d, mid + half * threshold, cy + 12 * d, p)
        p.color = Color.parseColor("#9CA3AF")
        c.drawLine(mid, cy - 8 * d, mid, cy + 8 * d, p)
        p.color = if (active) Color.parseColor("#22C55E") else Color.parseColor("#6B7280")
        val x = mid + half * value.coerceIn(-1f, 1f)
        c.drawCircle(x, cy, 11 * d, p)
    }
}

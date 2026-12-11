package br.com.rimonier.monitorbateria

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Gráfico em degraus: o nível vale até o próximo registro (não há interpolação entre medições).
 * Verde = histórico do sistema, azul = coleta do app, faixa vermelha = período sem dados.
 */
class Graph(
    c: Context, private val all: List<Sample>, private val from: Long, private val to: Long,
    private val now: Long, private val ticks: List<Pair<Long, String>>
) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        draw0(canvas, width.toFloat(), height.toFloat(), resources.displayMetrics.scaledDensity)
    }

    fun draw0(canvas: Canvas, w: Float, h: Float, d: Float) {
        val left = 38f * d
        val right = w - 10f * d
        val top = 12f * d
        val bottom = h - 26f * d
        if (bottom <= top || right <= left || to <= from) return
        fun xOf(t: Long) = left + (right - left) * (t - from).toFloat() / (to - from).toFloat()
        fun yOf(l: Int) = bottom - (bottom - top) * l / 100f
        p.textSize = 11f * d
        p.strokeWidth = 1f
        p.textAlign = Paint.Align.LEFT
        for (v in 0..100 step 25) {
            val y = yOf(v)
            p.color = 0xff3a444e.toInt(); canvas.drawLine(left, y, right, y, p)
            p.color = 0xff8a97a5.toInt(); canvas.drawText("$v%", 2f * d, y + 4f * d, p)
        }
        p.textAlign = Paint.Align.CENTER
        for ((t, label) in ticks) {
            val x = xOf(t)
            if (x < left - 1 || x > right + 1) continue
            p.color = 0xff2a333b.toInt(); canvas.drawLine(x, top, x, bottom, p)
            p.color = 0xff8a97a5.toInt()
            val lo = left + 14f * d
            val hi = right - 14f * d
            canvas.drawText(label, if (hi > lo) x.coerceIn(lo, hi) else x, bottom + 18f * d, p)
        }
        val visible = all.filter { it.time >= from - 7 * DAY }
        val segs = Metrics.segs(visible)
        canvas.save()
        canvas.clipRect(left, top - 2f * d, right, bottom + 2f * d)
        p.strokeWidth = 3f * d
        for (s in segs) {
            if (s.b.time < from) continue
            if (s.a.time > to) break
            val xa = xOf(s.a.time); val xb = xOf(s.b.time)
            if (s.gap) {
                p.style = Paint.Style.FILL; p.color = 0x44ff6b6b
                canvas.drawRect(xa, top, xb, bottom, p)
                continue
            }
            p.color = if (s.b.src == SRC_NATIVE) 0xff4ade80.toInt() else 0xff60a5fa.toInt()
            canvas.drawLine(xa, yOf(s.a.level), xb, yOf(s.a.level), p)
            canvas.drawLine(xb, yOf(s.a.level), xb, yOf(s.b.level), p)
        }
        val last = visible.lastOrNull()
        if (last != null && last.time < to) {
            val end = minOf(now, to)
            if (end > last.time) {
                val xa = xOf(last.time); val xb = xOf(end)
                if (end - last.time <= 50 * MINUTE) {
                    p.color = if (last.src == SRC_NATIVE) 0xff4ade80.toInt() else 0xff60a5fa.toInt()
                    canvas.drawLine(xa, yOf(last.level), xb, yOf(last.level), p)
                } else {
                    p.style = Paint.Style.FILL; p.color = 0x44ff6b6b
                    canvas.drawRect(xa, top, xb, bottom, p)
                }
            }
        }
        val inRange = visible.lastOrNull { it.time in from until to }
        if (inRange != null) {
            p.style = Paint.Style.FILL
            p.color = 0xffffffff.toInt()
            canvas.drawCircle(xOf(inRange.time), yOf(inRange.level), 4f * d, p)
        }
        canvas.restore()
        if (visible.none { it.time in from until to }) {
            p.color = 0xff8a97a5.toInt(); p.textSize = 14f * d
            canvas.drawText("Sem dados neste período", (left + right) / 2, (top + bottom) / 2, p)
        }
    }
}

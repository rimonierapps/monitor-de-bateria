package br.com.rimonier.monitorbateria

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Cálculos puros (sem Android), para poderem ser testados no computador. */
object Metrics {
    class Seg(val a: Sample, val b: Sample, val gap: Boolean) {
        val ms: Long get() = b.time - a.time
        val discharge: Boolean get() = !gap && !a.plugged && !b.plugged
    }

    /** Entre dois registros do histórico nativo o nível só muda quando há evento, então o limite é largo. */
    fun gapLimit(a: Sample, b: Sample): Long =
        if (a.src == SRC_NATIVE && b.src == SRC_NATIVE) 6 * HOUR else 50 * MINUTE

    fun segs(s: List<Sample>): List<Seg> = s.zipWithNext { a, b -> Seg(a, b, b.time - a.time > gapLimit(a, b)) }

    class Summary(
        val n: Int, val first: Int?, val last: Int?, val used: Int, val charged: Int,
        val dischargeH: Double, val rate: Double?, val coverage: Double, val gaps: Int
    )

    fun summarize(all: List<Sample>, from: Long, to: Long, now: Long): Summary {
        val a = all.filter { it.time >= from && it.time < to }
        var used = 0; var ch = 0; var dh = 0.0; var cov = 0L; var gaps = 0
        for (s in segs(a)) {
            if (s.gap) { gaps++; continue }
            cov += s.ms
            val d = s.b.level - s.a.level
            if (s.discharge) { dh += s.ms / HOUR.toDouble(); if (d < 0) used += -d }
            if (d > 0) ch += d
        }
        val total = (minOf(to, now) - from).coerceAtLeast(1)
        return Summary(a.size, a.firstOrNull()?.level, a.lastOrNull()?.level, used, ch, dh,
            if (dh >= 0.5) used / dh else null, (cov.toDouble() / total).coerceIn(0.0, 1.0), gaps)
    }

    fun modeHours(all: List<Sample>, from: Long, to: Long): Map<String, Double> {
        val m = LinkedHashMap<String, Double>()
        for (s in segs(all.filter { it.time >= from && it.time < to })) {
            if (!s.discharge) continue
            val k = s.a.mode ?: "Não identificado"
            m[k] = (m[k] ?: 0.0) + s.ms / HOUR.toDouble()
        }
        return m
    }

    class Est(val hoursLeft: Double?, val totalHours: Double?, val rate: Double?, val method: String, val confidence: String)

    /** Autonomia = nível atual dividido pela velocidade média de descarga recente. */
    fun estimate(all: List<Sample>, now: Long): Est {
        val last = all.lastOrNull() ?: return Est(null, null, null, "sem registros", "—")
        val windows = listOf(Triple(24 * HOUR, 3.0, "últimas 24 h"), Triple(3 * DAY, 6.0, "últimos 3 dias"), Triple(7 * DAY, 6.0, "últimos 7 dias"))
        for ((w, minH, label) in windows) {
            val s = summarize(all, now - w, now + 1, now)
            val r = s.rate ?: continue
            if (s.dischargeH < minH || r <= 0.0) continue
            val conf = when {
                s.dischargeH >= 12 && s.coverage >= 0.8 -> "Alta"
                s.dischargeH >= 5 -> "Média"
                else -> "Baixa"
            }
            val fresh = now - last.time <= 2 * HOUR && !last.plugged
            return Est(if (fresh) last.level / r else null, 100 / r, r,
                "média de descarga dos $label (%.1f pontos por hora, %.1f h de dados)".format(r, s.dischargeH), conf)
        }
        return Est(null, null, null, "dados de descarga insuficientes (mínimo de 3 h nas últimas 24 h)", "—")
    }

    class TimeRes(val ms: Long, val coveredMs: Long, val totalMs: Long, val src: Char)

    private fun overlap(a: Long, b: Long, lo: Long, hi: Long) = (minOf(b, hi) - maxOf(a, lo)).coerceAtLeast(0)

    /**
     * Soma o tempo em que um estado ('S' tela, 'R' CPU ativa) esteve ligado, usando somente
     * os trechos em que a fonte realmente observou o aparelho. Devolve null se nada cobre o período.
     */
    fun timeOn(events: List<Ev>, spans: List<Span>, type: Char, from: Long, to: Long, now: Long): TimeRes? {
        val hi = minOf(to, now)
        if (hi <= from) return null
        var best: TimeRes? = null
        for (src in spans.map { it.src }.distinct()) {
            val evs = events.filter { it.type == type && it.src == src }.sortedBy { it.time }
            if (evs.isEmpty()) continue
            var on = 0L; var cov = 0L
            for (sp in spans.filter { it.src == src }) {
                val inSpan = evs.filter { it.time >= sp.from && it.time <= sp.to }
                cov += overlap(sp.from, sp.to, from, hi)
                var state = src == SRC_USAGE && inSpan.firstOrNull()?.on == false
                var t0 = sp.from
                for (e in inSpan) {
                    if (state) on += overlap(t0, e.time, from, hi)
                    state = e.on; t0 = e.time
                }
                if (state) on += overlap(t0, sp.to, from, hi)
            }
            if (cov > 0 && (best == null || cov > best.coveredMs)) best = TimeRes(on, cov, hi - from, src)
        }
        return best
    }

    fun mergeSpans(list: List<Span>, tolerance: Long = 10 * MINUTE): List<Span> {
        val out = ArrayList<Span>()
        for (src in list.map { it.src }.distinct()) {
            var cur: Span? = null
            for (s in list.filter { it.src == src }.sortedBy { it.from }) {
                val c = cur
                if (c != null && s.from <= c.to + tolerance) cur = Span(c.from, maxOf(c.to, s.to), src)
                else { if (c != null) out.add(c); cur = s }
            }
            cur?.let { out.add(it) }
        }
        return out.sortedBy { it.from }
    }

    fun verAt(v: List<Ver>, t: Long): String = v.lastOrNull { it.since <= t }?.label ?: "Versão não registrada"

    class Grp(val os: String, val mode: String, val hours: Double, val used: Int) {
        val rate: Double? get() = if (hours >= 0.5) used / hours else null
    }

    /** Agrupa por (versão do sistema, modo) para não atribuir ao modo uma diferença causada por atualização. */
    fun compare(all: List<Sample>, vers: List<Ver>): List<Grp> {
        val h = LinkedHashMap<Pair<String, String>, Double>()
        val u = HashMap<Pair<String, String>, Int>()
        for (s in segs(all)) {
            if (!s.discharge) continue
            val k = Pair(verAt(vers, s.a.time), s.a.mode ?: "Não identificado")
            h[k] = (h[k] ?: 0.0) + s.ms / HOUR.toDouble()
            val d = s.b.level - s.a.level
            if (d < 0) u[k] = (u[k] ?: 0) - d
        }
        return h.entries.map { Grp(it.key.first, it.key.second, it.value, u[it.key] ?: 0) }
            .sortedWith(compareBy({ it.os }, { it.mode }))
    }

    class Week(val start: LocalDate, val hours: Double, val used: Int) {
        val rate: Double? get() = if (hours >= 0.5) used / hours else null
    }

    fun weekly(all: List<Sample>, zone: ZoneId): List<Week> {
        val h = java.util.TreeMap<LocalDate, Double>()
        val u = HashMap<LocalDate, Int>()
        for (s in segs(all)) {
            if (!s.discharge) continue
            val d = Instant.ofEpochMilli(s.a.time).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            h[d] = (h[d] ?: 0.0) + s.ms / HOUR.toDouble()
            val dl = s.b.level - s.a.level
            if (dl < 0) u[d] = (u[d] ?: 0) - dl
        }
        return h.entries.map { Week(it.key, it.value, u[it.key] ?: 0) }
    }

    fun hm(ms: Long): String = "${ms / HOUR}h ${(ms / MINUTE) % 60}min"
    fun hm(h: Double): String = hm((h * HOUR).toLong())
}

package br.com.rimonier.monitorbateria

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Lê a saída de "dumpsys batterystats --history".
 * Cada linha começa com o tempo relativo ao início do histórico ("0" na primeira linha,
 * depois "+1h2m3s456ms"), um índice entre parênteses e a lista de mudanças.
 * Os marcadores "RESET:TIME:" e "TIME:" dão a data/hora real daquele instante.
 */
object HistoryParser {
    private val entryRe = Regex("^\\s*(0(?=\\s)|[+\\-]?(?=\\d)(?:\\d+d)?(?:\\d+h)?(?:\\d+m(?!s))?(?:\\d+s)?(?:\\d+ms)?)\\s+(?:\\((\\d+)\\)\\s*)?(.*)$")
    private val durRe = Regex("([+\\-]?)(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m(?!s))?(?:(\\d+)s)?(?:(\\d+)ms)?")
    private val anchorRe = Regex("TIME:\\s*(\\d{4}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{2})")
    private val levelRe = Regex("(?:^|\\s)(\\d{3})(?:\\s|$)")
    private val spaces = Regex("\\s+")
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")

    private class Entry(val off: Long, val body: String)

    fun offsetMs(tok: String): Long {
        if (tok == "0") return 0
        val m = durRe.matchEntire(tok) ?: return 0
        val v = m.groupValues
        val ms = (v[2].toLongOrNull() ?: 0) * DAY + (v[3].toLongOrNull() ?: 0) * HOUR +
            (v[4].toLongOrNull() ?: 0) * MINUTE + (v[5].toLongOrNull() ?: 0) * 1000 + (v[6].toLongOrNull() ?: 0)
        return if (v[1] == "-") -ms else ms
    }

    private fun fail(st: ImportStatus, msg: String, lines: Int = 0, entries: Int = 0, anchors: Int = 0) =
        ImportResult(st, emptyList(), emptyList(), null, lines, entries, anchors, msg)

    fun parse(raw: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): ImportResult {
        if (raw.contains("Permission Denial") || raw.contains("SecurityException") || raw.contains("requires android.permission"))
            return fail(ImportStatus.PERMISSION, "o Android recusou a leitura (permissão DUMP)")
        if (raw.isBlank() || raw.contains("Can't find service") || raw.contains("No service published"))
            return fail(ImportStatus.UNAVAILABLE, "o dumpsys não devolveu nada")
        val hasHeader = raw.contains("Battery History")
        val entries = ArrayList<Entry>()
        var lines = 0
        var inHist = !hasHeader
        var seen = false
        for (line in raw.lineSequence()) {
            lines++
            if (!inHist) { if (line.contains("Battery History")) inHist = true; continue }
            val m = entryRe.find(line)
            if (m == null) {
                if (seen && line.isNotBlank() && !line[0].isWhitespace()) break
                continue
            }
            seen = true
            entries.add(Entry(offsetMs(m.groupValues[1]), m.groupValues[3]))
        }
        if (entries.isEmpty())
            return if (hasHeader) fail(ImportStatus.FORMAT, "cabeçalho do histórico sem nenhuma linha reconhecida", lines)
            else fail(ImportStatus.UNAVAILABLE, "a saída não tem histórico de bateria", lines)

        var first: Long? = null
        var anchors = 0
        for (e in entries) {
            val a = anchorRe.find(e.body) ?: continue
            val wall = try { LocalDateTime.parse(a.groupValues[1], fmt).atZone(zone).toInstant().toEpochMilli() } catch (x: Exception) { continue }
            anchors++
            if (first == null) first = wall - e.off
        }
        if (first == null) return fail(ImportStatus.FORMAT, "sem marcador de data e hora (TIME) no histórico", lines, entries.size, 0)

        var base: Long = first
        var level: Int? = null
        var plug = false; var screen = false; var run = false; var ps = false
        var lastLevel = -1; var lastPlug = false
        var firstT = Long.MAX_VALUE
        val samples = ArrayList<Sample>()
        val evs = ArrayList<Ev>()
        for (e in entries) {
            anchorRe.find(e.body)?.let { a ->
                try { base = LocalDateTime.parse(a.groupValues[1], fmt).atZone(zone).toInstant().toEpochMilli() - e.off } catch (x: Exception) { }
            }
            val t = base + e.off
            if (t > now + 5 * MINUTE) continue
            if (t < firstT) firstT = t
            levelRe.find(e.body)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }?.let { level = it }
            for (tok in e.body.split(spaces)) {
                when (tok) {
                    "+screen" -> if (!screen) { screen = true; evs.add(Ev(t, 'S', true, SRC_NATIVE)) }
                    "-screen" -> if (screen) { screen = false; evs.add(Ev(t, 'S', false, SRC_NATIVE)) }
                    "+running" -> if (!run) { run = true; evs.add(Ev(t, 'R', true, SRC_NATIVE)) }
                    "-running" -> if (run) { run = false; evs.add(Ev(t, 'R', false, SRC_NATIVE)) }
                    "+plugged" -> plug = true
                    "-plugged" -> plug = false
                    "+power_save" -> ps = true
                    "-power_save" -> ps = false
                    "plug=none" -> plug = false
                    else -> if (tok.startsWith("plug=")) plug = true
                }
            }
            val lv = level
            if (lv != null && (lv != lastLevel || plug != lastPlug)) {
                samples.add(Sample(t, lv, plug, screen, SRC_NATIVE, if (ps) "Economia" else null))
                lastLevel = lv; lastPlug = plug
            }
        }
        if (samples.isEmpty()) return fail(ImportStatus.FORMAT, "nenhum nível de bateria de 3 dígitos encontrado nas linhas", lines, entries.size, anchors)
        samples.sortBy { it.time }
        evs.sortBy { it.time }
        return ImportResult(ImportStatus.OK, samples, evs, Span(firstT, now, SRC_NATIVE), lines, entries.size, anchors, "ok")
    }
}

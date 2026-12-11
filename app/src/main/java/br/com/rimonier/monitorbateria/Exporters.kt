package br.com.rimonier.monitorbateria

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Exporters {
    private fun srcName(c: Char) = when (c) { SRC_NATIVE -> "nativo"; SRC_APP -> "app"; else -> "uso" }

    fun esc(s: String): String {
        val b = StringBuilder()
        for (ch in s) when {
            ch == '"' -> b.append("\\\"")
            ch == '\\' -> b.append("\\\\")
            ch == '\n' -> b.append("\\n")
            ch < ' ' -> b.append(' ')
            else -> b.append(ch)
        }
        return b.toString()
    }

    private val f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private fun dt(t: Long, z: ZoneId) = f.format(Instant.ofEpochMilli(t).atZone(z))
    private fun csvCell(s: String) = if (s.contains(';') || s.contains('"')) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun csv(a: List<Sample>, v: List<Ver>, z: ZoneId): String {
        val b = StringBuilder("timestamp_ms;data_hora;nivel;carregando;tela;origem;modo;versao_sistema\n")
        for (s in a) b.append(s.time).append(';').append(dt(s.time, z)).append(';').append(s.level).append(';')
            .append(if (s.plugged) 1 else 0).append(';').append(when (s.screen) { true -> "1"; false -> "0"; null -> "" }).append(';')
            .append(srcName(s.src)).append(';').append(csvCell(s.mode ?: "")).append(';').append(csvCell(Metrics.verAt(v, s.time))).append('\n')
        return b.toString()
    }

    fun json(a: List<Sample>, v: List<Ver>, from: Long, to: Long, sum: Metrics.Summary, z: ZoneId, appVersion: String): String {
        val b = StringBuilder()
        b.append("{\"app\":\"Monitor de Bateria\",\"versao_app\":\"").append(esc(appVersion)).append("\",")
        b.append("\"periodo\":{\"de\":").append(from).append(",\"ate\":").append(to).append("},")
        b.append("\"resumo\":{\"registros\":").append(sum.n).append(",\"consumo_pontos\":").append(sum.used)
            .append(",\"carga_pontos\":").append(sum.charged)
            .append(",\"horas_descarga\":").append("%.2f".format(java.util.Locale.US, sum.dischargeH))
            .append(",\"pontos_por_hora\":").append(sum.rate?.let { "%.2f".format(java.util.Locale.US, it) } ?: "null")
            .append(",\"cobertura\":").append("%.2f".format(java.util.Locale.US, sum.coverage))
            .append(",\"lacunas\":").append(sum.gaps).append("},")
        b.append("\"versoes_sistema\":[")
        b.append(v.joinToString(",") { "{\"desde\":${it.since},\"descricao\":\"${esc(it.label)}\"}" })
        b.append("],\"amostras\":[")
        b.append(a.joinToString(",") {
            "{\"t\":${it.time},\"nivel\":${it.level},\"carregando\":${it.plugged},\"tela\":${it.screen ?: "null"}," +
                "\"origem\":\"${srcName(it.src)}\",\"modo\":${it.mode?.let { m -> "\"${esc(m)}\"" } ?: "null"}," +
                "\"versao_sistema\":\"${esc(Metrics.verAt(v, it.time))}\"}"
        })
        b.append("]}")
        return b.toString()
    }
}

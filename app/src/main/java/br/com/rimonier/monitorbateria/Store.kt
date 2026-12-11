package br.com.rimonier.monitorbateria

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TreeSet

/**
 * Armazenamento permanente (arquivos de texto só de acréscimo, sem limite de 90 dias),
 * coleta própria, importação do histórico nativo, versões do sistema, modo de energia e alarmes.
 */
object Store {
    private val lock = Any()
    private var sCache: MutableList<Sample>? = null
    private var eCache: MutableList<Ev>? = null
    val MODES = listOf("Balanceado", "Ultimate", "Economia", "Ultraeconomia")

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private fun file(c: Context, n: String) = File(c.filesDir, n)

    // ---------- registros de nível ----------
    private fun line(s: Sample) = "${s.time}\t${s.level}\t${if (s.plugged) 1 else 0}\t" +
        "${when (s.screen) { true -> "1"; false -> "0"; null -> "-" }}\t${s.src}\t${s.mode ?: ""}\n"

    private fun migrate(c: Context) {
        val old = file(c, "samples.json")
        if (!old.exists()) return
        try {
            val a = JSONArray(old.readText())
            val sb = StringBuilder()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                sb.append(line(Sample(o.getLong("t"), o.getInt("l"), o.getBoolean("p"), if (o.isNull("s")) null else o.getBoolean("s"), SRC_APP, null)))
            }
            file(c, "samples.tsv").appendText(sb.toString())
        } catch (e: Exception) { }
        old.renameTo(file(c, "samples.json.migrado"))
    }

    private fun loadSamples(c: Context): MutableList<Sample> {
        sCache?.let { return it }
        migrate(c)
        val out = ArrayList<Sample>()
        val f = file(c, "samples.tsv")
        if (f.exists()) f.forEachLine { l ->
            try {
                val p = l.split('\t')
                out.add(Sample(p[0].toLong(), p[1].toInt(), p[2] == "1", when (p[3]) { "1" -> true; "0" -> false; else -> null }, p[4][0], p.getOrNull(5)?.takeIf { it.isNotEmpty() }))
            } catch (e: Exception) { }
        }
        out.sortBy { it.time }
        sCache = out
        return out
    }

    fun samples(c: Context): List<Sample> = synchronized(lock) { ArrayList(loadSamples(c)) }

    /** Acrescenta sem duplicar: o histórico nativo é reimportado várias vezes com os mesmos horários. */
    fun addSamples(c: Context, list: List<Sample>): Int = synchronized(lock) {
        val cur = loadSamples(c)
        val nat = TreeSet<Long>()
        val oth = HashSet<Long>()
        for (s in cur) if (s.src == SRC_NATIVE) nat.add(s.time) else oth.add(s.time)
        val add = ArrayList<Sample>()
        for (s in list.sortedBy { it.time }) {
            val dup = if (s.src == SRC_NATIVE) {
                val lo: Long? = nat.floor(s.time)
                val hi: Long? = nat.ceiling(s.time)
                (lo != null && s.time - lo <= 1500) || (hi != null && hi - s.time <= 1500)
            } else s.time in oth
            if (dup) continue
            add.add(s)
            if (s.src == SRC_NATIVE) nat.add(s.time) else oth.add(s.time)
        }
        if (add.isNotEmpty()) {
            file(c, "samples.tsv").appendText(add.joinToString("") { line(it) })
            cur.addAll(add)
            cur.sortBy { it.time }
        }
        add.size
    }

    // ---------- eventos (tela, CPU) e trechos observados ----------
    private fun loadEvents(c: Context): MutableList<Ev> {
        eCache?.let { return it }
        val out = ArrayList<Ev>()
        val f = file(c, "events.tsv")
        if (f.exists()) f.forEachLine { l ->
            try { val p = l.split('\t'); out.add(Ev(p[0].toLong(), p[1][0], p[2] == "1", p[3][0])) } catch (e: Exception) { }
        }
        out.sortBy { it.time }
        eCache = out
        return out
    }

    fun events(c: Context): List<Ev> = synchronized(lock) { ArrayList(loadEvents(c)) }

    fun addEvents(c: Context, list: List<Ev>): Int = synchronized(lock) {
        val cur = loadEvents(c)
        val keys = HashSet<String>()
        for (e in cur) keys.add("${e.time}|${e.type}|${e.src}")
        val add = list.filter { keys.add("${it.time}|${it.type}|${it.src}") }
        if (add.isNotEmpty()) {
            file(c, "events.tsv").appendText(add.joinToString("") { "${it.time}\t${it.type}\t${if (it.on) 1 else 0}\t${it.src}\n" })
            cur.addAll(add)
            cur.sortBy { it.time }
        }
        add.size
    }

    fun spans(c: Context): List<Span> = synchronized(lock) { loadSpans(c) }

    private fun loadSpans(c: Context): List<Span> {
        val f = file(c, "spans.tsv")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { try { val p = it.split('\t'); Span(p[0].toLong(), p[1].toLong(), p[2][0]) } catch (e: Exception) { null } }
    }

    fun addSpan(c: Context, s: Span) = synchronized(lock) {
        val merged = Metrics.mergeSpans(loadSpans(c) + s)
        file(c, "spans.tsv").writeText(merged.joinToString("") { "${it.from}\t${it.to}\t${it.src}\n" })
    }

    // ---------- versão do sistema ----------
    private fun prop(k: String): String = try {
        val p = ProcessBuilder("/system/bin/getprop", k).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { it.readText() }.trim()
    } catch (e: Exception) { "" }

    fun versionLabel(): String {
        val os = prop("ro.mi.os.version.name").ifEmpty { prop("ro.miui.ui.version.name") }
        val name = when { os.isEmpty() -> "Sistema"; os.startsWith("OS") -> "HyperOS " + os.removePrefix("OS"); else -> os }
        return "$name · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.VERSION.INCREMENTAL}"
    }

    fun versions(c: Context): List<Ver> = synchronized(lock) { loadVersions(c) }

    private fun loadVersions(c: Context): List<Ver> {
        val f = file(c, "versions.tsv")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { try { val p = it.split('\t', limit = 2); Ver(p[0].toLong(), p[1]) } catch (e: Exception) { null } }.sortedBy { it.since }
    }

    /** Só consulta o sistema quando a impressão digital da versão muda (atualização do sistema). */
    private fun ensureVersion(c: Context) {
        val fp = Build.FINGERPRINT + "|" + Build.VERSION.INCREMENTAL + "|" + Build.DISPLAY
        val p = prefs(c)
        if (p.getString("verFp", null) == fp) return
        val label = versionLabel()
        synchronized(lock) {
            val cur = loadVersions(c).lastOrNull()
            if (cur == null || cur.label != label) file(c, "versions.tsv").appendText("${System.currentTimeMillis()}\t${label.replace('\t', ' ')}\n")
        }
        p.edit().putString("verFp", fp).apply()
    }

    // ---------- modo de energia ----------
    fun manualMode(c: Context): String = prefs(c).getString("mode", "auto") ?: "auto"

    fun currentMode(c: Context): String? {
        val m = manualMode(c)
        return if (m != "auto") m else autoMode(c)
    }

    /** O Android só informa com certeza a economia de bateria padrão; Ultimate e Balanceado exigem escolha manual. */
    fun autoMode(c: Context): String? {
        val cr = c.contentResolver
        fun sys(k: String): String? = try { Settings.System.getString(cr, k) } catch (e: Exception) { null }
        fun glo(k: String): String? = try { Settings.Global.getString(cr, k) } catch (e: Exception) { null }
        if (sys("power_supersave_mode_open") == "1") return "Ultraeconomia"
        if (sys("POWER_SAVE_MODE_OPEN") == "1" || glo("low_power") == "1") return "Economia"
        return try { if (c.getSystemService(PowerManager::class.java).isPowerSaveMode) "Economia" else null } catch (e: Exception) { null }
    }

    private fun settingsSnapshot(c: Context): String {
        val re = Regex("(?i)power|save|saver|battery|perf|boost|eco|ultra|mode")
        val sb = StringBuilder()
        val tables = listOf(Pair("system", Settings.System.CONTENT_URI), Pair("global", Settings.Global.CONTENT_URI), Pair("secure", Settings.Secure.CONTENT_URI))
        for ((n, u) in tables) {
            try {
                c.contentResolver.query(u, arrayOf("name", "value"), null, null, null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val k = cur.getString(0) ?: continue
                        if (re.containsMatchIn(k)) sb.appendLine("$n.$k=${(cur.getString(1) ?: "").take(80)}")
                    }
                }
            } catch (e: Exception) { sb.appendLine("$n: não foi possível ler (${e.javaClass.simpleName})") }
        }
        return sb.toString()
    }

    // ---------- ciclo diário ----------
    fun cycleHour(c: Context): Int = prefs(c).getInt("cycle", 5)
    fun boundary(c: Context, day: LocalDate): Long = day.atTime(cycleHour(c), 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun today(c: Context): LocalDate {
        val n = LocalDateTime.now()
        return if (n.hour < cycleHour(c)) n.toLocalDate().minusDays(1) else n.toLocalDate()
    }

    // ---------- acesso de uso (tela e tempo por app) ----------
    fun hasUsage(c: Context): Boolean = try {
        val ops = c.getSystemService(AppOpsManager::class.java)
        val m = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        m == AppOpsManager.MODE_ALLOWED || (m == AppOpsManager.MODE_DEFAULT && c.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED)
    } catch (e: Exception) { false }

    /** Eventos 15 e 16 do UsageStats = tela interativa / não interativa. O Android guarda poucos dias. */
    private fun importUsage(c: Context): String? {
        if (!hasUsage(c)) return null
        return try {
            val now = System.currentTimeMillis()
            val since = maxOf(prefs(c).getLong("lastUsage", 0), now - 7 * DAY)
            val ue = c.getSystemService(UsageStatsManager::class.java).queryEvents(since, now)
            val e = UsageEvents.Event()
            val out = ArrayList<Ev>()
            while (ue.hasNextEvent()) {
                ue.getNextEvent(e)
                if (e.eventType == 15) out.add(Ev(e.timeStamp, 'S', true, SRC_USAGE))
                else if (e.eventType == 16) out.add(Ev(e.timeStamp, 'S', false, SRC_USAGE))
            }
            addEvents(c, out)
            addSpan(c, Span(since, now, SRC_USAGE))
            prefs(c).edit().putLong("lastUsage", now).apply()
            "Acesso de uso: ${out.size} eventos de tela"
        } catch (e: Exception) { "Acesso de uso falhou: ${e.javaClass.simpleName}" }
    }

    /** Tempo em primeiro plano por aplicativo (não é consumo em mAh, que o Android não entrega sem root). */
    fun appUsage(c: Context, from: Long, to: Long): List<Pair<String, Long>> {
        val usm = c.getSystemService(UsageStatsManager::class.java)
        val hi = minOf(to, System.currentTimeMillis())
        val ue = usm.queryEvents(from, hi)
        val e = UsageEvents.Event()
        val opened = HashMap<String, Long>()
        val total = HashMap<String, Long>()
        while (ue.hasNextEvent()) {
            ue.getNextEvent(e)
            val key = e.packageName + "/" + (e.className ?: "")
            if (e.eventType == 1) opened[key] = e.timeStamp
            else if (e.eventType == 2) {
                val st = opened.remove(key) ?: continue
                total[e.packageName] = (total[e.packageName] ?: 0L) + (e.timeStamp - st).coerceIn(0, 6 * HOUR)
            }
        }
        for ((k, st) in opened) { val p = k.substringBefore('/'); total[p] = (total[p] ?: 0L) + (hi - st).coerceIn(0, 6 * HOUR) }
        return total.entries.map { Pair(it.key, it.value) }.filter { it.second >= MINUTE }.sortedByDescending { it.second }
    }

    // ---------- alarmes ----------
    private fun checkAlarms(c: Context, pct: Int, plugged: Boolean) {
        if (pct !in 0..100) return
        val p = prefs(c)
        val low = p.getInt("low", 0)
        val high = p.getInt("high", 0)
        if (low > 0) {
            val fired = p.getBoolean("lowFired", false)
            if (!plugged && pct <= low && !fired) { postNotification(c, 1, "Bateria em $pct% (alarme em $low%)"); p.edit().putBoolean("lowFired", true).apply() }
            else if (fired && (plugged || pct > low + 5)) p.edit().putBoolean("lowFired", false).apply()
        }
        if (high > 0) {
            val fired = p.getBoolean("highFired", false)
            if (plugged && pct >= high && !fired) { postNotification(c, 2, "Carga em $pct% (alarme em $high%)"); p.edit().putBoolean("highFired", true).apply() }
            else if (fired && (!plugged || pct < high - 5)) p.edit().putBoolean("highFired", false).apply()
        }
    }

    private fun postNotification(c: Context, id: Int, text: String) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("bateria", "Alarmes de bateria", NotificationManager.IMPORTANCE_DEFAULT))
            val n = Notification.Builder(c, "bateria").setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                .setContentTitle("Monitor de Bateria").setContentText(text).setAutoCancel(true).build()
            nm.notify(id, n)
        } catch (e: Exception) { }
    }

    // ---------- coleta ----------
    /** Registra o nível agora (horário real da coleta) e, se pedido, importa o histórico nativo. */
    fun collect(c: Context, doNative: Boolean): String {
        val now = System.currentTimeMillis()
        val out = StringBuilder()
        try { ensureVersion(c) } catch (e: Exception) { }
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lv = b?.getIntExtra("level", -1) ?: -1
        val sc = b?.getIntExtra("scale", 100) ?: 100
        val pct = if (lv >= 0 && sc > 0) lv * 100 / sc else -1
        val plugged = (b?.getIntExtra("plugged", 0) ?: 0) != 0
        val screen: Boolean? = try { c.getSystemService(PowerManager::class.java).isInteractive } catch (e: Exception) { null }
        if (pct in 0..100) addSamples(c, listOf(Sample(now, pct, plugged, screen, SRC_APP, currentMode(c))))
        checkAlarms(c, pct, plugged)
        importUsage(c)?.let { out.appendLine(it) }
        if (doNative) out.appendLine(importNative(c, now))
        return out.toString().trim()
    }

    private fun importNative(c: Context, now: Long): String {
        try {
            val p = ProcessBuilder("/system/bin/dumpsys", "batterystats", "--history").redirectErrorStream(true).start()
            val raw = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            val r = HistoryParser.parse(raw, now)
            writeDiag(c, raw, r, now)
            prefs(c).edit().putLong("lastNative", now).apply()
            if (r.status != ImportStatus.OK) return statusText(r)
            val n = addSamples(c, r.samples)
            addEvents(c, r.events)
            r.span?.let { addSpan(c, it) }
            return "Histórico nativo: ${r.samples.size} níveis lidos, $n novos"
        } catch (e: Exception) {
            try { file(c, "diagnostic.txt").writeText("Exceção no leitor: " + android.util.Log.getStackTraceString(e)) } catch (x: Exception) { }
            return "Falha do leitor (${e.javaClass.simpleName}): ${e.message}"
        }
    }

    private fun statusText(r: ImportResult): String = when (r.status) {
        ImportStatus.PERMISSION -> "Sem permissão. No PC: adb shell pm grant br.com.rimonier.monitorbateria android.permission.DUMP"
        ImportStatus.UNAVAILABLE -> "Histórico indisponível: ${r.message}"
        ImportStatus.FORMAT -> "Formato não reconhecido: ${r.message} (linhas ${r.lines}, entradas ${r.entries}). Use Exportar > Diagnóstico."
        ImportStatus.PARSER -> "Falha do leitor: ${r.message}"
        ImportStatus.OK -> "ok"
    }

    private fun writeDiag(c: Context, raw: String, r: ImportResult, now: Long) {
        val lines = raw.lines()
        val sb = StringBuilder()
        sb.appendLine("Monitor de Bateria — diagnóstico")
        sb.appendLine("Gerado: ${java.util.Date(now)}")
        sb.appendLine("Sistema: ${versionLabel()}")
        sb.appendLine("Aparelho: ${Build.MANUFACTURER} ${Build.MODEL} / ${Build.DISPLAY}")
        sb.appendLine("Resultado: ${r.status} — ${r.message}")
        sb.appendLine("Linhas: ${r.lines}, entradas: ${r.entries}, marcadores de hora: ${r.anchors}, níveis: ${r.samples.size}, eventos: ${r.events.size}")
        sb.appendLine("Acesso de uso: ${hasUsage(c)}; modo manual: ${manualMode(c)}; modo detectado: ${autoMode(c)}")
        sb.appendLine("\n=== Configurações do sistema ligadas a energia ===")
        sb.appendLine(settingsSnapshot(c))
        sb.appendLine("=== Primeiras 120 linhas do dumpsys ===")
        lines.take(120).forEach { sb.appendLine(it) }
        sb.appendLine("\n=== Últimas 80 linhas ===")
        lines.takeLast(80).forEach { sb.appendLine(it) }
        file(c, "diagnostic.txt").writeText(sb.toString())
    }

    fun diagnostic(c: Context): String? = file(c, "diagnostic.txt").takeIf { it.exists() }?.readText()

    // ---------- agendamento ----------
    fun schedulePeriodic(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(25) != null) return
        js.schedule(JobInfo.Builder(25, ComponentName(c, SampleJob::class.java)).setPeriodic(15 * 60 * 1000L).setPersisted(true).build())
    }

    fun schedule(c: Context) {
        val a = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(c, 24, Intent(c, DailyReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val t = boundary(c, today(c).plusDays(1))
        if (Build.VERSION.SDK_INT < 31 || a.canScheduleExactAlarms()) a.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        else a.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
    }
}

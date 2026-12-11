package br.com.rimonier.monitorbateria

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {
    private var date: LocalDate = LocalDate.now()
    private var period = 0
    private var status = "Consultando histórico..."
    private var downX = 0f
    private var downY = 0f
    private val bg = Color.rgb(17, 22, 28)
    private val zone = ZoneId.systemDefault()
    private var appsView: TextView? = null
    private var curFrom = 0L
    private var curTo = 0L
    private var curTitle = ""
    private var curTicks: List<Pair<Long, String>> = emptyList()
    private val dayFmt = DateTimeFormatter.ofPattern("dd/MM")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        date = Store.today(this)
        render()
        refresh()
        Store.schedule(this)
        Store.schedulePeriodic(this)
    }

    private fun refresh() {
        status = "Consultando histórico..."
        Thread {
            val s = try { Store.collect(this, true) } catch (e: Exception) { "Falha na coleta: ${e.javaClass.simpleName}: ${e.message}" }
            runOnUiThread { status = s; render() }
        }.start()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun p1(d: Double) = "%.1f".format(d)

    private fun tv(s: String, size: Float = 15f): TextView {
        val t = TextView(this)
        t.text = s; t.textSize = size; t.setTextColor(Color.WHITE); t.setPadding(dp(8), dp(3), dp(8), dp(3))
        return t
    }

    private fun button(s: String, action: () -> Unit): Button {
        val b = Button(this)
        b.text = s; b.isAllCaps = false; b.setOnClickListener { action() }
        return b
    }

    private fun row(): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL; r.gravity = Gravity.CENTER
        return r
    }

    private fun lp(h: Int = 46) = LinearLayout.LayoutParams(0, dp(h), 1f)

    private fun srcName(c: Char) = if (c == SRC_NATIVE) "histórico do sistema" else "acesso de uso"

    private fun timeLine(label: String, r: Metrics.TimeRes?): String {
        if (r == null) return "$label: indisponível (sem eventos; precisa do histórico nativo ou do acesso de uso)"
        val pct = (r.coveredMs * 100 / r.totalMs.coerceAtLeast(1)).toInt()
        return "$label: ${Metrics.hm(r.ms)}" + (if (pct < 98) " — parcial, cobre $pct% do período" else "") + " [${srcName(r.src)}]"
    }

    private fun ticksFor(start: LocalDate, end: LocalDate, from: Long, to: Long): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        when (period) {
            0 -> { var t = from; while (t <= to) { out.add(Pair(t, "%02dh".format(Instant.ofEpochMilli(t).atZone(zone).hour))); t += 6 * HOUR } }
            1 -> { var d = start; while (!d.isAfter(end)) { out.add(Pair(Store.boundary(this, d), d.format(dayFmt))); d = d.plusDays(1) } }
            else -> { var d = start; while (d.isBefore(end)) { out.add(Pair(Store.boundary(this, d), d.dayOfMonth.toString())); d = d.plusDays(5) } }
        }
        return out
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    private fun render() {
        val now = System.currentTimeMillis()
        val all = Store.samples(this)
        val vers = Store.versions(this)
        val evs = Store.events(this)
        val spans = Store.spans(this)
        val start = when (period) { 1 -> date.minusDays(6); 2 -> date.withDayOfMonth(1); else -> date }
        val end = if (period == 2) start.plusMonths(1) else date.plusDays(1)
        val from = Store.boundary(this, start)
        val tTo = Store.boundary(this, end)
        val hh = "%02d".format(Store.cycleHour(this))
        curFrom = from; curTo = tTo
        curTitle = if (period == 0) date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) else "${start.format(dayFmt)} a ${end.minusDays(1).format(dayFmt)}"
        curTicks = ticksFor(start, end, from, tTo)
        val inRange = all.filter { it.time >= from && it.time < tTo }
        val sum = Metrics.summarize(all, from, tTo, now)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(bg)
        root.setOnApplyWindowInsetsListener { v, w ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = i.top; bottom = i.bottom
            } else {
                top = w.systemWindowInsetTop; bottom = w.systemWindowInsetBottom
            }
            v.setPadding(dp(12), top + dp(8), dp(12), bottom + dp(8))
            w
        }
        setContentView(root)
        root.requestApplyInsets()

        root.addView(tv("Monitor de Bateria v3", 22f))
        val tabs = row()
        listOf("Diário", "Semanal", "Mensal").forEachIndexed { i, s -> tabs.addView(button(s) { period = i; render() }, lp(44)) }
        root.addView(tabs)
        val nav = row()
        nav.addView(button("‹") { move(-1) }, LinearLayout.LayoutParams(dp(64), dp(46)))
        nav.addView(button(if (period == 0) date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) else curTitle) {
            DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y, m + 1, d).coerceAtMost(Store.today(this)); render() }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }, lp(46))
        nav.addView(button("›") { move(1) }, LinearLayout.LayoutParams(dp(64), dp(46)))
        root.addView(nav)

        val sv = ScrollView(this)
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        sv.addView(content)
        root.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        fun line(s: String, size: Float = 15f) { content.addView(tv(s, size)) }

        val last = inRange.lastOrNull()
        line(last?.let { "${it.level}%  •  " + if (it.plugged) "Conectado" else "Descarregando" } ?: "Sem registros", 30f)
        line("Ciclo: ${start.format(dayFmt)} ${hh}h – ${end.format(dayFmt)} ${hh}h", 13f)
        content.addView(Graph(this, all, from, tTo, now, curTicks), LinearLayout.LayoutParams(-1, dp(260)))
        line("Verde: histórico do sistema · Azul: coleta do app · Faixa vermelha: sem dados (nada é interpolado)", 11f)

        val two = sum.n > 1
        line("Consumo observado: ${if (two) "${sum.used} pontos" else "—"}   |   Carga: ${if (two) "${sum.charged} pontos" else "—"}")
        line("Consumo médio: ${sum.rate?.let { p1(it) + " pontos/h" } ?: "—"}  (${Metrics.hm(sum.dischargeH)} de descarga medida)")
        line("Inicial: ${sum.first?.let { "$it%" } ?: "—"}   |   Final: ${sum.last?.let { "$it%" } ?: "—"}")
        line("Cobertura dos dados: ${(sum.coverage * 100).toInt()}%   |   lacunas: ${sum.gaps}")
        line(timeLine("Tela ligada", Metrics.timeOn(evs, spans, 'S', from, tTo, now)))
        line(timeLine("Tempo ativo (CPU desperta)", Metrics.timeOn(evs, spans, 'R', from, tTo, now)))
        val modes = Metrics.modeHours(all, from, tTo)
        if (modes.isNotEmpty()) line("Modos na descarga: " + modes.entries.sortedByDescending { it.value }.take(4).joinToString(" · ") { "${it.key} ${Metrics.hm(it.value)}" }, 13f)
        vers.lastOrNull()?.let { line("Sistema: ${it.label}", 12f) }

        val est = Metrics.estimate(all, now)
        val left = est.hoursLeft
        val total = est.totalHours
        line(if (left != null) "Restante estimado agora: ${Metrics.hm(left)} (confiabilidade ${est.confidence})" else "Restante estimado agora: indisponível", 15f)
        if (total != null) line("Autonomia total estimada (100% a 0%): ${Metrics.hm(total)}", 14f)
        line("Método: ${est.method}. Projeção com o uso recente; não prevê mudança de uso ou de modo.", 11f)

        val av = tv("", 13f)
        appsView = av
        content.addView(av)
        if (period == 0) {
            if (Store.hasUsage(this)) {
                av.text = "Tempo por app: carregando..."
                val d0 = date; val f0 = from; val t0 = tTo
                Thread {
                    val txt = try {
                        val l = Store.appUsage(this, f0, t0)
                        if (l.isEmpty()) "Tempo por app: sem dados neste dia (o Android guarda poucos dias)"
                        else "Tempo em primeiro plano (não é consumo em mAh):\n" + l.take(6).joinToString("\n") { "• ${appLabel(it.first)}: ${Metrics.hm(it.second)}" }
                    } catch (e: Exception) { "Tempo por app indisponível" }
                    runOnUiThread { if (date == d0 && period == 0) av.text = txt }
                }.start()
            } else av.text = "Tempo por app e tela: toque em Permissões para liberar o acesso de uso."
        }
        line(status, 12f)

        val r1 = row()
        r1.addView(button("Hoje") { date = Store.today(this); period = 0; render() }, lp())
        r1.addView(button("Atualizar") { refresh(); render() }, lp())
        r1.addView(button("Exportar") { exportMenu() }, lp())
        root.addView(r1)
        val r2 = row()
        r2.addView(button("Comparar") { compare() }, lp())
        r2.addView(button("Config.") { settings() }, lp())
        r2.addView(button("Permissões") { permissions() }, lp())
        root.addView(r2)
    }

    private fun move(d: Int) {
        date = (if (period == 2) date.plusMonths(d.toLong()) else date.plusDays(d.toLong() * (if (period == 1) 7 else 1))).coerceAtMost(Store.today(this))
        render()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
        if (e.action == MotionEvent.ACTION_UP && kotlin.math.abs(e.x - downX) > dp(110) && kotlin.math.abs(e.y - downY) < dp(70)) {
            move(if (e.x > downX) -1 else 1)
            return true
        }
        return super.dispatchTouchEvent(e)
    }

    // ---------- diálogos ----------
    private fun showText(title: String, text: String) {
        val t = TextView(this)
        t.text = text; t.textSize = 14f; t.setPadding(dp(20), dp(8), dp(20), dp(8))
        val sv = ScrollView(this)
        sv.addView(t)
        AlertDialog.Builder(this).setTitle(title).setView(sv).setPositiveButton("Fechar", null).show()
    }

    private fun compare() {
        val all = Store.samples(this)
        val vers = Store.versions(this)
        val sb = StringBuilder("Consumo médio por versão do sistema e modo de energia. Versões diferentes ficam separadas para que uma atualização não seja atribuída ao modo.\n")
        val g = Metrics.compare(all, vers)
        if (g.isEmpty()) sb.appendLine("\nAinda não há descarga medida.")
        var lastOs = ""
        for (x in g) {
            if (x.os != lastOs) { sb.appendLine("\n" + x.os); lastOs = x.os }
            val r = x.rate
            sb.appendLine("  • ${x.mode}: " + (if (r != null) "${p1(r)} pontos/h, autonomia ~${Metrics.hm(100 / r)}" else "dados insuficientes") + " (${Metrics.hm(x.hours)} medidas)")
        }
        sb.appendLine("\nEvolução semanal (pontos por hora):")
        val wk = Metrics.weekly(all, zone).takeLast(10)
        if (wk.isEmpty()) sb.appendLine("  sem dados")
        for (w in wk) sb.appendLine("  semana de ${w.start.format(dayFmt)}: ${w.rate?.let { p1(it) } ?: "—"} (${Metrics.hm(w.hours)})")
        showText("Comparativo", sb.toString())
    }

    private fun permissions() {
        val dump = checkSelfPermission("android.permission.DUMP") == PackageManager.PERMISSION_GRANTED
        val txt = "Acesso de uso (tela e tempo por app): ${if (Store.hasUsage(this)) "concedido" else "não concedido"}\n" +
            "DUMP (histórico nativo da bateria): ${if (dump) "concedido" else "não concedido"}\n\n" +
            "O DUMP só pode ser concedido por ADB, no PC:\nadb shell pm grant br.com.rimonier.monitorbateria android.permission.DUMP\n\n" +
            "Para a coleta a cada 15 minutos não ser interrompida, libere o app em Início automático e deixe a economia de bateria dele em Sem restrições."
        AlertDialog.Builder(this).setTitle("Permissões").setMessage(txt)
            .setPositiveButton("Abrir acesso de uso") { _, _ -> try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e: Exception) { } }
            .setNegativeButton("Fechar", null).show()
    }

    private fun settings() {
        val p = Store.prefs(this)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        fun label(s: String) { val t = TextView(this); t.text = s; t.setPadding(0, dp(10), 0, 0); box.addView(t) }
        fun num(v: Int): EditText { val e = EditText(this); e.inputType = InputType.TYPE_CLASS_NUMBER; e.setText(v.toString()); box.addView(e); return e }
        label("Hora de início do ciclo diário (0 a 23)")
        val cyc = num(Store.cycleHour(this))
        label("Alarme de bateria baixa, em % (0 = desligado)")
        val low = num(p.getInt("low", 0))
        label("Alarme de carga alta, em % (0 = desligado)")
        val high = num(p.getInt("high", 0))
        label("Modo de energia atual")
        val sp = Spinner(this)
        val opts = listOf("Automático") + Store.MODES
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts)
        sp.setSelection(opts.indexOf(Store.manualMode(this)).coerceAtLeast(0))
        box.addView(sp)
        val hint = TextView(this)
        hint.text = "Ultimate e Balanceado não são detectáveis pelo Android: escolha aqui quando trocar o modo. Em Automático só a economia padrão é reconhecida. Os alarmes são verificados a cada ~15 minutos."
        hint.textSize = 12f
        box.addView(hint)
        val sv = ScrollView(this)
        sv.addView(box)
        AlertDialog.Builder(this).setTitle("Configurações").setView(sv)
            .setPositiveButton("Salvar") { _, _ ->
                val l = (low.text.toString().toIntOrNull() ?: 0).coerceIn(0, 100)
                val h = (high.text.toString().toIntOrNull() ?: 0).coerceIn(0, 100)
                p.edit().putInt("cycle", (cyc.text.toString().toIntOrNull() ?: 5).coerceIn(0, 23))
                    .putInt("low", l).putInt("high", h).putBoolean("lowFired", false).putBoolean("highFired", false)
                    .putString("mode", if (sp.selectedItemPosition == 0) "auto" else opts[sp.selectedItemPosition]).apply()
                if ((l > 0 || h > 0) && Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
                Store.schedule(this)
                render()
            }.setNegativeButton("Cancelar", null).show()
    }

    // ---------- exportação ----------
    private fun fname(ext: String) = "bateria-" + java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "." + ext

    private fun exportMenu() {
        AlertDialog.Builder(this).setTitle("Exportar")
            .setItems(arrayOf("CSV (registros do período)", "JSON (registros e resumo)", "PNG (gráfico)", "Diagnóstico do sistema")) { _, i ->
                when (i) { 0 -> exportCsv(); 1 -> exportJson(); 2 -> exportPng(); else -> exportDiag() }
            }.show()
    }

    private fun rangeSamples(): List<Sample> = Store.samples(this).filter { it.time >= curFrom && it.time < curTo }

    private fun exportCsv() {
        val csv = Exporters.csv(rangeSamples(), Store.versions(this), zone)
        saveAndShare(fname("csv"), "text/csv", csv.toByteArray(), false)
    }

    private fun exportJson() {
        val all = Store.samples(this)
        val sum = Metrics.summarize(all, curFrom, curTo, System.currentTimeMillis())
        val js = Exporters.json(rangeSamples(), Store.versions(this), curFrom, curTo, sum, zone, "3.0")
        saveAndShare(fname("json"), "application/json", js.toByteArray(), false)
    }

    private fun exportPng() {
        val w = 1600
        val h = 900
        val head = 110
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(bg)
        val pt = Paint(Paint.ANTI_ALIAS_FLAG)
        pt.color = Color.WHITE; pt.textSize = 44f
        cv.drawText("Monitor de Bateria · $curTitle", 30f, 55f, pt)
        pt.textSize = 28f; pt.color = 0xff8a97a5.toInt()
        cv.drawText("Verde: histórico do sistema · Azul: coleta do app · Vermelho: sem dados", 30f, 95f, pt)
        cv.translate(0f, head.toFloat())
        Graph(this, Store.samples(this), curFrom, curTo, System.currentTimeMillis(), curTicks).draw0(cv, w.toFloat(), (h - head).toFloat(), 2.6f)
        val bos = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        saveAndShare(fname("png"), "image/png", bos.toByteArray(), true)
    }

    private fun exportDiag() {
        val t = Store.diagnostic(this) ?: "Sem diagnóstico ainda. Toque em Atualizar e tente de novo."
        saveAndShare(fname("txt").replace("bateria-", "diagnostico-"), "text/plain", t.toByteArray(), false)
    }

    private fun saveAndShare(name: String, mime: String, data: ByteArray, image: Boolean) {
        if (Build.VERSION.SDK_INT < 29) { Toast.makeText(this, "Exportar arquivos exige Android 10 ou mais", Toast.LENGTH_LONG).show(); return }
        try {
            val v = ContentValues()
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, (if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/MonitorBateria")
            val coll = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val u = contentResolver.insert(coll, v) ?: throw IllegalStateException("sem endereço de arquivo")
            contentResolver.openOutputStream(u)?.use { it.write(data) }
            Toast.makeText(this, "Salvo em ${if (image) "Imagens" else "Downloads"}/MonitorBateria/$name", Toast.LENGTH_LONG).show()
            val i = Intent(Intent.ACTION_SEND)
            i.type = mime
            i.putExtra(Intent.EXTRA_STREAM, u)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Compartilhar"))
        } catch (e: Exception) {
            Toast.makeText(this, "Falha ao salvar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}

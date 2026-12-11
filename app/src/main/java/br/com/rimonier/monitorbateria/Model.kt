package br.com.rimonier.monitorbateria

const val SRC_NATIVE = 'N' // BatteryStats do Android (dumpsys)
const val SRC_APP = 'A'    // coleta própria do aplicativo
const val SRC_USAGE = 'U'  // eventos do UsageStats (acesso de uso)
const val MINUTE = 60_000L
const val HOUR = 3_600_000L
const val DAY = 86_400_000L

/** Um registro de nível de bateria. [time] é o horário real em que o dado vale. */
data class Sample(val time: Long, val level: Int, val plugged: Boolean, val screen: Boolean?, val src: Char, val mode: String?)

/** Evento de mudança de estado: type 'S' = tela ligada, 'R' = CPU ativa. */
data class Ev(val time: Long, val type: Char, val on: Boolean, val src: Char)

/** Intervalo de tempo em que uma fonte de eventos realmente cobre o que aconteceu. */
data class Span(val from: Long, val to: Long, val src: Char)

/** Versão do sistema em uso a partir de [since]. */
data class Ver(val since: Long, val label: String)

enum class ImportStatus { OK, PERMISSION, UNAVAILABLE, FORMAT, PARSER }

data class ImportResult(
    val status: ImportStatus,
    val samples: List<Sample>,
    val events: List<Ev>,
    val span: Span?,
    val lines: Int,
    val entries: Int,
    val anchors: Int,
    val message: String
)

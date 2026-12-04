package com.carlos.karoopantallas.data

import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.BatteryStatus
import io.hammerhead.karooext.models.SavedDevices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

/** Batería de un sensor o de una pieza de un sensor (p. ej. la horquilla del Flight Attendant). */
data class DeviceBattery(
    /** Nombre corto para la pantalla: HORQUILLA, TIJA, CAMBIO… o el nombre del sensor */
    val label: String,
    /** Nombre del sensor tal y como lo guarda el Karoo */
    val device: String,
    val status: BatteryStatus?,
    /** Momento del último dato de batería (ms), si el Karoo lo da */
    val updatedMs: Long?,
    /** Orden en la pantalla: suspensión, tija, cambio, potenciómetro y el resto */
    val order: Int,
) {
    /** Nivel de 0 a 5 para la barra de 5 tramos */
    val level: Int
        get() = when (status) {
            BatteryStatus.NEW -> 5
            BatteryStatus.GOOD -> 4
            BatteryStatus.OK -> 3
            BatteryStatus.LOW -> 2
            BatteryStatus.CRITICAL -> 1
            else -> 0
        }
    val low: Boolean get() = level in 1..2
}

/**
 * Sensores emparejados en el Karoo (evento SavedDevices) con su último estado de batería.
 * El Karoo da la batería en 5 niveles (nueva, bien, media, baja, crítica), no en %.
 * Si un sensor tiene varias piezas con batería propia (componentes), sale una fila por pieza.
 */
object Devices {
    private var job: Job? = null
    @Volatile private var saved: SavedDevices? = null

    /** Se calcula al dibujar, así un cambio en los ajustes se ve al momento. */
    fun current(): List<DeviceBattery> = try {
        saved?.let { build(it) }.orEmpty()
    } catch (e: Exception) {
        Timber.e(e, "Baterías: no se pudo leer la lista de sensores")
        emptyList()
    }

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            karoo.consumerFlow<SavedDevices>().collect { saved = it }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** Una batería leída de la lista del Karoo, con lo que identifica a la pieza física. */
    private class Entry(val battery: DeviceBattery, val identity: String)

    /**
     * El Karoo guarda un sensor varias veces si se ha emparejado por ANT+ y por Bluetooth, o si se ha vuelto
     * a emparejar; y un sistema AXS puede salir como sensor propio y además como pieza de otro. Por eso:
     *  1. Se junta todo lo que es la misma pieza (mismo número de serie o, si no hay, mismo nombre) y se queda
     *     el dato de batería más reciente.
     *  2. Una bici solo lleva una horquilla, un amortiguador, una tija, un cambio y un potenciómetro: si de una
     *     de esas clases quedan varias (p. ej. el potenciómetro de carretera y el de MTB, o la misma pieza con
     *     nombres distintos), se muestra solo la que ha dado batería más recientemente, que es la de la bici
     *     que llevas. Lo que no se reconoce (pulso, radar, luces…) sale todo.
     *  3. Se ocultan los sensores que llevan más de 7 días sin dar batería (los de otra bici).
     * Con el ajuste «Baterías: ver todos los sensores» se ve la lista sin filtrar, para revisarla.
     */
    internal fun build(saved: SavedDevices, showAll: Boolean = Settings.batAll.value): List<DeviceBattery> {
        val raw = ArrayList<Entry>()
        for (d in saved.devices) {
            if (!d.enabled) continue
            val comps = d.components.orEmpty().filterValues { it.lastBattery != null }
            if (comps.isNotEmpty()) {
                for ((key, c) in comps) {
                    // Primero por el nombre de la pieza (FORK, SHOCK…); si no dice nada, por el del sensor
                    val (label, order) = classify(key).takeIf { it.second < 9 }
                        ?: classify(d.name).let { (l, o) -> if (o < 9) l to o else "${d.name} · $key".uppercase().take(18) to 9 }
                    val device = if (showAll) "${d.name} · $key · ${d.connectionType}" else d.name
                    val serial = c.serialNumber?.takeIf { it.isNotBlank() }
                    raw += Entry(DeviceBattery(label, device, c.lastBattery, c.lastBatteryUpdate, order), serial ?: "$label|${normalize(d.name)}")
                }
            } else if (d.details.lastBattery != null) {
                val (label, order) = classify(d.name)
                val device = if (showAll) "${d.name} · ${d.connectionType}" else d.name
                val serial = d.details.serialNumber?.takeIf { it.isNotBlank() }
                raw += Entry(DeviceBattery(label, device, d.details.lastBattery, d.details.lastBatteryUpdate, order), serial ?: "$label|${normalize(d.name)}")
            }
        }
        if (showAll) return raw.map { it.battery }.sortedWith(compareBy({ it.order }, { it.label }))

        // 1. Misma pieza física: una sola fila, con el dato más reciente
        val unique = raw.groupBy { it.identity }.values.map { g -> g.maxBy { it.battery.updatedMs ?: 0L }.battery }

        // 2. Una por clase conocida: la que ha dado batería más recientemente (la de la bici que llevas)
        val out = unique.groupBy { it.label }.values.flatMap { g ->
            if (g.size == 1 || g.first().order >= 9) g else listOf(g.maxBy { it.updatedMs ?: 0L })
        }
        // 3. Fuera los sensores que llevan más de 7 días sin dar batería: son de otra bici
        val now = System.currentTimeMillis()
        val inUse = out.filter { b -> b.updatedMs == null || now - b.updatedMs < STALE_MS }
        return inUse.sortedWith(compareBy({ it.order }, { it.label }))
    }

    private const val STALE_MS = 7 * 24 * 3600_000L

    /** Nombre sin lo que cambia entre emparejamientos de la misma pieza: (ANT+), BLE, números de canal… */
    internal fun normalize(name: String): String = name.lowercase()
        .replace(Regex("\\(.*?\\)"), " ")
        .replace(Regex("\\b(ant\\+?|ble|bluetooth|btle)\\b"), " ")
        .replace(Regex("[^a-z0-9áéíóúñ]+"), " ")
        .trim()

    /** Pone nombre corto y orden según el nombre del sensor o de la pieza. */
    internal fun classify(name: String): Pair<String, Int> {
        val n = name.lowercase()
        return when {
            listOf("fork", "horquilla", "sid ", "sid-", "zeb", "pike", "lyrik", "front susp").any { it in n } &&
                "luxe" !in n && "shock" !in n -> "HORQUILLA" to 0
            listOf("shock", "luxe", "amortig", "rear susp", "super deluxe").any { it in n } -> "AMORTIGUADOR" to 1
            listOf("reverb", "dropper", "seatpost", "tija").any { it in n } -> "TIJA" to 2
            // Antes que el cambio: un potenciómetro SRAM puede llevar «Eagle» en el nombre
            listOf("power", "quarq", "dzero", "potenc").any { it in n } -> "POTENCIÓMETRO" to 4
            listOf("front derailleur", "desviador").any { it in n } || n.split(" ", "_", "-").any { it == "fd" } -> "DESVIADOR" to 5
            listOf("derailleur", "transmission", "eagle", "shift", "cambio", "di2", "shimano", "ultegra", "dura-ace", "dura ace", "grx", "105").any { it in n } ||
                n.split(" ", "_", "-").any { it == "rd" } -> "CAMBIO" to 3
            listOf("radar", "varia", "rtl", "rct", "gardia", "magene", "l508", "rearvue", "hammerhead radar").any { it in n } -> "RADAR" to 6
            listOf("light", "luz", "flare", "ion ").any { it in n } -> "LUZ" to 7
            listOf("hrm", "heart", "pulso", "polar", "h10", "tickr").any { it in n } -> "PULSO" to 8
            else -> name.uppercase().take(18) to 9
        }
    }
}

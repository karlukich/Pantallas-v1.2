package com.carlos.karoopantallas.data

import android.content.Context
import android.content.SharedPreferences
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType.Field
import io.hammerhead.karooext.models.DataType.Type
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.StreamState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Una bajada: lo que se mide de principio a fin. */
data class Descent(
    val number: Int,
    val startMs: Long,
    val seconds: Int,
    /** metros recorridos */
    val distance: Double,
    /** metros bajados */
    val drop: Double,
    /** m/s */
    val maxSpeed: Double,
    /** % (negativo) */
    val maxGrade: Double,
    val pedalSeconds: Int,
    /** W de media cuando pedaleas */
    val pedalPower: Double?,
    /** segundos en OPEN / PEDAL / LOCK de horquilla y amortiguador (índice 0, 1, 2) */
    val front: IntArray,
    val rear: IntArray,
    /** cambios de posición de la suspensión durante la bajada */
    val faChanges: Int,
    /** frenadas fuertes estimadas (deceleración ≥ 2,5 m/s²) */
    val brakes: Int,
    val hrStart: Double?,
    val hrEnd: Double?,
    val hrMax: Double?,
    val startLat: Double?,
    val startLng: Double?,
    val endLat: Double?,
    val endLng: Double?,
    /** Mejor tiempo anterior en la misma bajada (de otras salidas), si la hay */
    val best: Int? = null,
) {
    val avgSpeed: Double get() = if (seconds > 0) distance / seconds else 0.0
    val avgGrade: Double get() = if (distance > 0) -drop / distance * 100 else 0.0
    val pedalPct: Double get() = if (seconds > 0) pedalSeconds * 100.0 / seconds else 0.0
    fun pct(a: IntArray, i: Int): Double? = a.sum().takeIf { it > 0 }?.let { a[i] * 100.0 / it }
}

data class DescentState(
    /** Bajada en curso (ya confirmada), o null */
    val current: Descent?,
    /** Bajadas terminadas en esta salida, la última al final */
    val done: List<Descent>,
    /** Deceleración del último segundo (m/s², ≥ 0) para el archivo FIT */
    val decel: Double,
) {
    companion object {
        val EMPTY = DescentState(null, emptyList(), 0.0)
    }
}

/**
 * Detecta las bajadas y mide en cada una: tiempo, distancia, desnivel, pendiente, velocidad media y máxima,
 * tiempo pedaleando y potencia, posición de Flight Attendant (OPEN / PEDAL / LOCK) y cambios, frenadas fuertes
 * estimadas por la caída de velocidad y pulso al empezar y al acabar.
 *
 * Detección: empieza a contar cuando la pendiente baja de −4 % yendo a más de 7 km/h; la bajada se confirma al
 * llevar 20 s y 30 m bajados; termina con 15 s seguidos de pendiente por encima de −2 % (o 30 s parado).
 * Las bajadas se guardan en el Karoo para compararlas con la misma bajada de otras salidas
 * (mismo inicio y final a menos de 150 m) y se escriben en el archivo FIT (ver [fitRecord] y [fitSession]).
 */
object Descents {
    private const val START_GRADE = -4.0
    private const val END_GRADE = -2.0
    private const val MIN_SPEED = 2.0
    private const val MIN_SECONDS = 20
    private const val MIN_DROP = 30.0
    private const val END_CALM = 15
    private const val END_STOPPED = 30
    private const val BRAKE_ON = 2.5
    private const val BRAKE_OFF = 1.0
    private const val SAME_PLACE_M = 150.0
    private const val MAX_HISTORY = 400

    private var job: Job? = null
    private var prefs: SharedPreferences? = null
    private var historyFile: File? = null
    private val lock = Any()

    @Volatile private var speed: Double? = null
    @Volatile private var grade: Double? = null
    @Volatile private var loss: Double? = null
    @Volatile private var cadence: Double? = null
    @Volatile private var power: Double? = null
    @Volatile private var hr: Double? = null
    @Volatile private var lat: Double? = null
    @Volatile private var lng: Double? = null
    @Volatile private var rideState: RideState? = null

    /** Lo que se va acumulando desde que empieza a bajar (aún sin confirmar o ya confirmada). */
    private class Pending(val startMs: Long, val lossStart: Double?, val lat: Double?, val lng: Double?, val hrStart: Double?) {
        var seconds = 0
        var distance = 0.0
        var integratedDrop = 0.0
        var maxSpeed = 0.0
        var maxGrade = 0.0
        var pedal = 0
        var pedalPower = 0.0
        val front = IntArray(3)
        val rear = IntArray(3)
        var lastFront: Int? = null
        var lastRear: Int? = null
        var changes = 0
        var brakes = 0
        var hrMax: Double? = null
        var calm = 0
        var stopped = 0
        var confirmed = false
    }

    private var pending: Pending? = null
    private val done = ArrayList<Descent>()
    private var prevSpeed: Double? = null
    private var braking = false
    private var decel = 0.0
    private var history: MutableList<JSONObject> = ArrayList()

    @Volatile private var snapshot = DescentState.EMPTY
    fun current(): DescentState = snapshot

    fun start(karoo: KarooSystemService, context: Context) {
        if (job != null) return
        prefs = context.applicationContext.getSharedPreferences("bajadas", Context.MODE_PRIVATE)
        historyFile = File(context.applicationContext.filesDir, "bajadas.json")
        loadHistory()
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            fun single(type: String, set: (Double?) -> Unit) = launch {
                karoo.streamDataFlow(type).collect { set((it as? StreamState.Streaming)?.dataPoint?.singleValue) }
            }
            single(Type.SPEED) { speed = it }
            single(Type.ELEVATION_GRADE) { grade = it }
            single(Type.ELEVATION_LOSS) { loss = it }
            single(Type.CADENCE) { cadence = it }
            single(Type.POWER) { power = it }
            single(Type.HEART_RATE) { hr = it }
            launch {
                karoo.streamDataFlow(Type.LOCATION).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values ?: return@collect
                    lat = v[Field.LOC_LATITUDE]
                    lng = v[Field.LOC_LONGITUDE]
                }
            }
            launch {
                karoo.consumerFlow<RideState>().collect { state ->
                    val prev = rideState
                    rideState = state
                    when {
                        prev == null -> if (state !is RideState.Idle) restore()
                        prev is RideState.Idle && state is RideState.Recording -> reset()
                        state is RideState.Idle && prev !is RideState.Idle -> finish(force = true)
                    }
                }
            }
            while (isActive) {
                delay(1000)
                try {
                    if (rideState is RideState.Recording) tick()
                    publish()
                } catch (e: Exception) {
                    Timber.e(e, "Bajadas: error")
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun reset() = synchronized(lock) {
        pending = null
        done.clear()
        prevSpeed = null
        braking = false
        prefs?.edit()?.clear()?.apply()
    }

    private fun tick() = synchronized(lock) {
        val v = speed ?: 0.0
        val g = grade
        // Deceleración del último segundo y frenadas fuertes (con histéresis para no contar dos veces la misma)
        val pv = prevSpeed
        decel = if (pv != null) max(0.0, pv - v) else 0.0
        prevSpeed = v

        var p = pending
        if (p == null) {
            if (g != null && g <= START_GRADE && v > MIN_SPEED) {
                p = Pending(System.currentTimeMillis(), loss, lat, lng, hr)
                pending = p
            } else {
                return@synchronized
            }
        }

        // Acumular
        p.seconds++
        p.distance += v
        if (g != null) p.integratedDrop += max(0.0, -g / 100.0 * v)
        p.maxSpeed = max(p.maxSpeed, v)
        if (g != null) p.maxGrade = min(p.maxGrade, g)
        val pw = power ?: 0.0
        if ((cadence ?: 0.0) > 20 || pw > 30) {
            p.pedal++
            p.pedalPower += pw
        }
        val fa = Suspension.current()
        val recentFa = System.currentTimeMillis() - fa.seenMs < 10_000
        fa.front?.takeIf { recentFa && it in 0..2 }?.let {
            p.front[it]++
            if (p.lastFront != null && p.lastFront != it) p.changes++
            p.lastFront = it
        }
        fa.rear?.takeIf { recentFa && it in 0..2 }?.let {
            p.rear[it]++
            if (p.lastRear != null && p.lastRear != it) p.changes++
            p.lastRear = it
        }
        if (!braking && decel >= BRAKE_ON) { p.brakes++; braking = true }
        if (braking && decel < BRAKE_OFF) braking = false
        hr?.let { h -> p.hrMax = max(p.hrMax ?: h, h) }

        // ¿Sigue bajando?
        p.calm = if (g == null || g > END_GRADE) p.calm + 1 else 0
        p.stopped = if (v < 1.0) p.stopped + 1 else 0
        if (!p.confirmed && p.seconds >= MIN_SECONDS && drop(p) >= MIN_DROP) p.confirmed = true
        // Sin confirmar: si deja de bajar pronto, era un repecho; se descarta
        if (!p.confirmed && (p.calm >= 6 || p.stopped >= 6)) { pending = null; return@synchronized }
        if (p.calm >= END_CALM || p.stopped >= END_STOPPED) finish(force = false)
    }

    private fun drop(p: Pending): Double {
        val l = loss
        return if (p.lossStart != null && l != null && l >= p.lossStart) l - p.lossStart else p.integratedDrop
    }

    /** Cierra la bajada en curso (si estaba confirmada la guarda). */
    private fun finish(force: Boolean) = synchronized(lock) {
        val p = pending ?: return@synchronized
        pending = null
        if (!p.confirmed && !(force && p.seconds >= MIN_SECONDS && drop(p) >= MIN_DROP)) return@synchronized
        // Quitar la cola tranquila del final (los segundos que hicieron falta para ver que se acababa)
        val tail = min(p.calm, p.seconds - 1).coerceAtLeast(0)
        val secs = p.seconds - tail
        val d = toDescent(p, done.size + 1, secs)
        val withBest = d.copy(best = bestFor(d))
        done.add(withBest)
        addToHistory(withBest)
        save()
    }

    private fun toDescent(p: Pending, number: Int, secs: Int = p.seconds) = Descent(
        number = number, startMs = p.startMs, seconds = secs,
        distance = p.distance, drop = drop(p), maxSpeed = p.maxSpeed, maxGrade = p.maxGrade,
        pedalSeconds = p.pedal, pedalPower = if (p.pedal > 0) p.pedalPower / p.pedal else null,
        front = p.front.copyOf(), rear = p.rear.copyOf(), faChanges = p.changes, brakes = p.brakes,
        hrStart = p.hrStart, hrEnd = hr, hrMax = p.hrMax,
        startLat = p.lat, startLng = p.lng, endLat = lat, endLng = lng,
    )

    private fun publish() {
        val st = synchronized(lock) {
            val cur = pending?.takeIf { it.confirmed }?.let { p ->
                val d = toDescent(p, done.size + 1)
                d.copy(best = bestFor(d, inProgress = true))
            }
            DescentState(cur, ArrayList(done), decel)
        }
        snapshot = st
    }

    // ---------- Comparar con otras salidas ----------
    private fun near(aLat: Double?, aLng: Double?, bLat: Double, bLng: Double): Boolean {
        if (aLat == null || aLng == null) return false
        return Weather.distanceKm(aLat, aLng, bLat, bLng) * 1000 <= SAME_PLACE_M
    }

    /**
     * Mejor tiempo de la misma bajada en salidas anteriores: mismo inicio (y, si ya ha terminado, mismo final).
     * Durante la bajada solo se mira el inicio.
     */
    private fun bestFor(d: Descent, inProgress: Boolean = false): Int? {
        val today = done.map { it.startMs }.toSet() + d.startMs
        return history.filter { h ->
            h.optLong("start") !in today &&
                near(d.startLat, d.startLng, h.optDouble("slat"), h.optDouble("slng")) &&
                (inProgress || near(d.endLat, d.endLng, h.optDouble("elat"), h.optDouble("elng")))
        }.minOfOrNull { it.optInt("secs") }
    }

    private fun addToHistory(d: Descent) {
        if (d.startLat == null || d.endLat == null) return
        history.add(JSONObject().apply {
            put("start", d.startMs); put("secs", d.seconds); put("drop", d.drop); put("dist", d.distance)
            put("vmax", d.maxSpeed); put("slat", d.startLat); put("slng", d.startLng); put("elat", d.endLat); put("elng", d.endLng)
        })
        while (history.size > MAX_HISTORY) history.removeAt(0)
        try {
            historyFile?.writeText(JSONArray(history).toString())
        } catch (e: Exception) {
            Timber.w(e, "Bajadas: no se pudo guardar el historial")
        }
    }

    private fun loadHistory() {
        try {
            val f = historyFile ?: return
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            history = (0 until arr.length()).map { arr.getJSONObject(it) }.toMutableList()
        } catch (e: Exception) {
            Timber.w(e, "Bajadas: historial ilegible, se empieza de cero")
            history = ArrayList()
        }
    }

    // ---------- Guardar la salida en curso (por si se reinicia la extensión) ----------
    private fun json(d: Descent) = JSONObject().apply {
        put("n", d.number); put("start", d.startMs); put("secs", d.seconds); put("dist", d.distance); put("drop", d.drop)
        put("vmax", d.maxSpeed); put("gmax", d.maxGrade); put("ped", d.pedalSeconds); put("pw", d.pedalPower ?: -1.0)
        put("f", JSONArray(d.front.toList())); put("r", JSONArray(d.rear.toList())); put("chg", d.faChanges); put("brk", d.brakes)
        put("hs", d.hrStart ?: -1.0); put("he", d.hrEnd ?: -1.0); put("hm", d.hrMax ?: -1.0)
        put("slat", d.startLat ?: 0.0); put("slng", d.startLng ?: 0.0); put("elat", d.endLat ?: 0.0); put("elng", d.endLng ?: 0.0)
        put("best", d.best ?: -1)
    }

    private fun save() {
        val e = prefs?.edit() ?: return
        e.putString("done", JSONArray(done.map { json(it) }).toString())
        e.putLong("saved", System.currentTimeMillis())
        e.apply()
    }

    private fun restore() = synchronized(lock) {
        val pr = prefs ?: return@synchronized
        if (System.currentTimeMillis() - pr.getLong("saved", 0L) > 12 * 3600_000L) return@synchronized
        try {
            val arr = JSONArray(pr.getString("done", "[]") ?: "[]")
            done.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                fun ints(k: String) = o.getJSONArray(k).let { a -> IntArray(3) { a.optInt(it, 0) } }
                fun opt(k: String) = o.optDouble(k).takeIf { it >= 0 }
                fun coord(k: String) = o.optDouble(k).takeIf { it != 0.0 }
                done.add(
                    Descent(
                        o.optInt("n"), o.optLong("start"), o.optInt("secs"), o.optDouble("dist"), o.optDouble("drop"),
                        o.optDouble("vmax"), o.optDouble("gmax"), o.optInt("ped"), opt("pw"), ints("f"), ints("r"),
                        o.optInt("chg"), o.optInt("brk"), opt("hs"), opt("he"), opt("hm"),
                        coord("slat"), coord("slng"), coord("elat"), coord("elng"), o.optInt("best").takeIf { it >= 0 },
                    ),
                )
            }
        } catch (e: Exception) {
            Timber.w(e, "Bajadas: no se pudo recuperar la salida en curso")
        }
    }

    // ---------- Archivo FIT ----------
    /** Valores para el registro de cada segundo: si es bajada, posición de la suspensión y deceleración. */
    fun fitRecord(): FitRecord {
        val st = snapshot
        val fa = Suspension.current()
        val recentFa = System.currentTimeMillis() - fa.seenMs < 10_000
        return FitRecord(
            inDescent = st.current != null,
            front = fa.front?.takeIf { recentFa && it in 0..2 },
            rear = fa.rear?.takeIf { recentFa && it in 0..2 },
            decel = st.decel,
        )
    }

    /** Resumen de la salida: número de bajadas, tiempo bajando, % en OPEN y frenadas. */
    fun fitSession(): FitSession? {
        val list = snapshot.done
        if (list.isEmpty()) return null
        val front = IntArray(3)
        list.forEach { d -> for (i in 0..2) front[i] += d.front[i] }
        val openPct = front.sum().takeIf { it > 0 }?.let { front[0] * 100.0 / it }
        return FitSession(list.size, list.sumOf { it.seconds }, list.sumOf { it.drop }, openPct, list.sumOf { it.brakes })
    }

    data class FitRecord(val inDescent: Boolean, val front: Int?, val rear: Int?, val decel: Double)
    data class FitSession(val count: Int, val seconds: Int, val drop: Double, val openPct: Double?, val brakes: Int)
}

package com.carlos.karoopantallas.data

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
import kotlin.math.abs

/** Un aviso del análisis de pedaleo: texto corto y si es para tener en cuenta (true) o solo informa. */
data class PedalTip(val text: String, val warn: Boolean)

data class PedalingState(
    /** % de la pierna izquierda en los últimos 60 s, y tu referencia */
    val balanceNow: Double?,
    val balanceRef: Double?,
    /** Efectividad del par y suavidad (I/D) en los últimos 60 s y referencias (media de I y D) */
    val teLeft: Double?, val teRight: Double?, val teRef: Double?,
    val psLeft: Double?, val psRight: Double?, val psRef: Double?,
    /** Cadencia de los últimos 60 s y la de referencia a potencia parecida */
    val cadenceNow: Double?, val cadenceRef: Double?,
    /** Segundos de pedaleo que lleva la referencia (se completa con 20 min) */
    val refSeconds: Int,
    val tips: List<PedalTip>,
    /** Efectividad media (I y D) cada 30 s de pedaleo, de la más antigua a la última (hasta 20 min) */
    val teHistory: List<Double> = emptyList(),
) {
    val refReady: Boolean get() = refSeconds >= Pedaling.REF_SECONDS
    companion object {
        val EMPTY = PedalingState(null, null, null, null, null, null, null, null, null, null, 0, emptyList())
    }
}

/**
 * Análisis de pedaleo para la pantalla 15. Con potenciómetro de doble lado (balance, efectividad del par y suavidad).
 *  - Referencia: tus valores medios pedaleando de verdad (> 80 W y > 50 rpm) entre el minuto 5 y el 25 de la salida.
 *  - Ahora: medias de los últimos 60 s pedaleando.
 *  - Avisos (lo útil es el cambio respecto a ti, no el valor suelto):
 *    balance más de 3 puntos fuera de tu referencia y de 53/47; efectividad que cae 5 puntos o más (fatiga técnica);
 *    una pierna con 8 puntos menos de efectividad que la otra; cadencia 8 rpm por debajo de tu referencia a
 *    potencia parecida; mucho par a menos de 70 rpm.
 */
object Pedaling {
    const val REF_SECONDS = 20 * 60
    private const val REF_START = 5 * 60
    private const val WINDOW = 60
    private const val MIN_W = 80.0
    private const val MIN_RPM = 50.0

    private var job: Job? = null
    private val lock = Any()

    @Volatile private var power: Double? = null
    @Volatile private var cadence: Double? = null
    @Volatile private var balance: Double? = null
    @Volatile private var teL: Double? = null
    @Volatile private var teR: Double? = null
    @Volatile private var psL: Double? = null
    @Volatile private var psR: Double? = null
    @Volatile private var rideState: RideState? = null

    private class Sample(val w: Double, val rpm: Double, val bal: Double?, val teL: Double?, val teR: Double?, val psL: Double?, val psR: Double?)

    private var pedalSeconds = 0
    private val window = ArrayDeque<Sample>()
    // Referencia: sumas y cuentas
    private val ref = DoubleArray(6)
    private val refN = IntArray(6)
    private var refSeconds = 0
    private var refWatts = 0.0
    private val history = ArrayDeque<Double>()
    private var histSum = 0.0
    private var histN = 0

    @Volatile private var snapshot = PedalingState.EMPTY
    fun current(): PedalingState = snapshot

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            fun single(type: String, set: (Double?) -> Unit) = launch {
                karoo.streamDataFlow(type).collect { set((it as? StreamState.Streaming)?.dataPoint?.singleValue) }
            }
            single(Type.POWER) { power = it }
            single(Type.CADENCE) { cadence = it }
            launch {
                karoo.streamDataFlow(Type.PEDAL_POWER_BALANCE).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values
                    balance = v?.get(Field.PEDAL_POWER_BALANCE_LEFT) ?: v?.values?.firstOrNull()
                }
            }
            launch {
                karoo.streamDataFlow(Type.TORQUE_EFFECTIVENESS).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values
                    teL = v?.get(Field.TORQUE_EFFECTIVENESS_LEFT); teR = v?.get(Field.TORQUE_EFFECTIVENESS_RIGHT)
                }
            }
            launch {
                karoo.streamDataFlow(Type.PEDAL_SMOOTHNESS).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values
                    psL = v?.get(Field.PEDAL_SMOOTHNESS_LEFT); psR = v?.get(Field.PEDAL_SMOOTHNESS_RIGHT)
                }
            }
            launch {
                karoo.consumerFlow<RideState>().collect { state ->
                    if (rideState is RideState.Idle && state is RideState.Recording) reset()
                    rideState = state
                }
            }
            while (isActive) {
                delay(1000)
                if (rideState is RideState.Recording) tick()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun reset() = synchronized(lock) {
        pedalSeconds = 0; window.clear(); ref.fill(0.0); refN.fill(0); refSeconds = 0; refWatts = 0.0
        history.clear(); histSum = 0.0; histN = 0
        snapshot = PedalingState.EMPTY
    }

    /** Valores fuera de rango (0 o > 100) se ignoran: algunos potenciómetros mandan 0 cuando no miden. */
    private fun ok(v: Double?) = v?.takeIf { it > 0 && it <= 100 }

    private fun tick() = synchronized(lock) {
        val w = power ?: return@synchronized
        val rpm = cadence ?: return@synchronized
        if (w < MIN_W || rpm < MIN_RPM) return@synchronized
        pedalSeconds++
        val smp = Sample(w, rpm, ok(balance), ok(teL), ok(teR), ok(psL), ok(psR))
        window.addLast(smp)
        while (window.size > WINDOW) window.removeFirst()

        // Histórico de la efectividad: una media cada 30 s de pedaleo
        mean2(smp.teL, smp.teR)?.let { histSum += it; histN++ }
        if (pedalSeconds % 30 == 0 && histN > 0) {
            history.addLast(histSum / histN); histSum = 0.0; histN = 0
            while (history.size > 40) history.removeFirst()
        }

        if (pedalSeconds > REF_START && refSeconds < REF_SECONDS) {
            refSeconds++
            refWatts += w
            listOf(smp.bal, smp.teL, smp.teR, smp.psL, smp.psR, smp.rpm).forEachIndexed { i, v ->
                if (v != null) { ref[i] += v; refN[i]++ }
            }
        }
        publish()
    }

    private fun avg(sel: (Sample) -> Double?): Double? {
        val xs = window.mapNotNull(sel)
        return if (xs.size >= 10) xs.average() else null
    }

    private fun refAvg(i: Int): Double? = if (refN[i] >= 60) ref[i] / refN[i] else null

    private fun mean2(a: Double?, b: Double?): Double? = when {
        a != null && b != null -> (a + b) / 2
        else -> a ?: b
    }

    private fun publish() {
        val bal = avg { it.bal }
        val tl = avg { it.teL }
        val tr = avg { it.teR }
        val pl = avg { it.psL }
        val pr = avg { it.psR }
        val rpm = avg { it.rpm }
        val watts = avg { it.w }
        val balRef = refAvg(0)
        val teRef = mean2(refAvg(1), refAvg(2))
        val psRef = mean2(refAvg(3), refAvg(4))
        val rpmRef = refAvg(5)
        val ready = refSeconds >= REF_SECONDS
        val refW = if (refSeconds > 0) refWatts / refSeconds else null

        val tips = ArrayList<PedalTip>()
        if (bal != null) {
            val off = abs(bal - 50) > 3 && (balRef == null || abs(bal - balRef) > 3)
            if (off) {
                val side = if (bal > 50) "izquierda" else "derecha"
                val pct = if (bal > 50) bal else 100 - bal
                tips += PedalTip("Balance ${pct.toInt()} % a la $side", true)
            }
        }
        val teNow = mean2(tl, tr)
        if (ready && teNow != null && teRef != null && teNow < teRef - 5) tips += PedalTip("Efectividad baja ${(teRef - teNow).toInt()} pts: fatiga técnica", true)
        if (tl != null && tr != null && abs(tl - tr) > 8) {
            val weak = if (tl < tr) "izquierda" else "derecha"
            tips += PedalTip("Pierna $weak menos efectiva (${abs(tl - tr).toInt()} pts)", true)
        }
        if (ready && rpm != null && rpmRef != null && watts != null && refW != null &&
            abs(watts - refW) / refW < 0.15 && rpm < rpmRef - 8
        ) tips += PedalTip("Cadencia ${(rpmRef - rpm).toInt()} rpm más baja que tu habitual", true)
        if (rpm != null && rpm < 70 && watts != null && refW != null && watts > refW * 1.1) tips += PedalTip("Mucho par a baja cadencia: sube rpm", true)
        if (tips.isEmpty()) tips += PedalTip(if (ready) "Pedaleo estable: como tu referencia" else "Tomando tu referencia (min 5 a 25)", false)

        snapshot = PedalingState(bal, balRef, tl, tr, teRef, pl, pr, psRef, rpm, rpmRef, refSeconds, tips.take(2), history.toList())
    }
}

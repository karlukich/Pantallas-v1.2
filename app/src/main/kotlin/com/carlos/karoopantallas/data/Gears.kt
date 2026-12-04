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
import kotlin.math.roundToInt

/** Uso del cambio en la salida: segundos en cada piñón y plato, cambios hechos y dientes aprendidos. */
data class GearsState(
    /** Segundos en cada posición del piñón (índice = posición − 1) */
    val rearSeconds: List<Int>,
    /** Segundos en cada plato (índice = posición − 1) */
    val frontSeconds: List<Int>,
    val shifts: Int,
    /** Dientes de cada piñón y plato que el Karoo ha ido dando (posición → dientes) */
    val rearTeeth: Map<Int, Int>,
    val frontTeeth: Map<Int, Int>,
) {
    companion object {
        val EMPTY = GearsState(emptyList(), emptyList(), 0, emptyMap(), emptyMap())
    }
}

/**
 * Sigue el cambio electrónico (Di2, AXS) mientras grabas: cuánto tiempo vas en cada piñón y plato y cuántas veces
 * cambias. Se pone a cero al empezar una salida nueva. También aprende los dientes de cada posición, para saber
 * cuál es el piñón grande y el plato pequeño y avisar del cruce de cadena.
 */
object Gears {
    private var job: Job? = null
    private val lock = Any()

    @Volatile private var front: Int? = null
    @Volatile private var rear: Int? = null
    @Volatile private var rideState: RideState? = null

    private val rearSec = IntArray(16)
    private val frontSec = IntArray(4)
    private var shifts = 0
    private var lastFront: Int? = null
    private var lastRear: Int? = null
    private val rearTeeth = HashMap<Int, Int>()
    private val frontTeeth = HashMap<Int, Int>()

    @Volatile private var snapshot = GearsState.EMPTY
    fun current(): GearsState = snapshot

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            launch {
                karoo.streamDataFlow(Type.SHIFTING_FRONT_GEAR).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values ?: return@collect
                    front = v[Field.SHIFTING_FRONT_GEAR]?.roundToInt()
                    val t = v[Field.SHIFTING_FRONT_GEAR_TEETH]?.roundToInt()
                    if (front != null && t != null && t > 0) synchronized(lock) { frontTeeth[front!!] = t }
                }
            }
            launch {
                karoo.streamDataFlow(Type.SHIFTING_REAR_GEAR).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values ?: return@collect
                    rear = v[Field.SHIFTING_REAR_GEAR]?.roundToInt()
                    val t = v[Field.SHIFTING_REAR_GEAR_TEETH]?.roundToInt()
                    if (rear != null && t != null && t > 0) synchronized(lock) { rearTeeth[rear!!] = t }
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
                publish()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun reset() = synchronized(lock) {
        rearSec.fill(0); frontSec.fill(0); shifts = 0; lastFront = null; lastRear = null
    }

    private fun tick() = synchronized(lock) {
        val f = front
        val r = rear
        if (r != null && r in 1..rearSec.size) rearSec[r - 1]++
        if (f != null && f in 1..frontSec.size) frontSec[f - 1]++
        if (r != null && lastRear != null && r != lastRear) shifts++
        if (f != null && lastFront != null && f != lastFront) shifts++
        lastRear = r ?: lastRear
        lastFront = f ?: lastFront
    }

    private fun publish() {
        snapshot = synchronized(lock) {
            val rUsed = rearSec.indexOfLast { it > 0 } + 1
            val fUsed = frontSec.indexOfLast { it > 0 } + 1
            GearsState(rearSec.take(rUsed), frontSec.take(fUsed), shifts, HashMap(rearTeeth), HashMap(frontTeeth))
        }
    }
}

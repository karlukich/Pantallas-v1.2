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

/**
 * Potencia media del puerto del Climber en el que estás (pantalla 5). Suma un dato por segundo mientras grabas y
 * el Climber da «distancia a la cima» (los segundos parado o sin pedalear cuentan como 0 W, como en la media
 * normal). Empieza de cero con cada puerto: cuando cambia el número de puerto, cuando la distancia desde la base
 * vuelve atrás o tras 30 s sin datos del Climber.
 */
object ClimbPower {
    private var job: Job? = null
    private val lock = Any()

    @Volatile private var power: Double? = null
    @Volatile private var fromBottom: Double? = null
    @Volatile private var number: Int? = null
    @Volatile private var lastClimbMs = 0L
    @Volatile private var rideState: RideState? = null

    private var sum = 0.0
    private var count = 0
    private var lastNumber: Int? = null
    private var lastFromBottom: Double? = null

    /** Media del puerto actual en W, o null si aún no hay datos. */
    fun average(): Double? = synchronized(lock) { if (count >= 5) sum / count else null }

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            launch {
                karoo.streamDataFlow(Type.POWER).collect { power = (it as? StreamState.Streaming)?.dataPoint?.singleValue }
            }
            launch {
                karoo.streamDataFlow(Type.DISTANCE_FROM_BOTTOM).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.singleValue
                    fromBottom = v
                    if (v != null) lastClimbMs = System.currentTimeMillis()
                }
            }
            launch {
                karoo.streamDataFlow(Type.CLIMB_NUMBER).collect {
                    number = (it as? StreamState.Streaming)?.dataPoint?.values?.get(Field.CLIMB_NUMBER)?.roundToInt()
                }
            }
            launch { karoo.consumerFlow<RideState>().collect { rideState = it } }
            while (isActive) {
                delay(1000)
                tick()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun tick() = synchronized(lock) {
        val now = System.currentTimeMillis()
        val inClimb = now - lastClimbMs < 5000
        if (now - lastClimbMs > 30_000) { reset(); return@synchronized }
        if (!inClimb || rideState !is RideState.Recording) return@synchronized
        val fb = fromBottom
        val n = number
        val restarted = (n != null && lastNumber != null && n != lastNumber) ||
            (fb != null && lastFromBottom != null && fb < lastFromBottom!! - 50)
        if (restarted) reset()
        lastNumber = n ?: lastNumber
        lastFromBottom = fb ?: lastFromBottom
        sum += power ?: 0.0
        count++
    }

    private fun reset() {
        sum = 0.0; count = 0; lastNumber = null; lastFromBottom = null
    }
}

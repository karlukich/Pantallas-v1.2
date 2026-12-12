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
import kotlinx.coroutines.launch

/**
 * Altitud de los últimos kilómetros (un punto cada 20 m recorridos), para el perfil de la pantalla 5 cuando no
 * hay puerto del Climber. Se borra al empezar una salida nueva.
 */
object Altitude {
    private const val STEP_M = 20.0
    private const val KEEP_M = 3000.0

    private var job: Job? = null
    private val lock = Any()
    @Volatile private var elevation: Double? = null
    @Volatile private var rideState: RideState? = null
    private val points = ArrayDeque<Pair<Double, Double>>()

    /** (distancia de la salida en m, altitud en m) de los últimos [meters] metros, del más antiguo al último. */
    fun recent(meters: Double): List<Pair<Double, Double>> = synchronized(lock) {
        val last = points.lastOrNull() ?: return emptyList()
        points.filter { it.first >= last.first - meters }
    }

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            launch {
                karoo.streamDataFlow(Type.PRESSURE_ELEVATION_CORRECTION).collect {
                    val v = (it as? StreamState.Streaming)?.dataPoint?.values ?: return@collect
                    elevation = v[Field.PRESSURE_ELEVATION] ?: v.values.firstOrNull()
                }
            }
            launch {
                karoo.consumerFlow<RideState>().collect { state ->
                    if (rideState is RideState.Idle && state is RideState.Recording) synchronized(lock) { points.clear() }
                    rideState = state
                }
            }
            karoo.streamDataFlow(Type.DISTANCE).collect {
                val d = (it as? StreamState.Streaming)?.dataPoint?.singleValue ?: return@collect
                val e = elevation ?: return@collect
                if (rideState !is RideState.Recording) return@collect
                synchronized(lock) {
                    val last = points.lastOrNull()
                    if (last == null || d - last.first >= STEP_M) {
                        points.addLast(d to e)
                        while (points.size > 2 && points.first().first < d - KEEP_M) points.removeFirst()
                    } else if (d < last.first) {
                        points.clear()
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

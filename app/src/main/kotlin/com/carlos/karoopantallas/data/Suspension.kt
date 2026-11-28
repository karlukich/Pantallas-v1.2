package com.carlos.karoopantallas.data

import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType.Field
import io.hammerhead.karooext.models.DataType.Type
import io.hammerhead.karooext.models.StreamState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Último estado conocido de Flight Attendant (para la barra lateral de MTB). */
data class SuspensionState(
    val front: Int? = null,
    val rear: Int? = null,
    val mode: Int? = null,
    val effortZone: Int? = null,
    /** Momento del último dato de Flight Attendant (ms) */
    val seenMs: Long = 0L,
)

/**
 * Escucha Flight Attendant siempre, esté en la pantalla que esté. Si hay datos de la suspensión es que vas en la
 * MTB, y en la MTB no llevas el radar: la franja de la derecha que se deja libre para el radar se usa entonces
 * para la barra lateral con el estado de la suspensión y las baterías (ajuste «MTB: barra lateral»).
 */
object Suspension {
    /** Sin datos de la suspensión durante este tiempo, se vuelve al modo normal (franja libre para el radar) */
    private const val ACTIVE_MS = 60_000L

    private var job: Job? = null
    @Volatile private var state = SuspensionState()

    fun current(): SuspensionState = state

    /** ¿Vas en la MTB con Flight Attendant (y la barra lateral está activada)? */
    fun active(now: Long = System.currentTimeMillis()): Boolean =
        Settings.mtbSidebar.value && state.seenMs > 0 && now - state.seenMs < ACTIVE_MS

    fun start(karoo: KarooSystemService) {
        if (job != null) return
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            fun watch(type: String, update: (Map<String, Double>) -> SuspensionState) = launch {
                karoo.streamDataFlow(type).collect { st ->
                    val values = (st as? StreamState.Streaming)?.dataPoint?.values ?: return@collect
                    state = update(values).copy(seenMs = System.currentTimeMillis())
                }
            }
            watch(Type.SUSPENSION_STATE_FRONT) { v -> state.copy(front = v[Field.SUSPENSION_STATE_FRONT]?.roundToInt()) }
            watch(Type.SUSPENSION_STATE_REAR) { v -> state.copy(rear = v[Field.SUSPENSION_STATE_REAR]?.roundToInt()) }
            watch(Type.SUSPENSION_MODE) { v ->
                state.copy(mode = v[Field.SUSPENSION_MODE]?.roundToInt(), effortZone = v[Field.SUSPENSION_EFFORT_ZONE]?.roundToInt())
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

package com.carlos.karoopantallas

import com.carlos.karoopantallas.data.Coach
import com.carlos.karoopantallas.data.Polyline
import com.carlos.karoopantallas.data.WindLayer
import com.carlos.karoopantallas.data.consumerFlow
import com.carlos.karoopantallas.data.RideTracker
import com.carlos.karoopantallas.data.RouteForecast
import com.carlos.karoopantallas.data.Settings
import com.carlos.karoopantallas.data.Stamina
import com.carlos.karoopantallas.data.Devices
import com.carlos.karoopantallas.data.Altitude
import com.carlos.karoopantallas.data.ClimbPower
import com.carlos.karoopantallas.data.Pedaling
import com.carlos.karoopantallas.data.Gears
import com.carlos.karoopantallas.data.Suspension
import com.carlos.karoopantallas.data.Descents
import com.carlos.karoopantallas.data.Theme
import com.carlos.karoopantallas.data.Weather
import com.carlos.karoopantallas.render.ClimberLayout
import com.carlos.karoopantallas.render.StaminaLayout
import com.carlos.karoopantallas.render.ResumenLayout
import com.carlos.karoopantallas.render.MtbLayout
import com.carlos.karoopantallas.render.BateriasLayout
import com.carlos.karoopantallas.render.BajadasLayout
import com.carlos.karoopantallas.render.CarreteraLayout
import com.carlos.karoopantallas.render.PedaleoLayout
import com.carlos.karoopantallas.render.TiempoLayout
import com.carlos.karoopantallas.render.RutaPrevistaLayout
import com.carlos.karoopantallas.render.VelocidadDistanciaCompactLayout
import com.carlos.karoopantallas.render.VientoCompactLayout
import com.carlos.karoopantallas.render.MarchaCompactLayout
import com.carlos.karoopantallas.render.EntrenoLayout
import com.carlos.karoopantallas.render.PotenciaLayout
import com.carlos.karoopantallas.render.PulsoLayout
import com.carlos.karoopantallas.render.RutaLayout
import com.carlos.karoopantallas.render.VelocidadLayout
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.models.HidePolyline
import io.hammerhead.karooext.models.InRideAlert
import io.hammerhead.karooext.models.MarkLap
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.MapEffect
import io.hammerhead.karooext.models.DeveloperField
import io.hammerhead.karooext.models.FieldValue
import io.hammerhead.karooext.models.FitEffect
import io.hammerhead.karooext.models.WriteToRecordMesg
import io.hammerhead.karooext.models.WriteToSessionMesg
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.ShowPolyline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import timber.log.Timber

/**
 * Gregario Karoo. Servicio que el Karoo descubre gracias al intent-filter del AndroidManifest.
 * El id "pantallas", el paquete y los typeId se mantienen del nombre anterior para que se instale encima
 * y las páginas ya configuradas sigan funcionando.
 * Registra las seis pantallas como campos de datos gráficos; el color lo decide el ajuste global.
 * Los typeId conservan el sufijo "-oscura" de versiones anteriores para que las páginas que ya
 * usaban las pantallas B sigan funcionando sin volver a configurarlas.
 * El id "pantallas" y los typeId deben coincidir con res/xml/extension_info.xml.
 */
class PantallasExtension : KarooExtension("pantallas", "1.29") {

    private val karooSystem by lazy { KarooSystemService(applicationContext) }

    override val types by lazy {
        listOf(
            "ruta" to RutaLayout,
            "velocidad" to VelocidadLayout,
            "potencia" to PotenciaLayout,
            "pulso" to PulsoLayout,
            "subida" to ClimberLayout,
            "entreno" to EntrenoLayout,
            "tiempo" to TiempoLayout,
            "plan-ruta" to RutaPrevistaLayout,
            "stamina" to StaminaLayout,
            "resumen" to ResumenLayout,
            "mtb" to MtbLayout,
            "baterias" to BateriasLayout,
            "bajadas" to BajadasLayout,
            "carretera" to CarreteraLayout,
            "pedaleo" to PedaleoLayout,
        ).map { (key, layout) -> PageScreen(karooSystem, extension, "$key-oscura", layout) } + listOf(
            // Campos pequeños para la página del mapa
            PageScreen(karooSystem, extension, "viento", VientoCompactLayout),
            PageScreen(karooSystem, extension, "velocidad-distancia", VelocidadDistanciaCompactLayout),
            PageScreen(karooSystem, extension, "marcha", MarchaCompactLayout),
        )
    }

    // ---------- Archivo FIT: datos de bajadas y Flight Attendant para analizarlos después (intervals.icu) ----------
    private val fitDescent = DeveloperField(0, 2, "bajada", "")                  // uint8: 1 = en bajada
    private val fitFront = DeveloperField(1, 2, "fa_horquilla", "")              // uint8: 0 open, 1 pedal, 2 lock
    private val fitRear = DeveloperField(2, 2, "fa_amortiguador", "")            // uint8
    private val fitDecel = DeveloperField(3, 136, "deceleracion", "m/s2")        // float32
    private val fitCount = DeveloperField(4, 132, "bajadas", "")                 // uint16
    private val fitTime = DeveloperField(5, 134, "tiempo_bajando", "s")          // uint32
    private val fitDrop = DeveloperField(6, 132, "desnivel_bajando", "m")        // uint16
    private val fitOpen = DeveloperField(7, 2, "pct_open_bajando", "%")          // uint8
    private val fitBrakes = DeveloperField(8, 132, "frenadas_bajando", "")       // uint16

    override fun startFit(emitter: Emitter<FitEffect>) {
        val job = CoroutineScope(Dispatchers.IO).launch {
            var n = 0
            while (isActive) {
                delay(1000)
                try {
                    val r = Descents.fitRecord()
                    val values = mutableListOf(
                        FieldValue(fitDescent, if (r.inDescent) 1.0 else 0.0),
                        FieldValue(fitDecel, r.decel),
                    )
                    r.front?.let { values += FieldValue(fitFront, it.toDouble()) }
                    r.rear?.let { values += FieldValue(fitRear, it.toDouble()) }
                    emitter.onNext(WriteToRecordMesg(values))
                    // El resumen de la sesión se reescribe cada 30 s (vale el último)
                    if (++n % 30 == 0) {
                        Descents.fitSession()?.let { s ->
                            val sv = mutableListOf(
                                FieldValue(fitCount, s.count.toDouble()),
                                FieldValue(fitTime, s.seconds.toDouble()),
                                FieldValue(fitDrop, s.drop),
                                FieldValue(fitBrakes, s.brakes.toDouble()),
                            )
                            s.openPct?.let { sv += FieldValue(fitOpen, it) }
                            emitter.onNext(WriteToSessionMesg(sv))
                        }
                    }
                } catch (e: Exception) {
                    Timber.e(e, "FIT: error escribiendo bajadas")
                }
            }
        }
        emitter.setCancellable { job.cancel() }
    }

    override fun onCreate() {
        super.onCreate()
        Settings.init(applicationContext)
        if (Timber.treeCount == 0) Timber.plant(Timber.DebugTree())
        karooSystem.connect { connected ->
            Timber.i("Gregario Karoo conectado: $connected")
            if (connected) {
                RideTracker.start(karooSystem)
                Theme.start(karooSystem, applicationContext)
                Coach.start(karooSystem)
                Weather.start(karooSystem)
                RouteForecast.start(karooSystem)
                Stamina.start(karooSystem, applicationContext)
                Devices.start(karooSystem)
                Suspension.start(karooSystem)
                Descents.start(karooSystem, applicationContext)
                Gears.start(karooSystem)
                Altitude.start(karooSystem)
                ClimbPower.start(karooSystem)
                Pedaling.start(karooSystem)
                watchBatteriesAtStart()
            }
        }
    }

    /** Al empezar una salida (pasados 30 s, para que los sensores manden su batería), avisa si alguna está baja. */
    private fun watchBatteriesAtStart() {
        CoroutineScope(Dispatchers.IO).launch {
            var prev: RideState? = null
            karooSystem.consumerFlow<RideState>().collect { state ->
                if (prev is RideState.Idle && state is RideState.Recording) {
                    launch {
                        delay(30_000)
                        val low = Devices.current().filter { it.low }
                        if (low.isNotEmpty()) {
                            val critical = low.any { it.level == 1 }
                            karooSystem.dispatch(
                                InRideAlert(
                                    id = "bateria",
                                    icon = R.drawable.ic_stamina,
                                    title = if (critical) "Batería crítica" else "Batería baja",
                                    detail = low.joinToString(", ") { it.label.lowercase().replaceFirstChar { c -> c.uppercase() } } +
                                        " · " + low.joinToString(", ") { it.device },
                                    autoDismissMs = 15_000L,
                                    backgroundColor = R.color.aviso_comer_fondo,
                                    textColor = R.color.aviso_texto,
                                ),
                            )
                        }
                    }
                }
                prev = state
            }
        }
    }

    /**
     * Acciones para los botones del mando (AXS, Di2…), que se asignan en los ajustes del Karoo:
     *  - «He comido»: apunta una ración de hidratos (ver [com.carlos.karoopantallas.data.Fuel.markEaten]).
     *  - «Marcar vuelta»: nueva vuelta en la actividad.
     */
    override fun onBonusAction(actionId: String) {
        when (actionId) {
            "comido" -> {
                val total = Coach.fuel.markEaten()
                karooSystem.dispatch(PlayBeepPattern(listOf(PlayBeepPattern.Tone(2500, 120))))
                karooSystem.dispatch(
                    InRideAlert(
                        id = "comido",
                        icon = R.drawable.ic_comer,
                        title = "Apuntado: ${Settings.fuelPortion.value} g",
                        detail = "Llevas $total g de hidratos en esta salida",
                        autoDismissMs = 5_000L,
                        backgroundColor = R.color.aviso_comer_fondo,
                        textColor = R.color.aviso_texto,
                    ),
                )
            }
            "vuelta" -> karooSystem.dispatch(MarkLap)
        }
    }

    /**
     * Capa de viento en el mapa: colorea la ruta cargada según te dará el viento previsto
     * (rojo de cara, ámbar lateral, verde a favor). Se recalcula al cambiar la ruta o la previsión
     * y se quita si no hay ruta, si el viento es flojo (< 8 km/h) o si se desactiva en ajustes.
     */
    override fun startMap(emitter: Emitter<MapEffect>) {
        val job = CoroutineScope(Dispatchers.IO).launch {
            var route: String? = null
            launch {
                karooSystem.consumerFlow<OnNavigationState>().collect { ev ->
                    route = (ev.state as? OnNavigationState.NavigationState.NavigatingRoute)?.routePolyline
                }
            }
            var shown = 0
            var lastKey = ""
            while (isActive) {
                val w = Weather.current()
                val r = route
                val on = Settings.windMap.value && r != null && w.windFrom != null && (w.windKmh ?: 0.0) >= com.carlos.karoopantallas.data.RoutePlan.MIN_WIND_KMH
                // La dirección se redondea a 10° para no redibujar por cambios mínimos
                val key = if (on) "${r.hashCode()}|${((w.windFrom ?: 0.0) / 10).roundToInt()}" else "off"
                if (key != lastKey) {
                    lastKey = key
                    for (i in 0 until shown) emitter.onNext(HidePolyline("viento-$i"))
                    shown = 0
                    if (on) {
                        try {
                            val pts = Polyline.decode(r!!, 5)
                            WindLayer.runs(pts, w.windFrom!!).forEachIndexed { i, run ->
                                emitter.onNext(ShowPolyline("viento-$i", Polyline.encode(run.points), run.color, 8))
                                shown = i + 1
                            }
                        } catch (e: Exception) {
                            Timber.e(e, "Capa de viento")
                        }
                    }
                }
                delay(15_000)
            }
        }
        emitter.setCancellable { job.cancel() }
    }

    override fun onDestroy() {
        RideTracker.stop()
        Theme.stop()
        Coach.stop()
        Weather.stop()
        RouteForecast.stop()
        Stamina.stop()
        Devices.stop()
        Suspension.stop()
        Descents.stop()
        Gears.stop()
        Altitude.stop()
        ClimbPower.stop()
        Pedaling.stop()
        karooSystem.disconnect()
        super.onDestroy()
    }
}

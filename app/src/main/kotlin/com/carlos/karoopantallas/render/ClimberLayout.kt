package com.carlos.karoopantallas.render

import android.graphics.Path
import com.carlos.karoopantallas.data.Altitude
import com.carlos.karoopantallas.data.ClimbPower
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.Polyline
import com.carlos.karoopantallas.data.Snapshot
import com.carlos.karoopantallas.render.Common.R
import com.carlos.karoopantallas.render.Painter.A
import io.hammerhead.karooext.models.DataType.Field
import io.hammerhead.karooext.models.DataType.Type
import io.hammerhead.karooext.models.OnNavigationState.NavigationState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 5 · Subida (Climber). De arriba abajo:
 *  - Línea de stamina (5 cuadrados, como en la pantalla 1).
 *  - Potencia (3 s) y pendiente actual, lo más grande.
 *  - Velocidad, pulso y W medios del puerto (sin puerto: pendiente media de los últimos 2 km).
 *  - Velocidad media (debajo de la velocidad) y lo que queda: km y metros hasta la cima (sin puerto: lo subido
 *    en los últimos 2 km).
 *  - Abajo, el perfil del puerto con su forma real (con ruta; sin ruta, una rampa con su media) en tramos de
 *    unos 500 m coloreados por pendiente, lo subido relleno, tu posición y una fila con el % de cada tramo.
 *    Sin puerto activo: perfil de los últimos 2 km.
 */
object ClimberLayout : Layout {
    override val types = listOf(
        Type.CLIMB_NUMBER, Type.DISTANCE_TO_TOP, Type.ELEVATION_TO_TOP,
        Type.DISTANCE_FROM_BOTTOM, Type.ELEVATION_FROM_BOTTOM,
        Type.ELEVATION_GRADE, Type.SPEED, Type.AVERAGE_SPEED,
        Type.SMOOTHED_3S_AVERAGE_POWER, Type.HEART_RATE,
    )
    override val navigation = true

    private const val PX = 18f
    private const val PY = 404f
    private const val PW = R - PX
    private const val PH = 122f
    private const val CELL_TOP = 530f
    private const val CELL_BOTTOM = 556f
    private const val AXIS = 576f
    /** Línea de «% hecho» y «cima en», más grande, debajo de las casillas */
    private const val BIG_AXIS = 594f
    private const val RECENT_M = 2000.0

    /** Perfil de la ruta ya decodificado (se guarda para no decodificarlo cada segundo) */
    private var cachedPolyline: String? = null
    private var cachedProfile: List<Pair<Double, Double>> = emptyList()

    private class Climb(val number: Int?, val total: Int?, val start: Double?, val length: Double, val gain: Double?, val grade: Double?)

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        Common.staminaLine(p, s, pal)
        val climb = currentClimb(s)
        val fromBottom = s.v(Type.DISTANCE_FROM_BOTTOM)
        val toTop = s.v(Type.DISTANCE_TO_TOP)
        val route = routeProfile(s)

        // Perfil: forma real (un punto cada ~20 m) y tramos de ~500 m para los colores y los %
        val recent = if (climb == null) Altitude.recent(RECENT_M) else emptyList()
        if (climb != null) {
            val n = (climb.length / 500.0).roundToInt().coerceIn(6, 14)
            val shape = if (route.size >= 2 && climb.start != null) {
                val steps = (climb.length / 20.0).roundToInt().coerceIn(n, 400)
                List(steps + 1) { i -> val d = climb.length * i / steps; d to elevationAt(route, climb.start + d) }
            } else {
                listOf(0.0 to 0.0, climb.length to (climb.gain ?: 0.0))
            }
            val pos = fromBottom?.let { (it / climb.length).coerceIn(0.0, 1.0) }
            profile(p, pal, shape, climb.length, n, pos)
            // Debajo del perfil, grande: % hecho a la izquierda y tiempo hasta la cima a la derecha
            val speed = s.v(Type.SPEED)
            val eta = if (toTop != null && speed != null && speed > 0.8) Fmt.duration(toTop / speed * 1000) else Fmt.NONE
            pos?.let {
                val nw = p.num("${(it * 100).roundToInt()}", PX, BIG_AXIS, 34f, pal.text)
                p.txt("% HECHO", PX + nw + 6f, BIG_AXIS, 17f, pal.unit)
            }
            val ew = p.num(eta, R, BIG_AXIS, 34f, pal.lime, A.R)
            p.txt("CIMA EN", R - ew - 8f, BIG_AXIS, 17f, pal.unit, A.R)
        } else if (recent.size >= 3) {
            val d0 = recent.first().first
            val len = recent.last().first - d0
            val n = (len / 250.0).roundToInt().coerceIn(2, 8)
            profile(p, pal, recent.map { (it.first - d0) to it.second }, len, n, 1.0)
            p.txt("-${Fmt.dec1(s.dist(len))} ${s.distUnit}", PX, AXIS, 16f, pal.unit)
            p.txt("AHORA", R, AXIS, 16f, pal.unit, A.R)
        } else {
            p.rect(PX, PY, R, PY + PH, pal.track)
            p.txt("SIN PUERTO ACTIVO", PX + PW / 2, PY + PH / 2 + 8f, 22f, pal.unit, A.C)
            p.txt("El perfil de los últimos 2 km sale al rodar", PX + PW / 2, AXIS, 16f, pal.unit, A.C)
        }

        // 1º · Lo más grande: potencia (3 s) y pendiente actual (32–168)
        val watts = s.v(Type.SMOOTHED_3S_AVERAGE_POWER)
        val pz = s.powerZone(watts)
        val pColor = pz?.let { pal.zone(it) } ?: pal.neutral
        p.rect(0f, 32f, 14f, 168f, pColor)
        p.txt("POTENCIA", 32f, 54f, 20f, pal.label)
        Common.heroWithZone(
            p, Fmt.int(watts), 32f, 164f, 126f, 1f, if (pz != null) pColor else pal.text,
            pz?.let { "Z${it + 1}" }, 40f, 92f, pColor,
            "W", 30f, 164f, pal.unit,
            // Cada dato tiene su mitad: con 4 cifras la potencia se encoge, no la pendiente
            gap = 8f, maxRight = 236f,
        )
        val g = s.v(Type.ELEVATION_GRADE)
        val gColor = pal.grade(g)
        p.txt("PENDIENTE", R, 54f, 20f, pal.label, A.R)
        val gText = Fmt.dec1(g)
        val pctW = if (g != null) p.txt("%", R, 164f, 28f, gColor, A.R) + 4f else 0f
        p.num(gText, R - pctW, 164f, p.fitNum(gText, 116f, R - pctW - 252f), gColor, A.R)

        // 2º · Velocidad, pulso y W medios del puerto (sin puerto: media de los últimos 2 km)
        val bpm = s.v(Type.HEART_RATE)
        val third = if (climb != null) {
            val avgW = ClimbPower.average()
            Triple("W MEDIOS", Fmt.int(avgW), s.powerZone(avgW)?.let { pal.zone(it) })
        } else {
            val avg = recentGrade(recent)
            Triple("MEDIA 2 KM", avg?.let { "${Fmt.dec1(it)}%" } ?: Fmt.NONE, avg?.let { pal.grade(it) })
        }
        row(p, pal, 204f, 284f, 82f, 19f, listOf(
            Triple("VEL. ${s.speedUnit}", Fmt.dec1(s.speed(s.v(Type.SPEED))), null),
            Triple("PULSO", Fmt.int(bpm), s.hrZone(bpm)?.let { pal.zone(it) }),
            third,
        ))

        // 3º · Media (debajo de la velocidad) y lo que queda hasta la cima (sin puerto: lo subido en 2 km)
        val media = Triple("MEDIA", Fmt.dec1(s.speed(s.v(Type.AVERAGE_SPEED))), pal.secondary)
        if (climb != null) {
            val elevLeft = s.v(Type.ELEVATION_TO_TOP)
            row(p, pal, 318f, 380f, 62f, 19f, listOf(
                media,
                Triple("QUEDAN ${s.distUnit.uppercase()}", toTop?.let { Fmt.dec1(s.dist(it)) } ?: Fmt.NONE, null),
                Triple("POR SUBIR ${s.elevUnit.uppercase()}", elevLeft?.let { Fmt.int(s.elev(it)) } ?: Fmt.NONE, null),
            ))
        } else {
            val gain = if (recent.size >= 2) recent.zipWithNext { a, b -> max(0.0, b.second - a.second) }.sum() else null
            row(p, pal, 318f, 380f, 62f, 19f, listOf(
                media,
                Triple("SUBIDO 2 KM", gain?.let { "${Fmt.int(s.elev(it))} ${s.elevUnit}" } ?: Fmt.NONE, null),
            ))
        }
    }

    /** Pendiente media de los últimos 2 km, o null. */
    private fun recentGrade(recent: List<Pair<Double, Double>>): Double? {
        if (recent.size < 2) return null
        val len = recent.last().first - recent.first().first
        return if (len > 100) (recent.last().second - recent.first().second) / len * 100 else null
    }

    /** Fila de [cells] datos repartidos de borde a borde: el primero a la izquierda, el último a la derecha. */
    private fun row(p: Painter, pal: Palette, labelBase: Float, valueBase: Float, size: Float, labelSize: Float, cells: List<Triple<String, String, Int?>>) {
        val n = cells.size
        val left = 32f
        val colW = (R - left) / n
        cells.forEachIndexed { i, (label, value, color) ->
            val (x, a) = when (i) {
                0 -> left to A.L
                n - 1 -> R to A.R
                else -> left + colW * i + colW / 2f to A.C
            }
            p.txt(label, x, labelBase, labelSize, pal.label, a)
            p.num(value, x, valueBase, p.fitNum(value, size, colW - 8f), color ?: pal.text, a)
        }
    }


    /** El puerto actual: datos del Karoo y, si hay ruta cargada, su posición y desnivel en la ruta. */
    private fun currentClimb(s: Snapshot): Climb? {
        val number = s.v(Type.CLIMB_NUMBER, Field.CLIMB_NUMBER)?.roundToInt()
        val total = s.v(Type.CLIMB_NUMBER, Field.TOTAL_CLIMBS)?.roundToInt()
        val fromBottom = s.v(Type.DISTANCE_FROM_BOTTOM)
        val toTop = s.v(Type.DISTANCE_TO_TOP)
        val climbs = when (val n = s.navigation) {
            is NavigationState.NavigatingRoute -> n.climbs
            is NavigationState.NavigatingToDestination -> n.climbs
            else -> emptyList()
        }
        val nav = number?.let { climbs.getOrNull(it - 1) }
        if (nav == null && (toTop == null || toTop <= 0)) return null
        val length = nav?.length ?: ((fromBottom ?: 0.0) + (toTop ?: 0.0))
        if (length <= 0) return null
        val gain = nav?.totalElevation
            ?: s.v(Type.ELEVATION_TO_TOP)?.let { it + (s.v(Type.ELEVATION_FROM_BOTTOM) ?: 0.0) }
        val grade = nav?.grade ?: gain?.let { it / length * 100 }
        return Climb(number, total ?: climbs.size.takeIf { it > 0 }, nav?.startDistance, length, gain, grade)
    }

    @Synchronized
    private fun routeProfile(s: Snapshot): List<Pair<Double, Double>> {
        val encoded = when (val n = s.navigation) {
            is NavigationState.NavigatingRoute -> n.routeElevationPolyline
            is NavigationState.NavigatingToDestination -> n.elevationPolyline
            else -> null
        } ?: return emptyList()
        if (encoded != cachedPolyline) {
            cachedProfile = try { Polyline.decode(encoded, 1) } catch (e: Exception) { emptyList() }
            cachedPolyline = encoded
        }
        return cachedProfile
    }

    /** Altitud en una distancia de la ruta, interpolando entre los puntos del perfil. */
    private fun elevationAt(points: List<Pair<Double, Double>>, d: Double): Double {
        if (d <= points.first().first) return points.first().second
        if (d >= points.last().first) return points.last().second
        var lo = 0
        var hi = points.lastIndex
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (points[mid].first <= d) lo = mid else hi = mid
        }
        val (d0, e0) = points[lo]
        val (d1, e1) = points[hi]
        return if (d1 > d0) e0 + (e1 - e0) * (d - d0) / (d1 - d0) else e0
    }

    /**
     * Perfil con su forma real ([shape]: metros desde el inicio y altitud) en [n] tramos iguales sobre [length] m:
     * cada tramo relleno del color de su pendiente media (lo que queda, más tenue), contorno por todos los puntos,
     * tu posición ([pos] de 0 a 1) y debajo una casilla por tramo con su %.
     */
    private fun profile(p: Painter, pal: Palette, shape: List<Pair<Double, Double>>, length: Double, n: Int, pos: Double?, remaining: String? = null) {
        if (shape.size < 2 || length <= 0) return
        val eMin = shape.minOf { it.second }
        val eMax = shape.maxOf { it.second }
        fun x(d: Double) = PX + (d / length).toFloat() * PW
        // Con «QUEDAN…» se deja hueco arriba para que el texto no pise el perfil
        val room = if (remaining != null) 34f else 22f
        fun y(e: Double) = PY + PH - 4f - if (eMax > eMin) ((e - eMin) / (eMax - eMin) * (PH - room)).toFloat() else 0f
        fun elevAt(d: Double) = elevationAt(shape, d)
        val segLen = length / n
        val segW = PW / n
        val bottom = PY + PH
        val posD = pos?.let { it * length }

        for (i in 0 until n) {
            val a = segLen * i
            val b = segLen * (i + 1)
            val grade = (elevAt(b) - elevAt(a)) / segLen * 100
            val color = pal.grade(grade)
            // Relleno siguiendo la forma: lo hecho opaco y lo que queda tenue
            fun piece(from: Double, to: Double, alpha: Float) {
                if (to <= from) return
                val path = Path().apply {
                    moveTo(x(from), bottom)
                    lineTo(x(from), y(elevAt(from)))
                    for (pt in shape) if (pt.first > from && pt.first < to) lineTo(x(pt.first), y(pt.second))
                    lineTo(x(to), y(elevAt(to)))
                    lineTo(x(to), bottom)
                    close()
                }
                p.path(path, color, alpha)
            }
            if (posD == null) piece(a, b, 0.55f) else {
                piece(a, min(b, posD), 1f)
                piece(max(a, posD), b, 0.55f)
            }
            val cx0 = PX + segW * i + 1f
            val cx1 = PX + segW * (i + 1) - 1f
            p.rect(cx0, CELL_TOP, cx1, CELL_BOTTOM, color)
            val label = if (segW >= 40f) Fmt.dec1(grade) else grade.roundToInt().toString()
            p.num(label, (cx0 + cx1) / 2f, CELL_BOTTOM - 6f, 19f, pal.bg, A.C)
        }
        // Recuadro en la casilla del tramo en el que estás
        if (pos != null) {
            val i = min(n - 1, (pos * n).toInt())
            val x0 = PX + segW * i - 1f
            val x1 = PX + segW * (i + 1) + 1f
            val t = CELL_TOP - 3f
            val b = CELL_BOTTOM + 3f
            val w = 3f
            p.rect(x0, t, x1, t + w, pal.text); p.rect(x0, b - w, x1, b, pal.text)
            p.rect(x0, t, x0 + w, b, pal.text); p.rect(x1 - w, t, x1, b, pal.text)
        }
        val outline = Path().apply {
            moveTo(x(shape[0].first), y(shape[0].second))
            for (pt in shape) lineTo(x(pt.first), y(pt.second))
        }
        p.line(outline, pal.text, 2f, 0.7f)

        if (posD != null) {
            val px = x(posD)
            if (pos < 1.0) {
                val dash = Path().apply { moveTo(px, PY); lineTo(px, bottom) }
                p.line(dash, pal.text, 2f, dash = true)
            }
            p.dot(min(px, R - 6f), y(elevAt(posD)), 6.5f, pal.text, pal.bg)
            // «QUEDAN 3,2 km · 232 m» arriba, a la derecha de tu posición (sobre lo que falta)
            if (remaining != null) {
                val w = p.wTxt(remaining, 22f)
                p.txt(remaining, min(px + 10f, R - w), PY + 18f, 22f, pal.text)
            }
        }
    }
}

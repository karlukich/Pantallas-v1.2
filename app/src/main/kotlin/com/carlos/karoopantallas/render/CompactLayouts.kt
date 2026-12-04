package com.carlos.karoopantallas.render

import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.Snapshot
import com.carlos.karoopantallas.render.Painter.A
import io.hammerhead.karooext.models.DataType.Type
import kotlin.math.min

/**
 * Campos pequeños para la página del mapa (o cualquier página con varios campos).
 * Se dibujan al tamaño real de la celda: el rótulo arriba a la izquierda, como los campos del Karoo.
 */
private object Cell {
    fun pad(p: Painter) = min(p.wPx, p.hPx) * 0.08f
    fun labelSize(p: Painter) = (p.hPx * 0.17f).coerceIn(14f, 30f)

    /**
     * Rótulo arriba a la izquierda y, opcionalmente, otro a la derecha. Si los dos no caben con
     * separación, se encogen juntos para no pisarse. Devuelve la base del rótulo.
     */
    fun header(p: Painter, pal: Palette, left: String, right: String? = null, rightColor: Int? = null): Float {
        val pad = pad(p)
        var ls = labelSize(p)
        if (right != null) {
            val gap = pad * 1.5f
            val need = p.wTxt(left, ls) + p.wTxt(right, ls) + gap
            val avail = p.wPx - pad * 2
            if (need > avail) ls *= (avail - gap) / (need - gap)
        }
        val base = pad + labelSize(p) * 0.8f
        p.txt(left, pad, base, ls, pal.label)
        if (right != null) p.txt(right, p.wPx - pad, base, ls, rightColor ?: pal.unit, A.R)
        return base
    }
}

/** Viento: flecha relativa a tu marcha, km/h y de cara / lateral / a favor. */
object VientoCompactLayout : Layout {
    override val types = emptyList<String>()
    override val compact = true

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        val w = s.weather
        val color = if (w.hasWind) Common.windColor(w, pal) else pal.text
        val top = Cell.header(p, pal, "VIENTO", w.side?.label, color)
        val pad = Cell.pad(p)
        val areaTop = top + pad * 0.5f
        val areaH = p.hPx - areaTop - pad
        val arrow = min(areaH, p.wPx * 0.35f)
        if (w.hasWind) Common.windArrow(p, w, pal, pad + arrow / 2f, areaTop + areaH / 2f, arrow)

        val v = Fmt.int(w.windKmh)
        val unitSize = Cell.labelSize(p)
        val unitW = p.wTxt("km/h", unitSize)
        val maxW = p.wPx - pad * 3 - arrow - unitW
        val size = p.fitNum(v, areaH * 0.9f / Painter.CAP, maxW)
        val base = areaTop + areaH / 2f + size * Painter.CAP / 2f
        p.txt("km/h", p.wPx - pad, base, unitSize, pal.unit, A.R)
        p.num(v, p.wPx - pad - unitW - pad * 0.4f, base, size, color, A.R)
    }
}

/** Velocidad actual y distancia en un solo campo: lado a lado si la celda es ancha, una sobre otra si es alta. */
object VelocidadDistanciaCompactLayout : Layout {
    override val types = listOf(Type.SPEED, Type.DISTANCE)
    override val compact = true

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        val pad = Cell.pad(p)
        val speed = Fmt.dec1(s.speed(s.v(Type.SPEED)))
        val dist = Fmt.dec1(s.dist(s.v(Type.DISTANCE)))
        val ls = Cell.labelSize(p)

        if (p.wPx >= p.hPx * 1.6f) {
            // Ancha: velocidad a la izquierda, distancia a la derecha
            val top = Cell.header(p, pal, "VELOCIDAD", "DISTANCIA")
            val areaTop = top + pad * 0.5f
            val areaH = p.hPx - areaTop - pad
            val half = (p.wPx - pad * 3) / 2f
            val us = ls * 0.9f
            val sw = p.wTxt(s.speedUnit, us)
            val dw = p.wTxt(s.distUnit, us)
            val sSize = p.fitNum(speed, areaH * 0.9f / Painter.CAP, half - sw - pad * 0.4f)
            val dSize = p.fitNum(dist, areaH * 0.9f / Painter.CAP, half - dw - pad * 0.4f)
            val size = min(sSize, dSize) // mismo tamaño para las dos cifras
            val b = areaTop + areaH / 2f + size * Painter.CAP / 2f
            val nw = p.num(speed, pad, b, size, pal.text)
            p.txt(s.speedUnit, pad + nw + pad * 0.4f, b, us, pal.unit)
            p.txt(s.distUnit, p.wPx - pad, b, us, pal.unit, A.R)
            p.num(dist, p.wPx - pad - dw - pad * 0.4f, b, size, pal.secondary, A.R)
        } else {
            // Alta: velocidad arriba, distancia abajo
            val rowH = (p.hPx - pad * 2) / 2f
            for ((i, item) in listOf(Triple("VELOCIDAD", speed, s.speedUnit), Triple("DISTANCIA", dist, s.distUnit)).withIndex()) {
                val y0 = pad + rowH * i
                val lb = y0 + ls * 0.8f
                p.txt(item.first, pad, lb, ls, pal.label)
                val areaH = rowH - ls - pad * 0.5f
                val us = ls * 0.9f
                val uw = p.wTxt(item.third, us)
                val size = p.fitNum(item.second, areaH * 0.9f / Painter.CAP, p.wPx - pad * 2.4f - uw)
                val b = y0 + rowH - pad * 0.3f
                p.txt(item.third, p.wPx - pad, b, us, pal.unit, A.R)
                p.num(item.second, p.wPx - pad - uw - pad * 0.4f, b, size, if (i == 0) pal.text else pal.secondary, A.R)
            }
        }
    }
}

/**
 * Marcha (Di2 / AXS): plato × piñón en dientes («50 × 17») o en posiciones («2 × 7») si el Karoo no conoce
 * los dientes; arriba a la derecha la posición en el cassette («7/12») o el aviso de batería baja del cambio;
 * abajo, si cabe, el cassette con el piñón actual iluminado.
 */
object MarchaCompactLayout : Layout {
    override val types = listOf(Type.SHIFTING_FRONT_GEAR, Type.SHIFTING_REAR_GEAR)
    override val compact = true

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        val pad = Cell.pad(p)
        fun f(type: String, field: String) = s.v(type, field)?.let { Math.round(it).toInt() }
        val front = f(Type.SHIFTING_FRONT_GEAR, io.hammerhead.karooext.models.DataType.Field.SHIFTING_FRONT_GEAR)
        val frontT = f(Type.SHIFTING_FRONT_GEAR, io.hammerhead.karooext.models.DataType.Field.SHIFTING_FRONT_GEAR_TEETH)
        val rear = f(Type.SHIFTING_REAR_GEAR, io.hammerhead.karooext.models.DataType.Field.SHIFTING_REAR_GEAR)
        val rearT = f(Type.SHIFTING_REAR_GEAR, io.hammerhead.karooext.models.DataType.Field.SHIFTING_REAR_GEAR_TEETH)
        val rearMax = f(Type.SHIFTING_REAR_GEAR, io.hammerhead.karooext.models.DataType.Field.SHIFTING_REAR_GEAR_MAX)

        // Batería del cambio baja: se avisa en la cabecera
        val lowShift = com.carlos.karoopantallas.data.Devices.current().firstOrNull { it.label == "CAMBIO" && it.low }
        val (right, rightColor) = when {
            lowShift != null -> "BAT ${if (lowShift.level == 1) "CRÍTICA" else "BAJA"}" to (if (lowShift.level == 1) pal.zone(4) else pal.zone(3))
            rear != null && rearMax != null -> "$rear/$rearMax" to pal.unit
            else -> null to null
        }
        val top = Cell.header(p, pal, "MARCHA", right, rightColor)

        val text = when {
            frontT != null && rearT != null -> "$frontT × $rearT"
            front != null && rear != null -> "$front × $rear"
            rear != null -> "$rear"
            else -> Fmt.NONE
        }
        val showCassette = rear != null && rearMax != null && rearMax in 2..14 && p.hPx > 140f
        val barH = if (showCassette) (p.hPx * 0.1f).coerceIn(8f, 18f) else 0f
        val areaTop = top + pad * 0.5f
        val areaH = p.hPx - areaTop - pad - (if (showCassette) barH + pad * 0.6f else 0f)
        val size = p.fitNum(text, areaH * 0.9f / Painter.CAP, p.wPx - pad * 2)
        val base = areaTop + areaH / 2f + size * Painter.CAP / 2f
        p.num(text, p.wPx / 2f, base, size, pal.text, A.C)

        if (showCassette) {
            val n = rearMax!!
            val gap = 3f
            val w = (p.wPx - pad * 2 - gap * (n - 1)) / n
            val y = p.hPx - pad - barH
            for (i in 1..n) {
                val x = pad + (i - 1) * (w + gap)
                p.rect(x, y, x + w, y + barH, if (i == rear) pal.lime else pal.track)
            }
        }
    }
}

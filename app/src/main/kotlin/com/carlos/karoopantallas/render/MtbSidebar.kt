package com.carlos.karoopantallas.render

import com.carlos.karoopantallas.data.DeviceBattery
import com.carlos.karoopantallas.data.Devices
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.SuspensionState
import com.carlos.karoopantallas.render.Painter.A
import kotlin.math.min

/**
 * Barra lateral de MTB («semáforo»): ocupa todo el alto de la franja de la derecha (433–478) que en carretera
 * se deja libre para el radar. De arriba abajo, bloques de color uno debajo de otro:
 *  - Horquilla (H) y amortiguador (A): bloque grande del color de la posición con la letra O / P / L; el modo
 *    (AUTO / MAN / OVR) en el pie del amortiguador.
 *  - Zona de esfuerzo de Flight Attendant, con su color.
 *  - Una franja por batería (H, A, T, C, P…) que se llena según la carga, del color de su estado.
 * Así, si algo se pone naranja o rojo se nota con el rabillo del ojo.
 */
object MtbSidebar {
    private const val X0 = 433f
    private const val X1 = 478f
    private const val W = X1 - X0
    private const val CX = (X0 + X1) / 2f
    private const val GAP = 4f

    fun draw(p: Painter, pal: Palette, fa: SuspensionState, showFa: Boolean, showBatteries: Boolean) {
        // Fondo propio y filete: la barra se distingue del contenido de la pantalla
        p.rect(X0 - 3f, 0f, Painter.W, Painter.H, pal.bg)
        p.rect(X0 - 3f, 0f, X0 - 1f, Painter.H, pal.track)
        val batteries = if (showBatteries) Devices.current().filter { it.order < 9 } else emptyList()
        // Con baterías, la suspensión ocupa algo más de la mitad; sin ellas, todo el alto
        val faBottom = when {
            !showFa -> 0f
            batteries.isEmpty() -> Painter.H
            else -> 400f
        }
        if (showFa) suspension(p, pal, fa, faBottom)
        if (batteries.isNotEmpty()) batteries(p, pal, batteries, if (showFa) faBottom + GAP else 0f)
    }

    private fun posColor(i: Int?, pal: Palette) = when (i) {
        0 -> pal.zone(1)
        1 -> pal.zone(2)
        2 -> pal.zone(4)
        else -> pal.track
    }

    private fun posLetter(i: Int?) = when (i) {
        0 -> "O"
        1 -> "P"
        2 -> "L"
        else -> Fmt.NONE
    }

    private fun suspension(p: Painter, pal: Palette, fa: SuspensionState, bottom: Float) {
        val zoneH = if (fa.effortZone != null) 56f else 0f
        val tileH = (bottom - zoneH - (if (zoneH > 0) GAP else 0f) - GAP) / 2f
        val mode = when (fa.mode) {
            0 -> "AUTO"
            1 -> "MAN"
            2 -> "OVR"
            null -> ""
            else -> "M${fa.mode}"
        }
        tile(p, pal, "H", fa.front, 0f, tileH, "")
        tile(p, pal, "A", fa.rear, tileH + GAP, tileH, mode)
        fa.effortZone?.let { z ->
            val top = 2 * (tileH + GAP)
            p.rect(X0, top, X1, top + zoneH, pal.zone((z - 1).coerceIn(0, 4)))
            p.txt("ESF", CX, top + 16f, 11f, pal.bg, A.C)
            p.num("Z$z", CX, top + 46f, 26f, pal.bg, A.C)
        }
    }

    /** Bloque de horquilla o amortiguador: pieza arriba, letra grande en medio y, opcional, el modo abajo. */
    private fun tile(p: Painter, pal: Palette, piece: String, pos: Int?, top: Float, h: Float, foot: String) {
        val known = pos in 0..2
        p.rect(X0, top, X1, top + h, posColor(pos, pal))
        val fg = if (known) pal.bg else pal.unit
        p.txt(piece, CX, top + 20f, 15f, fg, A.C)
        p.txt(posLetter(pos), CX, top + h / 2f + 16f, min(40f, h * 0.3f), fg, A.C)
        if (foot.isNotEmpty()) p.txt(foot, CX, top + h - 8f, 11f, fg, A.C)
    }

    /**
     * Una fila por batería: la letra de la pieza arriba y debajo 5 recuadros alargados, uno por nivel de carga;
     * se pintan tantos como nivel tenga (5 de 5, 3 de 5…), del color del estado, y el resto quedan en gris.
     */
    private fun batteries(p: Painter, pal: Palette, list: List<DeviceBattery>, top: Float) {
        val rowH = min(124f, (Painter.H - top) / list.size)
        val segGap = 2f
        val segW = (W - 4 * segGap) / 5f
        list.forEachIndexed { i, b ->
            val y = top + i * rowH
            val color = when (b.level) {
                5, 4 -> pal.zone(1)
                3 -> pal.zone(2)
                2 -> pal.zone(3)
                1 -> pal.zone(4)
                else -> pal.unit
            }
            val code = when (b.label) {
                "HORQUILLA" -> "H"
                "AMORTIGUADOR" -> "A"
                "TIJA" -> "T"
                "CAMBIO" -> "C"
                "POTENCIÓMETRO" -> "P"
                "DESVIADOR" -> "D"
                else -> b.label.take(1)
            }
            val letter = min(18f, rowH * 0.3f)
            p.txt(code, CX, y + letter + 1f, letter, if (b.low) color else pal.label, A.C)
            val segTop = y + letter + 5f
            val segBottom = y + rowH - 5f
            for (k in 0 until 5) {
                val x = X0 + k * (segW + segGap)
                p.rect(x, segTop, x + segW, segBottom, if (k < b.level) color else pal.track)
            }
        }
    }
}

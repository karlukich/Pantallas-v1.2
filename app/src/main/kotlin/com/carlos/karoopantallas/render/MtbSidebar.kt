package com.carlos.karoopantallas.render

import com.carlos.karoopantallas.data.Devices
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.SuspensionState
import com.carlos.karoopantallas.render.Painter.A

/**
 * Barra lateral de MTB: ocupa la franja de la derecha (433–478) que en carretera se deja libre para el radar.
 * Arriba, Flight Attendant: posición de horquilla (H) y amortiguador (A) con su color, modo y zona de esfuerzo.
 * Abajo, baterías de horquilla, amortiguador, tija, cambio, potenciómetro… en 5 tramos.
 */
object MtbSidebar {
    private const val X0 = 433f
    private const val X1 = 478f
    private const val CX = (X0 + X1) / 2f

    fun draw(p: Painter, pal: Palette, fa: SuspensionState, showFa: Boolean, showBatteries: Boolean) {
        // Fondo propio: la barra se distingue del contenido de la pantalla
        p.rect(X0 - 3f, 0f, Painter.W, Painter.H, pal.bg)
        p.rect(X0 - 3f, 0f, X0 - 1f, Painter.H, pal.track)
        var y = 0f
        if (showFa) y = suspension(p, pal, fa)
        if (showBatteries) batteries(p, pal, y)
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
        else -> "–"
    }

    /** Devuelve dónde acaba lo dibujado. */
    private fun suspension(p: Painter, pal: Palette, fa: SuspensionState): Float {
        p.txt("FA", CX, 18f, 14f, pal.unit, A.C)
        tile(p, pal, "H", fa.front, 24f)
        tile(p, pal, "A", fa.rear, 92f)
        val (mode, color) = when (fa.mode) {
            0 -> "AUTO" to pal.lime
            1 -> "MAN" to pal.unit
            2 -> "OVR" to pal.zone(3)
            null -> Fmt.NONE to pal.unit
            else -> "M${fa.mode}" to pal.zone(4)
        }
        p.txt(mode, CX, 176f, 14f, color, A.C)
        fa.effortZone?.let { z -> p.num("Z$z", CX, 204f, 26f, pal.zone((z - 1).coerceIn(0, 4)), A.C) }
        p.rect(X0, 216f, X1, 218f, pal.track)
        return 218f
    }

    /** Recuadro con la posición: letra grande (O / P / L) sobre el color de la posición y la pieza encima. */
    private fun tile(p: Painter, pal: Palette, piece: String, pos: Int?, top: Float) {
        p.txt(piece, CX, top + 14f, 14f, pal.label, A.C)
        val color = posColor(pos, pal)
        p.rect(X0, top + 20f, X1, top + 64f, color)
        p.txt(posLetter(pos), CX, top + 53f, 28f, if (pos in 0..2) pal.bg else pal.unit, A.C)
    }

    private fun batteries(p: Painter, pal: Palette, top: Float) {
        val list = Devices.current().filter { it.order < 9 }
        p.txt("BAT", CX, top + 22f, 14f, pal.unit, A.C)
        if (list.isEmpty()) {
            p.txt(Fmt.NONE, CX, top + 50f, 16f, pal.unit, A.C)
            return
        }
        val rowH = minOf(44f, (Painter.H - top - 32f) / list.size)
        list.forEachIndexed { i, b ->
            val y = top + 32f + i * rowH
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
            p.txt(code, CX, y + 14f, 16f, if (b.low) color else pal.label, A.C)
            // 5 tramos en horizontal debajo de la letra
            val segW = 7f
            val gap = 2f
            val bx = CX - (5 * segW + 4 * gap) / 2f
            for (s in 0 until 5) {
                val sx = bx + s * (segW + gap)
                p.rect(sx, y + 20f, sx + segW, y + 30f, if (s < b.level) color else pal.track)
            }
        }
    }
}

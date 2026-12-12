package com.carlos.karoopantallas.render

import android.graphics.Path
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.PedalingState
import com.carlos.karoopantallas.data.Pedaling
import com.carlos.karoopantallas.data.Snapshot
import com.carlos.karoopantallas.render.Common.R
import com.carlos.karoopantallas.render.Painter.A
import io.hammerhead.karooext.models.DataType.Type
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 15 · Pedaleo (potenciómetro de doble lado, p. ej. Ultegra R8100-P), en gráfico:
 *  - Línea de stamina; potencia (color de zona), cadencia y par.
 *  - Balance: medio reloj con una aguja que se inclina hacia la pierna que más empuja (franja verde = 48–52 %) y la
 *    marca de tu referencia.
 *  - Una rueda por pierna: anillo exterior = efectividad del par, interior = suavidad, cifra de efectividad en el
 *    centro y la marca de tu referencia en el anillo. La pierna que queda 8 puntos por debajo, en naranja.
 *  - Línea de la efectividad de los últimos 20 min con tu referencia (para ver la fatiga técnica).
 *  - Avisos del análisis ([Pedaling]).
 */
object PedaleoLayout : Layout {
    override val types = listOf(Type.SMOOTHED_3S_AVERAGE_POWER, Type.CADENCE, Type.SMOOTHED_3S_AVERAGE_TORQUE, Type.TORQUE)

    private const val L = 32f
    private const val MID = (L + R) / 2f

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        Common.staminaLine(p, s, pal)
        val st = Pedaling.current()

        // Potencia · cadencia · par
        val watts = s.v(Type.SMOOTHED_3S_AVERAGE_POWER)
        val pz = s.powerZone(watts)
        val pColor = pz?.let { pal.zone(it) } ?: pal.neutral
        p.rect(0f, 32f, 14f, 128f, pColor)
        val torque = s.v(Type.SMOOTHED_3S_AVERAGE_TORQUE) ?: s.v(Type.TORQUE)
        val rpm = s.v(Type.CADENCE)
        val rpmColor = st.cadenceRef?.let { ref -> rpm?.let { if (it < ref - 8) pal.zone(3) else null } }
        Common.row3(p, pal, 52f, 124f, 78f, listOf(
            Triple("POTENCIA", Fmt.int(watts), if (pz != null) pColor else null),
            Triple("CADENCIA", Fmt.int(rpm), rpmColor),
            Triple("PAR Nm", Fmt.int(torque), null),
        ))

        balanceGauge(p, pal, st.balanceNow, st.balanceRef, 268f)
        legs(p, pal, st, 386f)
        trend(p, pal, st, 474f)
        tips(p, pal, st, 560f)
    }

    private fun rad(deg: Float) = Math.toRadians(deg.toDouble())

    /** Medio reloj: aguja hacia la pierna que más empuja (±10 puntos = tumbada), franja verde 48–52 %. */
    private fun balanceGauge(p: Painter, pal: Palette, left: Double?, ref: Double?, cy: Float) {
        val r = 88f
        p.txt("BALANCE", L, cy - r + 6f, 18f, pal.label)
        // Ángulo (grados, 0 = derecha, sentido horario): 270 arriba; izquierda > 50 → aguja a la izquierda
        fun angle(l: Double) = (270.0 - (l - 50.0) * 9.0).coerceIn(180.0, 360.0).toFloat()
        p.arc(MID, cy, r, 180f, 180f, pal.track, 16f)
        p.arc(MID, cy, r, angle(52.0), angle(48.0) - angle(52.0), pal.zone(1), 16f)
        ref?.let {
            val a = rad(angle(it))
            p.line(MID + (r + 12f) * cos(a).toFloat(), cy + (r + 12f) * sin(a).toFloat(),
                MID + (r + 22f) * cos(a).toFloat(), cy + (r + 22f) * sin(a).toFloat(), pal.lime, 4f)
        }
        if (left == null) {
            p.txt("Sin datos de balance", MID, cy - 10f, 16f, pal.unit, A.C)
            return
        }
        val off = abs(left - 50) > 3
        val color = if (off) pal.zone(3) else pal.text
        val a = rad(angle(left))
        p.line(MID, cy, MID + (r - 4f) * cos(a).toFloat(), cy + (r - 4f) * sin(a).toFloat(), color, 6f)
        p.dot(MID, cy, 9f, color, pal.bg)
        // Cifras a los lados
        val right = 100 - left
        val lColor = if (off && left > 50) pal.zone(3) else pal.text
        val rColor = if (off && right > 50) pal.zone(3) else pal.text
        val lw = p.txt("I ", L, cy, 18f, pal.unit)
        val nw = p.num("${left.roundToInt()}", L + lw, cy, 40f, lColor)
        p.txt("%", L + lw + nw + 2f, cy, 16f, lColor)
        val pw = p.txt("%", R, cy, 16f, rColor, A.R)
        val rw = p.num("${right.roundToInt()}", R - pw - 2f, cy, 40f, rColor, A.R)
        p.txt("D ", R - pw - 2f - rw, cy, 18f, pal.unit, A.R)
    }

    /** Dos ruedas: exterior efectividad, interior suavidad; cifra de efectividad en el centro. */
    private fun legs(p: Painter, pal: Palette, st: PedalingState, cy: Float) {
        if (st.teLeft == null && st.teRight == null && st.psLeft == null && st.psRight == null) {
            p.txt("Tu potenciómetro no envía efectividad ni suavidad", MID, cy, 17f, pal.unit, A.C)
            return
        }
        fun wheel(cx: Float, side: String, te: Double?, ps: Double?, otherTe: Double?) {
            val weak = te != null && otherTe != null && otherTe - te > 8
            val c = if (weak) pal.zone(3) else pal.zone(1)
            val ro = 58f
            val ri = 40f
            p.arc(cx, cy, ro, 0f, 360f, pal.track, 13f)
            if (te != null) p.arc(cx, cy, ro, -90f, (te / 100.0 * 360).toFloat(), c, 13f)
            p.arc(cx, cy, ri, 0f, 360f, pal.track, 8f)
            if (ps != null) p.arc(cx, cy, ri, -90f, (ps / 100.0 * 360).toFloat(), pal.zone(0), 8f)
            st.teRef?.let {
                val a = rad((-90.0 + it / 100.0 * 360).toFloat())
                p.line(cx + (ro - 10f) * cos(a).toFloat(), cy + (ro - 10f) * sin(a).toFloat(),
                    cx + (ro + 10f) * cos(a).toFloat(), cy + (ro + 10f) * sin(a).toFloat(), pal.lime, 3f)
            }
            p.num(Fmt.int(te), cx, cy + 8f, 32f, if (weak) pal.zone(3) else pal.text, A.C)
            p.txt("efect.", cx, cy + 24f, 12f, pal.unit, A.C)
            p.txt(side, cx, cy - ro - 12f, 17f, pal.label, A.C)
            p.txt("suav. ${Fmt.int(ps)}", cx, cy + ro + 24f, 15f, pal.unit, A.C)
        }
        wheel(MID - 100f, "PIERNA I", st.teLeft, st.psLeft, st.teRight)
        wheel(MID + 100f, "PIERNA D", st.teRight, st.psRight, st.teLeft)
    }

    /** Efectividad de los últimos 20 min (un punto cada 30 s) con tu referencia en línea discontinua. */
    private fun trend(p: Painter, pal: Palette, st: PedalingState, top: Float) {
        val h = 48f
        p.txt("EFECTIVIDAD 20 MIN", L, top + 14f, 15f, pal.label)
        st.teRef?.let { p.txt("ref. ${it.roundToInt()} %", R, top + 14f, 15f, pal.unit, A.R) }
        val y0 = top + 22f
        val y1 = y0 + h
        p.rect(L, y1, R, y1 + 2f, pal.track)
        val hist = st.teHistory
        if (hist.size < 2) {
            p.txt("Se dibuja a medida que pedaleas", MID, y0 + h / 2f + 6f, 15f, pal.unit, A.C)
            return
        }
        val ref = st.teRef
        val lo = (listOfNotNull(hist.minOrNull(), ref).minOrNull() ?: 0.0) - 3
        val hi = (listOfNotNull(hist.maxOrNull(), ref).maxOrNull() ?: 100.0) + 3
        fun y(v: Double) = y1 - ((v - lo) / (hi - lo)).toFloat() * h
        val step = (R - L) / 39f
        val x0 = R - step * (hist.size - 1)
        ref?.let {
            val d = Path().apply { moveTo(L, y(it)); lineTo(R, y(it)) }
            p.line(d, pal.lime, 2f, dash = true)
        }
        val line = Path().apply {
            moveTo(x0, y(hist[0]))
            hist.forEachIndexed { i, v -> lineTo(x0 + step * i, y(v)) }
        }
        val last = hist.last()
        val drop = ref != null && last < ref - 5
        p.line(line, if (drop) pal.zone(3) else pal.text, 3f)
        p.dot(R, y(last), 5f, if (drop) pal.zone(3) else pal.text, pal.bg)
    }

    /** Hasta 2 avisos; los que piden atención con un cuadro naranja delante. */
    private fun tips(p: Painter, pal: Palette, st: PedalingState, top: Float) {
        st.tips.forEachIndexed { i, t ->
            val base = top + 14f + i * 28f
            val color = if (t.warn) pal.zone(3) else pal.unit
            if (t.warn) p.rect(L, base - 15f, L + 11f, base - 4f, color)
            val x = if (t.warn) L + 20f else L
            var text = t.text
            while (text.length > 8 && p.wTxt(text, 20f) > R - x) text = text.dropLast(2) + "…"
            p.txt(text, x, base, 20f, if (t.warn) pal.text else pal.unit)
        }
        if (!st.refReady && st.tips.size < 2) {
            p.txt("Referencia: ${st.refSeconds / 60} de ${Pedaling.REF_SECONDS / 60} min", L, top + 42f, 15f, pal.unit)
        }
    }
}

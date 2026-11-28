package com.carlos.karoopantallas.render

import com.carlos.karoopantallas.data.Descent
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.Snapshot
import com.carlos.karoopantallas.render.Common.R
import com.carlos.karoopantallas.render.Painter.A
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 13 · Bajadas. Durante una bajada: tiempo, mejor tiempo en la misma bajada, velocidad media y máxima, pendiente,
 * pedaleo, frenadas fuertes, pulso y uso de la suspensión (OPEN / PEDAL / LOCK). Fuera de las bajadas: la lista
 * de bajadas de la salida, con la diferencia con tu mejor tiempo, y el total. Los cálculos están en
 * [com.carlos.karoopantallas.data.Descents].
 */
object BajadasLayout : Layout {
    override val types = emptyList<String>()

    private const val L = 18f

    private fun mmss(s: Int): String = "${s / 60}:${(s % 60).toString().padStart(2, '0')}"

    private fun delta(d: Descent): Pair<String, Boolean>? {
        val b = d.best ?: return null
        val diff = d.seconds - b
        return (if (diff > 0) "+$diff s" else if (diff < 0) "-${abs(diff)} s" else "= mejor") to (diff <= 0)
    }

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        val st = s.descents
        val cur = st.current
        if (cur != null) live(p, s, pal, cur) else list(p, s, pal, st.done)
    }

    // ---------- Durante la bajada ----------
    private fun live(p: Painter, s: Snapshot, pal: Palette, d: Descent) {
        val gColor = pal.grade(-d.avgGrade)
        p.rect(0f, 0f, 14f, 230f, gColor)
        p.txt("BAJADA ${d.number}", 32f, 29f, 22f, pal.label)
        val uw = p.txt(s.elevUnit, R, 29f, 18f, pal.unit, A.R)
        p.num("-${Fmt.int(s.elev(d.drop))}", R - uw - 4f, 29f, 30f, pal.text, A.R)

        p.num(mmss(d.seconds), 32f, 175f, 150f, pal.text)
        d.best?.let {
            val bw = p.txt("MEJOR", 32f, 215f, 18f, pal.unit)
            p.num(mmss(it), 32f + bw + 8f, 215f, 34f, pal.lime)
        } ?: p.txt("PRIMERA VEZ AQUÍ", 32f, 215f, 18f, pal.unit)

        Common.row3(p, pal, 257f, 320f, 64f, listOf(
            Triple("MEDIA ${s.speedUnit}", Fmt.dec1(s.speed(d.avgSpeed)), null),
            Triple("MÁX", Fmt.dec1(s.speed(d.maxSpeed)), null),
            Triple("PENDIENTE", "${Fmt.dec1(d.avgGrade)} %", gColor),
        ))
        Common.row3(p, pal, 357f, 415f, 54f, listOf(
            Triple("PEDALEO", "${d.pedalPct.roundToInt()} %", null),
            Triple("FRENADAS", "${d.brakes}", if (d.brakes > 0) pal.zone(3) else null),
            Triple("PULSO MÁX", Fmt.int(d.hrMax), s.hrZone(d.hrMax)?.let { pal.zone(it) }),
        ))
        suspension(p, pal, d, 430f)
    }

    /** Barras de uso de horquilla (H) y amortiguador (A): parte en OPEN, PEDAL y LOCK. */
    private fun suspension(p: Painter, pal: Palette, d: Descent, top: Float) {
        p.txt("SUSPENSIÓN", 32f, top + 22f, 20f, pal.label)
        if (d.front.sum() == 0 && d.rear.sum() == 0) {
            p.txt("Sin datos de Flight Attendant", 32f, top + 70f, 18f, pal.unit)
            return
        }
        p.txt("CAMBIOS ${d.faChanges}", R, top + 22f, 18f, pal.unit, A.R)
        bar(p, pal, "H", d.front, top + 36f)
        bar(p, pal, "A", d.rear, top + 92f)
    }

    private fun bar(p: Painter, pal: Palette, piece: String, a: IntArray, top: Float) {
        p.txt(piece, 32f, top + 33f, 22f, pal.label)
        val left = 60f
        val h = 44f
        val total = a.sum()
        if (total == 0) {
            p.rect(left, top, R, top + h, pal.track)
            return
        }
        val names = listOf("O", "P", "L")
        val colors = listOf(pal.zone(1), pal.zone(2), pal.zone(4))
        var x = left
        for (i in 0..2) {
            if (a[i] == 0) continue
            val w = (R - left) * a[i] / total
            p.rect(x, top, x + w, top + h, colors[i])
            val pct = a[i] * 100 / total
            if (w > 56f) p.txt("${names[i]} $pct %", x + 8f, top + 29f, 18f, pal.bg)
            else if (w > 22f) p.txt(names[i], x + w / 2f, top + 29f, 18f, pal.bg, A.C)
            x += w
        }
    }

    // ---------- Fuera de las bajadas: lista ----------
    private fun list(p: Painter, s: Snapshot, pal: Palette, done: List<Descent>) {
        p.txt("BAJADAS DE HOY", 32f, 29f, 22f, pal.label)
        p.num("${done.size}", R, 31f, 32f, pal.text, A.R)
        if (done.isEmpty()) {
            p.txt("Aún no hay bajadas", 240f, 260f, 26f, pal.unit, A.C)
            p.txt("Cuentan desde 20 s seguidos y 30 m bajados", 240f, 300f, 18f, pal.unit, A.C)
            p.txt("con pendiente de -4 % o más.", 240f, 326f, 18f, pal.unit, A.C)
            return
        }
        p.txt("TIEMPO", 32f, 66f, 18f, pal.unit)
        p.txt("DESNIVEL", 229.5f, 66f, 18f, pal.unit, A.C)
        p.txt("MEDIA ${s.speedUnit}", R, 66f, 18f, pal.unit, A.R)
        val rows = done.takeLast(6).reversed()
        rows.forEachIndexed { i, d ->
            val top = 76f + i * 72f
            p.rect(32f, top, R, top + 2f, pal.track)
            val dl = delta(d)
            val head = "#${d.number}" + (dl?.let { " · ${it.first}" } ?: if (d.best == null) " · 1ª vez" else "")
            p.txt(head, 32f, top + 22f, 16f, dl?.let { if (it.second) pal.lime else pal.zone(3) } ?: pal.unit)
            p.num(mmss(d.seconds), 32f, top + 62f, 44f, pal.text)
            p.txt(s.elevUnit, 229.5f + 40f, top + 62f, 16f, pal.unit)
            p.num("-${Fmt.int(s.elev(d.drop))}", 229.5f + 36f, top + 62f, 36f, pal.text, A.R)
            p.num(Fmt.dec1(s.speed(d.avgSpeed)), R, top + 62f, 36f, pal.text, A.R)
        }
        // Totales de la salida
        val front = IntArray(3)
        done.forEach { d -> for (k in 0..2) front[k] += d.front[k] }
        val open = front.sum().takeIf { it > 0 }?.let { "${front[0] * 100 / it} %" } ?: Fmt.NONE
        p.rect(32f, 518f, R, 520f, pal.track)
        Common.row3(p, pal, 545f, 595f, 40f, listOf(
            Triple("BAJANDO", mmss(done.sumOf { it.seconds }), null),
            Triple("OPEN", open, null),
            Triple("FRENADAS", "${done.sumOf { it.brakes }}", null),
        ))
    }
}

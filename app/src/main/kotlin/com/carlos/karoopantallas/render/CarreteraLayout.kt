package com.carlos.karoopantallas.render

import com.carlos.karoopantallas.data.DeviceBattery
import com.carlos.karoopantallas.data.Devices
import com.carlos.karoopantallas.data.Fmt
import com.carlos.karoopantallas.data.Gears
import com.carlos.karoopantallas.data.Settings
import com.carlos.karoopantallas.data.Snapshot
import com.carlos.karoopantallas.render.Common.R
import com.carlos.karoopantallas.render.Painter.A
import io.hammerhead.karooext.models.DataType.Field
import io.hammerhead.karooext.models.DataType.Type
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 14 · Carretera Di2: marcha puesta (50 × 17) con su desarrollo en metros y la relación; platos y cassette con
 * el piñón puesto; aviso de cruce de cadena; cadencia, velocidad y a qué velocidad irías a 90 rpm en esa marcha;
 * tiempo en cada piñón y cambios hechos en la salida; y la batería del cambio, potenciómetro, radar, luz y pulso.
 * Deja libre la franja derecha para el radar.
 */
object CarreteraLayout : Layout {
    override val types = listOf(Type.SHIFTING_FRONT_GEAR, Type.SHIFTING_REAR_GEAR, Type.CADENCE, Type.SPEED)

    private const val L = 18f

    private fun Double?.i() = this?.roundToInt()

    override fun draw(p: Painter, s: Snapshot, pal: Palette) {
        val g = Gears.current()
        val front = s.v(Type.SHIFTING_FRONT_GEAR, Field.SHIFTING_FRONT_GEAR).i()
        val rear = s.v(Type.SHIFTING_REAR_GEAR, Field.SHIFTING_REAR_GEAR).i()
        val frontT = s.v(Type.SHIFTING_FRONT_GEAR, Field.SHIFTING_FRONT_GEAR_TEETH).i()?.takeIf { it > 0 } ?: front?.let { g.frontTeeth[it] }
        val rearT = s.v(Type.SHIFTING_REAR_GEAR, Field.SHIFTING_REAR_GEAR_TEETH).i()?.takeIf { it > 0 } ?: rear?.let { g.rearTeeth[it] }
        val rearMax = s.v(Type.SHIFTING_REAR_GEAR, Field.SHIFTING_REAR_GEAR_MAX).i()
            ?.takeIf { it in 2..14 } ?: g.rearTeeth.keys.maxOrNull()?.coerceAtLeast(g.rearSeconds.size)
        val frontMax = s.v(Type.SHIFTING_FRONT_GEAR, Field.SHIFTING_FRONT_GEAR_MAX).i()
            ?.takeIf { it in 1..3 } ?: g.frontTeeth.keys.maxOrNull()

        val cross = crossChain(frontT, rearT, g.rearTeeth.values, g.frontTeeth.values)

        // Cabecera
        p.txt("CARRETERA DI2", L, 33f, 22f, pal.label)
        if (cross != null) {
            val w = p.wTxt("CRUCE DE CADENA", 18f) + 20f
            p.rect(R - w, 10f, R, 42f, pal.zone(3))
            p.txt("CRUCE DE CADENA", R - w / 2f, 33f, 18f, pal.bg, A.C)
        } else if (g.shifts > 0) {
            val uw = p.txt("CAMBIOS", R, 33f, 18f, pal.unit, A.R)
            p.num("${g.shifts}", R - uw - 6f, 33f, 28f, pal.text, A.R)
        }

        // Marcha grande y desarrollo
        val gear = when {
            frontT != null && rearT != null -> "$frontT×$rearT"
            front != null && rear != null -> "$front×$rear"
            else -> Fmt.NONE
        }
        val ratio = if (frontT != null && rearT != null) frontT.toDouble() / rearT else null
        val dev = ratio?.let { it * Settings.wheelMm.value / 1000.0 }
        val gearColor = if (cross != null) pal.zone(3) else pal.text
        val gearSize = p.fitNum(gear, 104f, 250f)
        p.num(gear, L, 152f, gearSize, gearColor)
        p.txt("DESARROLLO", R, 72f, 20f, pal.label, A.R)
        val mw = p.txt("m", R, 124f, 20f, pal.unit, A.R)
        p.num(Fmt.dec2(dev), R - mw - 4f, 124f, 50f, pal.text, A.R)
        val rw = p.num(Fmt.dec2(ratio), R, 156f, 26f, pal.unit, A.R)
        p.txt("RELACIÓN", R - rw - 8f, 156f, 16f, pal.unit, A.R)

        // Dibujo de la transmisión vista desde arriba: platos, cassette y la cadena
        topView(p, pal, front, frontMax, rear, rearMax, g.frontTeeth, g.rearTeeth, cross != null, 168f)

        // Cadencia, velocidad y velocidad a 90 rpm en esta marcha
        val cad = s.v(Type.CADENCE)
        val at90 = dev?.let { s.speed(it * 90 / 60.0) }
        Common.row3(p, pal, 258f, 304f, 46f, listOf(
            Triple("CADENCIA", Fmt.int(cad), cad?.let { if (it < 70 && (s.v(Type.SPEED) ?: 0.0) > 3) pal.zone(3) else null }),
            Triple("VEL. ${s.speedUnit}", Fmt.dec1(s.speed(s.v(Type.SPEED))), null),
            Triple("A 90 RPM", Fmt.dec1(at90), pal.lime),
        ))

        usage(p, pal, g.rearSeconds, g.frontSeconds, g.rearTeeth, g.frontTeeth, rear, 322f)
        // Las baterías acaban hacia 530: por debajo, en las esquinas, el Karoo pinta sus botones
        batteries(p, pal, 440f)
    }

    /**
     * Cruce de cadena: plato grande con uno de los 2 piñones más grandes, o plato pequeño con uno de los 2 más
     * pequeños. Si aún no conoce el cassette entero, usa umbrales fijos (≥ 28 con plato ≥ 46; ≤ 13 con plato ≤ 36).
     */
    internal fun crossChain(frontT: Int?, rearT: Int?, rearKnown: Collection<Int>, frontKnown: Collection<Int>): String? {
        if (frontT == null || rearT == null) return null
        val rings = frontKnown.toSortedSet()
        val big = if (rings.size >= 2) frontT == rings.last() else frontT >= 46
        val small = if (rings.size >= 2) frontT == rings.first() else frontT <= 36
        val cogs = rearKnown.toSortedSet().toList()
        val bigCog = if (cogs.size >= 8) rearT >= cogs[cogs.size - 2] else rearT >= 28
        val smallCog = if (cogs.size >= 8) rearT <= cogs[1] else rearT <= 13
        return when {
            big && bigCog -> "GRANDE-GRANDE"
            small && smallCog -> "PEQUEÑO-PEQUEÑO"
            else -> null
        }
    }

    /**
     * La transmisión vista desde arriba, con la parte delantera a la izquierda: cada plato y cada piñón es una raya
     * tan larga como su tamaño, colocada a su altura real de dentro a fuera (piñón pequeño y plato grande arriba,
     * por fuera). La cadena une el plato y el piñón puestos: si va muy inclinada, estás cruzando (y sale en naranja).
     * Los dientes que aún no conoce se estiman entre los conocidos (o con un 11-30 y 52/36 si no sabe ninguno).
     */
    private fun topView(
        p: Painter, pal: Palette, front: Int?, frontMax: Int?, rear: Int?, rearMax: Int?,
        frontTeeth: Map<Int, Int>, rearTeeth: Map<Int, Int>, cross: Boolean, top: Float,
    ) {
        val nRear = (rearMax ?: rearTeeth.keys.maxOrNull() ?: 12).coerceIn(1, 14)
        val nFront = (frontMax ?: frontTeeth.keys.maxOrNull() ?: 2).coerceIn(1, 3)
        // El Karoo numera los piñones del grande (1) al pequeño y los platos del pequeño (1) al grande
        val cogs = estimate(nRear, rearTeeth, 30, 11)
        val rings = estimate(nFront, frontTeeth, if (nFront == 1) 44 else 36, if (nFront == 1) 44 else if (nFront == 2) 52 else 50)

        val pitch = 5.6f
        val y0 = top + 4f
        val k = 2.3f
        // Lado: el piñón más pequeño arriba (por fuera)
        val byTeeth = cogs.indices.sortedBy { cogs[it] }
        val cogY = FloatArray(nRear).also { a -> byTeeth.forEachIndexed { rank, i -> a[i] = y0 + rank * pitch } }
        val yc = y0 + (nRear - 1) / 2f * pitch
        val ringsBig = rings.indices.sortedByDescending { rings[it] }
        val ringY = FloatArray(nFront).also { a ->
            ringsBig.forEachIndexed { rank, i -> a[i] = yc + (rank - (nFront - 1) / 2f) * 22f }
        }
        val ringCx = 112f
        val cogCx = 352f

        // Cadena primero, para que platos y piñones queden encima
        val fi = front?.let { it - 1 }?.takeIf { it in 0 until nFront }
        val ri = rear?.let { it - 1 }?.takeIf { it in 0 until nRear }
        val hl = if (cross) pal.zone(3) else pal.lime
        if (fi != null && ri != null) {
            val x0 = ringCx + rings[fi] * k / 2f
            val x1 = cogCx - cogs[ri] * k / 2f
            p.line(x0, ringY[fi], x1, cogY[ri], hl, 4f)
        }
        for (i in 0 until nFront) {
            val on = i == fi
            val half = rings[i] * k / 2f
            p.line(ringCx - half, ringY[i], ringCx + half, ringY[i], if (on) hl else pal.unit, if (on) 6f else 4f, if (on) 1f else 0.6f)
            p.num("${rings[i]}", 18f, ringY[i] + 7f, 18f, if (on) pal.text else pal.unit)
        }
        for (i in 0 until nRear) {
            val on = i == ri
            val half = cogs[i] * k / 2f
            p.line(cogCx - half, cogY[i], cogCx + half, cogY[i], if (on) hl else pal.unit, if (on) 4f else 2.5f, if (on) 1f else 0.6f)
        }
        ri?.let { p.num("${cogs[it]}", R, cogY[it] + 7f, 18f, pal.text, A.R) }
    }

    /** Dientes por posición (1..n): los conocidos y el resto interpolado; sin ninguno, de [first] a [last]. */
    private fun estimate(n: Int, known: Map<Int, Int>, first: Int, last: Int): List<Int> {
        if (n == 1) return listOf(known[1] ?: first)
        val k = known.filterKeys { it in 1..n }.toSortedMap()
        return (1..n).map { pos ->
            k[pos] ?: run {
                val below = k.headMap(pos).let { if (it.isEmpty()) null else it.lastKey() }
                val above = k.tailMap(pos).let { if (it.isEmpty()) null else it.firstKey() }
                when {
                    below != null && above != null ->
                        (k[below]!! + (k[above]!! - k[below]!!) * (pos - below).toFloat() / (above - below)).roundToInt()
                    k.size >= 2 -> {
                        // Fuera de lo conocido: se sigue la pendiente de los dos más cercanos
                        val keys = k.keys.toList()
                        val (a, b) = if (below != null) keys[keys.size - 2] to keys.last() else keys[0] to keys[1]
                        val slope = (k[b]!! - k[a]!!).toFloat() / (b - a)
                        (k[a]!! + slope * (pos - a)).roundToInt().coerceIn(9, 52)
                    }
                    else -> (first + (last - first) * (pos - 1).toFloat() / (n - 1)).roundToInt()
                }
            }
        }
    }

    /** Tiempo en cada piñón (barras) y reparto entre platos. */
    private fun usage(
        p: Painter, pal: Palette, rearSec: List<Int>, frontSec: List<Int>,
        rearTeeth: Map<Int, Int>, frontTeeth: Map<Int, Int>, rear: Int?, top: Float,
    ) {
        p.txt("USO DEL CAMBIO", L, top + 18f, 20f, pal.label)
        val fTotal = frontSec.sum()
        if (fTotal > 0 && frontSec.size >= 2) {
            val txt = frontSec.withIndex().reversed().joinToString("  ") { (i, v) ->
                "${frontTeeth[i + 1] ?: "P${i + 1}"}: ${(v * 100.0 / fTotal).roundToInt()} %"
            }
            p.txt(txt, R, top + 18f, 16f, pal.unit, A.R)
        }
        val barsTop = top + 30f
        val barsBottom = top + 88f
        val total = rearSec.sum()
        if (total <= 0) {
            p.rect(L, barsBottom - 2f, R, barsBottom, pal.track)
            p.txt("Se llena mientras grabas la salida", L, barsTop + 40f, 18f, pal.unit)
            return
        }
        val n = rearSec.size
        val gap = 4f
        val w = (R - L - gap * (n - 1)) / n
        val most = rearSec.max()
        rearSec.forEachIndexed { i, v ->
            val x = L + i * (w + gap)
            val h = if (most > 0) (barsBottom - barsTop) * v / most else 0f
            p.rect(x, barsBottom - max(h, 2f), x + w, barsBottom, if (i + 1 == rear) pal.lime else pal.zone(1), if (v == most) 1f else 0.6f)
            val pct = (v * 100.0 / total).roundToInt()
            if (pct >= 5 && w >= 24f) p.txt("$pct", x + w / 2f, barsBottom - h - 4f, 13f, pal.unit, A.C)
            p.num(rearTeeth[i + 1]?.toString() ?: "${i + 1}", x + w / 2f, barsBottom + 18f, 14f, pal.unit, A.C)
        }
    }

    /** Piezas que solo lleva la MTB: en carretera no se enseñan. */
    private val MTB_ONLY = setOf("HORQUILLA", "AMORTIGUADOR", "TIJA")
    private val MTB_WORDS = listOf("axs", "flight attendant", "reverb", "eagle", "rockshox", "transmission")

    /**
     * Baterías de lo que llevas en carretera, en columnas con 5 tramos cada una. Fuera lo de la MTB (piezas AXS,
     * suspensión, tija) y lo que lleva más de 2 h sin dar batería respecto al sensor más reciente (es de la otra bici).
     */
    private fun batteries(p: Painter, pal: Palette, top: Float) {
        p.rect(L, top, R, top + 2f, pal.track)
        p.txt("BATERÍAS", L, top + 26f, 20f, pal.label)
        val road = Devices.current().filter { b ->
            b.label !in MTB_ONLY && MTB_WORDS.none { it in b.device.lowercase() }
        }
        val newest = road.mapNotNull { it.updatedMs }.maxOrNull()
        val recent = road.filter { b -> newest == null || b.updatedMs == null || newest - b.updatedMs < 2 * 3600_000L }
        val di2 = recent.filter { "di2" in it.device.lowercase() }
        val rest = recent - di2.toSet()
        val key = setOf("CAMBIO", "POTENCIÓMETRO", "RADAR")
        val list = (di2 + rest.filter { it.label in key } + rest.filter { it.label !in key }).take(5)
        if (list.none { it.label == "RADAR" }) p.txt("RADAR SIN DATO", R, top + 26f, 16f, pal.unit, A.R)
        if (list.isEmpty()) {
            p.txt("Sin datos de batería de los sensores", L, top + 66f, 18f, pal.unit)
            return
        }
        // Nombres cortos y legibles; si se repite un tipo, se numera (CAMBIO 2)
        val seen = HashMap<String, Int>()
        val names = list.map { b ->
            val base = when {
                "di2" in b.device.lowercase() -> "DI2"
                b.label == "POTENCIÓMETRO" -> "POTENCIA"
                b.label == "DESVIADOR" -> "DESV."
                b.order >= 9 -> b.label.take(8)
                else -> b.label
            }
            val n = (seen[base] ?: 0) + 1
            seen[base] = n
            if (n > 1) "$base $n" else base
        }
        val gap = 12f
        val colW = (R - L - gap * (list.size - 1)) / list.size
        list.forEachIndexed { i, b -> battery(p, pal, b, L + i * (colW + gap), colW, top + 38f, names[i]) }
    }

    private fun battery(p: Painter, pal: Palette, b: DeviceBattery, x: Float, w: Float, top: Float, name: String) {
        val color = when (b.level) {
            5, 4 -> pal.zone(1)
            3 -> pal.zone(2)
            2 -> pal.zone(3)
            1 -> pal.zone(4)
            else -> pal.unit
        }
        // Letra fija de 17: si no cabe, se corta
        var label = name
        while (label.length > 3 && p.wTxt(label, 17f) > w) label = label.dropLast(1)
        p.txt(label, x, top + 17f, 17f, if (b.low) color else pal.label)
        val segGap = 3f
        val segW = (w - 4 * segGap) / 5f
        for (k in 0 until 5) {
            val sx = x + k * (segW + segGap)
            p.rect(sx, top + 26f, sx + segW, top + 54f, if (k < b.level) color else pal.track)
        }
    }
}

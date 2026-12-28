package com.example.walker

import kotlin.math.*

object Game {
    const val XP_PER_CELL = 10
    const val MAX_SPEED_MS = 8.0      // ~29 км/ч: быстрее — считаем транспортом, клетки не засчитываем
    const val MAX_ACCURACY_M = 40f
    const val CHEST_RADIUS_M = 35f
    const val CHUNK = 34              // чанк 34x34 клетки (~1,7 км), максимум 1 сундук на чанк в сутки
    const val CHEST_CHANCE = 60       // % чанков с сундуком

    fun level(xp: Int) = floor(sqrt(xp / 100.0)).toInt() + 1
    fun xpAt(level: Int) = 100 * (level - 1) * (level - 1)
}

data class Chest(val id: String, val lat: Double, val lon: Double, val coins: Int, val xp: Int)

/** Сундуки детерминированы (seed = чанк + день) — хранить спавн не нужно, храним только собранные. */
object Chests {
    private fun mix(a: Int, b: Int, c: Long): Long {
        var h = a * 73856093L xor b * 19349663L xor c * 83492791L
        h = h xor (h ushr 13); h *= 0x5bd1e995L; h = h xor (h ushr 15)
        return h and Long.MAX_VALUE
    }

    fun inChunk(cx: Int, cy: Int, day: Long): Chest? {
        val h = mix(cx, cy, day)
        if (h % 100 >= Game.CHEST_CHANCE) return null
        val c = Cell(cx * Game.CHUNK + ((h shr 8) % Game.CHUNK).toInt(), cy * Game.CHUNK + ((h shr 16) % Game.CHUNK).toInt())
        return Chest("$day:$cx:$cy", Grid.centerLat(c), Grid.centerLon(c), 10 + ((h shr 24) % 41).toInt(), 20 + ((h shr 32) % 31).toInt())
    }

    fun inCells(a: Cell, b: Cell, day: Long): List<Chest> {
        val out = ArrayList<Chest>()
        for (cx in Math.floorDiv(minOf(a.x, b.x), Game.CHUNK)..Math.floorDiv(maxOf(a.x, b.x), Game.CHUNK))
            for (cy in Math.floorDiv(minOf(a.y, b.y), Game.CHUNK)..Math.floorDiv(maxOf(a.y, b.y), Game.CHUNK))
                inChunk(cx, cy, day)?.let(out::add)
        return out
    }
}

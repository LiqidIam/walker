package com.example.walker

import kotlin.math.*

data class Cell(val x: Int, val y: Int)

/** Сетка в проекции Web Mercator: N клеток по окружности мира, ~49 м на широте Н.Новгорода. */
object Grid {
    const val N = 450000
    private const val n = N
    fun cellMeters(lat: Double) = 40075016.7 * cos(Math.toRadians(lat)) / N

    fun cellOf(lat: Double, lon: Double): Cell {
        val x = floor((lon + 180.0) / 360.0 * n).toInt()
        val r = Math.toRadians(lat)
        val y = floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * n).toInt()
        return Cell(x.coerceIn(0, n - 1), y.coerceIn(0, n - 1))
    }

    fun lon(x: Int) = x.toDouble() / n * 360.0 - 180.0
    fun lat(y: Int) = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / n))))
    fun centerLat(c: Cell) = (lat(c.y) + lat(c.y + 1)) / 2
    fun centerLon(c: Cell) = (lon(c.x) + lon(c.x + 1)) / 2

    /** Все клетки на отрезке (Брезенхем) — чтобы не было дыр между GPS-точками. */
    fun line(a: Cell, b: Cell): List<Cell> {
        val out = ArrayList<Cell>()
        var x = a.x; var y = a.y
        val dx = abs(b.x - a.x); val dy = -abs(b.y - a.y)
        val sx = if (a.x < b.x) 1 else -1
        val sy = if (a.y < b.y) 1 else -1
        var err = dx + dy
        while (true) {
            out.add(Cell(x, y))
            if (x == b.x && y == b.y) break
            val e2 = 2 * err
            if (e2 >= dy) { err += dy; x += sx }
            if (e2 <= dx) { err += dx; y += sy }
        }
        return out
    }
}

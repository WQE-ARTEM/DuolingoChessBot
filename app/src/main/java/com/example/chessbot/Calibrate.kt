package com.example.chessbot

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Автоматический поиск доски на скриншоте (начальная позиция). */
object Calibrate {

    /** whiteBottom == null: цвет не определён (позиция не начальная). */
    class Result(val x: Int, val y: Int, val size: Int, val whiteBottom: Boolean?)

    private class Run(val first: Int, val s: Double, val n: Int)

    private const val EDGE = 24

    private fun diff(a: Int, b: Int): Int =
        abs(((a shr 16) and 255) - ((b shr 16) and 255)) +
            abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
            abs((a and 255) - (b and 255))

    /** Позиции резких переходов цвета вдоль линии пикселей. */
    private fun edges(line: IntArray): IntArray {
        val out = ArrayList<Int>()
        var last = -100
        for (i in 1 until line.size) {
            if (diff(line[i - 1], line[i]) > EDGE) {
                if (i - last > 3) out.add(i)
                last = i
            }
        }
        return out.toIntArray()
    }

    /** Цепочка равноотстоящих границ: start, start+s, start+2s ... */
    private fun chain(e: IntArray, start: Int, s0: Double, tol: Double): List<Int> {
        var s = s0
        var res: List<Int> = listOf(start)
        for (pass in 0 until 2) {
            val m = ArrayList<Int>()
            m.add(start)
            var k = 1
            while (k <= 12) {
                val want = start + k * s
                var hit = -1
                var hd = Double.MAX_VALUE
                for (v in e) {
                    val d = abs(v - want)
                    if (d < hd) {
                        hd = d
                        hit = v
                    }
                }
                if (hit < 0 || hd > tol) break
                m.add(hit)
                k++
            }
            res = m
            if (m.size >= 3) s = (m[m.size - 1] - m[0]).toDouble() / (m.size - 1)
        }
        return res
    }

    private fun bestRun(line: IntArray, minS: Double, maxS: Double, fixedS: Double?): Run? {
        val e = edges(line)
        var best: Run? = null
        for (i in e.indices) {
            val s0: Double = if (fixedS != null) fixedS
            else if (i + 1 < e.size) (e[i + 1] - e[i]).toDouble()
            else continue
            if (s0 < minS || s0 > maxS) continue
            val c = chain(e, e[i], s0, max(3.0, s0 * 0.03))
            if (c.size < 7) continue
            val s = (c[c.size - 1] - c[0]).toDouble() / (c.size - 1)
            val b = best
            if (b == null || c.size > b.n) best = Run(c[0], s, c.size)
        }
        return best
    }

    /** Оценка кандидата: сколько клеток «как в начальной позиции» (макс. 64). */
    private fun score(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, bs: Int): Pair<Int, Boolean>? {
        if (x0 < 0 || y0 < 0 || x0 + bs > w || y0 + bs > h || bs < 100) return null
        val arr = IntArray(bs * bs)
        for (j in 0 until bs) System.arraycopy(px, (y0 + j) * w + x0, arr, j * bs, bs)
        var sc = 0
        var topSum = 0f
        var topN = 0
        var botSum = 0f
        var botN = 0
        for (r in 0 until 8) for (c in 0 until 8) {
            val f = Vision.squareFeat(arr, bs, r, c)
            val full = f.fill > 0.04f
            if (r == 0 || r == 1 || r == 6 || r == 7) {
                if (full) {
                    sc++
                    if (r < 2) {
                        topSum += f.meanLum; topN++
                    } else {
                        botSum += f.meanLum; botN++
                    }
                }
            } else if (!full) sc++
        }
        if (topN == 0 || botN == 0) return null
        return sc to (botSum / botN > topSum / topN)
    }

    private fun medOf(l: List<Int>): Int {
        val s = l.sorted()
        return s[s.size / 2]
    }

    /** Для ЛЮБОЙ позиции: сколько клеток (макс. 64) имеют фон «своей» чётности (светлая/тёмная). */
    private fun checkerScore(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, bs: Int): Int? {
        if (x0 < 0 || y0 < 0 || x0 + bs > w || y0 + bs > h || bs < 100) return null
        val arr = IntArray(bs * bs)
        for (j in 0 until bs) System.arraycopy(px, (y0 + j) * w + x0, arr, j * bs, bs)
        val bg = IntArray(64) { Vision.squareBg(arr, bs, it / 8, it % 8) }
        val med = IntArray(2)
        for (p in 0 until 2) {
            val rs = ArrayList<Int>()
            val gs = ArrayList<Int>()
            val bl = ArrayList<Int>()
            for (i in 0 until 64) {
                if (((i / 8) + (i % 8)) % 2 != p) continue
                rs.add((bg[i] shr 16) and 255)
                gs.add((bg[i] shr 8) and 255)
                bl.add(bg[i] and 255)
            }
            med[p] = (medOf(rs) shl 16) or (medOf(gs) shl 8) or medOf(bl)
        }
        val cd = diff(med[0], med[1])
        if (cd < 24) return null
        // Допуск зависит от контраста доски: в тёмной теме клетки почти одного цвета,
        // и со слишком большим допуском сдвиг на строку (фон под доской) тоже даёт 64.
        val tol = min(40, max(6, cd / 3))
        var sc = 0
        for (i in 0 until 64) {
            val p = ((i / 8) + (i % 8)) % 2
            if (diff(bg[i], med[p]) <= tol) sc++
        }
        return sc
    }

    private fun rate(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, bs: Int, anyPos: Boolean): Pair<Int, Boolean?>? {
        if (anyPos) {
            val c = checkerScore(px, w, h, x0, y0, bs) ?: return null
            return Pair<Int, Boolean?>(c, null)
        }
        val s = score(px, w, h, x0, y0, bs) ?: return null
        return Pair<Int, Boolean?>(s.first, s.second)
    }

    /** anyPos=false — ищем начальную позицию (и свой цвет); anyPos=true — любую позицию (по шахматной раскраске). */
    fun find(px: IntArray, w: Int, h: Int, anyPos: Boolean = false): Result? {
        // 1. Горизонталь: строки пикселей с ровно 7 равноотстоящими границами клеток
        val votes = HashMap<String, Int>()
        val runs = HashMap<String, Run>()
        val row = IntArray(w)
        var y = 0
        while (y < h) {
            System.arraycopy(px, y * w, row, 0, w)
            val r = bestRun(row, w / 20.0, w / 7.0, null)
            if (r != null && r.n <= 9) {
                val key = "${r.first / 3}:${r.s.roundToInt()}"
                votes[key] = (votes[key] ?: 0) + 1
                runs[key] = r
            }
            y += 4
        }
        val top = votes.entries.sortedByDescending { it.value }.take(3)

        var best: Result? = null
        var bestScore = -1
        for (entry in top) {
            if (entry.value < 5) continue
            val r = runs[entry.key] ?: continue
            val s = r.s
            val bs = (8 * s).roundToInt()
            for (b in max(0, 8 - r.n)..min(1, 9 - r.n)) {
                val x0 = (r.first - b * s).roundToInt()
                if (x0 < 0 || x0 + bs > w) continue

                // 2. Вертикаль: столбец у левого края клетки (фигуры его не закрывают)
                val xc = (x0 + max(3.0, s * 0.04)).toInt().coerceIn(0, w - 1)
                val col = IntArray(h) { px[it * w + xc] }
                val v = bestRun(col, s * 0.9, s * 1.1, s) ?: continue
                if (v.n > 9) continue
                for (b2 in max(0, 8 - v.n)..min(1, 9 - v.n)) {
                    val y0 = (v.first - b2 * s).roundToInt()
                    val sc = rate(px, w, h, x0, y0, bs, anyPos) ?: continue
                    if (sc.first > bestScore) {
                        bestScore = sc.first
                        best = Result(x0, y0, bs, sc.second)
                    }
                }
            }
        }
        // 64 — идеал; допускаем пару ошибок (подсветка клетки и т.п.)
        return if (bestScore >= 58) best else null
    }
}

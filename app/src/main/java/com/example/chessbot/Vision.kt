package com.example.chessbot

import kotlin.math.abs

const val GRID = 24

class Feat(val mask: BooleanArray, val lum: FloatArray, val fill: Float, val meanLum: Float)

object Vision {

    class Tpl(val piece: Char, val f: Feat)

    val templates = ArrayList<Tpl>()
    private var emptyThresh = 0.08f
    private var colorThresh = 0.5f

    val ready: Boolean get() = templates.isNotEmpty()

    private fun median4(v: IntArray): Int {
        val s = v.sorted()
        return (s[1] + s[2]) / 2
    }

    fun squareFeat(px: IntArray, bs: Int, row: Int, col: Int): Feat {
        val sq = bs / 8.0
        val x0 = col * sq
        val y0 = row * sq

        fun at(fx: Double, fy: Double): Int {
            val x = (x0 + fx * sq).toInt().coerceIn(0, bs - 1)
            val y = (y0 + fy * sq).toInt().coerceIn(0, bs - 1)
            return px[y * bs + x]
        }

        val corners = intArrayOf(at(0.04, 0.04), at(0.96, 0.04), at(0.04, 0.96), at(0.96, 0.96))
        val bgR = median4(IntArray(4) { (corners[it] shr 16) and 255 })
        val bgG = median4(IntArray(4) { (corners[it] shr 8) and 255 })
        val bgB = median4(IntArray(4) { corners[it] and 255 })

        val mask = BooleanArray(GRID * GRID)
        val lum = FloatArray(GRID * GRID)
        var cnt = 0
        var sum = 0f

        for (j in 0 until GRID) {
            for (i in 0 until GRID) {
                val c = at(0.10 + 0.80 * (i + 0.5) / GRID, 0.10 + 0.80 * (j + 0.5) / GRID)
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                val d = abs(r - bgR) + abs(g - bgG) + abs(b - bgB)
                if (d > 50) {
                    val k = j * GRID + i
                    val l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    mask[k] = true
                    lum[k] = l
                    cnt++
                    sum += l
                }
            }
        }
        return Feat(mask, lum, cnt / (GRID * GRID).toFloat(), if (cnt > 0) sum / cnt else 0f)
    }

    private fun dist(a: Feat, b: Feat, dx: Int, dy: Int): Float {
        var mis = 0
        var tot = 0
        var both = 0
        var ld = 0f
        for (j in 0 until GRID) {
            val jb = j + dy
            if (jb < 0 || jb >= GRID) continue
            for (i in 0 until GRID) {
                val ib = i + dx
                if (ib < 0 || ib >= GRID) continue
                val ka = j * GRID + i
                val kb = jb * GRID + ib
                tot++
                val ma = a.mask[ka]
                val mb = b.mask[kb]
                if (ma != mb) {
                    mis++
                } else if (ma) {
                    both++
                    ld += abs(a.lum[ka] - b.lum[kb])
                }
            }
        }
        return 3f * mis / tot + (if (both > 0) ld / both else 0.5f)
    }

    private fun distShift(a: Feat, b: Feat): Float {
        var best = Float.MAX_VALUE
        for (dy in -1..1) for (dx in -1..1) {
            val d = dist(a, b, dx, dy)
            if (d < best) best = d
        }
        return best
    }

    private fun pc(ch: Char, white: Boolean): Char =
        if (white) ch.uppercaseChar() else ch.lowercaseChar()

    fun learn(px: IntArray, bs: Int, whiteBottom: Boolean): String? {
        templates.clear()
        val feats = Array(8) { r -> Array(8) { c -> squareFeat(px, bs, r, c) } }
        val back = if (whiteBottom) "RNBQKBNR" else "RNBKQBNR"

        for (c in 0 until 8) {
            templates.add(Tpl(pc(back[c], whiteBottom), feats[7][c]))
            templates.add(Tpl(pc('P', whiteBottom), feats[6][c]))
            templates.add(Tpl(pc(back[c], !whiteBottom), feats[0][c]))
            templates.add(Tpl(pc('P', !whiteBottom), feats[1][c]))
        }

        var maxEmpty = 0f
        for (r in 2..5) for (c in 0 until 8) maxEmpty = maxOf(maxEmpty, feats[r][c].fill)
        var minPiece = 1f
        for (t in templates) minPiece = minOf(minPiece, t.f.fill)

        if (maxEmpty >= minPiece) {
            templates.clear()
            return "Не отличаю пустые клетки от фигур. Проверь калибровку доски и начальную позицию."
        }
        emptyThresh = (maxEmpty + minPiece) / 2f

        val whiteAvg = templates.filter { it.piece.isUpperCase() }.map { it.f.meanLum }.average().toFloat()
        val blackAvg = templates.filter { it.piece.isLowerCase() }.map { it.f.meanLum }.average().toFloat()
        if (whiteAvg - blackAvg < 0.05f) {
            templates.clear()
            return "Не различаю цвет фигур. Проверь кнопку «Я: белые/чёрные» и начальную позицию."
        }
        colorThresh = (whiteAvg + blackAvg) / 2f
        return null
    }

    fun recognize(px: IntArray, bs: Int, whiteBottom: Boolean): Array<CharArray> {
        val board = Array(8) { CharArray(8) { ' ' } }
        for (r in 0 until 8) for (c in 0 until 8) {
            val f = squareFeat(px, bs, r, c)
            if (f.fill < emptyThresh) continue
            val isWhite = f.meanLum > colorThresh
            var best = '?'
            var bestD = Float.MAX_VALUE
            for (t in templates) {
                if (t.piece.isUpperCase() != isWhite) continue
                val d = distShift(f, t.f)
                if (d < bestD) {
                    bestD = d
                    best = t.piece
                }
            }
            val rank = if (whiteBottom) 7 - r else r
            val file = if (whiteBottom) c else 7 - c
            board[rank][file] = best
        }
        return board
    }
}

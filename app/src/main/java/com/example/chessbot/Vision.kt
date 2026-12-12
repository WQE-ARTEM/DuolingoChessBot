package com.example.chessbot

import kotlin.math.abs

const val GRID = 24

class Feat(val mask: BooleanArray, val lum: FloatArray, val fill: Float, val meanLum: Float)

object Vision {

    class Tpl(val piece: Char, val f: Feat)

    /** Шаблоны фигур АКТИВНЫХ шахмат. Список заменяется целиком (не меняется на месте). */
    @Volatile
    var templates: List<Tpl> = emptyList()
        private set

    private var emptyThresh = 0.08f
    private var colorThresh = 0.5f

    // Цвета светлых/тёмных клеток доски при последнем обучении (для профиля)
    private var learnedColors = IntArray(2)

    /** Максимальное «расстояние» до шаблонов профиля, чтобы считать шахматы узнанными в середине партии. */
    const val ANY_MAX = 0.25f

    val ready: Boolean get() = templates.isNotEmpty()

    fun reset() {
        templates = emptyList()
    }

    private fun median4(v: IntArray): Int {
        val s = v.sorted()
        return (s[1] + s[2]) / 2
    }

    fun colorDiff(a: Int, b: Int): Int =
        abs(((a shr 16) and 255) - ((b shr 16) and 255)) +
            abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
            abs((a and 255) - (b and 255))

    /** Цвет фона клетки (медиана 4 углов): так фигуры почти не мешают. */
    fun squareBg(px: IntArray, bs: Int, row: Int, col: Int): Int {
        val sq = bs / 8.0
        val x0 = col * sq
        val y0 = row * sq

        fun at(fx: Double, fy: Double): Int {
            val x = (x0 + fx * sq).toInt().coerceIn(0, bs - 1)
            val y = (y0 + fy * sq).toInt().coerceIn(0, bs - 1)
            return px[y * bs + x]
        }

        val c = intArrayOf(at(0.04, 0.04), at(0.96, 0.04), at(0.04, 0.96), at(0.96, 0.96))
        val r = median4(IntArray(4) { (c[it] shr 16) and 255 })
        val g = median4(IntArray(4) { (c[it] shr 8) and 255 })
        val b = median4(IntArray(4) { c[it] and 255 })
        return (r shl 16) or (g shl 8) or b
    }

    private fun medOf(l: List<Int>): Int {
        val s = l.sorted()
        return s[s.size / 2]
    }

    /** Медианные цвета клеток двух «чётностей» (светлые, тёмные) — отпечаток доски. */
    fun boardColors(px: IntArray, bs: Int): IntArray {
        val rs = arrayOf(ArrayList<Int>(), ArrayList<Int>())
        val gs = arrayOf(ArrayList<Int>(), ArrayList<Int>())
        val bl = arrayOf(ArrayList<Int>(), ArrayList<Int>())
        for (r in 0 until 8) for (c in 0 until 8) {
            val bg = squareBg(px, bs, r, c)
            val p = (r + c) and 1
            rs[p].add((bg shr 16) and 255)
            gs[p].add((bg shr 8) and 255)
            bl[p].add(bg and 255)
        }
        val a = (medOf(rs[0]) shl 16) or (medOf(gs[0]) shl 8) or medOf(bl[0])
        val b = (medOf(rs[1]) shl 16) or (medOf(gs[1]) shl 8) or medOf(bl[1])
        return intArrayOf(a, b)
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

    /**
     * Похоже ли на начальную позицию (ряды 0,1,6,7 заняты, 2..5 пусты).
     * null — не похоже; иначе true, если снизу светлые (белые) фигуры.
     */
    fun startInfo(px: IntArray, bs: Int): Boolean? {
        var bad = 0
        var topSum = 0f
        var topN = 0
        var botSum = 0f
        var botN = 0
        for (r in 0 until 8) for (c in 0 until 8) {
            val f = squareFeat(px, bs, r, c)
            val full = f.fill > 0.04f
            val outer = r < 2 || r > 5
            if (outer != full) {
                bad++
                continue
            }
            if (full) {
                if (r < 2) {
                    topSum += f.meanLum; topN++
                } else {
                    botSum += f.meanLum; botN++
                }
            }
        }
        if (bad > 2 || topN < 12 || botN < 12) return null
        return botSum / botN > topSum / topN
    }

    /** Учит шаблоны с начальной позиции. Возвращает текст ошибки или null. */
    fun learn(px: IntArray, bs: Int, whiteBottom: Boolean): String? {
        val feats = Array(8) { r -> Array(8) { c -> squareFeat(px, bs, r, c) } }
        val back = if (whiteBottom) "RNBQKBNR" else "RNBKQBNR"

        val list = ArrayList<Tpl>()
        for (c in 0 until 8) {
            list.add(Tpl(pc(back[c], whiteBottom), feats[7][c]))
            list.add(Tpl(pc('P', whiteBottom), feats[6][c]))
            list.add(Tpl(pc(back[c], !whiteBottom), feats[0][c]))
            list.add(Tpl(pc('P', !whiteBottom), feats[1][c]))
        }

        var maxEmpty = 0f
        for (r in 2..5) for (c in 0 until 8) maxEmpty = maxOf(maxEmpty, feats[r][c].fill)
        var minPiece = 1f
        for (t in list) minPiece = minOf(minPiece, t.f.fill)

        if (maxEmpty >= minPiece) {
            templates = emptyList()
            return "Не отличаю пустые клетки от фигур. Проверь калибровку доски и начальную позицию."
        }
        val newEmpty = (maxEmpty + minPiece) / 2f

        val whiteAvg = list.filter { it.piece.isUpperCase() }.map { it.f.meanLum }.average().toFloat()
        val blackAvg = list.filter { it.piece.isLowerCase() }.map { it.f.meanLum }.average().toFloat()
        if (whiteAvg - blackAvg < 0.05f) {
            templates = emptyList()
            return "Не различаю цвет фигур. Проверь кнопку «Я: белые/чёрные» и начальную позицию."
        }
        emptyThresh = newEmpty
        colorThresh = (whiteAvg + blackAvg) / 2f
        learnedColors = boardColors(px, bs)
        templates = list
        return null
    }

    /** Превращает только что выученные (активные) шаблоны в профиль для базы. */
    fun makeProfile(id: String, name: String): ChessProfile =
        ChessProfile(
            id, name, ArrayList(templates), emptyThresh, colorThresh,
            learnedColors[0], learnedColors[1], System.currentTimeMillis()
        )

    /** Делает профиль из базы активным. */
    fun activate(p: ChessProfile) {
        emptyThresh = p.emptyThresh
        colorThresh = p.colorThresh
        learnedColors = intArrayOf(p.colorA, p.colorB)
        templates = ArrayList(p.templates)
    }

    private class Rec(val board: Array<CharArray>, val avgDist: Float, val pieces: Int)

    private fun recognizeCore(
        px: IntArray, bs: Int, whiteBottom: Boolean,
        tpls: List<Tpl>, emptyT: Float, colorT: Float
    ): Rec {
        val board = Array(8) { CharArray(8) { ' ' } }
        var sum = 0f
        var n = 0
        for (r in 0 until 8) for (c in 0 until 8) {
            val f = squareFeat(px, bs, r, c)
            if (f.fill < emptyT) continue
            val isWhite = f.meanLum > colorT
            var best = '?'
            var bestD = Float.MAX_VALUE
            for (t in tpls) {
                if (t.piece.isUpperCase() != isWhite) continue
                // Пешка не бывает на крайних горизонталях — не подбираем такие шаблоны
                if ((r == 0 || r == 7) && t.piece.lowercaseChar() == 'p') continue
                val d = distShift(f, t.f)
                if (d < bestD) {
                    bestD = d
                    best = t.piece
                }
            }
            if (best != '?') {
                sum += bestD
                n++
            }
            val rank = if (whiteBottom) 7 - r else r
            val file = if (whiteBottom) c else 7 - c
            board[rank][file] = best
        }
        return Rec(board, if (n > 0) sum / n else 99f, n)
    }

    fun recognize(px: IntArray, bs: Int, whiteBottom: Boolean): Array<CharArray> =
        recognizeCore(px, bs, whiteBottom, templates, emptyThresh, colorThresh).board

    /**
     * Читает ли профиль p НАЧАЛЬНУЮ позицию на снимке доски (допускаем до 2 ошибочных клеток)?
     * Возвращает «оценку» (меньше — лучше) или null, если не читает.
     */
    fun startMatch(px: IntArray, bs: Int, whiteBottom: Boolean, p: ChessProfile): Float? {
        val rec = recognizeCore(px, bs, whiteBottom, p.templates, p.emptyThresh, p.colorThresh)
        val st = Chess.start()
        var mism = 0
        for (r in 0 until 8) for (f in 0 until 8) {
            if (rec.board[r][f] != st[r][f]) mism++
        }
        if (mism > 2) return null
        return mism + rec.avgDist
    }

    /**
     * Подходит ли профиль p к ПРОИЗВОЛЬНОЙ позиции (партия уже идёт).
     * Возвращает «расстояние» (меньше — лучше) или null, если не подходит.
     */
    fun anyMatch(px: IntArray, bs: Int, whiteBottom: Boolean, p: ChessProfile): Float? {
        val bc = boardColors(px, bs)
        if (colorDiff(bc[0], p.colorA) > 70 || colorDiff(bc[1], p.colorB) > 70) return null
        val rec = recognizeCore(px, bs, whiteBottom, p.templates, p.emptyThresh, p.colorThresh)
        if (rec.pieces < 2) return null
        if (Chess.validate(rec.board) != null) return null
        return rec.avgDist
    }
}

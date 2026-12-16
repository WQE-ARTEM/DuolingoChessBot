package com.example.chessbot

import kotlin.math.abs

object Chess {

    fun start(): Array<CharArray> = arrayOf(
        "RNBQKBNR", "PPPPPPPP", "        ", "        ",
        "        ", "        ", "pppppppp", "rnbqkbnr"
    ).map { it.toCharArray() }.toTypedArray()

    fun key(b: Array<CharArray>): String = b.joinToString("/") { String(it) }

    fun isStart(b: Array<CharArray>): Boolean = key(b) == key(start())

    fun fen(b: Array<CharArray>, whiteToMove: Boolean, castling: String): String {
        val sb = StringBuilder()
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0 until 8) {
                val p = b[rank][file]
                if (p == ' ') {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(p)
                }
            }
            if (empty > 0) sb.append(empty)
            if (rank > 0) sb.append('/')
        }
        sb.append(if (whiteToMove) " w " else " b ")
        sb.append(if (castling.isEmpty()) "-" else castling)
        sb.append(" - 0 1")
        return sb.toString()
    }

    fun validate(b: Array<CharArray>): String? {
        var wk = 0
        var bk = 0
        var w = 0
        var bl = 0
        var pawnEdge = false
        for (r in 0 until 8) for (f in 0 until 8) {
            val p = b[r][f]
            if (p == ' ') continue
            if (p == '?') return "непонятная фигура"
            if (p == 'K') wk++
            if (p == 'k') bk++
            if (p.isUpperCase()) w++ else bl++
            if ((p == 'P' || p == 'p') && (r == 0 || r == 7)) pawnEdge = true
        }
        // Мини-игры Duolingo без королей: допускаем, только если королей нет вообще и фигур мало.
        val noKings = wk == 0 && bk == 0 && w + bl <= 12
        if (pawnEdge && !noKings) return "пешка на крайней горизонтали"
        if (!noKings && (wk != 1 || bk != 1)) return "королей: белых $wk, чёрных $bk"
        if (w > 16 || bl > 16) return "слишком много фигур"
        return null
    }

    /** Позиция без королей (мини-игра): Stockfish тут не работает, играем по материалу. */
    fun noKings(b: Array<CharArray>): Boolean {
        var n = 0
        for (r in 0 until 8) for (f in 0 until 8) {
            val p = b[r][f]
            if (p == 'K' || p == 'k') return false
            if (p != ' ') n++
        }
        return n > 0
    }

    fun apply(b: Array<CharArray>, uci: String): Array<CharArray> {
        val n = Array(8) { b[it].copyOf() }
        val ff = uci[0] - 'a'
        val fr = uci[1] - '1'
        val tf = uci[2] - 'a'
        val tr = uci[3] - '1'
        val p = n[fr][ff]

        if (p.lowercaseChar() == 'p' && ff != tf && n[tr][tf] == ' ') {
            n[fr][tf] = ' '
        }
        if (p.lowercaseChar() == 'k' && abs(tf - ff) == 2) {
            if (tf == 6) {
                n[fr][5] = n[fr][7]
                n[fr][7] = ' '
            } else {
                n[fr][3] = n[fr][0]
                n[fr][0] = ' '
            }
        }
        n[tr][tf] = if (uci.length > 4) {
            if (p.isUpperCase()) uci[4].uppercaseChar() else uci[4].lowercaseChar()
        } else p
        n[fr][ff] = ' '
        return n
    }
}

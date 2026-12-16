package com.example.chessbot

import kotlin.math.abs
import kotlin.math.max

/**
 * Ходы для позиций БЕЗ королей — мини-игры Duolingo вроде «получи максимальное материальное преимущество».
 * Stockfish без королей работать не умеет, поэтому здесь небольшой собственный поиск по материалу
 * (перебор ходов на несколько полуходов вперёд + добивание взятий).
 */
object Material {

    // стоимость по коду фигуры: 1 пешка, 2 конь, 3 слон, 4 ладья, 5 ферзь, 6 король
    private val VAL = intArrayOf(0, 100, 320, 330, 500, 900, 20000)
    private val KN = intArrayOf(1, 2, 2, 1, -1, 2, -2, 1, 1, -2, 2, -1, -1, -2, -2, -1)
    private val KG = intArrayOf(1, 0, -1, 0, 0, 1, 0, -1, 1, 1, 1, -1, -1, 1, -1, -1)

    private class Ctx(val dirW: Int, val deadline: Long) {
        var nodes = 0
        var up = false
    }

    private class M(val sc: Int, val fr: Int, val to: Int, val promo: Boolean)

    private fun gen(sq: IntArray, white: Boolean, dirW: Int, capsOnly: Boolean): ArrayList<M> {
        val out = ArrayList<M>()
        val pd = if (white) dirW else -dirW
        val start = if (pd > 0) 1 else 6
        val last = if (pd > 0) 7 else 0
        for (i in 0 until 64) {
            val p = sq[i]
            if (p == 0 || (p > 0) != white) continue
            val t = abs(p)
            val r = i / 8
            val f = i % 8
            if (t == 1) {
                val nr = r + pd
                if (nr in 0..7) {
                    for (df in -1..1 step 2) {
                        val nf = f + df
                        if (nf in 0..7) {
                            val j = nr * 8 + nf
                            if (sq[j] != 0 && (sq[j] > 0) != white) {
                                out.add(M(VAL[abs(sq[j])] * 10 - 1, i, j, nr == last))
                            }
                        }
                    }
                    val j = nr * 8 + f
                    if (sq[j] == 0) {
                        if (nr == last) {
                            out.add(M(800, i, j, true))
                        } else if (!capsOnly) {
                            out.add(M(0, i, j, false))
                            val nr2 = r + 2 * pd
                            if (r == start && nr2 in 0..7 && sq[nr2 * 8 + f] == 0) {
                                out.add(M(0, i, nr2 * 8 + f, false))
                            }
                        }
                    }
                }
            } else if (t == 2 || t == 6) {
                val d = if (t == 2) KN else KG
                var k = 0
                while (k < d.size) {
                    val nr = r + d[k]
                    val nf = f + d[k + 1]
                    k += 2
                    if (nr < 0 || nr > 7 || nf < 0 || nf > 7) continue
                    val j = nr * 8 + nf
                    if (sq[j] == 0) {
                        if (!capsOnly) out.add(M(0, i, j, false))
                    } else if ((sq[j] > 0) != white) {
                        out.add(M(VAL[abs(sq[j])] * 10 - t, i, j, false))
                    }
                }
            } else {
                // ладья: первые 4 направления, слон: последние 4, ферзь: все 8
                val s = if (t == 3) 8 else 0
                val e = if (t == 4) 8 else 16
                var k = s
                while (k < e) {
                    val dr = KG[k]
                    val df = KG[k + 1]
                    k += 2
                    var nr = r + dr
                    var nf = f + df
                    while (nr in 0..7 && nf in 0..7) {
                        val j = nr * 8 + nf
                        if (sq[j] == 0) {
                            if (!capsOnly) out.add(M(0, i, j, false))
                        } else {
                            if ((sq[j] > 0) != white) out.add(M(VAL[abs(sq[j])] * 10 - t, i, j, false))
                            break
                        }
                        nr += dr
                        nf += df
                    }
                }
            }
        }
        out.sortByDescending { it.sc }
        return out
    }

    /** Оценка с точки зрения white: материал + мягкий стимул сближаться с фигурами противника. */
    private fun eval(sq: IntArray, white: Boolean): Int {
        var m = 0
        val wi = IntArray(16)
        val bi = IntArray(16)
        var wn = 0
        var bn = 0
        for (i in 0 until 64) {
            val p = sq[i]
            if (p == 0) continue
            val t = abs(p)
            if (p > 0) {
                m += VAL[t]
                if (t != 1 && t != 6 && wn < 16) wi[wn++] = i
            } else {
                m -= VAL[t]
                if (t != 1 && t != 6 && bn < 16) bi[bn++] = i
            }
        }
        // «сближение» считаем только по лёгким/тяжёлым фигурам, не по пешкам и королям
        for (a in 0 until wn) m -= 3 * nearest(wi[a], sq, false)
        for (a in 0 until bn) m += 3 * nearest(bi[a], sq, true)
        return if (white) m else -m
    }

    /** Расстояние (в клетках) от клетки i до ближайшей фигуры цвета whiteTarget. */
    private fun nearest(i: Int, sq: IntArray, whiteTarget: Boolean): Int {
        var best = 8
        for (j in 0 until 64) {
            val p = sq[j]
            if (p == 0 || (p > 0) != whiteTarget) continue
            val d = max(abs(i / 8 - j / 8), abs(i % 8 - j % 8))
            if (d < best) best = d
        }
        return best
    }

    private fun quiesce(sq: IntArray, white: Boolean, alphaIn: Int, beta: Int, ctx: Ctx, depth: Int): Int {
        ctx.nodes++
        if ((ctx.nodes and 1023) == 0 && System.currentTimeMillis() > ctx.deadline) ctx.up = true
        val stand = eval(sq, white)
        if (ctx.up || depth == 0) return stand
        if (stand >= beta) return stand
        var alpha = alphaIn
        if (stand > alpha) alpha = stand
        for (m in gen(sq, white, ctx.dirW, true)) {
            val cap = sq[m.to]
            val p = sq[m.fr]
            sq[m.to] = if (m.promo) (if (p > 0) 5 else -5) else p
            sq[m.fr] = 0
            val v = -quiesce(sq, !white, -beta, -alpha, ctx, depth - 1)
            sq[m.fr] = p
            sq[m.to] = cap
            if (ctx.up) return stand
            if (v >= beta) return v
            if (v > alpha) alpha = v
        }
        return alpha
    }

    private fun negamax(sq: IntArray, white: Boolean, depth: Int, alphaIn: Int, beta: Int, ctx: Ctx): Int {
        ctx.nodes++
        if ((ctx.nodes and 1023) == 0 && System.currentTimeMillis() > ctx.deadline) ctx.up = true
        if (ctx.up) return 0
        if (depth == 0) return quiesce(sq, white, alphaIn, beta, ctx, 6)
        val moves = gen(sq, white, ctx.dirW, false)
        if (moves.isEmpty()) return 0
        var alpha = alphaIn
        var best = -1000000
        for (m in moves) {
            val cap = sq[m.to]
            val p = sq[m.fr]
            sq[m.to] = if (m.promo) (if (p > 0) 5 else -5) else p
            sq[m.fr] = 0
            val v = -negamax(sq, !white, depth - 1, -beta, -alpha, ctx)
            sq[m.fr] = p
            sq[m.to] = cap
            if (ctx.up) return 0
            if (v > best) best = v
            if (v > alpha) alpha = v
            if (alpha >= beta) break
        }
        return best
    }

    private fun name(i: Int): String = "" + "abcdefgh"[i % 8] + (i / 8 + 1)

    /**
     * Лучший ход (uci) за сторону white. dirW — в какую сторону по номеру горизонтали (+1/-1)
     * идут пешки белых; пешки чёрных идут в обратную. ms — сколько миллисекунд думать.
     */
    fun best(b: Array<CharArray>, white: Boolean, dirW: Int, ms: Long): String? {
        val sq = IntArray(64)
        for (r in 0 until 8) for (f in 0 until 8) {
            val ch = b[r][f]
            val t = when (ch.lowercaseChar()) {
                'p' -> 1
                'n' -> 2
                'b' -> 3
                'r' -> 4
                'q' -> 5
                'k' -> 6
                else -> 0
            }
            if (t == 0) continue
            sq[r * 8 + f] = if (ch.isUpperCase()) t else -t
        }

        val ctx = Ctx(dirW, System.currentTimeMillis() + ms)
        val root = gen(sq, white, dirW, false)
        if (root.isEmpty()) return null
        var best = root[0]

        var d = 1
        while (d <= 8 && !ctx.up) {
            var alpha = -1000000
            var cur: M? = null
            var curV = -1000000
            for (m in root) {
                val cap = sq[m.to]
                val p = sq[m.fr]
                sq[m.to] = if (m.promo) (if (p > 0) 5 else -5) else p
                sq[m.fr] = 0
                val v = -negamax(sq, !white, d - 1, -1000000, -alpha, ctx)
                sq[m.fr] = p
                sq[m.to] = cap
                if (ctx.up) break
                if (v > curV) {
                    curV = v
                    cur = m
                }
                if (v > alpha) alpha = v
            }
            if (ctx.up) break
            if (cur != null) {
                best = cur
                root.remove(cur)       // лучший ход — первым в следующей итерации
                root.add(0, cur)
            }
            if (abs(curV) > 15000) break
            d++
        }
        return name(best.fr) + name(best.to) + (if (best.promo) "q" else "")
    }
}

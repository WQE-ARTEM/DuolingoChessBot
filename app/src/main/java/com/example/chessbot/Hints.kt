package com.example.chessbot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Стрелка подсказки поверх доски; касания проходят сквозь неё. */
class ArrowView(ctx: Context, private val x1: Float, private val y1: Float,
                private val x2: Float, private val y2: Float, private val sq: Float) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB02E9E5B.toInt()
        strokeWidth = sq * 0.14f
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(c: Canvas) {
        val o = IntArray(2)
        getLocationOnScreen(o)
        c.translate(-o[0].toFloat(), -o[1].toFloat())
        c.drawLine(x1, y1, x2, y2, paint)
        val a = atan2(y2 - y1, x2 - x1)
        for (d in floatArrayOf(2.6f, -2.6f)) {
            c.drawLine(x2, y2, x2 + sq * 0.4f * cos(a + d), y2 + sq * 0.4f * sin(a + d), paint)
        }
    }
}

/** Память позиций: FEN -> лучший ход, чтобы знакомые позиции играть мгновенно. */
class Book(dir: File) {
    private val file = File(dir, "book.tsv")
    private val map = HashMap<String, String>()

    init {
        if (file.exists()) file.forEachLine {
            val p = it.split('\t')
            if (p.size == 2) map[p[0]] = p[1]
        }
    }

    @Synchronized
    fun get(fen: String): String? = map[fen]

    @Synchronized
    fun put(fen: String, move: String) {
        if (map.put(fen, move) != move) file.appendText("$fen\t$move\n")
    }
}

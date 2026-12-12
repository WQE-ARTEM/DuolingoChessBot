package com.example.chessbot

import android.content.Context
import android.graphics.drawable.GradientDrawable

/** Мелкие помощники для оформления (всё рисуем кодом, без xml). */
object Ui {
    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun round(ctx: Context, color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * ctx.resources.displayMetrics.density
        }
}

package com.example.chessbot

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class ChessApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Этот код сработает ДО открытия любого экрана
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            try {
                // Сохраняем лог в папку Android/data/com.example.chessbot/files/crash.txt
                File(getExternalFilesDir(null), "crash.txt").writeText(sw.toString())
            } catch (e: Exception) {}
            System.exit(1)
        }
    }
}

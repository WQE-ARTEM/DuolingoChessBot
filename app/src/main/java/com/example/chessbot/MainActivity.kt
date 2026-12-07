package com.example.chessbot

import android.Manifest
import androidx.appcompat.app.AppCompatActivity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Глобальный перехватчик всех крашей
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            try {
                File(filesDir, "crash.txt").writeText(sw.toString())
            } catch (e: Exception) {}
            System.exit(1)
        }

        // Показываем ошибку, если приложение упало в прошлый раз
        val crashFile = File(filesDir, "crash.txt")
        if (crashFile.exists()) {
            val tv = TextView(this).apply {
                text = "ПРЕДЫДУЩИЙ КРАШ:\n\n" + crashFile.readText()
                textSize = 12f
                setPadding(20, 20, 20, 20)
            }
            setContentView(ScrollView(this).apply { addView(tv) })
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }

            val sfFile = File(applicationInfo.nativeLibraryDir, "libstockfish.so")

            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 60, 40, 40)
            }

            val sfStatus = TextView(this).apply {
                textSize = 16f
                text = if (sfFile.exists()) "Stockfish: найден ✔" else "Stockfish: НЕ найден ✘ (проверь сборку)"
            }

            val b1 = Button(this).apply {
                text = "1. Включить бота (Спец. возможности)"
                setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }

            val b2 = Button(this).apply {
                text = "2. Разрешить запись экрана"
                setOnClickListener {
                    val mpm = getSystemService(MediaProjectionManager::class.java)
                    startActivityForResult(mpm.createScreenCaptureIntent(), 1)
                }
            }

            val info = TextView(this).apply {
                textSize = 14f
                text = """
                    Как пользоваться:
                    1) Включи ChessBot в Спец. возможностях. Если пункт серый (Android 13+): Настройки → Приложения → ChessBot → ⋮ → «Разрешить доступ к настройкам с ограничениями».
                    2) Разреши запись экрана и выбери «Весь экран».
                    3) Открой шахматы против компьютера, начальная позиция, твои фигуры внизу.
                    4) На панели бота выбери свой цвет («Я: белые/чёрные»).
                    5) Перетащи панель за верхнюю строку так, чтобы она не закрывала доску.
                    6) «Доска» — нажми левый верхний, затем правый нижний угол доски.
                    7) «Шаблоны» — бот запомнит фигуры (только на начальной позиции!).
                    8) «Ход» — один ход, «Авто» — бот играет сам.
                    Совет: отключи на сайте координаты на доске (буквы и цифры) и стрелки/подсказки.
                """.trimIndent()
            }

            layout.addView(sfStatus)
            layout.addView(b1)
            layout.addView(b2)
            layout.addView(info)

            setContentView(ScrollView(this).apply { addView(layout) })
        } catch (t: Throwable) {
            val sw = StringWriter()
            t.printStackTrace(PrintWriter(sw))
            val tv = TextView(this).apply {
                text = "КРАШ ПРИ СТАРТЕ:\n\n${sw.toString()}"
                textSize = 12f
                setPadding(20, 20, 20, 20)
            }
            setContentView(ScrollView(this).apply { addView(tv) })
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java)
                .putExtra(CaptureService.EXTRA_CODE, resultCode)
                .putExtra(CaptureService.EXTRA_DATA, data)
            startForegroundService(i)
            Toast.makeText(this, "Захват экрана запущен", Toast.LENGTH_SHORT).show()
        }
    }
}

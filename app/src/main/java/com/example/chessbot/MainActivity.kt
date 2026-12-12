package com.example.chessbot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Проверяем, падало ли приложение в прошлый раз
        val crashFile = File(getExternalFilesDir(null), "crash.txt")
        if (crashFile.exists()) {
            val tv = TextView(this).apply {
                text = "ПРЕДЫДУЩИЙ КРАШ (скинь этот текст мне):\n\n" + crashFile.readText()
                textSize = 12f
                setPadding(20, 20, 20, 20)
            }
            val btnClear = Button(this).apply {
                text = "Очистить лог и продолжить"
                setOnClickListener {
                    crashFile.delete()
                    recreate()
                }
            }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(btnClear)
                addView(tv)
            }
            setContentView(ScrollView(this).apply { addView(layout) })
            return
        }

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
            text = if (sfFile.exists()) "Stockfish: найден ✔" else "Stockfish: НЕ найден ✘"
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

        val b3 = Button(this).apply {
            text = "Если «Спец. возможности» серые: ограниченные настройки"
            setOnClickListener {
                // Android 13+: у APK не из магазина доступ закрыт до «Разрешить ограниченные настройки»
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        val info = TextView(this).apply {
            textSize = 14f
            text = """
                Инструкция:
                1) Нажми кнопку 1 и включи ChessBot в Спец. возможностях.
                   (Если пункт серый: нижняя кнопка → ⋮ вверху справа → «Разрешить ограниченные настройки».)
                2) Нажми кнопку 2 и разреши запись экрана.
                3) Открой партию (Duolingo или любые другие шахматы) и нажми «Авто» на плавающей панели.
                   Бот сам найдёт доску и сверится со своей базой шахмат:
                   • шахматы есть в базе — сразу играет;
                   • шахмат нет — предложит научить новые (нужна НАЧАЛЬНАЯ позиция, все фигуры на местах) и спросит, во что ты играешь: впиши название или нажми «Duolingo» / «Chess.com» / «Lichess».
                4) Если что-то не так — кнопка «Ошибка!»: «другие шахматы», «неверно читает фигуры (переучить)», «удалить из базы», «выбрать шахматы из базы вручную», «доска не там».
                   Кнопка «Шахматы: …» — список базы (переименовать / удалить / научить новые).
                   Ручной вариант, если доска не находится: «Доска» (тап по 2 углам) → «Шаблоны».
            """.trimIndent()
        }

        layout.addView(sfStatus)
        layout.addView(b1)
        layout.addView(b2)
        layout.addView(b3)
        layout.addView(info)

        setContentView(ScrollView(this).apply { addView(layout) })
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

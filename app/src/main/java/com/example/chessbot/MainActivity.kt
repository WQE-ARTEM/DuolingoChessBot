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
            text = "3. Разрешить поверх других окон"
            setOnClickListener {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(intent)
            }
        }

        val info = TextView(this).apply {
            textSize = 14f
            text = """
                Как пользоваться:
                1) Нажми кнопку 3 и разреши «Поверх других окон» (Это ОБЯЗАТЕЛЬНО!).
                2) Нажми кнопку 1 и включи ChessBot в Спец. возможностях.
                3) Нажми кнопку 2 и разреши запись экрана.
                4) Открой шахматы, начальная позиция.
                5) В панели бота выбери свой цвет.
                6) «Доска» — нажми два угла доски.
                7) «Шаблоны» — бот запомнит фигуры.
                8) «Ход» или «Авто» для игры.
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

package com.example.chessbot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private var tvSf: TextView? = null
    private var tvAcc: TextView? = null
    private var tvCap: TextView? = null

    private val bgColor = 0xFF0F141A.toInt()
    private val cardColor = 0xFF1B222C.toInt()

    private fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bgColor

        // Проверяем, падало ли приложение в прошлый раз
        val crashFile = File(getExternalFilesDir(null), "crash.txt")
        if (crashFile.exists()) {
            val tv = TextView(this).apply {
                text = "ПРЕДЫДУЩИЙ КРАШ (скинь этот текст мне):\n\n" + crashFile.readText()
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            val btnClear = bigBtn("Очистить лог и продолжить", 0xFF2E9E5B.toInt()) {
                crashFile.delete()
                recreate()
            }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(24), dp(16), dp(16))
                addView(btnClear)
                addView(tv)
            }
            setContentView(ScrollView(this).apply {
                setBackgroundColor(bgColor)
                addView(layout)
            })
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(24))
        }

        // ---- заголовок
        layout.addView(label("♞ ChessBot", 30f, Color.WHITE, true))
        layout.addView(label(
            "Играет за тебя: Duolingo, Chess.com, Lichess и любые другие шахматы",
            14f, 0xFF9AA5B4.toInt(), false
        ).apply { setPadding(0, dp(4), 0, dp(16)) })

        // ---- статус
        val statusCard = card()
        tvSf = label("", 14f, Color.WHITE, false)
        tvAcc = label("", 14f, Color.WHITE, false)
        tvCap = label("", 14f, Color.WHITE, false)
        statusCard.addView(tvSf)
        statusCard.addView(tvAcc)
        statusCard.addView(tvCap)
        layout.addView(statusCard)

        // ---- шаг 1
        val c1 = card()
        c1.addView(label("Шаг 1", 12f, 0xFF7C8796.toInt(), true))
        c1.addView(label("Включи ChessBot в «Специальных возможностях»", 15f, Color.WHITE, false)
            .apply { setPadding(0, dp(2), 0, dp(10)) })
        c1.addView(bigBtn("Открыть спец. возможности", 0xFF2E9E5B.toInt()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        c1.addView(smallBtn("Пункт серый? Разрешить ограниченные настройки") {
            // Android 13+: у APK не из магазина доступ закрыт до «Разрешить ограниченные настройки»
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        })
        layout.addView(c1)

        // ---- шаг 2
        val c2 = card()
        c2.addView(label("Шаг 2", 12f, 0xFF7C8796.toInt(), true))
        c2.addView(label("Запасной способ видеть доску: запись экрана (нужна на Android 10 и старее, или если бот иногда не видит экран)", 15f, Color.WHITE, false)
            .apply { setPadding(0, dp(2), 0, dp(10)) })
        c2.addView(bigBtn("Разрешить запись экрана", 0xFF3B82C4.toInt()) {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(mpm.createScreenCaptureIntent(), 1)
        })
        layout.addView(c2)

        // ---- как играть
        val c3 = card()
        c3.addView(label("Как играть", 12f, 0xFF7C8796.toInt(), true))
        c3.addView(label(
            "Открой партию и нажми «▶ Авто» на плавающей панели.\n\n" +
                "• Шахматы уже в базе — бот сразу играет.\n" +
                "• Шахмат нет — бот предложит научить новые (нужна начальная позиция) и спросит, во что ты играешь: впиши название или нажми «Duolingo» / «Chess.com» / «Lichess».\n" +
                "• Что-то не так — кнопка «⚠ Ошибка».\n" +
                "• «♞ …» — список твоих шахмат в базе.\n" +
                "• «–» сворачивает панель в значок ♞, тап по нему — развернуть.\n" +
                "• Если приложение запретило скриншоты (на снимке чёрный экран) — бот там ничего не увидит: это защита Android.",
            14f, 0xFFCBD3DE.toInt(), false
        ).apply { setPadding(0, dp(4), 0, 0) })
        layout.addView(c3)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(bgColor)
            addView(layout)
        })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ------------------------------------------------------------------

    private fun accEnabled(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return s.split(':').any { it.startsWith("$packageName/") && it.contains("BotService") }
    }

    private fun setRow(tv: TextView?, name: String, ok: Boolean, yes: String, no: String) {
        tv ?: return
        tv.text = (if (ok) "✔  " else "✘  ") + name + ": " + (if (ok) yes else no)
        tv.setTextColor(if (ok) 0xFF5BD68A.toInt() else 0xFFFF7A6B.toInt())
    }

    private fun refresh() {
        val sf = File(applicationInfo.nativeLibraryDir, "libstockfish.so").exists()
        setRow(tvSf, "Движок Stockfish", sf, "найден", "НЕ найден — пересобери APK")
        setRow(tvAcc, "Спец. возможности", accEnabled(), "включены", "выключены → шаг 1")
        val proj = CaptureService.instance != null
        val shotViaAcc = Build.VERSION.SDK_INT >= 30 && accEnabled()
        val src = BotService.lastSource
        val how = when {
            src.isNotEmpty() -> src
            shotViaAcc -> "снимок через спец. возможности"
            else -> "запись экрана идёт"
        }
        setRow(tvCap, "Видит экран", shotViaAcc || proj, how, "нет → шаг 1 (спец. возможности) или шаг 2 (запись экрана)")
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(this@MainActivity, cardColor, 16)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(12)) }
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun bigBtn(t: String, color: Int, on: () -> Unit): Button = Button(this).apply {
        text = t
        textSize = 15f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = Ui.round(this@MainActivity, color, 12)
        stateListAnimator = null
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { on() }
    }

    private fun smallBtn(t: String, on: () -> Unit): Button = Button(this).apply {
        text = t
        textSize = 12f
        isAllCaps = false
        setTextColor(0xFF9AA5B4.toInt())
        setBackgroundColor(Color.TRANSPARENT)
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(6), 0, 0) }
        setOnClickListener { on() }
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
            ui.postDelayed({ refresh() }, 1000)
        }
    }
}

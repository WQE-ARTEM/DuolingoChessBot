package com.example.chessbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class BotService : AccessibilityService() {

    companion object {
        const val THINK_MS = 1500
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var status: TextView? = null // Сделали nullable
    private var autoBtn: Button? = null
    private var colorBtn: Button? = null
    private var engine: Engine? = null

    @Volatile
    private var auto = false
    private val busy = AtomicBoolean(false)
    private val castle = booleanArrayOf(true, true, true, true)

    private val prefs by lazy { getSharedPreferences("chess", MODE_PRIVATE) }
    private val myWhite: Boolean get() = prefs.getBoolean("white", true)

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val f = File(applicationInfo.nativeLibraryDir, "libstockfish.so")
        engine = if (f.exists()) Engine(f.absolutePath) else null
        
        showPanel()
        
        if (engine == null) {
            setStatus("Stockfish не найден — пересобери APK")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        auto = false
        engine?.stop()
        try { panel?.let { wm.removeView(it) } } catch (e: Exception) {}
        panel = null
        super.onDestroy()
    }

    private fun btn(t: String, on: () -> Unit): Button = Button(this).apply {
        text = t
        textSize = 11f
        isAllCaps = false
        minHeight = 0
        minimumHeight = 0
        setPadding(12, 6, 12, 6)
        setOnClickListener { on() }
    }

    private fun colorLabel() = if (myWhite) "Я: белые" else "Я: чёрные"

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xDD202020.toInt())
            setPadding(10, 10, 10, 10)
        }
        val statusTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            maxWidth = 700
            text = "☰ ChessBot: готов (тяни за эту строку)"
        }
        status = statusTv

        val row1 = LinearLayout(this)
        val row2 = LinearLayout(this)

        val cb = btn(colorLabel()) { toggleColor() }
        colorBtn = cb
        row1.addView(cb)
        row1.addView(btn("Настройка") { runOnce { autoSetup() } })
        row1.addView(btn("Доска") { startCalibration() })

        val ab = btn("Авто: выкл") { toggleAuto() }
        autoBtn = ab
        row2.addView(btn("Шаблоны") { runOnce { learnTemplates() } })
        row2.addView(btn("Ход") { runOnce { doMove(recognize()) } })
        row2.addView(ab)

        root.addView(statusTv)
        root.addView(row1)
        root.addView(row2)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 100
        }

        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        statusTv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt()
                    lp.y = oy + (e.rawY - sy).toInt()
                    wm.updateViewLayout(root, lp)
                }
            }
            true
        }

        try {
            wm.addView(root, lp)
            panel = root
        } catch (e: Exception) {
            android.util.Log.e("ChessBot", "Не удалось показать панель", e)
        }
    }

    private fun setStatus(s: String) {
        main.post { status?.text = s }
    }

    private fun runOnce(block: () -> Unit) {
        if (auto) {
            setStatus("Сначала выключи Авто")
            return
        }
        if (!busy.compareAndSet(false, true)) return
        Thread {
            try {
                block()
            } catch (e: Exception) {
                setStatus("Ошибка: ${e.message}")
            } finally {
                busy.set(false)
            }
        }.start()
    }

    private fun toggleColor() {
        prefs.edit().putBoolean("white", !myWhite).apply()
        Vision.templates.clear()
        colorBtn?.text = colorLabel()
        setStatus("Цвет изменён — снова нажми «Шаблоны» на начальной позиции")
    }

    private fun toggleAuto() {
        if (auto) {
            auto = false
            autoBtn?.text = "Авто: выкл"
            setStatus("Авто остановлено")
        } else {
            auto = true
            autoBtn?.text = "Авто: вкл"
            Thread {
                try {
                    // Не настроено — настраиваемся сами (нужна начальная позиция на экране)
                    if (!Vision.ready) autoSetup()
                } catch (e: Exception) {
                    auto = false
                    setStatus("Ошибка: ${e.message}")
                    main.post { autoBtn?.text = "Авто: выкл" }
                    return@Thread
                }
                autoLoop()
            }.start()
        }
    }

    private fun startCalibration() {
        val pts = ArrayList<Pair<Float, Float>>()
        val v = TextView(this).apply {
            setBackgroundColor(0x4400AAFF)
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            text = "Нажми на ЛЕВЫЙ ВЕРХНИЙ угол доски"
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                pts.add(e.rawX to e.rawY)
                if (pts.size == 1) {
                    v.text = "Теперь ПРАВЫЙ НИЖНИЙ угол доски"
                } else {
                    try { wm.removeView(v) } catch (ex: Exception) {}
                    val x1 = minOf(pts[0].first, pts[1].first)
                    val y1 = minOf(pts[0].second, pts[1].second)
                    val w = kotlin.math.abs(pts[1].first - pts[0].first)
                    val h = kotlin.math.abs(pts[1].second - pts[0].second)
                    val size = ((w + h) / 2f).toInt()
                    if (size < 100) {
                        setStatus("Доска слишком маленькая — повтори «Доска»")
                    } else {
                        prefs.edit()
                            .putInt("bx", x1.toInt())
                            .putInt("by", y1.toInt())
                            .putInt("bs", size)
                            .apply()
                        Vision.templates.clear()
                        setStatus("Доска: $size px. Теперь «Шаблоны» на начальной позиции")
                    }
                }
            }
            true
        }
        try { wm.addView(v, lp) } catch (ex: Exception) {
            setStatus("Ошибка окна: ${ex.message}")
        }
    }

    private fun grabBoard(): Pair<IntArray, Int> {
        val cap = CaptureService.instance
            ?: throw Exception("Нет захвата экрана — открой ChessBot и нажми «Разрешить запись экрана»")
        val bs = prefs.getInt("bs", 0)
        if (bs <= 0) throw Exception("Сначала нажми «Доска»")
        val px = cap.grab(prefs.getInt("bx", 0), prefs.getInt("by", 0), bs, bs)
            ?: throw Exception("Кадр не получен — подвигай экран и попробуй еще раз")
        return px to bs
    }

    private fun recognize(): Array<CharArray> {
        if (!Vision.ready) throw Exception("Сначала «Шаблоны» на начальной позиции")
        val (px, bs) = grabBoard()
        return Vision.recognize(px, bs, myWhite)
    }

    private fun learnTemplates() {
        val (px, bs) = grabBoard()
        val err = Vision.learn(px, bs, myWhite)
        if (err != null) throw Exception(err)
        resetCastle()
        setStatus("Шаблоны готовы. Жми «Ход» или «Авто»")
    }

    /** Сама находит доску, свой цвет и учит шаблоны. Нужна начальная позиция. */
    private fun autoSetup() {
        val cap = CaptureService.instance
            ?: throw Exception("Нет захвата экрана — открой ChessBot и нажми «Разрешить запись экрана»")
        val fr = cap.frame() ?: throw Exception("Кадр не получен — подвигай экран и попробуй ещё раз")
        setStatus("Ищу доску…")
        val r = Calibrate.find(fr.px, fr.w, fr.h)
            ?: throw Exception("Не нашёл доску. Открой партию с начальной позицией (все фигуры на местах), чтобы панель не закрывала доску")
        prefs.edit()
            .putInt("bx", r.x)
            .putInt("by", r.y)
            .putInt("bs", r.size)
            .putBoolean("white", r.whiteBottom)
            .apply()
        Vision.templates.clear()
        main.post { colorBtn?.text = colorLabel() }
        learnTemplates()
        setStatus("Готово: доска ${r.size}px, ${colorLabel()}. Жми «Ход» или «Авто»")
    }

    private fun resetCastle() {
        for (i in castle.indices) castle[i] = true
    }

    private fun updateCastle(b: Array<CharArray>) {
        if (b[0][4] != 'K') { castle[0] = false; castle[1] = false }
        if (b[0][7] != 'R') castle[0] = false
        if (b[0][0] != 'R') castle[1] = false
        if (b[7][4] != 'k') { castle[2] = false; castle[3] = false }
        if (b[7][7] != 'r') castle[2] = false
        if (b[7][0] != 'r') castle[3] = false
    }

    private fun castleStr(b: Array<CharArray>): String {
        val sb = StringBuilder()
        if (castle[0] && b[0][4] == 'K' && b[0][7] == 'R') sb.append('K')
        if (castle[1] && b[0][4] == 'K' && b[0][0] == 'R') sb.append('Q')
        if (castle[2] && b[7][4] == 'k' && b[7][7] == 'r') sb.append('k')
        if (castle[3] && b[7][4] == 'k' && b[7][0] == 'r') sb.append('q')
        return sb.toString()
    }

    private fun doMove(b: Array<CharArray>): Array<CharArray> {
        Chess.validate(b)?.let { throw Exception("Позиция распознана неверно: $it") }
        updateCastle(b)
        val fen = Chess.fen(b, myWhite, castleStr(b))
        setStatus("Думаю…")
        val eng = engine ?: throw Exception("Stockfish не найден")
        val mv = eng.best(fen, THINK_MS) ?: throw Exception("Ходов нет — мат или пат")
        tapMove(mv)
        setStatus("Сыграл: $mv")
        return Chess.apply(b, mv)
    }

    private fun squareCenter(file: Int, rank: Int): Pair<Float, Float> {
        val bx = prefs.getInt("bx", 0)
        val by = prefs.getInt("by", 0)
        val bs = prefs.getInt("bs", 0)
        val r = if (myWhite) 7 - rank else rank
        val c = if (myWhite) file else 7 - file
        val sq = bs / 8f
        return (bx + (c + 0.5f) * sq) to (by + (r + 0.5f) * sq)
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val latch = CountDownLatch(1)
        main.post {
            dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { latch.countDown() }
                override fun onCancelled(gestureDescription: GestureDescription?) { latch.countDown() }
            }, null)
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    private fun tapMove(uci: String) {
        val from = squareCenter(uci[0] - 'a', uci[1] - '1')
        val to = squareCenter(uci[2] - 'a', uci[3] - '1')
        tap(from.first, from.second)
        Thread.sleep(250)
        tap(to.first, to.second)
        if (uci.length > 4) {
            Thread.sleep(600)
            tap(to.first, to.second)
        }
    }

    private fun autoLoop() {
        var prevKey = ""
        var stable = 0
        var handled = ""
        var expected = ""
        var movedFrom = ""
        var movedAt = 0L

        while (auto) {
            try {
                val b = recognize()
                val k = Chess.key(b)
                if (k == prevKey) stable++ else {
                    prevKey = k
                    stable = 0
                }

                if (stable >= 2) {
                    if (k == movedFrom && System.currentTimeMillis() - movedAt > 5000) {
                        handled = ""
                        movedFrom = ""
                    }
                    if (k != handled) {
                        handled = k
                        if (Chess.isStart(b)) resetCastle()
                        val err = Chess.validate(b)
                        when {
                            k == expected -> setStatus("Жду ход соперника…")
                            err != null -> setStatus("Не распознал: $err")
                            Chess.isStart(b) && !myWhite -> setStatus("Жду первый ход белых…")
                            else -> {
                                val after = doMove(b)
                                expected = Chess.key(after)
                                movedFrom = k
                                movedAt = System.currentTimeMillis()
                                Thread.sleep(800)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                setStatus("Ошибка: ${e.message}")
                Thread.sleep(1000)
            }
            Thread.sleep(300)
        }
    }
}

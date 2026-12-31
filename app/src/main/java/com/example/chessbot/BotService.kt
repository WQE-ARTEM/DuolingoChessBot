package com.example.chessbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class BotService : AccessibilityService() {

    companion object {
        const val THINK_MS = 3000
        const val ID_NONE = 0     // доску не нашла
        const val ID_OK = 1       // шахматы определены (из базы или выучены)
        const val ID_UNKNOWN = 2  // доска есть, но таких шахмат в базе нет

        /** Откуда бот последний раз успешно взял картинку экрана (пусто — ещё не брал). */
        @Volatile
        var lastSource: String = ""
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var status: TextView? = null
    private var autoBtn: Button? = null
    private var colorBtn: Button? = null
    private var profBtn: Button? = null
    private var dialog: View? = null
    private var body: LinearLayout? = null
    private var miniBtn: Button? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var lastStatus = "Готов"

    @Volatile
    private var collapsed = false
    private var engine: Engine? = null

    @Volatile
    private var auto = false
    private val busy = AtomicBoolean(false)
    private val castle = booleanArrayOf(true, true, true, true)

    private val prefs by lazy { getSharedPreferences("chess", MODE_PRIVATE) }
    private val myWhite: Boolean get() = prefs.getBoolean("white", true)

    // ---- база шахмат ----
    private val store by lazy { ProfileStore(this) }

    // ---- подсказки и память позиций ----
    private val book by lazy { Book(filesDir) }
    private val used = HashSet<String>()          // позиции этой партии (чтобы не зациклиться)
    private var arrow: View? = null
    private val hints: Boolean get() = prefs.getBoolean("hints", false)

    private fun hideArrow() {
        main.post {
            arrow?.let { try { wm.removeView(it) } catch (e: Exception) {} }
            arrow = null
        }
    }

    private fun showArrow(uci: String) {
        val a = squareCenter(uci[0] - 'a', uci[1] - '1')
        val b = squareCenter(uci[2] - 'a', uci[3] - '1')
        val sq = prefs.getInt("bs", 0) / 8f
        hideArrow()
        main.post {
            val v = ArrowView(this, a.first, a.second, b.first, b.second, sq)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            try { wm.addView(v, lp); arrow = v } catch (e: Exception) {}
        }
    }

    /** Я сходил сам (возможно, не по стрелке), а соперник ещё нет. */
    private fun onlyIMoved(old: String, new: String): Boolean {
        if (old.length != new.length) return false
        var mine = false
        var theirs = false
        for (i in new.indices) {
            val c = new[i]
            if (c == old[i] || !c.isLetter()) continue
            if (c.isUpperCase() == myWhite) mine = true else theirs = true
        }
        return mine && !theirs
    }

    @Volatile
    private var profile: ChessProfile? = null      // активные (узнанные) шахматы

    @Volatile
    private var learnPending = false               // ждём начальную позицию, чтобы научить новые шахматы

    @Volatile
    private var relearnId: String? = null          // если не null — переучиваем этот профиль

    @Volatile
    private var reidentify = false                 // просили заново найти доску и шахматы

    @Volatile
    private var forcedId: String? = null           // шахматы, которые пользователь выбрал из базы вручную

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val f = File(applicationInfo.nativeLibraryDir, "libstockfish.so")
        engine = if (f.exists()) Engine(f.absolutePath) else null
        engine?.mode = loadMode()
        engine?.style = loadStyle()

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
        closeDialog()
        try { shotExec.shutdown() } catch (e: Exception) {}
        try { panel?.let { wm.removeView(it) } } catch (e: Exception) {}
        panel = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun btn(t: String, on: () -> Unit): Button = Button(this).apply {
        text = t
        textSize = 12f
        isAllCaps = false
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setTextColor(Color.WHITE)
        background = Ui.round(this@BotService, 0xFF3A424D.toInt(), 10)
        stateListAnimator = null
        setPadding(dp(12), dp(7), dp(12), dp(7))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        setOnClickListener { on() }
    }

    private fun fullBtn(t: String, on: () -> Unit): Button = btn(t, on).apply {
        textSize = 13f
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(4), 0, dp(4)) }
    }

    /** Кнопка плавающей панели: ширина делится по весу. */
    private fun pbtn(t: String, color: Int, weight: Float, on: () -> Unit): Button = btn(t, on).apply {
        background = Ui.round(this@BotService, color, 12)
        textSize = 13f
        setPadding(dp(6), dp(9), dp(6), dp(9))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            .apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    }

    private fun colorLabel() = if (myWhite) "♔ Белые" else "♚ Чёрные"

    private fun profLabel(): String {
        val n = profile?.name ?: if (Vision.ready) "не сохр." else "—"
        val shortName = if (n.length > 11) n.substring(0, 10) + "…" else n
        return "♞ $shortName"
    }

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(this@BotService, 0xE6161B22.toInt(), 18)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val statusTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(6), dp(4), dp(6), dp(4))
            text = "♞ Готов (тяни за эту строку)"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        status = statusTv

        val mini = btn("–") { setCollapsed(true) }.apply { textSize = 15f }
        miniBtn = mini

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(statusTv)
        header.addView(mini)

        val bodyLl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body = bodyLl

        val rowA = LinearLayout(this)
        val ab = pbtn("▶ Авто", 0xFF2E9E5B.toInt(), 2f) { toggleAuto() }
        autoBtn = ab
        val cb = pbtn(colorLabel(), 0xFF3A424D.toInt(), 1.4f) { toggleColor() }
        colorBtn = cb
        rowA.addView(ab)
        rowA.addView(cb)

        val rowB = LinearLayout(this)
        val pb = pbtn(profLabel(), 0xFF3A424D.toInt(), 1.6f) { showProfiles() }
        profBtn = pb
        rowB.addView(pb)
        rowB.addView(pbtn("⚠ Ошибка", 0xFFC77A1E.toInt(), 1.3f) { showErrorDialog() })
        rowB.addView(pbtn("⋯", 0xFF3A424D.toInt(), 0.5f) { showMoreDialog() })

        bodyLl.addView(rowA)
        bodyLl.addView(rowB)

        root.addView(header)
        root.addView(bodyLl)

        val lp = WindowManager.LayoutParams(
            dp(290),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(6)
            y = dp(60)
        }
        panelLp = lp

        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        statusTv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx
                    val dy = e.rawY - sy
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(8)) moved = true
                    if (moved) {
                        lp.x = ox + dx.toInt()
                        lp.y = oy + dy.toInt()
                        wm.updateViewLayout(root, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && collapsed) setCollapsed(false)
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

    /** Свернуть панель в маленький значок ♞ (тап по нему — развернуть). */
    private fun setCollapsed(c: Boolean) {
        collapsed = c
        main.post {
            body?.visibility = if (c) View.GONE else View.VISIBLE
            miniBtn?.visibility = if (c) View.GONE else View.VISIBLE
            status?.let { tv ->
                tv.text = if (c) "♞" else lastStatus
                tv.textSize = if (c) 24f else 12f
                val l = tv.layoutParams as LinearLayout.LayoutParams
                l.width = if (c) LinearLayout.LayoutParams.WRAP_CONTENT else 0
                l.weight = if (c) 0f else 1f
                tv.layoutParams = l
            }
            panelLp?.let { p ->
                p.width = if (c) WindowManager.LayoutParams.WRAP_CONTENT else dp(290)
                try { panel?.let { wm.updateViewLayout(it, p) } } catch (e: Exception) {}
            }
        }
    }

    private fun updateAutoBtn() {
        main.post {
            autoBtn?.text = if (auto) "■ Стоп" else "▶ Авто"
            autoBtn?.background = Ui.round(
                this, if (auto) 0xFFD64545.toInt() else 0xFF2E9E5B.toInt(), 12
            )
            // Пока бот играет — экран не должен гаснуть (на выключенном экране бот слепой)
            panelLp?.let { lp ->
                lp.flags = if (auto) {
                    lp.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                } else {
                    lp.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
                }
                try { panel?.let { wm.updateViewLayout(it, lp) } } catch (e: Exception) {}
            }
        }
    }

    // ------------------------------------------------------------------
    //          Нагрузка на устройство: режимы и защита от перегрева
    // ------------------------------------------------------------------

    private fun loadMode(): Engine.Mode {
        val n = prefs.getString("mode", "NORMAL") ?: "NORMAL"
        return try {
            Engine.Mode.valueOf(n)
        } catch (e: Exception) {
            Engine.Mode.NORMAL
        }
    }

    private fun modeHint(m: Engine.Mode): String = when (m) {
        Engine.Mode.COOL -> "почти не греется, играет чуть слабее"
        Engine.Mode.NORMAL -> "золотая середина"
        Engine.Mode.MAX -> "сильный, но греется"
        Engine.Mode.MONSTER -> "максимальная сила: 6 потоков, до 8 с на ход — сильно греется"
    }

    private fun cycleMode() {
        val cur = engine?.mode ?: loadMode()
        val next = when (cur) {
            Engine.Mode.COOL -> Engine.Mode.NORMAL
            Engine.Mode.NORMAL -> Engine.Mode.MAX
            Engine.Mode.MAX -> Engine.Mode.MONSTER
            Engine.Mode.MONSTER -> Engine.Mode.COOL
        }
        engine?.mode = next
        prefs.edit().putString("mode", next.name).apply()
        setStatus("Режим: ${next.label} — ${modeHint(next)}")
    }

    private fun loadStyle(): Engine.Style {
        val n = prefs.getString("style", "HUMAN") ?: "HUMAN"
        return try {
            Engine.Style.valueOf(n)
        } catch (e: Exception) {
            Engine.Style.HUMAN
        }
    }

    private fun styleHint(st: Engine.Style): String = when (st) {
        Engine.Style.PERFECT -> "идеальные ходы без пауз"
        Engine.Style.HUMAN -> "около 2300 Эло, иногда неточный ход, живые паузы"
        Engine.Style.AMATEUR -> "около 1800 Эло, чаще ошибается, паузы подольше"
        Engine.Style.BEGINNER -> "около 1400 Эло, много неточностей, думает долго"
    }

    private fun cycleStyle() {
        val cur = engine?.style ?: loadStyle()
        val next = when (cur) {
            Engine.Style.PERFECT -> Engine.Style.HUMAN
            Engine.Style.HUMAN -> Engine.Style.AMATEUR
            Engine.Style.AMATEUR -> Engine.Style.BEGINNER
            Engine.Style.BEGINNER -> Engine.Style.PERFECT
        }
        engine?.style = next
        prefs.edit().putString("style", next.name).apply()
        setStatus("Стиль: ${next.label} — ${styleHint(next)}")
    }

    private val rnd = java.util.Random()

    /** Живая пауза перед ходом: обычно 1–3 секунды, иногда «задумался» подольше. Только в Авто. */
    private fun humanPause(st: Engine.Style) {
        if (!auto || st == Engine.Style.PERFECT) return
        val base = when (st) {
            Engine.Style.HUMAN -> 700 + rnd.nextInt(1800)
            Engine.Style.AMATEUR -> 1000 + rnd.nextInt(2800)
            Engine.Style.BEGINNER -> 1500 + rnd.nextInt(4000)
            Engine.Style.PERFECT -> 0
        }
        val extra = if (rnd.nextInt(100) < 12) 2000 + rnd.nextInt(4000) else 0
        var left = base + extra
        while (left > 0 && auto) {
            val step = minOf(200, left)
            Thread.sleep(step.toLong())
            left -= step
        }
    }

    /** Тепловое состояние устройства: 0 — норма, 1 — тепло, 2 — горячо, 3 — очень горячо, 4+ — критично. */
    private fun thermalStatus(): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        return try {
            (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus
        } catch (e: Exception) {
            0
        }
    }

    /** Кнопка «⋯»: редко нужное. */
    private fun showMoreDialog() {
        openDialog("Ещё", "Обычно хватает «Авто». Здесь — ручные действия.", false) { card ->
            card.addView(fullBtn("Стиль игры: ${(engine?.style ?: loadStyle()).label} — нажми, чтобы сменить") {
                cycleStyle()
                closeDialog()
                showMoreDialog()
            })
            card.addView(fullBtn("Нагрузка: ${(engine?.mode ?: loadMode()).label} — нажми, чтобы сменить") {
                cycleMode()
                closeDialog()
                showMoreDialog()
            })
            card.addView(fullBtn("Режим: ${if (hints) "подсказки стрелкой" else "бот ходит сам"} — нажми, чтобы сменить") {
                prefs.edit().putBoolean("hints", !hints).apply()
                hideArrow()
                closeDialog()
                showMoreDialog()
            })
            card.addView(fullBtn("Сделать один ход") {
                closeDialog()
                runOnce { oneMove() }
            })
            card.addView(fullBtn("Найти доску и шахматы заново") {
                closeDialog()
                runOnce { autoSetup() }
            })
            card.addView(fullBtn("Доска вручную (тап по 2 углам)") {
                closeDialog()
                startCalibration()
            })
            card.addView(fullBtn("Выучить шахматы с текущей доски") {
                closeDialog()
                runOnce { learnTemplates() }
            })
            card.addView(fullBtn("Закрыть") { closeDialog() })
        }
    }

    private fun setStatus(s: String) {
        lastStatus = s
        main.post { if (!collapsed) status?.text = s }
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

    // ------------------------------------------------------------------
    //                         Диалоги (поверх экрана)
    // ------------------------------------------------------------------

    private fun closeDialog() {
        val d = dialog ?: return
        dialog = null
        try { wm.removeView(d) } catch (e: Exception) {}
    }

    /** Окно-диалог. Вызывать только из главного потока. build кладёт в карточку кнопки и поля. */
    private fun openDialog(heading: String, message: String?, input: Boolean, build: (LinearLayout) -> Unit) {
        closeDialog()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(this@BotService, 0xF2161B22.toInt(), 18)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        card.addView(TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
            setText(heading)
        })
        if (message != null) {
            card.addView(TextView(this).apply {
                setTextColor(0xFFB8C0CC.toInt())
                textSize = 13f
                setPadding(0, 0, 0, dp(10))
                setText(message)
            })
        }
        build(card)

        val sv = ScrollView(this)
        sv.addView(card)
        val dm = resources.displayMetrics
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!input) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val lp = WindowManager.LayoutParams(
            (dm.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (dm.heightPixels * 0.06f).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        }
        try {
            wm.addView(sv, lp)
            dialog = sv
        } catch (e: Exception) {
            setStatus("Ошибка окна: ${e.message}")
        }
    }

    /** «Во что играем?» — поле названия + быстрые варианты. Если клавиатура не открывается — жми варианты. */
    private fun showNameDialog(heading: String, def: String, cancelLabel: String, onDone: (String?) -> Unit) {
        openDialog(
            heading,
            "Во что играем? Подпиши эти шахматы — в следующий раз я узнаю их сама и сразу начну играть.",
            true
        ) { card ->
            val et = EditText(this).apply {
                setText(def)
                setSelectAllOnFocus(true)
                setTextColor(Color.WHITE)
                setHintTextColor(0xFF999999.toInt())
                hint = "Название"
                textSize = 16f
                setSingleLine(true)
            }
            card.addView(et)

            val chips1 = LinearLayout(this)
            val chips2 = LinearLayout(this)
            chips1.addView(btn("Duolingo") { et.setText("Duolingo"); et.setSelection(et.text.length) })
            chips1.addView(btn("Chess.com") { et.setText("Chess.com"); et.setSelection(et.text.length) })
            chips2.addView(btn("Lichess") { et.setText("Lichess"); et.setSelection(et.text.length) })
            chips2.addView(btn("Другие") { et.setText("Другие"); et.setSelection(et.text.length) })
            card.addView(chips1)
            card.addView(chips2)

            val row = LinearLayout(this)
            row.addView(btn("Сохранить") {
                val nm = et.text.toString().trim().ifEmpty { def }
                closeDialog()
                onDone(nm)
            })
            row.addView(btn(cancelLabel) {
                closeDialog()
                onDone(null)
            })
            card.addView(row)
        }
    }

    /** Блокирующий вопрос про название — вызывать из рабочего потока. null — «не сохранять». */
    private fun askName(heading: String, def: String): String? {
        val latch = CountDownLatch(1)
        val out = arrayOfNulls<String>(1)
        main.post {
            showNameDialog(heading, def, "Не сохранять") { nm ->
                out[0] = nm
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.MINUTES)
        return out[0]
    }

    /** Предложение научить новые шахматы (когда доска есть, а в базе таких нет). */
    private fun offerNewChess() {
        main.post {
            openDialog(
                "Не узнаю эти шахматы",
                "Таких нет в моей базе. Научить новые? Нужна партия с НАЧАЛЬНОЙ позиции (все фигуры на местах). " +
                    "Я запомню, как выглядят фигуры, и спрошу название.",
                false
            ) { card ->
                card.addView(fullBtn("Научить новые шахматы") {
                    closeDialog()
                    requestLearn(null)
                })
                card.addView(fullBtn("Это шахматы из базы — выбрать вручную") {
                    closeDialog()
                    showPickDialog()
                })
                card.addView(fullBtn("Не сейчас") { closeDialog() })
            }
        }
    }

    /** Кнопка «Ошибка!» — сказать боту, что именно не так. */
    private fun showErrorDialog() {
        val p = profile
        openDialog(
            "Что не так?",
            "Сейчас: " + (p?.name ?: if (Vision.ready) "шахматы не сохранены" else "шахматы не определены"),
            false
        ) { card ->
            card.addView(fullBtn("Это другие шахматы — научить новые") {
                closeDialog()
                requestLearn(null)
            })
            if (p != null) {
                card.addView(fullBtn("«${p.name}»: неверно читает фигуры — переучить") {
                    closeDialog()
                    requestLearn(p.id)
                })
                card.addView(fullBtn("Удалить «${p.name}» из базы") {
                    closeDialog()
                    deleteProfile(p)
                })
            }
            card.addView(fullBtn("Выбрать шахматы из базы вручную") {
                closeDialog()
                showPickDialog()
            })
            card.addView(fullBtn("Доска найдена не там — искать заново") {
                closeDialog()
                reidentify = true
                if (!auto) runOnce { autoSetup() }
            })
            card.addView(fullBtn("Закрыть") { closeDialog() })
        }
    }

    /** Кнопка «Шахматы: …» — список базы: переименовать, удалить, научить новые. */
    private fun showProfiles() {
        val list = store.all()
        openDialog(
            "Мои шахматы",
            if (list.isEmpty()) "Пока пусто. Открой партию с начальной позиции и нажми «Научить новые»."
            else "✎ — переименовать, ✕ — удалить (нажми два раза).",
            false
        ) { card ->
            for (p in list) {
                val row = LinearLayout(this)
                val mark = if (profile?.id == p.id) "● " else ""
                val nameTv = TextView(this).apply {
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    setText(mark + p.name)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(nameTv)
                row.addView(btn("✎") {
                    closeDialog()
                    showNameDialog("Переименовать", p.name, "Отмена") { nm ->
                        if (nm != null) renameProfile(p, nm)
                    }
                })
                val xb = btn("✕") {}
                var armed = false
                xb.setOnClickListener {
                    if (!armed) {
                        armed = true
                        xb.text = "Точно?"
                    } else {
                        closeDialog()
                        deleteProfile(p)
                    }
                }
                row.addView(xb)
                card.addView(row)
            }
            card.addView(fullBtn("➕ Научить новые шахматы") {
                closeDialog()
                requestLearn(null)
            })
            card.addView(fullBtn("Закрыть") { closeDialog() })
        }
    }

    /** «Я сам скажу, какие это шахматы»: выбор из базы вручную (если сама не узнала). */
    private fun showPickDialog() {
        val list = store.all()
        openDialog(
            "Выбери шахматы из базы",
            if (list.isEmpty()) "База пуста — сначала научи новые шахматы."
            else "Нажми на те, во что играешь сейчас. Читать доску буду именно по ним.",
            false
        ) { card ->
            for (p in list) {
                val mark = if (profile?.id == p.id) "● " else ""
                card.addView(fullBtn(mark + p.name) {
                    closeDialog()
                    forcedId = p.id
                    reidentify = true
                    if (!auto) runOnce { autoSetup() }
                })
            }
            if (forcedId != null) {
                card.addView(fullBtn("Снова определять автоматически") {
                    closeDialog()
                    forcedId = null
                    reidentify = true
                    if (!auto) runOnce { autoSetup() }
                })
            }
            card.addView(fullBtn("➕ Научить новые шахматы") {
                closeDialog()
                requestLearn(null)
            })
            card.addView(fullBtn("Закрыть") { closeDialog() })
        }
    }

    /** Если такое название уже есть (две версии Duolingo) — добавляем номер. */
    private fun uniqueName(n: String): String {
        val names = store.all().map { it.name }
        if (n !in names) return n
        var i = 2
        while ("$n $i" in names) i++
        return "$n $i"
    }

    private fun renameProfile(p: ChessProfile, nm: String) {
        val np = p.withName(nm)
        store.save(np)
        if (profile?.id == p.id) profile = np
        profBtn?.text = profLabel()
        setStatus("Переименовано: «$nm»")
    }

    private fun deleteProfile(p: ChessProfile) {
        store.delete(p.id)
        if (forcedId == p.id) forcedId = null
        if (profile?.id == p.id) {
            profile = null
            Vision.reset()
            reidentify = true
        }
        profBtn?.text = profLabel()
        setStatus("Удалено из базы: «${p.name}»")
    }

    /** Научить новые шахматы (relearn != null — переучить этот профиль). */
    private fun requestLearn(relearn: String?) {
        relearnId = relearn
        if (auto) {
            learnPending = true
            setStatus("Открой НОВУЮ партию (все фигуры на местах) — научу…")
        } else {
            runOnce { learnNow(false) }
        }
    }

    // ------------------------------------------------------------------

    private fun toggleColor() {
        prefs.edit().putBoolean("white", !myWhite).apply()
        colorBtn?.text = colorLabel()
        setStatus("Цвет изменён: ${colorLabel()}")
    }

    private fun toggleAuto() {
        if (auto) {
            auto = false
            updateAutoBtn()
            setStatus("Авто остановлено")
        } else {
            auto = true
            updateAutoBtn()
            reidentify = true // при каждом включении сверяемся с базой шахмат
            Thread {
                try {
                    autoLoop()
                } catch (e: Exception) {
                    auto = false
                    setStatus("Ошибка: ${e.message}")
                    updateAutoBtn()
                }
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
                        setStatus("Доска слишком маленькая — повтори «Доска вручную» в меню ⋯")
                    } else {
                        prefs.edit()
                            .putInt("bx", x1.toInt())
                            .putInt("by", y1.toInt())
                            .putInt("bs", size)
                            .apply()
                        setStatus("Доска: $size px. Дальше: ⋯ → «Выучить шахматы» на начальной позиции (если шахматы новые)")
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
        val bs = prefs.getInt("bs", 0)
        if (bs <= 0) throw Exception("Доска не найдена — нажми «Авто» или ⋯ → «Доска вручную»")
        // стрелка не должна попасть на снимок, иначе распознавание ошибётся
        val a = arrow
        if (a != null) {
            main.post { a.visibility = View.INVISIBLE }
            Thread.sleep(120)
        }
        val shot = grabRegion(prefs.getInt("bx", 0), prefs.getInt("by", 0), bs, bs)
        if (a != null) main.post { a.visibility = View.VISIBLE }
        val px = shot
            ?: throw Exception(noPictureMsg())
        return px to bs
    }

    private fun recognize(): Array<CharArray> {
        if (!Vision.ready) throw Exception("Шахматы не определены — нажми «Авто» (нужна начальная позиция)")
        val (px, bs) = grabBoard()
        return Vision.recognize(px, bs, myWhite)
    }

    // ------------------------------------------------------------------
    //      Откуда бот берёт картинку экрана: два независимых способа
    //  1) снимок через «Спец. возможности» (Android 11+) — по требованию, без записи экрана;
    //  2) запись экрана (MediaProjection) — запасной.
    //  Если оба дают чёрный кадр — приложение запретило снимки (защита Android).
    // ------------------------------------------------------------------

    private val shotExec = Executors.newSingleThreadExecutor()

    @Volatile
    private var lastShotAt = 0L

    @Volatile
    private var shotFailUntil = 0L   // после сбоя снимка через спец. возможности пару секунд его не пробуем

    @Volatile
    private var shotErr = 0

    private val blockedMsg =
        "Экран защищён: приложение запрещает снимки экрана (виден чёрный кадр), доску не вижу. " +
            "Это запрет Android — обойти нельзя"

    /** Система пускает снимки через «Спец. возможности» не чаще раза в ~треть секунды — ждём свою очередь. */
    private fun waitShotSlot() {
        val wait = 360L - (System.currentTimeMillis() - lastShotAt)
        if (wait > 0) Thread.sleep(wait)
    }

    /** Снимок всего экрана через «Спец. возможности». null — не вышло. */
    private fun a11yShot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        waitShotSlot()
        lastShotAt = System.currentTimeMillis()

        val latch = CountDownLatch(1)
        val out = arrayOfNulls<Bitmap>(1)
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                shotExec,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        try {
                            val hb = result.hardwareBuffer
                            val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                            out[0] = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            hb.close()
                        } catch (e: Exception) {
                            shotErr = -1
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        shotErr = errorCode
                        latch.countDown()
                    }
                }
            )
        } catch (e: Exception) {
            shotErr = -2
            shotFailUntil = System.currentTimeMillis() + 15000
            return null
        }
        if (!latch.await(2, TimeUnit.SECONDS)) shotErr = -3
        val b = out[0]
        if (b == null) {
            if (shotErr != 3) shotFailUntil = System.currentTimeMillis() + 15000
        } else {
            shotErr = 0
        }
        return b
    }

    /** Почти весь кадр чёрный? (Так выглядит окно, где приложение запретило снимки экрана.) */
    private fun mostlyBlack(px: IntArray, share: Float): Boolean {
        if (px.isEmpty()) return true
        val step = maxOf(1, px.size / 600)
        var dark = 0
        var total = 0
        var i = 0
        while (i < px.size) {
            val c = px[i]
            if (((c shr 16) and 255) <= 8 && ((c shr 8) and 255) <= 8 && (c and 255) <= 8) dark++
            total++
            i += step
        }
        return dark.toFloat() / total >= share
    }

    private fun a11yAllowed(): Boolean =
        Build.VERSION.SDK_INT >= 30 && System.currentTimeMillis() >= shotFailUntil

    /** Кусок экрана (x, y, w, h) пикселями. null — картинки нет ни из одного способа. */
    private fun grabRegion(x: Int, y: Int, w: Int, h: Int): IntArray? {
        var blocked = false

        if (a11yAllowed()) {
            val b = a11yShot()
            if (b != null) {
                var arr: IntArray? = null
                if (x >= 0 && y >= 0 && x + w <= b.width && y + h <= b.height) {
                    arr = IntArray(w * h)
                    b.getPixels(arr, 0, w, x, y, w, h)
                }
                b.recycle()
                if (arr != null) {
                    if (!mostlyBlack(arr, 0.98f)) {
                        lastSource = "снимок через спец. возможности"
                        CaptureService.instance?.setPaused(true)   // запись экрана пока не нужна — не греем
                        return arr
                    }
                    blocked = true
                }
            }
        }

        val cap = CaptureService.instance
        if (cap != null) {
            cap.setPaused(false)
            cap.checkSize()
            val arr = cap.grab(x, y, w, h)
            if (arr != null) {
                if (!mostlyBlack(arr, 0.98f)) {
                    lastSource = "запись экрана"
                    return arr
                }
                blocked = true
            }
        }

        if (blocked) throw Exception(blockedMsg)
        return null
    }

    /** Весь экран пикселями (для поиска доски). */
    private fun captureFull(): CaptureService.Frame {
        var blocked = false

        if (a11yAllowed()) {
            val b = a11yShot()
            if (b != null) {
                val w = b.width
                val h = b.height
                val arr = IntArray(w * h)
                b.getPixels(arr, 0, w, 0, 0, w, h)
                b.recycle()
                if (!mostlyBlack(arr, 0.8f)) {
                    lastSource = "снимок через спец. возможности"
                    CaptureService.instance?.setPaused(true)
                    return CaptureService.Frame(arr, w, h)
                }
                blocked = true
            }
        }

        val cap = CaptureService.instance
        if (cap != null) {
            cap.setPaused(false)
            cap.checkSize()
            val fr = cap.frame()
            if (fr != null) {
                if (!mostlyBlack(fr.px, 0.8f)) {
                    lastSource = "запись экрана"
                    return fr
                }
                blocked = true
            }
        }

        if (blocked) throw Exception(blockedMsg)
        throw Exception(noPictureMsg())
    }

    private fun noPictureMsg(): String {
        if (Build.VERSION.SDK_INT >= 30 && shotErr == 2) {
            return "Нет доступа к снимкам экрана — выключи и снова включи ChessBot в «Спец. возможностях»"
        }
        return if (CaptureService.instance == null) {
            "Не вижу экран — выключи и снова включи ChessBot в «Спец. возможностях» " +
                "или открой приложение ChessBot и нажми «Разрешить запись экрана»"
        } else {
            "Кадр не получен — подвигай экран и попробуй ещё раз"
        }
    }

    /** Если плавающая панель закрыла доску — сдвигаем её (под ней бот не видит клетки). */
    private fun avoidBoard(bx: Int, by: Int, bs: Int) {
        main.post {
            val p = panel
            val lp = panelLp
            if (p != null && lp != null && p.width > 0 && p.height > 0) {
                val loc = IntArray(2)
                p.getLocationOnScreen(loc)
                val l = loc[0]
                val t = loc[1]
                val overlaps = l < bx + bs && l + p.width > bx && t < by + bs && t + p.height > by
                if (overlaps) {
                    val screenH = resources.displayMetrics.heightPixels
                    val gap = dp(6)
                    val newTop = when {
                        by - p.height - gap >= dp(30) -> by - p.height - gap
                        by + bs + gap + p.height <= screenH -> by + bs + gap
                        else -> -1
                    }
                    if (newTop >= 0) {
                        lp.y = lp.y + (newTop - t)
                        try { wm.updateViewLayout(p, lp) } catch (e: Exception) {}
                    } else if (!collapsed) {
                        setCollapsed(true)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    //                 Поиск шахмат на экране и база
    // ------------------------------------------------------------------

    /**
     * Весь экран одним кадром. hide=true — на момент снимка прячем плавающую панель,
     * чтобы она не закрыла доску при поиске.
     */
    private fun frameOrThrow(hide: Boolean = false): CaptureService.Frame {
        if (hide) {
            if (a11yAllowed()) waitShotSlot()   // ждём очередь ДО того, как спрячем панель
            setPanelAlpha(0f)
            Thread.sleep(180)
        }
        try {
            return captureFull()
        } finally {
            if (hide) setPanelAlpha(1f)
        }
    }

    private fun setPanelAlpha(a: Float) {
        main.post { panel?.alpha = a }
    }

    private fun crop(fr: CaptureService.Frame, x: Int, y: Int, s: Int): IntArray {
        val arr = IntArray(s * s)
        for (j in 0 until s) System.arraycopy(fr.px, (y + j) * fr.w + x, arr, j * s, s)
        return arr
    }

    private fun saveGeometry(x: Int, y: Int, s: Int, white: Boolean?) {
        val e = prefs.edit().putInt("bx", x).putInt("by", y).putInt("bs", s)
        if (white != null) e.putBoolean("white", white)
        e.apply()
        main.post { colorBtn?.text = colorLabel() }
        avoidBoard(x, y, s)
    }

    private fun setActive(p: ChessProfile?) {
        profile = p
        if (p != null) Vision.activate(p)
        main.post { profBtn?.text = profLabel() }
    }

    /**
     * Смотрит на экран и решает, какие это шахматы.
     * ID_OK — нашла в базе (или только что выучила новые), доска запомнена.
     * ID_UNKNOWN — доска есть, но таких шахмат в базе нет.
     * ID_NONE — доски не видно.
     */
    private fun identify(): Int {
        val fr = frameOrThrow(true)
        setStatus("Ищу доску и шахматы…")
        val list = store.all()
        val forced = forcedId?.let { id -> list.firstOrNull { it.id == id } }

        // 1) Начальная позиция: самый надёжный случай (заодно узнаём свой цвет)
        val st = Calibrate.find(fr.px, fr.w, fr.h, false)
        if (st != null) {
            val white = st.whiteBottom ?: true
            val img = crop(fr, st.x, st.y, st.size)
            var best: ChessProfile? = null
            var bestD = Float.MAX_VALUE
            for (p in list) {
                val d = Vision.startMatch(img, st.size, white, p) ?: continue
                if (d < bestD) {
                    bestD = d
                    best = p
                }
            }
            saveGeometry(st.x, st.y, st.size, white)
            val hit = forced ?: best
            if (hit != null) {
                setActive(hit)
                resetCastle()
                setStatus("Шахматы: «${hit.name}» (" + (if (forced != null) "выбраны вручную" else "из базы") + "). ${colorLabel()}")
                return ID_OK
            }
            // В базе таких нет — учим и спрашиваем название
            return if (learnFromStart(img, st.size, white, null)) ID_OK else ID_NONE
        }

        // 2) Партия уже идёт: ищем доску по шахматной раскраске и сверяем с базой
        val any = Calibrate.find(fr.px, fr.w, fr.h, true)
        if (any != null) {
            val white = prefs.getBoolean("white", true)
            val img = crop(fr, any.x, any.y, any.size)
            var best: ChessProfile? = null
            var bestD = Float.MAX_VALUE
            for (p in list) {
                val d = Vision.anyMatch(img, any.size, white, p) ?: continue
                if (d < bestD) {
                    bestD = d
                    best = p
                }
            }
            val hit = forced ?: best
            if (hit != null && (forced != null || bestD <= Vision.ANY_MAX)) {
                saveGeometry(any.x, any.y, any.size, null)
                setActive(hit)
                setStatus("Шахматы: «${hit.name}» (" + (if (forced != null) "выбраны вручную" else "из базы") + "). ${colorLabel()}")
                return ID_OK
            }
            setStatus("Не узнаю эти шахматы — их нет в базе. Начни новую партию, я научусь")
            return ID_UNKNOWN
        }

        setStatus("Не вижу доску. Открой партию (панель не должна закрывать доску)")
        return ID_NONE
    }

    /**
     * Учит шахматы по снимку начальной позиции и сохраняет в базу.
     * replace != null — переучиваем этот профиль (название не спрашиваем).
     */
    private fun learnFromStart(img: IntArray, s: Int, white: Boolean, replace: ChessProfile?): Boolean {
        val err = Vision.learn(img, s, white)
        if (err != null) {
            setStatus(err)
            return false
        }
        resetCastle()
        val def = "Шахматы ${store.all().size + 1}"
        val name: String = replace?.name
            ?: askName("Нашёл новые шахматы", def)?.let { uniqueName(it) }
            ?: run {
                setActive(null)
                setStatus("Играю без сохранения в базу")
                return true
            }
        val id = replace?.id ?: ("p" + System.currentTimeMillis())
        val p = Vision.makeProfile(id, name)
        store.save(p)
        setActive(p)
        setStatus("Сохранено в базу: «$name». ${colorLabel()}")
        return true
    }

    /**
     * Находит начальную позицию на экране и учит по ней новые шахматы.
     * wait=true (Авто включено): если позиции пока нет — просто ждём, вернёт false.
     */
    private fun learnNow(wait: Boolean): Boolean {
        val fr = frameOrThrow(true)
        val st = Calibrate.find(fr.px, fr.w, fr.h, false)
        if (st == null) {
            if (wait) {
                setStatus("Жду начальную позицию новых шахмат (все фигуры на местах)…")
            } else {
                relearnId = null
                setStatus("Не нашла начальную позицию. Открой партию с фигурами на местах (панель не должна закрывать доску)")
            }
            return false
        }
        val white = st.whiteBottom ?: true
        val img = crop(fr, st.x, st.y, st.size)
        val rid = relearnId
        val old = if (rid == null) null else store.all().firstOrNull { it.id == rid }
        saveGeometry(st.x, st.y, st.size, white)
        val ok = learnFromStart(img, st.size, white, old)
        if (ok) relearnId = null
        return ok
    }

    /** Меню ⋯ «Найти заново»: найти доску и шахматы по базе (если таких нет — научить). */
    private fun autoSetup() {
        reidentify = false
        val res = identify()
        if (res == ID_UNKNOWN) offerNewChess()
    }

    /** Меню ⋯ «Выучить»: выучить шахматы с текущей доски (после ручной калибровки) и сохранить в базу. */
    private fun learnTemplates() {
        val (px, bs) = grabBoard()
        learnFromStart(px, bs, myWhite, null)
    }

    private fun oneMove() {
        if (!Vision.ready && identify() != ID_OK) return
        doMove(recognize())
    }

    // ------------------------------------------------------------------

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

    /**
     * Мини-игра без королей («получи максимальное материальное преимущество» и т.п.).
     * Stockfish без королей не работает — считаем по материалу (Material.kt).
     */
    private fun materialMove(b: Array<CharArray>): Array<CharArray> {
        // «Наши» фигуры — те, что ближе к нижнему краю экрана (игрок всегда играет снизу)
        var wSum = 0
        var wN = 0
        var bSum = 0
        var bN = 0
        for (r in 0 until 8) for (f in 0 until 8) {
            val p = b[r][f]
            if (p == ' ' || p == '?') continue
            val screenRow = if (myWhite) 7 - r else r
            if (p.isUpperCase()) {
                wSum += screenRow
                wN++
            } else {
                bSum += screenRow
                bN++
            }
        }
        val weWhite = when {
            wN == 0 -> false
            bN == 0 -> true
            wSum * bN == bSum * wN -> myWhite
            else -> wSum * bN > bSum * wN
        }
        // Наши пешки идут вверх по экрану: в номерах горизонталей это +1, если белые снизу, иначе -1
        val upDir = if (myWhite) 1 else -1
        val dirW = if (weWhite) upDir else -upDir

        setStatus("Мини-игра без королей: считаю по материалу…")
        val mv = Material.best(b, weWhite, dirW, 700L) ?: throw Exception("Ходов нет")
        tapMove(mv)
        setStatus("Сыграл: $mv (по материалу)")
        return Chess.apply(b, mv)
    }

    private fun doMove(b: Array<CharArray>): Array<CharArray> {
        Chess.validate(b)?.let { throw Exception("Позиция распознана неверно: $it") }
        if (Chess.noKings(b)) return materialMove(b)
        updateCastle(b)
        val fen = Chess.fen(b, myWhite, castleStr(b))
        val th = thermalStatus()
        if (th >= 3) {
            setStatus("Устройство перегрето — пауза, чтобы остыть…")
            Thread.sleep(if (th >= 4) 3000L else 1500L)
        }
        setStatus(if (th >= 2) "Думаю… (устройство горячее — экономлю)" else "Думаю…")
        val eng = engine ?: throw Exception("Stockfish не найден")
        if (Chess.isStart(b)) used.clear()
        val full = eng.style == Engine.Style.PERFECT
        val saved = if (full && used.add(fen)) book.get(fen) else null
        val mv = saved ?: eng.best(fen, th) ?: throw Exception("Ходов нет — мат или пат")
        if (full) book.put(fen, mv)
        if (hints) {
            showArrow(mv)
            setStatus("Подсказка: $mv")
        } else {
            if (saved == null) humanPause(eng.style)
            tapMove(mv)
            setStatus(if (saved != null) "Из памяти: $mv" else "Сыграл: $mv")
        }
        return Chess.apply(b, mv)
    }

    private fun squareCenter(file: Int, rank: Int, jitter: Boolean = false): Pair<Float, Float> {
        val bx = prefs.getInt("bx", 0)
        val by = prefs.getInt("by", 0)
        val bs = prefs.getInt("bs", 0)
        val r = if (myWhite) 7 - rank else rank
        val c = if (myWhite) file else 7 - file
        val sq = bs / 8f
        var cx = bx + (c + 0.5f) * sq
        var cy = by + (r + 0.5f) * sq
        if (jitter) {
            // палец не попадает ровно в центр: сдвиг до ±20% клетки (внутри клетки)
            cx += (rnd.nextFloat() - 0.5f) * sq * 0.4f
            cy += (rnd.nextFloat() - 0.5f) * sq * 0.4f
        }
        return cx to cy
    }

    private fun tap(x: Float, y: Float, durMs: Long = 60L) {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durMs))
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
        val human = auto && (engine?.style ?: loadStyle()) != Engine.Style.PERFECT
        val from = squareCenter(uci[0] - 'a', uci[1] - '1', human)
        val to = squareCenter(uci[2] - 'a', uci[3] - '1', human)
        tap(from.first, from.second, if (human) 50L + rnd.nextInt(70) else 60L)
        Thread.sleep(if (human) 180L + rnd.nextInt(320) else 250L)
        tap(to.first, to.second, if (human) 50L + rnd.nextInt(70) else 60L)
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
        var startSeen = false
        var startMis = 0
        var bad = 0
        var lastTry = 0L
        var ready = false      // шахматы определены, доска найдена
        var offered = false
        var everReady = false
        var idleTries = 0                         // сколько раз подряд не нашла доску
        var lastChangeAt = System.currentTimeMillis()   // когда на доске последний раз что-то менялось

        fun resetState() {
            prevKey = ""
            stable = 0
            handled = ""
            expected = ""
            movedFrom = ""
            bad = 0
        }

        while (auto) {
            try {
                // Попросили научить новые шахматы (кнопка «Ошибка!» / предложение бота)
                if (learnPending) {
                    if (learnNow(true)) {
                        learnPending = false
                        ready = true
                        everReady = true
                        startSeen = true
                        startMis = 0
                        resetState()
                    } else {
                        Thread.sleep(1000)
                    }
                    continue
                }

                if (reidentify) {
                    reidentify = false
                    ready = false
                }

                // Смотрим, какие шахматы на экране: есть в базе — играем, нет — предлагаем новые
                if (!ready || !Vision.ready) {
                    ready = false
                    val res = identify()
                    if (res == ID_OK) {
                        ready = true
                        everReady = true
                        offered = false
                        startSeen = true
                        startMis = 0
                        idleTries = 0
                        lastChangeAt = System.currentTimeMillis()
                        resetState()
                    } else {
                        if (res == ID_UNKNOWN && !offered) {
                            offered = true
                            offerNewChess()
                        }
                        // доски нет — ищем всё реже (поиск по всему экрану — самое тяжёлое место)
                        idleTries++
                        Thread.sleep(minOf(1200L + idleTries * 400L, 3500L))
                        continue
                    }
                }

                val (px, bs) = grabBoard()

                // Начальная позиция на экране = новая партия.
                val white0 = Vision.startInfo(px, bs)
                if (white0 != null) {
                    if (!startSeen) {
                        val cur = profile
                        val same = cur != null && Vision.startMatch(px, bs, white0, cur) != null
                        if (same) {
                            startSeen = true
                            startMis = 0
                            prefs.edit().putBoolean("white", white0).apply()
                            main.post { colorBtn?.text = colorLabel() }
                            resetCastle()
                            resetState()
                            setStatus("Новая партия: «${cur?.name}», ${colorLabel()}")
                        } else {
                            // Эти фигуры бот не читает: через пару кадров ищем по базе / предлагаем новые
                            startMis++
                            if (startMis >= 3) {
                                startMis = 0
                                startSeen = true
                                ready = false
                            }
                            Thread.sleep(300)
                            continue
                        }
                    }
                } else {
                    startSeen = false
                    startMis = 0
                }

                val b = Vision.recognize(px, bs, myWhite)

                // Доска «не читается» несколько секунд подряд — возможно, она сместилась
                // или это другие шахматы: определяем заново.
                if (Chess.validate(b) != null) bad++ else bad = 0
                if (bad >= 8 && System.currentTimeMillis() - lastTry > 5000) {
                    lastTry = System.currentTimeMillis()
                    bad = 0
                    ready = false
                    continue
                }

                val k = Chess.key(b)
                if (k == prevKey) stable++ else {
                    prevKey = k
                    stable = 0
                    lastChangeAt = System.currentTimeMillis()
                }

                if (stable >= 2) {
                    if (k != movedFrom) hideArrow()
                    if (hints && movedFrom.isNotEmpty() && k != handled && onlyIMoved(movedFrom, k)) {
                        expected = k
                    }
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
                                lastChangeAt = movedAt
                                Thread.sleep(800)
                            }
                        }
                    } else if (k == expected && Chess.noKings(b) &&
                        System.currentTimeMillis() - movedAt > 2500
                    ) {
                        // Мини-игра без королей: соперник может и не ходить — тогда ходим сами ещё раз
                        val after = doMove(b)
                        expected = Chess.key(after)
                        movedFrom = k
                        movedAt = System.currentTimeMillis()
                        lastChangeAt = movedAt
                        Thread.sleep(800)
                    }
                }
            } catch (e: Exception) {
                setStatus("Ошибка: ${e.message}")
                Thread.sleep(1000)
            }
            // Ничего не меняется дольше 8 секунд — смотрим на экран реже (меньше нагрев)
            Thread.sleep(if (System.currentTimeMillis() - lastChangeAt > 8000) 700L else 300L)
        }
        hideArrow()
    }
}

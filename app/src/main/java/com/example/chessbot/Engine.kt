package com.example.chessbot

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.util.Random

class Engine(private val path: String) {

    /** Режим нагрузки: чем «сильнее», тем больше греется устройство. */
    enum class Mode(
        val label: String,
        val threads: Int,
        val hashMb: Int,
        val maxMs: Int,
        val minMs: Int,
        val stableNeed: Int   // сколько итераций подряд ход должен не меняться, чтобы остановиться раньше
    ) {
        COOL("Холодный", 2, 64, 1500, 250, 6),
        NORMAL("Обычный", 3, 128, 2500, 350, 6),
        MAX("Максимум", 4, 256, 4000, 500, 7),
        MONSTER("Монстр", 6, 512, 8000, 900, 9)
    }

    /**
     * Стиль игры: насколько «по-человечески» играет бот.
     * elo > 0 — ограничиваем силу движка; altChance — как часто выбирать не самый лучший,
     * но близкий по оценке ход (разница не больше altTol сотых пешки).
     */
    enum class Style(val label: String, val elo: Int, val altChance: Double, val altTol: Int) {
        PERFECT("Идеальный", 0, 0.0, 0),
        HUMAN("Сильный игрок", 2300, 0.20, 70),
        AMATEUR("Любитель", 1800, 0.30, 100),
        BEGINNER("Новичок", 1400, 0.40, 140)
    }

    @Volatile
    var mode: Mode = Mode.NORMAL

    @Volatile
    var style: Style = Style.HUMAN

    private val rnd = Random()

    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var curThreads = 0
    private var curHash = 0
    private var curElo = -1     // 0 — без ограничения силы
    private var curMpv = 0

    private class Cand(val mv: String, val cp: Int)

    private fun ensure() {
        if (proc?.isAlive == true) return
        val p = ProcessBuilder(path).redirectErrorStream(true).start()
        proc = p
        writer = p.outputStream.bufferedWriter()
        reader = p.inputStream.bufferedReader()
        curThreads = 0
        curHash = 0
        curElo = -1
        curMpv = 0
        send("uci")
        waitFor("uciok")
        send("ucinewgame")
        send("isready")
        waitFor("readyok")
    }

    private fun applyOptions(threads: Int, hash: Int, elo: Int, mpv: Int) {
        var changed = false
        if (threads != curThreads) {
            send("setoption name Threads value $threads")
            curThreads = threads
            changed = true
        }
        if (hash != curHash) {
            send("setoption name Hash value $hash")
            curHash = hash
            changed = true
        }
        if (elo != curElo) {
            if (elo > 0) {
                send("setoption name UCI_LimitStrength value true")
                send("setoption name UCI_Elo value $elo")
            } else {
                send("setoption name UCI_LimitStrength value false")
            }
            curElo = elo
            changed = true
        }
        if (mpv != curMpv) {
            send("setoption name MultiPV value $mpv")
            curMpv = mpv
            changed = true
        }
        if (changed) {
            send("isready")
            waitFor("readyok")
        }
    }

    private fun send(s: String) {
        val w = writer ?: throw IOException("Stockfish не запущен")
        w.write(s + "\n")
        w.flush()
    }

    private fun waitFor(prefix: String): String {
        val r = reader ?: throw IOException("Stockfish не запущен")
        while (true) {
            val line = r.readLine() ?: throw IOException("Stockfish закрылся")
            if (line.startsWith(prefix)) return line
        }
    }

    /**
     * «Человеческая неточность»: иногда вместо лучшего хода берём другой хороший —
     * близкий по оценке. Грубых зевков не делаем и выигранные/проигранные позиции не трогаем.
     */
    private fun pickHuman(best: String, cands: Map<Int, Cand>, st: Style): String {
        if (st.altChance <= 0.0) return best
        val top = cands[1] ?: return best
        if (top.mv != best) return best                       // движок сам выбрал другой (ограничение силы)
        if (top.cp >= 600 || top.cp <= -600) return best      // исход уже ясен
        if (rnd.nextDouble() >= st.altChance) return best
        val alts = ArrayList<Cand>()
        for (k in 2..4) {
            val c = cands[k] ?: continue
            if (c.cp >= top.cp - st.altTol && c.cp > -250) alts.add(c)
        }
        if (alts.isEmpty()) return best
        return alts[rnd.nextInt(alts.size)].mv
    }

    /**
     * Лучший ход. thermal — тепловое состояние устройства (0 — норма … 4 — критично):
     * чем горячее, тем меньше потоков и времени.
     *
     * Думаем «с досрочной остановкой»: если лучший ход несколько итераций подряд не меняется,
     * заканчиваем раньше, не дожидаясь лимита времени. Лёгкие ходы — почти без нагрузки,
     * сложные — на полную. Сила почти та же, а греется заметно меньше.
     */
    @Synchronized
    fun best(fen: String, thermal: Int): String? {
        try {
            ensure()
            val m = mode
            val st = style
            var threads = m.threads
            var maxMs = m.maxMs
            var minMs = m.minMs
            when {
                thermal >= 4 -> {
                    threads = 1
                    maxMs = 400
                    minMs = 150
                }
                thermal == 3 -> {
                    threads = 1
                    maxMs = maxOf(500, maxMs * 4 / 10)
                    minMs = minOf(minMs, 250)
                }
                thermal == 2 -> {
                    threads = maxOf(1, threads - 1)
                    maxMs = maxMs * 65 / 100
                }
            }
            // Ограниченной по силе игре долгие раздумья не нужны
            if (st.elo > 0) {
                maxMs = minOf(maxMs, 1400)
                minMs = minOf(minMs, 300)
            }
            val mpv = if (st.altChance > 0.0) 3 else 1
            applyOptions(threads, m.hashMb, st.elo, mpv)
            send("position fen $fen")
            send("go movetime $maxMs")

            val r = reader ?: throw IOException("Stockfish не запущен")
            val t0 = System.currentTimeMillis()
            var lastDepth = 0
            var lastMove = ""
            var stable = 0
            var prevScore = 0
            var stopped = false
            val cands = HashMap<Int, Cand>()
            var candDepth = 0

            while (true) {
                val line = r.readLine() ?: throw IOException("Stockfish закрылся")
                if (line.startsWith("bestmove")) {
                    val bm = line.split(" ").getOrNull(1)
                    if (bm == null || bm == "(none)") return null
                    return pickHuman(bm, cands, st)
                }
                if (!line.startsWith("info") || !line.contains(" pv ")) continue
                if (line.contains("bound")) continue // lowerbound/upperbound — итерация не закончена

                val tk = line.split(" ")
                val di = tk.indexOf("depth")
                val si = tk.indexOf("score")
                val pi = tk.indexOf("pv")
                val mi = tk.indexOf("multipv")
                if (di < 0 || si < 0 || pi < 0) continue
                if (di + 1 >= tk.size || si + 2 >= tk.size || pi + 1 >= tk.size) continue
                val depth = tk[di + 1].toIntOrNull() ?: continue
                val sv = tk[si + 2].toIntOrNull() ?: continue
                val isMate = tk[si + 1] == "mate"
                val first = tk[pi + 1]
                val mpvIdx = if (mi >= 0 && mi + 1 < tk.size) (tk[mi + 1].toIntOrNull() ?: 1) else 1

                // оценка в сотых пешки; мат — очень большое число со знаком
                val cp = if (isMate) (if (sv > 0) 10000 - sv else -10000 - sv) else sv

                // запоминаем лучшие варианты последней законченной итерации (для «человеческих» ходов)
                if (mpvIdx == 1 && depth > candDepth) {
                    cands.clear()
                    candDepth = depth
                }
                if (depth == candDepth) cands[mpvIdx] = Cand(first, cp)

                if (stopped || mpvIdx != 1) continue
                if (depth <= lastDepth) continue
                lastDepth = depth

                if (first == lastMove && cp > prevScore - 50) {
                    stable++
                } else {
                    stable = 0
                    lastMove = first
                }
                prevScore = cp

                val elapsed = System.currentTimeMillis() - t0
                val decisive = cp >= 700
                val need = if (decisive) 3 else m.stableNeed
                if (elapsed >= minMs && depth >= 12 && stable >= need) {
                    send("stop")
                    stopped = true
                }
            }
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        try {
            proc?.destroy()
        } catch (e: Exception) {
        }
        proc = null
        writer = null
        reader = null
    }
}

package com.example.chessbot

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException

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

    @Volatile
    var mode: Mode = Mode.NORMAL

    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var curThreads = 0
    private var curHash = 0

    private fun ensure() {
        if (proc?.isAlive == true) return
        val p = ProcessBuilder(path).redirectErrorStream(true).start()
        proc = p
        writer = p.outputStream.bufferedWriter()
        reader = p.inputStream.bufferedReader()
        curThreads = 0
        curHash = 0
        send("uci")
        waitFor("uciok")
        send("ucinewgame")
        send("isready")
        waitFor("readyok")
    }

    private fun applyOptions(threads: Int, hash: Int) {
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
            applyOptions(threads, m.hashMb)
            send("position fen $fen")
            send("go movetime $maxMs")

            val r = reader ?: throw IOException("Stockfish не запущен")
            val t0 = System.currentTimeMillis()
            var lastDepth = 0
            var lastMove = ""
            var stable = 0
            var prevScore = 0
            var stopped = false

            while (true) {
                val line = r.readLine() ?: throw IOException("Stockfish закрылся")
                if (line.startsWith("bestmove")) {
                    val best = line.split(" ").getOrNull(1)
                    return if (best == null || best == "(none)") null else best
                }
                if (stopped) continue
                if (!line.startsWith("info") || !line.contains(" pv ")) continue
                if (line.contains("bound")) continue // lowerbound/upperbound — итерация не закончена

                val tk = line.split(" ")
                val di = tk.indexOf("depth")
                val si = tk.indexOf("score")
                val pi = tk.indexOf("pv")
                if (di < 0 || si < 0 || pi < 0) continue
                if (di + 1 >= tk.size || si + 2 >= tk.size || pi + 1 >= tk.size) continue
                val depth = tk[di + 1].toIntOrNull() ?: continue
                val sv = tk[si + 2].toIntOrNull() ?: continue
                val isMate = tk[si + 1] == "mate"
                val first = tk[pi + 1]
                if (depth <= lastDepth) continue
                lastDepth = depth

                // оценка в сотых пешки; мат — очень большое число со знаком
                val cp = if (isMate) (if (sv > 0) 10000 - sv else -10000 - sv) else sv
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

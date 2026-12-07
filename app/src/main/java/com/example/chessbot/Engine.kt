package com.example.chessbot

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException

class Engine(private val path: String) {

    private var proc: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    private fun ensure() {
        if (proc?.isAlive == true) return
        val p = ProcessBuilder(path).redirectErrorStream(true).start()
        proc = p
        writer = p.outputStream.bufferedWriter()
        reader = p.inputStream.bufferedReader()
        send("uci")
        waitFor("uciok")
        send("setoption name Threads value 2")
        send("setoption name Hash value 64")
        send("isready")
        waitFor("readyok")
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

    @Synchronized
    fun best(fen: String, ms: Int): String? {
        try {
            ensure()
            send("ucinewgame")
            send("isready")
            waitFor("readyok")
            send("position fen $fen")
            send("go movetime $ms")
            val line = waitFor("bestmove")
            val mv = line.split(" ").getOrNull(1)
            return if (mv == null || mv == "(none)") null else mv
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

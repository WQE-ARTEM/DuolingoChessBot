package com.example.chessbot

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/** Одни сохранённые шахматы: название + как выглядят фигуры + цвета доски. */
class ChessProfile(
    val id: String,
    val name: String,
    val templates: List<Vision.Tpl>,
    val emptyThresh: Float,
    val colorThresh: Float,
    val colorA: Int,
    val colorB: Int,
    val created: Long
) {
    fun withName(n: String): ChessProfile =
        ChessProfile(id, n, templates, emptyThresh, colorThresh, colorA, colorB, created)
}

/** База шахмат: по одному json-файлу на профиль в files/profiles. */
class ProfileStore(private val ctx: Context) {

    private fun dir(): File {
        val d = File(ctx.filesDir, "profiles")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun all(): List<ChessProfile> {
        val files = dir().listFiles() ?: return emptyList()
        val out = ArrayList<ChessProfile>()
        for (f in files) {
            if (!f.name.endsWith(".json")) continue
            try {
                out.add(parse(JSONObject(f.readText())))
            } catch (e: Exception) {
                // битый файл пропускаем
            }
        }
        out.sortBy { it.created }
        return out
    }

    fun save(p: ChessProfile) {
        File(dir(), p.id + ".json").writeText(toJson(p).toString())
    }

    fun delete(id: String) {
        File(dir(), "$id.json").delete()
    }

    private fun toJson(p: ChessProfile): JSONObject {
        val o = JSONObject()
        o.put("id", p.id)
        o.put("name", p.name)
        o.put("created", p.created)
        o.put("empty", p.emptyThresh.toDouble())
        o.put("color", p.colorThresh.toDouble())
        o.put("ca", p.colorA)
        o.put("cb", p.colorB)
        val arr = JSONArray()
        for (t in p.templates) {
            val to = JSONObject()
            to.put("p", t.piece.toString())
            val sb = StringBuilder()
            for (b in t.f.mask) sb.append(if (b) '1' else '0')
            to.put("m", sb.toString())
            val bytes = ByteArray(t.f.lum.size) {
                (t.f.lum[it] * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
            to.put("l", Base64.encodeToString(bytes, Base64.NO_WRAP))
            arr.put(to)
        }
        o.put("tpl", arr)
        return o
    }

    private fun parse(o: JSONObject): ChessProfile {
        val arr = o.getJSONArray("tpl")
        val list = ArrayList<Vision.Tpl>()
        for (i in 0 until arr.length()) {
            val to = arr.getJSONObject(i)
            val m = to.getString("m")
            val bytes = Base64.decode(to.getString("l"), Base64.NO_WRAP)
            if (m.length != GRID * GRID || bytes.size != GRID * GRID) {
                throw Exception("bad template size")
            }
            val mask = BooleanArray(m.length) { m[it] == '1' }
            val lum = FloatArray(bytes.size) { (bytes[it].toInt() and 255) / 255f }
            var cnt = 0
            var sum = 0f
            for (k in mask.indices) {
                if (mask[k]) {
                    cnt++
                    sum += lum[k]
                }
            }
            val fill = cnt / mask.size.toFloat()
            val mean = if (cnt > 0) sum / cnt else 0f
            list.add(Vision.Tpl(to.getString("p")[0], Feat(mask, lum, fill, mean)))
        }
        if (list.isEmpty()) throw Exception("empty profile")
        return ChessProfile(
            o.getString("id"),
            o.getString("name"),
            list,
            o.getDouble("empty").toFloat(),
            o.getDouble("color").toFloat(),
            o.getInt("ca"),
            o.getInt("cb"),
            o.getLong("created")
        )
    }
}

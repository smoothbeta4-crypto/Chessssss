// StockfishClient.kt
package com.matcha.chessoverlay

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Talks to stockfish_bridge.py (a small FastAPI/UCI bridge) over HTTP.
 *
 * The bridge usually runs on a desktop computer, not the phone itself, so
 * `endpoint` normally needs to be that computer's LAN IP address
 * (e.g. http://192.168.1.5:8080/uci) rather than 127.0.0.1. 127.0.0.1 is only
 * correct if the bridge runs on the device itself (e.g. under Termux).
 */
class StockfishClient(
    private val endpoint: String = "http://127.0.0.1:8080/uci",
    private val apiKey: String? = null
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    data class Move(val uci: String, val scoreCp: Int?, val mateIn: Int?, val pv: List<String>)

    /**
     * Synchronous call — run this from a background dispatcher (e.g.
     * Dispatchers.IO), never from the main thread.
     */
    @Throws(IOException::class)
    fun analyze(fen: String, depth: Int = 18, multipv: Int = 3): List<Move> {
        val requestJson = JSONObject().apply {
            put("fen", fen)
            put("depth", depth)
            put("multipv", multipv)
        }.toString()
        val body = requestJson.toRequestBody("application/json".toMediaType())

        val reqBuilder = Request.Builder().url(endpoint).post(body)
        apiKey?.let { reqBuilder.header("Authorization", "Bearer $it") }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val bodyText = resp.body?.string()
            if (!resp.isSuccessful) {
                val detail = bodyText?.let { runCatching { JSONObject(it).optString("detail") }.getOrNull() }
                throw IOException("Engine error ${resp.code}${if (!detail.isNullOrBlank()) ": $detail" else ""}")
            }
            if (bodyText.isNullOrBlank()) throw IOException("Empty response from engine bridge")

            val json = JSONObject(bodyText)
            val arr = json.getJSONArray("lines")
            val out = ArrayList<Move>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pv = o.getJSONArray("pv")
                val pvList = (0 until pv.length()).map { pv.getString(it) }
                out += Move(
                    uci = o.getString("uci"),
                    scoreCp = if (o.has("score_cp") && !o.isNull("score_cp")) o.getInt("score_cp") else null,
                    mateIn = if (o.has("mate_in") && !o.isNull("mate_in")) o.getInt("mate_in") else null,
                    pv = pvList
                )
            }
            return out
        }
    }

    /** Lightweight reachability check against the bridge's /health endpoint. */
    @Throws(IOException::class)
    fun isReachable(): Boolean {
        val healthUrl = endpoint.substringBeforeLast("/uci") + "/health"
        val req = Request.Builder().url(healthUrl).get().build()
        return client.newCall(req).execute().use { it.isSuccessful }
    }
}

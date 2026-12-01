package com.ariel.subtitles

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Sends a short audio clip to Gemini and gets back a Hebrew subtitle line. */
object GeminiClient {

    fun transcribe(apiKey: String, model: String, wav: ByteArray, previous: String): String {
        val prompt = buildString {
            append("You are a live subtitle engine. The audio is a short clip (a few seconds) from a video. ")
            append("Transcribe the spoken words and translate them into natural, fluent Hebrew. ")
            append("If the speech is already in Hebrew, write it as is. ")
            append("Output ONLY the Hebrew subtitle text: no quotes, no labels, no explanations. ")
            append("If there is no intelligible speech (music, noise, silence), output exactly: -")
            if (previous.isNotBlank()) {
                append("\nThe previous subtitle line was (for context only, do not repeat it): ")
                append(previous)
            }
        }

        val audioPart = JSONObject().put(
            "inline_data",
            JSONObject()
                .put("mime_type", "audio/wav")
                .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
        )
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(audioPart)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 25_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code !in 200..299) {
                val msg = try {
                    JSONObject(resp).getJSONObject("error").getString("message")
                } catch (e: Exception) {
                    resp.take(150)
                }
                throw IOException("Gemini $code: $msg")
            }

            val outParts = JSONObject(resp)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return ""
            val sb = StringBuilder()
            for (i in 0 until outParts.length()) {
                val p = outParts.optJSONObject(i) ?: continue
                if (p.optBoolean("thought", false)) continue
                sb.append(p.optString("text", ""))
            }
            return sb.toString()
        } finally {
            conn.disconnect()
        }
    }
}

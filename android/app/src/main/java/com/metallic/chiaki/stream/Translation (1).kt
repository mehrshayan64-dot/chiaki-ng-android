package com.metallic.chiaki.subtitle

import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.*
import com.google.android.gms.tasks.Task
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}

data class Line(val speaker: String?, val text: String)

/** "KRATOS: Boy, listen." -> speaker + dialogue */
fun parseSubtitle(raw: String): Line {
    val rows = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val joined = rows.joinToString(" ")
    Regex("""^([A-Z][A-Za-z0-9 .'\-]{0,24}?)\s*:\s+(.+)$""").find(joined)?.let {
        return Line(it.groupValues[1], it.groupValues[2])
    }
    // name alone on the first row, in capitals
    val first = rows.firstOrNull().orEmpty()
    if (rows.size > 1 && first.length <= 24 && first.split(" ").size <= 3 &&
        first.any { it.isLetter() } && first == first.uppercase() &&
        first.last() !in ".!?,"
    ) return Line(first, rows.drop(1).joinToString(" "))
    return Line(null, joined)
}

class OfflineTranslator {
    private val client = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.PERSIAN)
            .build()
    )
    /** Downloads the model once; later it works without internet. */
    suspend fun prepare() { client.downloadModelIfNeeded().await() }
    suspend fun translate(text: String): String = client.translate(text).await()
    fun close() = client.close()
}

class OnlineTranslator(private val apiKey: String) {
    private val endpoint = "https://generativelanguage.googleapis.com/v1beta/" +
        "models/gemini-3.5-flash-lite:generateContent"

    suspend fun translate(line: Line, context: List<String>): String = withContext(Dispatchers.IO) {
        val system = "You translate video game subtitles from English to natural, " +
            "colloquial Persian. Keep tone and character names. Fix obvious OCR errors. " +
            "Reply with the Persian translation of the CURRENT line only."
        val prompt = "Previous lines:\n${context.joinToString("\n")}\n" +
            "Speaker: ${line.speaker ?: "unknown"}\nCURRENT: ${line.text}"
        fun parts(t: String) = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))
        val body = JSONObject()
            .put("systemInstruction", parts(system))
            .put("contents", JSONArray().put(parts(prompt)))

        val c = URL(endpoint).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 2500
            c.readTimeout = 4000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", apiKey)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val json = JSONObject(c.inputStream.bufferedReader().readText())
            val out = json.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            (0 until out.length()).joinToString("") { out.getJSONObject(it).optString("text") }
                .trim().ifEmpty { error("empty reply") }
        } finally {
            c.disconnect()
        }
    }
}

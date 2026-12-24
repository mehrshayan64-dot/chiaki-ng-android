package com.metallic.chiaki.stream

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** Receives decoded video frames off screen, reads subtitles and translates them to Persian. */
class SubtitleReader(private val video: TextureView, width: Int, height: Int, private val onText: (String) -> Unit)
{
	private val handler = Handler(Looper.getMainLooper())
	private val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
	private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
	private val translator = Translation.getClient(
		TranslatorOptions.Builder()
			.setSourceLanguage(TranslateLanguage.ENGLISH)
			.setTargetLanguage(TranslateLanguage.PERSIAN)
			.build())

	private var busy = false
	private var ready = false
	private var closed = false
	private var lastText = ""
	private var seenText = ""
	private val network = Executors.newSingleThreadExecutor()

	// Copies the current video frame twice a second
	private val tick = object: Runnable
	{
		override fun run()
		{
			if(closed)
				return
			try { readFrame() }
			catch(e: Exception) { busy = false; Log.e("SubtitleReader", "frame failed", e) }
			handler.postDelayed(this, 500)
		}
	}

	private fun readFrame()
	{
		if(!ready || busy || !video.isAvailable)
			return
		busy = true
		video.getBitmap(frame)
		ocr.process(InputImage.fromBitmap(frame, 0))
			.addOnSuccessListener { result ->
				// Only lines in the bottom 35% of the picture
				val text = result.textBlocks.flatMap { it.lines }
					.filter { (it.boundingBox?.top ?: 0) > frame.height * 0.65 }
					.sortedBy { it.boundingBox?.top ?: 0 }
					.joinToString(" ") { it.text }.trim()
				// Wait until the line reads the same twice (text may still be appearing)
				val stable = text == seenText
				seenText = text
				if(!closed && stable && text.length > 2 && text != lastText)
				{
					lastText = text
					translate(text)
				}
			}
			.addOnCompleteListener { busy = false }
	}

	private var token = ""
	private var tokenTime = 0L

	private fun request(address: String, body: String? = null): String
	{
		val connection = URL(address).openConnection() as HttpURLConnection
		connection.connectTimeout = 4000
		connection.readTimeout = 4000
		if(body != null)
		{
			connection.requestMethod = "POST"
			connection.doOutput = true
			connection.setRequestProperty("Authorization", "Bearer " + token)
			connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
			connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
		}
		return connection.inputStream.bufferedReader().use { it.readText() }
	}

	// Microsoft engine, through the free route the Edge browser uses (unofficial)
	private fun microsoft(text: String): String
	{
		if(token.isEmpty() || System.currentTimeMillis() - tokenTime > 8 * 60 * 1000)
		{
			token = request("https://edge.microsoft.com/translate/auth").trim()
			tokenTime = System.currentTimeMillis()
		}
		val body = JSONArray().put(JSONObject().put("Text", text)).toString()
		val answer = request("https://api-edge.cognitive.microsofttranslator.com/translate?api-version=3.0&from=en&to=fa", body)
		return JSONArray(answer).getJSONObject(0).getJSONArray("translations").getJSONObject(0).getString("text")
	}

	private fun google(text: String): String
	{
		val answer = request("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fa&dt=t&q=" + URLEncoder.encode(text, "UTF-8"))
		val parts = JSONArray(answer).getJSONArray(0)
		return (0 until parts.length()).joinToString("") { parts.getJSONArray(it).getString(0) }
	}

	// Microsoft first, then Google, then the offline model. The tag shows which one answered.
	private fun translate(text: String)
	{
		network.execute {
			var error = ""
			val result = try { "[Microsoft]\n" + microsoft(text) }
				catch(first: Exception)
				{
					token = ""
					error = "M: " + first.javaClass.simpleName + " " + (first.message ?: "").take(60)
					try { "[Google]\n" + google(text) }
					catch(second: Exception)
					{
						error += "\nG: " + second.javaClass.simpleName
						null
					}
				}
			handler.post {
				if(result != null)
					show(text, result)
				else if(!closed && ready)
					translator.translate(text).addOnSuccessListener { show(text, "[آفلاین]\n" + it + "\n\n" + error) }
			}
		}
	}

	private fun show(source: String, result: String)
	{
		// Skip answers for lines that are already gone
		if(!closed && source == lastText)
			onText(result)
	}

	init
	{
		onText("در حال دانلود مدل ترجمه...")
		translator.downloadModelIfNeeded()
			.addOnSuccessListener { ready = true; onText("آماده؛ منتظر زیرنویس") }
			.addOnFailureListener { onText("دانلود مدل ناموفق بود: ${it.message}") }

		handler.post(tick)
	}

	fun close()
	{
		closed = true
		network.shutdownNow()
		handler.removeCallbacks(tick)
		ocr.close()
		translator.close()
	}
}

package com.metallic.chiaki.stream

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.TextureView
import org.json.JSONArray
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
	private var onlineShown = ""
	private val cache = LruCache<String, String>(300)
	private val network = Executors.newFixedThreadPool(3)
	private val names = mapOf("Lucia" to "لوسیا", "Jason" to "جیسون")

	private val tick = object: Runnable
	{
		override fun run()
		{
			if(closed)
				return
			try { readFrame() }
			catch(e: Exception) { busy = false; Log.e("SubtitleReader", "frame failed", e) }
			handler.postDelayed(this, 120)
		}
	}

	private fun readFrame()
	{
		if(!ready || busy || !video.isAvailable)
			return
		busy = true
		video.getBitmap(frame)
		// OCR only the bottom third
		val top = frame.height * 2 / 3
		val crop = Bitmap.createBitmap(frame, 0, top, frame.width, frame.height - top)
		ocr.process(InputImage.fromBitmap(crop, 0))
			.addOnSuccessListener { result ->
				val text = result.textBlocks.flatMap { it.lines }
					.sortedBy { it.boundingBox?.top ?: 0 }
					.joinToString(" ") { it.text }.trim()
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

	// Offline shows first; the online answer replaces it when it arrives
	private fun translate(source: String)
	{
		val match = Regex("^([A-Z][A-Za-z ]{0,20}):\\s*(.+)$").find(source)
		val speaker = match?.groupValues?.get(1)
		val text = match?.groupValues?.get(2) ?: source
		val prefix = if(speaker == null) "" else "\u200F" + (names[speaker] ?: speaker) + ": "

		cache.get(source)?.let { onlineShown = source; show(source, it); return }

		translator.translate(text).addOnSuccessListener {
			if(onlineShown != source) show(source, prefix + it)
		}
		network.execute {
			try
			{
				val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fa&dt=t&q=" + URLEncoder.encode(text, "UTF-8"))
				val connection = url.openConnection() as HttpURLConnection
				connection.connectTimeout = 2000
				connection.readTimeout = 2000
				val body = connection.inputStream.bufferedReader().use { it.readText() }
				val parts = JSONArray(body).getJSONArray(0)
				val result = prefix + (0 until parts.length()).joinToString("") { parts.getJSONArray(it).getString(0) }
				handler.post {
					cache.put(source, result)
					if(source == lastText) onlineShown = source
					show(source, result)
				}
			}
			catch(e: Exception) { Log.w("SubtitleReader", "online translation failed", e) }
		}
	}

	private fun show(source: String, result: String)
	{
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

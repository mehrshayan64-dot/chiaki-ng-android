package com.metallic.chiaki.stream

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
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

	// Online translation first; the offline model is the fallback
	private fun translate(text: String)
	{
		network.execute {
			try
			{
				val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=fa&dt=t&q=" + URLEncoder.encode(text, "UTF-8"))
				val connection = url.openConnection() as HttpURLConnection
				connection.connectTimeout = 2500
				connection.readTimeout = 2500
				val body = connection.inputStream.bufferedReader().use { it.readText() }
				val parts = JSONArray(body).getJSONArray(0)
				val result = (0 until parts.length()).joinToString("") { parts.getJSONArray(it).getString(0) }
				handler.post { show(text, result) }
			}
			catch(e: Exception)
			{
				Log.w("SubtitleReader", "online translation failed", e)
				handler.post {
					if(!closed && ready)
						translator.translate(text).addOnSuccessListener { show(text, "(آفلاین) " + it) }
				}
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

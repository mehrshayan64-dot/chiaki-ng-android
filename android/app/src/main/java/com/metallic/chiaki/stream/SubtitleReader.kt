package com.metallic.chiaki.stream

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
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
				if(!closed && text.length > 2 && text != lastText)
				{
					lastText = text
					translator.translate(text)
						.addOnSuccessListener { onText(it) }
						.addOnFailureListener { onText(text) }
				}
			}
			.addOnCompleteListener { busy = false }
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
		handler.removeCallbacks(tick)
		ocr.close()
		translator.close()
	}
}

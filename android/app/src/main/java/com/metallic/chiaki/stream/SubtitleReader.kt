package com.metallic.chiaki.stream

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** Receives decoded video frames off screen, reads subtitles and translates them to Persian. */
class SubtitleReader(width: Int, height: Int, private val onText: (String) -> Unit)
{
	private val thread = HandlerThread("subtitle").apply { start() }
	private val handler = Handler(thread.looper)
	private val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 3)
	private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
	private val translator = Translation.getClient(
		TranslatorOptions.Builder()
			.setSourceLanguage(TranslateLanguage.ENGLISH)
			.setTargetLanguage(TranslateLanguage.PERSIAN)
			.build())

	val surface: Surface get() = reader.surface

	private var busy = false
	private var ready = false
	private var lastTime = 0L
	private var lastText = ""
	private var frames = 0

	init
	{
		onText("در حال دانلود مدل ترجمه...")
		translator.downloadModelIfNeeded()
			.addOnSuccessListener { ready = true; onText("آماده؛ منتظر زیرنویس") }
			.addOnFailureListener { onText("دانلود مدل ناموفق بود: ${it.message}") }

		reader.setOnImageAvailableListener({ source ->
			val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
			if(++frames % 100 == 1) Log.i("SubtitleReader", "frames=$frames ${image.width}x${image.height}")
			val now = SystemClock.elapsedRealtime()
			if(!ready || busy || now - lastTime < 500)
			{
				image.close()
				return@setOnImageAvailableListener
			}
			busy = true
			lastTime = now
			val height = image.height
			ocr.process(InputImage.fromMediaImage(image, 0))
				.addOnSuccessListener { result ->
					// Only lines in the bottom 35% of the picture
					val text = result.textBlocks.flatMap { it.lines }
						.filter { (it.boundingBox?.top ?: 0) > height * 0.65 }
						.sortedBy { it.boundingBox?.top ?: 0 }
						.joinToString(" ") { it.text }.trim()
					if(text.length > 2 && text != lastText)
					{
						lastText = text
						translator.translate(text)
							.addOnSuccessListener { onText(it) }
							.addOnFailureListener { onText(text) }
					}
				}
				.addOnCompleteListener { image.close(); busy = false }
		}, handler)
	}

	fun close()
	{
		reader.setOnImageAvailableListener(null, null)
		ocr.close()
		translator.close()
		thread.quitSafely()
	}
}

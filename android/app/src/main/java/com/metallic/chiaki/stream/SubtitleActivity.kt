package com.metallic.chiaki.subtitle

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.*
import android.text.*
import android.text.style.*
import android.view.*
import android.widget.*
import kotlinx.coroutines.*

/** The OCR code calls SubtitleFeed.push(text) from any thread. */
object SubtitleFeed {
    private val main = Handler(Looper.getMainLooper())
    var listener: ((String) -> Unit)? = null
    fun push(raw: String) { main.post { listener?.invoke(raw) } }
}

class SubtitleActivity : Activity() {
    private val scope = MainScope()
    private val offline = OfflineTranslator()
    private var offlineReady = false
    private val cache = HashMap<String, String>()   // online results only
    private val context = ArrayDeque<String>()
    private var lastKey = ""
    private var textSize = 26f

    private lateinit var regular: Typeface
    private lateinit var bold: Typeface
    private lateinit var previous: TextView
    private lateinit var current: TextView
    private var latest = 0
    private lateinit var status: TextView
    private lateinit var keyBox: EditText

    private fun font(file: String, fallback: Typeface) =
        runCatching { Typeface.createFromAsset(assets, "fonts/$file") }.getOrDefault(fallback)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        regular = font("Vazirmatn-Regular.ttf", Typeface.DEFAULT)
        bold = font("Vazirmatn-Bold.ttf", Typeface.DEFAULT_BOLD)
        val prefs = getSharedPreferences("subtitle", MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        fun field(hintText: String) = EditText(this).apply {
            hint = hintText
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); typeface = regular
        }
        fun button(label: String, onTap: () -> Unit) = Button(this).apply {
            text = label; typeface = regular; setOnClickListener { onTap() }
        }
        keyBox = field("کلید Gemini (خالی = فقط آفلاین)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    prefs.edit().putString("key", s.toString().trim()).apply()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        fun label(size: Float) = TextView(this).apply {
            typeface = bold; textSize = size; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); textDirection = View.TEXT_DIRECTION_RTL
            setLineSpacing(0f, 1.2f); setPadding(0, dp(8), 0, dp(8))
        }
        previous = label(textSize * 0.65f).apply { alpha = 0.4f }
        current = label(textSize)
        status = label(10f).apply { alpha = 0.35f; typeface = regular }

        val test = field("آزمایش: Lucia: Come here.")
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER }
        bar.addView(button("آزمایش") { SubtitleFeed.push(test.text.toString()) })
        bar.addView(button("A+") { resize(2f) })
        bar.addView(button("A-") { resize(-2f) })
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(keyBox); addView(test); addView(bar)
        }
        val top = LinearLayout(this)
        top.addView(button("✕") { finish() }.apply { setBackgroundColor(0); setTextColor(Color.GRAY) })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(button("☰") {
            menu.visibility = if (menu.visibility == View.GONE) View.VISIBLE else View.GONE
        }.apply { setBackgroundColor(0); setTextColor(Color.GRAY) })
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(previous, LinearLayout.LayoutParams(-1, -2))
            addView(current, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(top)
        root.addView(menu)
        root.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(status)
        setContentView(root)

        SubtitleFeed.listener = ::onSubtitle
        status.text = "در حال آماده‌سازی مدل آفلاین (بار اول اینترنت لازم است)"
        scope.launch {
            try {
                offline.prepare(); offlineReady = true; status.text = "مدل آفلاین آماده است"
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { status.text = "دانلود مدل آفلاین ناموفق بود: ${e.message}" }
        }
    }

    private fun resize(d: Float) {
        textSize = (textSize + d).coerceIn(16f, 44f)
        current.textSize = textSize
        previous.textSize = textSize * 0.65f
    }

    private val names = mapOf(
        "lucia" to ("لوسیا" to "#FF5A66"),
        "jason" to ("جیسون" to "#FFD54A"),
        "kratos" to ("کریتوس" to "#FF8A50"),
        "atreus" to ("آترئوس" to "#4FC3F7"),
    )
    private val palette = listOf("#4ADE80", "#4FC3F7", "#CE93D8", "#FF8A50")

    private fun styled(speaker: String?, body: String): CharSequence {
        val s = SpannableStringBuilder("\u200F")
        if (speaker != null) {
            val key = speaker.lowercase()
            val known = names[key]
            val color = known?.second ?: palette[Math.floorMod(key.hashCode(), palette.size)]
            s.append(known?.first ?: speaker).append(":")
            s.setSpan(ForegroundColorSpan(Color.parseColor(color)), 0, s.length, 33)
            s.append(" ")
        }
        return s.append(body)
    }

    private fun onSubtitle(raw: String) {
        val line = parseSubtitle(raw)
        val key = "${line.speaker}|${line.text}".lowercase().filter { it.isLetterOrDigit() || it == '|' }
        if (line.text.length < 2 || key == lastKey) return
        lastKey = key
        val id = ++latest
        val start = SystemClock.elapsedRealtime()
        var placed = false
        var hasOnline = false

        // the old line stays on screen until the new translation is ready
        fun show(fa: String, source: String) {
            if (id != latest) return
            if (!placed) { previous.text = current.text; placed = true }
            current.text = styled(line.speaker, fa)
            status.text = "$source: ${SystemClock.elapsedRealtime() - start} ms"
        }
        val history = context.toList()
        context.addLast("${line.speaker ?: ""}: ${line.text}")
        if (context.size > 4) context.removeFirst()

        cache[key]?.let { show(it, "حافظه"); return }

        if (offlineReady) scope.launch {
            runCatching { offline.translate(line.text) }
                .onSuccess { if (!hasOnline) show(it, "آفلاین") }
                .onFailure { if (!hasOnline) status.text = "خطای آفلاین: ${it.message}" }
        }
        val apiKey = keyBox.text.toString().trim()
        if (apiKey.isNotEmpty()) scope.launch {
            try {
                val fa = OnlineTranslator(apiKey).translate(line, history)
                hasOnline = true
                cache[key] = fa
                show(fa, "آنلاین")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { status.text = "آنلاین در دسترس نیست: ${e.message}" }
        }
    }

    override fun onDestroy() {
        SubtitleFeed.listener = null
        scope.cancel()
        offline.close()
        super.onDestroy()
    }
}

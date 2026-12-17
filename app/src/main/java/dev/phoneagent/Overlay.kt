package dev.phoneagent

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Nexie's floating UI, drawn over other apps (needs "Display over other apps").
 *  BUBBLE  – draggable logo, tap to open
 *  PANEL   – chat/log, live stats, input box, instructions
 *  RUNNING – small pill with status + Stop while a task runs (non-focusable so the app underneath stays active)
 */
class NexieOverlay(private val svc: AgentService) {

    enum class Mode { HIDDEN, BUBBLE, PANEL, RUNNING }

    var mode = Mode.HIDDEN
        private set

    private val ctx: Context = svc
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val statsReader = StatsReader(svc.applicationContext)
    private var started = false
    private var attached: View? = null
    private var showHelp = false

    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var statsView: TextView
    private lateinit var input: EditText
    private lateinit var pillText: TextView
    private lateinit var shortcutRow: LinearLayout
    private var modeBeforeRun = Mode.HIDDEN

    private val ACCENT = 0xFFA855F7.toInt()
    private val ACCENT_LIGHT = 0xFFD8B4FE.toInt()
    private val PANEL_BG = 0xF2100D1C.toInt()
    private val CARD = 0xFF181329.toInt()
    private val MUTED = 0xFF9CA3AF.toInt()

    private val HELP = """
👋 Hi, I'm Nexie. Tell me what to do on your phone and I'll do it.

Try:
• "Turn the volume to 30% and switch on the flashlight"
• "Open Settings and turn on Wi-Fi"
• "Check my battery and tell me if it's running hot"
• "Open YouTube, search lo-fi beats and play the first video"

Good to know:
• Tap 🎤 and just talk. I'll answer out loud.
• You can ask for several things in one go.
• I can search the web myself, read and reply to notifications, and schedule tasks.
• Tap a ⚡ shortcut to run it in one tap (add them in the Nexie app).
• I work on whatever screen you're looking at.
• I'll ask before sending, buying or deleting anything.
• While I'm working, tap ■ Stop any time.
• Drag me by my name. Tap – to shrink me into the bubble, ✕ to hide me (reopen me from the Nexie app).
""".trimIndent()

    // ───────────── public API ─────────────

    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        scope.launch {
            AgentState.running.collect { r ->
                if (r) { if (mode != Mode.RUNNING) { modeBeforeRun = mode; setMode(Mode.RUNNING) } }
                else if (mode == Mode.RUNNING) setMode(if (modeBeforeRun == Mode.HIDDEN) Mode.HIDDEN else Mode.PANEL)
            }
        }
        scope.launch { AgentState.log.collect { if (mode == Mode.PANEL) renderLog() } }
        scope.launch { AgentState.status.collect { s -> if (::pillText.isInitialized) pillText.text = s } }
        scope.launch {
            while (true) {
                if (mode == Mode.PANEL && ::statsView.isInitialized) updateStats()
                delay(1000)
            }
        }
    }

    fun setMode(m: Mode) {
        attached?.let { v -> runCatching { wm.removeView(v) } }
        attached = null
        mode = m
        try {
            when (m) {
                Mode.HIDDEN -> {}
                Mode.BUBBLE -> { wm.addView(bubble, bubbleLp); attached = bubble }
                Mode.PANEL -> { val p = panel; renderLog(); refreshShortcuts(); wm.addView(p, panelLp); attached = p; updateStats() }
                Mode.RUNNING -> { wm.addView(pill, pillLp); attached = pill }
            }
        } catch (e: Exception) {
            mode = Mode.HIDDEN
            AgentState.add("⚠ Nexie can't show on screen. Allow \"Display over other apps\" in the Nexie app.")
        }
    }

    fun hide() = setMode(Mode.HIDDEN)

    /** Hide the overlay while a screenshot is taken so Gemini sees the real app. */
    fun setCaptureHidden(hidden: Boolean) {
        attached?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    suspend fun ask(question: String): Boolean = suspendCancellableCoroutine { cont ->
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(PANEL_BG, 22, ACCENT, 2)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(logoView(30))
        head.addView(TextView(ctx).apply {
            text = "Nexie needs your OK"; setTextColor(Color.WHITE); textSize = 16f
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(10), 0, 0, 0)
        })
        card.addView(head)
        card.addView(TextView(ctx).apply {
            text = question; setTextColor(0xFFE5E7EB.toInt()); textSize = 14f
            setPadding(0, dp(12), 0, dp(14))
        })
        fun finish(v: Boolean) { runCatching { wm.removeView(card) }; if (cont.isActive) cont.resume(v) }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Deny", CARD, 0xFF6B7280.toInt()) { finish(false) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(button("Allow", ACCENT, ACCENT) { finish(true) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        card.addView(row)
        val w = minOf(dp(320), ctx.resources.displayMetrics.widthPixels - dp(32))
        wm.addView(card, lp(w, WindowManager.LayoutParams.WRAP_CONTENT, false, Gravity.CENTER))
        cont.invokeOnCancellation { runCatching { wm.removeView(card) } }
    }

    // ───────────── window params ─────────────

    private fun type() =
        if (Settings.canDrawOverlays(ctx)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private fun lp(w: Int, h: Int, focusable: Boolean, gravity: Int, keepOn: Boolean = false): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (keepOn) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        return WindowManager.LayoutParams(w, h, type(), flags, PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
    }

    private val bubbleLp by lazy {
        lp(dp(58), dp(58), false, Gravity.TOP or Gravity.START).apply { x = dp(8); y = dp(240) }
    }
    private val panelLp by lazy {
        val w = minOf(dp(340), ctx.resources.displayMetrics.widthPixels - dp(24))
        lp(w, WindowManager.LayoutParams.WRAP_CONTENT, true, Gravity.TOP or Gravity.START).apply { x = dp(12); y = dp(64) }
    }
    private val pillLp by lazy {
        lp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, false,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL, keepOn = true).apply { y = dp(48) }
    }

    // ───────────── views ─────────────

    private val bubble: View by lazy { buildBubble() }
    private val panel: View by lazy { buildPanel() }
    private val pill: View by lazy { buildPill() }

    private fun buildBubble(): View {
        val box = FrameLayout(ctx).apply {
            background = bg(0xFF0A0D16.toInt(), 0, ACCENT, 2, oval = true)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            elevation = dp(8).toFloat()
        }
        box.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.nexie_mark)
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = ovalOutline(); clipToOutline = true
        })
        makeDraggable(box, box, bubbleLp) { setMode(Mode.PANEL) }
        return box
    }

    private fun buildPill(): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = bg(PANEL_BG, 24, ACCENT, 1)
            setPadding(dp(8), dp(6), dp(6), dp(6)); alpha = 0.95f
        }
        root.addView(logoView(26))
        pillText = TextView(ctx).apply {
            setTextColor(Color.WHITE); textSize = 12.5f; maxWidth = dp(170)
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(10), 0); text = AgentState.status.value.ifEmpty { "Working…" }
        }
        root.addView(pillText)
        root.addView(TextView(ctx).apply {
            text = "■ Stop"; setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; background = bg(0xFFE53935.toInt(), 16)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { svc.stop() }
        })
        return root
    }

    private fun buildPanel(): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(PANEL_BG, 22, 0x88A855F7.toInt(), 1)
            setPadding(dp(14), dp(12), dp(14), dp(12)); elevation = dp(10).toFloat()
        }

        // header
        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titleBox = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleBox.addView(logoView(36))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        texts.addView(TextView(ctx).apply { text = "Nexie"; setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD })
        texts.addView(TextView(ctx).apply { text = "your phone, on autopilot"; setTextColor(MUTED); textSize = 11f })
        titleBox.addView(texts)
        header.addView(titleBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(iconBtn("?") { showHelp = !showHelp; renderLog() })
        header.addView(iconBtn("🗑") { AgentState.clear(); showHelp = false; renderLog() })
        header.addView(iconBtn("–") { setMode(Mode.BUBBLE) })
        header.addView(iconBtn("✕") { hide() })
        root.addView(header)
        makeDraggable(titleBox, root, panelLp)

        // live stats strip
        statsView = TextView(ctx).apply {
            setTextColor(ACCENT_LIGHT); textSize = 11.5f; gravity = Gravity.CENTER
            background = bg(CARD, 10); setPadding(dp(6), dp(6), dp(6), dp(6)); setSingleLine(true)
        }
        root.addView(statsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) })

        // log
        logView = TextView(ctx).apply { setTextColor(0xFFE5E7EB.toInt()); textSize = 13f; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        logScroll = ScrollView(ctx).apply { background = bg(0xFF0D0A17.toInt(), 14); addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(8) })

        // shortcuts
        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        shortcutRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(shortcutRow)
        root.addView(hs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })

        // input
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(ctx).apply {
            hint = "Tell Nexie what to do…"; setHintTextColor(MUTED); setTextColor(Color.WHITE); textSize = 14f
            background = bg(CARD, 16, 0x55A855F7, 1); setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false); maxLines = 3
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(ctx).apply {
            text = "🎤"; textSize = 18f; gravity = Gravity.CENTER
            background = bg(CARD, 0, ACCENT, 1, oval = true); setOnClickListener { svc.startVoice() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        row.addView(TextView(ctx).apply {
            text = "➤"; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            background = bg(ACCENT, 0, oval = true); setOnClickListener { send() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) })
        return root
    }

    // ───────────── behaviour ─────────────

    private fun refreshShortcuts() {
        if (!::shortcutRow.isInitialized) return
        shortcutRow.removeAllViews()
        val list = Store.shortcuts(ctx)
        (shortcutRow.parent as? View)?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        for (s in list) shortcutRow.addView(TextView(ctx).apply {
            text = "⚡ ${s.name}"; setTextColor(ACCENT_LIGHT); textSize = 12f
            background = bg(CARD, 14, 0x55A855F7, 1); setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { svc.startTask(s.task) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = dp(6) })
    }

    private fun send() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText(""); showHelp = false
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        svc.startTask(t)
    }

    private fun updateStats() {
        val s = statsReader.read()
        val ram = if (s.ramTotalMb > 0) s.ramUsedMb * 100 / s.ramTotalMb else 0
        statsView.text = "🔋 ${s.batteryPct}%${if (s.charging) "⚡" else ""}   🧠 $ram%   🌡 ${"%.0f".format(s.tempC)}°C   ↓${s.downKBps} ↑${s.upKBps} KB/s"
    }

    private fun renderLog() {
        if (!::logView.isInitialized) return
        val sb = SpannableStringBuilder()
        val lines = AgentState.log.value
        if (showHelp || lines.isEmpty()) {
            add(sb, HELP, 0xFFE5E7EB.toInt())
        } else {
            for (l in lines) when {
                l.startsWith("▶") -> { if (sb.isNotEmpty()) sb.append('\n'); add(sb, "You: " + l.removePrefix("▶").trim(), ACCENT_LIGHT, true) }
                l.contains("Nexie:") -> add(sb, l, Color.WHITE, true)
                l.startsWith("→") -> add(sb, l, MUTED, false, 0.85f)
                l.startsWith("   ") -> add(sb, l.trim(), 0xFF6B7280.toInt(), false, 0.8f)
                l.startsWith("⚠") -> add(sb, l, 0xFFFCA5A5.toInt())
                else -> add(sb, l, 0xFFE5E7EB.toInt())
            }
        }
        logView.text = sb
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun add(sb: SpannableStringBuilder, text: String, color: Int, bold: Boolean = false, size: Float = 1f) {
        val s = sb.length
        sb.append(text).append('\n')
        sb.setSpan(ForegroundColorSpan(color), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (size != 1f) sb.setSpan(RelativeSizeSpan(size), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    // ───────────── helpers ─────────────

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun bg(fill: Int, radius: Int, stroke: Int = 0, strokeW: Int = 0, oval: Boolean = false) =
        GradientDrawable().apply {
            if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(radius).toFloat()
            setColor(fill)
            if (strokeW > 0) setStroke(dp(strokeW), stroke)
        }

    private fun ovalOutline() = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) { outline.setOval(0, 0, view.width, view.height) }
    }

    private fun logoView(size: Int) = ImageView(ctx).apply {
        setImageResource(R.drawable.nexie_mark)
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        outlineProvider = ovalOutline(); clipToOutline = true
    }

    private fun iconBtn(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; setTextColor(MUTED); textSize = 17f; gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener { onClick() }
    }

    private fun button(label: String, fill: Int, stroke: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER; background = bg(fill, 14, stroke, 1)
        setPadding(dp(10), dp(12), dp(10), dp(12)); setOnClickListener { onClick() }
    }

    private fun makeDraggable(handle: View, target: View, params: WindowManager.LayoutParams, onTap: (() -> Unit)? = null) {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = params.x; oy = params.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    if (moved) { params.x = ox + dx; params.y = oy + dy; runCatching { wm.updateViewLayout(target, params) } }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) onTap?.invoke(); true }
                else -> false
            }
        }
    }
}

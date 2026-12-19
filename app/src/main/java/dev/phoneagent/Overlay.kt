package dev.phoneagent

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import kotlin.math.hypot

/**
 * Nexie's on-screen presence (needs "Display over other apps").
 *  FIGURE  – the stick figure roams, plays and watches; tap him to chat, drag him around
 *  BOX     – a mini hovering box next to him to type or talk
 *  PANEL   – the full panel: log, stats, shortcuts, help
 *  RUNNING – he acts out the task; a small pill with ■ Stop stays on top
 */
class NexieOverlay(private val svc: AgentService) {

    enum class Mode { HIDDEN, FIGURE, BOX, PANEL, RUNNING }

    var mode = Mode.HIDDEN
        private set

    private val ctx: Context = svc
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val statsReader = StatsReader(svc.applicationContext)
    private var started = false
    private var showHelp = false
    private var modeBeforeRun = Mode.HIDDEN
    private val attachedViews = LinkedHashSet<View>()

    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var statsView: TextView
    private lateinit var input: EditText
    private lateinit var panelShortcuts: LinearLayout
    private lateinit var pillText: TextView
    private lateinit var boxReply: TextView
    private lateinit var boxInput: EditText
    private lateinit var boxShortcuts: LinearLayout

    private val ACCENT = 0xFFFF6600.toInt()
    private val ACCENT_LIGHT = 0xFFFFB74D.toInt()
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
• I walk around your screen and play. Tap me to chat, double-tap me to strike a pose, drag me to pick me up, fling me if you dare.
• Tap 🎤 and just talk. I'll answer out loud.
• I can search the web myself, read and reply to notifications, and schedule tasks.
• If something is too high to reach, I bring a ladder.
• I'll ask before sending, buying or deleting anything.
• While I work, tap ■ Stop any time.
• ✕ hides me. Reopen me from the Nexie app.
""".trimIndent()

    // ───────────── stage (the stick figure) ─────────────

    private var stageV: StageView? = null
    private val stage: StageView
        get() = stageV ?: StageView(ctx) { cx, cy -> moveHit(cx, cy) }.also { stageV = it }

    // ───────────── public API ─────────────

    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        scope.launch {
            AgentState.running.collect { r ->
                if (r) { if (mode != Mode.RUNNING) { modeBeforeRun = mode; setMode(Mode.RUNNING) } }
                else if (mode == Mode.RUNNING) setMode(if (modeBeforeRun == Mode.HIDDEN) Mode.HIDDEN else Mode.FIGURE)
            }
        }
        scope.launch {
            AgentState.log.collect {
                if (mode == Mode.PANEL) renderLog()
                if (mode == Mode.BOX) renderReply()
            }
        }
        scope.launch {
            AgentState.status.collect { s ->
                if (::pillText.isInitialized) pillText.text = s
                stageV?.statusText = s
            }
        }
        scope.launch {
            while (true) {
                if (mode == Mode.PANEL && ::statsView.isInitialized) updateStats()
                delay(1000)
            }
        }
    }

    fun setMode(m: Mode) {
        mode = m
        pendingTap?.let { handler.removeCallbacks(it) }; pendingTap = null
        val wanted = LinkedHashMap<View, WindowManager.LayoutParams>()
        when (m) {
            Mode.HIDDEN -> {}
            Mode.FIGURE -> { wanted[stage] = stageLp; wanted[hit] = hitLp }
            Mode.BOX -> { wanted[stage] = stageLp; wanted[hit] = hitLp; wanted[box] = boxLp() }
            Mode.PANEL -> wanted[panel] = panelLp
            Mode.RUNNING -> { wanted[stage] = stageLp; wanted[pill] = pillLp }
        }
        attachedViews.filter { it !in wanted.keys }.forEach { detach(it) }
        for ((v, p) in wanted) if (!attach(v, p)) { mode = Mode.HIDDEN; return }

        stageV?.let {
            it.roam = Prefs.roam(ctx)
            it.taskMode = m == Mode.RUNNING
            it.attentive = m == Mode.BOX
        }
        when (m) {
            Mode.PANEL -> { renderLog(); fillShortcuts(panelShortcuts); updateStats() }
            Mode.BOX -> {
                renderReply(); fillShortcuts(boxShortcuts)
                boxInput.post {
                    boxInput.requestFocus()
                    (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showSoftInput(boxInput, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            else -> {}
        }
    }

    fun hide() = setMode(Mode.HIDDEN)

    /** Hide every overlay window while a screenshot is taken so Gemini sees the real app. */
    fun setCaptureHidden(hidden: Boolean) {
        for (v in attachedViews) v.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    // ── hooks the agent uses to act things out ──

    suspend fun beginAct(kind: String, tx: Float, ty: Float, ex: Float, ey: Float, text: String) {
        if (mode != Mode.RUNNING) return
        val mul = when (Prefs.animSpeed(ctx)) { 0 -> return; 1 -> 1f; else -> 2f }
        stage.act(kind, tx, ty, ex, ey, text, mul)
    }

    fun endAct() { stageV?.endAct() }
    fun finish(ok: Boolean?, text: String) { stageV?.finish(ok, text) }
    fun onUserEvent(type: Int, x: Float, y: Float) { if (mode == Mode.FIGURE) stageV?.onUserEvent(type, x, y) }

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
        wm.addView(card, lp(w, WindowManager.LayoutParams.WRAP_CONTENT, false, Gravity.CENTER, a11y = true))
        cont.invokeOnCancellation { runCatching { wm.removeView(card) } }
    }

    // ───────────── window plumbing ─────────────

    private fun attach(v: View, p: WindowManager.LayoutParams): Boolean {
        if (v in attachedViews) return true
        return try { wm.addView(v, p); attachedViews.add(v); true } catch (e: Exception) {
            AgentState.add("⚠ Nexie can't show on screen. Allow \"Display over other apps\" in the Nexie app.")
            false
        }
    }

    private fun detach(v: View) {
        if (attachedViews.remove(v)) runCatching { wm.removeView(v) }
    }

    private fun type() =
        if (Settings.canDrawOverlays(ctx)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private fun lp(w: Int, h: Int, focusable: Boolean, gravity: Int, keepOn: Boolean = false, a11y: Boolean = false): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (keepOn) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        return WindowManager.LayoutParams(w, h, if (a11y) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else type(), flags, PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** Full-screen, touch-through canvas where the stick figure lives. */
    private val stageLp by lazy {
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** Small invisible window that follows him around so he can be tapped and dragged. */
    private val hitLp by lazy { lp(dp(84), dp(112), false, Gravity.TOP or Gravity.START, a11y = true) }
    private val panelLp by lazy {
        val w = minOf(dp(340), ctx.resources.displayMetrics.widthPixels - dp(24))
        lp(w, WindowManager.LayoutParams.WRAP_CONTENT, true, Gravity.TOP or Gravity.START).apply { x = dp(12); y = dp(64) }
    }
    private val pillLp by lazy {
        lp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, false,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL, keepOn = true, a11y = true).apply { y = dp(48) }
    }

    private fun boxLp(): WindowManager.LayoutParams {
        val m = ctx.resources.displayMetrics
        val w = minOf(dp(290), m.widthPixels - dp(16))
        return lp(w, WindowManager.LayoutParams.WRAP_CONTENT, true, Gravity.TOP or Gravity.START).apply {
            x = (stage.figureX() - w / 2f).toInt().coerceIn(dp(8), m.widthPixels - w - dp(8))
            y = (stage.figureTop() - dp(200)).toInt().coerceAtLeast(dp(36))
        }
    }

    private var lastHitMs = 0L
    private fun moveHit(cx: Float, cy: Float) {
        if (hit !in attachedViews) return
        val now = SystemClock.uptimeMillis()
        if (now - lastHitMs < 40) return
        val nx = (cx - hitLp.width / 2f).toInt(); val ny = (cy - hitLp.height / 2f).toInt()
        if (abs(nx - hitLp.x) < dp(2) && abs(ny - hitLp.y) < dp(2)) return
        hitLp.x = nx; hitLp.y = ny; lastHitMs = now
        runCatching { wm.updateViewLayout(hit, hitLp) }
    }

    // ───────────── views ─────────────

    private val hit: View by lazy { buildHit() }
    private val box: View by lazy { buildBox() }
    private val panel: View by lazy { buildPanel() }
    private val pill: View by lazy { buildPill() }

    private fun buildHit(): View {
        val v = View(ctx)
        var sx = 0f; var sy = 0f; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; dragging = false; true }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - sx, e.rawY - sy) > dp(10)) {
                        dragging = true
                        if (mode == Mode.BOX) setMode(Mode.FIGURE)
                        stage.grab(e.rawX, e.rawY)
                    }
                    if (dragging) stage.drag(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) stage.drop()
                    else if (e.action == MotionEvent.ACTION_UP) onFigureTap()
                    true
                }
                else -> false
            }
        }
        return v
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pendingTap: Runnable? = null
    private var lastTapMs = 0L
    private var poseMenuV: View? = null

    /** One tap opens the chat box, two quick taps open the pose menu. */
    private fun onFigureTap() {
        val now = SystemClock.uptimeMillis()
        val pending = pendingTap
        if (pending != null && now - lastTapMs < 320) {
            handler.removeCallbacks(pending); pendingTap = null; lastTapMs = 0
            showPoseMenu()
        } else {
            lastTapMs = now
            val r = Runnable {
                pendingTap = null
                stage.poke(); hidePoseMenu()
                setMode(if (mode == Mode.BOX) Mode.FIGURE else Mode.BOX)
            }
            pendingTap = r
            handler.postDelayed(r, 320)
        }
    }

    private fun hidePoseMenu() { poseMenuV?.let { detach(it) }; poseMenuV = null }

    private fun showPoseMenu() {
        hidePoseMenu()
        if (mode == Mode.BOX) setMode(Mode.FIGURE)
        stage.poke()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(PANEL_BG, 18, ACCENT, 1)
            setPadding(dp(12), dp(10), dp(12), dp(12)); elevation = dp(10).toFloat()
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(ctx).apply {
            text = "Strike a pose"; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(iconBtn("✕") { hidePoseMenu() })
        card.addView(head)
        val poses = listOf(
            "default" to "↩ Default", "hero" to "Hero", "karate" to "🥋 Karate",
            "flex" to "💪 Flex", "salute" to "Salute", "dramatic" to "Dramatic",
            "dab" to "Dab", "think" to "🤔 Thinker", "sit" to "Sit", "lie" to "Lie down",
        )
        for (rowItems in poses.chunked(3)) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((id, label) in rowItems) {
                row.addView(TextView(ctx).apply {
                    text = label; setTextColor(if (id == "default") Color.WHITE else ACCENT_LIGHT); textSize = 13f
                    gravity = Gravity.CENTER; typeface = if (id == "default") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    background = bg(if (id == "default") ACCENT else CARD, 14, 0x55FF6600, 1)
                    setPadding(dp(6), dp(10), dp(6), dp(10))
                    setOnClickListener { stage.setPose(id); hidePoseMenu() }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            card.addView(row)
        }
        val m = ctx.resources.displayMetrics
        val w = minOf(dp(290), m.widthPixels - dp(16))
        val p = lp(w, WindowManager.LayoutParams.WRAP_CONTENT, false, Gravity.TOP or Gravity.START, a11y = true).apply {
            x = (stage.figureX() - w / 2f).toInt().coerceIn(dp(8), m.widthPixels - w - dp(8))
            y = (stage.figureTop() - dp(250)).toInt().coerceAtLeast(dp(36))
        }
        if (attach(card, p)) poseMenuV = card
    }

    private fun buildBox(): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(PANEL_BG, 18, ACCENT, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10)); elevation = dp(10).toFloat()
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(logoView(24))
        head.addView(TextView(ctx).apply {
            text = "Nexie"; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(iconBtn("☰") { setMode(Mode.PANEL) })
        head.addView(iconBtn("✕") { setMode(Mode.FIGURE) })
        root.addView(head)

        boxReply = TextView(ctx).apply {
            setTextColor(0xFFE5E7EB.toInt()); textSize = 13f; maxLines = 5; ellipsize = TextUtils.TruncateAt.END
            background = bg(0xFF0D0A17.toInt(), 12); setPadding(dp(10), dp(8), dp(10), dp(8)); visibility = View.GONE
        }
        root.addView(boxReply, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })

        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        boxShortcuts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(boxShortcuts)
        root.addView(hs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        boxInput = makeInput("Ask Nexie…")
        row.addView(boxInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(micButton(), LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(6) })
        row.addView(sendButton(boxInput), LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(6) })
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })
        return root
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
            background = bg(PANEL_BG, 22, 0x88FF6600.toInt(), 1)
            setPadding(dp(14), dp(12), dp(14), dp(12)); elevation = dp(10).toFloat()
        }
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
        header.addView(iconBtn("–") { setMode(Mode.FIGURE) })
        header.addView(iconBtn("✕") { hide() })
        root.addView(header)
        makeDraggable(titleBox, root, panelLp)

        statsView = TextView(ctx).apply {
            setTextColor(ACCENT_LIGHT); textSize = 11.5f; gravity = Gravity.CENTER
            background = bg(CARD, 10); setPadding(dp(6), dp(6), dp(6), dp(6)); setSingleLine(true)
        }
        root.addView(statsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) })

        logView = TextView(ctx).apply { setTextColor(0xFFE5E7EB.toInt()); textSize = 13f; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        logScroll = ScrollView(ctx).apply { background = bg(0xFF0D0A17.toInt(), 14); addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(8) })

        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        panelShortcuts = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(panelShortcuts)
        root.addView(hs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) })

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = makeInput("Tell Nexie what to do…")
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(micButton(), LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        row.addView(sendButton(input), LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) })
        return root
    }

    // ───────────── behaviour ─────────────

    private fun makeInput(hintText: String) = EditText(ctx).apply {
        hint = hintText; setHintTextColor(MUTED); setTextColor(Color.WHITE); textSize = 14f
        background = bg(CARD, 16, 0x55FF6600, 1); setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(false); maxLines = 3
        imeOptions = EditorInfo.IME_ACTION_SEND
        setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(this); true } else false }
    }

    private fun micButton() = TextView(ctx).apply {
        text = "🎤"; textSize = 18f; gravity = Gravity.CENTER
        background = bg(CARD, 0, ACCENT, 1, oval = true); setOnClickListener { svc.startVoice() }
    }

    private fun sendButton(edit: EditText) = TextView(ctx).apply {
        text = "➤"; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
        background = bg(ACCENT, 0, oval = true); setOnClickListener { send(edit) }
    }

    private fun send(edit: EditText) {
        val t = edit.text.toString().trim()
        if (t.isEmpty()) return
        edit.setText(""); showHelp = false
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
        svc.startTask(t)
    }

    private fun fillShortcuts(row: LinearLayout) {
        row.removeAllViews()
        val list = Store.shortcuts(ctx)
        (row.parent as? View)?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        for (s in list) row.addView(TextView(ctx).apply {
            text = "⚡ ${s.name}"; setTextColor(ACCENT_LIGHT); textSize = 12f
            background = bg(CARD, 14, 0x55FF6600, 1); setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { svc.startTask(s.task) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = dp(6) })
    }

    private fun renderReply() {
        if (!::boxReply.isInitialized) return
        val last = AgentState.log.value.lastOrNull { it.contains("Nexie:") }?.substringAfter("Nexie:")?.trim()
        boxReply.text = last.orEmpty()
        boxReply.visibility = if (last.isNullOrEmpty()) View.GONE else View.VISIBLE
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
                l.startsWith("▶") || l.startsWith("⏰") -> { if (sb.isNotEmpty()) sb.append('\n'); add(sb, "You: " + l.drop(1).trim(), ACCENT_LIGHT, true) }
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

    private fun makeDraggable(handle: View, target: View, params: WindowManager.LayoutParams) {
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
                MotionEvent.ACTION_UP -> true
                else -> false
            }
        }
    }
}

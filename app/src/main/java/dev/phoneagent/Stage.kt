package dev.phoneagent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Choreographer
import android.view.View
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import java.util.Random
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val PIF = 3.14159265f
private fun rad(deg: Float) = deg * PIF / 180f
private fun deg(rad: Float) = rad * 180f / PIF
private fun ease(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3f - 2f * c) }

enum class IdleKind { STAND, WAVE, DANCE, JUMP, SIT, SLEEP, STRETCH, CLOCK, BALL, THINK, VICTORY, FAIL, SURPRISE, LISTEN, GREET }

/** Joint angles in degrees. 0 = pointing straight down, +90 = forward, 180 = straight up. */
class Pose {
    var lean = 0f; var tilt = 0f
    var a1 = 8f; var a2 = 14f; var b1 = -8f; var b2 = -4f
    var l1 = 4f; var l2 = 4f; var m1 = -4f; var m2 = -4f
    fun reset() { lean = 0f; tilt = 0f; a1 = 8f; a2 = 14f; b1 = -8f; b2 = -4f; l1 = 4f; l2 = 4f; m1 = -4f; m2 = -4f }
    fun lerpTo(o: Pose, k: Float) {
        lean += (o.lean - lean) * k; tilt += (o.tilt - tilt) * k
        a1 += (o.a1 - a1) * k; a2 += (o.a2 - a2) * k; b1 += (o.b1 - b1) * k; b2 += (o.b2 - b2) * k
        l1 += (o.l1 - l1) * k; l2 += (o.l2 - l2) * k; m1 += (o.m1 - m1) * k; m2 += (o.m2 - m2) * k
    }
}

private class V(var x: Float = 0f, var y: Float = 0f) { fun set(nx: Float, ny: Float) { x = nx; y = ny } }
private class Sk {
    val pel = V(); val neck = V(); val head = V(); val sh = V()
    val elA = V(); val haA = V(); val elB = V(); val haB = V()
    val kA = V(); val fA = V(); val kB = V(); val fB = V()
}
private class Pt(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val max: Float, val color: Int, val kind: Int, val txt: String = "")
private class Ladder(val x: Float, val topY: Float, var grow: Float)
private class Trail(val sx: Float, val sy: Float, val ex: Float, val ey: Float, var t: Float)

/**
 * Nexie the stick figure. A full-screen, touch-through canvas that draws and animates him.
 * He's a little orange stick figure in the spirit of Alan Becker's animations: thick rounded limbs,
 * a hollow ring head, and big cartoony motion.
 */
class StageView(ctx: Context, private val onMoved: (Float, Float) -> Unit) : View(ctx), Choreographer.FrameCallback {

    // ───────── units & paints ─────────
    private val d = ctx.resources.displayMetrics.density
    private val u = d * 0.9f
    private val fontScale = d * ctx.resources.configuration.fontScale
    private val ORANGE = 0xFFFF6600.toInt()
    private val rnd = Random()
    private val THIGH = 17f; private val SHIN = 17f; private val TORSO = 24f; private val HEADR = 10f
    private val UARM = 14f; private val FARM = 14f

    private val limb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ORANGE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 6.5f * d
    }
    private val headFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt(); style = Paint.Style.FILL }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val textP = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222222.toInt() }
    private val pixelP = Paint().apply { isAntiAlias = false; isFilterBitmap = false }

    // ───────── world ─────────
    private var W = 0f; private var H = 0f; private var groundY = 0f
    private var px = 0f
    private var facing = -1
    private val cur = Pose(); private val tgt = Pose()
    private val sk = Sk()
    private var anim: Anim = Idle(IdleKind.STAND, 0.5f)
    private val queue = ArrayList<Anim>()
    private var ladder: Ladder? = null
    private var trail: Trail? = null
    private val pts = ArrayList<Pt>()
    private var time = 0f
    private var idleSec = 0f
    private var lastReact = -10f
    private var nextClockAt = 60f
    private var greeted = false
    private var propAnim: PropAnim? = null

    // ───────── public state ─────────
    var taskMode = false
        set(v) {
            if (v == field) return
            field = v; idleSec = 0f
            if (v) { queue.clear(); interruptCurrent() }
            else (anim as? Idle)?.let { if (it.kind == IdleKind.THINK) it.done = true }
        }
    var attentive = false
        set(v) { if (v == field) return; field = v; idleSec = 0f; interruptCurrent() }
    var statusText = ""
    var roam = true
    var speedMul = 1.8f

    // bubble
    private var bubbleText: String? = null
    private var bubbleUntil = 0f
    private var bubbleMono = false
    private var layoutText = ""
    private var layoutMono = false
    private var layout: StaticLayout? = null

    // clock sprite
    private var clockBmp: Bitmap? = null
    private var clockKey = -1

    // loop
    private var looping = false
    private var lastNs = 0L

    fun figureX() = sk.pel.x
    fun figureTop() = sk.head.y - HEADR * u

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        looping = true; lastNs = 0L
        Choreographer.getInstance().postFrameCallback(this)
        if (!greeted) { greeted = true; queue.add(Idle(IdleKind.GREET, 2.4f)); bubble("Hi!", 2f) }
    }

    override fun onDetachedFromWindow() {
        looping = false
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        W = w.toFloat(); H = h.toFloat()
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val nav = if (id > 0) resources.getDimensionPixelSize(id).toFloat() else 0f
        groundY = H - max(nav, 24f * d) - 6f * d
        if (px == 0f) px = W * 0.78f
        px = px.coerceIn(24f * d, W - 24f * d)
    }

    override fun doFrame(ns: Long) {
        if (!looping) return
        if (lastNs == 0L) lastNs = ns
        val dt = ((ns - lastNs) / 1e9f).coerceAtMost(0.1f)
        val sleeping = (anim as? Idle)?.kind == IdleKind.SLEEP
        if (dt >= (if (sleeping) 0.1f else 0.033f)) {
            lastNs = ns
            if (W > 0f) { step(dt); invalidate() }
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    // ───────── per-frame update ─────────

    private fun step(dt: Float) {
        time += dt; idleSec += dt
        if (taskMode) idleSec = 0f
        if (anim.done) anim = nextAnim()
        anim.step(dt)
        tgt.reset(); anim.pose(tgt)
        cur.lerpTo(tgt, 1f - exp(-dt * 16f))
        solve(cur, if (anim.grounded) px else anim.ax, anim.ay, anim.grounded, anim.air)

        val it = pts.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.kind == 0) p.vy += 900f * d * dt
            p.x += p.vx * dt; p.y += p.vy * dt
            if (p.life <= 0f) it.remove()
        }
        trail?.let { it.t += dt; if (it.t > 0.9f) trail = null }
        if (time > bubbleUntil) bubbleText = null
        onMoved(sk.pel.x, sk.pel.y - 18f * u)
    }

    private fun nextAnim(): Anim {
        if (queue.isNotEmpty()) return queue.removeAt(0)
        if (taskMode) return Idle(IdleKind.THINK, 1e9f)
        if (attentive) return Idle(IdleKind.LISTEN, 1e9f)
        if (idleSec > 150f) return Idle(IdleKind.SLEEP, 1e9f)
        return pickIdle()
    }

    private fun pickIdle(): Anim {
        if (time > nextClockAt) { nextClockAt = time + 120f + rnd.nextFloat() * 180f; return Idle(IdleKind.CLOCK, 4.4f) }
        val r = rnd.nextFloat()
        if (!roam) return when {
            r < .5f -> Idle(IdleKind.STAND, 2f + rnd.nextFloat() * 2f)
            r < .75f -> Idle(IdleKind.SIT, 4f + rnd.nextFloat() * 4f)
            r < .9f -> Idle(IdleKind.WAVE, 2f)
            else -> Idle(IdleKind.STRETCH, 2.5f)
        }
        return when {
            r < .36f -> WalkTo(randomX(), rnd.nextFloat() < .2f, false)
            r < .48f -> Idle(IdleKind.STAND, 1.5f + rnd.nextFloat() * 2f)
            r < .56f -> Idle(IdleKind.WAVE, 2f)
            r < .65f -> Idle(IdleKind.JUMP, 2.2f)
            r < .71f -> Idle(IdleKind.DANCE, 4f)
            r < .80f -> Idle(IdleKind.SIT, 4f + rnd.nextFloat() * 4f)
            r < .88f -> Idle(IdleKind.CLOCK, 4.4f)
            r < .94f -> Idle(IdleKind.BALL, 5f)
            else -> Idle(IdleKind.STRETCH, 2.5f)
        }
    }

    private fun randomX(): Float {
        val m = 36f * d
        var x: Float
        var tries = 0
        do { x = m + rnd.nextFloat() * (W - 2 * m); tries++ } while (abs(x - px) < 90f * d && tries < 6)
        return x
    }

    private fun interruptCurrent() { if (anim.interruptible) anim.done = true }

    // ───────── skeleton ─────────

    private fun solve(p: Pose, x: Float, y: Float, grounded: Boolean, air: Float) {
        val f = facing.toFloat()
        fun sx(a: Float) = sin(rad(a)) * f
        fun cy(a: Float) = cos(rad(a))
        val kAx = sx(p.l1) * THIGH * u; val kAy = cy(p.l1) * THIGH * u
        val fAx = kAx + sx(p.l2) * SHIN * u; val fAy = kAy + cy(p.l2) * SHIN * u
        val kBx = sx(p.m1) * THIGH * u; val kBy = cy(p.m1) * THIGH * u
        val fBx = kBx + sx(p.m2) * SHIN * u; val fBy = kBy + cy(p.m2) * SHIN * u
        val py = if (grounded) groundY - max(fAy, fBy) - air else y
        sk.pel.set(x, py)
        sk.kA.set(x + kAx, py + kAy); sk.fA.set(x + fAx, py + fAy)
        sk.kB.set(x + kBx, py + kBy); sk.fB.set(x + fBx, py + fBy)
        val tdx = sin(rad(p.lean)) * f; val tdy = -cos(rad(p.lean))
        sk.neck.set(x + tdx * TORSO * u, py + tdy * TORSO * u)
        sk.sh.set(x + tdx * (TORSO - 3f) * u, py + tdy * (TORSO - 3f) * u)
        val hd = p.lean + p.tilt
        sk.head.set(sk.neck.x + sin(rad(hd)) * f * (HEADR + 3f) * u, sk.neck.y - cos(rad(hd)) * (HEADR + 3f) * u)
        sk.elA.set(sk.sh.x + sx(p.a1) * UARM * u, sk.sh.y + cy(p.a1) * UARM * u)
        sk.haA.set(sk.elA.x + sx(p.a2) * FARM * u, sk.elA.y + cy(p.a2) * FARM * u)
        sk.elB.set(sk.sh.x + sx(p.b1) * UARM * u, sk.sh.y + cy(p.b1) * UARM * u)
        sk.haB.set(sk.elB.x + sx(p.b2) * FARM * u, sk.elB.y + cy(p.b2) * FARM * u)
    }

    /** Two-bone arm IK: point the front (or back) hand at a screen position. */
    private fun aimArm(p: Pose, tx: Float, ty: Float, front: Boolean = true) {
        val dx = tx - sk.sh.x; val dy = ty - sk.sh.y
        val dist = hypot(dx, dy)
        val aim = deg(atan2(dx * facing, dy))
        val L = UARM * u
        val phi = if (dist >= 2f * L) 0f else deg(acos((dist / (2f * L)).coerceIn(0f, 1f)))
        if (front) { p.a1 = aim - phi; p.a2 = aim + phi } else { p.b1 = aim - phi; p.b2 = aim + phi }
    }

    // ───────── effects ─────────

    fun bubble(t: String, secs: Float, mono: Boolean = false) { bubbleText = t; bubbleUntil = time + secs; bubbleMono = mono }

    private val confettiColors = intArrayOf(0xFFFF6600.toInt(), 0xFFFFC107.toInt(), 0xFF4FC3F7.toInt(), 0xFF81C784.toInt(), 0xFFE040FB.toInt())
    private fun confetti(x: Float, y: Float) = repeat(40) {
        pts.add(Pt(x, y, (rnd.nextFloat() - .5f) * 520f * d, -rnd.nextFloat() * 720f * d, 1.7f, 1.7f, confettiColors[rnd.nextInt(5)], 0))
    }
    private fun puff(x: Float, y: Float) = repeat(9) {
        pts.add(Pt(x, y, (rnd.nextFloat() - .5f) * 220f * d, -rnd.nextFloat() * 130f * d, .55f, .55f, 0xFFD0D0D0.toInt(), 1))
    }
    private fun ripple(x: Float, y: Float) { pts.add(Pt(x, y, 0f, 0f, .5f, .5f, ORANGE, 2)) }
    private fun zzz(x: Float, y: Float) { pts.add(Pt(x, y, 14f * d, -34f * d, 2.4f, 2.4f, 0xFFB0BEC5.toInt(), 3, "z")) }

    // ───────── public API ─────────

    fun poke() { idleSec = 0f; wake() }
    private fun wake() { (anim as? Idle)?.let { if (it.kind == IdleKind.SLEEP) it.done = true } }

    fun onUserEvent(type: Int, x: Float, y: Float) {
        idleSec = 0f; wake()
        if (taskMode || attentive || time - lastReact < 3f) return
        lastReact = time
        val r = rnd.nextFloat()
        when (type) {
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED -> if (r < .5f && x > 0f) {
                facing = if (x >= px) 1 else -1; queue.clear(); interruptCurrent(); queue.add(Idle(IdleKind.STAND, 1.3f))
            }
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> if (r < .55f) {
                queue.clear(); interruptCurrent(); queue.add(Idle(IdleKind.SURPRISE, 1.1f))
            }
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (r < .25f) {
                facing = if (W / 2f >= px) 1 else -1; queue.clear(); interruptCurrent(); queue.add(Idle(IdleKind.STAND, 1.4f))
            }
        }
    }

    // pick up / drop
    fun grab(x: Float, y: Float) { idleSec = 0f; queue.clear(); anim.done = true; anim = Held(x, y) }
    fun drag(x: Float, y: Float) { (anim as? Held)?.moveTo(x, y) }
    fun drop() {
        val h = (anim as? Held) ?: return
        val lowest = max(sk.fA.y, sk.fB.y)
        px = h.hx.coerceIn(24f * d, W - 24f * d)
        anim = Fall(max(0f, groundY - lowest))
    }

    fun finish(ok: Boolean?, text: String) {
        queue.clear(); interruptCurrent()
        when (ok) {
            true -> { queue.add(Idle(IdleKind.VICTORY, 1.9f)); if (text.isNotBlank()) bubble(text.take(170), 5f + text.length / 22f) }
            false -> { queue.add(Idle(IdleKind.FAIL, 1.9f)); if (text.isNotBlank()) bubble(text.take(170), 5f + text.length / 22f) }
            null -> {}
        }
    }

    fun endAct() { propAnim?.endRequested = true }

    /** Play the animation for one agent action. Returns when he makes contact (so the real action can fire). */
    suspend fun act(kind: String, tx: Float, ty: Float, ex: Float, ey: Float, text: String, mul: Float) {
        if (W == 0f) return
        speedMul = mul
        val done = CompletableDeferred<Unit>()
        val chain = ArrayList<Anim>()
        propAnim = null
        when (kind) {
            "tap", "hold", "press" -> {
                val face = if (px <= tx) 1 else -1
                val hold = kind == "hold"
                val h = groundY - ty
                val need = max(0f, h - 78f * u)
                val ladderNeeded = need > 0.5f * groundY
                val standX = (if (ladderNeeded) tx - face * 9f * u else tx - face * 11f * u).coerceIn(20f * d, W - 20f * d)
                chain.add(WalkTo(standX, true, true))
                chain.add(if (ladderNeeded) ClimbPoke(tx, ty, hold) { done.complete(Unit) } else PokeJump(tx, ty, hold) { done.complete(Unit) })
            }
            else -> {
                val pa = PropAnim(kind, tx, ty, ex, ey, text) { done.complete(Unit) }
                propAnim = pa; chain.add(pa)
            }
        }
        queue.clear(); interruptCurrent(); queue.addAll(chain)
        withTimeoutOrNull(15_000) { done.await() }
    }

    // ───────── anim base ─────────

    private abstract inner class Anim {
        var t = 0f
        var done = false
        var air = 0f
        var ax = 0f
        var ay = 0f
        open val interruptible: Boolean get() = true
        open val grounded: Boolean get() = true
        open val timeScale: Float get() = 1f
        open fun update(dt: Float) {}
        abstract fun pose(p: Pose)
        open fun drawBack(c: Canvas) {}
        open fun drawFront(c: Canvas) {}
        fun step(dt: Float) { val s = dt * timeScale; t += s; update(s) }
    }

    private inner class WalkTo(val tx: Float, val run: Boolean, val taskSpeed: Boolean) : Anim() {
        private var ph = 0f
        override val timeScale: Float get() = 1f
        override fun update(dt: Float) {
            val dx = tx - px
            if (abs(dx) < 3f * d) { done = true; return }
            facing = if (dx > 0) 1 else -1
            val speed = (if (run) 380f else 120f) * d * (if (taskSpeed) speedMul else 1f)
            val stepPx = min(abs(dx), speed * dt)
            px += if (dx > 0) stepPx else -stepPx
            ph += stepPx / (13f * u)
        }
        override fun pose(p: Pose) {
            val amp = if (run) 46f else 28f
            val s = sin(ph); val c = cos(ph)
            p.lean = if (run) 15f else 5f
            p.l1 = amp * s; p.l2 = p.l1 - (6f + 34f * max(0f, c))
            p.m1 = -amp * s; p.m2 = p.m1 - (6f + 34f * max(0f, -c))
            p.a1 = -amp * 0.9f * s; p.a2 = p.a1 + (if (run) 55f else 25f)
            p.b1 = amp * 0.9f * s; p.b2 = p.b1 + (if (run) 55f else 25f)
            air = (if (run) 3f else 1.2f) * u * abs(c)
        }
    }

    private inner class Held(var hx: Float, var hy: Float) : Anim() {
        override val grounded: Boolean get() = false
        fun moveTo(x: Float, y: Float) { hx = x; hy = y }
        override fun update(dt: Float) { px = hx; ax = hx; ay = hy + 38f * u }
        override fun pose(p: Pose) {
            val w = sin(t * 5f)
            p.a1 = 172f; p.a2 = 176f; p.b1 = 172f; p.b2 = 176f
            p.l1 = 10f * w; p.l2 = 10f * w + 6f; p.m1 = -10f * w; p.m2 = -10f * w + 6f
            p.lean = 3f * sin(t * 3f); p.tilt = 5f
        }
    }

    private inner class Fall(h: Float) : Anim() {
        private var vy = 0f
        private var land = 0f
        init { air = h }
        override fun update(dt: Float) {
            if (air > 0f) {
                vy += 2600f * d * dt; air -= vy * dt
                if (air <= 0f) { air = 0f; land = 0.01f; puff(px, groundY) }
            } else { land += dt; if (land > 0.3f) done = true }
        }
        override fun pose(p: Pose) {
            if (air > 0f) { p.a1 = 150f; p.a2 = 160f; p.b1 = 150f; p.b2 = 160f; p.l1 = 25f; p.l2 = 20f; p.m1 = -25f; p.m2 = -20f }
            else { p.lean = 20f; p.l1 = 60f; p.l2 = -15f; p.m1 = 50f; p.m2 = -15f; p.a1 = 40f; p.a2 = 30f; p.b1 = -40f; p.b2 = -30f }
        }
    }

    // ───────── idle / emote animations ─────────

    private inner class Idle(val kind: IdleKind, val dur: Float) : Anim() {
        private var once = false
        private var zT = 0f
        override fun update(dt: Float) {
            if (kind != IdleKind.SLEEP && kind != IdleKind.THINK && kind != IdleKind.LISTEN && t >= dur) done = true
            when (kind) {
                IdleKind.JUMP -> { val s = (t % 0.9f) / 0.9f; air = 46f * u * 4f * s * (1f - s) }
                IdleKind.DANCE -> air = 5f * u * abs(sin(t * 6f))
                IdleKind.SURPRISE -> air = 22f * u * max(0f, sin(min(t, 0.4f) / 0.4f * PIF))
                IdleKind.VICTORY -> air = if (t < 1.5f) 34f * u * abs(sin(t * 5f)) else 0f
                IdleKind.LISTEN -> air = 2f * u * abs(sin(t * 3f))
                IdleKind.BALL -> air = 2.5f * u * abs(sin(t * 4f))
                IdleKind.SLEEP -> { zT += dt; if (zT > 1.3f) { zT = 0f; zzz(sk.head.x + facing * 10f * u, sk.head.y - 10f * u) } }
                IdleKind.CLOCK -> if (!once && t > 0.8f) { once = true; bubble(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()), 2.3f, true) }
                else -> {}
            }
            if (kind == IdleKind.VICTORY && !once) { once = true; confetti(sk.pel.x, sk.pel.y - 30f * u) }
        }
        override fun pose(p: Pose) {
            val s2 = sin(t * 2f)
            when (kind) {
                IdleKind.STAND -> { p.lean = 1.5f * s2; p.a1 = 8f + 3f * s2; p.b1 = -8f - 3f * s2 }
                IdleKind.WAVE, IdleKind.GREET -> { p.lean = -2f; p.tilt = 8f; p.a1 = 150f; p.a2 = 150f + 28f * sin(t * 11f) }
                IdleKind.DANCE -> {
                    val w = sin(t * 6f)
                    p.lean = 10f * w; p.tilt = 8f * w
                    p.a1 = 150f + 25f * w; p.a2 = p.a1 + 20f; p.b1 = 150f - 25f * w; p.b2 = p.b1 + 20f
                    p.l1 = 18f * w; p.l2 = p.l1 - 14f; p.m1 = -18f * w; p.m2 = p.m1 - 14f
                }
                IdleKind.JUMP -> {
                    val up = air > 4f * u
                    p.a1 = if (up) 165f else -25f; p.a2 = if (up) 172f else -10f; p.b1 = p.a1; p.b2 = p.a2
                    p.l1 = if (up) 30f else 55f; p.l2 = if (up) -30f else -10f
                    p.m1 = if (up) -10f else 45f; p.m2 = if (up) -40f else -10f
                    p.lean = if (up) -4f else 14f
                }
                IdleKind.SIT -> {
                    p.l1 = 85f; p.l2 = 88f + 8f * sin(t * 3f); p.m1 = 78f; p.m2 = 84f - 8f * sin(t * 3f)
                    p.lean = 4f + 2f * s2; p.a1 = 25f; p.a2 = 45f; p.b1 = -10f; p.b2 = 10f; p.tilt = 5f * sin(t * 0.9f)
                }
                IdleKind.SLEEP -> {
                    p.l1 = 85f; p.l2 = 88f; p.m1 = 78f; p.m2 = 84f
                    p.lean = 34f + 2f * sin(t * 1.2f); p.tilt = 20f; p.a1 = 15f; p.a2 = 30f; p.b1 = -5f; p.b2 = 10f
                }
                IdleKind.STRETCH -> { p.a1 = 172f; p.a2 = 176f; p.b1 = 172f; p.b2 = 176f; p.lean = -6f + 3f * sin(t * 3f); p.tilt = -6f }
                IdleKind.CLOCK -> { p.a1 = 65f; p.a2 = 120f; p.b1 = -12f; p.lean = 3f; p.tilt = 10f * ease(t / 0.5f) }
                IdleKind.BALL -> { p.lean = -6f; p.a1 = 40f; p.a2 = 50f; p.b1 = -40f; p.b2 = -50f; p.tilt = -4f }
                IdleKind.THINK -> { p.a1 = 35f; p.a2 = 160f; p.tilt = 12f + 3f * s2; p.lean = 2f; p.b1 = -10f }
                IdleKind.VICTORY -> {
                    val w = sin(t * 10f)
                    p.a1 = 165f + 8f * w; p.a2 = 170f; p.b1 = 165f - 8f * w; p.b2 = 170f
                    p.l1 = 25f; p.l2 = -15f; p.m1 = -25f; p.m2 = -40f; p.lean = -4f
                }
                IdleKind.FAIL -> {
                    p.lean = 6f; p.tilt = if (t < 1.4f) 16f * sin(t * 5f) else 0f
                    p.a1 = 40f; p.a2 = 110f; p.b1 = 40f; p.b2 = 110f
                }
                IdleKind.SURPRISE -> { p.a1 = 120f; p.a2 = 150f; p.b1 = 120f; p.b2 = 150f; p.lean = -8f; p.l1 = 15f; p.m1 = -15f }
                IdleKind.LISTEN -> { p.lean = 8f; p.tilt = 10f; p.a1 = 120f; p.a2 = 130f + 22f * sin(t * 6f) }
            }
        }
        override fun drawFront(c: Canvas) {
            when (kind) {
                IdleKind.CLOCK -> {
                    val k = ease(t / 0.35f) * ease((dur - t) / 0.35f)
                    if (k > 0.02f) drawClock(c, sk.haA.x + facing * 7f * u, sk.haA.y - 9f * u, 24f * u * k)
                }
                IdleKind.BALL -> {
                    val s = (t * 1.5f) % 1f
                    val h = 38f * u * 4f * s * (1f - s)
                    fillP.color = 0xFFFFFFFF.toInt(); strokeP.color = ORANGE; strokeP.strokeWidth = 2f * d
                    val bx = sk.head.x; val by = sk.head.y - HEADR * u - 7f * u - h
                    c.drawCircle(bx, by, 6.5f * u, fillP); c.drawCircle(bx, by, 6.5f * u, strokeP)
                    c.drawLine(bx - 6.5f * u, by, bx + 6.5f * u, by, strokeP)
                }
                IdleKind.THINK -> {
                    val n = ((t * 2f).toInt() % 3) + 1
                    fillP.color = 0xFF90A4AE.toInt()
                    for (i in 0 until n) c.drawCircle(sk.head.x + facing * (14f + i * 7f) * u, sk.head.y - 16f * u - i * 3f * u, (2.2f + i * 0.6f) * u, fillP)
                }
                IdleKind.SURPRISE -> {
                    textP.color = 0xFFE53935.toInt(); textP.textSize = 22f * fontScale; textP.typeface = Typeface.DEFAULT_BOLD
                    c.drawText("!", sk.head.x - 3f * u, sk.head.y - 14f * u, textP)
                }
                else -> {}
            }
        }
    }

    // ───────── task animations ─────────

    private inner class PokeJump(val tx: Float, val ty: Float, val hold: Boolean, val onContact: () -> Unit) : Anim() {
        override val timeScale: Float get() = speedMul
        private var init = false
        private var need = 0f
        private var contacted = false
        private var tj = 0.3f
        private val crouchT get() = if (need > 0f) 0.14f else 0.05f
        private val holdT get() = if (hold) 0.7f else 0.1f
        override fun update(dt: Float) {
            if (!init) {
                init = true
                facing = if (tx >= px) 1 else -1
                need = max(0f, groundY - ty - 78f * u)
                tj = 0.3f + need / (1500f * d)
            }
            val rise = tj / 2f; val fall = tj / 2f
            val a = t - crouchT
            when {
                a < 0f -> air = 0f
                a < rise -> air = need * (1f - (1f - a / rise) * (1f - a / rise))
                a < rise + holdT -> { air = need; if (!contacted) { contacted = true; ripple(tx, ty); onContact() } }
                a < rise + holdT + fall -> { val s = (a - rise - holdT) / fall; air = need * (1f - s * s) }
                else -> { air = 0f; if (a > rise + holdT + fall + 0.1f) done = true }
            }
        }
        override fun pose(p: Pose) {
            val up = air > 3f * u
            val crouch = t < crouchT
            p.lean = if (crouch) 18f else 10f
            if (crouch) { p.l1 = 55f; p.l2 = -10f; p.m1 = 45f; p.m2 = -10f; p.b1 = -40f; p.b2 = -30f; p.a1 = -30f; p.a2 = -20f }
            else {
                aimArm(p, tx, ty)
                p.b1 = -35f; p.b2 = -20f
                if (up) { p.l1 = 25f; p.l2 = -20f; p.m1 = -20f; p.m2 = -40f }
            }
        }
    }

    private inner class ClimbPoke(val tx: Float, val ty: Float, val hold: Boolean, val onContact: () -> Unit) : Anim() {
        override val timeScale: Float get() = speedMul
        override val interruptible: Boolean get() = false
        override val grounded: Boolean get() = phase == 0 || phase == 4
        private var phase = 0
        private var pt = 0f
        private var init = false
        private var lx = 0f
        private var topY = 0f
        private var pelTop = 0f
        private var climbY = 0f
        private var contacted = false
        private var lad: Ladder? = null
        override fun update(dt: Float) {
            if (!init) {
                init = true
                facing = if (tx >= px) 1 else -1
                lx = px
                topY = max(6f * d, ty - 8f * u)
                pelTop = topY + 44f * u
                lad = Ladder(lx, topY, 0f); ladder = lad
                puff(lx, groundY)
            }
            val groundPel = groundY - 34f * u
            ax = lx
            when (phase) {
                0 -> { pt += dt; lad?.grow = ease(pt / 0.4f); if (pt >= 0.4f) { phase = 1; climbY = groundPel } }
                1 -> {
                    climbY -= 700f * d * dt; ay = climbY
                    if (climbY <= pelTop) { climbY = pelTop; ay = climbY; phase = 2; pt = 0f }
                }
                2 -> {
                    ay = climbY; pt += dt
                    if (!contacted && pt >= 0.2f) { contacted = true; ripple(tx, ty); onContact() }
                    if (pt >= 0.2f + (if (hold) 0.8f else 0.15f)) phase = 3
                }
                3 -> {
                    climbY += 950f * d * dt; ay = climbY
                    if (climbY >= groundPel) { phase = 4; pt = 0f; puff(lx, groundY) }
                }
                else -> {
                    pt += dt; lad?.grow = 1f - ease(pt / 0.3f)
                    if (pt >= 0.3f) { ladder = null; done = true }
                }
            }
        }
        override fun pose(p: Pose) {
            val ph = (groundY - climbY) / (18f * d) * PIF
            when (phase) {
                0, 4 -> { p.a1 = 60f; p.a2 = 90f; p.b1 = -30f; p.b2 = -10f; p.lean = 8f }
                1, 3 -> {
                    val s = sin(ph)
                    p.lean = -6f
                    p.a1 = 150f + 25f * s; p.a2 = p.a1 + 8f; p.b1 = 150f - 25f * s; p.b2 = p.b1 + 8f
                    p.l1 = 20f + 30f * s; p.l2 = p.l1 - 45f; p.m1 = 20f - 30f * s; p.m2 = p.m1 - 45f
                }
                else -> {
                    p.lean = -2f
                    aimArm(p, tx, ty)
                    p.b1 = 165f; p.b2 = 170f
                    p.l1 = 25f; p.l2 = -20f; p.m1 = -5f; p.m2 = -35f
                }
            }
        }
    }

    private inner class PropAnim(
        val kind: String, val tx: Float, val ty: Float, val ex: Float, val ey: Float, val text: String,
        val onContact: () -> Unit,
    ) : Anim() {
        override val timeScale: Float get() = speedMul
        var endRequested = false
        private var contacted = false
        private var outro = 0f
        private val contactAt = when (kind) { "app" -> 0.5f; "scroll", "swipe" -> 0.3f; "type" -> 0.45f; else -> 0.35f }
        override fun update(dt: Float) {
            if (!contacted && t >= contactAt) {
                contacted = true
                if (kind == "scroll" || kind == "swipe") trail = Trail(tx, ty, ex, ey, 0f)
                if (kind == "clock") bubble(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()), 2.5f, true)
                if (kind == "shh") bubble("shh…", 2f)
                onContact()
            }
            if (contacted && endRequested && t >= contactAt + 0.3f) { outro += dt; if (outro >= 0.25f) done = true }
            if (t > 40f) done = true
        }
        override fun pose(p: Pose) {
            val w = sin(t * 4f)
            when (kind) {
                "type" -> {
                    p.l1 = 80f; p.l2 = 84f; p.m1 = 72f; p.m2 = 78f; p.lean = 10f; p.tilt = 12f
                    val k = sin(t * 16f) * 10f
                    p.a1 = 35f + k; p.a2 = 70f + k; p.b1 = 30f - k; p.b2 = 65f - k
                }
                "search" -> { p.lean = 6f; p.tilt = 10f; p.a1 = 65f + 20f * w; p.a2 = 80f + 20f * w }
                "clipboard" -> { p.a1 = 50f; p.a2 = 110f; p.b1 = 70f + 15f * sin(t * 5f); p.b2 = 90f; p.tilt = 8f }
                "mail" -> { p.a1 = 60f; p.a2 = 100f + 6f * w; p.tilt = 8f }
                "volume" -> { p.lean = 6f; p.b1 = 80f + 10f * sin(t * 3f); p.b2 = 80f + 10f * sin(t * 3f); p.a1 = 10f }
                "bright" -> { p.a1 = 165f; p.a2 = 170f; p.b1 = 165f; p.b2 = 170f; p.lean = -3f; p.tilt = -6f }
                "shh" -> { p.a1 = 140f; p.a2 = 176f; p.tilt = 6f }
                "torch" -> { p.a1 = 75f; p.a2 = 85f; p.lean = 4f }
                "phone" -> { p.a1 = 120f; p.a2 = 172f; p.tilt = -6f }
                "ask" -> { p.a1 = 165f; p.a2 = 172f; p.b1 = 165f; p.b2 = 172f; p.tilt = 8f * w }
                "clock" -> { p.a1 = 65f; p.a2 = 120f; p.b1 = -12f; p.lean = 3f; p.tilt = 10f * ease(t / 0.5f) }
                "app" -> {
                    p.lean = 8f
                    aimArm(p, leverTipX(), leverTipY())
                }
                "scroll", "swipe" -> {
                    val s = ease((t - 0.1f) / 0.5f)
                    p.lean = 6f; p.a1 = 20f + 140f * s * (if (ey < ty) 1f else 0.3f); p.a2 = p.a1 + 10f
                }
                else -> { p.a1 = 50f; p.a2 = 90f }
            }
        }
        private fun leverAngle(): Float = -40f + 80f * ease((t - 0.1f) / 0.4f)
        private fun leverBaseX() = px + facing * 26f * u
        private fun leverTipX() = leverBaseX() + sin(rad(leverAngle())) * facing * 18f * u
        private fun leverTipY() = groundY - cos(rad(leverAngle())) * 18f * u

        override fun drawFront(c: Canvas) {
            val f = facing.toFloat()
            val hx = sk.haA.x; val hy = sk.haA.y
            val w = sin(t * 4f)
            when (kind) {
                "type" -> {
                    val bx = hx + f * 5f * u; val by = hy + 5f * u
                    val x0 = bx - f * 14f * u; val x1 = bx + f * 14f * u
                    fillP.color = 0xFF9AA0A6.toInt()
                    c.drawRoundRect(RectF(min(x0, x1), by, max(x0, x1), by + 4f * u), 2f * u, 2f * u, fillP)
                    strokeP.color = 0xFF263238.toInt(); strokeP.strokeWidth = 4f * u
                    c.drawLine(x1, by, x1 + f * 3f * u, by - 17f * u, strokeP)
                    strokeP.color = 0xFF66FF99.toInt(); strokeP.strokeWidth = 1.4f * u
                    for (i in 0 until 3) {
                        val yy = by - (4f + i * 4f) * u
                        c.drawLine(x1 - f * 0.5f * u, yy, x1 - f * (0.5f + 2f + 4f * abs(sin(t * 3f + i * 1.7f))) * u, yy, strokeP)
                    }
                }
                "search" -> {
                    val lx = hx + f * 8f * u; val ly = hy - 4f * u
                    strokeP.color = 0xFF8D6E63.toInt(); strokeP.strokeWidth = 3f * u
                    c.drawLine(hx, hy, lx, ly, strokeP)
                    fillP.color = 0x558EC9F5; c.drawCircle(lx + f * 4f * u, ly - 3f * u, 8f * u, fillP)
                    strokeP.color = 0xFF607D8B.toInt(); strokeP.strokeWidth = 2.4f * u
                    c.drawCircle(lx + f * 4f * u, ly - 3f * u, 8f * u, strokeP)
                }
                "clipboard" -> {
                    val r = RectF(hx - 9f * u, hy - 22f * u, hx + 9f * u, hy + 2f * u)
                    fillP.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(r, 2f * u, 2f * u, fillP)
                    fillP.color = 0xFFFF6600.toInt(); c.drawRect(r.centerX() - 4f * u, r.top - 2f * u, r.centerX() + 4f * u, r.top + 2f * u, fillP)
                    for (i in 0 until 3) {
                        val len = (5f + 9f * abs(sin(t * 2f + i))) * u
                        fillP.color = 0xFF4FC3F7.toInt(); c.drawRect(r.left + 2f * u, r.top + (5f + i * 6f) * u, r.left + 2f * u + len, r.top + (8f + i * 6f) * u, fillP)
                    }
                }
                "mail" -> {
                    val r = RectF(hx - 10f * u, hy - 14f * u + 2f * u * w, hx + 10f * u, hy - 2f * u + 2f * u * w)
                    fillP.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(r, 2f * u, 2f * u, fillP)
                    strokeP.color = 0xFF90A4AE.toInt(); strokeP.strokeWidth = 1.6f * u
                    c.drawLine(r.left, r.top, r.centerX(), r.centerY(), strokeP); c.drawLine(r.right, r.top, r.centerX(), r.centerY(), strokeP)
                }
                "volume" -> {
                    val sx = px + f * 28f * u
                    fillP.color = 0xFF546E7A.toInt(); c.drawRoundRect(RectF(sx - 8f * u, groundY - 26f * u, sx + 8f * u, groundY), 3f * u, 3f * u, fillP)
                    fillP.color = 0xFF263238.toInt(); c.drawCircle(sx, groundY - 8f * u, 4f * u, fillP); c.drawCircle(sx, groundY - 19f * u, 2.6f * u, fillP)
                    strokeP.color = 0xFFFF6600.toInt(); strokeP.strokeWidth = 2f * u
                    for (i in 0 until 2) { val rr = ((t * 2f + i * 0.5f) % 1f); strokeP.alpha = (255 * (1f - rr)).toInt(); c.drawCircle(sx, groundY - 13f * u, (12f + rr * 18f) * u, strokeP) }
                    strokeP.alpha = 255
                }
                "bright" -> {
                    val sx = sk.head.x; val sy = sk.head.y - 34f * u
                    fillP.color = 0x33FFE082; c.drawCircle(sx, sy, (22f + 3f * w) * u, fillP)
                    strokeP.color = 0xFFFFC107.toInt(); strokeP.strokeWidth = 2.4f * u
                    for (i in 0 until 8) { val a = t * 1.5f + i * PIF / 4f; c.drawLine(sx + cos(a) * 12f * u, sy + sin(a) * 12f * u, sx + cos(a) * 17f * u, sy + sin(a) * 17f * u, strokeP) }
                    fillP.color = 0xFFFFD54F.toInt(); c.drawCircle(sx, sy, 9f * u, fillP)
                }
                "torch" -> {
                    val ex2 = hx + f * 14f * u
                    strokeP.color = 0xFF607D8B.toInt(); strokeP.strokeWidth = 5f * u; c.drawLine(hx, hy, ex2, hy, strokeP)
                    val flick = 0.6f + 0.4f * abs(sin(t * 20f))
                    fillP.color = ((60 * flick).toInt() shl 24) or 0xFFF176
                    val path = android.graphics.Path().apply { moveTo(ex2, hy - 2f * u); lineTo(ex2 + f * 90f * u, hy - 26f * u); lineTo(ex2 + f * 90f * u, hy + 26f * u); lineTo(ex2, hy + 2f * u); close() }
                    c.drawPath(path, fillP)
                }
                "phone" -> {
                    val r = RectF(hx - 3.5f * u, hy - 9f * u, hx + 3.5f * u, hy + 2f * u)
                    fillP.color = 0xFF37474F.toInt(); c.drawRoundRect(r, 1.5f * u, 1.5f * u, fillP)
                    fillP.color = 0xFF4FC3F7.toInt(); c.drawRect(r.left + 1f * u, r.top + 1.5f * u, r.right - 1f * u, r.bottom - 2f * u, fillP)
                }
                "ask" -> {
                    val bx = sk.head.x; val by = sk.head.y - 34f * u
                    val r = RectF(bx - 14f * u, by - 10f * u, bx + 14f * u, by + 10f * u)
                    fillP.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(r, 3f * u, 3f * u, fillP)
                    strokeP.color = ORANGE; strokeP.strokeWidth = 2f * u; c.drawRoundRect(r, 3f * u, 3f * u, strokeP)
                    textP.color = ORANGE; textP.textSize = 18f * fontScale; textP.typeface = Typeface.DEFAULT_BOLD
                    c.drawText("?", bx - 5f * u, by + 6.5f * u, textP)
                }
                "clock" -> {
                    val k = ease(t / 0.35f)
                    drawClock(c, hx + f * 7f * u, hy - 9f * u, 24f * u * k)
                }
                "app" -> {
                    val bx = leverBaseX()
                    fillP.color = 0xFF455A64.toInt(); c.drawRoundRect(RectF(bx - 8f * u, groundY - 5f * u, bx + 8f * u, groundY), 2f * u, 2f * u, fillP)
                    strokeP.color = 0xFFB0BEC5.toInt(); strokeP.strokeWidth = 3f * u
                    c.drawLine(bx, groundY - 4f * u, leverTipX(), leverTipY(), strokeP)
                    fillP.color = 0xFFE53935.toInt(); c.drawCircle(leverTipX(), leverTipY(), 4f * u, fillP)
                }
                else -> {}
            }
        }
    }

    // ───────── drawing ─────────

    private fun line(c: Canvas, a: V, b: V) = c.drawLine(a.x, a.y, b.x, b.y, limb)

    override fun onDraw(c: Canvas) {
        if (W == 0f) return
        ladder?.let { drawLadder(c, it) }
        trail?.let { drawTrail(c, it) }
        anim.drawBack(c)
        // back limbs, torso, front leg, head, front arm
        line(c, sk.sh, sk.elB); line(c, sk.elB, sk.haB)
        line(c, sk.pel, sk.kB); line(c, sk.kB, sk.fB)
        line(c, sk.pel, sk.neck)
        line(c, sk.pel, sk.kA); line(c, sk.kA, sk.fA)
        c.drawCircle(sk.head.x, sk.head.y, HEADR * u, headFill)
        c.drawCircle(sk.head.x, sk.head.y, HEADR * u, limb)
        line(c, sk.sh, sk.elA); line(c, sk.elA, sk.haA)
        anim.drawFront(c)
        drawParticles(c)
        val txt = bubbleText ?: if (taskMode && statusText.isNotEmpty()) statusText else null
        if (txt != null) drawBubble(c, txt, bubbleText != null && bubbleMono)
    }

    private fun drawLadder(c: Canvas, l: Ladder) {
        val len = (groundY - l.topY) * l.grow
        val top = groundY - len
        val half = 12f * u
        strokeP.color = 0xFFB07A3A.toInt(); strokeP.strokeWidth = 3.4f * u
        c.drawLine(l.x - half, groundY, l.x - half, top, strokeP)
        c.drawLine(l.x + half, groundY, l.x + half, top, strokeP)
        strokeP.color = 0xFFD9A25E.toInt(); strokeP.strokeWidth = 2.4f * u
        var y = groundY - 14f * u
        while (y > top) { c.drawLine(l.x - half, y, l.x + half, y, strokeP); y -= 15f * u }
    }

    private fun drawTrail(c: Canvas, tr: Trail) {
        val s = ease(tr.t / 0.45f)
        val x = tr.sx + (tr.ex - tr.sx) * s; val y = tr.sy + (tr.ey - tr.sy) * s
        val alpha = (255 * (1f - ease((tr.t - 0.45f) / 0.45f))).toInt().coerceIn(0, 255)
        strokeP.color = ORANGE; strokeP.alpha = (alpha * 0.55f).toInt(); strokeP.strokeWidth = 7f * d
        c.drawLine(tr.sx, tr.sy, x, y, strokeP)
        fillP.color = ORANGE; fillP.alpha = alpha
        c.drawCircle(x, y, 13f * d, fillP)
        strokeP.alpha = 255; fillP.alpha = 255
    }

    private fun drawParticles(c: Canvas) {
        for (p in pts) {
            val a = (255 * (p.life / p.max)).toInt().coerceIn(0, 255)
            when (p.kind) {
                0 -> { fillP.color = p.color; fillP.alpha = a; c.drawRect(p.x, p.y, p.x + 5f * d, p.y + 5f * d, fillP) }
                1 -> { fillP.color = p.color; fillP.alpha = a; c.drawCircle(p.x, p.y, (4f + (1f - p.life / p.max) * 9f) * d, fillP) }
                2 -> {
                    strokeP.color = p.color; strokeP.alpha = a; strokeP.strokeWidth = 3f * d
                    c.drawCircle(p.x, p.y, (1f - p.life / p.max) * 34f * d + 6f * d, strokeP)
                }
                else -> { textP.color = p.color; textP.alpha = a; textP.textSize = 16f * fontScale; textP.typeface = Typeface.DEFAULT_BOLD; c.drawText(p.txt, p.x, p.y, textP) }
            }
        }
        fillP.alpha = 255; strokeP.alpha = 255; textP.alpha = 255
    }

    private fun drawBubble(c: Canvas, text: String, mono: Boolean) {
        if (layout == null || layoutText != text || layoutMono != mono) {
            bubbleP.textSize = (if (mono) 16f else 12f) * fontScale
            bubbleP.typeface = if (mono) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.DEFAULT
            layout = StaticLayout.Builder.obtain(text, 0, text.length, bubbleP, (200f * d).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            layoutText = text; layoutMono = mono
        }
        val l = layout ?: return
        var mw = 0f
        for (i in 0 until l.lineCount) mw = max(mw, l.getLineWidth(i))
        val pad = 8f * d
        val w = mw + pad * 2; val h = l.height + pad * 2
        val cx = sk.head.x
        val left = (cx - w / 2f).coerceIn(8f * d, W - w - 8f * d)
        val top = max(8f * d, sk.head.y - HEADR * u - 14f * d - h)
        val r = RectF(left, top, left + w, top + h)
        fillP.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(r, 10f * d, 10f * d, fillP)
        strokeP.color = if (mono) 0xFFFFC107.toInt() else ORANGE; strokeP.strokeWidth = 2f * d
        c.drawRoundRect(r, 10f * d, 10f * d, strokeP)
        val tail = android.graphics.Path().apply {
            moveTo(cx - 6f * d, r.bottom - 1f); lineTo(cx, r.bottom + 9f * d); lineTo(cx + 6f * d, r.bottom - 1f); close()
        }
        fillP.color = 0xFFFFFFFF.toInt(); c.drawPath(tail, fillP)
        c.save(); c.translate(left + pad, top + pad); l.draw(c); c.restore()
    }

    // ───────── Minecraft-style clock item ─────────

    private fun clockBitmap(): Bitmap {
        val cal = java.util.Calendar.getInstance()
        val minuteKey = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        clockBmp?.let { if (clockKey == minuteKey) return it }
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60f
        val bm = clockBmp ?: Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) for (x in 0 until 16) {
            val dx = x - 7.5f; val dy = y - 7.5f; val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            bm.setPixel(x, y, when {
                dist > 7.7f -> 0
                dist > 6.7f -> 0xFF4A3410.toInt()
                dist > 5.2f -> if (dx + dy < -2f) 0xFFFFE066.toInt() else if (dx + dy > 2f) 0xFFC98A0B.toInt() else 0xFFFFC72C.toInt()
                else -> 0xFF2B3A55.toInt()
            })
        }
        fun dot(a: Float, color: Int) {
            val cx = 7.5f + 3.2f * sin(a); val cy = 7.5f - 3.2f * cos(a)
            for (oy in 0..1) for (ox in 0..1) {
                val xx = (cx + ox - 0.5f).toInt().coerceIn(0, 15); val yy = (cy + oy - 0.5f).toInt().coerceIn(0, 15)
                bm.setPixel(xx, yy, color)
            }
        }
        val ang = (hour - 12f) / 24f * 2f * PIF   // sun at the top at noon, like the game
        dot(ang, 0xFFFFE23A.toInt()); dot(ang + PIF, 0xFFE8EEF5.toInt())
        bm.setPixel(7, 7, 0xFFFFFFFF.toInt())
        clockBmp = bm; clockKey = minuteKey
        return bm
    }

    private fun drawClock(c: Canvas, cx: Float, cy: Float, size: Float) {
        if (size < 2f) return
        val r = RectF(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        c.drawBitmap(clockBitmap(), null, r, pixelP)
    }
}

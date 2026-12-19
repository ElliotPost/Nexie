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
import kotlin.math.sqrt

private const val PIF = 3.14159265f
private fun rad(deg: Float) = deg * PIF / 180f
private fun deg(rad: Float) = rad * 180f / PIF
private fun ease(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3f - 2f * c) }
private fun easeIn(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * c }

enum class IdleKind { STAND, WAVE, DANCE, JUMP, SIT, SLEEP, STRETCH, CLOCK, BALL, THINK, VICTORY, FAIL, SURPRISE, LISTEN, GREET }

/** Joint angles in degrees. 0 = pointing straight down, +90 = forward, 180 = straight up. */
class Pose {
    var lean = 0f; var tilt = 0f
    var a1 = 8f; var a2 = 14f; var b1 = -8f; var b2 = -4f
    var l1 = 4f; var l2 = 4f; var m1 = -4f; var m2 = -4f
    fun reset() { lean = 0f; tilt = 0f; a1 = 8f; a2 = 14f; b1 = -8f; b2 = -4f; l1 = 4f; l2 = 4f; m1 = -4f; m2 = -4f }
    private val vel = FloatArray(10)
    private val cv = FloatArray(10)
    private val tv = FloatArray(10)
    private fun load(a: FloatArray) { a[0] = lean; a[1] = tilt; a[2] = a1; a[3] = a2; a[4] = b1; a[5] = b2; a[6] = l1; a[7] = l2; a[8] = m1; a[9] = m2 }
    /** Each joint is a slightly under-damped spring: it overshoots and settles. Forearms and shins are looser, so they whip. */
    fun springTo(o: Pose, dt: Float, stiff: Float) {
        load(cv); o.load(tv)
        val steps = max(1, (dt / 0.008f).toInt())
        val h = dt / steps
        for (n in 0 until steps) for (i in 0 until 10) {
            val k = K[i] * stiff
            val c = 2f * 0.6f * sqrt(k)
            vel[i] += (k * (tv[i] - cv[i]) - c * vel[i]) * h
            cv[i] += vel[i] * h
        }
        lean = cv[0]; tilt = cv[1]; a1 = cv[2]; a2 = cv[3]; b1 = cv[4]; b2 = cv[5]; l1 = cv[6]; l2 = cv[7]; m1 = cv[8]; m2 = cv[9]
    }
    fun lerpTo(o: Pose, k: Float) {
        lean += (o.lean - lean) * k; tilt += (o.tilt - tilt) * k
        a1 += (o.a1 - a1) * k; a2 += (o.a2 - a2) * k; b1 += (o.b1 - b1) * k; b2 += (o.b2 - b2) * k
        l1 += (o.l1 - l1) * k; l2 += (o.l2 - l2) * k; m1 += (o.m1 - m1) * k; m2 += (o.m2 - m2) * k
    }
}

private val K = floatArrayOf(520f, 380f, 430f, 300f, 430f, 300f, 470f, 340f, 470f, 340f)

private class V(var x: Float = 0f, var y: Float = 0f) { fun set(nx: Float, ny: Float) { x = nx; y = ny } }
private class Sk {
    val pel = V(); val neck = V(); val head = V(); val sh = V()
    val elA = V(); val haA = V(); val elB = V(); val haB = V()
    val kA = V(); val fA = V(); val kB = V(); val fB = V()
    val all = arrayOf(pel, neck, head, sh, elA, haA, elB, haB, kA, fA, kB, fB)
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

    // hurt
    private var lastHurt = -10f
    private var lastHurtLevel = 0
    private var hurtUntil = 0f
    private var dizzyUntil = 0f
    private var bandageUntil = 0f
    private val hurtTimes = ArrayList<Float>()
    private val ouch1 = arrayOf("Ow!", "Oof!", "Hey!", "Ouch!", "Ack!")
    private val ouch2 = arrayOf("OUCH!!", "My spine!", "I felt that in my soul", "Why would you do that", "x_x", "That. Hurt.")
    private val grumpy = arrayOf("Stop throwing me!", "I'm filing a complaint.", "I will remember this.", "Do I look like a ball?!", "I have a ladder, you know.")

    private fun hurt(level: Int) {
        lastHurt = time; lastHurtLevel = level; idleSec = 0f
        hurtTimes.add(time); hurtTimes.removeAll { time - it > 25f }
        val pool = if (hurtTimes.size >= 4) grumpy else if (level == 2) ouch2 else ouch1
        bubble(pool[rnd.nextInt(pool.size)], if (level == 2) 2.4f else 1.3f)
        if (level == 2) { dizzyUntil = time + 3f; bandageUntil = time + 30f; hurtUntil = time + 10f; puff(sk.pel.x, groundY) }
        else dizzyUntil = max(dizzyUntil, time + 0.8f)
    }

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
        cur.springTo(tgt, dt, anim.stiff)
        val a = anim
        if (a.overridesSkeleton) (a as Ragdoll).writeTo(sk)
        else {
            solve(cur, if (a.grounded) px else a.ax, a.ay, a.grounded, a.air)
            if (a.spin != 0f) rotateSk(a.spin)
            if (a.spinGround) {
                var lowest = -1e9f
                for (v in sk.all) lowest = max(lowest, v.y)
                val shift = groundY - lowest
                for (v in sk.all) v.y += shift
            }
        }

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
        heldPose?.let { return PoseHold(it) }
        if (attentive) return Idle(IdleKind.LISTEN, 1e9f)
        if (idleSec > 150f) return Idle(IdleKind.SLEEP, 1e9f)
        return pickIdle()
    }

    private var lastClass: Class<*>? = null

    private fun pickIdle(): Anim {
        if (time > nextClockAt) { nextClockAt = time + 120f + rnd.nextFloat() * 180f; return Idle(IdleKind.CLOCK, 4.4f) }
        val r = rnd.nextFloat()
        if (!roam) return when {
            r < .5f -> Idle(IdleKind.STAND, 2f + rnd.nextFloat() * 2f)
            r < .75f -> Idle(IdleKind.SIT, 4f + rnd.nextFloat() * 4f)
            r < .9f -> Idle(IdleKind.WAVE, 2f)
            else -> Idle(IdleKind.STRETCH, 2.5f)
        }
        val a: Anim = when {
            r < .22f -> WalkTo(randomX(), rnd.nextFloat() < .35f, false)
            r < .29f -> Idle(IdleKind.STAND, 1.5f + rnd.nextFloat() * 2f)
            r < .34f -> Idle(IdleKind.WAVE, 2f)
            r < .40f -> Idle(IdleKind.JUMP, 2.2f)
            r < .45f -> Idle(IdleKind.DANCE, 4f)
            r < .51f -> Idle(IdleKind.SIT, 4f + rnd.nextFloat() * 4f)
            r < .56f -> Idle(IdleKind.CLOCK, 4.4f)
            r < .60f -> Idle(IdleKind.BALL, 5f)
            r < .63f -> Idle(IdleKind.STRETCH, 2.5f)
            r < .69f -> Flip(rnd.nextBoolean())
            r < .73f -> Cartwheel()
            r < .78f -> Kick()
            r < .83f -> Boxing()
            r < .87f -> SwordPlay()
            r < .91f -> MineBlock()
            r < .94f -> Pushups()
            r < .97f -> Juggle()
            else -> Handstand()
        }
        if (a.javaClass == lastClass) return WalkTo(randomX(), false, false)
        lastClass = a.javaClass
        return a
    }

    private var heldPose: String? = null

    /** Hold a pose until "default" is chosen. */
    fun setPose(name: String?) {
        heldPose = if (name == null || name == "default") null else name
        queue.clear(); idleSec = 0f
        (anim as? PoseHold)?.done = true
        interruptCurrent()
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

    private fun rotateSk(deg: Float) {
        val cx = sk.pel.x; val cy = sk.pel.y - 12f * u
        val r = rad(deg * facing)
        val cs = cos(r); val sn = sin(r)
        for (v in sk.all) {
            val dx = v.x - cx; val dy = v.y - cy
            v.x = cx + dx * cs - dy * sn; v.y = cy + dx * sn + dy * cs
        }
    }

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
        if (taskMode || attentive || heldPose != null || time - lastReact < 3f) return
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

    // pick up / throw: he's a real ragdoll while you hold him
    fun grab(x: Float, y: Float) {
        idleSec = 0f; wake(); queue.clear(); anim.done = true
        val r = Ragdoll(true); r.pinTo(x, y); anim = r
    }
    fun drag(x: Float, y: Float) { (anim as? Ragdoll)?.pinTo(x, y) }
    fun drop() { (anim as? Ragdoll)?.release() }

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
        open val overridesSkeleton: Boolean get() = false
        open val spinGround: Boolean get() = false
        open val stiff: Float get() = 1f
        var spin = 0f
        open fun update(dt: Float) {}
        abstract fun pose(p: Pose)
        open fun drawBack(c: Canvas) {}
        open fun drawFront(c: Canvas) {}
        fun step(dt: Float) { val s = dt * timeScale; t += s; update(s) }
    }

    private inner class WalkTo(val tx: Float, val run: Boolean, val taskSpeed: Boolean) : Anim() {
        private var ph = 0f
        private var puffT = 0f
        private var vel = 0f
        override val stiff: Float get() = if (run) 4f else 2.2f
        override fun update(dt: Float) {
            val dx = tx - px
            if (abs(dx) < 3f * d) {
                done = true
                if (run && !taskSpeed && vel > 120f * d) queue.add(0, Skid(vel * facing))
                return
            }
            facing = if (dx > 0) 1 else -1
            val limp = if (time < hurtUntil) 0.6f else 1f
            val top = (if (run) 380f else 120f) * d * (if (taskSpeed) speedMul else 1f) * limp
            vel = top * ease(t / (if (taskSpeed) 0.2f else 0.35f))   // speed builds up: he has weight
            val stepPx = min(abs(dx), vel * dt)
            px += if (dx > 0) stepPx else -stepPx
            ph += stepPx / (13f * u)
            puffT += dt
            if (run && puffT > 0.16f && vel > 150f * d) { puffT = 0f; puff(px - facing * 8f * u, groundY) }
        }
        override fun pose(p: Pose) {
            val amp = if (run) 52f else 30f
            val s = sin(ph); val c = cos(ph)
            p.lean = (if (run) 22f else 6f) + (if (time < hurtUntil) 12f else 0f)
            val bend = if (run) 62f else 34f
            p.l1 = amp * s; p.l2 = p.l1 - (8f + bend * max(0f, c))
            p.m1 = -amp * s; p.m2 = p.m1 - (8f + bend * max(0f, -c))
            val sw = if (run) 58f else 26f
            val elbow = if (run) 88f else 28f
            p.a1 = -sw * s; p.a2 = p.a1 + elbow
            p.b1 = sw * s; p.b2 = p.b1 + elbow
            p.tilt = (if (run) -8f else 2f) + 2f * sin(ph * 2f)
            air = if (run) 5f * u * abs(sin(ph)) else 1.2f * u * abs(c)
        }
    }

    /** Skidding to a stop after a run. */
    private inner class Skid(var v: Float) : Anim() {
        private var puffT = 0f
        override val stiff: Float get() = 3f
        override fun update(dt: Float) {
            px = (px + v * dt).coerceIn(24f * d, W - 24f * d)
            v *= exp(-7f * dt)
            puffT += dt
            if (puffT > 0.07f) { puffT = 0f; puff(px, groundY) }
            if (abs(v) < 25f * d || t > 0.7f) done = true
        }
        override fun pose(p: Pose) {
            p.lean = -16f; p.l1 = 45f; p.l2 = 22f; p.m1 = -20f; p.m2 = -30f
            p.a1 = 70f; p.a2 = 60f; p.b1 = -60f; p.b2 = -50f
        }
    }

    /**
     * Real physics: a Verlet ragdoll. Every joint is a point with momentum; the limbs are rigid sticks.
     * He can be dangled by the neck, thrown, tumble, bounce off the floor and walls, get hurt, and get back up.
     */
    private inner class Ragdoll(pinned: Boolean) : Anim() {
        private val n = 11 // 0 pelvis, 1 neck, 2 head, 3-4 arm A, 5-6 arm B, 7-8 leg A, 9-10 leg B
        private val x = FloatArray(n); private val y = FloatArray(n)
        private val ox = FloatArray(n); private val oy = FloatArray(n)
        private var pin = pinned
        private var pinX = 0f; private var pinY = 0f
        private var phase = 0
        private var rest = 0f
        private var t1 = 0f
        private var stun = 0.55f
        private val la = intArrayOf(0, 1, 1, 3, 1, 5, 0, 7, 0, 9)
        private val lb = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        private val ll = floatArrayOf(TORSO * u, (HEADR + 3f) * u, UARM * u, FARM * u, UARM * u, FARM * u, THIGH * u, SHIN * u, THIGH * u, SHIN * u)

        override val overridesSkeleton: Boolean get() = phase == 0
        override val interruptible: Boolean get() = !pin && phase == 1

        init {
            fun set(i: Int, v: V) { x[i] = v.x; y[i] = v.y; ox[i] = v.x; oy[i] = v.y }
            set(0, sk.pel); set(1, sk.neck); set(2, sk.head); set(3, sk.elA); set(4, sk.haA)
            set(5, sk.elB); set(6, sk.haB); set(7, sk.kA); set(8, sk.fA); set(9, sk.kB); set(10, sk.fB)
            pinX = x[1]; pinY = y[1]
        }

        fun pinTo(tx: Float, ty: Float) { pinX = tx; pinY = ty }

        /** Let go: whatever speed the hand had becomes the throw. */
        fun release() {
            if (!pin) return
            pin = false
            for (i in 0 until n) { ox[i] = x[i] - (x[i] - ox[i]) * 1.25f; oy[i] = y[i] - (y[i] - oy[i]) * 1.25f }
        }

        override fun update(dt: Float) { if (phase == 0) physics(dt) else { t1 += dt; if (t1 > stun + 0.95f) done = true } }

        private fun physics(dt: Float) {
            val subs = 3
            val h = dt / subs
            val g = 2200f * d
            var impact = 0f
            repeat(subs) {
                for (i in 0 until n) {
                    val vx = (x[i] - ox[i]) * 0.998f; val vy = (y[i] - oy[i]) * 0.998f
                    ox[i] = x[i]; oy[i] = y[i]
                    x[i] += vx; y[i] += vy + g * h * h
                }
                repeat(6) {
                    for (k in la.indices) {
                        val a = la[k]; val b = lb[k]
                        val dx = x[b] - x[a]; val dy = y[b] - y[a]
                        val dist = max(0.0001f, hypot(dx, dy))
                        val diff = (dist - ll[k]) / dist * 0.5f
                        x[a] += dx * diff; y[a] += dy * diff; x[b] -= dx * diff; y[b] -= dy * diff
                    }
                    // keep the head from folding into the pelvis
                    val hx = x[2] - x[0]; val hy = y[2] - y[0]
                    val hd = max(0.0001f, hypot(hx, hy)); val minD = (TORSO + 12f) * u * 0.8f
                    if (hd < minD) { val df = (hd - minD) / hd * 0.5f; x[0] += hx * df; y[0] += hy * df; x[2] -= hx * df; y[2] -= hy * df }
                    if (pin) { x[1] += (pinX - x[1]) * 0.6f; y[1] += (pinY - y[1]) * 0.6f }
                    for (i in 0 until n) impact = max(impact, collide(i, h))
                }
            }
            if (!pin) {
                if (impact > 450f * d && time - lastHurt > 0.4f) hurt(if (impact > 1100f * d) 2 else 1)
                var e = 0f
                for (i in 0 until n) e += hypot(x[i] - ox[i], y[i] - oy[i])
                val onGround = y[0] > groundY - 30f * u
                if (e / n < 0.35f * d && onGround) rest += dt else rest = 0f
                if (rest > 0.45f || t > 6f) toGetUp()
            }
        }

        private fun collide(i: Int, h: Float): Float {
            var imp = 0f
            val m = 4f * d
            if (y[i] > groundY) { val v = y[i] - oy[i]; imp = max(imp, v / h); y[i] = groundY; oy[i] = y[i] + v * 0.3f; ox[i] = x[i] - (x[i] - ox[i]) * 0.75f }
            if (y[i] < m) { val v = y[i] - oy[i]; imp = max(imp, -v / h); y[i] = m; oy[i] = y[i] + v * 0.3f }
            if (x[i] < m) { val v = x[i] - ox[i]; imp = max(imp, -v / h); x[i] = m; ox[i] = x[i] + v * 0.4f }
            if (x[i] > W - m) { val v = x[i] - ox[i]; imp = max(imp, v / h); x[i] = W - m; ox[i] = x[i] + v * 0.4f }
            return imp
        }

        private fun toGetUp() {
            facing = if (x[2] >= x[0]) 1 else -1
            px = x[0].coerceIn(24f * d, W - 24f * d)
            stun = if (time - lastHurt < 4f && lastHurtLevel == 2) 1.6f else 0.55f
            phase = 1; t1 = 0f
        }

        fun writeTo(s: Sk) {
            s.pel.set(x[0], y[0]); s.neck.set(x[1], y[1]); s.head.set(x[2], y[2])
            s.elA.set(x[3], y[3]); s.haA.set(x[4], y[4]); s.elB.set(x[5], y[5]); s.haB.set(x[6], y[6])
            s.kA.set(x[7], y[7]); s.fA.set(x[8], y[8]); s.kB.set(x[9], y[9]); s.fB.set(x[10], y[10])
            val dx = x[0] - x[1]; val dy = y[0] - y[1]; val l = max(0.001f, hypot(dx, dy))
            s.sh.set(x[1] + dx / l * 3f * u, y[1] + dy / l * 3f * u)
        }

        override fun pose(p: Pose) {
            // lying down (also the target while flying, so the pose blends in)
            p.lean = 88f; p.l1 = -88f; p.l2 = -90f; p.m1 = -84f; p.m2 = -88f
            p.a1 = -80f; p.a2 = -85f; p.b1 = 70f; p.b2 = 80f; p.tilt = 0f
            if (phase == 1) {
                val a = t1 - stun
                if (t1 < stun) p.tilt = 12f * sin(t1 * 9f)
                else if (a < 0.4f) { p.lean = 55f; p.a1 = 20f; p.a2 = 8f; p.b1 = 10f; p.b2 = 0f; p.l1 = -50f; p.l2 = -80f; p.m1 = -40f; p.m2 = -75f }
                else { p.lean = 24f; p.l1 = 60f; p.l2 = -20f; p.m1 = 50f; p.m2 = -15f; p.a1 = 40f; p.a2 = 20f; p.b1 = -20f; p.b2 = -10f }
            }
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

    // ───────── play animations (big poses, anticipation, follow-through) ─────────

    private inner class Flip(val forward: Boolean) : Anim() {
        private val crouchT = 0.3f
        private val airT = 0.8f
        private var launched = false
        private var landed = false
        private var dir = 1
        init { dir = if (px < W / 2f) 1 else -1; facing = if (forward) dir else -dir }
        override val stiff: Float get() = 2.2f
        override val interruptible: Boolean get() = t < crouchT || t > crouchT + airT
        override fun update(dt: Float) {
            when {
                t < crouchT -> { air = 0f; spin = 0f }
                t < crouchT + airT -> {
                    if (!launched) { launched = true; puff(px, groundY) }
                    val s = (t - crouchT) / airT
                    air = 66f * u * 4f * s * (1f - s)
                    spin = (if (forward) 360f else -360f) * ease(s)
                    px = (px + dir * 84f * u / airT * dt).coerceIn(24f * d, W - 24f * d)
                }
                else -> {
                    air = 0f; spin = 0f
                    if (!landed) { landed = true; puff(px, groundY) }
                    if (t > crouchT + airT + 0.55f) done = true
                }
            }
        }
        override fun pose(p: Pose) {
            val s = (t - crouchT) / airT
            when {
                t < crouchT -> { p.lean = 20f; p.l1 = 62f; p.l2 = -14f; p.m1 = 55f; p.m2 = -12f; p.a1 = -70f; p.a2 = -55f; p.b1 = -70f; p.b2 = -55f }
                t < crouchT + airT -> when {
                    s < 0.2f -> { p.lean = -4f; p.l1 = 10f; p.l2 = 5f; p.m1 = 5f; p.m2 = 0f; p.a1 = 150f; p.a2 = 160f; p.b1 = 150f; p.b2 = 160f }
                    s < 0.8f -> { p.lean = 28f; p.l1 = 105f; p.l2 = -25f; p.m1 = 100f; p.m2 = -30f; p.a1 = 85f; p.a2 = 105f; p.b1 = 80f; p.b2 = 100f }
                    else -> { p.lean = 0f; p.l1 = 22f; p.l2 = 8f; p.m1 = -18f; p.m2 = -10f; p.a1 = 120f; p.a2 = 130f; p.b1 = -110f; p.b2 = -120f }
                }
                t < crouchT + airT + 0.2f -> { p.lean = 22f; p.l1 = 65f; p.l2 = -15f; p.m1 = 58f; p.m2 = -12f; p.a1 = 40f; p.a2 = 30f; p.b1 = 30f; p.b2 = 20f }
                else -> { p.a1 = 150f; p.a2 = 160f; p.b1 = 150f; p.b2 = 160f }  // ta-da!
            }
        }
    }

    private inner class Cartwheel : Anim() {
        private var dir = 1
        init { dir = if (px < W / 2f) 1 else -1; facing = dir }
        override val stiff: Float get() = 2.2f
        override val interruptible: Boolean get() = t < 0.25f || t > 1.45f
        override fun update(dt: Float) {
            when {
                t < 0.25f -> { spin = 0f; air = 0f }
                t < 1.45f -> {
                    val s = (t - 0.25f) / 1.2f
                    spin = 360f * ease(s); air = 10f * u * sin(s * PIF)
                    px = (px + dir * 150f * u / 1.2f * dt).coerceIn(24f * d, W - 24f * d)
                }
                else -> { spin = 0f; air = 0f; if (t > 1.9f) done = true }
            }
        }
        override fun pose(p: Pose) {
            when {
                t < 0.25f -> { p.lean = 14f; p.l1 = 50f; p.l2 = -10f; p.m1 = 44f; p.m2 = -8f; p.a1 = 170f; p.a2 = 175f; p.b1 = 170f; p.b2 = 175f }
                t < 1.45f -> { p.a1 = 150f; p.a2 = 150f; p.b1 = -150f; p.b2 = -150f; p.l1 = 38f; p.l2 = 38f; p.m1 = -38f; p.m2 = -38f }
                else -> { p.a1 = 160f; p.a2 = 168f; p.b1 = 160f; p.b2 = 168f; p.lean = -4f }
            }
        }
    }

    private inner class Kick : Anim() {
        private var hit = false
        override val stiff: Float get() = 2f
        override fun update(dt: Float) {
            air = if (t in 0.4f..0.75f) 3f * u else 0f
            if (!hit && t >= 0.42f) {
                hit = true
                pts.add(Pt(sk.fA.x, sk.fA.y, 0f, 0f, .3f, .3f, 0xFFFFFFFF.toInt(), 2)); ripple(sk.fA.x, sk.fA.y)
            }
            if (t > 1.5f) done = true
        }
        override fun pose(p: Pose) {
            when {
                t < 0.4f -> { p.lean = 12f; p.l1 = 75f; p.l2 = -35f; p.m1 = -8f; p.m2 = -8f; p.a1 = 70f; p.a2 = 115f; p.b1 = 35f; p.b2 = 100f }
                t < 0.85f -> { p.lean = -24f; p.l1 = 102f; p.l2 = 100f; p.m1 = -8f; p.m2 = -8f; p.a1 = -60f; p.a2 = -45f; p.b1 = -100f; p.b2 = -80f; p.tilt = 8f }
                else -> { p.lean = 6f; p.l1 = 25f; p.l2 = 5f; p.m1 = -30f; p.m2 = -35f; p.a1 = 65f; p.a2 = 110f; p.b1 = 30f; p.b2 = 95f }
            }
        }
    }

    private inner class Boxing : Anim() {
        private var lastA = false
        private var lastB = false
        override val stiff: Float get() = 2.2f
        override fun update(dt: Float) {
            val ph = sin(t * 6.4f)
            air = 1.8f * u * abs(ph)
            val a = ph > 0.93f; val b = ph < -0.93f
            if (a && !lastA) ripple(sk.haA.x, sk.haA.y)
            if (b && !lastB) ripple(sk.haB.x, sk.haB.y)
            lastA = a; lastB = b
            if (t > 4.4f) done = true
        }
        override fun pose(p: Pose) {
            val ph = sin(t * 6.4f)
            val ea = max(0f, ph); val eb = max(0f, -ph)
            p.lean = 8f + 5f * ph; p.tilt = -4f
            p.a1 = 40f + 52f * ea; p.a2 = 130f - 38f * ea
            p.b1 = 40f + 52f * eb; p.b2 = 130f - 38f * eb
            p.l1 = 28f + 6f * ph; p.l2 = 8f; p.m1 = -30f - 6f * ph; p.m2 = -42f
        }
    }

    private inner class SwordPlay : Anim() {
        private val trail = ArrayList<FloatArray>()
        override val stiff: Float get() = 2.4f
        private fun tip(): FloatArray {
            val a = rad(cur.a2)
            return floatArrayOf(sk.haA.x + sin(a) * facing * 26f * u, sk.haA.y + cos(a) * 26f * u)
        }
        override fun update(dt: Float) {
            if (t > 5.2f) { done = true; return }
            val tp = tip()
            trail.add(floatArrayOf(tp[0], tp[1], t))
            trail.removeAll { t - it[2] > 0.22f }
            val c = ((t - 0.5f) % 1.15f) / 1.15f
            air = if (t > 0.5f && c in 0.38f..0.6f) 2.5f * u else 0f
        }
        override fun pose(p: Pose) {
            if (t < 0.5f) { val s = ease(t / 0.5f); p.a1 = 110f * s; p.a2 = 130f * s; p.lean = 4f; return }
            val c = ((t - 0.5f) % 1.15f) / 1.15f
            when {
                c < 0.38f -> { val s = ease(c / 0.38f); p.a1 = 110f + 55f * s; p.a2 = 150f + 25f * s; p.lean = -6f * s; p.l1 = 8f; p.m1 = -8f }
                c < 0.52f -> {
                    val s = easeIn((c - 0.38f) / 0.14f)
                    p.a1 = 165f - 140f * s; p.a2 = 175f - 125f * s; p.lean = -6f + 22f * s
                    p.l1 = 40f * s; p.l2 = 14f * s; p.m1 = -35f * s; p.m2 = -45f * s
                }
                else -> {
                    val s = ease((c - 0.52f) / 0.48f)
                    p.a1 = 25f + 85f * s; p.a2 = 50f + 80f * s; p.lean = 16f - 12f * s
                    p.l1 = 40f - 32f * s; p.l2 = 14f - 10f * s; p.m1 = -35f + 27f * s; p.m2 = -45f + 40f * s
                }
            }
        }
        override fun drawFront(c: Canvas) {
            for (i in 1 until trail.size) {
                val a = trail[i]; val b = trail[i - 1]
                val age = (t - a[2]) / 0.22f
                strokeP.color = 0xFF4DD0E1.toInt(); strokeP.alpha = (200 * (1f - age)).toInt().coerceIn(0, 255); strokeP.strokeWidth = 6f * u
                c.drawLine(b[0], b[1], a[0], a[1], strokeP)
            }
            strokeP.alpha = 255
            drawSword(c, sk.haA.x, sk.haA.y, cur.a2)
        }
    }

    private inner class MineBlock : Anim() {
        private var hits = 0
        private var lastC = 0f
        private var broke = false
        private var tBreak = 0f
        override val stiff: Float get() = 2.2f
        private fun bx() = px + facing * 36f * u
        override fun update(dt: Float) {
            if (broke) { if (t - tBreak > 2f) done = true; return }
            val c = (t % 0.9f) / 0.9f
            if (c >= 0.62f && lastC < 0.62f && t > 0.5f) {
                hits++
                val x = bx()
                repeat(7) {
                    pts.add(Pt(x, groundY - 10f * u, (rnd.nextFloat() - .5f) * 260f * d, -rnd.nextFloat() * 320f * d, .8f, .8f,
                        if (rnd.nextBoolean()) 0xFF9E9E9E.toInt() else 0xFF616161.toInt(), 0))
                }
                if (hits >= 4) { broke = true; tBreak = t; bubble("Diamonds!", 1.8f) }
            }
            lastC = c
        }
        override fun pose(p: Pose) {
            if (broke) { p.a1 = 160f; p.a2 = 170f; p.b1 = 160f; p.b2 = 170f; p.lean = -4f; return }
            val c = (t % 0.9f) / 0.9f
            p.l1 = 26f; p.l2 = 8f; p.m1 = -26f; p.m2 = -34f
            when {
                c < 0.5f -> { val s = ease(c / 0.5f); p.a1 = 70f + 90f * s; p.a2 = 90f + 80f * s; p.lean = 10f - 14f * s }
                c < 0.64f -> { val s = easeIn((c - 0.5f) / 0.14f); p.a1 = 160f - 100f * s; p.a2 = 170f - 100f * s; p.lean = -4f + 26f * s }
                else -> { val s = ease((c - 0.64f) / 0.36f); p.a1 = 60f + 10f * s; p.a2 = 70f + 20f * s; p.lean = 22f - 12f * s }
            }
        }
        override fun drawFront(c: Canvas) {
            val x = bx(); val sz = 14f * u
            if (!broke) {
                fillP.color = 0xFF8D8D8D.toInt(); c.drawRect(x - sz / 2, groundY - sz, x + sz / 2, groundY, fillP)
                fillP.color = 0xFF6E6E6E.toInt()
                c.drawRect(x - sz / 2, groundY - sz, x - sz / 4, groundY - sz * 0.7f, fillP)
                c.drawRect(x + sz / 6, groundY - sz * 0.45f, x + sz / 2, groundY - sz * 0.2f, fillP)
                fillP.color = 0xFF4DD0E1.toInt()
                c.drawRect(x - sz * 0.3f, groundY - sz * 0.55f, x - sz * 0.1f, groundY - sz * 0.35f, fillP)
                c.drawRect(x + sz * 0.1f, groundY - sz * 0.85f, x + sz * 0.3f, groundY - sz * 0.65f, fillP)
                strokeP.color = 0xFF3A3A3A.toInt(); strokeP.strokeWidth = 1.4f * u
                for (i in 0 until hits) c.drawLine(x - sz / 2 + i * 3f * u, groundY - sz, x + sz / 2 - i * 2f * u, groundY - sz * (0.2f + 0.2f * i), strokeP)
                drawPickaxe(c, sk.haA.x, sk.haA.y, cur.a2)
            } else {
                val k = ease((t - tBreak) / 1.2f)
                val dy = groundY - 12f * u - 34f * u * k + 2f * u * sin(t * 6f)
                val path = android.graphics.Path().apply { moveTo(x, dy - 7f * u); lineTo(x + 5f * u, dy); lineTo(x, dy + 7f * u); lineTo(x - 5f * u, dy); close() }
                fillP.color = 0xFF4DD0E1.toInt(); c.drawPath(path, fillP)
                fillP.color = 0xFFE0F7FA.toInt(); c.drawCircle(x - 1.5f * u, dy - 2f * u, 1.4f * u, fillP)
            }
        }
    }

    private inner class Pushups : Anim() {
        private var n = 0
        private var lastS = 0f
        override fun update(dt: Float) {
            val s = 0.5f - 0.5f * cos(t * 6.2f)
            if (s < 0.1f && lastS >= 0.1f && t > 0.8f) { n++; bubble("$n", 0.8f, true) }
            lastS = s
            if (t > 6.5f) done = true
        }
        override fun pose(p: Pose) {
            val s = 0.5f - 0.5f * cos(t * 6.2f)
            val k = if (t < 0.5f) ease(t / 0.5f) else 1f
            val dn = if (t < 0.5f) 0f else s
            p.lean = 78f * k; p.tilt = -12f
            p.l1 = -(66f + 12f * dn); p.l2 = p.l1 - 2f; p.m1 = p.l1 - 4f; p.m2 = p.l1 - 6f
            aimArm(p, sk.sh.x + facing * 4f * u, groundY)
            p.b1 = p.a1; p.b2 = p.a2
        }
    }

    private inner class Juggle : Anim() {
        private val cols = intArrayOf(0xFFE53935.toInt(), 0xFFFFC107.toInt(), 0xFF4FC3F7.toInt())
        override fun update(dt: Float) { if (t > 6f) done = true }
        override fun pose(p: Pose) {
            val w = sin(t * 5.7f)
            p.lean = -2f; p.tilt = -8f
            p.a1 = 55f + 14f * w; p.a2 = 100f + 20f * w; p.b1 = 55f - 14f * w; p.b2 = 100f - 20f * w
        }
        override fun drawFront(c: Canvas) {
            val cx = (sk.haA.x + sk.haB.x) / 2f; val hy = (sk.haA.y + sk.haB.y) / 2f
            val period = 1.15f
            for (i in 0 until 3) {
                val uu = t / period + i / 3f
                val k = uu.toInt(); val s = uu - k
                val fromLeft = k % 2 == 0
                val x0 = cx + (if (fromLeft) -12f else 12f) * u; val x1 = cx + (if (fromLeft) 12f else -12f) * u
                val x = x0 + (x1 - x0) * s
                val y = hy - 4f * u - 46f * u * 4f * s * (1f - s)
                fillP.color = cols[i]; c.drawCircle(x, y, 4.2f * u, fillP)
            }
        }
    }

    private inner class Handstand : Anim() {
        override val spinGround: Boolean get() = true
        override val interruptible: Boolean get() = t < 0.1f || t > 3.4f
        override fun update(dt: Float) {
            val up = ease(t / 0.55f); val down = ease((3.9f - t) / 0.55f)
            spin = 180f * min(up, down) + (if (t in 0.6f..3.3f) 5f * sin(t * 3.2f) else 0f)
            if (t > 3.9f) { done = true; spin = 0f }
        }
        override fun pose(p: Pose) {
            if (t in 0.2f..3.7f) {
                p.a1 = 175f; p.a2 = 178f; p.b1 = 175f; p.b2 = 178f
                p.l1 = 8f * sin(t * 4f); p.l2 = p.l1 + 6f; p.m1 = -8f * sin(t * 4f + 1f); p.m2 = p.m1 - 6f
            } else { p.a1 = 150f; p.a2 = 160f; p.b1 = 150f; p.b2 = 160f }
        }
    }

    /** A pose he holds until you pick "Default" (double-tap him). */
    private inner class PoseHold(val name: String) : Anim() {
        private var announced = false
        override val stiff: Float get() = 1.2f
        override val interruptible: Boolean get() = taskMode
        override fun update(dt: Float) {
            if (!announced) {
                announced = true
                when (name) {
                    "dramatic" -> bubble("To infinity!", 2f)
                    "hero" -> bubble("Never fear!", 2f)
                    "karate" -> bubble("Hiyah!", 1.5f)
                    "flex" -> bubble("Gains.", 1.6f)
                    "salute" -> bubble("Reporting for duty!", 2f)
                    "dab" -> bubble("*dab*", 1.4f)
                }
            }
            air = if (name == "karate") 1.5f * u * abs(sin(t * 6f)) else 0f
        }
        override fun pose(p: Pose) {
            val s2 = sin(t * 2f)
            when (name) {
                "hero" -> { p.lean = -5f; p.tilt = -8f; p.a1 = 45f; p.a2 = -15f; p.b1 = -45f; p.b2 = 15f; p.l1 = 22f; p.l2 = 22f; p.m1 = -22f; p.m2 = -22f }
                "karate" -> { p.lean = 8f; p.tilt = 5f; p.a1 = 70f; p.a2 = 125f; p.b1 = 40f; p.b2 = 100f; p.l1 = 38f; p.l2 = 8f; p.m1 = -42f; p.m2 = -62f }
                "flex" -> { p.lean = -3f; p.tilt = -6f; p.a1 = 95f; p.a2 = 172f; p.b1 = -95f; p.b2 = -172f; p.l1 = 20f; p.l2 = 20f; p.m1 = -20f; p.m2 = -20f }
                "salute" -> { p.lean = -3f; p.tilt = -3f; p.a1 = 135f; p.a2 = 240f; p.b1 = -5f; p.b2 = 0f }
                "dramatic" -> { p.lean = -10f; p.tilt = -14f; p.a1 = 148f; p.a2 = 152f; p.b1 = -50f; p.b2 = -30f; p.l1 = 18f; p.l2 = 10f; p.m1 = -18f; p.m2 = -24f }
                "dab" -> { p.lean = 12f; p.tilt = 32f; p.a1 = 140f; p.a2 = 142f; p.b1 = 70f; p.b2 = -110f; p.l1 = 10f; p.m1 = -10f }
                "think" -> { p.a1 = 35f; p.a2 = 160f; p.tilt = 12f + 3f * s2; p.lean = 2f; p.b1 = -10f }
                "sit" -> { p.l1 = 85f; p.l2 = 88f; p.m1 = 78f; p.m2 = 84f; p.lean = 4f + 2f * s2; p.a1 = 25f; p.a2 = 45f; p.b1 = -10f; p.b2 = 10f }
                "lie" -> { p.lean = 88f; p.l1 = -88f; p.l2 = -90f; p.m1 = -84f; p.m2 = -88f; p.a1 = -80f; p.a2 = -85f; p.b1 = 70f; p.b2 = 80f }
                else -> { p.lean = 1.5f * s2 }
            }
        }
        override fun drawBack(c: Canvas) {
            if (name != "hero") return
            val w = 4f * u * sin(t * 5f)
            val path = android.graphics.Path().apply {
                moveTo(sk.neck.x, sk.neck.y)
                lineTo(sk.neck.x - facing * (24f * u + w), sk.neck.y + 8f * u + w)
                lineTo(sk.neck.x - facing * (32f * u + w), sk.neck.y + 38f * u)
                lineTo(sk.neck.x - facing * 4f * u, sk.neck.y + 30f * u)
                close()
            }
            fillP.color = 0xFFE53935.toInt(); c.drawPath(path, fillP)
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
        if (time < dizzyUntil) {
            fillP.color = 0xFFFFD54F.toInt()
            for (i in 0 until 3) {
                val ang = time * 6f + i * 2.094f
                c.drawCircle(sk.head.x + cos(ang) * 16f * u, sk.head.y - HEADR * u - 4f * u + sin(ang) * 4f * u, 2.8f * u, fillP)
            }
        }
        if (time < bandageUntil) {
            c.save(); c.rotate(-35f, sk.head.x, sk.head.y)
            fillP.color = 0xFFF3C892.toInt()
            c.drawRoundRect(RectF(sk.head.x - 9f * u, sk.head.y - 3f * u, sk.head.x + 9f * u, sk.head.y + 3f * u), 2f * u, 2f * u, fillP)
            fillP.color = 0xFFD9A066.toInt()
            c.drawRect(sk.head.x - 2f * u, sk.head.y - 1.5f * u, sk.head.x + 2f * u, sk.head.y + 1.5f * u, fillP)
            c.restore()
        }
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

    private fun drawSword(c: Canvas, hx: Float, hy: Float, ang: Float) {
        val a = rad(ang)
        val dx = sin(a) * facing; val dy = cos(a)
        val cap = strokeP.strokeCap
        strokeP.strokeCap = Paint.Cap.SQUARE
        strokeP.color = 0xFF6D4C41.toInt(); strokeP.strokeWidth = 3.4f * u
        c.drawLine(hx - dx * 6f * u, hy - dy * 6f * u, hx + dx * 1f * u, hy + dy * 1f * u, strokeP)
        strokeP.color = 0xFF455A64.toInt(); strokeP.strokeWidth = 2.6f * u
        c.drawLine(hx + dx * 2f * u - dy * 5f * u, hy + dy * 2f * u + dx * 5f * u, hx + dx * 2f * u + dy * 5f * u, hy + dy * 2f * u - dx * 5f * u, strokeP)
        strokeP.color = 0xFF4DD0E1.toInt(); strokeP.strokeWidth = 4.8f * u
        c.drawLine(hx + dx * 4f * u, hy + dy * 4f * u, hx + dx * 26f * u, hy + dy * 26f * u, strokeP)
        strokeP.color = 0xFFE0F7FA.toInt(); strokeP.strokeWidth = 1.6f * u
        c.drawLine(hx + dx * 5f * u, hy + dy * 5f * u, hx + dx * 24f * u, hy + dy * 24f * u, strokeP)
        strokeP.strokeCap = cap
    }

    private fun drawPickaxe(c: Canvas, hx: Float, hy: Float, ang: Float) {
        val a = rad(ang)
        val dx = sin(a) * facing; val dy = cos(a)
        val cap = strokeP.strokeCap
        strokeP.strokeCap = Paint.Cap.SQUARE
        strokeP.color = 0xFF6D4C41.toInt(); strokeP.strokeWidth = 3.2f * u
        c.drawLine(hx - dx * 4f * u, hy - dy * 4f * u, hx + dx * 22f * u, hy + dy * 22f * u, strokeP)
        strokeP.color = 0xFFB0BEC5.toInt(); strokeP.strokeWidth = 4f * u
        val ex = hx + dx * 22f * u; val ey = hy + dy * 22f * u
        c.drawLine(ex - dy * 9f * u, ey + dx * 9f * u, ex + dy * 9f * u, ey - dx * 9f * u, strokeP)
        strokeP.strokeCap = cap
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

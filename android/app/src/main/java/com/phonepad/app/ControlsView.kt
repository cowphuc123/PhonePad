package com.phonepad.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Vẽ bố cục và xử lý cảm ứng đa điểm. Logic giống static/index.html:
 * nút giữ / bật-tắt, joystick 8 hướng (4 phím), joystick analog, D-pad.
 */
@SuppressLint("ViewConstructor")
class ControlsView(ctx: Context) : View(ctx) {

    /** Kết nối hiện tại (tạo lại mỗi lần app quay lại màn hình). */
    var input: InputLink? = null

    var profile: Profile? = null
        set(v) { releaseAll(); field = v; crosses.clear(); invalidate() }
    /** true khi có hình máy tính phía sau: nút trong hơn để nhìn rõ hình. */
    var overVideo = false
        set(v) { field = v; invalidate() }
    var vibrate = true

    init { Labels.localize(ctx) }

    private val vib = ctx.getSystemService(Vibrator::class.java)
    private val dp = resources.displayMetrics.density

    private class Touch(val c: Control) {
        var dirs: Set<Char> = emptySet()
        var kx = 0f
        var ky = 0f
    }

    private val touches = HashMap<Int, Touch>()      // pointerId -> ngón tay đang giữ
    private val toggled = HashSet<String>()          // id nút bật/tắt đang bật

    // ---------- hình học ----------
    private fun unit() = min(width, height).toFloat()
    private fun sizePx(c: Control) = c.s / 100f * unit()
    private fun cx(c: Control) = c.x / 100f * width
    private fun cy(c: Control) = c.y / 100f * height

    private fun bounds(c: Control, out: RectF): RectF {
        val s = sizePx(c)
        var w = s
        var h = s
        if (c.type == "button" && c.shape == "wide") { w = s * 1.7f; h = s * 0.72f }
        out.set(cx(c) - w / 2, cy(c) - h / 2, cx(c) + w / 2, cy(c) + h / 2)
        return out
    }

    private val tmp = RectF()
    private fun hit(x: Float, y: Float): Control? {
        val cs = profile?.controls ?: return null
        // duyệt ngược: nút vẽ sau nằm trên
        for (i in cs.indices.reversed()) {
            val c = cs[i]
            bounds(c, tmp)
            val slack = 0.08f * tmp.width()
            tmp.inset(-slack, -slack)
            if (!tmp.contains(x, y)) continue
            if (c.type == "button" && c.shape != "circle") return c
            val r = tmp.width() / 2
            if (hypot(x - tmp.centerX(), y - tmp.centerY()) <= r * if (c.type == "dpad") 1.42f else 1f) return c
        }
        return null
    }

    // ---------- cảm ứng ----------
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e) // nhận MOVE ngay, không chờ vsync
                val i = e.actionIndex
                val c = hit(e.getX(i), e.getY(i)) ?: return true
                start(e.getPointerId(i), c, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val t = touches[e.getPointerId(i)] ?: continue
                    if (t.c.type != "button") move(t, e.getX(i), e.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> end(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    private fun start(pid: Int, c: Control, x: Float, y: Float) {
        if (c.type == "button") {
            if (c.toggle) {
                if (toggled.remove(c.id)) input?.release(c.act) else { toggled.add(c.id); input?.press(c.act) }
            } else {
                touches[pid] = Touch(c)
                input?.press(c.act)
            }
            buzz()
            invalidate()
            return
        }
        val t = Touch(c)
        touches[pid] = t
        move(t, x, y)
    }

    private fun move(t: Touch, x: Float, y: Float) {
        val c = t.c
        val rad = sizePx(c) / 2
        var dx = (x - cx(c)) / rad
        var dy = (y - cy(c)) / rad
        val m = hypot(dx, dy)
        if (m > 1f) { dx /= m; dy /= m }
        t.kx = dx; t.ky = dy
        if (c.type == "stick" && c.analog.isNotEmpty()) {
            input?.setAxis(c.analog, dx, dy)
            invalidate()
            return
        }
        val now = dirSet(dx, dy, if (c.type == "dpad") 0.2f else 0.3f)
        if (now != t.dirs) {
            for (k in t.dirs) if (k !in now) input?.release(c.dirs[k].orEmpty())
            var added = false
            for (k in now) if (k !in t.dirs) { input?.press(c.dirs[k].orEmpty()); added = true }
            if (added) buzz()
            t.dirs = now
        }
        invalidate()
    }

    private fun end(pid: Int) {
        val t = touches.remove(pid) ?: return
        val c = t.c
        when {
            c.type == "button" -> input?.release(c.act)
            c.analog.isNotEmpty() -> input?.setAxis(c.analog, 0f, 0f)
            else -> for (k in t.dirs) input?.release(c.dirs[k].orEmpty())
        }
        invalidate()
    }

    fun releaseAll() {
        touches.clear()
        toggled.clear()
        input?.clearAll()
        invalidate()
    }

    /** 8 hướng, mỗi hướng 45°: sin(22,5°) ≈ 0,383. */
    private fun dirSet(dx: Float, dy: Float, dead: Float): Set<Char> {
        val m = hypot(dx, dy)
        if (m < dead) return emptySet()
        val nx = dx / m
        val ny = dy / m
        val s = HashSet<Char>(2)
        if (nx > 0.383f) s.add('r')
        if (nx < -0.383f) s.add('l')
        if (ny > 0.383f) s.add('d')
        if (ny < -0.383f) s.add('u')
        return s
    }

    private fun buzz() {
        if (vibrate) vib?.vibrate(VibrationEffect.createOneShot(8, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    // ---------- vẽ ----------
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    /** A B X Y có màu như tay cầm Xbox, các nút khác màu trung tính. */
    private val face = mapOf("g:A" to GOOD, "g:B" to 0xFFFF5C5C.toInt(), "g:X" to 0xFF4DA3FF.toInt(), "g:Y" to 0xFFF2C230.toInt())
    private val crosses = HashMap<String, Path>()  // id D-pad -> hình chữ thập, dựng một lần

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { crosses.clear() }

    private fun alpha(color: Int, a: Int) = (color and 0xFFFFFF) or (a shl 24)

    private fun setPaints(on: Boolean, color: Int = 0) {
        stroke.strokeWidth = 2 * dp
        if (on) {
            fill.color = alpha(if (color != 0) color else ACCENT, if (overVideo) 170 else 235)
            stroke.color = if (color != 0) color else ACCENT
        } else {
            fill.color = if (overVideo) Color.argb(90, 14, 16, 22) else 0xFF1C2029.toInt()
            stroke.color = if (color != 0) alpha(color, if (overVideo) 230 else 200)
                else if (overVideo) Color.argb(150, 255, 255, 255) else 0xFF424A5E.toInt()
        }
    }

    /** Vẽ một hình bo góc (rad = nửa cạnh thì thành tròn); đang bấm thì thêm quầng sáng quanh viền. */
    private fun shape(canvas: Canvas, r: RectF, rad: Float, glow: Boolean) {
        canvas.drawRoundRect(r, rad, rad, fill)
        canvas.drawRoundRect(r, rad, rad, stroke)
        if (!glow) return
        val c = stroke.color
        stroke.color = alpha(c, 70)
        stroke.strokeWidth = 6 * dp
        r.inset(-4 * dp, -4 * dp)
        canvas.drawRoundRect(r, rad + 4 * dp, rad + 4 * dp, stroke)
        r.inset(4 * dp, 4 * dp)
        stroke.color = c
        stroke.strokeWidth = 2 * dp
    }

    private fun drawText(canvas: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
        text.textSize = size
        text.color = color
        if (overVideo && color != BG) text.setShadowLayer(3 * dp, 0f, 0f, Color.BLACK) else text.clearShadowLayer()
        canvas.drawText(s, x, y - (text.descent() + text.ascent()) / 2, text)
    }

    override fun onDraw(canvas: Canvas) {
        val p = profile ?: return
        val active = HashMap<String, Touch>()
        for (t in touches.values) active[t.c.id] = t
        for (c in p.controls) {
            val t = active[c.id]
            when (c.type) {
                "button" -> drawButton(canvas, c, t != null || c.id in toggled)
                "stick" -> drawStick(canvas, c, t)
                else -> drawDpad(canvas, c, t)
            }
        }
    }

    private fun drawButton(canvas: Canvas, c: Control, on: Boolean) {
        val r = bounds(c, tmp)
        val s = sizePx(c)
        val color = face[c.act] ?: 0
        setPaints(on, color)
        shape(canvas, r, when (c.shape) { "circle" -> s / 2; "wide" -> s * 0.2f; else -> s * 0.18f }, on)
        val label = c.label.ifEmpty { Labels.of(c.act) }
        var ts = s * if (c.shape == "wide") 0.24f else 0.3f
        if (label.length > 4) ts = s * 0.2f
        drawText(canvas, label, r.centerX(), r.centerY(), ts, if (color == 0) Color.WHITE else if (on) BG else color)
    }

    private fun drawStick(canvas: Canvas, c: Control, t: Touch?) {
        val s = sizePx(c)
        val x = cx(c)
        val y = cy(c)
        setPaints(false)
        canvas.drawCircle(x, y, s / 2, fill)
        canvas.drawCircle(x, y, s / 2, stroke)
        val edge = stroke.color
        stroke.strokeWidth = dp
        stroke.color = alpha(edge, if (overVideo) 60 else 110)
        canvas.drawCircle(x, y, s * 0.31f, stroke)
        val kx = x + (t?.kx ?: 0f) * s / 2 * 0.6f
        val ky = y + (t?.ky ?: 0f) * s / 2 * 0.6f
        setPaints(t != null)
        if (t == null) fill.color = if (overVideo) Color.argb(110, 255, 255, 255) else 0xFF39404F.toInt()
        tmp.set(kx - s * 0.21f, ky - s * 0.21f, kx + s * 0.21f, ky + s * 0.21f)
        shape(canvas, tmp, s * 0.21f, t != null)
        val muted = if (overVideo) 0xE6D0D4E0.toInt() else MUTED
        if (c.analog.isNotEmpty()) {
            drawText(canvas, c.analog, kx, ky, s * 0.11f, if (t != null) Color.WHITE else muted)
            return
        }
        val off = s * 0.39f
        for (k in DIRS) {
            val on = t != null && k in t.dirs
            val dx = when (k) { 'l' -> -off; 'r' -> off; else -> 0f }
            val dy = when (k) { 'u' -> -off; 'd' -> off; else -> 0f }
            drawText(canvas, Labels.of(c.dirs[k].orEmpty()), x + dx, y + dy, s * 0.11f, if (on) Color.WHITE else muted)
        }
    }

    private fun drawDpad(canvas: Canvas, c: Control, t: Touch?) {
        val s = sizePx(c)
        val left = cx(c) - s / 2
        val top = cy(c) - s / 2
        val a = s * 0.34f
        val m = s * 0.33f
        val rad = a * 0.22f
        val cross = crosses.getOrPut(c.id) {
            val v = Path().apply { addRoundRect(RectF(left + m, top, left + m + a, top + s), rad, rad, Path.Direction.CW) }
            Path().apply {
                addRoundRect(RectF(left, top + m, left + s, top + m + a), rad, rad, Path.Direction.CW)
                op(v, Path.Op.UNION)
            }
        }
        setPaints(false)
        canvas.drawPath(cross, fill)
        canvas.drawPath(cross, stroke)
        for (k in DIRS) {
            val x = left + when (k) { 'l' -> 0f; 'r' -> s - a; else -> m }
            val y = top + when (k) { 'u' -> 0f; 'd' -> s - a; else -> m }
            tmp.set(x, y, x + a, y + a)
            if (t != null && k in t.dirs) {
                setPaints(true)
                shape(canvas, tmp, rad, true)
            }
            drawText(canvas, Labels.arrow(c.dirs[k].orEmpty()), tmp.centerX(), tmp.centerY(), s * 0.12f, Color.WHITE)
        }
    }

    private companion object { const val DIRS = "udlr" }
}

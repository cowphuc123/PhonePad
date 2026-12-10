package com.phonepad.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

const val BG = 0xFF111318.toInt()
const val ACCENT = 0xFF3D8BFF.toInt()
const val MUTED = 0xFF9AA1B2.toInt()
const val CARD = 0xFF1B1E26.toInt()
const val CARD2 = 0xFF252A36.toInt()
const val LINE = 0xFF2E3442.toInt()
const val TEXT = 0xFFE8EAF0.toInt()
const val GOOD = 0xFF3DDC84.toInt()
const val BAD = 0xFFFF6B6B.toInt()

fun Context.dp(v: Number): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

/** Nền bo góc. */
fun Context.box(color: Int, radius: Number = 12, stroke: Int = 0) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
    if (stroke != 0) setStroke(dp(1), stroke)
}

/** Nền bo góc, chạm vào thì gợn sáng. */
fun Context.touchBox(color: Int, radius: Number = 12, stroke: Int = 0) =
    RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), box(color, radius, stroke), box(Color.WHITE, radius))

fun Context.text(s: CharSequence, size: Float = 14f, color: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
    text = s
    textSize = size
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Context.tinted(res: Int, color: Int): Drawable = getDrawable(res)!!.mutate().apply { setTint(color) }

fun Context.icon(res: Int, color: Int = TEXT, size: Int = 20) = ImageView(this).apply {
    setImageDrawable(tinted(res, color))
    layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
}

/** Nút chỉ có hình; desc để trình đọc màn hình đọc. */
fun Context.iconButton(res: Int, desc: String, onClick: () -> Unit) = ImageView(this).apply {
    setImageDrawable(tinted(res, TEXT))
    contentDescription = desc
    setPadding(dp(9), dp(9), dp(9), dp(9))
    background = touchBox(Color.TRANSPARENT, 20)
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
}

fun Context.button(s: String, primary: Boolean = false, onClick: () -> Unit) = text(s, 14f, if (primary) Color.WHITE else TEXT, true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(44)
    setPadding(dp(18), 0, dp(18), 0)
    background = touchBox(if (primary) ACCENT else CARD2)
    setOnClickListener { onClick() }
}

fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

/** Thẻ bo góc, xếp dọc. */
fun Context.card() = column().apply {
    background = box(CARD, 16, LINE)
    setPadding(dp(16), dp(14), dp(16), dp(14))
}

fun Activity.goImmersive() {
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
    }
}

fun Intent.putPc(pc: PcInfo): Intent = putExtra("host", pc.host).putExtra("name", pc.name)
    .putExtra("http", pc.http).putExtra("udp", pc.udp).putExtra("pad", pc.pad)
    .putExtra("pc_id", pc.id).putExtra("auth", pc.auth).putExtra("bt", pc.bt)

fun Intent.getPc(): PcInfo = PcInfo(
    getStringExtra("host") ?: "", getStringExtra("name") ?: "", getIntExtra("http", 8765),
    getIntExtra("udp", DEFAULT_UDP_PORT), getBooleanExtra("pad", false),
    getStringExtra("pc_id") ?: "", getBooleanExtra("auth", false), getStringExtra("bt") ?: "",
)

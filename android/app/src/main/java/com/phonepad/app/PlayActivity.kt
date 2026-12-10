package com.phonepad.app

import android.content.Intent
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.TextUtils
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import kotlin.math.min

/** Màn hình chơi: hình máy tính (tuỳ chọn) + các nút điều khiển + thanh nhỏ phía trên. */
class PlayActivity : BaseActivity(), InputLink.Listener, VideoLink.Listener {
    private lateinit var target: PcInfo  // máy tính người chơi chọn (và chọn Wi-Fi hay Bluetooth)
    private lateinit var pc: PcInfo      // địa chỉ để gửi gói: như target, hoặc đường ống Bluetooth (reach)
    private val viaBt get() = target.bt.isNotEmpty()
    private var btKbps = 0               // tốc độ hình qua Bluetooth, tự hạ khi đường truyền không kịp
    private var btSlow = 0
    private var btChangedAt = 0L
    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var controls: ControlsView
    private lateinit var statusPill: TextView
    private lateinit var profilePill: TextView
    private lateinit var videoPill: ImageView
    private lateinit var playerBadge: TextView
    private var link: InputLink? = null
    @Volatile private var sess: PcSession? = null  // phiên đã xác thực với máy tính (Auth.kt); null = đang mở
    @Volatile private var gen = 0        // tăng mỗi lần onStart/onStop: bỏ kết quả của luồng mở phiên cũ
    private var video: VideoLink? = null
    private var videoReq: String? = null
    private var surfaceReady = false
    private var wifiLock: WifiManager.WifiLock? = null
    private var profiles: List<Profile> = emptyList()
    private var rtt = -1f
    @Volatile private var linkOk = true
    private var videoStats = ""
    private var videoW = 0
    private var videoH = 0
    private var player = 0  // số tay cầm Xbox ảo máy tính báo (người chơi 1-4), 0 = chưa có
    private var openedEditorForDefaults = false
    private val prefs by lazy { getSharedPreferences("pp", MODE_PRIVATE) }
    private var videoOn: Boolean
        get() = prefs.getBoolean("video_on", false)
        set(v) = prefs.edit().putBoolean("video_on", v).apply()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = intent.getPc()
        pc = target
        btKbps = (prefs.getFloat("bt_mbps_${target.bt}", 1.2f) * 550).toInt().coerceIn(300, 1500)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (getSystemService(PowerManager::class.java)?.isSustainedPerformanceModeSupported == true) {
            window.setSustainedPerformanceMode(true) // giữ xung CPU ổn định, tránh giật khi máy nóng
        }

        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { surfaceReady = true; startVideo() }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { surfaceReady = false; stopVideo() }
        })
        root.addView(surfaceView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        controls = ControlsView(this).apply { vibrate = prefs.getBoolean("vibrate", true) }
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))

        val bar = row().apply {
            background = box(0xD916191F.toInt(), 20, 0x33FFFFFF)
            setPadding(dp(8), 0, dp(4), 0)
        }
        playerBadge = text("", 13f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = box(ACCENT, 8)
            visibility = View.GONE
        }
        bar.addView(playerBadge, LinearLayout.LayoutParams(dp(24), dp(24)))
        statusPill = text("● …", 12f, MUTED)
        if (viaBt) statusPill.setCompoundDrawablesRelative(
            tinted(R.drawable.ic_bt, ACCENT).apply { setBounds(0, 0, dp(16), dp(16)) }, null, null, null)
        bar.addView(statusPill, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8); rightMargin = dp(4) })
        profilePill = text(getString(R.string.layout), 13f, TEXT, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(4), 0)
            background = touchBox(Color.TRANSPARENT, 20)
            setCompoundDrawablesRelative(null, null, tinted(R.drawable.ic_down, MUTED).apply { setBounds(0, 0, dp(20), dp(20)) }, null)
            setOnClickListener { showMenu() }
        }
        bar.addView(profilePill, LinearLayout.LayoutParams(-2, dp(40)))
        videoPill = iconButton(R.drawable.ic_tv, getString(R.string.picture)) { setVideo(!videoOn) }
        bar.addView(videoPill)
        bar.addView(iconButton(R.drawable.ic_edit, getString(R.string.edit)) { openEditor() })
        bar.addView(iconButton(R.drawable.ic_exit, getString(R.string.leave)) { finish() })
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(6) })
        setContentView(root)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) root.post { fitVideo() }
        }
        applyVideoUi()
    }

    override fun onStart() {
        super.onStart()
        goImmersive()
        if (viaBt) Bt.hold(this, target.bt).eager = true
        connect()
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm?.createWifiLock(mode, "phonepad")?.apply { setReferenceCounted(false); acquire() }
    }

    /** Mở phiên đã ký với máy tính (thử lại mỗi 2 s nếu mất mạng), rồi mới gửi nút / xin hình. Gọi lại khi đang
     *  chơi mà mất kết nối: PhonePad trên máy tính mở lại thì quên phiên cũ, phải xin phiên mới. */
    private fun connect() {
        val g = ++gen
        fun wanted() = g == gen && (sess == null || !linkOk)  // đường truyền tự lành rồi thì thôi
        Thread {
            while (wanted()) {
                try {
                    val p = target.reach(this)
                    val s = Auth.session(this, p)
                    runOnUiThread { if (wanted()) { pc = p; onSession(s) } }
                    return@Thread
                } catch (e: Auth.Unpaired) {
                    runOnUiThread {
                        if (g == gen) {
                            Toast.makeText(this, "${e.message}\n" + getString(R.string.tap_to_pin), Toast.LENGTH_LONG).show()
                            finish()
                        }
                    }
                    return@Thread
                } catch (e: Exception) {
                    runOnUiThread { if (wanted()) { linkOk = false; rtt = -1f; updateStatus() } }
                    Thread.sleep(2000)
                }
            }
        }.start()
    }

    private fun onSession(s: PcSession) {
        stopVideo()  // nối lại giữa chừng: bỏ phiên cũ
        controls.releaseAll()
        link?.stop()
        sess = s
        linkOk = true
        link = InputLink(pc, s, this).also { it.start(); controls.input = it }
        loadLayouts()
        startVideo()
    }

    override fun onStop() {
        super.onStop()
        gen++
        stopVideo()
        sess = null
        controls.releaseAll()
        controls.input = null
        link?.stop()
        link = null
        wifiLock?.release()
        wifiLock = null
        if (viaBt) Bt.release(target.bt)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive() else controls.releaseAll()
    }

    // ---------- bố cục ----------
    private fun loadLayouts() {
        Thread {
            val s = sess ?: return@Thread
            var r: List<Profile>? = null
            for (i in 0 until 5) {  // rớt mạng thoáng qua: thử lại, không thì màn chơi trống trơn
                r = try { Layouts.parse(httpGet(pc, "/api/layouts", s)) } catch (e: Exception) { null }
                if (r != null || sess !== s) break
                Thread.sleep(1500)
            }
            runOnUiThread {
                if (sess === s) when {
                    r == null -> Toast.makeText(this, R.string.layouts_failed, Toast.LENGTH_LONG).show()
                    r.isEmpty() && !openedEditorForDefaults -> {
                        // Máy tính chưa có layouts.json: mở trình sửa, nó sẽ tạo và lưu bố cục mẫu.
                        openedEditorForDefaults = true
                        Toast.makeText(this, R.string.creating, Toast.LENGTH_SHORT).show()
                        openEditor()
                    }
                    else -> {
                        profiles = r
                        val cur = prefs.getString("cur_profile", null)
                        selectProfile(r.firstOrNull { it.id == cur } ?: r.firstOrNull())
                    }
                }
            }
        }.start()
    }

    private fun selectProfile(p: Profile?) {
        controls.profile = p
        profilePill.text = p?.name ?: getString(R.string.no_layout)
        if (p != null) prefs.edit().putString("cur_profile", p.id).apply()
        if (video != null && videoRequest().toString() != videoReq) { stopVideo(); startVideo() } // vùng hình đổi theo hồ sơ
    }

    private fun showMenu() {
        val m = PopupMenu(this, profilePill)
        profiles.forEachIndexed { i, p -> m.menu.add(0, i, i, p.name) }
        val hd = prefs.getBoolean("video_1080", false)
        if (!viaBt) m.menu.add(1, 1001, 1001, if (hd) getString(R.string.quality, "1080p", "720p") else getString(R.string.quality, "720p", "1080p"))
        m.menu.add(1, 1000, 1000, getString(if (controls.vibrate) R.string.vib_off else R.string.vib_on))
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1000 -> {
                    controls.vibrate = !controls.vibrate
                    prefs.edit().putBoolean("vibrate", controls.vibrate).apply()
                }
                1001 -> {
                    prefs.edit().putBoolean("video_1080", !hd).apply()
                    if (video != null) { stopVideo(); startVideo() }
                }
                else -> selectProfile(profiles[it.itemId])
            }
            true
        }
        m.show()
    }

    private fun openEditor() {
        controls.releaseAll()
        startActivity(Intent(this, EditActivity::class.java).putPc(target).putExtra("profile", controls.profile?.id))
    }

    // ---------- hình máy tính ----------
    private fun videoRequest(): JSONObject {
        val crop = controls.profile?.video ?: JSONObject().put("mode", "full")
        if (viaBt) {  // Bluetooth chỉ ~1-2 Mbps: hình nhỏ, 24 khung/giây
            val big = btKbps >= 900
            return JSONObject().put("w", if (big) 854 else 640).put("h", if (big) 480 else 360)
                .put("fps", 24).put("kbps", btKbps).put("crop", crop)
        }
        val hd = prefs.getBoolean("video_1080", false)
        return JSONObject()
            .put("w", if (hd) 1920 else 1280).put("h", if (hd) 1080 else 720)
            .put("fps", 60).put("kbps", if (hd) 18000 else 10000)
            .put("crop", crop)
    }

    private fun setVideo(on: Boolean) {
        videoOn = on
        applyVideoUi()
    }

    private fun applyVideoUi() {
        val on = videoOn
        surfaceView.visibility = if (on) View.VISIBLE else View.GONE // ẩn -> Surface bị huỷ -> tự dừng luồng hình
        root.setBackgroundColor(if (on) Color.BLACK else BG)
        controls.overVideo = on
        videoPill.setImageDrawable(tinted(R.drawable.ic_tv, if (on) ACCENT else MUTED))
        if (!on) { videoStats = ""; updateStatus() }
    }

    private fun startVideo() {
        val s = sess ?: return  // chưa có phiên: onSession gọi lại
        if (!videoOn || !surfaceReady || video != null) return
        btSlow = 0
        btChangedAt = System.currentTimeMillis()
        val req = videoRequest()
        videoReq = req.toString()
        video = try {
            VideoLink(pc, s, surfaceView.holder.surface, req, { link?.clockOffsetUs }, this).also { it.start() }
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.decoder_failed, e.message), Toast.LENGTH_LONG).show()
            null
        }
    }

    private fun stopVideo() {
        video?.stop()
        video = null
    }

    override fun onVideoSize(w: Int, h: Int) = runOnUiThread {
        videoW = w; videoH = h
        fitVideo()
    }

    /** Giữ đúng tỉ lệ khung hình, căn giữa (viền đen hai bên trên điện thoại màn dài). Gọi lại khi màn hình
     *  đổi cỡ: Android 16 không khoá ngang trên máy tính bảng / máy gập, người dùng xoay dọc được. */
    private fun fitVideo() {
        if (videoW <= 0 || root.width <= 0) return
        val s = min(root.width / videoW.toFloat(), root.height / videoH.toFloat())
        surfaceView.layoutParams = FrameLayout.LayoutParams((videoW * s).toInt(), (videoH * s).toInt(), Gravity.CENTER)
    }

    /** Hình qua Bluetooth không kịp (dồn trễ 2 giây liền, hoặc máy tính phải bỏ khung): hạ tốc độ hình.
     *  Mỗi lần hạ, hình đứng ~1 s nên cách nhau ít nhất 6 s. */
    private fun btTooSlow() {
        if (video == null || btKbps <= 250 || System.currentTimeMillis() - btChangedAt < 6000) return
        btKbps = (btKbps * 0.65f).toInt().coerceAtLeast(250)
        stopVideo()
        startVideo()
    }

    override fun onVideoStats(fps: Float, mbps: Float, lossPct: Float, latencyMs: Float) = runOnUiThread {
        if (viaBt) {
            btSlow = if (latencyMs > 350) btSlow + 1 else 0
            if (btSlow >= 2) btTooSlow()
        }
        videoStats = buildString {
            append(" · ${fps.toInt()} fps")
            if (latencyMs >= 0) append(" ${latencyMs.toInt()} ms")
            if (lossPct >= 0.5f) append(" " + getString(R.string.loss, "%.1f".format(lossPct)))
            if (fps < 1f) append(" (" + getString(R.string.wait_video) + ")")
        }
        updateStatus()
    }

    // ---------- trạng thái ----------
    private fun updateStatus() {
        playerBadge.text = player.toString()
        playerBadge.visibility = if (player > 0) View.VISIBLE else View.GONE
        statusPill.text = when {
            !linkOk -> "● " + getString(if (viaBt && sess == null) R.string.st_bt else R.string.st_lost)
            rtt < 0 -> "● …"
            else -> "● ${rtt.toInt()} ms$videoStats"
        }
        profilePill.maxWidth = dp(if (videoStats.isEmpty()) 190 else 100)  // thanh đừng lấn sang nút LB / RB
        statusPill.setTextColor(if (!linkOk) BAD else if (rtt >= 0) GOOD else MUTED)
    }

    // ---- InputLink.Listener (gọi từ luồng mạng) ----
    override fun onRtt(ms: Float) = runOnUiThread {
        rtt = if (rtt < 0) ms else rtt * 0.7f + ms * 0.3f
        updateStatus()
    }

    override fun onLink(ok: Boolean) = runOnUiThread {
        linkOk = ok
        if (!ok) {
            rtt = -1f
            if (sess != null) connect()
        }
        updateStatus()
    }

    override fun onInfo(msg: JSONObject) = runOnUiThread {
        when (msg.optString("t")) {
            "btslow" -> btTooSlow()
            "padfail", "videofail" -> Toast.makeText(this, msg.optString("msg"), Toast.LENGTH_LONG).show()
            "player" -> {  // máy tính nhắc lại mỗi 3 s: chỉ báo khi số đổi
                val n = msg.optInt("n")
                if (n != player) {
                    player = n
                    Toast.makeText(this, getString(R.string.player, n.toString()), Toast.LENGTH_SHORT).show()
                    updateStatus()
                }
            }
        }
    }
}

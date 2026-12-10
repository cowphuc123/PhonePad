package com.phonepad.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Màn hình kết nối: tự tìm máy tính chạy PhonePad (Wi-Fi và Bluetooth), đo hai đường để người chơi chọn;
 *  hoặc nhập IP. */
class MainActivity : BaseActivity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var ipEdit: EditText
    private lateinit var update: TextView
    private lateinit var body: LinearLayout  // hai cột: list | side
    private lateinit var side: LinearLayout
    private lateinit var spinner: ProgressBar
    private var updateInfo: Updater.Info? = null
    @Volatile private var updating = false
    private val prefs by lazy { getSharedPreferences("pp", MODE_PRIVATE) }
    @Volatile private var scan = 0  // số lượt dò đang chạy, 0 = dừng; đổi số thì luồng cũ tự thoát
    private var scanSeq = 0
    private var autoTried = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoTried = savedInstanceState != null
        val col = column().apply {
            setPadding(dp(24), dp(16), dp(24), dp(20))
            isFocusableInTouchMode = true  // ô IP không tự nhận con trỏ lúc mở app
        }

        // đầu trang: tên app, đang tìm hay đã thấy máy tính, hướng dẫn, ngôn ngữ
        val head = row()
        head.addView(icon(R.drawable.ic_pad, ACCENT, 30))
        head.addView(text("PhonePad", 24f, TEXT, true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        spinner = ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(MUTED) }
        head.addView(spinner,
            LinearLayout.LayoutParams(dp(15), dp(15)).apply { leftMargin = dp(16) })
        status = text(getString(R.string.searching), 14f, MUTED)
        head.addView(status, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        head.addView(iconButton(R.drawable.ic_help, getString(R.string.help_title)) { showHelp() })
        head.addView(iconButton(R.drawable.ic_globe, getString(R.string.language)) { Lang.choose(this) })
        col.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        update = button("", primary = true) { startUpdate() }.apply {
            visibility = View.GONE
            setCompoundDrawablesRelative(tinted(R.drawable.ic_download, Color.WHITE).apply { setBounds(0, 0, dp(20), dp(20)) }, null, null, null)
            setPadding(dp(18), 0, dp(18), 0)
        }
        col.addView(update, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // hai cột: các máy tính tìm thấy | nhập IP
        body = LinearLayout(this)
        list = column()
        side = card()
        side.addView(row().apply {
            addView(icon(R.drawable.ic_keyboard, ACCENT))
            addView(text(getString(R.string.not_listed), 15f, TEXT, true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        })
        ipEdit = EditText(this).apply {
            hint = "IP: 192.168.1.x"
            setText(prefs.getString("last_host", ""))
            setTextColor(TEXT); setHintTextColor(MUTED)
            textSize = 15f
            background = box(BG, 12, LINE)
            setPadding(dp(14), 0, dp(14), 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setOnEditorActionListener { _, _, _ -> connectManual(); true }
        }
        side.addView(ipEdit, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(12) })
        side.addView(button(getString(R.string.connect), primary = true) { connectManual() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        side.addView(text(getString(R.string.version, BuildConfig.VERSION_NAME), 12f, MUTED),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12); gravity = Gravity.CENTER_HORIZONTAL })
        body.addView(list)
        body.addView(side)
        col.addView(body)
        layoutColumns()
        show(emptyList())

        setContentView(ScrollView(this).apply {
            addView(col)
            setBackgroundColor(BG)
            // Android 15+ vẽ app tràn viền: chừa chỗ cho thanh trạng thái / điều hướng / tai thỏ
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                insets
            }
        })
        checkUpdate()
    }

    /** Màn ngang: hai cột; dọc (máy tính bảng Android 16 không khoá ngang được): xếp chồng. */
    private fun layoutColumns() {
        val wide = resources.configuration.screenWidthDp >= 560
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        list.layoutParams = if (wide) LinearLayout.LayoutParams(0, -2, 1.6f) else LinearLayout.LayoutParams(-1, -2)
        side.layoutParams = if (wide) LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) } else LinearLayout.LayoutParams(-1, -2)
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        layoutColumns()
    }

    private fun showHelp() {
        val v = text("", 14f, TEXT).apply {
            autoLinkMask = Linkify.WEB_URLS  // phải đặt trước text
            setLinkTextColor(ACCENT)
            text = getString(R.string.help, PC_URL)
            setLineSpacing(0f, 1.15f)
            setPadding(dp(24), dp(12), dp(24), 0)
        }
        AlertDialog.Builder(this).setTitle(R.string.help_title).setView(ScrollView(this).apply { addView(v) })
            .setPositiveButton(R.string.close, null).show()
    }

    // --- tự cập nhật (Updater.kt) ---

    private fun checkUpdate() {
        Thread {
            val info = try { Updater.check() } catch (_: Exception) { null }  // không mạng: im lặng
            if (info != null) runOnUiThread {
                updateInfo = info
                update.text = getString(R.string.update_to, info.version)
                update.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun startUpdate() {
        val info = updateInfo ?: return
        if (updating || !Updater.ensureInstallAllowed(this)) return
        updating = true
        Thread {
            try {
                val apk = Updater.download(this, info) { done, total ->
                    val pct = if (total > 0) done * 100 / total else 0
                    runOnUiThread { update.text = getString(R.string.update_downloading, info.version, pct.toString()) }
                }
                runOnUiThread { update.text = getString(R.string.update_installing, info.version) }
                Updater.install(this, apk)
            } catch (e: Exception) {
                runOnUiThread {
                    update.text = getString(R.string.update_to, info.version)
                    Toast.makeText(this, getString(R.string.update_error, e.message), Toast.LENGTH_LONG).show()
                }
            } finally {
                updating = false
            }
        }.start()
    }

    // --- dò máy tính: Wi-Fi (gói tìm máy) và Bluetooth (các máy tính đã ghép) ---

    /** Một máy tính và các đường tới nó. */
    private class Found(val name: String, var wifi: PcInfo? = null, var bt: PcInfo? = null)
    private class Metric(@Volatile var ms: Float? = null, @Volatile var mbps: Float? = null)

    private val held = LinkedHashMap<String, Tunnel>()          // MAC -> đường ống đang giữ ở màn hình này
    private val metrics = ConcurrentHashMap<String, Metric>()   // "wifi:IP" / "bt:MAC" -> số đo
    private var last: List<Found> = emptyList()

    override fun onResume() {
        super.onResume()
        holdBt()
        metrics.values.forEach { it.mbps = null }  // đo lại tốc độ mỗi lần quay về màn hình này
        val me = ++scanSeq
        scan = me
        Thread {
            while (scan == me) {
                val wifi = try { Discovery.scan(1200) } catch (_: Exception) { emptyList() }
                val bts = synchronized(held) { held.toList() }.mapNotNull { (mac, t) ->
                    if (t.state != Tunnel.State.UP) null
                    else try {
                        Discovery.scan(1500, onlyHost = "127.0.0.1", port = t.udpPort).firstOrNull()
                            ?.copy(http = t.httpPort, udp = t.udpPort, bt = mac)
                    } catch (_: Exception) { null }
                }
                val found = LinkedHashMap<String, Found>()
                for (pc in wifi) found.getOrPut(pc.id.ifEmpty { pc.host }) { Found(pc.name) }.wifi = pc
                for (pc in bts) found.getOrPut(pc.id.ifEmpty { pc.bt }) { Found(pc.name) }.bt = pc
                if (scan != me) break
                runOnUiThread { if (scan == me) { holdBt(); show(found.values.toList()) } }
                for (pc in wifi + bts) {  // đo lần lượt, không đo hai đường cùng lúc kẻo ảnh hưởng nhau
                    if (scan != me) break
                    measure(pc)
                    runOnUiThread { if (scan == me) show(last) }
                }
                Thread.sleep(800)
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        scan = 0
    }

    /** onStop chứ không phải onPause: màn hình chơi kịp giữ đường ống trước khi màn hình này thả ra. */
    override fun onStop() {
        super.onStop()
        synchronized(held) {
            held.keys.forEach(Bt::release)
            held.clear()
        }
    }

    /** Giữ đường ống tới mọi máy tính đã ghép Bluetooth (gọi lại được nhiều lần). */
    private fun holdBt() {
        val pcs = Bt.computers(this)
        synchronized(held) {
            for (c in pcs) if (c.mac !in held) held[c.mac] = Bt.hold(this, c.mac).also { it.eager = false }
            for (mac in held.keys.filter { m -> pcs.none { it.mac == m } }) { held.remove(mac); Bt.release(mac) }
        }
    }

    private fun key(pc: PcInfo) = if (pc.bt.isEmpty()) "wifi:${pc.host}" else "bt:${pc.bt}"

    private fun measure(pc: PcInfo) {
        val m = metrics.getOrPut(key(pc)) { Metric() }
        m.ms = LinkProbe.ping(pc.host, pc.udp)
        if (m.ms != null && m.mbps == null && pc.auth) {
            m.mbps = LinkProbe.speed(pc.host, pc.http, if (pc.bt.isEmpty()) 800_000 else 120_000)
            if (pc.bt.isNotEmpty()) m.mbps?.let { prefs.edit().putFloat("bt_mbps_${pc.bt}", it).apply() }
        }
    }

    /** "12 ms · 38 Mbps" */
    private fun metricText(pc: PcInfo): String {
        val m = metrics[key(pc)]
        val ms = m?.ms ?: return getString(R.string.measuring)
        val mb = m.mbps ?: return "${ms.toInt().coerceAtLeast(1)} ms"
        return "${ms.toInt().coerceAtLeast(1)} ms · " + (if (mb >= 10) "${mb.toInt()}" else "%.1f".format(mb)) + " Mbps"
    }

    /** Đường nên chọn: trễ thấp hơn hẳn thì thắng; trễ xấp xỉ nhau thì đường nhanh hơn (hình nét hơn). */
    private fun better(f: Found): PcInfo? {
        val w = f.wifi ?: return null
        val b = f.bt ?: return null
        val mw = metrics[key(w)] ?: return null
        val mb = metrics[key(b)] ?: return null
        val sw = mw.ms ?: return null
        val sb = mb.ms ?: return null
        return if (abs(sw - sb) > 10) { if (sw < sb) w else b } else { if ((mw.mbps ?: 99f) >= (mb.mbps ?: 0f)) w else b }
    }

    private fun touching(v: View): Boolean = v.isPressed ||
        (v is ViewGroup && (0 until v.childCount).any { touching(v.getChildAt(it)) })

    private fun show(found: List<Found>) {
        last = found
        if (touching(list)) return  // đang chạm vào nút: vẽ lại lúc này sẽ làm mất cú chạm
        list.removeAllViews()
        spinner.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        status.text = if (found.isEmpty()) getString(R.string.searching) else getString(R.string.choose)
        for (f in found) {
            val card = card()
            card.addView(row().apply {
                addView(icon(R.drawable.ic_pc, ACCENT, 22))
                addView(text(f.name, 16f, TEXT, true), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
                addView(text(f.wifi?.host.orEmpty(), 13f, MUTED), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            })
            val best = better(f)
            val w = f.wifi
            val b = f.bt
            val tiles = LinearLayout(this)
            tiles.addView(if (w != null) tile(R.drawable.ic_wifi, "Wi-Fi", metricText(w), best === w) { open(w) }
                else tile(R.drawable.ic_wifi, "Wi-Fi", getString(R.string.not_same_net), dim = true) {
                    Toast.makeText(this, R.string.not_same_net_long, Toast.LENGTH_LONG).show()
                }, LinearLayout.LayoutParams(0, -1, 1f))
            val bt = if (b != null) tile(R.drawable.ic_bt, "Bluetooth", metricText(b), best === b) { open(b) }
                else if (Bt.supported(this)) btHelp() else null
            if (bt != null) tiles.addView(bt, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(10) })
            card.addView(tiles, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        if (found.isEmpty()) list.addView(card().apply {
            addView(text(getString(R.string.searching), 16f, TEXT, true))
            addView(text(getString(R.string.no_pc), 14f, MUTED).apply { setLineSpacing(0f, 1.15f) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            if (Bt.supported(this@MainActivity)) addView(btHelp(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        if (autoTried) return
        // lần trước đã chọn đường nào với máy này thì dùng luôn đường đó (bấm ⏏ trong màn hình chơi để chọn lại)
        val id = prefs.getString("last_id", null) ?: return
        for (f in found) {
            val pc = (if (prefs.getString("via_$id", "") == "bt") f.bt else f.wifi) ?: continue
            if (pc.id == id && prefs.contains("via_$id")) { autoTried = true; open(pc); return }
        }
    }

    /** Ô chọn một đường kết nối: tên đường + số đo (hoặc lý do chưa dùng được). */
    private fun tile(res: Int, name: String, sub: String, best: Boolean = false, dim: Boolean = false, onClick: () -> Unit): View {
        val fg = if (dim) MUTED else Color.WHITE
        return column().apply {
            background = touchBox(if (best) ACCENT else CARD2)
            minimumHeight = dp(64)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addView(row().apply {
                addView(icon(res, fg, 18))
                addView(text(name, 15f, fg, true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(7) })
                if (best) addView(icon(R.drawable.ic_star, Color.WHITE, 16))
            })
            addView(text(sub, 13f, if (best) Color.WHITE else MUTED), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
            setOnClickListener { onClick() }
        }
    }

    /** Nút Bluetooth khi chưa nối được: nói lý do, chạm vào thì làm bước còn thiếu. */
    @SuppressLint("MissingPermission")  // chỉ tới ACTION_REQUEST_ENABLE khi đã có quyền
    private fun btHelp(): View {
        fun b(why: Int, act: () -> Unit) = tile(R.drawable.ic_bt, "Bluetooth", getString(why), dim = true, onClick = act)
        val ts = synchronized(held) { held.values.toList() }
        return when {
            !Bt.permitted(this) -> b(R.string.bt_tap) {
                if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            }
            !Bt.enabled(this) -> b(R.string.bt_off) {
                try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) { btSettings() }
            }
            ts.isEmpty() -> b(R.string.bt_unpaired) { btSettings() }
            ts.any { it.state == Tunnel.State.UP } && last.isEmpty() -> b(R.string.bt_asking) {}
            ts.any { it.state == Tunnel.State.CONNECTING } -> b(R.string.bt_connecting) { btWhy() }
            else -> b(R.string.bt_failed) { btWhy() }
        }
    }

    private fun btSettings() {
        Toast.makeText(this, R.string.bt_settings_hint, Toast.LENGTH_LONG).show()
        try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
    }

    private fun btWhy() {
        AlertDialog.Builder(this).setTitle(R.string.bt_title)
            .setMessage(R.string.bt_help)
            .setPositiveButton(R.string.close, null)
            .setNegativeButton(R.string.bt_settings) { _, _ -> btSettings() }
            .show()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != REQ_BT) return
        if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED) holdBt()
        else Toast.makeText(this, R.string.bt_no_perm, Toast.LENGTH_LONG).show()
        show(last)
    }

    private fun connectManual() {
        val ip = ipEdit.text.toString().trim()
        if (ip.isEmpty()) return
        status.text = getString(R.string.trying, ip)
        Thread {
            val r = try { Discovery.scan(1500, onlyHost = ip) } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (r.isEmpty()) {
                    status.text = getString(R.string.not_found_at, ip)
                    Toast.makeText(this, getString(R.string.not_found_long, ip), Toast.LENGTH_LONG).show()
                } else open(r[0])
            }
        }.start()
    }

    private fun open(pc: PcInfo) {
        autoTried = true
        if (!pc.auth) {
            Toast.makeText(this, getString(R.string.pc_old, pc.name), Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().apply {
            if (pc.bt.isEmpty()) putString("last_host", pc.host)
            putString("last_id", pc.id)
            putString("via_${pc.id}", if (pc.bt.isEmpty()) "wifi" else "bt")
        }.apply()
        if (Auth.isPaired(this, pc)) play(pc) else askPin(pc, null)
    }

    private fun play(pc: PcInfo) = startActivity(Intent(this, PlayActivity::class.java).putPc(pc))

    /** Hỏi mã PIN hiện trên cửa sổ PhonePad của máy tính (chỉ lần đầu với mỗi máy tính). */
    private fun askPin(pc: PcInfo, err: String?) {
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            hint = getString(R.string.pin_hint)
            textSize = 26f
            gravity = Gravity.CENTER
            letterSpacing = 0.3f
            setTextColor(TEXT); setHintTextColor(MUTED)
            background = box(BG, 12, LINE)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val box = LinearLayout(this).apply { setPadding(dp(24), dp(14), dp(24), 0); addView(edit, LinearLayout.LayoutParams(-1, -2)) }
        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.pair_title, pc.name))
            .setMessage((if (err != null) "⚠ $err\n\n" else "") +
                getString(R.string.pair_msg))
            .setView(box)
            .setPositiveButton(R.string.pair) { _, _ -> pair(pc, edit.text.toString().trim()) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        d.show()
        edit.requestFocus()
    }

    private fun pair(pc: PcInfo, pin: String) {
        if (pin.length != 6) { askPin(pc, getString(R.string.pin_bad)); return }
        status.text = getString(R.string.pairing, pc.name)
        Thread {
            val err = try { Auth.pair(this, pc, pin) } catch (e: Exception) { getString(R.string.pc_unreachable, e.message) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread  // đã thoát: hiện hộp thoại sẽ văng app
                if (err == null) {
                    Toast.makeText(this, getString(R.string.paired, pc.name), Toast.LENGTH_SHORT).show()
                    play(pc)
                } else askPin(pc, err)
            }
        }.start()
    }

    private companion object {
        const val REQ_BT = 7
        const val PC_URL = "https://github.com/cowphuc123/PhonePad/releases/latest"
    }
}

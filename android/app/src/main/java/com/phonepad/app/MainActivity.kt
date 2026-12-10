package com.phonepad.app

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Màn hình kết nối: tự tìm máy tính chạy PhonePad (Wi-Fi và Bluetooth), đo hai đường để người chơi chọn;
 *  hoặc nhập IP. */
class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var ipEdit: EditText
    private lateinit var update: TextView
    private var updateInfo: Updater.Info? = null
    @Volatile private var updating = false
    private val prefs by lazy { getSharedPreferences("pp", MODE_PRIVATE) }
    @Volatile private var scan = 0  // số lượt dò đang chạy, 0 = dừng; đổi số thì luồng cũ tự thoát
    private var scanSeq = 0
    private var autoTried = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoTried = savedInstanceState != null
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        col.addView(TextView(this).apply {
            text = "PhonePad"; textSize = 26f; setTextColor(Color.WHITE); paint.isFakeBoldText = true
        })
        update = pill("", primary = true) { startUpdate() }.apply { visibility = View.GONE }
        col.addView(update, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        status = TextView(this).apply { textSize = 14f; setTextColor(MUTED); text = "Đang tìm máy tính trong mạng…" }
        col.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(12) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        ipEdit = EditText(this).apply {
            hint = "IP máy tính, vd 192.168.1.3"
            setText(prefs.getString("last_host", ""))
            setTextColor(Color.WHITE); setHintTextColor(MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setOnEditorActionListener { _, _, _ -> connectManual(); true }
        }
        row.addView(ipEdit, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(pill("Kết nối", primary = true) { connectManual() },
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        col.addView(TextView(this).apply {
            textSize = 13f; setTextColor(MUTED)
            text = "• Trên máy tính mở PhonePad.exe.\n" +
                "• Lần đầu kết nối: nhập mã PIN 6 số hiện trên cửa sổ PhonePad của máy tính.\n" +
                "• Điện thoại và máy tính dùng chung Wi-Fi, hoặc bật Chia sẻ Internet qua USB (trễ thấp nhất).\n" +
                "• Wi-Fi yếu: chọn Bluetooth (ghép điện thoại với máy tính một lần trong Cài đặt Bluetooth). Nút bấm " +
                "chạy tốt, hình sẽ mờ hơn. Số càng nhỏ ms và càng lớn Mbps thì càng tốt.\n" +
                "• Không tìm thấy? Kiểm tra tường lửa Windows đã cho phép PhonePad, rồi nhập IP hiện trên cửa sổ PhonePad."
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(TextView(this).apply {
            textSize = 12f; setTextColor(MUTED); text = "Phiên bản ${BuildConfig.VERSION_NAME}"
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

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

    // --- tự cập nhật (Updater.kt) ---

    private fun checkUpdate() {
        Thread {
            val info = try { Updater.check() } catch (_: Exception) { null }  // không mạng: im lặng
            if (info != null) runOnUiThread {
                updateInfo = info
                update.text = "⬆  Cập nhật lên bản ${info.version}"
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
                    runOnUiThread { update.text = "Đang tải bản ${info.version}… $pct%" }
                }
                runOnUiThread { update.text = "Đang cài bản ${info.version}…" }
                Updater.install(this, apk)
            } catch (e: Exception) {
                runOnUiThread {
                    update.text = "⬆  Cập nhật lên bản ${info.version}"
                    Toast.makeText(this, "Cập nhật lỗi: ${e.message}", Toast.LENGTH_LONG).show()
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
        val ms = m?.ms ?: return "đang đo…"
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
        status.text = if (found.isEmpty()) "Đang tìm máy tính…" else "Chọn cách kết nối:"
        for (f in found) {
            list.addView(TextView(this).apply {
                text = "🖥  ${f.name}   ${f.wifi?.host ?: ""}"; textSize = 16f; setTextColor(Color.WHITE)
            })
            val best = better(f)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun add(v: TextView, left: Int) {
                v.setLineSpacing(0f, 1.1f)
                row.addView(v, LinearLayout.LayoutParams(0, dp(58), 1f).apply { leftMargin = dp(left) })
            }
            val w = f.wifi
            add(if (w != null) pill("📶 Wi-Fi${if (best === w) "  ⭐" else ""}\n${metricText(w)}", best === w) { open(w) }
                else pill("📶 Wi-Fi\nkhông cùng mạng") {
                    Toast.makeText(this, "Điện thoại và máy tính chưa cùng một mạng Wi-Fi.", Toast.LENGTH_LONG).show()
                }.apply { alpha = 0.55f }, 0)
            val b = f.bt
            if (b != null) add(pill("🔵 Bluetooth${if (best === b) "  ⭐" else ""}\n${metricText(b)}", best === b) { open(b) }, 8)
            else if (Bt.supported(this)) add(btHelp(), 8)
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(12) })
        }
        if (found.isEmpty() && Bt.supported(this)) list.addView(btHelp(), LinearLayout.LayoutParams(-1, dp(58)))
        if (autoTried) return
        // lần trước đã chọn đường nào với máy này thì dùng luôn đường đó (bấm ⏏ trong màn hình chơi để chọn lại)
        val id = prefs.getString("last_id", null) ?: return
        for (f in found) {
            val pc = (if (prefs.getString("via_$id", "") == "bt") f.bt else f.wifi) ?: continue
            if (pc.id == id && prefs.contains("via_$id")) { autoTried = true; open(pc); return }
        }
    }

    /** Nút Bluetooth khi chưa nối được: nói lý do, chạm vào thì làm bước còn thiếu. */
    private fun btHelp(): TextView {
        fun b(why: String, act: () -> Unit) = pill("🔵 Bluetooth\n$why") { act() }.apply { alpha = 0.75f }
        val ts = synchronized(held) { held.values.toList() }
        return when {
            !Bt.permitted(this) -> b("chạm để dùng") {
                if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            }
            !Bt.enabled(this) -> b("đang tắt, chạm để bật") {
                try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) { btSettings() }
            }
            ts.isEmpty() -> b("chưa ghép, chạm để mở Cài đặt") { btSettings() }
            ts.any { it.state == Tunnel.State.UP } && last.isEmpty() -> b("đang hỏi máy tính…") {}
            ts.any { it.state == Tunnel.State.CONNECTING } -> b("đang nối…") { btWhy() }
            else -> b("không nối được, vì sao?") { btWhy() }
        }
    }

    private fun btSettings() {
        Toast.makeText(this, "Bật Bluetooth trên máy tính, rồi chọn tên máy tính trong danh sách để ghép.", Toast.LENGTH_LONG).show()
        try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
    }

    private fun btWhy() {
        AlertDialog.Builder(this).setTitle("Kết nối qua Bluetooth")
            .setMessage("Cần đủ 4 điều:\n\n" +
                "1. Bluetooth trên máy tính đang bật.\n" +
                "2. Máy tính đang mở PhonePad bản 0.8 trở lên (cửa sổ PhonePad ghi \"Bluetooth: sẵn sàng\").\n" +
                "3. Điện thoại đã ghép với máy tính trong Cài đặt Bluetooth.\n" +
                "4. Điện thoại ở gần máy tính.\n\nĐủ rồi thì chờ vài giây, app tự nối.")
            .setPositiveButton("Đóng", null)
            .setNegativeButton("Cài đặt Bluetooth") { _, _ -> btSettings() }
            .show()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != REQ_BT) return
        if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED) holdBt()
        else Toast.makeText(this, "Chưa có quyền Bluetooth. Bật trong Cài đặt → Ứng dụng → PhonePad → Quyền → " +
            "Thiết bị ở gần.", Toast.LENGTH_LONG).show()
        show(last)
    }

    private fun connectManual() {
        val ip = ipEdit.text.toString().trim()
        if (ip.isEmpty()) return
        status.text = "Đang thử kết nối tới $ip…"
        Thread {
            val r = try { Discovery.scan(1500, onlyHost = ip) } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (r.isEmpty()) {
                    status.text = "Không thấy PhonePad tại $ip"
                    Toast.makeText(this, "Không kết nối được $ip — máy tính đã mở PhonePad chưa? Tường lửa?", Toast.LENGTH_LONG).show()
                } else open(r[0])
            }
        }.start()
    }

    private fun open(pc: PcInfo) {
        autoTried = true
        if (!pc.auth) {
            Toast.makeText(this, "${pc.name} đang chạy PhonePad bản cũ: bấm Cập nhật trên cửa sổ PhonePad của " +
                "máy tính (cần bản 0.7 trở lên).", Toast.LENGTH_LONG).show()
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
            hint = "6 số"
            textSize = 26f
            gravity = Gravity.CENTER
            letterSpacing = 0.3f
        }
        val box = LinearLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(edit, LinearLayout.LayoutParams(-1, -2)) }
        val d = AlertDialog.Builder(this)
            .setTitle("Ghép với ${pc.name}")
            .setMessage((if (err != null) "⚠ $err\n\n" else "") +
                "Nhập mã PIN hiện trên cửa sổ PhonePad của máy tính. Chỉ cần làm một lần; người lạ không có mã " +
                "này sẽ không điều khiển được máy tính.")
            .setView(box)
            .setPositiveButton("Ghép") { _, _ -> pair(pc, edit.text.toString().trim()) }
            .setNegativeButton("Huỷ", null)
            .create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        d.show()
        edit.requestFocus()
    }

    private fun pair(pc: PcInfo, pin: String) {
        if (pin.length != 6) { askPin(pc, "Mã PIN gồm đúng 6 số."); return }
        status.text = "Đang ghép với ${pc.name}…"
        Thread {
            val err = try { Auth.pair(this, pc, pin) } catch (e: Exception) { "Không kết nối được máy tính: ${e.message}" }
            runOnUiThread {
                if (err == null) {
                    Toast.makeText(this, "Đã ghép với ${pc.name}", Toast.LENGTH_SHORT).show()
                    play(pc)
                } else askPin(pc, err)
            }
        }.start()
    }

    private companion object { const val REQ_BT = 7 }
}

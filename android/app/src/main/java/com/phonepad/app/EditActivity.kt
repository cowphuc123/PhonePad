package com.phonepad.app

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.window.OnBackInvokedDispatcher

/** Sửa bố cục bằng chính trình sửa web của máy tính (http://<pc>:8765/?edit=1). */
class EditActivity : BaseActivity() {
    private lateinit var web: WebView
    @Volatile private var base = ""
    private var bt = ""  // khác rỗng: mở trang qua đường ống Bluetooth

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent.getPc()
        bt = target.bt
        web = WebView(this).apply {
            setBackgroundColor(BG)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = settings.userAgentString + " " + USER_AGENT
            webViewClient = object : WebViewClient() {
                // chỉ ở trong trang sửa của máy tính: không cho trang mở địa chỉ khác (cầu nối PhonePadApp bên dưới)
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest) =
                    base.isEmpty() || !req.url.toString().startsWith(base)
            }
            // Nút "✓ Xong" trên trang gọi PhonePadApp.closeWith(id hồ sơ vừa sửa) sau khi đã lưu
            addJavascriptInterface(object {
                @JavascriptInterface
                fun close() = runOnUiThread { finish() }

                /** Đóng trình sửa, màn hình chơi dùng luôn hồ sơ vừa sửa. */
                @JavascriptInterface
                fun closeWith(profileId: String) = runOnUiThread {
                    getSharedPreferences("pp", MODE_PRIVATE).edit().putString("cur_profile", profileId).apply()
                    finish()
                }

                /** Máy tính không nhận phiên cũ nữa (PhonePad vừa mở lại): xin phiên mới. Chạy trên luồng của WebView. */
                @JavascriptInterface
                fun renew(): Boolean = try { Auth.session(this@EditActivity, target.reach(this@EditActivity)); true }
                    catch (_: Exception) { false }

                /** Ký yêu cầu bố cục (khoá phiên ở lại trong app, trang chỉ nhận chữ ký của đúng yêu cầu đó). */
                @JavascriptInterface
                fun sign(method: String, path: String, body: String): String =
                    if (path != "/api/layouts") "" else
                        Auth.current?.httpAuth(method, path, body.toByteArray(Charsets.UTF_8)) ?: ""
            }, "PhonePadApp")
        }
        setContentView(web)
        // vuốt / bấm quay lại = bấm "✓ Xong" (lưu rồi mới thoát). Android 16 không gọi onBackPressed nữa.
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
        // mở đúng hồ sơ đang chơi
        val p = intent.getStringExtra("profile")?.let { "&p=" + Uri.encode(it) } ?: ""
        Thread {
            val pc = try { target.reach(this) } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message, Toast.LENGTH_LONG).show(); finish() }
                return@Thread
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                base = "http://${pc.host}:${pc.http}/"
                web.loadUrl("${base}?edit=1&lang=${Lang.tag}$p")
            }
        }.start()
    }

    private fun leave() {
        // trang chưa tải xong thì không có nút Xong: thoát luôn
        web.evaluateJavascript("(function(){var b=document.getElementById('bDone');if(b)b.click();return !!b})()") {
            if (it != "true") finish()
        }
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Android 13+ dùng OnBackInvokedCallback ở onCreate")
    override fun onBackPressed() = leave()

    override fun onStart() {
        super.onStart()
        goImmersive()
        if (bt.isNotEmpty()) Bt.hold(this, bt).eager = true
    }

    override fun onStop() {
        super.onStop()
        if (bt.isNotEmpty()) Bt.release(bt)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

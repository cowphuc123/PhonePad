package com.phonepad.app

import android.app.Activity
import android.content.Context
import java.io.File

/**
 * Bản CH Play: không tự cập nhật - CH Play lo việc cập nhật, và chính sách cấm app tự tải/cài APK.
 * Cùng API với src/github/.../Updater.kt; check() luôn trả null nên nút cập nhật không bao giờ hiện.
 */
object Updater {
    data class Info(val version: String, val url: String, val size: Long, val sha256: String?)

    fun check(): Info? = null

    fun download(ctx: Context, info: Info, progress: (Long, Long) -> Unit): File =
        throw UnsupportedOperationException("Bản CH Play cập nhật qua CH Play")

    fun ensureInstallAllowed(a: Activity): Boolean = false

    fun install(ctx: Context, apk: File) {}
}

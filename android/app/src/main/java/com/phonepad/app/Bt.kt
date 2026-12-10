package com.phonepad.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.IOException
import java.util.UUID

/** Các máy tính đã ghép Bluetooth với điện thoại, và đường ống (Tunnel) tới từng máy. */
@SuppressLint("MissingPermission")  // mọi chỗ gọi đều qua permitted(), thiếu quyền thì SecurityException được bắt
object Bt {
    private val SERVICE = UUID.fromString("b6c1f0d2-7a54-4e83-9d1b-5f2a8e60c937")  // trùng bt_link.py
    private val tunnels = HashMap<String, Tunnel>()
    private val holds = HashMap<String, Int>()
    private val dialLock = Any()  // Android chỉ nối được một máy Bluetooth tại một thời điểm

    class Computer(val mac: String, val name: String)

    private fun adapter(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java)?.adapter

    fun supported(ctx: Context) = adapter(ctx) != null

    fun permitted(ctx: Context) = Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun enabled(ctx: Context) = try { adapter(ctx)?.isEnabled == true } catch (_: SecurityException) { false }

    /** Máy tính đã ghép trong Cài đặt Bluetooth (bỏ tai nghe, loa, đồng hồ...). */
    fun computers(ctx: Context): List<Computer> = try {
        if (!permitted(ctx) || !enabled(ctx)) emptyList()
        else adapter(ctx)!!.bondedDevices
            .filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
            .map { Computer(it.address, it.name ?: it.address) }
    } catch (_: SecurityException) { emptyList() }

    /** Giữ đường ống tới máy tính này luôn nối (mỗi hold cần một release). */
    @Synchronized fun hold(ctx: Context, mac: String): Tunnel {
        val t = tunnel(ctx, mac)
        val n = (holds[mac] ?: 0) + 1
        holds[mac] = n
        if (n == 1) t.start()
        return t
    }

    @Synchronized fun release(mac: String) {
        val n = (holds[mac] ?: return) - 1
        if (n > 0) holds[mac] = n else { holds.remove(mac); tunnels[mac]?.stop() }
    }

    @Synchronized fun tunnel(ctx: Context, mac: String): Tunnel {
        val app = ctx.applicationContext
        return tunnels.getOrPut(mac) { Tunnel(mac) { dial(app, mac) } }
    }

    private fun dial(ctx: Context, mac: String): Tunnel.Conn = synchronized(dialLock) {
        val a = adapter(ctx) ?: throw IOException("không có Bluetooth")
        if (!permitted(ctx) || !a.isEnabled) throw IOException("Bluetooth đang tắt")
        val s: BluetoothSocket = a.getRemoteDevice(mac).createRfcommSocketToServiceRecord(SERVICE)
        try { s.connect() } catch (e: Exception) {
            try { s.close() } catch (_: IOException) {}
            throw e
        }
        object : Tunnel.Conn {
            override val input = s.inputStream
            override val output = s.outputStream
            override fun close() = s.close()
        }
    }
}

/**
 * Địa chỉ thật để gửi gói tới máy tính này. Wi-Fi: chính nó. Bluetooth: chờ đường ống nối xong rồi trả về
 * cổng nội bộ của đường ống. Chạy trên luồng nền; ném IOException nếu chưa nối được.
 */
fun PcInfo.reach(ctx: Context): PcInfo {
    if (bt.isEmpty()) return this
    val t = Bt.tunnel(ctx, bt)
    if (!t.await(12_000)) throw IOException("Chưa nối được Bluetooth tới máy tính")
    return copy(host = "127.0.0.1", http = t.httpPort, udp = t.udpPort)
}

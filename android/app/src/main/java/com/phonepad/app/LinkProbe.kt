package com.phonepad.app

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Đo một đường kết nối (Wi-Fi hoặc đường ống Bluetooth) trước khi người chơi chọn. Chạy trên luồng nền. */
object LinkProbe {
    /** Độ trễ khứ hồi giữa (ms), đo bằng chính gói tìm máy; null nếu máy tính không trả lời. */
    fun ping(host: String, udpPort: Int, count: Int = 8): Float? {
        val ask = "PPD?".toByteArray()
        val out = ArrayList<Float>()
        DatagramSocket().use { s ->
            s.soTimeout = 500
            val to = InetAddress.getByName(host)
            val buf = ByteArray(2048)
            var miss = 0
            for (i in 0 until count) {
                val t = System.nanoTime()
                try {
                    s.send(DatagramPacket(ask, ask.size, to, udpPort))
                    s.receive(DatagramPacket(buf, buf.size))
                    out.add((System.nanoTime() - t) / 1e6f)
                } catch (_: Exception) {
                    if (++miss >= 3) break
                }
                Thread.sleep(30)
            }
        }
        return if (out.isEmpty()) null else out.sorted()[out.size / 2]
    }

    /** Tốc độ máy tính -> điện thoại (Mbps); null nếu không đo được (máy tính bản cũ). */
    fun speed(host: String, httpPort: Int, bytes: Int): Float? = try {
        val c = URL("http://$host:$httpPort/api/speed?n=$bytes").openConnection() as HttpURLConnection
        c.connectTimeout = 2000
        c.readTimeout = 5000
        c.useCaches = false
        c.setRequestProperty("User-Agent", USER_AGENT)
        c.setRequestProperty("Accept-Encoding", "identity")
        if (c.responseCode != 200) null else c.inputStream.use { inp ->
            val buf = ByteArray(16384)
            var n = inp.read(buf)          // tính giờ từ mẩu đầu tiên: bỏ thời gian mở kết nối
            val t = System.nanoTime()
            var got = 0L
            while (n >= 0) {
                n = inp.read(buf)
                if (n > 0) got += n
                if (System.nanoTime() - t > 4_000_000_000L) break
            }
            val sec = (System.nanoTime() - t) / 1e9
            if (got < 20_000 || sec <= 0) null else (got * 8 / sec / 1e6).toFloat()
        }
    } catch (_: Exception) { null }
}

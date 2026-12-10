package com.phonepad.app

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Đường ống qua Bluetooth (bt_link.py trên máy tính): mở một cổng UDP và một cổng HTTP trên chính điện thoại
 * (127.0.0.1), mọi thứ gửi vào đó được chở qua Bluetooth tới đúng cổng UDP / HTTP của PhonePad trên máy tính.
 * Nhờ vậy nút bấm, hình, ghép PIN, bố cục và trình sửa chạy y như qua Wi-Fi, chữ ký phiên giữ nguyên.
 *
 * Khung (little-endian): u16 độ dài, u8 loại (1 gói UDP, 2 dữ liệu HTTP, 3 đóng, 4 mở), u16 kênh, nội dung.
 * Bluetooth đứt thì tự nối lại; hai cổng nội bộ giữ nguyên nên màn hình chơi không cần biết.
 * Không dùng gì của Android nên chạy thử được trên máy tính (dial = cách mở kết nối).
 */
class Tunnel(val name: String, private val dial: () -> Conn) {
    interface Conn {
        val input: InputStream
        val output: OutputStream
        fun close()
    }

    enum class State { IDLE, CONNECTING, UP, FAILED }

    private val lo = InetAddress.getByName("127.0.0.1")
    private val udp = DatagramSocket(0, lo)
    private val http = ServerSocket(0, 16, lo)
    val udpPort: Int get() = udp.localPort
    val httpPort: Int get() = http.localPort

    @Volatile var state = State.IDLE
        private set
    /** true: màn hình chơi đang dùng, đứt thì nối lại ngay; false: chỉ đang dò ở màn hình đầu. */
    @Volatile var eager = false

    private class Out(val frame: ByteArray, val mergeKey: String?)

    private val lock = Object()
    private var wanted = false
    private var started = false
    @Volatile private var conn: Conn? = null
    private val hi = ArrayDeque<Out>()         // nút bấm
    private val low = ArrayDeque<ByteArray>()  // HTTP
    private val streams = ConcurrentHashMap<Int, Socket>()
    private var nextStream = 0

    fun start() = synchronized(lock) {
        wanted = true
        if (!started) {
            started = true
            for ((n, f) in listOf<Pair<String, () -> Unit>>("bt-run" to ::run, "bt-udp" to ::udpLoop, "bt-http" to ::httpLoop))
                Thread(f, n).apply { isDaemon = true }.start()
        }
        lock.notifyAll()
    }

    fun stop() {
        val c = synchronized(lock) { wanted = false; state = State.IDLE; lock.notifyAll(); conn }
        try { c?.close() } catch (_: Exception) {}
    }

    /** Chờ tới khi nối được; false nếu quá timeoutMs. */
    fun await(timeoutMs: Long): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (state != State.UP) {
            if (System.nanoTime() > end) return false
            Thread.sleep(50)
        }
        return true
    }

    // --- kết nối ---

    private fun run() {
        var pause = 2000L
        while (true) {
            synchronized(lock) {
                while (!wanted) { state = State.IDLE; pause = 2000L; lock.wait() }
            }
            state = State.CONNECTING
            try {
                val c = dial()
                synchronized(lock) {
                    hi.clear(); low.clear()
                    conn = c
                }
                if (!wanted) throw IOException("đã thôi")
                state = State.UP
                pause = 2000L
                Thread({ writeLoop(c) }, "bt-tx").apply { isDaemon = true }.start()
                readLoop(c)
            } catch (_: Exception) {
            }
            val c = conn
            synchronized(lock) { conn = null; lock.notifyAll() }
            try { c?.close() } catch (_: Exception) {}
            for (id in streams.keys.toList()) closeStream(id)
            state = State.FAILED
            synchronized(lock) { if (wanted) lock.wait(if (eager) 1500L else pause) }
            if (!eager) pause = minOf(pause * 2, 15_000L) // máy tính không bật PhonePad: hỏi thưa dần
        }
    }

    private fun readLoop(c: Conn) {
        val inp = DataInputStream(BufferedInputStream(c.input, 8192))
        val h = ByteArray(5)
        while (true) {
            inp.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val n = b.short.toInt() and 0xFFFF
            val kind = b.get().toInt()
            val chan = b.short.toInt() and 0xFFFF
            if (n > 4096) throw IOException("khung dài $n")
            val d = ByteArray(n).also { inp.readFully(it) }
            when (kind) {
                1 -> if (chan != 0) udp.send(DatagramPacket(d, n, lo, chan))
                2 -> streams[chan]?.let { s -> try { s.getOutputStream().write(d) } catch (_: IOException) { closeStream(chan) } }
                3 -> closeStream(chan)
            }
        }
    }

    private fun writeLoop(c: Conn) {
        try {
            while (true) {
                val frame = synchronized(lock) {
                    while (conn === c && hi.isEmpty() && low.isEmpty()) lock.wait()
                    if (conn !== c) return
                    if (hi.isNotEmpty()) hi.removeFirst().frame else low.removeFirst().also { lock.notifyAll() }
                }
                c.output.write(frame)
                c.output.flush()
            }
        } catch (_: Exception) {
            try { c.close() } catch (_: Exception) {} // luồng đọc sẽ thấy và nối lại
        }
    }

    private fun frame(kind: Int, chan: Int, d: ByteArray, n: Int): ByteArray =
        ByteBuffer.allocate(5 + n).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(n.toShort()).put(kind.toByte()).putShort(chan.toShort()).put(d, 0, n).array()

    // --- gói UDP từ InputLink / VideoLink ---

    private fun udpLoop() {
        val buf = ByteArray(2048)
        while (true) {
            val pk = DatagramPacket(buf, buf.size)
            try { udp.receive(pk) } catch (_: Exception) { continue }
            val n = pk.length
            if (n == 0 || n > 4096) continue
            val out = Out(frame(1, pk.port, buf, n), stateKey(buf, n, pk.port))
            synchronized(lock) {
                if (conn != null) {
                    // Kéo cần analog tạo 100+ gói/giây: gói còn chờ mà phím đang giữ y hệt (chỉ cần analog đổi)
                    // thì thay bằng gói mới. Phím khác nhau thì giữ cả hai, để cú chạm nhanh không bị mất.
                    if (out.mergeKey != null && hi.peekLast()?.mergeKey == out.mergeKey) hi.removeLast()
                    if (hi.size >= 64) hi.removeFirst()
                    hi.addLast(out)
                    lock.notifyAll()
                }
            }
        }
    }

    /** Gói trạng thái nút đã ký: 'A' sid ctr | 'S' seq 4 trục | cờ + phím đang giữ | 8 byte chữ ký. */
    private fun stateKey(b: ByteArray, n: Int, port: Int): String? =
        if (n >= 31 && b[0] == 'A'.code.toByte() && b[9] == 'S'.code.toByte())
            "$port:" + String(b, 22, n - 30, Charsets.ISO_8859_1) else null

    // --- HTTP từ httpGet / httpPost / trình sửa (WebView) ---

    private fun httpLoop() {
        while (true) {
            val s = try { http.accept() } catch (_: Exception) { continue }
            if (conn == null) { s.close(); continue }
            s.tcpNoDelay = true
            val id = synchronized(lock) { nextStream = nextStream % 65535 + 1; nextStream }
            streams[id] = s
            Thread({
                sendLow(frame(4, id, ByteArray(0), 0))
                val buf = ByteArray(900)
                try {
                    val inp = s.getInputStream()
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        sendLow(frame(2, id, buf, n))
                    }
                } catch (_: IOException) {
                }
                if (streams[id] === s) sendLow(frame(3, id, ByteArray(0), 0))
                closeStream(id)
            }, "bt-http-$id").apply { isDaemon = true }.start()
        }
    }

    private fun sendLow(f: ByteArray) = synchronized(lock) {
        while (conn != null && low.size >= 24) lock.wait()
        if (conn != null) { low.addLast(f); lock.notifyAll() }
    }

    private fun closeStream(id: Int) {
        try { streams.remove(id)?.close() } catch (_: IOException) {}
    }
}

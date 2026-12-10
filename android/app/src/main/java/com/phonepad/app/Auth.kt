package com.phonepad.app

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Ghép với máy tính bằng mã PIN và ký mọi gói gửi máy tính – cùng giao thức với security.py.
 *
 * Ghép: ECDH P-256 -> K = HMAC(Z, "pp-pair1"|pub điện thoại|pub máy tính); gửi HMAC(K, "pin"|PIN);
 * máy tính trả HMAC(K, "pc"|PIN). token = HMAC(K, "token") – không bao giờ gửi qua mạng.
 * Phiên: sk = HMAC(token, "sk"|nonce điện thoại|nonce máy tính). Gói UDP: 'A' sid ctr <gói> HMAC(sk)[:8].
 */
object Auth {
    class Unpaired(msg: String) : Exception(msg)

    private val rnd = SecureRandom()
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pp_auth", Context.MODE_PRIVATE)

    /** Phiên đang dùng (màn hình chơi tạo, trình sửa bố cục dùng lại để ký yêu cầu HTTP). */
    @Volatile var current: PcSession? = null

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) m.update(p)
        return m.doFinal()
    }

    fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun sha256Hex(b: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun ascii(s: String) = s.toByteArray(Charsets.UTF_8)

    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        return p.getString("dev_id", null) ?: hex(random(8)).also { p.edit().putString("dev_id", it).apply() }
    }

    fun isPaired(ctx: Context, pc: PcInfo) = prefs(ctx).contains("tok_${pc.id}")

    fun forget(ctx: Context, pc: PcInfo) = prefs(ctx).edit().remove("tok_${pc.id}").apply()

    private fun token(ctx: Context, pc: PcInfo): ByteArray? = prefs(ctx).getString("tok_${pc.id}", null)?.let(::unhex)

    private fun pad32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        val o = ByteArray(32)
        val n = minOf(32, b.size)
        System.arraycopy(b, b.size - n, o, 32 - n, n)
        return o
    }

    // --- các phép tính của giao thức (tách riêng để unit test so với security.py) ---

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** Khoá công khai dạng 04 || X || Y (65 byte), giống security.py. */
    fun pubBytes(kp: KeyPair): ByteArray {
        val w = (kp.public as ECPublicKey).w
        return byteArrayOf(4) + pad32(w.affineX) + pad32(w.affineY)
    }

    /** Z = toạ độ x của ECDH với khoá công khai 65 byte của máy tính. */
    fun ecdhShared(kp: KeyPair, pcPub: ByteArray): ByteArray {
        require(pcPub.size == 65 && pcPub[0] == 4.toByte()) { "khoá máy tính sai định dạng" }
        val params = (kp.public as ECPublicKey).params
        val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(
            ECPoint(BigInteger(1, pcPub.copyOfRange(1, 33)), BigInteger(1, pcPub.copyOfRange(33, 65))), params))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(kp.private)
        ka.doPhase(peer, true)
        return ka.generateSecret()
    }

    fun pairKey(z: ByteArray, pub: ByteArray, pcPub: ByteArray) = hmac(z, ascii("pp-pair1"), pub, pcPub)
    fun pinProof(k: ByteArray, pin: String) = hmac(k, ascii("pin"), ascii(pin))
    fun pcConfirm(k: ByteArray, pin: String) = hmac(k, ascii("pc"), ascii(pin))
    fun tokenOf(k: ByteArray) = hmac(k, ascii("token"))
    fun sessMac(tok: ByteArray, n: ByteArray) = hmac(tok, ascii("sess"), n)
    fun sessionKey(tok: ByteArray, n: ByteArray, npc: ByteArray) = hmac(tok, ascii("sk"), n, npc)
    fun pcSessMac(sk: ByteArray) = hmac(sk, ascii("pc-sess"))

    /** Ghép bằng PIN. Trả về null nếu xong, ngược lại là thông báo lỗi để hiện cho người dùng. Chạy trên luồng nền. */
    fun pair(ctx: Context, pc: PcInfo, pin: String): String? {
        val kp = newKeyPair()
        val pub = pubBytes(kp)
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(40)
        val (c1, r1) = httpPost(pc, "/api/pair/start",
            JSONObject().put("dev", deviceId(ctx)).put("name", name).put("pub", hex(pub)))
        if (c1 != 200) return r1.optString("error", ctx.getString(R.string.pc_refused, "$c1"))
        val pcPub = unhex(r1.getString("pub"))
        val k = try { pairKey(ecdhShared(kp, pcPub), pub, pcPub) } catch (e: Exception) {
            return ctx.getString(R.string.pc_refused, "key")
        }
        val (c2, r2) = httpPost(pc, "/api/pair/finish",
            JSONObject().put("pair", r1.getString("pair")).put("proof", hex(pinProof(k, pin))))
        if (c2 != 200) return r2.optString("error", ctx.getString(R.string.pc_refused, "$c2"))
        // máy tính cũng phải biết PIN: chặn máy giả mạo trả lời thay
        if (!MessageDigest.isEqual(unhex(r2.optString("confirm")), pcConfirm(k, pin))) {
            return ctx.getString(R.string.fake_pc)
        }
        val pcId = r2.optString("pc", pc.id)
        prefs(ctx).edit().putString("tok_$pcId", hex(tokenOf(k))).apply()
        return null
    }

    /** Mở phiên mới với máy tính đã ghép. Ném Unpaired nếu máy tính không còn nhận điện thoại này. */
    fun session(ctx: Context, pc: PcInfo): PcSession {
        val tok = token(ctx, pc) ?: throw Unpaired(ctx.getString(R.string.not_paired))
        val n = random(16)
        val (code, r) = httpPost(pc, "/api/session",
            JSONObject().put("dev", deviceId(ctx)).put("n", hex(n)).put("mac", hex(sessMac(tok, n))))
        if (code == 401 && r.optBoolean("unpaired")) {
            forget(ctx, pc)
            throw Unpaired(r.optString("error", ctx.getString(R.string.not_paired)))
        }
        if (code != 200) throw java.io.IOException(r.optString("error", ctx.getString(R.string.pc_error, "$code")))
        val sk = sessionKey(tok, n, unhex(r.getString("n")))
        if (!MessageDigest.isEqual(unhex(r.getString("mac")), pcSessMac(sk))) {
            throw java.io.IOException(ctx.getString(R.string.fake_pc))
        }
        return PcSession(r.getLong("sid"), sk).also { current = it }
    }
}

/** Phiên đã xác thực: ký gói UDP và yêu cầu HTTP. ctr dùng chung cho mọi socket (máy tính chống phát lại). */
class PcSession(private val sid: Long, private val sk: ByteArray) {
    private val ctr = AtomicLong(0)

    /** 'A' + sid + ctr + gói + 8 byte HMAC. */
    fun wrap(inner: ByteArray, len: Int): ByteArray {
        val b = ByteBuffer.allocate(9 + len + 8).order(ByteOrder.LITTLE_ENDIAN)
        b.put('A'.code.toByte()).putInt(sid.toInt()).putInt(ctr.incrementAndGet().toInt())
        b.put(inner, 0, len)
        val mac = Auth.hmac(sk, b.array().copyOf(9 + len))
        b.put(mac, 0, 8)
        return b.array()
    }

    /** Giá trị header X-PhonePad-Auth cho yêu cầu HTTP tới /api/... */
    fun httpAuth(method: String, path: String, body: ByteArray): String {
        val c = ctr.incrementAndGet()
        val msg = "http\n$method\n$path\n$c\n${Auth.sha256Hex(body)}"
        return "$sid:$c:${Auth.hex(Auth.hmac(sk, msg.toByteArray(Charsets.UTF_8)))}"
    }
}

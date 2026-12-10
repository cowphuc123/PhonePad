package com.phonepad.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec

/**
 * Giao thức ghép / ký gói của app phải khớp từng byte với security.py trên máy tính.
 * Các giá trị dưới đây do security.py tính (khoá cố định, PIN 482913, sid 3000000000).
 */
class AuthProtocolTest {
    companion object {
        const val DP = "1f2e3d4c5b6a79881f2e3d4c5b6a79881f2e3d4c5b6a79881f2e3d4c5b6a7988"
        const val PPUB = "04bd7c73b88b2e9b4ceda62022b2da8be13193a5b56edc26e7df7842e24cd0b5eb0605ada7bda83ac6a2b80d7e314040fa47ff16b83bac85cedb014451bb7ce71a"
        const val CPUB = "041d404c87a5b12826782a2d00f2da777f5cc851cc2472c25c4814d1eaa7fb29c45e7df7efe836358170a105ad8d664022ebf8d1d0e08c1948d49d034c6e30be20"
        const val Z = "b29624ec1f1da5f301292fd6368e034a7ff7bb7e86e6df8ebc7e74a3fd5c2db7"
        const val K = "a5999dbd89031216350c229458962612d1f282850433bb2954f157819c6a1867"
        const val PROOF = "fb228982262de4392c18f658ba97db3ea2bf937409b67c4841bf739667124187"
        const val CONFIRM = "84e7e899cfa3fa04bccf99f44e49eeffce84bb96db73c8e71930623897842bcc"
        const val TOK = "dc9f2cfeee92684e480f3ab3aa8c96413bb99a90aa5a801f0812b72ebebae0b4"
        const val SESSMAC = "59ae15d74b16cf07b4d01e85dfb76029b236b5f6bceb4c8481f14fc45fa70935"
        const val SK = "6e1be1e16043fabef07d8df552df16aca62bf37935eb1a846f2611226fbb8dab"
        const val PCSESS = "6dd0f34a3cefe9d55a64de65ffdd7d84e136bdb820825345d94490320b9f5717"
        const val PKT = "41005ed0b2010000005301028abe2f453065c70c"
        const val AUTH = "3000000000:2:d70297c59c5cd622d34185f38f6b7beb9d5535b1c5044377c8036d452f341864"
    }

    private fun h(s: String) = Auth.unhex(s)

    /** Cặp khoá điện thoại dựng từ khoá bí mật cố định (security.py tính khoá công khai). */
    private fun fixedPhoneKey(): KeyPair {
        val params = (Auth.newKeyPair().public as ECPublicKey).params
        val kf = KeyFactory.getInstance("EC")
        val pub = h(PPUB)
        return KeyPair(
            kf.generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, pub.copyOfRange(1, 33)),
                BigInteger(1, pub.copyOfRange(33, 65))), params)),
            kf.generatePrivate(ECPrivateKeySpec(BigInteger(DP, 16), params)),
        )
    }

    @Test
    fun ghepKhopVoiMayTinh() {
        val kp = fixedPhoneKey()
        assertEquals(PPUB, Auth.hex(Auth.pubBytes(kp)))
        val z = Auth.ecdhShared(kp, h(CPUB))
        assertEquals(Z, Auth.hex(z))
        val k = Auth.pairKey(z, Auth.pubBytes(kp), h(CPUB))
        assertEquals(K, Auth.hex(k))
        assertEquals(PROOF, Auth.hex(Auth.pinProof(k, "482913")))
        assertEquals(CONFIRM, Auth.hex(Auth.pcConfirm(k, "482913")))
        assertEquals(TOK, Auth.hex(Auth.tokenOf(k)))
    }

    @Test
    fun phienVaGoiKyKhopVoiMayTinh() {
        val tok = h(TOK)
        val n = ByteArray(16) { it.toByte() }
        val npc = ByteArray(16) { (16 + it).toByte() }
        assertEquals(SESSMAC, Auth.hex(Auth.sessMac(tok, n)))
        val sk = Auth.sessionKey(tok, n, npc)
        assertEquals(SK, Auth.hex(sk))
        assertEquals(PCSESS, Auth.hex(Auth.pcSessMac(sk)))
        val s = PcSession(3000000000L, sk)  // sid > 2^31: kiểm tra đúng kiểu không dấu
        val inner = byteArrayOf('S'.code.toByte(), 1, 2)
        assertEquals(PKT, Auth.hex(s.wrap(inner, inner.size)))
        assertEquals(AUTH, s.httpAuth("GET", "/api/layouts", ByteArray(0)))
    }

    @Test
    fun ecdhHaiCapKhoaNgauNhien() {
        val a = Auth.newKeyPair()
        val b = Auth.newKeyPair()
        assertEquals(65, Auth.pubBytes(a).size)
        assertArrayEquals(Auth.ecdhShared(a, Auth.pubBytes(b)), Auth.ecdhShared(b, Auth.pubBytes(a)))
    }
}

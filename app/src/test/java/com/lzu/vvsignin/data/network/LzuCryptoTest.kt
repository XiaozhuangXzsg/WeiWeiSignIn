package com.lzu.vvsignin.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LzuCryptoTest {

    @Test
    fun roundTripPlainAsciiAndNonAlignedJson() {
        val sample = """{"app_os":2,"name":"320220900001","pwd":"My#Pass!123","device_id":"dev-001"}"""
        val hex = LzuCrypto.encryptToHex(sample)
        assertTrue(hex.matches(Regex("^[0-9a-f]+$")))
        assertEquals(0, hex.length % 32)
        assertEquals(sample, LzuCrypto.decryptHex(hex))
    }

    @Test
    fun roundTripUtf8ChineseAndExactBlockLength() {
        val exact16 = "1234567890abcdef"
        assertEquals(exact16, LzuCrypto.decryptHex(LzuCrypto.encryptToHex(exact16)))

        val cn = """{"code":1,"message":"登录成功","data":{"login_token":"tok"}}"""
        assertEquals(cn, LzuCrypto.decryptHex(LzuCrypto.encryptToHex(cn)))
    }
}

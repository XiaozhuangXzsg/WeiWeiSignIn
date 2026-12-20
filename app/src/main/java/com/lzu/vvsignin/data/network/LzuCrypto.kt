package com.lzu.vvsignin.data.network

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 兰州大学官方移动网关 AES-CBC-NoPadding 加解密工具（零字节填充，key = IV，小写 Hex）。
 */
object LzuCrypto {

    private const val KEY = "QSfg26hg433BV42a"

    fun encryptToHex(plainText: String): String {
        val keyBytes = KEY.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(keyBytes))
        val raw = plainText.toByteArray(Charsets.UTF_8)
        val block = cipher.blockSize
        val padded = if (raw.size % block == 0) {
            raw
        } else {
            raw.copyOf(raw.size + (block - raw.size % block))
        }
        return cipher.doFinal(padded).toLowerHex()
    }

    fun decryptHex(hex: String): String {
        val trimmed = hex.trim()
        require(trimmed.length % 2 == 0) { "无效的十六进制密文长度" }
        val keyBytes = KEY.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(keyBytes))
        val plain = cipher.doFinal(trimmed.hexToBytes())
        var end = plain.size
        while (end > 0 && plain[end - 1] == 0.toByte()) {
            end--
        }
        return String(plain, 0, end, Charsets.UTF_8)
    }

    private fun ByteArray.toLowerHex(): String {
        val chars = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }

    private fun String.hexToBytes(): ByteArray {
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = Character.digit(this[i * 2], 16)
            val lo = Character.digit(this[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "密文包含非法十六进制字符" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

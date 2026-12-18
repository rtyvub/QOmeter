package com.qometer.ble

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Exact Qubo HSP02 BLE AES-128-ECB framing verified against live HSP02 hardware
 * and protocol research documented by scharanruka/qubo10a-plug-local-control.
 */
object PlugCrypto {

    const val KDF_KEY = "NdRgUkXp2s5vByAD"
    const val SPID = "d10e4bfb0153496e8e8bb955f7ebe413"
    const val MURL = "mqtt.platform.quboworld.com:8883"
    const val HURL = "srvc.platform.quboworld.com:443"

    private const val KEY_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val secureRandom = SecureRandom()

    fun generateRandomSecurityKey(length: Int = 16): String = buildString(length) {
        repeat(length) {
            append(KEY_ALPHABET[secureRandom.nextInt(KEY_ALPHABET.length)])
        }
    }

    fun isValidSecurityKey(key: String): Boolean {
        val bytes = key.toByteArray(StandardCharsets.UTF_8)
        return key.isNotEmpty() && bytes.size <= 16
    }

    fun padWithSpacesTo16(raw: ByteArray): ByteArray {
        val rem = raw.size % 16
        if (rem == 0 && raw.isNotEmpty()) return raw
        val target = if (raw.isEmpty()) 16 else raw.size + (16 - rem)
        return ByteArray(target) { idx -> if (idx < raw.size) raw[idx] else ' '.code.toByte() }
    }

    fun aesEcbEncryptHex(keyUtf8: String, plaintext: ByteArray): String {
        val keyBytes = padWithSpacesTo16(keyUtf8.toByteArray(StandardCharsets.UTF_8))
        require(keyBytes.size == 16) {
            "AES-128 key must be <= 16 UTF-8 bytes, got ${keyUtf8.toByteArray(StandardCharsets.UTF_8).size}"
        }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
        val encrypted = cipher.doFinal(padWithSpacesTo16(plaintext))
        return encrypted.toLowercaseHex()
    }

    /** Builds the compact `dd02` relay command JSON: `{"data":"<lowercase_hex>"}`. */
    fun buildRelayFrame(powerOn: Boolean, securityKey: String): ByteArray {
        val powerStr = if (powerOn) "on" else "off"
        val innerJson =
            """{"command":{"devices":{"services":{"lcSwitchControl":{"instanceId":0,"attributes":{"power":"$powerStr"}}}}}}"""
        val cipherHex = aesEcbEncryptHex(securityKey, innerJson.toByteArray(StandardCharsets.UTF_8))
        return """{"data":"$cipherHex"}""".toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Builds the `ee01` provisioning JSON frame.
     * Only `sk` is AES-128-ECB encrypted with [KDF_KEY].
     */
    fun buildProvisionFrame(
        ssid: String,
        password: String,
        securityKey: String,
        uuidFactory: () -> String = { UUID.randomUUID().toString() },
    ): ByteArray {
        val skHex = aesEcbEncryptHex(KDF_KEY, securityKey.toByteArray(StandardCharsets.UTF_8))
        val json = buildString {
            append('{')
            append("\"sk\":\"").append(skHex).append("\",")
            append("\"a\":1,")
            append("\"s\":").append(jsonString(ssid)).append(',')
            append("\"p\":").append(jsonString(password)).append(',')
            append("\"lduid\":\"").append(uuidFactory()).append("\",")
            append("\"guid\":\"").append(uuidFactory()).append("\",")
            append("\"duid\":\"").append(uuidFactory()).append("\",")
            append("\"euid\":\"").append(uuidFactory()).append("\",")
            append("\"spid\":\"").append(SPID).append("\",")
            append("\"uuid\":\"").append(uuidFactory()).append("\",")
            append("\"murl\":\"").append(MURL).append("\",")
            append("\"hurl\":\"").append(HURL).append("\",")
            append("\"ourl\":\"\",")
            append("\"ota-token\":\"\",")
            append("\"atok\":\"\",")
            append("\"rtok\":\"\",")
            append("\"rc\":0")
            append('}')
        }
        return json.toByteArray(StandardCharsets.UTF_8)
    }

    private fun jsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun ByteArray.toLowercaseHex(): String = buildString(size * 2) {
        for (b in this@toLowercaseHex) {
            val v = b.toInt() and 0xFF
            append(HEX_CHARS[v ushr 4])
            append(HEX_CHARS[v and 0x0F])
        }
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

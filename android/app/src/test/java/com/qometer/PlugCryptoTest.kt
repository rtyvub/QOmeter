package com.qometer

import com.qometer.ble.BleScanner
import com.qometer.ble.PlugCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlugCryptoTest {

    @Test
    fun relayOffFrame_matchesLiveStep0Payload() {
        val frame = PlugCrypto.buildRelayFrame(powerOn = false, securityKey = "ABCDEFGHIJKLMNOP")
            .decodeToString()
        val expected =
            """{"data":"ad1e406e45f91ba2ebff55dc8ece1383842ce492b697b6d929d641fc9e6f507e7b4748b904f2d67197aaf2bb15adfc82d0f62dafd6dc019a14d9016319b64f1c669959671af1fd827a5c59fbc4e34534729b1433dda53ec6ba4b45ac29225fef6301fa9fd9073bd9472e027ad4357b07"}"""
        assertEquals(235, frame.length)
        assertEquals(expected, frame)
    }

    @Test
    fun relayOnFrame_matchesLiveStep0Payload() {
        val frame = PlugCrypto.buildRelayFrame(powerOn = true, securityKey = "ABCDEFGHIJKLMNOP")
            .decodeToString()
        val expected =
            """{"data":"ad1e406e45f91ba2ebff55dc8ece1383842ce492b697b6d929d641fc9e6f507e7b4748b904f2d67197aaf2bb15adfc82d0f62dafd6dc019a14d9016319b64f1c669959671af1fd827a5c59fbc4e34534fb7961b0323bafb6bd48eb12a2d6af0679a7a70f57219ea07a3f2cc82a4cf6c4"}"""
        assertEquals(235, frame.length)
        assertEquals(expected, frame)
    }

    @Test
    fun provisionFrame_encryptsSkWithKdfKeyAndMatchesExpectedStructure() {
        var counter = 0
        val frame = PlugCrypto.buildProvisionFrame(
            ssid = "TestHomeWiFi",
            password = "secret",
            securityKey = "ABCDEFGHIJKLMNOP",
            uuidFactory = { "00000000-0000-0000-0000-00000000000${++counter}" },
        ).decodeToString()

        val expectedSk = PlugCrypto.aesEcbEncryptHex(PlugCrypto.KDF_KEY, "ABCDEFGHIJKLMNOP".encodeToByteArray())
        assertTrue(frame.contains("\"sk\":\"$expectedSk\""))
        assertTrue(frame.contains("\"s\":\"TestHomeWiFi\""))
        assertTrue(frame.contains("\"atok\":\"\""))
        assertTrue(frame.contains("\"rc\":0"))
    }

    @Test
    fun randomSecurityKey_is16AsciiBytes() {
        val key = PlugCrypto.generateRandomSecurityKey()
        assertEquals(16, key.length)
        assertTrue(PlugCrypto.isValidSecurityKey(key))
    }

    @Test
    fun scannerNameFilter_matchesBothProvisionedAndPairingNamesWithoutOui() {
        assertTrue(BleScanner.isQuboPlugName("*QBO_P_AABBCCDDEEFF"))
        assertTrue(BleScanner.isQuboPlugName("QUBO_P_AABBCCDDEEFF"))
        assertTrue(BleScanner.isQuboPlugName("QBO_P_112233445566"))
        assertFalse(BleScanner.isQuboPlugName("OPPO Enco Buds3 Pro"))
        assertFalse(BleScanner.isQuboPlugName(null))
    }
}

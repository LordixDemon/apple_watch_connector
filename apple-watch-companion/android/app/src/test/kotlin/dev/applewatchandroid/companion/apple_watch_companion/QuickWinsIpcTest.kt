package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickWinsIpcTest {
    private class MapKeyValueSource(private val values: Map<String, Any?>) : KeyValueSource {
        override fun containsKey(key: String): Boolean = values.containsKey(key)
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            values[key] as? Boolean ?: defaultValue
        override fun getInt(key: String): Int = (values[key] as? Number)?.toInt() ?: 0
        override fun getLong(key: String): Long = (values[key] as? Number)?.toLong() ?: 0L
        override fun getDouble(key: String): Double = (values[key] as? Number)?.toDouble() ?: 0.0
        override fun getString(key: String): String? = values[key] as? String
        override fun getScalar(key: String): Any? = BridgeStateProjection.sanitizeScalar(values[key])
        override fun getByteArray(key: String): ByteArray? = values[key] as? ByteArray
        override fun getIntArray(key: String): IntArray? = values[key] as? IntArray
        @Suppress("UNCHECKED_CAST")
        override fun getStringArray(key: String): Array<String>? = values[key] as? Array<String>
        @Suppress("UNCHECKED_CAST")
        override fun getStringArrayList(key: String): List<String>? = values[key] as? List<String>
        @Suppress("UNCHECKED_CAST")
        override fun getSource(key: String): KeyValueSource? =
            (values[key] as? Map<String, Any?>)?.let(::MapKeyValueSource)
        @Suppress("UNCHECKED_CAST")
        override fun getSourceList(key: String): List<KeyValueSource>? =
            (values[key] as? List<Map<String, Any?>>)?.map(::MapKeyValueSource)
        override fun keySet(): Set<String> = values.keys
    }

    @Test
    fun companionBridgeContractExposesQuickWinsMethodsAndArgKeys() {
        for (method in listOf(
            "resetSoftwareUpdateCheckpoint",
            "acceptSoftwareUpdateTerms",
            "readSoftwareUpdateTerms",
            "rebootWatch",
            "listWatchSysdiagnose",
            "collectWatchSysdiagnose",
            "clockAlarmAction",
        )) {
            assertTrue("missing method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        for (key in listOf("action", "pairId", "epoch", "build", "label", "alarmId", "security")) {
            assertTrue("missing stringArgKey $key", key in CompanionBridgeContract.stringArgKeys)
        }
        for (key in listOf("enabled", "hidden")) {
            assertTrue("missing booleanArgKey $key", key in CompanionBridgeContract.booleanArgKeys)
        }
        for (key in listOf("hour", "minute", "days")) {
            assertTrue("missing intArgKey $key", key in CompanionBridgeContract.intArgKeys)
        }
    }

    @Test
    fun projectsDevicePropertiesWifiMetadataAndBoundedSysdiagnoseInventory() {
        val rawArchives = buildList {
            add("../evil.tar.gz")
            add("/var/mobile/sysdiagnose_abs.tar.gz")
            add("bad\\slash.tar.gz")
            add("bad\nnewline.tar.gz")
            add("sysdiagnose_bad..dots.tar.gz")
            add("non_ascii_é.tar.gz")
            add("a".repeat(201))
            for (i in 1..70) {
                add("sysdiagnose_2026.04.19_${i.toString().padStart(2, '0')}.tar.gz")
            }
        }
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "serialNumber" to "G99ABCD12345",
                    "bluetoothAddress" to "aa:bb:cc:dd:ee:ff",
                    "wifiAddress" to "11:22:33:44:55:66",
                    "wifiSavedSecurity" to "WPA3_SAE",
                    "wifiSavedHidden" to true,
                    "sysdiagnoseObservedAt" to 1_750_000_000_000L,
                    "sysdiagnoseEntryCount" to 70,
                    "sysdiagnoseArchives" to rawArchives,
                ),
            ),
        )

        assertEquals("G99ABCD12345", state["serialNumber"])
        assertEquals("aa:bb:cc:dd:ee:ff", state["bluetoothAddress"])
        assertEquals("11:22:33:44:55:66", state["wifiAddress"])
        assertEquals("WPA3_SAE", state["wifiSavedSecurity"])
        assertEquals(true, state["wifiSavedHidden"])
        assertEquals(1_750_000_000_000L, state["sysdiagnoseObservedAt"])
        assertEquals(70, state["sysdiagnoseEntryCount"])

        @Suppress("UNCHECKED_CAST")
        val archives = state["sysdiagnoseArchives"] as List<String>
        assertEquals(BridgeStateProjection.MAX_SYSDIAGNOSE_ARCHIVES, archives.size)
        assertEquals("sysdiagnose_2026.04.19_01.tar.gz", archives.first())
        assertEquals("sysdiagnose_2026.04.19_64.tar.gz", archives.last())
        assertTrue(archives.none { it.contains("..") || it.contains('/') || it.contains('\\') })

        // Reject oversized, blank, control-character, and non-ASCII bounded strings.
        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "serialNumber" to "bad\nserial",
                    "bluetoothAddress" to "A".repeat(65),
                    "wifiAddress" to "   ",
                    "wifiSavedSecurity" to "WPA3_é",
                    "sysdiagnoseObservedAt" to -1L,
                    "sysdiagnoseEntryCount" to -5,
                ),
            ),
        )
        assertFalse(rejected.containsKey("serialNumber"))
        assertFalse(rejected.containsKey("bluetoothAddress"))
        assertFalse(rejected.containsKey("wifiAddress"))
        assertFalse(rejected.containsKey("wifiSavedSecurity"))
        assertFalse(rejected.containsKey("sysdiagnoseObservedAt"))
        assertFalse(rejected.containsKey("sysdiagnoseEntryCount"))
        assertFalse(rejected.containsKey("sysdiagnoseArchives"))
    }

    @Test
    fun projectsBoundedSoftwareUpdateTermsResponse() {
        val sample = "Apple watchOS Software License Agreement".toByteArray(Charsets.UTF_8)
        val ok = BridgeStateProjection.fromResponseSource(
            "req-terms-1",
            "OK",
            MapKeyValueSource(mapOf("termsUtf8" to sample)),
        )
        assertEquals("req-terms-1", ok["requestId"])
        assertEquals("OK", ok["status"])
        assertArrayEquals(sample, ok["termsUtf8"] as ByteArray)

        val exactLimit = ByteArray(BridgeStateProjection.MAX_SOFTWARE_UPDATE_TERMS_BYTES) { 'A'.code.toByte() }
        val atLimit = BridgeStateProjection.fromResponseSource(
            "req-terms-2",
            "OK",
            MapKeyValueSource(mapOf("termsUtf8" to exactLimit)),
        )
        assertArrayEquals(exactLimit, atLimit["termsUtf8"] as ByteArray)

        val oversized = ByteArray(BridgeStateProjection.MAX_SOFTWARE_UPDATE_TERMS_BYTES + 1) { 'A'.code.toByte() }
        val tooLarge = BridgeStateProjection.fromResponseSource(
            "req-terms-3",
            "OK",
            MapKeyValueSource(mapOf("termsUtf8" to oversized)),
        )
        assertFalse(tooLarge.containsKey("termsUtf8"))

        val empty = BridgeStateProjection.fromResponseSource(
            "req-terms-4",
            "OK",
            MapKeyValueSource(mapOf("termsUtf8" to ByteArray(0))),
        )
        assertFalse(empty.containsKey("termsUtf8"))
    }
}

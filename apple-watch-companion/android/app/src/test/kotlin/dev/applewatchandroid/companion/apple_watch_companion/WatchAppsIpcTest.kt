package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAppsIpcTest {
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
    fun companionBridgeContractExposesWatchAppsMethodsAndBundleIdArg() {
        for (method in listOf(
            "getWatchApps",
            "refreshWatchApps",
            "uninstallWatchApp",
            "installSystemWatchApp",
        )) {
            assertTrue("missing method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        assertTrue("missing bundleId arg key", "bundleId" in CompanionBridgeContract.stringArgKeys)
    }

    @Test
    fun projectsAppManagementFeatureAndCompactWatchAppsMetadata() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppsObservedAt" to 1_750_000_000_000L,
                    "watchAppsRevision" to 7L,
                    "watchAppsCount" to 24,
                    "watchAppsAvailableSystemCount" to 3,
                    "watchAppsRemovabilityObserved" to true,
                    "watchAppsComplete" to true,
                    "watchAppsPair" to pair,
                    "watchAppsEpoch" to epoch,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["appManagement"])
        assertEquals(1_750_000_000_000L, state["watchAppsObservedAt"])
        assertEquals(7L, state["watchAppsRevision"])
        assertEquals(24, state["watchAppsCount"])
        assertEquals(3, state["watchAppsAvailableSystemCount"])
        assertEquals(true, state["watchAppsRemovabilityObserved"])
        assertEquals(true, state["watchAppsComplete"])
        assertEquals(pair, state["watchAppsPair"])
        assertEquals(epoch, state["watchAppsEpoch"])

        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppsObservedAt" to -1L,
                    "watchAppsRevision" to -2L,
                    "watchAppsCount" to -3,
                    "watchAppsAvailableSystemCount" to -4,
                    "watchAppsPair" to "bad\npair",
                    "watchAppsEpoch" to "A".repeat(65),
                ),
            ),
        )
        assertFalse(rejected.containsKey("watchAppsObservedAt"))
        assertFalse(rejected.containsKey("watchAppsRevision"))
        assertFalse(rejected.containsKey("watchAppsCount"))
        assertFalse(rejected.containsKey("watchAppsAvailableSystemCount"))
        assertFalse(rejected.containsKey("watchAppsPair"))
        assertFalse(rejected.containsKey("watchAppsEpoch"))
    }

    @Test
    fun decodesWatchAppsUtf8StrictlyAndRejectsInvalidOrOversizedPayloads() {
        val sampleJson = """{"version":1,"installed":[{"bundleId":"com.example.app","name":"Тест 应用 앱"}]}"""
        val ok = BridgeStateProjection.fromResponseSource(
            "req-apps-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchAppsUtf8" to sampleJson.toByteArray(Charsets.UTF_8),
                    "watchAppsLive" to true,
                    "watchAppsRevision" to 5L,
                    "watchAppsObservedAt" to 1_750_000_000_000L,
                ),
            ),
        )
        assertEquals(sampleJson, ok["watchAppsJson"])
        assertEquals(true, ok["watchAppsLive"])
        assertEquals(5L, ok["watchAppsRevision"])
        assertEquals(1_750_000_000_000L, ok["watchAppsObservedAt"])

        // Exact 256 KiB boundary succeeds.
        val exactLimit = ByteArray(BridgeStateProjection.MAX_WATCH_APPS_BYTES) { 'a'.code.toByte() }
        val atLimit = BridgeStateProjection.fromResponseSource(
            "req-apps-2",
            "OK",
            MapKeyValueSource(mapOf("watchAppsUtf8" to exactLimit)),
        )
        assertEquals(BridgeStateProjection.MAX_WATCH_APPS_BYTES, (atLimit["watchAppsJson"] as String).length)

        // 256 KiB + 1 byte is rejected fail-closed.
        val oversized = ByteArray(BridgeStateProjection.MAX_WATCH_APPS_BYTES + 1) { 'a'.code.toByte() }
        val tooLarge = BridgeStateProjection.fromResponseSource(
            "req-apps-3",
            "OK",
            MapKeyValueSource(mapOf("watchAppsUtf8" to oversized)),
        )
        assertFalse(tooLarge.containsKey("watchAppsJson"))

        // Empty payload is omitted.
        val empty = BridgeStateProjection.fromResponseSource(
            "req-apps-4",
            "OK",
            MapKeyValueSource(mapOf("watchAppsUtf8" to ByteArray(0))),
        )
        assertFalse(empty.containsKey("watchAppsJson"))

        // Invalid UTF-8 bytes fail closed and omit watchAppsJson (never emitting U+FFFD replacement chars).
        val invalidUtf8 = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D)
        val malformed = BridgeStateProjection.fromResponseSource(
            "req-apps-5",
            "OK",
            MapKeyValueSource(mapOf("watchAppsUtf8" to invalidUtf8, "watchAppsLive" to false)),
        )
        assertFalse(malformed.containsKey("watchAppsJson"))
        assertEquals(false, malformed["watchAppsLive"])
    }
}

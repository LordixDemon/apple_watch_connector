package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAppPreferencesIpcTest {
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
    fun companionBridgeContractExposesWatchAppPreferencesMethodsAndStringArgs() {
        for (method in listOf(
            "getWatchAppPreferences",
            "updateWatchAppPreferences",
        )) {
            assertTrue("missing method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        for (arg in listOf("pairId", "epoch", "payloadJson")) {
            assertTrue("missing arg key $arg", arg in CompanionBridgeContract.stringArgKeys)
        }
    }

    @Test
    fun projectsAppLayoutFeatureAndCompactWatchAppPrefsMetadata() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppPrefsObservedAt" to 1_766_700_000_000L,
                    "watchAppPrefsRevision" to 5L,
                    "watchAppPrefsIconCount" to 24,
                    "watchAppPrefsFavoritesCount" to 8,
                    "watchAppPrefsAppStoreReady" to true,
                    "watchAppPrefsPair" to pair,
                    "watchAppPrefsEpoch" to epoch,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["appLayout"])
        assertEquals(1_766_700_000_000L, state["watchAppPrefsObservedAt"])
        assertEquals(5L, state["watchAppPrefsRevision"])
        assertEquals(24, state["watchAppPrefsIconCount"])
        assertEquals(8, state["watchAppPrefsFavoritesCount"])
        assertEquals(true, state["watchAppPrefsAppStoreReady"])
        assertEquals(pair, state["watchAppPrefsPair"])
        assertEquals(epoch, state["watchAppPrefsEpoch"])

        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppPrefsObservedAt" to -1L,
                    "watchAppPrefsRevision" to 9_007_199_254_740_993L,
                    "watchAppPrefsIconCount" to -3,
                    "watchAppPrefsFavoritesCount" to -1,
                    "watchAppPrefsPair" to "bad\npair",
                    "watchAppPrefsEpoch" to "A".repeat(65),
                ),
            ),
        )
        assertFalse(rejected.containsKey("watchAppPrefsObservedAt"))
        assertFalse(rejected.containsKey("watchAppPrefsRevision"))
        assertFalse(rejected.containsKey("watchAppPrefsIconCount"))
        assertFalse(rejected.containsKey("watchAppPrefsFavoritesCount"))
        assertFalse(rejected.containsKey("watchAppPrefsPair"))
        assertFalse(rejected.containsKey("watchAppPrefsEpoch"))
    }

    @Test
    fun decodesWatchAppPrefsUtf8StrictlyAndRejectsInvalidOrOversizedPayloads() {
        val sampleJson = """{"version":1,"appStore":{"observed":true,"activeDsidPresent":true,"autoDownloadsEnabled":false,"autoUpdatesEnabled":true}}"""
        val ok = BridgeStateProjection.fromResponseSource(
            "req-prefs-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchAppPrefsUtf8" to sampleJson.toByteArray(Charsets.UTF_8),
                    "watchAppPrefsLive" to true,
                    "watchAppPrefsRevision" to 5L,
                    "watchAppPrefsObservedAt" to 1_766_700_000_000L,
                ),
            ),
        )
        assertEquals(sampleJson, ok["watchAppPrefsJson"])
        assertEquals(true, ok["watchAppPrefsLive"])
        assertEquals(5L, ok["watchAppPrefsRevision"])
        assertEquals(1_766_700_000_000L, ok["watchAppPrefsObservedAt"])

        // Exact 256 KiB boundary succeeds.
        val exactLimit = ByteArray(BridgeStateProjection.MAX_WATCH_APP_PREFS_BYTES) { 'a'.code.toByte() }
        val atLimit = BridgeStateProjection.fromResponseSource(
            "req-prefs-2",
            "OK",
            MapKeyValueSource(mapOf("watchAppPrefsUtf8" to exactLimit)),
        )
        assertEquals(BridgeStateProjection.MAX_WATCH_APP_PREFS_BYTES, (atLimit["watchAppPrefsJson"] as String).length)

        // 256 KiB + 1 byte is rejected fail-closed.
        val oversized = ByteArray(BridgeStateProjection.MAX_WATCH_APP_PREFS_BYTES + 1) { 'a'.code.toByte() }
        val tooLarge = BridgeStateProjection.fromResponseSource(
            "req-prefs-3",
            "OK",
            MapKeyValueSource(mapOf("watchAppPrefsUtf8" to oversized)),
        )
        assertFalse(tooLarge.containsKey("watchAppPrefsJson"))

        // Empty payload is omitted.
        val empty = BridgeStateProjection.fromResponseSource(
            "req-prefs-4",
            "OK",
            MapKeyValueSource(mapOf("watchAppPrefsUtf8" to ByteArray(0))),
        )
        assertFalse(empty.containsKey("watchAppPrefsJson"))

        // Invalid UTF-8 bytes fail closed and omit watchAppPrefsJson (no U+FFFD replacement chars).
        val invalidUtf8 = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D)
        val malformed = BridgeStateProjection.fromResponseSource(
            "req-prefs-5",
            "OK",
            MapKeyValueSource(mapOf("watchAppPrefsUtf8" to invalidUtf8, "watchAppPrefsLive" to false)),
        )
        assertFalse(malformed.containsKey("watchAppPrefsJson"))
        assertEquals(false, malformed["watchAppPrefsLive"])
    }
}

package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchStorageIpcTest {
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
    fun companionBridgeContractExposesWatchStorageMethodsAndStringArgs() {
        for (method in listOf(
            "getWatchStorage",
            "refreshWatchStorage",
            "purgeWatchStorageCache",
        )) {
            assertTrue("missing method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        for (arg in listOf("pairId", "epoch", "bundleId")) {
            assertTrue("missing arg key $arg", arg in CompanionBridgeContract.stringArgKeys)
        }
    }

    @Test
    fun projectsAppStorageFeatureAndCompactWatchStorageMetadata() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchStorageObservedAt" to 1_766_690_000_000L,
                    "watchStorageRevision" to 4L,
                    "watchStorageCapacityBytes" to 34_359_738_368L,
                    "watchStorageUsedBytes" to 12_884_901_888L,
                    "watchStorageAvailableBytes" to 21_474_836_480L,
                    "watchStorageAppCount" to 19,
                    "watchStoragePair" to pair,
                    "watchStorageEpoch" to epoch,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["appStorage"])
        assertEquals(1_766_690_000_000L, state["watchStorageObservedAt"])
        assertEquals(4L, state["watchStorageRevision"])
        assertEquals(34_359_738_368L, state["watchStorageCapacityBytes"])
        assertEquals(12_884_901_888L, state["watchStorageUsedBytes"])
        assertEquals(21_474_836_480L, state["watchStorageAvailableBytes"])
        assertEquals(19, state["watchStorageAppCount"])
        assertEquals(pair, state["watchStoragePair"])
        assertEquals(epoch, state["watchStorageEpoch"])

        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchStorageObservedAt" to -1L,
                    "watchStorageRevision" to -2L,
                    "watchStorageCapacityBytes" to 9_007_199_254_740_993L,
                    "watchStorageUsedBytes" to -5L,
                    "watchStorageAvailableBytes" to -6L,
                    "watchStorageAppCount" to -3,
                    "watchStoragePair" to "bad\npair",
                    "watchStorageEpoch" to "A".repeat(65),
                ),
            ),
        )
        assertFalse(rejected.containsKey("watchStorageObservedAt"))
        assertFalse(rejected.containsKey("watchStorageRevision"))
        assertFalse(rejected.containsKey("watchStorageCapacityBytes"))
        assertFalse(rejected.containsKey("watchStorageUsedBytes"))
        assertFalse(rejected.containsKey("watchStorageAvailableBytes"))
        assertFalse(rejected.containsKey("watchStorageAppCount"))
        assertFalse(rejected.containsKey("watchStoragePair"))
        assertFalse(rejected.containsKey("watchStorageEpoch"))
    }

    @Test
    fun decodesWatchStorageUtf8StrictlyAndRejectsInvalidOrOversizedPayloads() {
        val sampleJson = """{"version":1,"apps":[{"bundleId":"com.apple.NanoMusic","name":"Музыка 音乐 음악"}]}"""
        val ok = BridgeStateProjection.fromResponseSource(
            "req-storage-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchStorageUtf8" to sampleJson.toByteArray(Charsets.UTF_8),
                    "watchStorageLive" to true,
                    "watchStorageRevision" to 3L,
                    "watchStorageObservedAt" to 1_766_690_000_000L,
                ),
            ),
        )
        assertEquals(sampleJson, ok["watchStorageJson"])
        assertEquals(true, ok["watchStorageLive"])
        assertEquals(3L, ok["watchStorageRevision"])
        assertEquals(1_766_690_000_000L, ok["watchStorageObservedAt"])

        // Exact 256 KiB boundary succeeds.
        val exactLimit = ByteArray(BridgeStateProjection.MAX_WATCH_STORAGE_BYTES) { 'a'.code.toByte() }
        val atLimit = BridgeStateProjection.fromResponseSource(
            "req-storage-2",
            "OK",
            MapKeyValueSource(mapOf("watchStorageUtf8" to exactLimit)),
        )
        assertEquals(BridgeStateProjection.MAX_WATCH_STORAGE_BYTES, (atLimit["watchStorageJson"] as String).length)

        // 256 KiB + 1 byte is rejected fail-closed.
        val oversized = ByteArray(BridgeStateProjection.MAX_WATCH_STORAGE_BYTES + 1) { 'a'.code.toByte() }
        val tooLarge = BridgeStateProjection.fromResponseSource(
            "req-storage-3",
            "OK",
            MapKeyValueSource(mapOf("watchStorageUtf8" to oversized)),
        )
        assertFalse(tooLarge.containsKey("watchStorageJson"))

        // Empty payload is omitted.
        val empty = BridgeStateProjection.fromResponseSource(
            "req-storage-4",
            "OK",
            MapKeyValueSource(mapOf("watchStorageUtf8" to ByteArray(0))),
        )
        assertFalse(empty.containsKey("watchStorageJson"))

        // Invalid UTF-8 bytes fail closed and omit watchStorageJson (never emitting U+FFFD replacement chars).
        val invalidUtf8 = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D)
        val malformed = BridgeStateProjection.fromResponseSource(
            "req-storage-5",
            "OK",
            MapKeyValueSource(mapOf("watchStorageUtf8" to invalidUtf8, "watchStorageLive" to false)),
        )
        assertFalse(malformed.containsKey("watchStorageJson"))
        assertEquals(false, malformed["watchStorageLive"])
    }
}

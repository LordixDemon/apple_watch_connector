package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchWalletIpcTest {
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
    fun bridgeContractExposesAll9AndroidWalletMethodsExcludesDesktopPathAndWipesChunk() {
        val expectedAndroidMethods = listOf(
            "getWatchWalletState",
            "refreshWatchWallet",
            "beginWatchWalletPassUpload",
            "appendWatchWalletPassUpload",
            "finishWatchWalletPassUpload",
            "cancelWatchWalletPassUpload",
            "removeWatchWalletPass",
            "getWatchReadinessState",
            "refreshWatchReadiness",
        )
        assertEquals(9, expectedAndroidMethods.size)
        for (method in expectedAndroidMethods) {
            assertTrue("missing Android Wallet method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        // Desktop-only local path fast-path must NEVER be allowed over Android Binder IPC.
        assertFalse(
            "Desktop-only stageWatchWalletPassFromPath must not be in Android allowedBridgeMethods",
            "stageWatchWalletPassFromPath" in CompanionBridgeContract.allowedBridgeMethods,
        )

        for (key in listOf("uniqueId", "uploadId", "sha256", "pairId", "epoch")) {
            assertTrue("missing stringArgKey $key", key in CompanionBridgeContract.stringArgKeys)
        }
        for (key in listOf("byteOffset", "totalBytes")) {
            assertTrue("missing longArgKey $key", key in CompanionBridgeContract.longArgKeys)
        }
        assertTrue("chunk must be in byteArrayArgKeys", "chunk" in CompanionBridgeContract.byteArrayArgKeys)
        assertTrue("chunk must be in wipedByteArrayArgKeys", "chunk" in CompanionBridgeContract.wipedByteArrayArgKeys)

        val chunkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x7F)
        val backing = mutableMapOf<String, Any?>(
            "chunk" to chunkBytes,
            "uniqueId" to "AAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        )
        val preCollected = CompanionBridgeContract.collectWipedByteArraysFrom { key -> backing[key] as? ByteArray }
        CompanionBridgeContract.wipeAndStripSensitiveArgs(
            preCollected,
            { key -> backing[key] as? ByteArray },
            { key -> backing.remove(key) },
        )
        assertArrayEquals("chunk bytes must be zeroed in place", ByteArray(chunkBytes.size), chunkBytes)
        assertFalse(backing.containsKey("chunk"))
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAA=", backing["uniqueId"])
    }

    @Test
    fun projectsWatchWalletFeatureAndFlatCamelCaseMetadataFailClosed() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchWalletSeq" to 3L,
                    "watchWalletPair" to pair,
                    "watchWalletEpoch" to epoch,
                    "watchWalletRevision" to 3L,
                    "watchWalletObservedAt" to 1_765_000_000_000L,
                    "watchWalletSyncPhase" to "SYNCED",
                    "watchWalletReconciled" to true,
                    "watchWalletPassCount" to 2,
                    "watchReadinessSeq" to 5L,
                    "watchReadinessPair" to pair,
                    "watchReadinessEpoch" to epoch,
                    "watchReadinessRevision" to 5L,
                    "watchReadinessObservedAt" to 1_765_000_001_000L,
                    "watchReadinessPasscodeKnown" to true,
                    "watchReadinessHasPasscodeSet" to true,
                    "watchReadinessProxyAck" to true,
                    "watchReadinessLastProbeAt" to 1_765_000_002_000L,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["watchWallet"])
        assertEquals(3L, state["watchWalletSeq"])
        assertEquals(pair, state["watchWalletPair"])
        assertEquals(epoch, state["watchWalletEpoch"])
        assertEquals(3L, state["watchWalletRevision"])
        assertEquals(1_765_000_000_000L, state["watchWalletObservedAt"])
        assertEquals("SYNCED", state["watchWalletSyncPhase"])
        assertEquals(true, state["watchWalletReconciled"])
        assertEquals(2, state["watchWalletPassCount"])

        assertEquals(5L, state["watchReadinessSeq"])
        assertEquals(pair, state["watchReadinessPair"])
        assertEquals(epoch, state["watchReadinessEpoch"])
        assertEquals(5L, state["watchReadinessRevision"])
        assertEquals(1_765_000_001_000L, state["watchReadinessObservedAt"])
        assertEquals(true, state["watchReadinessPasscodeKnown"])
        assertEquals(true, state["watchReadinessHasPasscodeSet"])
        assertEquals(true, state["watchReadinessProxyAck"])
        assertEquals(1_765_000_002_000L, state["watchReadinessLastProbeAt"])

        // Invalid sync phases, negative values, and control characters fail closed.
        val invalid = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to false,
                    "watchWalletSeq" to -1L,
                    "watchWalletSyncPhase" to "INVALID_PHASE",
                    "watchWalletPassCount" to -3,
                    "watchWalletPair" to "bad\npair",
                    "watchReadinessRevision" to -2L,
                    "watchReadinessLastProbeAt" to -5L,
                    "watchReadinessEpoch" to "E".repeat(65),
                ),
            ),
        )
        assertFalse(invalid.containsKey("watchWalletSeq"))
        assertFalse(invalid.containsKey("watchWalletSyncPhase"))
        assertFalse(invalid.containsKey("watchWalletPassCount"))
        assertFalse(invalid.containsKey("watchWalletPair"))
        assertFalse(invalid.containsKey("watchReadinessRevision"))
        assertFalse(invalid.containsKey("watchReadinessLastProbeAt"))
        assertFalse(invalid.containsKey("watchReadinessEpoch"))
    }

    @Test
    fun projectsWatchWalletAndReadinessResponsesWithFailClosedCapsAndUtf8Checks() {
        val walletJson = """{"schemaVersion":1,"syncPhase":"SYNCED","passes":[]}"""
        val readinessJson = """{"schemaVersion":1,"passcodeKnown":true,"applePayEndpointReachable":true}"""

        val ok = BridgeStateProjection.fromResponseSource(
            "req-wallet-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "accepted" to true,
                    "watchWalletUtf8" to walletJson.toByteArray(Charsets.UTF_8),
                    "watchWalletLive" to true,
                    "watchWalletRevision" to 4L,
                    "watchWalletObservedAt" to 1_765_000_010_000L,
                    "watchReadinessUtf8" to readinessJson.toByteArray(Charsets.UTF_8),
                    "watchReadinessLive" to false,
                    "watchReadinessRevision" to 7L,
                    "watchReadinessObservedAt" to 1_765_000_011_000L,
                ),
            ),
        )
        assertEquals("req-wallet-1", ok["requestId"])
        assertEquals("OK", ok["status"])
        assertEquals(true, ok["accepted"])
        assertEquals(walletJson, ok["watchWalletJson"])
        assertEquals(true, ok["watchWalletLive"])
        assertEquals(4L, ok["watchWalletRevision"])
        assertEquals(1_765_000_010_000L, ok["watchWalletObservedAt"])
        assertEquals(readinessJson, ok["watchReadinessJson"])
        assertEquals(false, ok["watchReadinessLive"])
        assertEquals(7L, ok["watchReadinessRevision"])
        assertEquals(1_765_000_011_000L, ok["watchReadinessObservedAt"])

        // Oversized and malformed UTF-8 payloads fail closed.
        val bad = BridgeStateProjection.fromResponseSource(
            "req-wallet-2",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchWalletUtf8" to ByteArray(BridgeStateProjection.MAX_WATCH_WALLET_BYTES + 1) { 'a'.code.toByte() },
                    "watchReadinessUtf8" to ByteArray(BridgeStateProjection.MAX_WATCH_READINESS_BYTES + 1) { 'b'.code.toByte() },
                ),
            ),
        )
        assertFalse(bad.containsKey("watchWalletJson"))
        assertFalse(bad.containsKey("watchReadinessJson"))

        val badUtf8 = BridgeStateProjection.fromResponseSource(
            "req-wallet-3",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchWalletUtf8" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
                    "watchReadinessUtf8" to byteArrayOf(0xC0.toByte(), 0xAF.toByte()),
                ),
            ),
        )
        assertFalse(badUtf8.containsKey("watchWalletJson"))
        assertFalse(badUtf8.containsKey("watchReadinessJson"))
    }
}

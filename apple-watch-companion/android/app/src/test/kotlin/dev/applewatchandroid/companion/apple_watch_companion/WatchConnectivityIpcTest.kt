package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchConnectivityIpcTest {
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
    fun bridgeContractExposesAndroidM5MethodsAndExcludesDesktopRotateMethod() {
        for (method in listOf(
            "getWatchConnectivityState",
            "approveWatchConnectivityPlugin",
            "revokeWatchConnectivityPlugin",
        )) {
            assertTrue(
                "missing Android M5 method $method",
                method in CompanionBridgeContract.allowedBridgeMethods,
            )
        }
        // Desktop-only token rotation must NEVER be exposed on Android Binder bridge.
        assertFalse(
            "rotateWatchConnectivityToken must be Desktop-only",
            "rotateWatchConnectivityToken" in CompanionBridgeContract.allowedBridgeMethods,
        )

        for (argKey in listOf(
            "androidPackage",
            "certSha256",
            "watchAppBundleId",
            "bindingId",
            "displayName",
        )) {
            assertTrue(
                "missing M5 stringArgKey $argKey",
                argKey in CompanionBridgeContract.stringArgKeys,
            )
        }
    }

    @Test
    fun projectsWatchConnectivityFeatureAndCompactMetadataFailClosed() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchConnectivityPair" to pair,
                    "watchConnectivityEpoch" to epoch,
                    "watchConnectivityRevision" to 5L,
                    "watchConnectivityObservedAt" to 1_766_720_000_000L,
                    "watchConnectivityDaemonReady" to true,
                    "watchConnectivityReachableCount" to 2,
                    "watchConnectivityBindingCount" to 3,
                    "watchConnectivityPendingApprovalCount" to 1,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["watchConnectivity"])
        assertEquals(pair, state["watchConnectivityPair"])
        assertEquals(epoch, state["watchConnectivityEpoch"])
        assertEquals(5L, state["watchConnectivityRevision"])
        assertEquals(1_766_720_000_000L, state["watchConnectivityObservedAt"])
        assertEquals(true, state["watchConnectivityDaemonReady"])
        assertEquals(2, state["watchConnectivityReachableCount"])
        assertEquals(3, state["watchConnectivityBindingCount"])
        assertEquals(1, state["watchConnectivityPendingApprovalCount"])

        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to false,
                    "watchConnectivityPair" to "bad\npair",
                    "watchConnectivityRevision" to -1L,
                    "watchConnectivityObservedAt" to -10L,
                    "watchConnectivityReachableCount" to -1,
                    "watchConnectivityBindingCount" to -2,
                    "watchConnectivityPendingApprovalCount" to -3,
                ),
            ),
        )
        assertFalse(rejected.containsKey("watchConnectivityPair"))
        assertFalse(rejected.containsKey("watchConnectivityRevision"))
        assertFalse(rejected.containsKey("watchConnectivityObservedAt"))
        assertFalse(rejected.containsKey("watchConnectivityReachableCount"))
        assertFalse(rejected.containsKey("watchConnectivityBindingCount"))
        assertFalse(rejected.containsKey("watchConnectivityPendingApprovalCount"))
    }

    @Test
    fun decodesWatchConnectivityUtf8StrictlyWithin64KiBAndForwardsBindingFields() {
        val wcJson = """{"version":1,"pair":"11111111-1111-4111-8111-111111111111","daemonReady":true}"""
        val ok = BridgeStateProjection.fromResponseSource(
            "req-m5-1",
            "APPROVED",
            MapKeyValueSource(
                mapOf(
                    "watchConnectivityUtf8" to wcJson.toByteArray(Charsets.UTF_8),
                    "watchConnectivityLive" to true,
                    "watchConnectivityRevision" to 4L,
                    "watchConnectivityObservedAt" to 1_766_720_000_000L,
                    "bindingId" to "33333333-3333-4333-8333-333333333333",
                    "watchAppBundleId" to "com.example.DemoWatch",
                    "displayName" to "Demo Plugin",
                ),
            ),
        )
        assertEquals(wcJson, ok["watchConnectivityJson"])
        assertEquals(true, ok["watchConnectivityLive"])
        assertEquals(4L, ok["watchConnectivityRevision"])
        assertEquals(1_766_720_000_000L, ok["watchConnectivityObservedAt"])
        assertEquals("33333333-3333-4333-8333-333333333333", ok["bindingId"])
        assertEquals("com.example.DemoWatch", ok["watchAppBundleId"])
        assertEquals("Demo Plugin", ok["displayName"])

        val exact64k = ByteArray(BridgeStateProjection.MAX_WATCH_CONNECTIVITY_BYTES) { 'a'.code.toByte() }
        val over64k = ByteArray(BridgeStateProjection.MAX_WATCH_CONNECTIVITY_BYTES + 1) { 'a'.code.toByte() }
        assertEquals(
            BridgeStateProjection.MAX_WATCH_CONNECTIVITY_BYTES,
            (BridgeStateProjection.fromResponseSource(
                "req-m5-2",
                "OK",
                MapKeyValueSource(mapOf("watchConnectivityUtf8" to exact64k)),
            )["watchConnectivityJson"] as String).length,
        )
        assertFalse(
            BridgeStateProjection.fromResponseSource(
                "req-m5-3",
                "OK",
                MapKeyValueSource(mapOf("watchConnectivityUtf8" to over64k)),
            ).containsKey("watchConnectivityJson"),
        )

        val badUtf8 = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D)
        assertFalse(
            BridgeStateProjection.fromResponseSource(
                "req-m5-4",
                "OK",
                MapKeyValueSource(mapOf("watchConnectivityUtf8" to badUtf8)),
            ).containsKey("watchConnectivityJson"),
        )
    }
}

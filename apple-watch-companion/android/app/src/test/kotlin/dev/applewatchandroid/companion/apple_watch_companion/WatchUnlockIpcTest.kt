package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchUnlockIpcTest {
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
    fun bridgeContractExposesAll5WatchUnlockMethods() {
        val expectedMethods = listOf(
            "getWatchUnlockStatus",
            "disableWatchUnlock",
            "startUnlockWatchWithPhone",
            "stopUnlockWatchWithPhone",
            "setUnlockWatchWhenWorn",
        )
        for (method in expectedMethods) {
            assertTrue("missing method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
    }

    @Test
    fun setUnlockWatchWhenWornRequiresStrictBooleanValue() {
        assertEquals(
            CompanionBridgeContract.ScalarValue.BoolValue(true),
            CompanionBridgeContract.parseStrictBooleanValueArgument(mapOf("value" to true)),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.BoolValue(false),
            CompanionBridgeContract.parseStrictBooleanValueArgument(mapOf("value" to false)),
        )

        for (invalid in listOf<Any?>(
            null,
            "true",
            emptyMap<String, Any?>(),
            mapOf("value" to null),
            mapOf("value" to "true"),
            mapOf("value" to "false"),
            mapOf("value" to 1),
            mapOf("value" to 0),
            mapOf("value" to 1.0),
            mapOf("enabled" to true),
        )) {
            assertNull(
                "expected strict boolean rejection for $invalid",
                CompanionBridgeContract.parseStrictBooleanValueArgument(invalid),
            )
        }
    }

    @Test
    fun openWatchUnlockSettingsValidatesActionAndBuildsLaunchSpec() {
        val pkg = "dev.applewatchandroid.bridge"
        for (action in listOf("enable", "reset")) {
            assertEquals(action, CompanionBridgeContract.parseWatchUnlockAction(mapOf("action" to action)))
            val spec = CompanionBridgeContract.resolveWatchUnlockActivityLaunch(pkg, mapOf("action" to action))
            assertNotNull(spec)
            assertEquals(pkg, spec!!.packageName)
            assertEquals("$pkg.WatchUnlockSettingsActivity", spec.className)
            assertEquals(action, spec.action)
        }

        for (invalid in listOf<Any?>(
            null,
            "enable",
            emptyMap<String, Any?>(),
            mapOf("action" to null),
            mapOf("action" to ""),
            mapOf("action" to "check"),
            mapOf("action" to "ENABLE"),
            mapOf("action" to " enable "),
            mapOf("action" to "disable"),
            mapOf("action" to 1),
            mapOf("action" to true),
        )) {
            assertNull(
                "expected action rejection for $invalid",
                CompanionBridgeContract.parseWatchUnlockAction(invalid),
            )
            assertNull(
                "expected launch spec rejection for $invalid",
                CompanionBridgeContract.resolveWatchUnlockActivityLaunch(pkg, invalid),
            )
        }
    }

    @Test
    fun projectsWatchUnlockFeatureFlagTrueAndDefaultFalse() {
        val available = BridgeStateProjection.fromSource(
            MapKeyValueSource(mapOf("connected" to true, "watchUnlockAvailable" to true)),
        )
        @Suppress("UNCHECKED_CAST")
        val availableFeatures = available["features"] as Map<String, Boolean>
        assertEquals(true, availableFeatures["watchUnlock"])

        val absent = BridgeStateProjection.fromSource(
            MapKeyValueSource(mapOf("connected" to true)),
        )
        @Suppress("UNCHECKED_CAST")
        val absentFeatures = absent["features"] as Map<String, Boolean>
        assertEquals(false, absentFeatures["watchUnlock"])

        val explicitFalse = BridgeStateProjection.fromSource(
            MapKeyValueSource(mapOf("connected" to true, "watchUnlockAvailable" to false)),
        )
        @Suppress("UNCHECKED_CAST")
        val explicitFalseFeatures = explicitFalse["features"] as Map<String, Boolean>
        assertEquals(false, explicitFalseFeatures["watchUnlock"])
    }

    @Test
    fun projectsAll14WatchUnlockBooleanKeysAndStrictPromptResultWhitelist() {
        val all14Keys = listOf(
            "watchUnlockSupported",
            "androidUnlockPrivilege",
            "watchUnlockEnrolled",
            "watchUnlockEnabled",
            "canEnableWatchUnlock",
            "androidTrustAgentActive",
            "androidUnlockEligibilityArmed",
            "phoneCredentialRequired",
            "watchConnected",
            "unlockWatchReady",
            "unlockWatchEnabled",
            "unlockWatchSetupPending",
            "unlockWatchWhenWorn",
            "phoneDeviceSecure",
        )
        assertEquals(14, all14Keys.size)

        val payload = buildMap<String, Any?> {
            for ((index, key) in all14Keys.withIndex()) {
                put(key, index % 2 == 0)
            }
            put("lastPromptResult", "")
            put("unexpectedKey", true)
        }

        val projectedEmptyPrompt = BridgeStateProjection.fromResponseSource(
            "req-unlock-1",
            "OK",
            MapKeyValueSource(payload),
        )
        assertEquals("req-unlock-1", projectedEmptyPrompt["requestId"])
        assertEquals("OK", projectedEmptyPrompt["status"])
        assertEquals("", projectedEmptyPrompt["lastPromptResult"])
        assertFalse(projectedEmptyPrompt.containsKey("unexpectedKey"))
        for ((index, key) in all14Keys.withIndex()) {
            assertEquals("mismatch on $key", index % 2 == 0, projectedEmptyPrompt[key])
        }

        for (allowed in listOf("", "ok", "credential", "connect", "failed")) {
            val resp = BridgeStateProjection.fromResponseSource(
                "req-unlock-allowed-$allowed",
                "OK",
                MapKeyValueSource(mapOf("lastPromptResult" to allowed)),
            )
            assertTrue("expected lastPromptResult '$allowed' to be retained", resp.containsKey("lastPromptResult"))
            assertEquals(allowed, resp["lastPromptResult"])
        }

        for (rejected in listOf("unknown", "OK", "CREDENTIAL", " ", "failed\n", "reset", "enable")) {
            val resp = BridgeStateProjection.fromResponseSource(
                "req-unlock-rejected-$rejected",
                "OK",
                MapKeyValueSource(mapOf("lastPromptResult" to rejected)),
            )
            assertFalse(
                "expected lastPromptResult '$rejected' to be rejected",
                resp.containsKey("lastPromptResult"),
            )
        }

        val nonStringPrompt = BridgeStateProjection.fromResponseSource(
            "req-unlock-non-string",
            "OK",
            MapKeyValueSource(mapOf("lastPromptResult" to 42)),
        )
        assertFalse(nonStringPrompt.containsKey("lastPromptResult"))
    }
}

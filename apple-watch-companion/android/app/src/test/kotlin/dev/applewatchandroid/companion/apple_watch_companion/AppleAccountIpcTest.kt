package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleAccountIpcTest {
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
    fun bridgeContractExposesAll16AppleAccountMethodsArgsAndWipesEverySensitiveByteArray() {
        val expectedMethods = listOf(
            "getAppleAccountState",
            "getWatchAccounts",
            "getWatchAccountSync",
            "refreshWatchAccounts",
            "refreshWatchAnisette",
            "appleAccountBeginSignIn",
            "appleAccountTriggerTwoFactor",
            "appleAccountSubmitTwoFactorCode",
            "appleAccountRequestSmsCode",
            "appleAccountSubmitSmsCode",
            "appleAccountCancelSignIn",
            "appleAccountSignOut",
            "syncWatchAppleAccount",
            "deleteWatchAppleAccount",
            "respondWatchAccountPrompt",
            "cancelWatchAccountPrompt",
        )
        assertEquals(16, expectedMethods.size)
        for (method in expectedMethods) {
            assertTrue("missing Apple Account method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }

        for (key in listOf("anisetteMode", "companionAnisetteUrl", "accountType", "promptIdn")) {
            assertTrue("missing stringArgKey $key", key in CompanionBridgeContract.stringArgKeys)
        }
        for (key in listOf("removeFromWatch", "skipInventoryCheck")) {
            assertTrue("missing booleanArgKey $key", key in CompanionBridgeContract.booleanArgKeys)
        }
        assertTrue("missing phoneId intArgKey", "phoneId" in CompanionBridgeContract.intArgKeys)

        val sensitiveByteKeys = listOf(
            "appleIdUtf8",
            "passwordUtf8",
            "twoFactorCodeUtf8",
            "rawPasswordUtf8",
            "credentialUtf8",
        )
        for (key in sensitiveByteKeys) {
            assertTrue("missing byteArrayArgKey $key", key in CompanionBridgeContract.byteArrayArgKeys)
            assertTrue("missing wipedByteArrayArgKey $key", key in CompanionBridgeContract.wipedByteArrayArgKeys)
        }

        // Verify actual zeroing + stripping for EVERY key in wipedByteArrayArgKeys plus password & companionAnisetteUrl.
        val backing = mutableMapOf<String, Any?>(
            "chunk" to byteArrayOf(1, 2, 3),
            "profileBytes" to byteArrayOf(4, 5, 6),
            "appleIdUtf8" to "secret@icloud.test".toByteArray(),
            "passwordUtf8" to "SuperSecret123!".toByteArray(),
            "twoFactorCodeUtf8" to "654321".toByteArray(),
            "rawPasswordUtf8" to "RawSecret!".toByteArray(),
            "credentialUtf8" to "PromptSecret!".toByteArray(),
            "password" to "legacy-wifi-pwd",
            "companionAnisetteUrl" to "https://anisette.example.org/v1",
            "anisetteMode" to "companion_proxied",
        )
        val originalRefs = CompanionBridgeContract.wipedByteArrayArgKeys.associateWith {
            backing[it] as ByteArray
        }
        val preCollected = CompanionBridgeContract.collectWipedByteArraysFrom { key -> backing[key] as? ByteArray }
        assertEquals(CompanionBridgeContract.wipedByteArrayArgKeys.size, preCollected.size)

        CompanionBridgeContract.wipeAndStripSensitiveArgs(
            preCollected,
            { key -> backing[key] as? ByteArray },
            { key -> backing.remove(key) },
        )

        for ((key, ref) in originalRefs) {
            assertArrayEquals("ByteArray for $key must be zeroed in place", ByteArray(ref.size), ref)
            assertFalse("Key $key must be removed from args", backing.containsKey(key))
        }
        assertFalse(backing.containsKey("password"))
        assertFalse(backing.containsKey("companionAnisetteUrl"))
        assertEquals("companion_proxied", backing["anisetteMode"])
    }

    @Test
    fun projectsAppleAccountFeatureAndMetadataWithFailClosedValidation() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "appleAccountRevision" to 5L,
                    "appleAccountUpdatedAt" to 1_765_000_000_000L,
                    "appleAccountPhase" to "AWAITING_TWO_FACTOR",
                    "appleAccountSignedIn" to false,
                    "appleAccountHasPendingPrompt" to true,
                    "watchAccountsRevision" to 3L,
                    "watchAccountsObservedAt" to 1_765_000_001_000L,
                    "watchAccountsPair" to pair,
                    "watchAccountsEpoch" to epoch,
                    "watchAccountSyncRevision" to 4L,
                    "watchAccountSyncObservedAt" to 1_765_000_002_000L,
                    "watchAccountSyncState" to "PROMPT_PENDING",
                    "watchAccountSyncPair" to pair,
                    "watchAccountSyncEpoch" to epoch,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["appleAccount"])
        assertEquals(5L, state["appleAccountRevision"])
        assertEquals(1_765_000_000_000L, state["appleAccountUpdatedAt"])
        assertEquals("AWAITING_TWO_FACTOR", state["appleAccountPhase"])
        assertEquals(false, state["appleAccountSignedIn"])
        assertEquals(true, state["appleAccountHasPendingPrompt"])
        assertEquals(3L, state["watchAccountsRevision"])
        assertEquals(1_765_000_001_000L, state["watchAccountsObservedAt"])
        assertEquals(pair, state["watchAccountsPair"])
        assertEquals(epoch, state["watchAccountsEpoch"])
        assertEquals(4L, state["watchAccountSyncRevision"])
        assertEquals(1_765_000_002_000L, state["watchAccountSyncObservedAt"])
        assertEquals("PROMPT_PENDING", state["watchAccountSyncState"])
        assertEquals(pair, state["watchAccountSyncPair"])
        assertEquals(epoch, state["watchAccountSyncEpoch"])

        // Invalid phases/states/timestamps rejected fail-closed.
        val invalid = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "appleAccountRevision" to -1L,
                    "appleAccountUpdatedAt" to -5L,
                    "appleAccountPhase" to "BOGUS_PHASE",
                    "watchAccountSyncState" to "UNKNOWN_STATE",
                    "watchAccountsPair" to "bad\npair",
                    "watchAccountSyncEpoch" to "E".repeat(65),
                ),
            ),
        )
        assertFalse(invalid.containsKey("appleAccountRevision"))
        assertFalse(invalid.containsKey("appleAccountUpdatedAt"))
        assertFalse(invalid.containsKey("appleAccountPhase"))
        assertFalse(invalid.containsKey("watchAccountSyncState"))
        assertFalse(invalid.containsKey("watchAccountsPair"))
        assertFalse(invalid.containsKey("watchAccountSyncEpoch"))
    }

    @Test
    fun projectsAppleAccountWatchAccountsSyncResponsesAcceptedAndNumericOrStringErrorCode() {
        val acctJson = """{"version":1,"phase":"SIGNED_IN","signedIn":true}"""
        val watchAcctsJson = """{"version":1,"accounts":[],"watchDevicePresent":true}"""
        val syncJson = """{"version":1,"state":"SYNCED"}"""

        val ok = BridgeStateProjection.fromResponseSource(
            "req-aa-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "appleAccountUtf8" to acctJson.toByteArray(Charsets.UTF_8),
                    "appleAccountRevision" to 2L,
                    "appleAccountUpdatedAt" to 1_765_000_005_000L,
                    "watchAccountsUtf8" to watchAcctsJson.toByteArray(Charsets.UTF_8),
                    "watchAccountsLive" to true,
                    "watchAccountsRevision" to 3L,
                    "watchAccountsObservedAt" to 1_765_000_006_000L,
                    "watchAccountSyncUtf8" to syncJson.toByteArray(Charsets.UTF_8),
                    "watchAccountSyncLive" to true,
                    "watchAccountSyncRevision" to 4L,
                    "watchAccountSyncObservedAt" to 1_765_000_007_000L,
                    "accepted" to true,
                ),
            ),
        )
        assertEquals(acctJson, ok["appleAccountJson"])
        assertEquals(2L, ok["appleAccountRevision"])
        assertEquals(1_765_000_005_000L, ok["appleAccountUpdatedAt"])
        assertEquals(watchAcctsJson, ok["watchAccountsJson"])
        assertEquals(true, ok["watchAccountsLive"])
        assertEquals(3L, ok["watchAccountsRevision"])
        assertEquals(1_765_000_006_000L, ok["watchAccountsObservedAt"])
        assertEquals(syncJson, ok["watchAccountSyncJson"])
        assertEquals(true, ok["watchAccountSyncLive"])
        assertEquals(4L, ok["watchAccountSyncRevision"])
        assertEquals(1_765_000_007_000L, ok["watchAccountSyncObservedAt"])
        assertEquals(true, ok["accepted"])

        // String errorCode (sanitized) and numeric errorCode (preserved)
        val stringErr = BridgeStateProjection.fromResponseSource(
            "req-aa-2",
            "REJECTED",
            MapKeyValueSource(mapOf("accepted" to false, "errorCode" to "INVALID_ANISETTE_URL")),
        )
        assertEquals(false, stringErr["accepted"])
        assertEquals("INVALID_ANISETTE_URL", stringErr["errorCode"])

        val numericErr = BridgeStateProjection.fromResponseSource(
            "req-aa-3",
            "REJECTED",
            MapKeyValueSource(mapOf("accepted" to false, "errorCode" to -21669L)),
        )
        assertEquals(-21669L, numericErr["errorCode"])

        val badControlErr = BridgeStateProjection.fromResponseSource(
            "req-aa-4",
            "REJECTED",
            MapKeyValueSource(mapOf("errorCode" to "BAD\nCODE")),
        )
        assertFalse(badControlErr.containsKey("errorCode"))

        // Oversized and invalid UTF-8 fail closed.
        val oversized = BridgeStateProjection.fromResponseSource(
            "req-aa-5",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "appleAccountUtf8" to ByteArray(BridgeStateProjection.MAX_APPLE_ACCOUNT_BYTES + 1) { 'a'.code.toByte() },
                    "watchAccountsUtf8" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
                    "watchAccountSyncUtf8" to ByteArray(BridgeStateProjection.MAX_WATCH_ACCOUNT_SYNC_BYTES + 1) { 'b'.code.toByte() },
                ),
            ),
        )
        assertFalse(oversized.containsKey("appleAccountJson"))
        assertFalse(oversized.containsKey("watchAccountsJson"))
        assertFalse(oversized.containsKey("watchAccountSyncJson"))
    }
}

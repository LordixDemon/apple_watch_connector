package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAppInstallerIpcTest {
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
    fun bridgeContractExposesAndroidM4MethodsLongArgsAndWipedBinaryArgs() {
        for (method in listOf(
            "beginWatchAppUpload",
            "appendWatchAppUpload",
            "finishWatchAppUpload",
            "cancelWatchAppUpload",
            "cancelWatchAppInstall",
            "getWatchAppInstallState",
            "getWatchProfiles",
            "refreshWatchProfiles",
            "installWatchProfile",
            "removeWatchProfile",
        )) {
            assertTrue("missing Android M4 method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        // Desktop-only local path method must NEVER be in Android allowedBridgeMethods.
        assertFalse(
            "installWatchAppFromPath must be Desktop-only",
            "installWatchAppFromPath" in CompanionBridgeContract.allowedBridgeMethods,
        )

        // String, Long, ByteArray, and wiped keys.
        assertTrue("profileUuid" in CompanionBridgeContract.stringArgKeys)
        assertTrue("uploadId" in CompanionBridgeContract.stringArgKeys)
        assertTrue("sha256" in CompanionBridgeContract.stringArgKeys)
        assertEquals(listOf("byteOffset", "totalBytes"), CompanionBridgeContract.longArgKeys)
        assertTrue("chunk" in CompanionBridgeContract.byteArrayArgKeys)
        assertTrue("profileBytes" in CompanionBridgeContract.byteArrayArgKeys)
        assertTrue("chunk" in CompanionBridgeContract.wipedByteArrayArgKeys)
        assertTrue("profileBytes" in CompanionBridgeContract.wipedByteArrayArgKeys)

        // NativeFace Int compatibility regression check: offset & total stay in intArgKeys, NOT longArgKeys.
        assertTrue("offset" in CompanionBridgeContract.intArgKeys)
        assertTrue("total" in CompanionBridgeContract.intArgKeys)
        assertFalse("offset" in CompanionBridgeContract.longArgKeys)
        assertFalse("total" in CompanionBridgeContract.longArgKeys)

        // Long argument coercion handles Byte/Short/Int/Long and rejects non-integers.
        assertEquals(12L, CompanionBridgeContract.parseLongArgument(12.toByte()))
        assertEquals(300L, CompanionBridgeContract.parseLongArgument(300.toShort()))
        assertEquals(65536L, CompanionBridgeContract.parseLongArgument(65536))
        assertEquals(134_217_728L, CompanionBridgeContract.parseLongArgument(134_217_728L))
        assertNull(CompanionBridgeContract.parseLongArgument("123"))
        assertNull(CompanionBridgeContract.parseLongArgument(12.5))

        // Int argument coercion preserves NativeFace offset/total bounds.
        assertEquals(1024, CompanionBridgeContract.parseIntArgument(1024L))
        assertNull(CompanionBridgeContract.parseIntArgument(Int.MAX_VALUE.toLong() + 1L))

        // Sensitive byte arrays (chunk & profileBytes) are zeroed cleanly.
        val chunk = byteArrayOf(1, 2, 3, 4)
        val profile = byteArrayOf(9, 8, 7, 6)
        CompanionBridgeContract.wipeSensitiveByteArrays(chunk, profile, null)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), chunk)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), profile)
    }

    @Test
    fun projectsAppInstallerFeatureAndCompactInstallAndProfilesMetadata() {
        val pair = "11111111-1111-4111-8111-111111111111"
        val epoch = "22222222-2222-4222-8222-222222222222"
        val installId = "33333333-3333-4333-8333-333333333333"
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppInstallPair" to pair,
                    "watchAppInstallEpoch" to epoch,
                    "watchAppInstallRevision" to 4L,
                    "watchAppInstallObservedAt" to 1_766_700_000_000L,
                    "watchAppInstallState" to "STAGE2_TRANSFERRING",
                    "watchAppInstallProgress" to 0.65,
                    "watchAppInstallBundleId" to "com.example.watchapp",
                    "watchAppInstallInstallId" to installId,
                    "watchProfilesPair" to pair,
                    "watchProfilesEpoch" to epoch,
                    "watchProfilesRevision" to 2L,
                    "watchProfilesObservedAt" to 1_766_700_001_000L,
                    "watchProfilesCount" to 3,
                ),
            ),
        )

        @Suppress("UNCHECKED_CAST")
        val features = state["features"] as Map<String, Boolean>
        assertEquals(true, features["appInstaller"])
        assertEquals(pair, state["watchAppInstallPair"])
        assertEquals(epoch, state["watchAppInstallEpoch"])
        assertEquals(4L, state["watchAppInstallRevision"])
        assertEquals(1_766_700_000_000L, state["watchAppInstallObservedAt"])
        assertEquals("STAGE2_TRANSFERRING", state["watchAppInstallState"])
        assertEquals(0.65, state["watchAppInstallProgress"])
        assertEquals("com.example.watchapp", state["watchAppInstallBundleId"])
        assertEquals(installId, state["watchAppInstallInstallId"])
        assertEquals(pair, state["watchProfilesPair"])
        assertEquals(epoch, state["watchProfilesEpoch"])
        assertEquals(2L, state["watchProfilesRevision"])
        assertEquals(1_766_700_001_000L, state["watchProfilesObservedAt"])
        assertEquals(3, state["watchProfilesCount"])

        // Invalid bounds/values are omitted fail-closed.
        val rejected = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "watchAppInstallRevision" to -1L,
                    "watchAppInstallObservedAt" to -5L,
                    "watchAppInstallProgress" to 1.25,
                    "watchAppInstallState" to "BOGUS_STATE",
                    "watchAppInstallPair" to "bad\npair",
                    "watchProfilesCount" to -2,
                    "watchProfilesRevision" to 9_007_199_254_740_993L,
                ),
            ),
        )
        assertFalse(rejected.containsKey("watchAppInstallRevision"))
        assertFalse(rejected.containsKey("watchAppInstallObservedAt"))
        assertFalse(rejected.containsKey("watchAppInstallProgress"))
        assertFalse(rejected.containsKey("watchAppInstallState"))
        assertFalse(rejected.containsKey("watchAppInstallPair"))
        assertFalse(rejected.containsKey("watchProfilesCount"))
        assertFalse(rejected.containsKey("watchProfilesRevision"))
    }

    @Test
    fun decodesWatchAppInstallAndProfilesUtf8StrictlyAndForwardsPreflightFields() {
        val installJson = """{"version":1,"state":"STAGE2_INSTALLING","progress":0.9}"""
        val profilesJson = """{"version":1,"canManage":true,"profiles":[]}"""
        val ok = BridgeStateProjection.fromResponseSource(
            "req-m4-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchAppInstallUtf8" to installJson.toByteArray(Charsets.UTF_8),
                    "watchAppInstallLive" to true,
                    "watchAppInstallRevision" to 3L,
                    "watchAppInstallObservedAt" to 1_766_700_000_000L,
                    "watchProfilesUtf8" to profilesJson.toByteArray(Charsets.UTF_8),
                    "watchProfilesLive" to true,
                    "watchProfilesRevision" to 2L,
                    "watchProfilesObservedAt" to 1_766_700_001_000L,
                    "bundleId" to "com.example.watchapp",
                    "displayName" to "Example Watch",
                    "shortVersion" to "1.0.2",
                    "profileUdidStatus" to "MATCHED",
                    "errorCode" to "NONE",
                    "detail" to "Validated WatchKit app",
                    "byteOffset" to 65536L,
                    "totalBytes" to 1_048_576L,
                ),
            ),
        )
        assertEquals(installJson, ok["watchAppInstallJson"])
        assertEquals(true, ok["watchAppInstallLive"])
        assertEquals(3L, ok["watchAppInstallRevision"])
        assertEquals(1_766_700_000_000L, ok["watchAppInstallObservedAt"])
        assertEquals(profilesJson, ok["watchProfilesJson"])
        assertEquals(true, ok["watchProfilesLive"])
        assertEquals(2L, ok["watchProfilesRevision"])
        assertEquals(1_766_700_001_000L, ok["watchProfilesObservedAt"])
        assertEquals("com.example.watchapp", ok["bundleId"])
        assertEquals("Example Watch", ok["displayName"])
        assertEquals("1.0.2", ok["shortVersion"])
        assertEquals("MATCHED", ok["profileUdidStatus"])
        assertEquals("NONE", ok["errorCode"])
        assertEquals("Validated WatchKit app", ok["detail"])
        assertEquals(65536L, ok["byteOffset"])
        assertEquals(1_048_576L, ok["totalBytes"])

        // Exact 16 KiB / 128 KiB limits succeed; +1 byte and invalid UTF-8 fail closed.
        val exactInstall = ByteArray(BridgeStateProjection.MAX_WATCH_APP_INSTALL_BYTES) { 'a'.code.toByte() }
        val overInstall = ByteArray(BridgeStateProjection.MAX_WATCH_APP_INSTALL_BYTES + 1) { 'a'.code.toByte() }
        val exactProfiles = ByteArray(BridgeStateProjection.MAX_WATCH_PROFILES_BYTES) { 'b'.code.toByte() }
        val overProfiles = ByteArray(BridgeStateProjection.MAX_WATCH_PROFILES_BYTES + 1) { 'b'.code.toByte() }

        assertEquals(
            BridgeStateProjection.MAX_WATCH_APP_INSTALL_BYTES,
            (BridgeStateProjection.fromResponseSource(
                "req-m4-2",
                "OK",
                MapKeyValueSource(mapOf("watchAppInstallUtf8" to exactInstall)),
            )["watchAppInstallJson"] as String).length,
        )
        assertFalse(
            BridgeStateProjection.fromResponseSource(
                "req-m4-3",
                "OK",
                MapKeyValueSource(mapOf("watchAppInstallUtf8" to overInstall)),
            ).containsKey("watchAppInstallJson"),
        )
        assertEquals(
            BridgeStateProjection.MAX_WATCH_PROFILES_BYTES,
            (BridgeStateProjection.fromResponseSource(
                "req-m4-4",
                "OK",
                MapKeyValueSource(mapOf("watchProfilesUtf8" to exactProfiles)),
            )["watchProfilesJson"] as String).length,
        )
        assertFalse(
            BridgeStateProjection.fromResponseSource(
                "req-m4-5",
                "OK",
                MapKeyValueSource(mapOf("watchProfilesUtf8" to overProfiles)),
            ).containsKey("watchProfilesJson"),
        )

        val badUtf8 = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D)
        val malformed = BridgeStateProjection.fromResponseSource(
            "req-m4-6",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "watchAppInstallUtf8" to badUtf8,
                    "watchProfilesUtf8" to badUtf8,
                    "byteOffset" to -1L,
                    "totalBytes" to -10L,
                ),
            ),
        )
        assertFalse(malformed.containsKey("watchAppInstallJson"))
        assertFalse(malformed.containsKey("watchProfilesJson"))
        assertFalse(malformed.containsKey("byteOffset"))
        assertFalse(malformed.containsKey("totalBytes"))
    }
}

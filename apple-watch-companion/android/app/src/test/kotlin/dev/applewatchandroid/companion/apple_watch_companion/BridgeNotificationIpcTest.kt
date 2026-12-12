package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeNotificationIpcTest {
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
    fun projectsPhase4NotificationSummaryFieldsWithoutHeavyAppList() {
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to true,
                    "notificationAccessGranted" to true,
                    "notificationListenerConnected" to true,
                    "notificationRelayEnabled" to true,
                    "notificationRelayReady" to true,
                    "notificationPendingCount" to 3,
                    "notificationScreenOnMode" to 1,
                    "notificationOnlyWhenScreenOff" to false,
                    "notificationImages" to true,
                    "notificationMirrorDnd" to true,
                    "nowPlayingEnabled" to false,
                    "weatherMapsCompass" to true,
                    "watchNotificationIndicator" to false,
                    "watchShowSummaryWhenLocked" to true,
                    "watchTapToShowFullNotification" to true,
                    "watchCoverToMute" to false,
                    "notificationCatalogRevision" to 42L,
                    "notificationBlockedCount" to 4,
                    "notificationQuietCount" to 2,
                    "lastLightsObservedMs" to 1_791_253_123_456L,
                    "lastLightsPlayed" to true,
                ),
            ),
        )

        assertFalse(state.containsKey("notificationApps"))
        assertEquals(1, state["notificationScreenOnMode"])
        assertEquals(false, state["notificationOnlyWhenScreenOff"])
        assertEquals(true, state["notificationMirrorDnd"])
        assertEquals(false, state["watchNotificationIndicator"])
        assertEquals(true, state["watchShowSummaryWhenLocked"])
        assertEquals(true, state["watchTapToShowFullNotification"])
        assertEquals(false, state["watchCoverToMute"])
        assertEquals(42L, state["notificationCatalogRevision"])
        assertEquals(4, state["notificationBlockedCount"])
        assertEquals(2, state["notificationQuietCount"])
        assertEquals(1_791_253_123_456L, state["lastLightsObservedMs"])
        assertEquals(true, state["lastLightsPlayed"])
    }

    @Test
    fun projectsListNotificationAppsIconsAndDiagnosticsResponses() {
        val appsResp = BridgeStateProjection.fromResponseSource(
            "req-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "catalogRevision" to 9L,
                    "blockedCount" to 1,
                    "quietCount" to 1,
                    "apps" to listOf(
                        mapOf(
                            "packageName" to "com.whatsapp",
                            "label" to "WhatsApp",
                            "name" to "WhatsApp",
                            "enabled" to true,
                            "observed" to true,
                            "alertLevel" to 1,
                            "grouping" to 1,
                            "soundEnabled" to false,
                        ),
                    ),
                ),
            ),
        )
        assertEquals("OK", appsResp["status"])
        assertEquals(9L, appsResp["catalogRevision"])
        assertEquals(1, appsResp["blockedCount"])
        assertEquals(1, appsResp["quietCount"])
        @Suppress("UNCHECKED_CAST")
        val apps = appsResp["apps"] as List<Map<String, Any?>>
        assertEquals(1, apps.size)
        assertEquals("com.whatsapp", apps[0]["packageName"])
        assertEquals(1, apps[0]["alertLevel"])
        assertEquals(1, apps[0]["grouping"])
        assertEquals(false, apps[0]["soundEnabled"])

        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val oversized = ByteArray(BridgeStateProjection.MAX_COMPANION_ICON_BYTES + 1) { 1 }
        val iconsResp = BridgeStateProjection.fromResponseSource(
            "req-2",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "capped" to true,
                    "requestedCount" to 40,
                    "returnedCount" to 1,
                    "icons" to mapOf(
                        "com.whatsapp" to validPng,
                        "com.oversized.app" to oversized,
                        "com.empty.app" to ByteArray(0),
                    ),
                ),
            ),
        )
        assertEquals(true, iconsResp["capped"])
        @Suppress("UNCHECKED_CAST")
        val icons = iconsResp["icons"] as Map<String, ByteArray>
        assertEquals(1, icons.size)
        assertArrayEquals(validPng, icons["com.whatsapp"])
        assertFalse(icons.containsKey("com.oversized.app"))
        assertFalse(icons.containsKey("com.empty.app"))

        val diagResp = BridgeStateProjection.fromResponseSource(
            "req-3",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "lastLightsObservedMs" to 1_791_253_999_000L,
                    "lastLightsPlayed" to false,
                    "entries" to listOf(
                        mapOf(
                            "timestampMs" to 1_791_253_999_000L,
                            "sectionId" to "com.whatsapp",
                            "kind" to "LIGHTS_SUPPRESSED",
                            "detailCode" to "quiet",
                        ),
                    ),
                ),
            ),
        )
        assertEquals(1_791_253_999_000L, diagResp["lastLightsObservedMs"])
        assertEquals(false, diagResp["lastLightsPlayed"])
        @Suppress("UNCHECKED_CAST")
        val entries = diagResp["entries"] as List<Map<String, Any?>>
        assertEquals(1, entries.size)
        assertEquals("LIGHTS_SUPPRESSED", entries[0]["kind"])
        assertEquals("quiet", entries[0]["detailCode"])
    }

    @Test
    fun companionBridgeContractAllowsPhase4MethodsAndValidatesPackagesArg() {
        assertTrue("listNotificationApps" in CompanionBridgeContract.allowedBridgeMethods)
        assertTrue("getNotificationAppIcons" in CompanionBridgeContract.allowedBridgeMethods)
        assertTrue("notificationDiagnostics" in CompanionBridgeContract.allowedBridgeMethods)
        assertTrue("screenOnMode" in CompanionBridgeContract.intArgKeys)
        assertTrue("alertLevel" in CompanionBridgeContract.intArgKeys)
        assertTrue("grouping" in CompanionBridgeContract.intArgKeys)
        assertTrue("enabled" in CompanionBridgeContract.booleanArgKeys)
        assertTrue("soundEnabled" in CompanionBridgeContract.booleanArgKeys)

        val valid = CompanionBridgeContract.parsePackagesArgument(listOf("com.whatsapp", "org.telegram.messenger"))
        assertNotNull(valid)
        assertEquals(2, valid!!.size)
        assertNull(CompanionBridgeContract.parsePackagesArgument(null))
        assertNull(CompanionBridgeContract.parsePackagesArgument(listOf("com.whatsapp", 123)))
        assertNull(
            CompanionBridgeContract.parsePackagesArgument(
                List(BridgeStateProjection.MAX_NOTIFICATION_APPS + 1) { "com.app.p$it" },
            ),
        )
    }
}

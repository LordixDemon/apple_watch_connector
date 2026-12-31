package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSettingsIpcTest {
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
    fun valueKeyIsNotRestrictedToBooleansAndParsesPolymorphicScalarsSafely() {
        assertFalse("value" in CompanionBridgeContract.booleanArgKeys)
        assertTrue("clear" in CompanionBridgeContract.booleanArgKeys)
        assertTrue("enabled" in CompanionBridgeContract.booleanArgKeys)
        assertTrue("soundEnabled" in CompanionBridgeContract.booleanArgKeys)

        assertEquals(
            CompanionBridgeContract.ScalarValue.BoolValue(true),
            CompanionBridgeContract.parseScalarValue(true),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.BoolValue(false),
            CompanionBridgeContract.parseScalarValue(false),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.LongValue(-1L),
            CompanionBridgeContract.parseScalarValue(-1),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.LongValue(3600L),
            CompanionBridgeContract.parseScalarValue(3600L),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.DoubleValue(1.25),
            CompanionBridgeContract.parseScalarValue(1.25),
        )
        assertEquals(
            CompanionBridgeContract.ScalarValue.DoubleValue(0.5),
            CompanionBridgeContract.parseScalarValue(0.5f),
        )
        val negZero = CompanionBridgeContract.parseScalarValue(-0.0) as CompanionBridgeContract.ScalarValue.DoubleValue
        assertEquals(java.lang.Double.doubleToRawLongBits(0.0), java.lang.Double.doubleToRawLongBits(negZero.value))
        assertEquals(
            CompanionBridgeContract.ScalarValue.StringValue("UICTContentSizeCategoryAccessibilityXL"),
            CompanionBridgeContract.parseScalarValue("UICTContentSizeCategoryAccessibilityXL"),
        )

        // Non-finite numbers and non-scalar objects fail closed without ClassCastException.
        for (bad in listOf(
            null,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            listOf(1, 2),
            mapOf("a" to 1),
            byteArrayOf(1, 2),
            Any(),
        )) {
            assertNull("expected rejection for $bad", CompanionBridgeContract.parseScalarValue(bad))
        }
    }

    @Test
    fun projectsNestedWatchSettingsTombstonesAndDynamicFlatScalars() {
        val state = BridgeStateProjection.fromSource(
            MapKeyValueSource(
                mapOf(
                    "connected" to false,
                    "hasPair" to true,
                    "watchNotificationIndicator" to false,
                    "watchShowSummaryWhenLocked" to true,
                    "watchTapToShowFullNotification" to false,
                    "watchCoverToMute" to true,
                    "watchSettings" to mapOf(
                        "RIGHT_WRIST" to mapOf(
                            "value" to true,
                            "valueType" to "BOOLEAN",
                            "origin" to "watch",
                            "observedAtMs" to 1_750_000_001_000L,
                            "sourceTimestamp" to 771_692_801.5,
                        ),
                        "RETURN_TO_CLOCK" to mapOf(
                            "value" to -1L,
                            "valueType" to "INTEGER",
                            "origin" to "phone",
                            "phoneWriteMs" to 1_750_000_002_000L,
                        ),
                        "TAPTIC_TIME_SPEED" to mapOf(
                            "value" to 1.25f,
                            "valueType" to "FLOAT",
                            "origin" to "watch",
                            "observedAtMs" to 1_750_000_003_000L,
                        ),
                        "TEXT_SIZE" to mapOf(
                            "value" to "UICTContentSizeCategoryXXL",
                            "valueType" to "STRING",
                            "origin" to "watch",
                            "observedAtMs" to 1_750_000_004_000L,
                        ),
                        // Tombstone: value omitted, provenance preserved.
                        "COVER_TO_MUTE" to mapOf(
                            "valueType" to "BOOLEAN",
                            "origin" to "watch",
                            "observedAtMs" to 1_750_000_005_000L,
                            "sourceTimestamp" to 771_692_805.0,
                        ),
                        // Invalid setting key & non-finite / non-scalar fields filtered out safely.
                        "bad-key!" to mapOf(
                            "value" to true,
                            "valueType" to "BOOLEAN",
                            "origin" to "watch",
                        ),
                        "AUDIO_BALANCE" to mapOf(
                            "value" to Double.NaN,
                            "valueType" to "FLOAT",
                            "origin" to "watch",
                            "observedAtMs" to 1_750_000_006_000L,
                            "sourceTimestamp" to Double.POSITIVE_INFINITY,
                        ),
                    ),
                    "watchSetting_RIGHT_WRIST" to true,
                    "watchSetting_RIGHT_WRIST_observedAt" to 1_750_000_001_000L,
                    "watchSetting_RETURN_TO_CLOCK" to -1L,
                    "watchSetting_RETURN_TO_CLOCK_observedAt" to 1_750_000_002_000L,
                    "watchSetting_TAPTIC_TIME_SPEED" to 1.25,
                    "watchSetting_TAPTIC_TIME_SPEED_observedAt" to 1_750_000_003_000L,
                    "watchSetting_TEXT_SIZE" to "UICTContentSizeCategoryXXL",
                    "watchSetting_TEXT_SIZE_observedAt" to 1_750_000_004_000L,
                    "watchSetting_INVALID_NAN" to Double.NaN,
                    "watchSetting_INVALID_NAN_observedAt" to 1_750_000_004_500L,
                    "watchSetting_bad_lower" to true,
                    "watchSetting_ORPHAN_observedAt" to 1_750_000_004_999L,
                ),
            ),
        )

        // Legacy watchNotification* keys remain intact.
        assertEquals(false, state["watchNotificationIndicator"])
        assertEquals(true, state["watchShowSummaryWhenLocked"])
        assertEquals(false, state["watchTapToShowFullNotification"])
        assertEquals(true, state["watchCoverToMute"])

        // Nested watchSettings projected cleanly with StandardMessageCodec-safe scalars.
        @Suppress("UNCHECKED_CAST")
        val nested = state["watchSettings"] as Map<String, Map<String, Any?>>
        assertFalse(nested.containsKey("bad-key!"))
        assertEquals(true, nested["RIGHT_WRIST"]!!["value"])
        assertEquals("BOOLEAN", nested["RIGHT_WRIST"]!!["valueType"])
        assertEquals("watch", nested["RIGHT_WRIST"]!!["origin"])
        assertEquals(1_750_000_001_000L, nested["RIGHT_WRIST"]!!["observedAtMs"])
        assertEquals(771_692_801.5, nested["RIGHT_WRIST"]!!["sourceTimestamp"])

        assertEquals(-1L, nested["RETURN_TO_CLOCK"]!!["value"])
        assertEquals("INTEGER", nested["RETURN_TO_CLOCK"]!!["valueType"])
        assertEquals("phone", nested["RETURN_TO_CLOCK"]!!["origin"])
        assertEquals(1_750_000_002_000L, nested["RETURN_TO_CLOCK"]!!["phoneWriteMs"])

        // Float promoted to Double for StandardMessageCodec safety.
        assertEquals(1.25, nested["TAPTIC_TIME_SPEED"]!!["value"])
        assertTrue(nested["TAPTIC_TIME_SPEED"]!!["value"] is Double)
        assertEquals("UICTContentSizeCategoryXXL", nested["TEXT_SIZE"]!!["value"])

        // Tombstone omits value while retaining provenance.
        val tomb = nested["COVER_TO_MUTE"]!!
        assertFalse(tomb.containsKey("value"))
        assertEquals("BOOLEAN", tomb["valueType"])
        assertEquals("watch", tomb["origin"])
        assertEquals(1_750_000_005_000L, tomb["observedAtMs"])

        // Non-finite value & sourceTimestamp dropped safely.
        val audio = nested["AUDIO_BALANCE"]!!
        assertFalse(audio.containsKey("value"))
        assertFalse(audio.containsKey("sourceTimestamp"))

        // Dynamic flat watchSetting_* keys projected for all types, rejecting corrupt/orphan keys.
        assertEquals(true, state["watchSetting_RIGHT_WRIST"])
        assertEquals(1_750_000_001_000L, state["watchSetting_RIGHT_WRIST_observedAt"])
        assertEquals(-1L, state["watchSetting_RETURN_TO_CLOCK"])
        assertEquals(1_750_000_002_000L, state["watchSetting_RETURN_TO_CLOCK_observedAt"])
        assertEquals(1.25, state["watchSetting_TAPTIC_TIME_SPEED"])
        assertEquals("UICTContentSizeCategoryXXL", state["watchSetting_TEXT_SIZE"])
        assertFalse(state.containsKey("watchSetting_INVALID_NAN"))
        assertFalse(state.containsKey("watchSetting_INVALID_NAN_observedAt"))
        assertFalse(state.containsKey("watchSetting_bad_lower"))
        assertFalse(state.containsKey("watchSetting_ORPHAN_observedAt"))
    }

    @Test
    fun projectsSetWatchSettingTypedScalarResponse() {
        val resp = BridgeStateProjection.fromResponseSource(
            "req-setting-1",
            "STORED",
            MapKeyValueSource(
                mapOf(
                    "stored" to true,
                    "watchQueued" to false,
                    "setting" to "RETURN_TO_CLOCK",
                    "value" to -1L,
                ),
            ),
        )
        assertEquals("STORED", resp["status"])
        assertEquals(true, resp["stored"])
        assertEquals(false, resp["watchQueued"])
        assertEquals("RETURN_TO_CLOCK", resp["setting"])
        assertEquals(-1L, resp["value"])
    }

    @Test
    fun weatherCitiesBridgeContractAllowsMethodAndCitiesArgument() {
        assertTrue("setWeatherCities" in CompanionBridgeContract.allowedBridgeMethods)
        assertTrue("cities" in CompanionBridgeContract.stringArgKeys)
    }
}

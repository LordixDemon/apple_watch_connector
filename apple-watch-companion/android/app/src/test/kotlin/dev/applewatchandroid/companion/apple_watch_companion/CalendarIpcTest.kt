package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarIpcTest {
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
    fun calendarMethodsAreExposedAndDiagnosticProbeIsRemoved() {
        for (method in listOf("getCalendarStatus", "setCalendarEnabled", "syncCalendar")) {
            assertTrue("missing calendar method $method", method in CompanionBridgeContract.allowedBridgeMethods)
        }
        assertFalse("diagnostic EventKit probe must not be exposed",
            "syncEventKitProbe" in CompanionBridgeContract.allowedBridgeMethods)
    }

    @Test
    fun projectsCalendarCountsAndTimestamp() {
        val state = BridgeStateProjection.fromResponseSource(
            "calendar-1",
            "OK",
            MapKeyValueSource(
                mapOf(
                    "featureStatus" to "TRANSFERRED",
                    "calendarEnabled" to true,
                    "calendarCount" to 2,
                    "calendarEventCount" to 7,
                    "calendarSyncedAt" to 1_798_070_400_000L,
                ),
            ),
        )
        assertEquals("TRANSFERRED", state["featureStatus"])
        assertEquals(true, state["calendarEnabled"])
        assertEquals(2, state["calendarCount"])
        assertEquals(7, state["calendarEventCount"])
        assertEquals(1_798_070_400_000L, state["calendarSyncedAt"])
    }
}

package dev.applewatchandroid.companion.apple_watch_companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AppNavigationTest {
    @Test
    fun extractRequestedTabAcceptsOnlyAllowlistedHealthTab() {
        assertEquals(
            "health",
            AppNavigationRequest.extractRequestedTab(flags = 0) { "health" },
        )
        assertNull(AppNavigationRequest.extractRequestedTab(flags = 0) { "discover" })
        assertNull(AppNavigationRequest.extractRequestedTab(flags = 0) { "Health" })
        assertNull(AppNavigationRequest.extractRequestedTab(flags = 0) { "../health" })
        assertNull(AppNavigationRequest.extractRequestedTab(flags = 0) { null })
    }

    @Test
    fun extractRequestedTabRejectsLaunchedFromHistoryWithoutReadingExtras() {
        var extraRead = false
        val tab = AppNavigationRequest.extractRequestedTab(
            flags = AppNavigationRequest.FLAG_LAUNCHED_FROM_HISTORY,
        ) {
            extraRead = true
            "health"
        }
        assertNull(tab)
        assertFalse(extraRead)
    }

    @Test
    fun extractRequestedTabCatchesRuntimeExceptionFromMalformedExtras() {
        val tab = AppNavigationRequest.extractRequestedTab(flags = 0) {
            throw RuntimeException("BadParcelableException")
        }
        assertNull(tab)
    }
}

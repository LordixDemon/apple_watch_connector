package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Intent
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

/** Delivers validated one-shot tab requests from launch intents to Flutter. */
internal class AppNavigationAdapter(
    initialIntent: Intent?,
    engine: FlutterEngine,
) {
    private val channel = MethodChannel(
        engine.dartExecutor.binaryMessenger,
        CHANNEL,
    )
    private var pendingTab: String? = AppNavigationRequest.tabFor(initialIntent)

    init {
        if (pendingTab != null) {
            try {
                initialIntent?.removeExtra(AppNavigationRequest.EXTRA_OPEN_TAB)
            } catch (_: RuntimeException) {
            }
        }
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "getPendingTab" -> {
                    val tab = pendingTab
                    pendingTab = null
                    result.success(tab)
                }
                else -> result.notImplemented()
            }
        }
    }

    /** Called from [MainActivity.onNewIntent] while the Flutter engine is alive. */
    fun handleIntent(intent: Intent) {
        val tab = AppNavigationRequest.tabFor(intent) ?: return
        try {
            intent.removeExtra(AppNavigationRequest.EXTRA_OPEN_TAB)
        } catch (_: RuntimeException) {
        }
        pendingTab = tab
        channel.invokeMethod(
            "openTab",
            mapOf("tab" to tab),
            object : MethodChannel.Result {
                override fun success(result: Any?) {
                    if (pendingTab == tab) pendingTab = null
                }

                override fun error(errorCode: String, errorMessage: String?, errorDetails: Any?) = Unit

                override fun notImplemented() = Unit
            },
        )
    }

    fun close() {
        channel.setMethodCallHandler(null)
    }

    companion object {
        const val CHANNEL = "dev.applewatchandroid.companion/navigation"
        const val EXTRA_OPEN_TAB = AppNavigationRequest.EXTRA_OPEN_TAB
        const val TAB_HEALTH = AppNavigationRequest.TAB_HEALTH
    }
}

/** Pure-Kotlin fail-closed allowlist for tab keys arriving from launch intents. */
internal object AppNavigationRequest {
    const val EXTRA_OPEN_TAB = "dev.applewatchandroid.companion.extra.OPEN_TAB"
    const val TAB_HEALTH = "health"
    const val FLAG_LAUNCHED_FROM_HISTORY = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY

    fun extractRequestedTab(flags: Int, readExtra: () -> String?): String? {
        if ((flags and FLAG_LAUNCHED_FROM_HISTORY) != 0) return null
        val raw = try {
            readExtra()
        } catch (_: RuntimeException) {
            return null
        }
        return tabFor(raw)
    }

    fun tabFor(intent: Intent?): String? {
        if (intent == null) return null
        return extractRequestedTab(intent.flags) {
            intent.getStringExtra(EXTRA_OPEN_TAB)
        }
    }

    fun tabFor(raw: String?): String? =
        raw?.takeIf { it == TAB_HEALTH }
}

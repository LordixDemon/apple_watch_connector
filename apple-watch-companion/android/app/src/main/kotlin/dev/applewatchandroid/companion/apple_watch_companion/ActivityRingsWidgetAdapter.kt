package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Context
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMethodCodec

/** Receives compact activity totals from Flutter and refreshes all home widgets. */
internal class ActivityRingsWidgetAdapter(
    context: Context,
    engine: FlutterEngine,
) {
    private val appContext = context.applicationContext
    private val messenger = engine.dartExecutor.binaryMessenger
    private val channel = MethodChannel(
        messenger,
        CHANNEL,
        StandardMethodCodec.INSTANCE,
        messenger.makeBackgroundTaskQueue(),
    )

    init {
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "update" -> {
                    val parsed = try {
                        ActivityRingsSnapshotCodec.fromChannelUpdate(call.arguments)
                    } catch (_: IllegalArgumentException) {
                        result.error("INVALID", "Invalid activity widget snapshot", null)
                        return@setMethodCallHandler
                    }
                    if (!parsed.snapshot.hasRingValues) {
                        // Empty ring data is a no-op (never wipes yesterday's snapshot).
                        result.success(true)
                        return@setMethodCallHandler
                    }
                    val nowMs = System.currentTimeMillis()
                    val todayIso = ActivityRingsWidgetPolicy.todayIso(nowMs)
                    val outcome = ActivityRingsWidgetStore.update(
                        context = appContext,
                        incoming = parsed.snapshot,
                        allowOlder = parsed.allowOlder,
                        todayIso = todayIso,
                        nowMs = nowMs,
                    )
                    if (outcome.changed || outcome.dayRolloverRedrawNeeded) {
                        ActivityRingsWidgetProvider.updateAll(appContext)
                    }
                    result.success(true)
                }
                "clear" -> {
                    ActivityRingsWidgetStore.clear(appContext)
                    ActivityRingsWidgetProvider.updateAll(appContext)
                    result.success(true)
                }
                else -> result.notImplemented()
            }
        }
    }

    fun close() {
        channel.setMethodCallHandler(null)
    }

    companion object {
        const val CHANNEL = "dev.applewatchandroid.companion/activity_widget"
    }
}

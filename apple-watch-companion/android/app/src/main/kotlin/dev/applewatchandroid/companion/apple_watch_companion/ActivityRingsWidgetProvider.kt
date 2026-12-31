package dev.applewatchandroid.companion.apple_watch_companion

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

/** Single-threaded serializer for all widget store reads, bitmap renders, and AppWidget updates. */
internal object ActivityRingsWidgetExecutor {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "aw-activity-widget").apply { isDaemon = true }
    }

    fun execute(task: Runnable) {
        executor.execute(task)
    }
}

/** 2D widget size buckets treating `0` dimensions as unknown (defaulting to [MEDIUM]). */
internal enum class LayoutBucket(val ringSizeDp: Int) {
    COMPACT(ActivityRingsWidgetRenderer.COMPACT_SIZE_DP),
    MEDIUM(ActivityRingsWidgetRenderer.MEDIUM_SIZE_DP),
    STANDARD(ActivityRingsWidgetRenderer.STANDARD_SIZE_DP);

    companion object {
        private const val COMPACT_MAX_WIDTH_DP = 259
        private const val COMPACT_MAX_HEIGHT_DP = 109
        private const val STANDARD_MIN_WIDTH_DP = 320
        private const val STANDARD_MIN_HEIGHT_DP = 136

        fun select(minWidthDp: Int, minHeightDp: Int): LayoutBucket = when {
            (minWidthDp in 1..COMPACT_MAX_WIDTH_DP) ||
                (minHeightDp in 1..COMPACT_MAX_HEIGHT_DP) -> COMPACT
            (minWidthDp == 0 || minWidthDp >= STANDARD_MIN_WIDTH_DP) &&
                minHeightDp >= STANDARD_MIN_HEIGHT_DP -> STANDARD
            else -> MEDIUM
        }
    }
}

/** Intersects broadcast-supplied widget IDs with currently registered IDs, preserving order. */
internal fun filterRegisteredIds(requested: IntArray, registered: IntArray): IntArray {
    if (requested.isEmpty() || registered.isEmpty()) return IntArray(0)
    val registeredSet = registered.toHashSet()
    val valid = LinkedHashSet<Int>(requested.size)
    for (id in requested) {
        if (id in registeredSet) {
            valid.add(id)
        }
    }
    return valid.toIntArray()
}

/** Android home-screen widget for today's Move, Exercise and Stand rings. */
class ActivityRingsWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BuildConfig.NATIVE_FACE_PROFILE_ISOLATED) return
        when (intent.action) {
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED,
            -> {
                val appContext = context.applicationContext
                runAsync { finishOnce ->
                    try {
                        renderRegisteredLocked(appContext)
                    } finally {
                        finishOnce()
                    }
                }
                return
            }
        }
        try {
            super.onReceive(context, intent)
        } catch (_: RuntimeException) {
            // Ignore malformed external broadcast extras.
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (BuildConfig.NATIVE_FACE_PROFILE_ISOLATED) return
        val appContext = context.applicationContext
        val requestedIds = appWidgetIds.copyOf()
        runAsync { finishOnce ->
            val manager = AppWidgetManager.getInstance(appContext)
            val registered = manager.getAppWidgetIds(componentName(appContext))
            val validIds = filterRegisteredIds(requestedIds, registered)
            if (validIds.isEmpty()) {
                finishOnce()
                return@runAsync
            }

            // Always render cached data for valid widgets immediately (even when
            // Bridge refresh is cooldown-skipped or coalesced).
            renderWidgetsLocked(appContext, manager, validIds)

            ActivityRingsBridgeRefresher.refresh(appContext) { rawJson ->
                try {
                    ActivityRingsWidgetExecutor.execute {
                        try {
                            val refreshed = rawJson?.let(ActivityRingsSnapshotCodec::fromHealthDashboardJson)
                            if (refreshed != null && refreshed.hasRingValues) {
                                val nowMs = System.currentTimeMillis()
                                val todayIso = ActivityRingsWidgetPolicy.todayIso(nowMs)
                                val outcome = ActivityRingsWidgetStore.update(
                                    context = appContext,
                                    incoming = refreshed,
                                    allowOlder = false,
                                    todayIso = todayIso,
                                    nowMs = nowMs,
                                )
                                if (outcome.changed || outcome.dayRolloverRedrawNeeded) {
                                    renderRegisteredLocked(appContext)
                                }
                            }
                        } finally {
                            finishOnce()
                        }
                    }
                } catch (_: Throwable) {
                    finishOnce()
                }
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        if (BuildConfig.NATIVE_FACE_PROFILE_ISOLATED) return
        val appContext = context.applicationContext
        runAsync { finishOnce ->
            try {
                val manager = AppWidgetManager.getInstance(appContext)
                val registered = manager.getAppWidgetIds(componentName(appContext))
                if (appWidgetId in registered) {
                    renderWidgetsLocked(appContext, manager, intArrayOf(appWidgetId))
                }
            } finally {
                finishOnce()
            }
        }
    }

    override fun onDisabled(context: Context) {
        if (BuildConfig.NATIVE_FACE_PROFILE_ISOLATED) return
        val appContext = context.applicationContext
        runAsync { finishOnce ->
            try {
                val manager = AppWidgetManager.getInstance(appContext)
                if (manager.getAppWidgetIds(componentName(appContext)).isEmpty()) {
                    ActivityRingsWidgetStore.clear(appContext)
                }
            } finally {
                finishOnce()
            }
        }
    }

    private fun runAsync(task: (finishOnce: () -> Unit) -> Unit) {
        val pending: PendingResult? = goAsync()
        val finished = AtomicBoolean(false)
        val finishOnce = {
            if (finished.compareAndSet(false, true)) {
                try {
                    pending?.finish()
                } catch (_: RuntimeException) {
                }
            }
        }
        try {
            ActivityRingsWidgetExecutor.execute {
                try {
                    task(finishOnce)
                } catch (_: Throwable) {
                    finishOnce()
                }
            }
        } catch (_: Throwable) {
            finishOnce()
        }
    }

    companion object {
        private const val LAUNCH_REQUEST_CODE = 1001

        fun updateAll(context: Context) {
            if (BuildConfig.NATIVE_FACE_PROFILE_ISOLATED) return
            val appContext = context.applicationContext
            try {
                ActivityRingsWidgetExecutor.execute {
                    renderRegisteredLocked(appContext)
                }
            } catch (_: Throwable) {
            }
        }

        private fun componentName(context: Context): ComponentName =
            ComponentName(context, ActivityRingsWidgetProvider::class.java)

        private fun renderRegisteredLocked(appContext: Context) {
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(componentName(appContext))
            if (ids.isEmpty()) return
            renderWidgetsLocked(appContext, manager, ids)
        }

        private fun renderWidgetsLocked(
            appContext: Context,
            manager: AppWidgetManager,
            widgetIds: IntArray,
        ) {
            if (widgetIds.isEmpty()) return
            val snapshot = ActivityRingsWidgetStore.read(appContext)
            val nowMs = System.currentTimeMillis()
            val todayIso = ActivityRingsWidgetPolicy.todayIso(nowMs)
            val density = appContext.resources.displayMetrics.density
            // Per-invocation local bitmap map, recycled strictly after all synchronous
            // updateAppWidget() calls finish parcelling the bitmaps.
            val bitmaps = mutableMapOf<Int, Bitmap>()
            try {
                for (widgetId in widgetIds) {
                    val options = manager.getAppWidgetOptions(widgetId)
                    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                    val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                    val bucket = LayoutBucket.select(minWidth, minHeight)
                    val ringSizePx = ActivityRingsWidgetRenderer.bitmapPxFor(bucket.ringSizeDp, density)
                    val bitmap = bitmaps.getOrPut(ringSizePx) {
                        ActivityRingsWidgetRenderer.render(
                            context = appContext,
                            snapshot = snapshot,
                            sizeDp = bucket.ringSizeDp,
                            targetPx = ringSizePx,
                        )
                    }
                    val views = buildRemoteViews(
                        context = appContext,
                        bucket = bucket,
                        bitmap = bitmap,
                        snapshot = snapshot,
                        nowMs = nowMs,
                        todayIso = todayIso,
                    )
                    manager.updateAppWidget(widgetId, views)
                }
                ActivityRingsWidgetStore.markRenderedDay(appContext, todayIso)
            } finally {
                for (bitmap in bitmaps.values) {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }
                bitmaps.clear()
            }
        }

        private fun buildRemoteViews(
            context: Context,
            bucket: LayoutBucket,
            bitmap: Bitmap,
            snapshot: ActivityRingsSnapshot?,
            nowMs: Long,
            todayIso: String,
        ): RemoteViews {
            val layout = when (bucket) {
                LayoutBucket.COMPACT -> R.layout.activity_rings_widget_compact
                LayoutBucket.MEDIUM -> R.layout.activity_rings_widget_medium
                LayoutBucket.STANDARD -> R.layout.activity_rings_widget_standard
            }
            val views = RemoteViews(context.packageName, layout)
            views.setImageViewBitmap(R.id.widget_rings, bitmap)

            if (snapshot == null || !snapshot.hasRingValues) {
                views.setViewVisibility(R.id.widget_metrics, View.GONE)
                views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
                views.setViewVisibility(R.id.widget_status, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_metrics, View.VISIBLE)
                views.setViewVisibility(R.id.widget_empty, View.GONE)
                val missing = context.getString(R.string.activity_widget_value_missing)
                bindMetric(
                    views = views,
                    valueId = R.id.widget_move_value,
                    slashId = R.id.widget_move_slash,
                    goalId = R.id.widget_move_goal,
                    value = snapshot.activeEnergyKcal,
                    goal = snapshot.activeEnergyGoalKcal,
                    missingText = missing,
                )
                bindMetric(
                    views = views,
                    valueId = R.id.widget_exercise_value,
                    slashId = R.id.widget_exercise_slash,
                    goalId = R.id.widget_exercise_goal,
                    value = snapshot.exerciseMinutes,
                    goal = snapshot.exerciseGoalMinutes,
                    missingText = missing,
                )
                bindMetric(
                    views = views,
                    valueId = R.id.widget_stand_value,
                    slashId = R.id.widget_stand_slash,
                    goalId = R.id.widget_stand_goal,
                    value = snapshot.standHours?.toDouble(),
                    goal = snapshot.standHourGoal?.toDouble(),
                    missingText = missing,
                )
                val status = ActivityRingsWidgetPolicy.statusFor(
                    snapshot = snapshot,
                    nowMs = nowMs,
                    todayIso = todayIso,
                )
                val statusParts = buildList {
                    if (status.paused) add(context.getString(R.string.activity_widget_paused))
                    if (status.stale) add(context.getString(R.string.activity_widget_not_synced_today))
                }
                if (statusParts.isEmpty()) {
                    views.setViewVisibility(R.id.widget_status, View.GONE)
                } else {
                    views.setTextViewText(
                        R.id.widget_status,
                        statusParts.joinToString(
                            context.getString(R.string.activity_widget_status_separator),
                        ),
                    )
                    views.setViewVisibility(R.id.widget_status, View.VISIBLE)
                }
            }

            views.setOnClickPendingIntent(R.id.widget_root, launchIntent(context))
            return views
        }

        private fun bindMetric(
            views: RemoteViews,
            valueId: Int,
            slashId: Int,
            goalId: Int,
            value: Double?,
            goal: Double?,
            missingText: String,
        ) {
            views.setTextViewText(
                valueId,
                if (value != null) formatWhole(value, missingText) else missingText,
            )
            if (goal != null) {
                views.setTextViewText(goalId, formatWhole(goal, missingText))
                views.setViewVisibility(slashId, View.VISIBLE)
                views.setViewVisibility(goalId, View.VISIBLE)
            } else {
                views.setViewVisibility(slashId, View.GONE)
                views.setViewVisibility(goalId, View.GONE)
            }
        }

        private fun formatWhole(value: Double, missingText: String): String {
            if (!value.isFinite() || value < 0.0) return missingText
            return value.roundToLong().toString()
        }

        private fun launchIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
                putExtra(
                    AppNavigationRequest.EXTRA_OPEN_TAB,
                    AppNavigationRequest.TAB_HEALTH,
                )
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                LAUNCH_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Context

/** Thread-safe app-private persistence for the single latest activity snapshot and rendered day. */
internal object ActivityRingsWidgetStore {
    private const val PREFS_NAME = "aw_activity_rings_widget"
    private const val KEY_SNAPSHOT = "snapshot_v1"
    private const val KEY_RENDERED_DAY = "rendered_day_v1"

    data class UpdateResult(
        val changed: Boolean,
        val dayRolloverRedrawNeeded: Boolean,
    )

    @Synchronized
    fun read(context: Context): ActivityRingsSnapshot? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SNAPSHOT, null)
        return ActivityRingsSnapshotCodec.fromJson(raw)
    }

    @Synchronized
    fun readRenderedDay(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RENDERED_DAY, null)

    @Synchronized
    fun update(
        context: Context,
        incoming: ActivityRingsSnapshot,
        allowOlder: Boolean,
        todayIso: String,
        nowMs: Long = System.currentTimeMillis(),
    ): UpdateResult {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = ActivityRingsSnapshotCodec.fromJson(prefs.getString(KEY_SNAPSHOT, null))
        val lastRenderedDay = prefs.getString(KEY_RENDERED_DAY, null)
        // Compute rollover before any early return so midnight transitions always redraw.
        val dayRolloverRedrawNeeded = existing != null && lastRenderedDay != todayIso
        val stored = ActivityRingsWidgetPolicy.resolve(
            existing = existing,
            incoming = incoming,
            allowOlder = allowOlder,
            nowMs = nowMs,
        ) ?: return UpdateResult(
            changed = false,
            dayRolloverRedrawNeeded = dayRolloverRedrawNeeded,
        )
        val encoded = ActivityRingsSnapshotCodec.toJson(stored)
        val committed = prefs.edit().putString(KEY_SNAPSHOT, encoded).commit()
        return UpdateResult(
            changed = committed,
            dayRolloverRedrawNeeded = dayRolloverRedrawNeeded,
        )
    }

    @Synchronized
    fun clear(context: Context): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_SNAPSHOT) && !prefs.contains(KEY_RENDERED_DAY)) return false
        return prefs.edit()
            .remove(KEY_SNAPSHOT)
            .remove(KEY_RENDERED_DAY)
            .commit()
    }

    @Synchronized
    fun markRenderedDay(context: Context, todayIso: String) {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_RENDERED_DAY, null) == todayIso) return
        prefs.edit().putString(KEY_RENDERED_DAY, todayIso).commit()
    }
}

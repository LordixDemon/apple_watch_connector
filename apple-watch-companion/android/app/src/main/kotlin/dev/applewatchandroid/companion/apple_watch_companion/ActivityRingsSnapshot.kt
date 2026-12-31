package dev.applewatchandroid.companion.apple_watch_companion

import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor

/**
 * Minimal activity totals needed by the home-screen widget.
 * Contains no pairing identifiers, sample UUIDs, or health history.
 */
internal data class ActivityRingsSnapshot(
    val dateIso: String? = null,
    val generatedAtMs: Long = 0L,
    val activeEnergyKcal: Double? = null,
    val activeEnergyGoalKcal: Double? = null,
    val exerciseMinutes: Double? = null,
    val exerciseGoalMinutes: Double? = null,
    val standHours: Int? = null,
    val standHourGoal: Int? = null,
    val ringsPaused: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    val hasRingValues: Boolean
        get() = activeEnergyKcal != null || exerciseMinutes != null || standHours != null

    fun sameContent(other: ActivityRingsSnapshot): Boolean =
        dateIso == other.dateIso &&
            activeEnergyKcal == other.activeEnergyKcal &&
            activeEnergyGoalKcal == other.activeEnergyGoalKcal &&
            exerciseMinutes == other.exerciseMinutes &&
            exerciseGoalMinutes == other.exerciseGoalMinutes &&
            standHours == other.standHours &&
            standHourGoal == other.standHourGoal &&
            ringsPaused == other.ringsPaused

    fun isStaleForDay(todayIso: String, nowMs: Long = 0L): Boolean =
        if (dateIso != null) {
            dateIso != todayIso
        } else {
            updatedAtMs > 0L && nowMs > 0L && nowMs - updatedAtMs > ActivityRingsWidgetPolicy.STALE_AFTER_MS
        }
}

internal data class ActivityRingsChannelUpdate(
    val snapshot: ActivityRingsSnapshot,
    val allowOlder: Boolean,
)

internal data class ActivityRingsWidgetStatus(
    val paused: Boolean,
    val stale: Boolean,
)

internal object ActivityRingsWidgetPolicy {
    internal const val STALE_AFTER_MS = 24L * 60L * 60L * 1000L

    fun todayIso(nowMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        format.timeZone = timeZone
        return format.format(Date(nowMs))
    }

    fun statusFor(
        snapshot: ActivityRingsSnapshot,
        nowMs: Long,
        todayIso: String,
    ): ActivityRingsWidgetStatus = ActivityRingsWidgetStatus(
        paused = snapshot.ringsPaused,
        stale = snapshot.isStaleForDay(todayIso = todayIso, nowMs = nowMs),
    )

    /**
     * Returns the snapshot to persist, or null when the incoming snapshot has
     * no observed totals, is identical in content, or is older than what is
     * already stored (when [allowOlder] is false).
     */
    fun resolve(
        existing: ActivityRingsSnapshot?,
        incoming: ActivityRingsSnapshot,
        allowOlder: Boolean,
        nowMs: Long,
    ): ActivityRingsSnapshot? {
        if (!incoming.hasRingValues) return null
        if (existing != null) {
            if (incoming.sameContent(existing)) return null
            if (!allowOlder) {
                val incomingAt = incoming.generatedAtMs
                val existingAt = existing.generatedAtMs
                if (existingAt > 0L && (incomingAt <= 0L || incomingAt < existingAt)) return null
            }
        }
        return incoming.copy(updatedAtMs = nowMs)
    }
}

internal object ActivityRingsSnapshotCodec {
    private const val SCHEMA_VERSION = 1
    internal const val MAX_JSON_BYTES = 131_072
    internal const val MAX_ACTIVE_ENERGY_KCAL = 50_000.0
    internal const val MAX_EXERCISE_MINUTES = 10_000.0
    internal const val MAX_STAND_HOURS = 30
    private const val TWO_TO_63_DOUBLE = 9223372036854775808.0

    private val BIG_DECIMAL_MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE)
    private val DATE_PATTERN = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
    private val UTC = TimeZone.getTimeZone("UTC")

    private val SNAPSHOT_KEYS = setOf(
        "dateIso",
        "generatedAtMs",
        "activeEnergyKcal",
        "activeEnergyGoalKcal",
        "exerciseMinutes",
        "exerciseGoalMinutes",
        "standHours",
        "standHourGoal",
        "ringsPaused",
    )
    private val CHANNEL_UPDATE_KEYS = SNAPSHOT_KEYS + "allowOlder"

    /** API-24-safe strict proleptic Gregorian YYYY-MM-DD validator. */
    fun isValidDateIso(raw: String): Boolean {
        val match = DATE_PATTERN.matchEntire(raw) ?: return false
        val year = match.groupValues[1].toIntOrNull() ?: return false
        val month = match.groupValues[2].toIntOrNull() ?: return false
        val day = match.groupValues[3].toIntOrNull() ?: return false
        if (year !in 1..9999 || month !in 1..12 || day !in 1..31) return false
        val calendar = GregorianCalendar(UTC, Locale.US).apply {
            gregorianChange = Date(Long.MIN_VALUE)
            isLenient = false
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
        }
        return try {
            calendar.timeInMillis
            calendar.get(Calendar.YEAR) == year &&
                calendar.get(Calendar.MONTH) == month - 1 &&
                calendar.get(Calendar.DAY_OF_MONTH) == day
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun fromChannelUpdate(raw: Any?): ActivityRingsChannelUpdate {
        val map = raw as? Map<*, *> ?: throw IllegalArgumentException("Expected a snapshot map")
        require(map.keys.all { it is String && it in CHANNEL_UPDATE_KEYS }) {
            "Unexpected channel update field"
        }
        val allowOlder = if (map.containsKey("allowOlder")) {
            val flag = map["allowOlder"]
            require(flag is Boolean) { "Invalid allowOlder" }
            flag
        } else {
            false
        }
        val snapshotMap = if (map.containsKey("allowOlder")) {
            map.filterKeys { it != "allowOlder" }
        } else {
            map
        }
        return ActivityRingsChannelUpdate(
            snapshot = fromChannelMap(snapshotMap),
            allowOlder = allowOlder,
        )
    }

    fun fromChannelMap(raw: Any?): ActivityRingsSnapshot {
        val map = raw as? Map<*, *> ?: throw IllegalArgumentException("Expected a snapshot map")
        require(map.keys.all { it is String && it in SNAPSHOT_KEYS }) {
            "Unexpected snapshot field"
        }
        val date = map["dateIso"]?.let { value ->
            require(value is String && isValidDateIso(value)) { "Invalid dateIso" }
            value
        }
        val paused = when (val value = map["ringsPaused"]) {
            null -> false
            is Boolean -> value
            else -> throw IllegalArgumentException("Invalid ringsPaused")
        }
        return ActivityRingsSnapshot(
            dateIso = date,
            generatedAtMs = parseNonNegativeLong(map["generatedAtMs"], "generatedAtMs") ?: 0L,
            activeEnergyKcal = parseBoundedDouble(
                map["activeEnergyKcal"],
                "activeEnergyKcal",
                0.0,
                MAX_ACTIVE_ENERGY_KCAL,
            ),
            activeEnergyGoalKcal = parseOptionalPositiveGoalDouble(
                map["activeEnergyGoalKcal"],
                "activeEnergyGoalKcal",
                MAX_ACTIVE_ENERGY_KCAL,
            ),
            exerciseMinutes = parseBoundedDouble(
                map["exerciseMinutes"],
                "exerciseMinutes",
                0.0,
                MAX_EXERCISE_MINUTES,
            ),
            exerciseGoalMinutes = parseOptionalPositiveGoalDouble(
                map["exerciseGoalMinutes"],
                "exerciseGoalMinutes",
                MAX_EXERCISE_MINUTES,
            ),
            standHours = parseBoundedWholeInt(
                map["standHours"],
                "standHours",
                0,
                MAX_STAND_HOURS,
            ),
            standHourGoal = parseOptionalPositiveGoalInt(
                map["standHourGoal"],
                "standHourGoal",
                MAX_STAND_HOURS,
            ),
            ringsPaused = paused,
        )
    }

    fun fromHealthDashboardJson(raw: String): ActivityRingsSnapshot? {
        if (raw.isBlank() ||
            raw.length > MAX_JSON_BYTES ||
            raw.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES
        ) {
            return null
        }
        return try {
            val root = JSONObject(raw)
            val activity = root.optJSONObject("activity") ?: return null
            val generatedAtMs = parseNonNegativeLong(jsonValue(root, "generatedAtMs"), "generatedAtMs") ?: 0L
            val paused = parseOptionalBoolean(jsonValue(activity, "ringsPaused"), "ringsPaused")
            ActivityRingsSnapshot(
                dateIso = optionalJsonDate(activity, "dateIso"),
                generatedAtMs = generatedAtMs,
                activeEnergyKcal = parseBoundedDouble(
                    jsonValue(activity, "activeEnergyKcal"),
                    "activeEnergyKcal",
                    0.0,
                    MAX_ACTIVE_ENERGY_KCAL,
                ),
                activeEnergyGoalKcal = parseOptionalPositiveGoalDouble(
                    jsonValue(activity, "activeEnergyGoalKcal"),
                    "activeEnergyGoalKcal",
                    MAX_ACTIVE_ENERGY_KCAL,
                ),
                exerciseMinutes = parseBoundedDouble(
                    jsonValue(activity, "exerciseMinutes"),
                    "exerciseMinutes",
                    0.0,
                    MAX_EXERCISE_MINUTES,
                ),
                exerciseGoalMinutes = parseOptionalPositiveGoalDouble(
                    jsonValue(activity, "exerciseGoalMinutes"),
                    "exerciseGoalMinutes",
                    MAX_EXERCISE_MINUTES,
                ),
                standHours = parseBoundedWholeInt(
                    jsonValue(activity, "standHours"),
                    "standHours",
                    0,
                    MAX_STAND_HOURS,
                ),
                standHourGoal = parseOptionalPositiveGoalInt(
                    jsonValue(activity, "standHourGoal"),
                    "standHourGoal",
                    MAX_STAND_HOURS,
                ),
                ringsPaused = paused,
            )
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun toJson(snapshot: ActivityRingsSnapshot): String = JSONObject().apply {
        put("schemaVersion", SCHEMA_VERSION)
        snapshot.dateIso?.let { put("dateIso", it) }
        snapshot.activeEnergyKcal?.let { put("activeEnergyKcal", it) }
        snapshot.activeEnergyGoalKcal?.let { put("activeEnergyGoalKcal", it) }
        snapshot.exerciseMinutes?.let { put("exerciseMinutes", it) }
        snapshot.exerciseGoalMinutes?.let { put("exerciseGoalMinutes", it) }
        snapshot.standHours?.let { put("standHours", it) }
        snapshot.standHourGoal?.let { put("standHourGoal", it) }
        put("ringsPaused", snapshot.ringsPaused)
        put("generatedAtMs", snapshot.generatedAtMs)
        put("updatedAtMs", snapshot.updatedAtMs)
    }.toString()

    fun fromJson(raw: String?): ActivityRingsSnapshot? {
        if (raw.isNullOrBlank() ||
            raw.length > MAX_JSON_BYTES ||
            raw.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES
        ) {
            return null
        }
        return try {
            val root = JSONObject(raw)
            if (root.optInt("schemaVersion", -1) != SCHEMA_VERSION) return null
            ActivityRingsSnapshot(
                dateIso = optionalJsonDate(root, "dateIso"),
                generatedAtMs = parseNonNegativeLong(jsonValue(root, "generatedAtMs"), "generatedAtMs") ?: 0L,
                activeEnergyKcal = parseBoundedDouble(
                    jsonValue(root, "activeEnergyKcal"),
                    "activeEnergyKcal",
                    0.0,
                    MAX_ACTIVE_ENERGY_KCAL,
                ),
                activeEnergyGoalKcal = parseOptionalPositiveGoalDouble(
                    jsonValue(root, "activeEnergyGoalKcal"),
                    "activeEnergyGoalKcal",
                    MAX_ACTIVE_ENERGY_KCAL,
                ),
                exerciseMinutes = parseBoundedDouble(
                    jsonValue(root, "exerciseMinutes"),
                    "exerciseMinutes",
                    0.0,
                    MAX_EXERCISE_MINUTES,
                ),
                exerciseGoalMinutes = parseOptionalPositiveGoalDouble(
                    jsonValue(root, "exerciseGoalMinutes"),
                    "exerciseGoalMinutes",
                    MAX_EXERCISE_MINUTES,
                ),
                standHours = parseBoundedWholeInt(
                    jsonValue(root, "standHours"),
                    "standHours",
                    0,
                    MAX_STAND_HOURS,
                ),
                standHourGoal = parseOptionalPositiveGoalInt(
                    jsonValue(root, "standHourGoal"),
                    "standHourGoal",
                    MAX_STAND_HOURS,
                ),
                ringsPaused = parseOptionalBoolean(jsonValue(root, "ringsPaused"), "ringsPaused"),
                updatedAtMs = parseNonNegativeLong(jsonValue(root, "updatedAtMs"), "updatedAtMs") ?: 0L,
            )
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun resolve(
        existing: ActivityRingsSnapshot?,
        incoming: ActivityRingsSnapshot,
        allowOlder: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): ActivityRingsSnapshot? = ActivityRingsWidgetPolicy.resolve(
        existing = existing,
        incoming = incoming,
        allowOlder = allowOlder,
        nowMs = nowMs,
    )

    private fun jsonValue(obj: JSONObject, key: String): Any? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.opt(key)
        return if (v === JSONObject.NULL) null else v
    }

    private fun optionalJsonDate(obj: JSONObject, key: String): String? {
        val value = jsonValue(obj, key) as? String ?: return null
        return value.takeIf { isValidDateIso(it) }
    }

    private fun parseOptionalBoolean(value: Any?, key: String): Boolean = when (value) {
        null -> false
        is Boolean -> value
        else -> throw IllegalArgumentException("Invalid $key")
    }

    private fun parseBoundedDouble(
        value: Any?,
        key: String,
        minimum: Double,
        maximum: Double,
    ): Double? {
        if (value == null) return null
        if (value !is Number || value is BigInteger) {
            throw IllegalArgumentException("Invalid $key")
        }
        val d = value.toDouble()
        require(d.isFinite() && d in minimum..maximum) { "Invalid $key" }
        return if (d == 0.0) 0.0 else d
    }

    /**
     * Optional positive goal parser: rejects wrong non-numeric types (and
     * [BigInteger] / non-finite floats), while coercing numeric `<= 0` or
     * out-of-range values to `null` instead of dropping the snapshot.
     */
    private fun parseOptionalPositiveGoalDouble(
        value: Any?,
        key: String,
        maximum: Double,
    ): Double? {
        if (value == null) return null
        if (value !is Number || value is BigInteger) {
            throw IllegalArgumentException("Invalid $key")
        }
        if (value is BigDecimal) {
            if (value.signum() <= 0 || value.compareTo(BigDecimal.valueOf(maximum)) > 0) {
                return null
            }
            val d = value.toDouble()
            return if (!d.isFinite() || d <= 0.0 || d > maximum) null else d
        }
        val d = value.toDouble()
        require(d.isFinite()) { "Invalid $key" }
        if (d <= 0.0 || d > maximum) return null
        return d
    }

    private fun parseBoundedWholeInt(
        value: Any?,
        key: String,
        minimum: Int,
        maximum: Int,
    ): Int? {
        if (value == null) return null
        return when (value) {
            is Byte, is Short, is Int, is Long -> {
                val l = (value as Number).toLong()
                require(l in minimum.toLong()..maximum.toLong()) { "Invalid $key" }
                l.toInt()
            }
            is BigInteger -> throw IllegalArgumentException("Invalid $key")
            is BigDecimal -> {
                require(
                    value.stripTrailingZeros().scale() <= 0 &&
                        value.compareTo(BigDecimal.valueOf(minimum.toLong())) >= 0 &&
                        value.compareTo(BigDecimal.valueOf(maximum.toLong())) <= 0,
                ) { "Invalid $key" }
                value.intValueExact()
            }
            is Float, is Double -> {
                val d = (value as Number).toDouble()
                require(
                    d.isFinite() &&
                        d == floor(d) &&
                        d >= minimum.toDouble() &&
                        d <= maximum.toDouble(),
                ) { "Invalid $key" }
                d.toInt()
            }
            else -> throw IllegalArgumentException("Invalid $key")
        }
    }

    /**
     * Optional positive whole-number goal parser: rejects wrong non-numeric
     * types, [BigInteger], non-finite values, and fractional decimals, while
     * coercing out-of-range whole numbers (`<= 0` or `> maximum`) to `null`.
     */
    private fun parseOptionalPositiveGoalInt(
        value: Any?,
        key: String,
        maximum: Int,
    ): Int? {
        if (value == null) return null
        return when (value) {
            is Byte, is Short, is Int, is Long -> {
                val l = (value as Number).toLong()
                if (l !in 1L..maximum.toLong()) null else l.toInt()
            }
            is BigInteger -> throw IllegalArgumentException("Invalid $key")
            is BigDecimal -> {
                require(value.stripTrailingZeros().scale() <= 0) { "Invalid $key" }
                if (value.compareTo(BigDecimal.ONE) < 0 ||
                    value.compareTo(BigDecimal.valueOf(maximum.toLong())) > 0
                ) {
                    null
                } else {
                    value.intValueExact()
                }
            }
            is Float, is Double -> {
                val d = (value as Number).toDouble()
                require(d.isFinite() && d == floor(d)) { "Invalid $key" }
                if (d < 1.0 || d > maximum.toDouble()) null else d.toInt()
            }
            else -> throw IllegalArgumentException("Invalid $key")
        }
    }

    private fun parseNonNegativeLong(value: Any?, key: String): Long? {
        if (value == null) return null
        return when (value) {
            is Byte -> value.toLong().also { require(it >= 0L) { "Invalid $key" } }
            is Short -> value.toLong().also { require(it >= 0L) { "Invalid $key" } }
            is Int -> value.toLong().also { require(it >= 0L) { "Invalid $key" } }
            is Long -> value.also { require(it >= 0L) { "Invalid $key" } }
            is BigInteger -> throw IllegalArgumentException("Invalid $key")
            is BigDecimal -> {
                require(
                    value.signum() >= 0 &&
                        value.compareTo(BIG_DECIMAL_MAX_LONG) <= 0 &&
                        value.stripTrailingZeros().scale() <= 0,
                ) { "Invalid $key" }
                value.longValueExact()
            }
            is Float, is Double -> {
                val d = (value as Number).toDouble()
                require(
                    d.isFinite() &&
                        d >= 0.0 &&
                        d < TWO_TO_63_DOUBLE &&
                        d == floor(d),
                ) { "Invalid $key" }
                d.toLong()
            }
            else -> throw IllegalArgumentException("Invalid $key")
        }
    }
}

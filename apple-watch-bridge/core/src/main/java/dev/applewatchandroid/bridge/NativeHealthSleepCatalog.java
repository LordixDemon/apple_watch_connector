package dev.applewatchandroid.bridge;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * HealthKit {@code HKCategoryValueSleepAnalysis} vocabulary and sleep-window constants.
 *
 * <p>Category codes follow Apple's public {@code HKCategoryValues.h} enum
 * ({@code 0=InBed}, {@code 1=AsleepUnspecified}, {@code 2=Awake}, {@code 3=AsleepCore},
 * {@code 4=AsleepDeep}, {@code 5=AsleepREM}). Unknown numeric values stay {@code null}
 * rather than being coerced into asleep or silently dropped.</p>
 *
 * <p>{@link #SLEEP_DAY_BOUNDARY_HOUR} reflects {@code kHKSleepDayBoundaryHour = 18} from
 * HealthKit's exported constant table. Because the direction of date attribution
 * (morning wake date vs. 18:00 boundary start date) is not derivable from the numeric
 * constant alone, both policies are modeled explicitly in {@link DayBoundaryAttribution}.</p>
 */
final class NativeHealthSleepCatalog {
    static final long SLEEP_ANALYSIS_TYPE_CODE = NativeHealthTypeCatalog.CODE_SLEEP_ANALYSIS;
    static final int SLEEP_DAY_BOUNDARY_HOUR = 18;
    static final double SLEEP_SESSION_GAP_SECONDS = 2.0 * 3600.0;
    static final long APPLE_REFERENCE_EPOCH_SECONDS = 978307200L;
    static final long APPLE_REFERENCE_EPOCH_MILLIS = APPLE_REFERENCE_EPOCH_SECONDS * 1000L;

    enum Stage {
        IN_BED(0L, "inBed", false, false),
        ASLEEP_UNSPECIFIED(1L, "asleepUnspecified", true, false),
        AWAKE(2L, "awake", false, true),
        ASLEEP_CORE(3L, "core", true, true),
        ASLEEP_DEEP(4L, "deep", true, true),
        ASLEEP_REM(5L, "rem", true, true);

        private final long code;
        private final String key;
        private final boolean asleep;
        private final boolean detailedStage;

        Stage(long code, String key, boolean asleep, boolean detailedStage) {
            this.code = code;
            this.key = key;
            this.asleep = asleep;
            this.detailedStage = detailedStage;
        }

        long code() {
            return code;
        }

        String key() {
            return key;
        }

        boolean isAsleep() {
            return asleep;
        }

        boolean isDetailedStage() {
            return detailedStage;
        }

        static Stage fromCategoryValue(Long value) {
            if (value == null) return null;
            return switch (value.intValue()) {
                case 0 -> value == 0L ? IN_BED : null;
                case 1 -> value == 1L ? ASLEEP_UNSPECIFIED : null;
                case 2 -> value == 2L ? AWAKE : null;
                case 3 -> value == 3L ? ASLEEP_CORE : null;
                case 4 -> value == 4L ? ASLEEP_DEEP : null;
                case 5 -> value == 5L ? ASLEEP_REM : null;
                default -> null;
            };
        }
    }

    /** Explicit attribution policy for {@code kHKSleepDayBoundaryHour = 18}. */
    enum DayBoundaryAttribution {
        /** Calendar date on which the sleep session ends (morning wake date). */
        MORNING_WAKE_DATE,
        /** Calendar date on which the 18:00 sleep-day window opened ({@code floor(sessionStart - 18h)}). */
        BOUNDARY_START_DATE
    }

    private NativeHealthSleepCatalog() { }

    static long toEpochMillis(double referenceSeconds) {
        if (!Double.isFinite(referenceSeconds)) {
            throw new IllegalArgumentException("Non-finite Apple reference seconds");
        }
        return Math.round(referenceSeconds * 1000.0) + APPLE_REFERENCE_EPOCH_MILLIS;
    }

    static Instant toInstant(double referenceSeconds) {
        return Instant.ofEpochMilli(toEpochMillis(referenceSeconds));
    }

    static ZonedDateTime toZonedDateTime(double referenceSeconds, ZoneId zone) {
        if (zone == null) throw new IllegalArgumentException("Missing time zone");
        return toInstant(referenceSeconds).atZone(zone);
    }
}

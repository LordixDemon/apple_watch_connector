package dev.applewatchandroid.bridge;

import android.annotation.TargetApi;
import android.health.connect.datatypes.MindfulnessSessionRecord;
import android.health.connect.datatypes.Record;

import java.time.Instant;

/**
 * API 36+ Health Connect record builders. Only class-loaded behind
 * {@code Build.VERSION.SDK_INT >= 36} so API 33–35 never verify API 36 record classes.
 */
@TargetApi(36)
final class HealthConnectRecordsApi36 {
    private HealthConnectRecordsApi36() { }

    static void validateMindfulness(HealthSessionProjection.Mindfulness session) {
        if (session.end() <= session.start()) {
            throw new IllegalArgumentException("Mindfulness session end must be after start");
        }
    }

    static Record mindfulness(String id, long version, HealthSessionProjection.Mindfulness session) {
        validateMindfulness(session);
        return new MindfulnessSessionRecord.Builder(
                HealthConnectRecords.watchMetadata(id, version, true),
                Instant.ofEpochMilli(session.start()),
                Instant.ofEpochMilli(session.end()),
                MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_UNKNOWN)
                .build();
    }
}

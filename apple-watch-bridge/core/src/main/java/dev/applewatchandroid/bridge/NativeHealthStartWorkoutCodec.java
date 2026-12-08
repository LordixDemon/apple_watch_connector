package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * Native watchOS 26.2 NanoSync Message ID 8 ({@code HDCodableStartWorkoutAppRequest} /
 * {@code HDCodableStartWorkoutAppResponse}) over {@code com.apple.private.alloy.health.sync.classc}.
 *
 * <p>Wire schema verified directly from watchOS 26.2 {@code HealthDaemon.framework}
 * ({@code -[HDCodableStartWorkoutAppRequest writeTo:]} &
 * {@code -[HDWorkoutManager(Platform) _receivedStartWorkoutAppRequest:completion:]}),
 * {@code WorkoutKitServices.framework} ({@code WorkoutKitXPCService}), and
 * {@code WorkoutCore.framework} ({@code MirroredStart} & {@code WOHealthBridgeProtoPersistence}):</p>
 * <ul>
 *   <li>Field 1: {@code requestIdentifier} (UTF-8 uppercase UUID string)</li>
 *   <li>Field 2: {@code applicationIdentifier} (3rd-party companion bundle ID — fails with HKError 550 for 1st-party Watch apps)</li>
 *   <li>Field 3: {@code workoutConfiguration} (used only with Field 2)</li>
 *   <li>Field 4: {@code workoutPlanData} (binary {@code WorkoutKit.WorkoutPlan} protobuf — opens Workout preview)</li>
 *   <li>Field 5: {@code mirroredStartData} (UTF-8 JSON {@code WorkoutCore.MirroredStart} wrapping
 *       {@code WOHealthBridgeProtoPersistence} — launches {@code SessionTrackerApp} in foreground and starts
 *       optical 1 Hz PPG immediately)</li>
 * </ul>
 */
final class NativeHealthStartWorkoutCodec {
    static final int MESSAGE_ID_START_WORKOUT_APP = 8;
    /** Exact priority used by iOS 26.2 HDNanoSyncManager sendStartWorkoutAppRequest: (mov w2, #0x1). */
    static final int PRIORITY_DEFAULT = 1;
    static final int PRIORITY_URGENT = 2;
    private static final double APPLE_EPOCH_OFFSET_SECONDS = 978307200.0;

    /** HKWorkoutActivityTypeOther (3000) — wakes continuous 1 Hz optical PPG heart rate collection. */
    static final long ACTIVITY_TYPE_OTHER = 3000L;
    /** HKWorkoutSessionLocationTypeIndoor (2). */
    static final long LOCATION_TYPE_INDOOR = 2L;
    /** WorkoutKit open goal enum wire value (4). */
    private static final long WORKOUT_PLAN_GOAL_OPEN = 4L;
    /** WorkoutCore.MirroredStartContentType.healthBridgeProtoPersistence rawValue (0). */
    static final int MIRRORED_CONTENT_TYPE_PROTO_PERSISTENCE = 0;
    /** WorkoutCore.MirroredStartContentType.prewarmWorkoutWatchApp rawValue (1). */
    static final int MIRRORED_CONTENT_TYPE_PREWARM = 1;
    /** NLWorkoutStartSource mirrored start rawValue verified from LiveWorkoutConfiguration.isMirroredStart (19). */
    static final int START_SOURCE_MIRRORED = 19;

    /**
     * Exact Apple NSKeyedArchiver binary plist for {@code FIUIWorkoutActivityType}
     * ({@code HKWorkoutActivityTypeOther = 3000}, {@code isIndoor = true}, {@code location = 2}),
     * produced by iOS 26.2 {@code WorkoutCore.framework}.
     */
    private static final String ACTIVITY_TYPE_OTHER_INDOOR_BPLIST_B64 =
            "YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEICVRyb290gAGlCwwcIilVJG51bGzYDQ4PEBESExQVFhcYGRoZG1YkY2xhc3NfEB9GSVVJV29ya291dEFjdGl2aXR5VHlwZUlzSW5kb29yXxAfRklVSVdvcmtvdXRBY3Rpdml0eVR5cGVNZXRhZGF0YV8QJ0ZJVUlXb3Jrb3V0QWN0aXZpdHlUeXBlUGFydE9mTXVsdGlzcG9ydF8QJUZJVUlXb3Jrb3V0QWN0aXZpdHlUeXBlVHJ1ZUlkZW50aWZpZXJfEB9GSVVJV29ya291dEFjdGl2aXR5VHlwZUxvY2F0aW9uXxAhRklVSVdvcmtvdXRBY3Rpdml0eVR5cGVJZGVudGlmaWVyXxAoTkxTZXNzaW9uQXV4aWxpYXJ5QWN0aXZpdHlUeXBlSWRlbnRpZmllcoAECYACCBELuBACEADTHR4NHyAhV05TLmtleXNaTlMub2JqZWN0c6CggAPSIyQlJlokY2xhc3NuYW1lWCRjbGFzc2VzXE5TRGljdGlvbmFyeaInKFxOU0RpY3Rpb25hcnlYTlNPYmplY3TSIyQqK18QF0ZJVUlXb3Jrb3V0QWN0aXZpdHlUeXBloiwoXxAXRklVSVdvcmtvdXRBY3Rpdml0eVR5cGUACAARABoAJAApADIANwBJAEwAUQBTAFkAXwBwAHcAmQC7AOUBDQEvAVMBfgGAAYEBgwGEAYcBiQGLAZIBmgGlAaYBpwGpAa4BuQHCAc8B0gHfAegB7QIHAgoAAAAAAAACAQAAAAAAAAAtAAAAAAAAAAAAAAAAAAACJA==";

    /**
     * Exact Apple NSKeyedArchiver binary plist for {@code NLSessionActivityGoal} (Open Goal, type 0),
     * produced by iOS 26.2 {@code WorkoutCore.framework}.
     */
    private static final String GOAL_OPEN_BPLIST_B64 =
            "YnBsaXN0MDDUAQIDBAUGBwpYJHZlcnNpb25ZJGFyY2hpdmVyVCR0b3BYJG9iamVjdHMSAAGGoF8QD05TS2V5ZWRBcmNoaXZlctEICVRyb290gAGjCwwVVSRudWxs1A0ODxAREhMUXxAdTkxTZXNzaW9uQWN0aXZpdHlHb2FsUXVhbnRpdHlfEBpOTFNlc3Npb25BY3Rpdml0eUdvYWxWYWx1ZV8QJ05MU2Vzc2lvbkFjdGl2aXR5R29hbEdvYWxUeXBlSWRlbnRpZmllclYkY2xhc3OAACMAAAAAAAAAABAAgALSFhcYGVokY2xhc3NuYW1lWCRjbGFzc2VzXxAVTkxTZXNzaW9uQWN0aXZpdHlHb2FsohobXxAVTkxTZXNzaW9uQWN0aXZpdHlHb2FsWE5TT2JqZWN0AAgAEQAaACQAKQAyADcASQBMAFEAUwBXAF0AZgCGAKMAzQDUANYA3wDhAOMA6ADzAPwBFAEXAS8AAAAAAAACAQAAAAAAAAAcAAAAAAAAAAAAAAAAAAABOA==";

    record Response(String requestIdentifier, boolean success, String errorDomain, Long errorCode) {
        @Override public String toString() {
            return "StartWorkoutAppResponse(success=" + success
                    + (errorDomain != null ? ", domain=" + errorDomain : "")
                    + (errorCode != null ? ", code=" + errorCode : "") + ")";
        }
    }

    private NativeHealthStartWorkoutCodec() { }

    /**
     * Encodes Apple's native watchOS 26.2 NanoSync Message ID 8 request using compact Field 4
     * ({@code workoutPlanData}, 55-byte {@code WorkoutKit.WorkoutPlan} protobuf for Indoor Other / Open Goal).
     *
     * <p>Routes directly through {@code HDWorkoutManager} Branch 2 → {@code WorkoutKitXPCService}
     * {@code openWorkoutApp(withWorkoutPlan:)} → {@code FBSOpenApplicationService} for
     * {@code com.apple.SessionTrackerApp}, fitting in a single unfragmented TCP/IDS frame (~410 bytes)
     * without hitting the 3rd-party {@code LSApplicationProxy} check (HKError 550).</p>
     */
    static byte[] encodeHeartRateWakeupRequest(UUID requestId) {
        return encodeWorkoutPlanHeartRateRequest(requestId, UUID.randomUUID());
    }

    static byte[] encodePrewarmWatchAppRequest(UUID requestId) {
        requireUuidV4(requestId);
        byte[] mirroredBytes = ("{\"contentType\":" + MIRRORED_CONTENT_TYPE_PREWARM
                + ",\"contentData\":\"\",\"startSource\":" + START_SOURCE_MIRRORED + "}")
                .getBytes(StandardCharsets.UTF_8);
        var frame = new ByteArrayOutputStream();
        writeDefaultHeader(frame);
        writeStringField(frame, 1, requestId.toString().toUpperCase(Locale.ROOT));
        writeBytesField(frame, 5, mirroredBytes);
        return frame.toByteArray();
    }

    static byte[] encodeMirroredStartHeartRateRequest(UUID requestId, UUID workoutUuid, double appleRefSec) {
        requireUuidV4(requestId);
        requireUuidV4(workoutUuid);

        byte[] protoPersistence = encodeHealthBridgeProtoPersistence(workoutUuid, appleRefSec);
        try {
            String contentDataB64 = Base64.getEncoder().encodeToString(protoPersistence);
            String mirroredJson = "{\"contentType\":" + MIRRORED_CONTENT_TYPE_PROTO_PERSISTENCE
                    + ",\"contentData\":\"" + contentDataB64
                    + "\",\"startSource\":" + START_SOURCE_MIRRORED + "}";
            byte[] mirroredBytes = mirroredJson.getBytes(StandardCharsets.UTF_8);

            var frame = new ByteArrayOutputStream();
            writeDefaultHeader(frame);
            writeStringField(frame, 1, requestId.toString().toUpperCase(Locale.ROOT));
            // Field 5 = mirroredStartData (NO field 2/3 so HDWorkoutManager routes straight to WorkoutKitXPCService!)
            writeBytesField(frame, 5, mirroredBytes);
            return frame.toByteArray();
        } finally {
            Arrays.fill(protoPersistence, (byte) 0);
        }
    }

    /**
     * Encodes a NanoSync Message ID 8 request using Field 4 ({@code workoutPlanData}) —
     * opens Apple Watch Workout app for an open Indoor Other workout.
     */
    static byte[] encodeWorkoutPlanHeartRateRequest(UUID requestId, UUID workoutUuid) {
        requireUuidV4(requestId);
        requireUuidV4(workoutUuid);
        byte[] planProto = encodeWorkoutPlanBinary(workoutUuid);
        var frame = new ByteArrayOutputStream();
        writeDefaultHeader(frame);
        writeStringField(frame, 1, requestId.toString().toUpperCase(Locale.ROOT));
        writeBytesField(frame, 4, planProto);
        return frame.toByteArray();
    }

    /** Encodes the 55-byte {@code WorkoutKit.WorkoutPlan} binary protobuf for Other / Indoor / Open. */
    static byte[] encodeWorkoutPlanBinary(UUID workoutUuid) {
        String uuidStr = workoutUuid.toString().toUpperCase(Locale.ROOT);
        var goalMsg = new ByteArrayOutputStream();
        writeVarintField(goalMsg, 1, WORKOUT_PLAN_GOAL_OPEN);

        var singleGoalMsg = new ByteArrayOutputStream();
        writeVarintField(singleGoalMsg, 1, ACTIVITY_TYPE_OTHER);
        writeVarintField(singleGoalMsg, 2, LOCATION_TYPE_INDOOR);
        writeBytesField(singleGoalMsg, 4, goalMsg.toByteArray());

        var plan = new ByteArrayOutputStream();
        writeStringField(plan, 9, uuidStr);
        writeBytesField(plan, 10, singleGoalMsg.toByteArray());
        writeVarintField(plan, 1000, 1L);
        writeVarintField(plan, 1002, 5L);
        return plan.toByteArray();
    }

    /**
     * Encodes {@code WOHealthBridgeProtoPersistence} matching iOS 26.2 {@code WorkoutHealthBridge.framework}
     * field-for-field ({@code version=1, type=2, uuid, keyedNumbers, keyedDates, persistedData, persistedProtoData,
     * objectState=0, objectModificationTimeSinceReferenceDate}).
     */
    static byte[] encodeHealthBridgeProtoPersistence(UUID workoutUuid, double appleRefSec) {
        String uuidStr = workoutUuid.toString().toUpperCase(Locale.ROOT);
        String tsJson = String.format(Locale.ROOT, "%.6f", appleRefSec);

        String persistedJson = "{\"activityType\":\"" + ACTIVITY_TYPE_OTHER_INDOOR_BPLIST_B64 + "\""
                + ",\"occurrence\":{\"countModificationDate\":" + tsJson
                + ",\"count\":1,\"creationDate\":" + tsJson
                + ",\"modificationDate\":" + tsJson + "}"
                + ",\"goal\":\"" + GOAL_OPEN_BPLIST_B64 + "\""
                + ",\"type\":1,\"uuid\":\"" + uuidStr + "\"}";

        var out = new ByteArrayOutputStream();
        writeVarintField(out, 1, 1L); // version = 1
        writeVarintField(out, 2, 2L); // type = 2 (WorkoutConfiguration)
        writeBytesField(out, 3, uuidBytes(workoutUuid)); // uuid (16 bytes)

        // Field 4: repeated WOHealthBridgeKeyedNumber { 1=key, 2=double }
        writeKeyedDouble(out, 4, "configuration_type", 1.0);
        writeKeyedDouble(out, 4, "occurrence_count", 1.0);
        writeKeyedDouble(out, 4, "goal_type", 0.0);

        // Field 6: repeated WOHealthBridgeKeyedDate { 1=key, 2=double }
        writeKeyedDouble(out, 6, "occurrence_creation_date", appleRefSec);
        writeKeyedDouble(out, 6, "occurrence_count_modification_date", appleRefSec);
        writeKeyedDouble(out, 6, "occurrence_modification_date", appleRefSec);

        // Field 8: persistedData (UTF-8 JSON)
        writeBytesField(out, 8, persistedJson.getBytes(StandardCharsets.UTF_8));
        // Field 9: persistedProtoData (55-byte WorkoutPlan binary protobuf)
        writeBytesField(out, 9, encodeWorkoutPlanBinary(workoutUuid));
        // Field 10: objectState = 0
        writeVarintField(out, 10, 0L);
        // Field 11: objectModificationTimeSinceReferenceDate (double)
        writeDoubleField(out, 11, appleRefSec);
        return out.toByteArray();
    }

    /** Decodes a NanoSync Message ID 8 {@code HDCodableStartWorkoutAppResponse} protobuf payload. */
    static Response decodeResponse(byte[] protobuf) {
        if (protobuf == null || protobuf.length > 65536) {
            throw new IllegalArgumentException("Invalid StartWorkoutAppResponse size");
        }
        var reader = new NativeHealthSyncCodec.Reader(protobuf);
        String requestId = null;
        boolean success = false;
        String errorDomain = null;
        Long errorCode = null;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                byte[] raw = reader.bytes();
                try {
                    requestId = new String(raw, StandardCharsets.UTF_8);
                } finally {
                    Arrays.fill(raw, (byte) 0);
                }
            } else if (field == 2 && wire == 0) {
                success = reader.varint() != 0;
            } else if (field == 3 && wire == 2) {
                byte[] errBytes = reader.bytes();
                try {
                    var errReader = new NativeHealthSyncCodec.Reader(errBytes);
                    while (errReader.hasNext()) {
                        int eTag = errReader.tag();
                        int eField = eTag >>> 3;
                        int eWire = eTag & 7;
                        if (eField == 1 && eWire == 2) {
                            byte[] dom = errReader.bytes();
                            try {
                                errorDomain = new String(dom, StandardCharsets.UTF_8);
                            } finally {
                                Arrays.fill(dom, (byte) 0);
                            }
                        } else if (eField == 2 && eWire == 0) {
                            errorCode = errReader.varint();
                        } else {
                            errReader.skip(eTag);
                        }
                    }
                } finally {
                    Arrays.fill(errBytes, (byte) 0);
                }
            } else {
                reader.skip(tag);
            }
        }
        return new Response(requestId, success, errorDomain, errorCode);
    }

    private static void requireUuidV4(UUID id) {
        if (id == null || id.version() != 4 || id.variant() != 2) {
            throw new IllegalArgumentException("Invalid UUID v4");
        }
    }

    private static void writeDefaultHeader(ByteArrayOutputStream frame) {
        // 3-byte NanoSync request header: uint16 little-endian messageId (8) + uint8 priority (1 = default, matching iOS 26.2 HDNanoSyncManager).
        frame.write(MESSAGE_ID_START_WORKOUT_APP & 0xff);
        frame.write((MESSAGE_ID_START_WORKOUT_APP >>> 8) & 0xff);
        frame.write(PRIORITY_DEFAULT & 0xff);
    }

    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .array();
    }

    private static void writeKeyedDouble(ByteArrayOutputStream out, int field, String key, double value) {
        var sub = new ByteArrayOutputStream();
        writeStringField(sub, 1, key);
        writeDoubleField(sub, 2, value);
        writeBytesField(out, field, sub.toByteArray());
    }

    private static void writeDoubleField(ByteArrayOutputStream out, int field, double value) {
        writeVarint(out, ((long) field << 3) | 1L);
        long bits = Double.doubleToRawLongBits(value);
        for (int i = 0; i < 8; i++) {
            out.write((int) ((bits >>> (8 * i)) & 0xffL));
        }
    }

    private static void writeStringField(ByteArrayOutputStream out, int field, String value) {
        writeBytesField(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] value) {
        try {
            writeVarint(out, ((long) field << 3) | 2L);
            writeVarint(out, value.length);
            out.writeBytes(value);
        } finally {
            Arrays.fill(value, (byte) 0);
        }
    }

    private static void writeVarintField(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, (long) field << 3);
        writeVarint(out, value);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) (v & 0x7fL) | 0x80);
            v >>>= 7;
        }
        out.write((int) v);
    }
}

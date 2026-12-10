package dev.applewatchandroid.bridge;

/** Watch 21S71 SDUnlockStateRequest/Response. These are capability reports, not authorization. */
final class NativePairedUnlockStatus {
    static final String TOPIC = "com.apple.private.alloy.continuity.auth";
    static final String COMMAND = "WATCH_UNLOCK_STATE";
    static final String PROTECTED_COMMAND = "WATCH_UNLOCK_PROTECTED_STATE";
    static final int REQUEST = 3, RESPONSE = 4;

    record State(boolean unlockWithPhoneEnabled, boolean passcodeEnabled) { }

    static byte[] request() { return new byte[]{8, 1}; }

    static State response(byte[] payload) {
        if (payload == null || payload.length != 6) throw invalid();
        int seen = 0;
        boolean enabled = false, passcode = false;
        for (int offset = 0; offset < payload.length; offset += 2) {
            int tag = payload[offset] & 255, value = payload[offset + 1] & 255;
            if (tag != 8 && tag != 16 && tag != 24 || value > 1) throw invalid();
            int bit = 1 << (tag >>> 3);
            if ((seen & bit) != 0 || tag == 8 && value != 1) throw invalid();
            seen |= bit;
            if (tag == 16) enabled = value == 1;
            if (tag == 24) passcode = value == 1;
        }
        if (seen != 14) throw invalid();
        return new State(enabled, passcode);
    }

    static byte[] commandPayload(String command) {
        if (!COMMAND.equals(command) && !PROTECTED_COMMAND.equals(command)) throw invalid();
        return request();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid Watch unlock-status message");
    }
}

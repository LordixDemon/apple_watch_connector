package dev.applewatchandroid.bridge;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * watchOS pairedunlockd remote-action codec ({@code com.apple.private.alloy.pairedunlock}).
 *
 * <p>Supports only the production pair-for-unlock remote action ({@code actionID = 4}) that asks
 * the Watch to show its own passcode prompt during Unlock-with-iPhone setup, plus bounded decoding
 * of {@code PUProtoRequestCompleted} ({@code 203}) completion status. No raw payload/hex/varint
 * dumpers or passcode-state debug probes are exposed.</p>
 */
final class NativePairedUnlockAction {
    static final String TOPIC = "com.apple.private.alloy.pairedunlock";
    static final int START_REMOTE_ACTION = 100;
    static final int ACTION_PAIR_FOR_UNLOCK = 4;
    static final int PASSCODE_STATE = 202;
    static final int REQUEST_COMPLETED = 203;
    static final String COMMAND_SETUP_PROMPT = "PAIRED_UNLOCK_SETUP_PROMPT:";
    static final String RESULT_PREFIX = "PAIRED_UNLOCK_SETUP_RESULT:";
    private static final int MAX_COMPLETED_PAYLOAD = 64 * 1024;

    record Result(boolean success, boolean hasError) { }

    private NativePairedUnlockAction() { }

    static boolean allows(String command) {
        try {
            parseSetupPromptPasscodeType(command);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String setupPromptCommand(int passcodeType) {
        if (passcodeType < 0 || passcodeType > 2) {
            throw invalid();
        }
        return COMMAND_SETUP_PROMPT + passcodeType;
    }

    static int parseSetupPromptPasscodeType(String command) {
        if (command == null
                || !command.startsWith(COMMAND_SETUP_PROMPT)
                || command.length() != COMMAND_SETUP_PROMPT.length() + 1) {
            throw invalid();
        }
        int value = command.charAt(command.length() - 1) - '0';
        if (value < 0 || value > 2) {
            throw invalid();
        }
        return value;
    }

    /**
     * Encodes {@code PUProtoStartRemoteAction} for {@link #ACTION_PAIR_FOR_UNLOCK}.
     * Field 2 ({@code passcodeType}) is omitted when {@code 0}.
     */
    static byte[] startPairForUnlock(int passcodeType) {
        if (passcodeType < 0 || passcodeType > 2) {
            throw invalid();
        }
        return passcodeType == 0
                ? new byte[]{8, ACTION_PAIR_FOR_UNLOCK}
                : new byte[]{8, ACTION_PAIR_FOR_UNLOCK, 16, (byte) passcodeType};
    }

    static byte[] commandPayload(String command) {
        return startPairForUnlock(parseSetupPromptPasscodeType(command));
    }

    static void requireStartPairForUnlockPayload(byte[] payload) {
        if (payload == null) {
            throw invalid();
        }
        if (Arrays.equals(payload, new byte[]{8, ACTION_PAIR_FOR_UNLOCK})
                || Arrays.equals(payload, new byte[]{8, ACTION_PAIR_FOR_UNLOCK, 16, 1})
                || Arrays.equals(payload, new byte[]{8, ACTION_PAIR_FOR_UNLOCK, 16, 2})) {
            return;
        }
        throw invalid();
    }

    /**
     * Parses bounded completion status from {@code PUProtoRequestCompleted} ({@code 203}):
     * field 1 = {@code messageID} (uint32), field 2 = {@code success} (bool),
     * optional field 3 = {@code errorData} (bytes). Never exposes error text or raw bytes.
     */
    static Result decodeRequestCompleted(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_COMPLETED_PAYLOAD) {
            throw invalid();
        }
        Map<Integer, List<Object>> root = AppleKeychainWire.fields(payload);
        byte[] errorDataCopy = null;
        try {
            long messageId = AppleKeychainWire.number(root, 1);
            if (messageId < 0 || messageId > 0xffffffffL) {
                throw invalid();
            }
            long successRaw = AppleKeychainWire.number(root, 2);
            if (successRaw != 0 && successRaw != 1) {
                throw invalid();
            }
            boolean hasError = false;
            if (root.containsKey(3)) {
                errorDataCopy = AppleKeychainWire.data(root, 3).clone();
                hasError = errorDataCopy.length > 0;
            }
            return new Result(successRaw == 1, hasError);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        } finally {
            if (errorDataCopy != null) {
                Arrays.fill(errorDataCopy, (byte) 0);
            }
            IdsMessageProtectionIdentity.wipeValues(root);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid paired-unlock action message");
    }
}

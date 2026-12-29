package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Public projection only: pairing keys, accounts, PIN and credentials never enter IPC. */
final class CompanionSessionState {
    static final int MAX_JOURNAL_CHARS = 24_000;
    static final int MAX_INLINE_HEX_CHARS = 96;
    static final String OMITTED_HEX_PLACEHOLDER = "<hex omitted; full in bluetooth-runs.log>";
    private static final String[] BULKY_HEX_KEYS = {
        "rawEncryptedOrPublicIKE=",
        "rawEncryptedIKE=",
        "rawIKE=",
        "raw=",
        "bytes=",
        "buffered=",
        "x448Public=",
        "hex=",
        "acl="
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static Bundle identity = new Bundle();
    private static Bundle setup = new Bundle();
    private static String connection = "DISCONNECTED";
    private static String journal = "";
    private static String softwareUpdateJson;
    private static boolean scheduled;

    static void add(Runnable listener) { LISTENERS.add(listener); }
    static void remove(Runnable listener) { LISTENERS.remove(listener); }
    static void notificationRelayChanged() { changed(); }
    static void healthExportChanged() { changed(); }
    static synchronized Bundle snapshot() {
        Bundle result = new Bundle(identity);
        result.putAll(setup);
        result.putString("connectionStatus", connection);
        result.putString("bridgeJournal", journal);
        if (softwareUpdateJson != null) result.putString("softwareUpdateJson", softwareUpdateJson);
        return result;
    }
    static synchronized void softwareUpdate(String observation) { softwareUpdateJson = observation; changed(); }
    static synchronized void connection(String status) { connection = status; changed(); }
    static synchronized void setup(Bundle state) { setup = new Bundle(state); changed(); }
    static synchronized void clearForUnpair() {
        Bundle clearedIdentity = new Bundle();
        clearedIdentity.putBoolean("identityKnown", true);
        clearedIdentity.putBoolean("hasPair", false);
        identity = clearedIdentity;
        Bundle clearedSetup = new Bundle();
        clearedSetup.putString("setupPhase", "IDLE");
        clearedSetup.putBoolean("setupRunning", false);
        setup = clearedSetup;
        connection = "DISCONNECTED";
        softwareUpdateJson = null;
        changed();
    }
    static synchronized String currentJournal() { return journal; }
    static synchronized void journal(CharSequence value) {
        String text = value == null ? "" : value.toString();
        journal = boundJournalTail(compactForCompanionJournal(text), MAX_JOURNAL_CHARS);
        changed();
    }
    static synchronized void log(String entry) {
        // The operational transport is very noisy. Keep a bounded, redacted diagnostic tail.
        if (entry == null || BridgeJournal.isHighFrequencyNoise(entry)) return;
        String compacted = compactForCompanionJournal(entry);
        journal = boundJournalTail(journal + compacted + "\n", MAX_JOURNAL_CHARS);
        changed();
    }

    static String compactForCompanionJournal(String text) {
        if (text == null || text.isEmpty()) return "";
        int len = text.length();
        StringBuilder out = null;
        int copiedUpTo = 0;
        int i = 0;
        while (i < len) {
            if (i == 0 || isKeyPrefixBoundary(text.charAt(i - 1))) {
                int matchedValStart = -1;
                int hexEnd = -1;
                for (String key : BULKY_HEX_KEYS) {
                    if (text.startsWith(key, i)) {
                        matchedValStart = i + key.length();
                        hexEnd = findBulkyHexDumpEnd(text, matchedValStart);
                        break;
                    }
                }
                if (hexEnd > matchedValStart) {
                    if (out == null) {
                        out = new StringBuilder(len);
                    }
                    out.append(text, copiedUpTo, matchedValStart)
                            .append(OMITTED_HEX_PLACEHOLDER);
                    copiedUpTo = hexEnd;
                    i = hexEnd;
                    continue;
                }
            }
            i++;
        }
        if (out == null) return text;
        out.append(text, copiedUpTo, len);
        return out.toString();
    }

    private static int findBulkyHexDumpEnd(String text, int valStart) {
        int len = text.length();
        // Mode A: spaced 2-hex-digit bytes (matching HciCodec.toHex).
        if (valStart + 2 <= len
                && isAsciiHex(text.charAt(valStart))
                && isAsciiHex(text.charAt(valStart + 1))
                && isHexValueDelimiter(text, valStart + 2)) {
            int end = valStart + 2;
            while (end + 3 <= len
                    && text.charAt(end) == ' '
                    && isAsciiHex(text.charAt(end + 1))
                    && isAsciiHex(text.charAt(end + 2))
                    && isHexValueDelimiter(text, end + 3)) {
                end += 3;
            }
            if (end - valStart > MAX_INLINE_HEX_CHARS) {
                return end;
            }
        }
        // Mode B: unspaced even-length hex run.
        int p = valStart;
        boolean hasDigitOrUpper = false;
        while (p < len && isAsciiHex(text.charAt(p))) {
            char c = text.charAt(p);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F')) {
                hasDigitOrUpper = true;
            }
            p++;
        }
        int runLen = p - valStart;
        if (runLen > MAX_INLINE_HEX_CHARS
                && (runLen & 1) == 0
                && hasDigitOrUpper
                && isHexValueDelimiter(text, p)) {
            return p;
        }
        return -1;
    }

    private static boolean isKeyPrefixBoundary(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isAsciiHex(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'A' && c <= 'F')
                || (c >= 'a' && c <= 'f');
    }

    private static boolean isHexValueDelimiter(String text, int pos) {
        if (pos >= text.length()) return true;
        char c = text.charAt(pos);
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == '.' || c == ';' || c == ',' || c == ')' || c == ']';
    }

    static String boundJournalTail(String text, int maxChars) {
        if (text == null || text.isEmpty() || maxChars <= 0) return "";
        if (text.length() <= maxChars) return text;
        int start = text.length() - maxChars;
        if (start > 0 && text.charAt(start - 1) != '\n') {
            int newline = text.indexOf('\n', start);
            if (newline >= 0 && newline + 1 < text.length()) {
                return text.substring(newline + 1);
            }
        }
        if (start > 0 && start < text.length()
                && Character.isLowSurrogate(text.charAt(start))
                && Character.isHighSurrogate(text.charAt(start - 1))) {
            start++;
        }
        return text.substring(start);
    }
    private static synchronized void changed() {
        if (scheduled) return;
        scheduled = true;
        MAIN.postDelayed(() -> {
            synchronized (CompanionSessionState.class) { scheduled = false; }
            for (Runnable listener : LISTENERS) listener.run();
        }, 100);
    }
    static void refreshIdentity(Context source) {
        Context context = source.getApplicationContext();
        IO.execute(() -> {
            Bundle result = new Bundle();
            result.putBoolean("identityKnown", true);
            PairingSessionRecord record = null;
            try {
                java.io.File file = new java.io.File(context.getFilesDir(), "pairing-session.v2.aesgcm");
                if (!file.exists()) {
                    result.putBoolean("hasPair", false);
                    synchronized (CompanionSessionState.class) { identity = result; changed(); }
                    return;
                }
                record = new BridgeIdentityStore(context, ignored -> {}).readRecord();
                String pair = OperationalSessionPolicy.pairingId(record);
                result.putBoolean("hasPair", true);
                result.putString("pairId", pair);
                result.putString("pairState", record.state().name());
                result.putInt("pairingStrategy", record.pairingStrategy().wireId());
                result.putInt("idsLinkKind", record.idsLinkKind().wireId());
                if (record.peerProductType() != null) result.putString("productType", record.peerProductType());
                if (record.peerBuildVersion() != null) result.putString("buildVersion", record.peerBuildVersion());
                String confirmed = context.getSharedPreferences("watch_operating_mode", Context.MODE_PRIVATE)
                        .getString("owner_confirmed_pairing", null);
                result.putBoolean("operationalEligible", OperationalSessionPolicy.mayUseOperationalMode(
                        record.state(), pair, confirmed, false, record.hasObservedSetupEvidence()));
                result.putBoolean("activationConfirmed", record.state().wireValue()
                        >= PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED.wireValue());
            } catch (java.io.FileNotFoundException absent) {
                result.putBoolean("hasPair", false);
            } catch (Exception unavailable) {
                // A corrupt/locked record must not look like an empty store and allow a new pair.
                result.putBoolean("identityKnown", false);
                result.putString("identityError", "Saved pairing could not be read");
            } finally { if (record != null) record.destroy(); }
            synchronized (CompanionSessionState.class) { identity = result; changed(); }
        });
    }
}

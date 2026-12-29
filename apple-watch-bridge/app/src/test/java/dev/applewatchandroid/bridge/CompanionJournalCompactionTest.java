package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Locale;
import org.junit.Test;

/**
 * Pure JVM unit tests for Companion IPC journal hex compaction and tail bounding in
 * {@link CompanionSessionState}.
 */
public final class CompanionJournalCompactionTest {

    private static final String[] ALL_BULKY_KEYS = {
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

    private static String spacedHex(int byteCount) {
        StringBuilder sb = new StringBuilder(Math.max(0, byteCount * 3 - 1));
        for (int i = 0; i < byteCount; i++) {
            if (i > 0) sb.append(' ');
            int b = (i * 37 + 0x1a) & 0xff;
            sb.append(Character.forDigit((b >>> 4) & 0x0f, 16));
            sb.append(Character.forDigit(b & 0x0f, 16));
        }
        return sb.toString();
    }

    private static String unspacedHex(int charCount, boolean uppercase) {
        StringBuilder sb = new StringBuilder(charCount);
        char[] digits = uppercase
                ? "0123456789ABCDEF".toCharArray()
                : "0123456789abcdef".toCharArray();
        for (int i = 0; i < charCount; i++) {
            sb.append(digits[(i * 7 + 3) & 0x0f]);
        }
        return sb.toString();
    }

    @Test
    public void compactsAllNineBulkyHexKeysInSpacedAndUnspacedFormats() {
        String spaced33 = spacedHex(33);
        String spaced33Upper = spaced33.toUpperCase(Locale.US);
        String unspaced98Lower = unspacedHex(98, false);
        String unspaced98Upper = unspacedHex(98, true);

        for (String key : ALL_BULKY_KEYS) {
            String spacedLine = "[WatchHal] frame " + key + spaced33;
            assertEquals(
                    "spaced lowercase compaction failed for " + key,
                    "[WatchHal] frame " + key + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                    CompanionSessionState.compactForCompanionJournal(spacedLine));

            String spacedUpperLine = "[WatchHal] frame " + key + spaced33Upper;
            assertEquals(
                    "spaced uppercase compaction failed for " + key,
                    "[WatchHal] frame " + key + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                    CompanionSessionState.compactForCompanionJournal(spacedUpperLine));

            String unspacedLowerLine = "[WatchHal] frame " + key + unspaced98Lower;
            assertEquals(
                    "unspaced lowercase compaction failed for " + key,
                    "[WatchHal] frame " + key + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                    CompanionSessionState.compactForCompanionJournal(unspacedLowerLine));

            String unspacedUpperLine = key + unspaced98Upper;
            assertEquals(
                    "unspaced uppercase at index 0 failed for " + key,
                    key + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                    CompanionSessionState.compactForCompanionJournal(unspacedUpperLine));
        }
    }

    @Test
    public void respectsExactLengthOddnessAndProseBoundaries() {
        String spaced32 = spacedHex(32);
        assertEquals(95, spaced32.length());
        String kept32 = "frame raw=" + spaced32;
        assertSame(kept32, CompanionSessionState.compactForCompanionJournal(kept32));

        String spaced33 = spacedHex(33);
        assertEquals(98, spaced33.length());
        assertEquals(
                "frame raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                CompanionSessionState.compactForCompanionJournal("frame raw=" + spaced33));
        assertEquals(
                "frame raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                CompanionSessionState.compactForCompanionJournal("frame raw=" + spaced33.toUpperCase(Locale.US)));

        String unspaced96 = unspacedHex(96, false);
        String kept96 = "frame raw=" + unspaced96;
        assertSame(kept96, CompanionSessionState.compactForCompanionJournal(kept96));

        String unspaced98 = unspacedHex(98, false);
        assertEquals(
                "frame raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER,
                CompanionSessionState.compactForCompanionJournal("frame raw=" + unspaced98));

        String unspaced99Odd = unspacedHex(99, true);
        String kept99 = "frame raw=" + unspaced99Odd;
        assertSame(kept99, CompanionSessionState.compactForCompanionJournal(kept99));

        String lowercaseSpacedProse =
                "note raw=dead beef face cafe babe fade deed feed bead cede dead beef face cafe babe fade deed feed bead cede dead beef face";
        assertSame(
                lowercaseSpacedProse,
                CompanionSessionState.compactForCompanionJournal(lowercaseSpacedProse));

        StringBuilder allLowerAlpha = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            allLowerAlpha.append((char) ('a' + (i % 6)));
        }
        String keptLowerAlpha = "note raw=" + allLowerAlpha;
        assertSame(keptLowerAlpha, CompanionSessionState.compactForCompanionJournal(keptLowerAlpha));

        String byteCount = "IKE RX bytes=214 state=ESTABLISHED";
        assertSame(byteCount, CompanionSessionState.compactForCompanionJournal(byteCount));

        String hwError = "HCI HARDWARE ERROR: code=0x01 raw=10 01.";
        assertSame(hwError, CompanionSessionState.compactForCompanionJournal(hwError));

        assertEquals("", CompanionSessionState.compactForCompanionJournal(null));
        assertEquals("", CompanionSessionState.compactForCompanionJournal(""));
    }

    @Test
    public void preservesTokenBoundariesDelimitersAndIdempotency() {
        String spaced33 = spacedHex(33);
        String x448 = unspacedHex(112, false); // 56 bytes

        assertEquals(
                "raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + " decoded=true",
                CompanionSessionState.compactForCompanionJournal("raw=" + spaced33 + " decoded=true"));

        assertEquals(
                "raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + " bytes=12",
                CompanionSessionState.compactForCompanionJournal("raw=" + spaced33 + " bytes=12"));

        assertEquals(
                "raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + " ad=1",
                CompanionSessionState.compactForCompanionJournal("raw=" + spaced33 + " ad=1"));

        assertEquals(
                "x448Public=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + " privateKeyLogged=false.",
                CompanionSessionState.compactForCompanionJournal(
                        "x448Public=" + x448 + " privateKeyLogged=false."));

        assertEquals(
                "raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + ".",
                CompanionSessionState.compactForCompanionJournal("raw=" + spaced33 + "."));

        assertEquals(
                "\traw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + ";\nacl="
                        + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + "]",
                CompanionSessionState.compactForCompanionJournal(
                        "\traw=" + spaced33 + ";\nacl=" + spaced33 + "]"));

        String prefixedKey = "foo_raw=" + spaced33;
        assertSame(prefixedKey, CompanionSessionState.compactForCompanionJournal(prefixedKey));

        String repeatedKey = "raw=raw=" + spaced33;
        assertSame(repeatedKey, CompanionSessionState.compactForCompanionJournal(repeatedKey));

        String trailingEmptyKey = "prefix raw=";
        assertSame(trailingEmptyKey, CompanionSessionState.compactForCompanionJournal(trailingEmptyKey));

        String multi = "first raw=" + spaced33 + " bytes=" + spaced33 + " tail=ok";
        String once = CompanionSessionState.compactForCompanionJournal(multi);
        String expectedMulti = "first raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER
                + " bytes=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + " tail=ok";
        assertEquals(expectedMulti, once);
        assertSame(once, CompanionSessionState.compactForCompanionJournal(once));
    }

    @Test
    public void realisticPairingLogStaysUnderJournalCapAndRetainsEarlyDiagnostics() {
        StringBuilder rawLog = new StringBuilder();
        String firstLine = "[2026-12-29 12:00:00.001 +00:00] HAL INITIALIZE: opening Bluetooth HAL";
        rawLog.append(firstLine).append('\n');
        rawLog.append("[2026-12-29 12:00:00.025 +00:00] HCI LE LOCAL FEATURES: mask=0x000001ff0000007f 2M=true extendedAdv=true\n");
        rawLog.append("[2026-12-29 12:00:00.410 +00:00] WATCH TARGET LOCKED: product=Watch7,1 watchOS=11.6.2\n");
        rawLog.append("[2026-12-29 12:00:00.620 +00:00] LE LINK NEGOTIATION: handle=0x0040 mtu=247 phy=2M\n");

        for (int i = 1; i <= 35; i++) {
            rawLog.append("[2026-12-29 12:00:01.")
                    .append(String.format(Locale.US, "%03d", i * 10))
                    .append(" +00:00] [Pairing] step=")
                    .append(i)
                    .append(" state=HANDSHAKE status=OK\n");
        }

        // Large IKE_INTERMEDIATE dumps that previously pushed early HAL/HCI lines out of the 24 KB tail.
        String dump1280 = spacedHex(1280);
        String dump1633 = spacedHex(1633);
        rawLog.append("[2026-12-29 12:00:02.100 +00:00] IKE_INTERMEDIATE TX msgId=1 bytes=1280 rawEncryptedOrPublicIKE=")
                .append(dump1280).append('\n');
        rawLog.append("[2026-12-29 12:00:02.105 +00:00] IKE_INTERMEDIATE TX msgId=1 decoded=true rawIKE=")
                .append(dump1280).append('\n');
        rawLog.append("[2026-12-29 12:00:02.420 +00:00] IKE_INTERMEDIATE RX msgId=1 bytes=1633 rawEncryptedOrPublicIKE=")
                .append(dump1633).append('\n');
        rawLog.append("[2026-12-29 12:00:02.425 +00:00] IKE_INTERMEDIATE RX msgId=1 decoded=true rawIKE=")
                .append(dump1633).append('\n');
        rawLog.append("[2026-12-29 12:00:02.800 +00:00] IKE_INTERMEDIATE TX msgId=2 bytes=1633 rawEncryptedOrPublicIKE=")
                .append(dump1633).append('\n');
        rawLog.append("[2026-12-29 12:00:02.805 +00:00] IKE_INTERMEDIATE RX msgId=2 bytes=1280 rawIKE=")
                .append(dump1280).append('\n');

        for (int i = 36; i <= 70; i++) {
            rawLog.append("[2026-12-29 12:00:03.")
                    .append(String.format(Locale.US, "%03d", (i - 35) * 10))
                    .append(" +00:00] [SMP] exchange=")
                    .append(i)
                    .append(" awaiting=PAIRING_RESPONSE\n");
        }
        String lastLine = "[2026-12-29 12:00:15.000 +00:00] SMP Pairing Response timed out";
        rawLog.append(lastLine).append('\n');

        String raw = rawLog.toString();
        assertTrue(
                "Raw uncompacted log must exceed MAX_JOURNAL_CHARS to validate eviction prevention",
                raw.length() > CompanionSessionState.MAX_JOURNAL_CHARS);

        String compacted = CompanionSessionState.compactForCompanionJournal(raw);
        String bounded = CompanionSessionState.boundJournalTail(
                compacted, CompanionSessionState.MAX_JOURNAL_CHARS);

        assertTrue(
                "Compacted realistic pairing log should fit strictly under MAX_JOURNAL_CHARS",
                bounded.length() < CompanionSessionState.MAX_JOURNAL_CHARS);
        assertTrue("First line must remain HAL INITIALIZE", bounded.startsWith(firstLine + "\n"));
        assertTrue(bounded.contains("HCI LE LOCAL FEATURES"));
        assertTrue(bounded.contains("WATCH TARGET LOCKED"));
        assertTrue(bounded.contains("LE LINK NEGOTIATION"));
        assertTrue(bounded.contains(CompanionSessionState.OMITTED_HEX_PLACEHOLDER));
        assertTrue(bounded.endsWith(lastLine + "\n"));
        assertFalse(bounded.contains(dump1280));
        assertFalse(bounded.contains(dump1633));
    }

    @Test
    public void boundJournalTailHandlesLineAlignmentEdgeCasesAndSurrogates() {
        assertEquals("", CompanionSessionState.boundJournalTail(null, 100));
        assertEquals("", CompanionSessionState.boundJournalTail("", 100));
        assertEquals("", CompanionSessionState.boundJournalTail("abc", 0));
        assertEquals("", CompanionSessionState.boundJournalTail("abc", -5));

        String exact = "alpha\nbeta\n";
        assertSame(exact, CompanionSessionState.boundJournalTail(exact, exact.length()));
        assertSame(exact, CompanionSessionState.boundJournalTail(exact, exact.length() + 10));

        // Mid-line start skips forward to the next full timestamped line.
        String multi = "[2026-12-29 12:00:00.001 +00:00] line-1\n"
                + "[2026-12-29 12:00:00.002 +00:00] line-2\n"
                + "[2026-12-29 12:00:00.003 +00:00] line-3\n";
        String aligned = CompanionSessionState.boundJournalTail(multi, 60);
        assertEquals("[2026-12-29 12:00:00.003 +00:00] line-3\n", aligned);

        // Start landing directly on '\n' advances past the newline rather than emitting a leading '\n'.
        String onNewline = "line1\nline2\n"; // len=12, start=12-7=5 -> charAt(5)=='\n'
        assertEquals("line2\n", CompanionSessionState.boundJournalTail(onNewline, 7));

        // Start landing immediately after '\n' keeps the exact line.
        assertEquals("line2\n", CompanionSessionState.boundJournalTail(onNewline, 6));

        // Single oversized line without trailing newline falls back to exact tail slice.
        assertEquals("ghij", CompanionSessionState.boundJournalTail("abcdefghij", 4));

        // Single oversized line with trailing newline does not discard the whole line.
        assertEquals("hij\n", CompanionSessionState.boundJournalTail("abcdefghij\n", 4));

        // UTF-16 surrogate pair boundary never yields a lone low surrogate.
        String withEmoji = "a\uD83D\uDE00b"; // len=4: [a, high, low, b]
        String afterMidSplit = CompanionSessionState.boundJournalTail(withEmoji, 2);
        assertEquals("b", afterMidSplit);
        assertFalse(Character.isLowSurrogate(afterMidSplit.charAt(0)));

        // Single surrogate pair bounded to maxChars=1 returns empty rather than a lone low surrogate.
        assertEquals("", CompanionSessionState.boundJournalTail("\uD83D\uDE00", 1));
    }

    @Test
    public void companionSessionStateJournalAndLogCompactFilterAndAlign() {
        try {
            CompanionSessionState.journal(null);
            assertEquals("", CompanionSessionState.currentJournal());

            CompanionSessionState.log(null);
            assertEquals("", CompanionSessionState.currentJournal());

            // High-frequency noise lines are skipped without mutating the journal.
            CompanionSessionState.log("[ERTM TX] seq=1 ack=2 len=64");
            CompanionSessionState.log("HCI COMPLETED PACKETS handle=0x0040 count=1");
            assertEquals("", CompanionSessionState.currentJournal());

            String spaced40 = spacedHex(40);
            String spaced40Upper = spaced40.toUpperCase(Locale.US);
            CompanionSessionState.log("HAL INITIALIZE: ready");
            CompanionSessionState.log("IKE_INTERMEDIATE RX rawEncryptedOrPublicIKE=" + spaced40 + " decoded=true");
            assertEquals(
                    "HAL INITIALIZE: ready\n"
                            + "IKE_INTERMEDIATE RX rawEncryptedOrPublicIKE="
                            + CompanionSessionState.OMITTED_HEX_PLACEHOLDER
                            + " decoded=true\n",
                    CompanionSessionState.currentJournal());

            // Direct journal() call compacts bulky hex dumps in the retained body.
            CompanionSessionState.journal(
                    "IKE_INTERMEDIATE TX rawEncryptedOrPublicIKE=" + spaced40Upper + " decoded=true\n");
            assertEquals(
                    "IKE_INTERMEDIATE TX rawEncryptedOrPublicIKE="
                            + CompanionSessionState.OMITTED_HEX_PLACEHOLDER
                            + " decoded=true\n",
                    CompanionSessionState.currentJournal());
            assertFalse(CompanionSessionState.currentJournal().contains(spaced40Upper));

            // Bulk journal() also compacts retained tail hex dumps and aligns to line boundaries when exceeding MAX_JOURNAL_CHARS.
            StringBuilder bulk = new StringBuilder();
            bulk.append("EARLY LINE: raw=").append(spaced40).append('\n');
            for (int i = 0; i < 600; i++) {
                bulk.append("[2026-12-29 12:00:00.")
                        .append(String.format(Locale.US, "%03d", i % 1000))
                        .append(" +00:00] entry-")
                        .append(String.format(Locale.US, "%04d", i))
                        .append(" ok\n");
            }
            bulk.append("TAIL LINE: raw=").append(spaced40Upper).append('\n');
            assertTrue(bulk.length() > CompanionSessionState.MAX_JOURNAL_CHARS);
            CompanionSessionState.journal(bulk);
            String snapshot = CompanionSessionState.currentJournal();
            assertTrue(snapshot.length() <= CompanionSessionState.MAX_JOURNAL_CHARS);
            assertTrue(
                    "Trimmed journal must start on a complete timestamped line: " + snapshot.substring(0, 40),
                    snapshot.startsWith("[2026-12-29 12:00:00."));
            assertTrue(snapshot.contains("] entry-0"));
            assertTrue(snapshot.contains("entry-0599 ok\n"));
            assertTrue(snapshot.contains("TAIL LINE: raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER));
            assertTrue(snapshot.endsWith("TAIL LINE: raw=" + CompanionSessionState.OMITTED_HEX_PLACEHOLDER + "\n"));
            assertFalse(snapshot.contains(spaced40Upper));
            assertFalse(snapshot.contains("EARLY LINE:"));
        } finally {
            CompanionSessionState.journal("");
        }
    }
}

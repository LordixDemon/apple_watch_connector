package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.UUID;
import org.junit.Test;

public final class HealthExportReceiptTest {
    private static final UUID PAIR = new UUID(0, 1);
    private static final UUID SAMPLE = new UUID(0, 2);

    @Test public void forkClientIdAndVersionAreCompatibleAcrossReplay() {
        assertEquals("apple-watch/00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000002",
                HealthExportReceipt.clientId(PAIR, SAMPLE));
        var pending = HealthExportReceipt.reserve(null, "first", 100);
        assertTrue(pending.version() > 1);
        assertFalse(pending.committed());
        assertSame(pending, HealthExportReceipt.reserve(pending, "first", 200));
        var committed = new HealthExportReceipt(pending.digest(), pending.version(), true);
        assertSame(committed, HealthExportReceipt.reserve(committed, "first", 300));
    }

    @Test public void correctedContentReservesNewVersionEvenWhenClockMovesBack() {
        var pending = HealthExportReceipt.reserve(null, "first", 1_700_000_000_000L);
        var correction = HealthExportReceipt.reserve(pending, "updated", 100);
        assertEquals(pending.version() + 1, correction.version());
        assertFalse(correction.committed());
    }

    @Test public void aPrunedLeadingStageCannotCreateOrOverwriteASleepSession() {
        UUID first = new UUID(0, 3), later = new UUID(0, 4);
        UUID originalSession = new UUID(0, 5), partialSession = new UUID(0, 6);
        var partial = new HealthSessionProjection.Sleep(partialSession, 20, 40, java.util.List.of(),
                java.util.List.of(later));
        assertNull(HealthSessionProjection.exportIdentity(partial, originalSession, java.util.Set.of(first, later)));
        var complete = new HealthSessionProjection.Sleep(partialSession, 10, 40, java.util.List.of(),
                java.util.List.of(first, later));
        assertEquals(originalSession, HealthSessionProjection.exportIdentity(complete, originalSession,
                java.util.Set.of(first, later)));
    }
}

package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public final class NotificationDeliveryDiagnosticsTest {

    @Test
    public void defaultCapacityIs20AndEvictsOldestEntriesFifo() {
        var diag = new NotificationDeliveryDiagnostics();
        assertEquals(20, diag.capacity());
        assertEquals(0, diag.size());
        assertTrue(diag.snapshot().isEmpty());

        for (int i = 1; i <= 25; i++) {
            diag.record(1_000L + i, "com.example.app" + i,
                    NotificationDeliveryDiagnostics.EventKind.QUEUED, "ok");
        }

        assertEquals(20, diag.size());
        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals(20, entries.size());
        assertEquals("com.example.app6", entries.get(0).sectionId());
        assertEquals(1_006L, entries.get(0).timestampMs());
        assertEquals("com.example.app25", entries.get(19).sectionId());
        assertEquals(1_025L, entries.get(19).timestampMs());

        diag.clear();
        assertEquals(0, diag.size());
        assertTrue(diag.snapshot().isEmpty());
    }

    @Test
    public void recordsAllSupportedEventKindsAndRejectsInvalidInputs() {
        var diag = new NotificationDeliveryDiagnostics(20);
        int i = 0;
        for (NotificationDeliveryDiagnostics.EventKind kind : NotificationDeliveryDiagnostics.EventKind.values()) {
            diag.record(10_000L + i++, "com.whatsapp", kind, "ok");
        }
        assertEquals(11, diag.size());
        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals(11, entries.size());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.QUEUED, entries.get(0).kind());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.SNOOZED_FROM_WATCH, entries.get(10).kind());

        // Negative timestamp clamps to 0.
        diag.record(-42L, "com.whatsapp", NotificationDeliveryDiagnostics.EventKind.APP_ACK, "ok");
        assertEquals(0L, diag.snapshot().get(11).timestampMs());

        // Null EventKind and invalid capacities fail closed.
        assertThrows(IllegalArgumentException.class,
                () -> diag.record(1L, "com.whatsapp", null, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new NotificationDeliveryDiagnostics(0));
        assertThrows(IllegalArgumentException.class, () -> new NotificationDeliveryDiagnostics(-5));
        assertThrows(IllegalArgumentException.class,
                () -> new NotificationDeliveryDiagnostics(NotificationDeliveryDiagnostics.MAX_CAPACITY + 1));
    }

    @Test
    public void sanitizesSectionIdAndDetailCodeStrictlyWithZeroPiiLeakage() {
        var diag = new NotificationDeliveryDiagnostics();

        // Valid package names and valid short lowercase ASCII machine codes pass through intact.
        diag.record(1L, "com.whatsapp", NotificationDeliveryDiagnostics.EventKind.APP_ACK, "ok");
        diag.record(2L, "org.telegram.messenger", NotificationDeliveryDiagnostics.EventKind.LIGHTS_SUPPRESSED, "quiet");
        diag.record(3L, "com.google.android.gm", NotificationDeliveryDiagnostics.EventKind.EXPIRED, "timeout");
        diag.record(4L, "dev.applewatchandroid.bridge", NotificationDeliveryDiagnostics.EventKind.REJECTED, "legacy_unsupported");
        diag.record(5L, "com.chat.app", NotificationDeliveryDiagnostics.EventKind.FAILED, "retry-2.err_01");

        // PII / free-text / UUIDs / uppercase / oversized strings MUST NEVER enter sectionId or detailCode.
        diag.record(6L, "Alice Smith", NotificationDeliveryDiagnostics.EventKind.QUEUED, "Hello Alice, code 1234");
        diag.record(7L, "123e4567-e89b-12d3-a456-426614174000",
                NotificationDeliveryDiagnostics.EventKind.REPLIED_FROM_WATCH,
                "123e4567-e89b-12d3-a456-426614174000");
        diag.record(8L, "com.chat\nSTOP", NotificationDeliveryDiagnostics.EventKind.ACTION_FROM_WATCH, "MarkRead");
        diag.record(9L, null, NotificationDeliveryDiagnostics.EventKind.DISMISSED_FROM_WATCH, null);
        diag.record(10L, "", NotificationDeliveryDiagnostics.EventKind.FAILED, "");
        diag.record(11L, "com.chat", NotificationDeliveryDiagnostics.EventKind.FAILED, "a".repeat(33));

        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals("com.whatsapp", entries.get(0).sectionId());
        assertEquals("ok", entries.get(0).detailCode());
        assertEquals("org.telegram.messenger", entries.get(1).sectionId());
        assertEquals("quiet", entries.get(1).detailCode());
        assertEquals("timeout", entries.get(2).detailCode());
        assertEquals("legacy_unsupported", entries.get(3).detailCode());
        assertEquals("retry-2.err_01", entries.get(4).detailCode());

        assertEquals("unknown", entries.get(5).sectionId());
        assertEquals("invalid", entries.get(5).detailCode());
        assertEquals("unknown", entries.get(6).sectionId());
        assertEquals("invalid", entries.get(6).detailCode());
        assertEquals("unknown", entries.get(7).sectionId());
        assertEquals("invalid", entries.get(7).detailCode());
        assertEquals("unknown", entries.get(8).sectionId());
        assertEquals("none", entries.get(8).detailCode());
        assertEquals("unknown", entries.get(9).sectionId());
        assertEquals("none", entries.get(9).detailCode());
        assertEquals("com.chat", entries.get(10).sectionId());
        assertEquals("invalid", entries.get(10).detailCode());
    }

    @Test
    public void threadSafeUnderConcurrentRecordsSnapshotsAndClears() throws Exception {
        var diag = new NotificationDeliveryDiagnostics();
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Runnable writer = () -> {
                try {
                    start.await();
                    for (int i = 0; i < 500; i++) {
                        diag.record(i, "com.concurrent.app" + (i % 10),
                                NotificationDeliveryDiagnostics.EventKind.QUEUED, "ok");
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            Runnable reader = () -> {
                try {
                    start.await();
                    for (int i = 0; i < 500; i++) {
                        List<NotificationDeliveryDiagnostics.Entry> snap = diag.snapshot();
                        assertTrue(snap.size() <= diag.capacity());
                        for (var entry : snap) {
                            assertNotNull(entry);
                            assertNotNull(entry.sectionId());
                            assertNotNull(entry.kind());
                            assertNotNull(entry.detailCode());
                        }
                        if (i % 100 == 0) {
                            diag.clear();
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            var f1 = pool.submit(writer);
            var f2 = pool.submit(writer);
            var f3 = pool.submit(reader);
            var f4 = pool.submit(reader);
            start.countDown();
            f1.get(15, TimeUnit.SECONDS);
            f2.get(15, TimeUnit.SECONDS);
            f3.get(15, TimeUnit.SECONDS);
            f4.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        if (failure.get() != null) {
            throw new AssertionError("Concurrent diagnostics test failed", failure.get());
        }
        assertTrue(diag.size() <= diag.capacity());
    }
}

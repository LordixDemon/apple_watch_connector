package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class NwServiceConnectorStateTest {

    // --- NwServiceConnectorEndpointIdentifierTest ---

    @Test
        public void ipv6UsesCompressedLowercaseAddressDotPort() {
            assertEquals(
                    "fd12:3456::abcd.61314",
                    NwServiceConnectorEndpointIdentifier.ipv6(
                            new byte[]{
                                    (byte) 0xfd, 0x12, 0x34, 0x56,
                                    0, 0, 0, 0,
                                    0, 0, 0, 0,
                                    0, 0, (byte) 0xab, (byte) 0xcd
                            },
                            61314));
        }

    @Test
        public void ipv6CompressionUsesFirstLongestRun() {
            assertEquals(
                    "2001::1:0:0:1:1.61315",
                    NwServiceConnectorEndpointIdentifier.ipv6(
                            new byte[]{
                                    0x20, 0x01, 0, 0,
                                    0, 0, 0, 1,
                                    0, 0, 0, 0,
                                    0, 1, 0, 1
                            },
                            61315));
            assertEquals(
                    "::.1",
                    NwServiceConnectorEndpointIdentifier.ipv6(
                            new byte[16],
                            1));
        }

    @Test
        public void ipv4UsesColonSeparator() {
            assertEquals(
                    "192.0.2.7:61314",
                    NwServiceConnectorEndpointIdentifier.ipv4(
                            new byte[]{
                                    (byte) 192, 0, 2, 7
                            },
                            61314));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NwServiceConnectorEndpointIdentifier.ipv6(
                            new byte[15],
                            61314));
        }

    // --- NwServiceConnectorSequenceAllocatorTest ---

    @Test
        public void allocationReturnsOldValueAndSkipsZero() {
            NwServiceConnectorSequenceAllocator allocator =
                    new NwServiceConnectorSequenceAllocator(
                            0);
            assertEquals(
                    1,
                    allocator.next());
            assertEquals(
                    2,
                    allocator.next());
        }

    @Test
        public void unsignedWrapNeverReturnsZero() {
            NwServiceConnectorSequenceAllocator allocator =
                    new NwServiceConnectorSequenceAllocator(
                            -1L);
            assertEquals(
                    -1L,
                    allocator.next());
            assertEquals(
                    1L,
                    allocator.next());
        }

    @Test
        public void appleSeedUsesBootUsecPlusHalfContinuousMicros() {
            assertEquals(
                    1_699_999_995_000_000L,
                    NwServiceConnectorSequenceAllocator.appleInitialSeed(
                            1_700_000_000_000L,
                            10_000_000_000L));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NwServiceConnectorSequenceAllocator.appleInitialSeed(
                            1,
                            -1));
        }

    @Test
        public void peekReflectsNextSequenceWithoutAdvancing() {
            NwServiceConnectorSequenceAllocator allocator =
                    new NwServiceConnectorSequenceAllocator(
                            42L);
            assertEquals(
                    42L,
                    allocator.peek());
            assertEquals(
                    42L,
                    allocator.next());
            assertEquals(
                    43L,
                    allocator.peek());
        }

    @Test
        public void persistedSeedAddsHeadroomWhenPresent() {
            assertEquals(
                    10_000_049L,
                    NwServiceConnectorSequenceStore.chooseSeed(
                            10L,
                            49L));
            assertEquals(
                    10_000_100L,
                    NwServiceConnectorSequenceStore.chooseSeed(
                            100L,
                            49L));
            assertEquals(
                    10L,
                    NwServiceConnectorSequenceStore.chooseSeed(
                            10L,
                            0L));
            assertEquals(
                    1L,
                    NwServiceConnectorSequenceStore.chooseSeed(
                            0L,
                            0L));
        }

    // --- NwServiceConnectorSequenceStoreTest ---

    private File tempFile;

    @Before
        public void setUp() throws Exception {
            tempFile = File.createTempFile("nwsc_seq_test", ".dat");
            NwServiceConnectorSequenceStore.setStoreFileForTesting(tempFile);
        }

    @After
        public void tearDown() {
            NwServiceConnectorSequenceStore.setStoreFileForTesting(null);
            if (tempFile != null && tempFile.exists()) {
                tempFile.delete();
            }
        }

    @Test
        public void malformedExistingReservationCannotSilentlyRestartAtZero() throws Exception {
            java.nio.file.Files.write(tempFile.toPath(), "corrupt".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertThrows(IllegalStateException.class, NwServiceConnectorSequenceStore::load);
        }

    @Test
        public void writeFailurePreventsClaimingASequenceReservation() {
            NwServiceConnectorSequenceStore.setStoreFileForTesting(new File(tempFile, "not-a-directory"));
            assertThrows(IllegalStateException.class, () -> NwServiceConnectorSequenceStore.save(50));
        }

    @Test
        public void unsignedReservationCannotRollBackAfterOverflow() {
            assertThrows(IllegalStateException.class, () -> NwServiceConnectorSequenceStore.reserveAfter(-1L));
            assertThrows(IllegalStateException.class, () -> NwServiceConnectorSequenceStore.chooseSeed(1, -1L));
        }

    @Test
        public void testSaveAndLoad() {
            long saved = 50_000_000L;
            NwServiceConnectorSequenceStore.save(saved);

            long loaded = NwServiceConnectorSequenceStore.load();
            assertEquals(saved, loaded);
        }

    @Test
        public void testChooseSeedWithPersisted() {
            long clockSeed = 1_000_000L;
            long persisted = 5_000_000L;
            long seed = NwServiceConnectorSequenceStore.chooseSeed(clockSeed, persisted);

            assertEquals(persisted + 10_000_000L, seed);
        }

    @Test
        public void testChooseSeedWithClockGreater() {
            long clockSeed = 20_000_000L;
            long persisted = 5_000_000L;
            long seed = NwServiceConnectorSequenceStore.chooseSeed(clockSeed, persisted);

            assertEquals(clockSeed + 10_000_000L, seed);
        }

    @Test
        public void testChooseSeedWithNoPersisted() {
            long clockSeed = 1_000_000L;
            long persisted = 0L;
            long seed = NwServiceConnectorSequenceStore.chooseSeed(clockSeed, persisted);

            assertEquals(clockSeed, seed);
        }

    @Test
        public void testFallbackWhenNoFile() {
            if (tempFile.exists()) {
                tempFile.delete();
            }
            long loaded = NwServiceConnectorSequenceStore.load();
            assertEquals(0L, loaded);
        }
}

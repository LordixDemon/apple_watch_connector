package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public final class BluetoothBondAndIdentityTest {

    // --- BluetoothBondSecretRecordTest ---

    @Test
        public void createsAndValidatesOpaqueVersionedRecord() {
            byte[] record =
                    BluetoothBondSecretRecord.encode(
                            0,
                            BridgeTestBytes.sequence(0x10, 6),
                            1,
                            BridgeTestBytes.sequence(0x20, 6),
                            0,
                            BridgeTestBytes.sequence(0x30, 6),
                            BridgeTestBytes.sequence(0x40, 16),
                            BridgeTestBytes.sequence(0x50, 16),
                            BridgeTestBytes.sequence(0x60, 16),
                            16);

            assertEquals(
                    BluetoothBondSecretRecord
                            .SERIALIZED_LENGTH,
                    record.length);
            BluetoothBondSecretRecord
                    .validateSerialized(record);
            assertEquals(
                    "35:34:33:32:31:30",
                    BluetoothBondSecretRecord
                            .peerIdentityAddressText(
                                    record));

            record[0] ^= 1;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BluetoothBondSecretRecord
                            .validateSerialized(record));
        }

    // --- BluetoothLocalIdentityTest ---

    @Test
        public void roundTripsStaticRandomIdentityWithoutFormatting() {
            byte[] address = BridgeTestBytes.hex("11 22 33 44 55 C6");
            byte[] irk = BridgeTestBytes.sequence(0x20, 16);
            BluetoothLocalIdentity identity =
                    BluetoothLocalIdentity.create(address, irk);
            byte[] serialized = identity.serialize();
            assertEquals(28, serialized.length);

            BluetoothLocalIdentity parsed =
                    BluetoothLocalIdentity.parse(serialized);
            assertEquals(1, parsed.addressType());
            assertArrayEquals(address, parsed.address());
            assertArrayEquals(irk, parsed.irk());

            parsed.destroy();
            identity.destroy();
            assertThrows(
                    IllegalStateException.class,
                    identity::address);
        }

    @Test
        public void rejectsNonStaticAndDegenerateRandomAddresses() {
            byte[] irk = BridgeTestBytes.sequence(0x40, 16);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BluetoothLocalIdentity.create(
                            BridgeTestBytes.hex("11 22 33 44 55 86"),
                            irk));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BluetoothLocalIdentity.create(
                            BridgeTestBytes.hex("00 00 00 00 00 C0"),
                            irk));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BluetoothLocalIdentity.create(
                            BridgeTestBytes.hex("FF FF FF FF FF FF"),
                            irk));
        }

    // --- StockBluetoothBondConfigTest ---

    @Test
        public void appendixMatchesAndroidLeKeyLayouts() {
            byte[] localAddress =
                    BridgeTestBytes.sequence(0x01, 6);
            byte[] peerConnectionAddress =
                    BridgeTestBytes.sequence(0x11, 6);
            byte[] peerIdentityAddress =
                    new byte[]{
                            0x21, 0x22, 0x23,
                            0x24, 0x25, 0x26
                    };
            byte[] ltk = BridgeTestBytes.sequence(0x31, 16);
            byte[] localIrk = BridgeTestBytes.sequence(0x51, 16);
            byte[] peerIrk = BridgeTestBytes.sequence(0x71, 16);
            byte[] record =
                    BluetoothBondSecretRecord.encode(
                            0,
                            localAddress,
                            1,
                            peerConnectionAddress,
                            0,
                            peerIdentityAddress,
                            ltk,
                            localIrk,
                            peerIrk,
                            16);

            byte[] appendix =
                    StockBluetoothBondConfig
                            .buildAppendix(
                                    record,
                                    123456789L);
            String text =
                    new String(
                            appendix,
                            StandardCharsets.US_ASCII);

            assertTrue(text.contains(
                    "[26:25:24:23:22:21]"));
            assertTrue(text.contains(
                    "Timestamp = 123456789"));
            assertTrue(text.contains(
                    "DevType = 2"));
            assertTrue(text.contains(
                    "AddrType = 0"));
            assertTrue(text.contains(
                    "LE_KEY_PENC = "
                            + hexLower(ltk)
                            + "00000000000000000000"
                            + "0410"));
            assertTrue(text.contains(
                    "LE_KEY_PID = "
                            + BridgeTestBytes.toHexUpper(peerIrk)
                            + "00"
                            + "262524232221"));
            assertTrue(text.contains(
                    "LE_KEY_LENC = "
                            + hexLower(ltk)
                            + "00001004"));
            assertTrue(text.contains(
                    "LE_KEY_LID = "
                            + hexLower(localIrk)
                            + "00"
                            + reverseHexLower(localAddress)));
            assertTrue(text.contains(
                    "BondState = TRUE"));

            Arrays.fill(record, (byte) 0);
            Arrays.fill(appendix, (byte) 0);
        }

    @Test
        public void sectionHeaderUsesStablePeerIdentity() {
            byte[] record =
                    BluetoothBondSecretRecord.encode(
                            0,
                            BridgeTestBytes.sequence(1, 6),
                            1,
                            BridgeTestBytes.sequence(11, 6),
                            1,
                            new byte[]{
                                    1, 2, 3, 4, 5, 6
                            },
                            BridgeTestBytes.sequence(21, 16),
                            BridgeTestBytes.sequence(41, 16),
                            BridgeTestBytes.sequence(61, 16),
                            16);

            assertArrayEquals(
                    "[06:05:04:03:02:01]"
                            .getBytes(
                                    StandardCharsets.US_ASCII),
                    StockBluetoothBondConfig
                            .identitySectionHeader(
                                    record));
            Arrays.fill(record, (byte) 0);
        }

    @Test
        public void sectionHeaderCanonicalizesHexLettersToLowercase() {
            byte[] record =
                    BluetoothBondSecretRecord.encode(
                            0,
                            BridgeTestBytes.sequence(1, 6),
                            1,
                            BridgeTestBytes.sequence(11, 6),
                            0,
                            new byte[]{
                                    (byte) 0xaa,
                                    (byte) 0xbb,
                                    (byte) 0xcc,
                                    (byte) 0xdd,
                                    (byte) 0xee,
                                    (byte) 0xff
                            },
                            BridgeTestBytes.sequence(21, 16),
                            BridgeTestBytes.sequence(41, 16),
                            BridgeTestBytes.sequence(61, 16),
                            16);

            assertArrayEquals(
                    "[ff:ee:dd:cc:bb:aa]"
                            .getBytes(
                                    StandardCharsets.US_ASCII),
                    StockBluetoothBondConfig
                            .identitySectionHeader(
                                    record));
            Arrays.fill(record, (byte) 0);
        }

    @Test(expected = IllegalArgumentException.class)
        public void rejectsAllZeroLongTermKey() {
            byte[] record =
                    BluetoothBondSecretRecord.encode(
                            0,
                            BridgeTestBytes.sequence(1, 6),
                            1,
                            BridgeTestBytes.sequence(11, 6),
                            0,
                            BridgeTestBytes.sequence(21, 6),
                            new byte[16],
                            BridgeTestBytes.sequence(31, 16),
                            BridgeTestBytes.sequence(51, 16),
                            16);
            try {
                StockBluetoothBondConfig
                        .validateRecordForStockImport(
                                record);
            } finally {
                Arrays.fill(record, (byte) 0);
            }
        }

    private static String reverseHex(
                byte[] value) {
            byte[] reversed =
                    new byte[value.length];
            for (int index = 0;
                    index < value.length;
                    index++) {
                reversed[index] =
                        value[value.length - 1 - index];
            }
            try {
                return BridgeTestBytes.toHexUpper(reversed);
            } finally {
                Arrays.fill(reversed, (byte) 0);
            }
        }

    private static String hexLower(
                byte[] value) {
            return BridgeTestBytes.toHex(value).toLowerCase(
                    java.util.Locale.ROOT);
        }

    private static String reverseHexLower(
                byte[] value) {
            return reverseHex(value).toLowerCase(
                    java.util.Locale.ROOT);
        }

    // --- WatchPairingIdentityTest ---

    private static WatchPairingIdentity target(int major, int minor) {
            return new WatchPairingIdentity(WatchSetupMetadataCodec.decodeExtendedMetadata(
                    WatchSetupMetadataCodec.encodeExtendedMetadata(25, major, minor, false, 0x001a0200L, null)));
        }

    @Test public void knownAndFutureModelsBindTheirOwnAuthenticatedIdentity() {
            for (int[] model : new int[][]{{6, 18}, {7, 5}, {7, 1}, {99, 1}}) {
                var target = target(model[0], model[1]);
                String product = "Watch" + model[0] + "," + model[1];
                assertFalse(target.acceptSnapshot("Watch1,1", "Observed SKU", 0x8301));
                assertTrue(target.acceptSnapshot(product, "Observed SKU", 0x8301));
                assertTrue(target.acceptSnapshot(product, "Observed SKU", 0x8301));
                assertFalse(target.acceptSnapshot(product, "Observed SKU", 0x8310));
                assertFalse(target.acceptSnapshot(product, "Changed SKU", 0x8301));
            }
        }

    @Test public void malformedPropertiesCannotBindOrPoisonIdentity() {
            var target = target(6, 18);
            assertFalse(target.acceptSnapshot("Watch6,18", null, 0x8301));
            assertFalse(target.acceptSnapshot("Watch6,18", " ", 0x8301));
            for (long chip : new long[]{0, -1, 0x1_0000_0000L}) {
                assertFalse(target.acceptSnapshot("Watch6,18", "Observed SKU", chip));
            }
            assertFalse(target.acceptSnapshot(null, "Observed SKU", 0x8301));
            assertTrue(target.acceptSnapshot("Watch6,18", "Observed SKU", 0x8301));
        }

    @Test public void restoredIdentityCannotInventOrAcceptAnInvalidModel() {
            for (String product : new String[]{null, "", "iPhone18,1", "Watch0,1", "Watch06,18", "Watch128,1", "Watch6,128"}) {
                assertThrows(IllegalArgumentException.class, () -> new WatchPairingIdentity(product));
            }
            assertTrue(new WatchPairingIdentity("Watch6,18").acceptSnapshot("Watch6,18", "Observed SKU", 0x8301));
        }
}

package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class BleSmpAndOobCodecTest {

    // --- AppleLeScOobDataTest ---

    @Test
        public void emitsRecoveredAppleCanonicalLayout() {
            byte[] randomizer = oobSequence(0x10);
            byte[] confirmation = oobSequence(0x40);
            AppleLeScOobData data =
                    AppleLeScOobData.of(
                            randomizer,
                            confirmation);
            try {
                assertArrayEquals(
                        BridgeTestBytes.concat(
                                new byte[]{AppleLeScOobData.RANDOMIZER_TAG},
                                randomizer,
                                new byte[]{
                                        AppleLeScOobData.CONFIRMATION_TAG
                                },
                                confirmation),
                        data.serialize());
                assertArrayEquals(
                        randomizer,
                        data.randomizerForAndroid());
                assertArrayEquals(
                        confirmation,
                        data.confirmationForAndroid());
            } finally {
                data.destroy();
            }
            assertTrue(data.isDestroyed());
            assertThrows(
                    IllegalStateException.class,
                    data::serialize);
        }

    @Test
        public void parsesBothRecordOrdersWithoutAliasingCaller() {
            byte[] randomizer = oobSequence(0x20);
            byte[] confirmation = oobSequence(0x60);
            byte[] reversed = BridgeTestBytes.concat(
                    new byte[]{AppleLeScOobData.CONFIRMATION_TAG},
                    confirmation,
                    new byte[]{AppleLeScOobData.RANDOMIZER_TAG},
                    randomizer);
            AppleLeScOobData data =
                    AppleLeScOobData.parse(reversed);
            reversed[1] ^= 0x7f;
            try {
                assertArrayEquals(
                        randomizer,
                        data.randomizerForAndroid());
                assertArrayEquals(
                        confirmation,
                        data.confirmationForAndroid());
            } finally {
                data.destroy();
            }
        }

    @Test
        public void rejectsMalformedOrDuplicateRecords() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleLeScOobData.parse(new byte[33]));

            byte[] unknown = new byte[AppleLeScOobData.SERIALIZED_LENGTH];
            unknown[0] = 0x01;
            unknown[17] = AppleLeScOobData.CONFIRMATION_TAG;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleLeScOobData.parse(unknown));

            byte[] duplicate = new byte[
                    AppleLeScOobData.SERIALIZED_LENGTH];
            duplicate[0] = AppleLeScOobData.RANDOMIZER_TAG;
            duplicate[17] = AppleLeScOobData.RANDOMIZER_TAG;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleLeScOobData.parse(duplicate));
        }

    private static byte[] oobSequence(int first) {
            byte[] output = new byte[AppleLeScOobData.VALUE_LENGTH];
            for (int index = 0; index < output.length; index++) {
                output[index] = (byte) (first + index);
            }
            return output;
        }

    // --- BluetoothSmpCodecTest ---

    @Test
        public void buildsStrictSecureConnectionsOobRequest() {
            BluetoothSmpCodec.PairingFeatures request =
                    BluetoothSmpCodec.createPairingRequest();

            assertArrayEquals(
                    new byte[]{
                            0x01, 0x01, 0x01, 0x2d,
                            0x10, 0x07, 0x07
                    },
                    request.encode());

            // Legacy requests omit BT 5.1+ CT2 (0x20) so BT 4.0-4.2 Watches do not reject.
            assertArrayEquals(
                    new byte[]{0x01, 0x02, 0x00, 0x0d, 0x10, 0x07, 0x07},
                    BluetoothSmpCodec.createLegacyPasskeyPairingRequest().encode());
            assertArrayEquals(
                    new byte[]{0x01, 0x04, 0x01, 0x0d, 0x10, 0x07, 0x07},
                    BluetoothSmpCodec.createLegacyOobPairingRequest().encode());
            assertArrayEquals(
                    new byte[]{0x01, 0x02, 0x00, 0x05, 0x10, 0x07, 0x07},
                    BluetoothSmpCodec.createLegacyNonScPasskeyPairingRequest().encode());
            assertArrayEquals(
                    new byte[]{0x01, 0x01, 0x00, 0x0d, 0x10, 0x07, 0x07},
                    BluetoothSmpCodec.createNumericComparisonPairingRequest(false).encode());
        }

    @Test
        public void parsesValidWatchPairingResponse() {
            BluetoothSmpCodec.PairingFeatures response =
                    BluetoothSmpCodec.parsePairingResponse(
                            new byte[]{
                                    0x02, 0x03, 0x01, 0x2d,
                                    0x10, 0x07, 0x07
                            });

            assertEquals(3, response.ioCapability);
            assertEquals(1, response.oobDataFlag);
            assertEquals(0x2d,
                    response.authenticationRequirements);
            assertEquals(16,
                    response.maximumEncryptionKeySize);
        }

    @Test
        public void parsesSecurityRequestWithoutRequiringOurFeatureResponse() {
            for (int auth : new int[]{0, 1, 0x05, 0x09, 0x0d, 0x2d}) {
                assertEquals(auth, BluetoothSmpCodec.parseSecurityRequest(
                        new byte[]{0x0b, (byte) auth}));
            }
        }

    @Test
        public void rejectsMalformedAndReservedSecurityRequestValues() {
            for (byte[] pdu : new byte[][]{
                    {}, {0x0b}, {0x0b, 1, 0}, {0x02, 1},
                    {0x0b, 2}, {0x0b, 3}, {0x0b, 0x40}, {0x0b, (byte) 0x80}}) {
                assertThrows(IllegalArgumentException.class,
                        () -> BluetoothSmpCodec.parseSecurityRequest(pdu));
            }
        }

    @Test
        public void rejectsMalformedPairingResponseAndBuildsFailure() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BluetoothSmpCodec
                            .parsePairingResponse(
                                    new byte[]{
                                            0x02, 0x03, 0x02, 0x2d,
                                            0x10, 0x07, 0x07
                                    }));
            byte[] failure =
                    BluetoothSmpCodec.pairingFailed(
                            BluetoothSmpCodec
                                    .FAILURE_UNSPECIFIED_REASON);
            assertArrayEquals(
                    new byte[]{0x05, 0x08},
                    failure);
            assertEquals(
                    8,
                    BluetoothSmpCodec
                            .parsePairingFailure(failure));
            assertEquals(
                    "Unspecified Reason",
                    BluetoothSmpCodec.pairingFailureReasonName(0x08));
            assertEquals(
                    "Repeated Attempts",
                    BluetoothSmpCodec.pairingFailureReasonName(0x09));
            assertEquals(
                    "Key Rejected",
                    BluetoothSmpCodec.pairingFailureReasonName(0x0f));
            assertEquals(
                    "Unknown",
                    BluetoothSmpCodec.pairingFailureReasonName(0xff));
        }

    @Test
        public void roundTripsSecretBearingSmpPdusWithoutFormatting() {
            byte[] publicKey = BridgeTestBytes.sequence(
                    0x20,
                    BleSecureConnectionsCrypto
                            .PUBLIC_KEY_LENGTH);
            assertArrayEquals(
                    publicKey,
                    BluetoothSmpCodec
                            .parsePairingPublicKey(
                                    BluetoothSmpCodec
                                            .pairingPublicKey(
                                                    publicKey)));

            byte[] nonce = BridgeTestBytes.sequence(0x40, 16);
            assertArrayEquals(
                    nonce,
                    BluetoothSmpCodec
                            .parsePairingRandom(
                                    BluetoothSmpCodec
                                            .pairingRandom(nonce)));
            assertArrayEquals(
                    nonce,
                    BluetoothSmpCodec
                            .parsePairingDhKeyCheck(
                                    BluetoothSmpCodec
                                            .pairingDhKeyCheck(
                                                    nonce)));
            assertArrayEquals(
                    nonce,
                    BluetoothSmpCodec
                            .parseIdentityInformation(
                                    BluetoothSmpCodec
                                            .identityInformation(
                                                    nonce)));

            byte[] address =
                    new byte[]{
                            1, 2, 3, 4, 5, 6
                    };
            BluetoothSmpCodec.IdentityAddress parsed =
                    BluetoothSmpCodec
                            .parseIdentityAddressInformation(
                                    BluetoothSmpCodec
                                            .identityAddressInformation(
                                                    1,
                                                    address));
            assertEquals(1, parsed.addressType);
            assertArrayEquals(
                    address,
                    parsed.address);
        }
}

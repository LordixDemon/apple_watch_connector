package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import org.junit.Test;

public final class PairingCryptoAndSpake2Test {

    // --- AppleSpake2PlusProverTest ---

    @Test
        public void matchesRfc9383P256Sha256Vector() {
            AppleSpake2PlusProver prover =
                    AppleSpake2PlusProver.forTest(
                            BridgeTestBytes.hex("bb8e1bbcf3c48f62c08db243652ae55d"
                                    + "3e5586053fca77102994f23ad95491b3"),
                            BridgeTestBytes.hex("7e945f34d78785b8a3ef44d0df5a1a9"
                                    + "7d6b3b460409a345ca7830387a74b1dba"),
                            BridgeTestBytes.hex("d1232c8e8693d02368976c174e208885"
                                    + "1b8365d0d79a9eee709c6a05a2fad539"),
                            ("SPAKE2+-P256-SHA256-HKDF-SHA256-"
                                    + "HMAC-SHA256 Test Vectors")
                                    .getBytes(StandardCharsets.US_ASCII),
                            "client".getBytes(StandardCharsets.US_ASCII),
                            "server".getBytes(StandardCharsets.US_ASCII));

            assertArrayEquals(
                    BridgeTestBytes.hex("04ef3bd051bf78a2234ec0df197f782806"
                            + "0fe9856503579bb1733009042c15c0c1d"
                            + "e127727f418b5966afadfdd95a6e4591d"
                            + "171056b333dab97a79c7193e341727"),
                    prover.getShare());

            byte[] proverTag =
                    prover.processPeerShareAndGenerateVerificationTag(
                            BridgeTestBytes.hex("04c0f65da0d11927bdf5d560c69e1d7d9"
                                    + "39a05b0e88291887d679fcadea75810f"
                                    + "b5cc1ca7494db39e82ff2f50665255d76"
                                    + "173e09986ab46742c798a9a68437b048"));
            assertArrayEquals(
                    BridgeTestBytes.hex("926cc713504b9b4d76c9162ded04b549"
                            + "3e89109f6d89462cd33adc46fda27527"),
                    proverTag);

            byte[] sharedKey =
                    prover.processPeerVerificationTagAndGenerateKey(
                            BridgeTestBytes.hex("9747bcc4f8fe9f63defee53ac9b07876"
                                    + "d907d55047e6ff2def2e7529089d3e68"));
            assertArrayEquals(
                    BridgeTestBytes.hex("0c5f8ccd1413423a54f6c1fb26ff0153"
                            + "4a87f893779c6e68666d772bfd91f3e7"),
                    sharedKey);
            assertThrows(
                    IllegalStateException.class,
                    prover::getShare);
        }

    @Test
        public void matchesRecoveredAppleLegacySeedReduction() {
            AppleSpake2PlusProver.LegacyScalars scalars =
                    AppleSpake2PlusProver.deriveLegacyScalars(
                            BridgeTestBytes.sequence(0x00, 44),
                            BridgeTestBytes.sequence(0xa0, 64));
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("4612a34cbd64364db838190024043d55"
                                + "bc69b5545675a213a5749361a053ea0d"),
                        scalars.w0);
                assertArrayEquals(
                        BridgeTestBytes.hex("c234c18f98065a5d03c60b5a8901626b"
                                + "cb0340abaf97f04eda3fcad7c36d308c"),
                        scalars.w1);
            } finally {
                scalars.destroy();
            }
        }

    @Test
        public void matchesAppleCorecryptoSyntheticShare() {
            AppleSpake2PlusProver prover =
                    AppleSpake2PlusProver.forTest(
                            BridgeTestBytes.hex("0c0e101208070605101155b315cb1c6f"
                                    + "2586bfe1f3ca45251f4197ca0f3b3108"),
                            BridgeTestBytes.hex("5c5e6061dfdedddd42bfed1f6a80096c"
                                    + "255e0d122ab40af1805d44ffb3beb030"),
                            BridgeTestBytes.hex("00000000000000000000000000000000"
                                    + "00000000000000000000000000000001"),
                            BridgeTestBytes.sequence(0xa0, 16),
                            BridgeTestBytes.hex("0b00000010111213"),
                            BridgeTestBytes.hex("0b00000020212223"));

            assertArrayEquals(
                    BridgeTestBytes.hex("04be3d37a3b6c2c407ba4c058956d4ef"
                            + "bcef86b0199b63af0b2e3c44963a1218"
                            + "ae18e3a4bad9280c8558cecbe144b258"
                            + "99f2eb6657c5c92e8b6fce0e1f27c7"
                            + "5454"),
                    prover.getShare());
        }

    @Test
        public void rejectsBadWatchPointAndConfirmationTag() {
            AppleSpake2PlusProver invalidPointProver =
                    vectorProver();
            byte[] invalidPoint =
                    new byte[AppleSpake2PlusProver.SHARE_LENGTH];
            invalidPoint[0] = 0x04;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> invalidPointProver
                            .processPeerShareAndGenerateVerificationTag(
                                    invalidPoint));
            invalidPointProver.destroy();

            AppleSpake2PlusProver badTagProver = vectorProver();
            badTagProver.processPeerShareAndGenerateVerificationTag(
                    vectorVerifierShare());
            assertThrows(
                    SecurityException.class,
                    () -> badTagProver
                            .processPeerVerificationTagAndGenerateKey(
                                    new byte[32]));
            assertThrows(
                    IllegalStateException.class,
                    badTagProver::getShare);
        }

    private static AppleSpake2PlusProver vectorProver() {
            return AppleSpake2PlusProver.forTest(
                    BridgeTestBytes.hex("bb8e1bbcf3c48f62c08db243652ae55d"
                            + "3e5586053fca77102994f23ad95491b3"),
                    BridgeTestBytes.hex("7e945f34d78785b8a3ef44d0df5a1a9"
                            + "7d6b3b460409a345ca7830387a74b1dba"),
                    BridgeTestBytes.hex("d1232c8e8693d02368976c174e208885"
                            + "1b8365d0d79a9eee709c6a05a2fad539"),
                    ("SPAKE2+-P256-SHA256-HKDF-SHA256-"
                            + "HMAC-SHA256 Test Vectors")
                            .getBytes(StandardCharsets.US_ASCII),
                    "client".getBytes(StandardCharsets.US_ASCII),
                    "server".getBytes(StandardCharsets.US_ASCII));
        }

    private static byte[] vectorVerifierShare() {
            return BridgeTestBytes.hex("04c0f65da0d11927bdf5d560c69e1d7d9"
                    + "39a05b0e88291887d679fcadea75810f"
                    + "b5cc1ca7494db39e82ff2f50665255d76"
                    + "173e09986ab46742c798a9a68437b048");
        }

    // --- AppleWatchPairingCryptoTest ---

    @Test
        public void matchesRecoveredSaltedPinPpkPipeline() {
            char[] pin = "012345".toCharArray();
            AppleWatchPairingCrypto.PairingSecrets secrets =
                    AppleWatchPairingCrypto.derive(
                            pin,
                            BridgeTestBytes.sequence(0xa0, 32),
                            BridgeTestBytes.hex("20 88 37 D4 CE 64 38 50 00 D0 10 00"));
            try {
                assertArrayEquals(
                        new char[AppleWatchPairingCrypto.PIN_LENGTH],
                        pin);
                assertArrayEquals(
                        BridgeTestBytes.hex("00003039"),
                        secrets.authenticationData);
                assertArrayEquals(
                        BridgeTestBytes.hex("b8d66ad794eb29d1b50c3e7f3fb7d350"
                                + "2a84a3644e30d47ecdb2119510929070"),
                        secrets.pinKey);
                assertArrayEquals(
                        BridgeTestBytes.hex("b8d66ad794eb29d1b50c3e7f3fb7d350"
                                + "2a84a3644e30d47ecdb2119510929070"
                                + "208837d4ce64385000d01000"),
                        secrets.sharedSecret);
                assertArrayEquals(
                        BridgeTestBytes.hex("6b5a77e96b100f1c14139afe4b9ccc8e"
                                + "60164d40220df33104879859cc828881"
                                + "aa342997cfba8a2affe94d701ac58529"
                                + "a225b2a5f1f75920382c71be4619d00f"),
                        secrets.ppk);

                assertArrayEquals(
                        BridgeTestBytes.hex("e8aeada3ed5bc78aa3295ccd7c77e74e"
                                + "f5f2ae41f3fd1d8fad4ea7b26b2d635c"
                                + "247f85c8f3a4d1d9758b3f5edfc0a1b5"
                                + "2ffd25f3f75c016c220b7d1c846ca2e7"),
                        AppleWatchPairingCrypto.deriveKeyFromPrimeKey(
                                secrets.ppk,
                                BridgeTestBytes.sequence(0x00, 64)));
            } finally {
                secrets.destroy();
            }
            assertTrue(secrets.isDestroyed());
            assertTrue(BridgeTestBytes.allZero(secrets.authenticationData));
            assertTrue(BridgeTestBytes.allZero(secrets.pinKey));
            assertTrue(BridgeTestBytes.allZero(secrets.sharedSecret));
            assertTrue(BridgeTestBytes.allZero(secrets.ppk));
        }

    @Test
        public void emitsFixedPpkIdentityAndPhysicalPairingIds() {
            assertArrayEquals(
                    new byte[]{0x01},
                    AppleWatchPairingCrypto.fixedPpkIdentityData());
            assertArrayEquals(
                    BridgeTestBytes.hex("0d000000"),
                    AppleWatchPairingCrypto
                            .physicalInitiatorIdPayloadBody());
            assertArrayEquals(
                    BridgeTestBytes.hex("0b000000"
                            + "636f6d2e6170706c652e6e6574776f72"
                            + "6b72656c61792e636f6d70616e696f6e"
                            + "6c696e6b2e70616972696e672e617574"
                            + "682e73616c74656450696e"),
                    AppleWatchPairingCrypto.saltedPinIdPayloadBody());
        }

    @Test
        public void rejectsAndConsumesMalformedPinsBeforeKdf() {
            char[] nonDigit = "12x456".toCharArray();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleWatchPairingCrypto.derive(
                            nonDigit,
                            new byte[32],
                            new byte[12]));
            assertArrayEquals(new char[6], nonDigit);

            char[] tooShort = "12345".toCharArray();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> AppleWatchPairingCrypto.derive(
                            tooShort,
                            new byte[32],
                            new byte[12]));
            assertArrayEquals(new char[5], tooShort);
        }

    // --- BleSecureConnectionsCryptoTest ---

    @Test
        public void f4MatchesBluetoothCoreSampleD2InSmpByteOrder() {
            byte[] u = reverse(BridgeTestBytes.hex(
                    "20b003d2f297be2c5e2c83a7e9f9a5b9"
                            + "eff49111acf4fddbcc0301480e359de6"));
            byte[] v = reverse(BridgeTestBytes.hex(
                    "55188b3d32f6bb9a900afcfbeed4e72a"
                            + "59cb9ac2f19d7cfb6b4fdd49f47fc5fd"));
            byte[] x = reverse(BridgeTestBytes.hex(
                    "d5cb8454d177733effffb2ec712baeab"));

            assertArrayEquals(
                    reverse(BridgeTestBytes.hex(
                            "f2c916f107a9bd1cf1eda1bea974872d")),
                    BleSecureConnectionsCrypto.f4(
                            u,
                            v,
                            x,
                            0));
        }

    @Test
        public void generatedOobUsesSameKeyPairForCommitmentAndDhKey() {
            BleSecureConnectionsCrypto.LocalOobMaterial first =
                    BleSecureConnectionsCrypto.generateLocalOob(
                            new SecureRandom());
            BleSecureConnectionsCrypto.LocalOobMaterial second =
                    BleSecureConnectionsCrypto.generateLocalOob(
                            new SecureRandom());
            try {
                byte[] firstPublic =
                        first.publicKeyForSmp();
                byte[] secondPublic =
                        second.publicKeyForSmp();
                assertFalse(BridgeTestBytes.allZero(firstPublic));
                assertFalse(BridgeTestBytes.allZero(secondPublic));
                assertArrayEquals(
                        first.calculateDhKey(secondPublic),
                        second.calculateDhKey(firstPublic));

                byte[] serialized = first.appleOobData();
                AppleLeScOobData parsed =
                        AppleLeScOobData.parse(serialized);
                try {
                    byte[] publicX = Arrays.copyOfRange(
                            firstPublic,
                            0,
                            BleSecureConnectionsCrypto
                                    .P256_VALUE_LENGTH);
                    assertArrayEquals(
                            BleSecureConnectionsCrypto.f4(
                                    publicX,
                                    publicX,
                                    parsed.randomizerForAndroid(),
                                    0),
                            parsed.confirmationForAndroid());
                } finally {
                    parsed.destroy();
                }
            } finally {
                first.destroy();
                second.destroy();
            }
            assertTrue(first.isDestroyed());
            assertTrue(second.isDestroyed());
            assertThrows(
                    IllegalStateException.class,
                    first::appleOobData);
        }

    @Test
        public void f5MatchesBluetoothCoreSampleD3InSmpByteOrder() {
            byte[] dhKey = reverse(BridgeTestBytes.hex(
                    "ec0234a357c8ad05341010a60a397d9b"
                            + "99796b13b4f866f1868d34f373bfa698"));
            byte[] n1 = reverse(BridgeTestBytes.hex(
                    "d5cb8454d177733effffb2ec712baeab"));
            byte[] n2 = reverse(BridgeTestBytes.hex(
                    "a6e8e7cc25a75f6e216583f7ff3dc4cf"));
            byte[] a1 = reverse(BridgeTestBytes.hex("0056123737bfce"));
            byte[] a2 = reverse(BridgeTestBytes.hex("00a713702dcfc1"));

            BleSecureConnectionsCrypto.F5Result result =
                    BleSecureConnectionsCrypto.f5(
                            dhKey,
                            n1,
                            n2,
                            a1,
                            a2);
            try {
                assertArrayEquals(
                        reverse(BridgeTestBytes.hex(
                                "2965f176a1084a02fd3f6a20ce636e20")),
                        result.macKey());
                assertArrayEquals(
                        reverse(BridgeTestBytes.hex(
                                "6986791169d7cd23980522b594750a38")),
                        result.longTermKey());
            } finally {
                result.destroy();
            }
            assertThrows(
                    IllegalStateException.class,
                    result::macKey);
        }

    @Test
        public void f6MatchesBluetoothCoreSampleD4InSmpByteOrder() {
            assertArrayEquals(
                    reverse(BridgeTestBytes.hex(
                            "e3c473989cd0e8c5d26c0b09da958f61")),
                    BleSecureConnectionsCrypto.f6(
                            reverse(BridgeTestBytes.hex(
                                    "2965f176a1084a02fd3f6a20ce636e20")),
                            reverse(BridgeTestBytes.hex(
                                    "d5cb8454d177733effffb2ec712baeab")),
                            reverse(BridgeTestBytes.hex(
                                    "a6e8e7cc25a75f6e216583f7ff3dc4cf")),
                            reverse(BridgeTestBytes.hex(
                                    "12a3343bb453bb5408da42d20c2d0fc8")),
                            reverse(BridgeTestBytes.hex("010102")),
                            reverse(BridgeTestBytes.hex("0056123737bfce")),
                            reverse(BridgeTestBytes.hex("00a713702dcfc1"))));
        }

    @Test
        public void g2MatchesBluetoothCoreSampleD5InSmpByteOrder() {
            byte[] u = reverse(BridgeTestBytes.hex(
                    "20b003d2f297be2c5e2c83a7e9f9a5b9"
                            + "eff49111acf4fddbcc0301480e359de6"));
            byte[] v = reverse(BridgeTestBytes.hex(
                    "55188b3d32f6bb9a900afcfbeed4e72a"
                            + "59cb9ac2f19d7cfb6b4fdd49f47fc5fd"));
            byte[] x = reverse(BridgeTestBytes.hex(
                    "d5cb8454d177733effffb2ec712baeab"));
            byte[] y = reverse(BridgeTestBytes.hex(
                    "a6e8e7cc25a75f6e216583f7ff3dc4cf"));

            org.junit.Assert.assertEquals(0x2f9ed5baL, BleSecureConnectionsCrypto.g2(u, v, x, y));
            org.junit.Assert.assertEquals(938554, BleSecureConnectionsCrypto.g2NumericComparison(u, v, x, y));
        }

    @Test
        public void rejectsInvalidPeerPoint() {
            BleSecureConnectionsCrypto.LocalOobMaterial local =
                    BleSecureConnectionsCrypto.generateLocalOob(
                            new SecureRandom());
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> local.calculateDhKey(
                                new byte[
                                        BleSecureConnectionsCrypto
                                                .PUBLIC_KEY_LENGTH]));
            } finally {
                local.destroy();
            }
        }

    private static byte[] reverse(byte[] value) {
            byte[] output = value.clone();
            for (int left = 0, right = output.length - 1;
                    left < right;
                    left++, right--) {
                byte swap = output[left];
                output[left] = output[right];
                output[right] = swap;
            }
            return output;
        }
}

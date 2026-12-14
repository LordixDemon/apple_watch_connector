package dev.applewatchandroid.bridge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.KeyGenerator;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;

/** Standalone regressions for Linux encrypted secret storage and IDS installation identity stores. */
public final class LinuxCredentialStoresTest {
    public static void main(String[] args) throws Exception {
        testEncryptedSecretStorePersistenceAndGuards();
        testIdentityPersistenceMigrationAndCryptoRoundTrip();
        System.out.println("Linux credential stores: PASS");
    }

    private static void testEncryptedSecretStorePersistenceAndGuards() throws Exception {
        Path directory = Files.createTempDirectory("watch-store-test-");
        try {
            LinuxSecretStore store = new LinuxSecretStore(directory);
            byte[] value = {1, 2, 3, 4};
            store.store("pairing.sealed", value);
            assertArrayEquals(value, new LinuxSecretStore(directory).load("pairing.sealed"), "Restart readback");
            assertEquals(PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(directory), "Directory permissions");
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(directory.resolve("storage.key")), "Key permissions");

            Files.copy(directory.resolve("pairing.sealed"), directory.resolve("bond.sealed"));
            assertThrowsAny(() -> store.load("bond.sealed"), "Swapped record accepted");

            byte[] corrupted = Files.readAllBytes(directory.resolve("pairing.sealed"));
            corrupted[corrupted.length - 1] ^= 1;
            Files.write(directory.resolve("pairing.sealed"), corrupted);
            assertThrowsAny(() -> store.load("pairing.sealed"), "Corrupted record accepted");
            assertThrowsAny(() -> store.store("../escape.sealed", value), "Path traversal accepted");

            Files.delete(directory.resolve("bond.sealed"));
            Files.createSymbolicLink(directory.resolve("bond.sealed"), directory.resolve("pairing.sealed"));
            assertThrowsAny(() -> store.load("bond.sealed"), "Symlink record accepted");

            try (var files = Files.list(directory)) {
                assertFalse(
                        files.anyMatch(path -> path.getFileName().toString().startsWith(".pending-")),
                        "Temporary plaintext or ciphertext file retained");
            }
        } finally {
            deleteRecursively(directory);
        }
    }

    private static void testIdentityPersistenceMigrationAndCryptoRoundTrip() throws Exception {
        Path root = Files.createTempDirectory("watch-identities-");
        try {
            LinuxSecretStore fresh = new LinuxSecretStore(root.resolve("fresh"));
            byte[] first = new LinuxIdentityStore(fresh, new SecureRandom()).idsPublicBundle();
            byte[] next = new LinuxIdentityStore(new LinuxSecretStore(root.resolve("fresh")), new SecureRandom()).idsPublicBundle();
            assertArrayEquals(first, next, "Installation changed on restart");
            assertTrue(fresh.contains("ids-installation.sealed") && !fresh.contains("ids-public.sealed"),
                    "Fresh identity is not atomic");

            LinuxSecretStore legacy = new LinuxSecretStore(root.resolve("legacy"));
            try (var identity = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                var generator = KeyGenerator.getInstance("AES");
                generator.init(256);
                var key = generator.generateKey();
                byte[] bound = IdsMessageProtectionIdentity.bindPublicBundle(
                        identity.publicBundle(), "4a8c08cd-7bdb-5718-b9f6-316651d517b5");
                legacy.store("ids-public.sealed", bound);
                legacy.store("ids-key.sealed", key.getEncoded());
                legacy.store("ids-private.sealed", identity.seal(key));
                byte[] migrated = new LinuxIdentityStore(legacy, new SecureRandom()).idsPublicBundle();
                assertArrayEquals(bound, migrated, "Migration replaced the public identity");

                byte[] incomplete = Arrays.copyOf(legacy.load("ids-installation.sealed"), 19);
                assertThrowsAny(() -> LinuxIdentityStore.validatedPublicBundle(incomplete), "Invalid identity accepted");

                LinuxSecretStore partial = new LinuxSecretStore(root.resolve("partial"));
                partial.store("ids-public.sealed", bound);
                assertThrowsAny(() -> new LinuxIdentityStore(partial, new SecureRandom()).idsPublicBundle(),
                        "Invalid identity accepted");
                assertFalse(partial.contains("ids-installation.sealed"), "Partial identity replaced");

                LinuxSecretStore mismatched = new LinuxSecretStore(root.resolve("mismatch"));
                mismatched.store("ids-public.sealed", bound);
                mismatched.store("ids-key.sealed", key.getEncoded());
                try (var other = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                    mismatched.store("ids-private.sealed", other.seal(key));
                }
                assertThrowsAny(() -> new LinuxIdentityStore(mismatched, new SecureRandom()).idsPublicBundle(),
                        "Invalid identity accepted");
                assertFalse(mismatched.contains("ids-installation.sealed"), "Mismatched keys accepted");
            }

            LinuxIdentityStore cryptoStore = new LinuxIdentityStore(fresh, new SecureRandom());
            IdsControlChannelCrypto ctrlCrypto = cryptoStore.controlChannelCrypto();
            try (var watch = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
                byte[] phoneBundle = cryptoStore.idsPublicBundle();
                byte[] phoneClassDPub = IdsMessageProtectionIdentity.parsePublicBundle(phoneBundle).get("D");
                byte[] sample = new byte[]{0x01, 0x00, 0x01, '5', 0x00, 0x08, 'W', 'a', 't', 'c', 'h', ' ', 'O', 'S'};
                byte[] fromWatch = watch.encryptClassD(sample, phoneClassDPub, new SecureRandom());
                assertArrayEquals(sample, ctrlCrypto.decryptControlMessage(fromWatch, watch.publicClassD()),
                        "Control channel Class-D verified decrypt mismatch");
                assertArrayEquals(sample, ctrlCrypto.decryptControlMessageUnverified(fromWatch),
                        "Control channel Class-D unverified decrypt mismatch");
                byte[] toWatch = ctrlCrypto.encryptControlMessage(sample, watch.publicClassD());
                assertArrayEquals(sample, watch.decryptClassD(toWatch, phoneClassDPub),
                        "Control channel Class-D encrypt mismatch");

                // Verify SecOTR AKE signing across Class C (0), Class A (1), Class D (2)
                var phoneKeys = IdsMessageProtectionIdentity.parsePublicBundle(phoneBundle);
                int[] wireClasses = {
                        IdsControlChannelCrypto.PROTECTION_CLASS_C,
                        IdsControlChannelCrypto.PROTECTION_CLASS_A,
                        IdsControlChannelCrypto.PROTECTION_CLASS_D
                };
                String[] names = {"C", "A", "D"};
                byte[][] watchPubs = {watch.publicClassC(), watch.publicClassA(), watch.publicClassD()};
                for (int i = 0; i < wireClasses.length; i++) {
                    int wc = wireClasses[i];
                    byte[] expectedPt = IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(phoneKeys.get(names[i]));
                    assertArrayEquals(expectedPt, ctrlCrypto.copyLocalOtrSigningPoint(wc),
                            "SecOTR signing point mismatch for class " + names[i]);
                    try (IdsSecOtrSession sPhone = new IdsSecOtrSession(
                            new SecureRandom(),
                            new IdsSecOtrSession.LocalIdentitySigner() {
                                @Override
                                public byte[] copyLocalSigningPoint65() throws Exception {
                                    return ctrlCrypto.copyLocalOtrSigningPoint(wc);
                                }

                                @Override
                                public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                                    return ctrlCrypto.signOtrAkeHash(wc, mbHash32);
                                }
                            },
                            IdsSecOtrSession.extractSigningPointFromSecMpPublicIdentity(watchPubs[i]),
                            true);
                         IdsSecOtrSession sWatch = new IdsSecOtrSession(
                            new SecureRandom(),
                            new IdsSecOtrSession.LocalIdentitySigner() {
                                @Override
                                public byte[] copyLocalSigningPoint65() {
                                    return watch.copyOtrSigningPoint65(wc);
                                }

                                @Override
                                public byte[] signSha1Ecdsa(byte[] mbHash32) throws Exception {
                                    return watch.signOtrAkeHash(wc, mbHash32, new SecureRandom());
                                }
                            },
                            expectedPt,
                            true)) {
                        byte[] p1 = sWatch.createStartPacket();
                        byte[] p2 = sPhone.processNegotiationPacket(p1);
                        byte[] p3 = sWatch.processNegotiationPacket(p2);
                        byte[] p4 = sPhone.processNegotiationPacket(p3);
                        sWatch.processNegotiationPacket(p4);
                        byte[] ct = sWatch.signAndProtectMessage(sample);
                        assertArrayEquals(sample, sPhone.verifyAndExposeMessage(ct),
                                "SecOTR round-trip failed for class " + names[i]);
                    }
                }
            }
        } finally {
            deleteRecursively(root);
        }
    }
}

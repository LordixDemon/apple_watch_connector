package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;

/** Standalone tests for shared desktop CLI parsing and owner confirmation flow. */
public final class DesktopProtocolHostTest {
    public static void main(String[] args) throws Exception {
        testParseArgs();
        testConfirmPairFlow();
        testAccountModeSession();
        testProtocolJarFingerprint();
        System.out.println("Desktop protocol host: PASS");
    }

    private static void testParseArgs() {
        DesktopProtocolHost.ParsedArgs pair = DesktopProtocolHost.parseArgs(new String[]{"/bin/hci", "pair"});
        assertTrue(pair.mode() == DesktopProtocolHost.Mode.PAIR && !pair.experimentalLegacy() && pair.confirmPairId() == null,
                "pair parse mismatch");
        DesktopProtocolHost.ParsedArgs legacy = DesktopProtocolHost.parseArgs(
                new String[]{"/bin/hci", "pair", "--experimental-legacy-pairing"});
        assertTrue(legacy.mode() == DesktopProtocolHost.Mode.PAIR && legacy.experimentalLegacy()
                && "4,3,2,1".equals(legacy.strategyPolicy().toCsv()),
                "legacy pair parse mismatch");
        DesktopProtocolHost.ParsedArgs custom = DesktopProtocolHost.parseArgs(
                new String[]{"/bin/hci", "pair", "--strategies=4,1"});
        assertTrue(custom.mode() == DesktopProtocolHost.Mode.PAIR && custom.experimentalLegacy()
                && "4,1".equals(custom.strategyPolicy().toCsv()),
                "custom strategies parse mismatch");
        DesktopProtocolHost.ParsedArgs s4Only = DesktopProtocolHost.parseArgs(
                new String[]{"/bin/hci", "pair", "--strategies=4"});
        assertTrue(s4Only.mode() == DesktopProtocolHost.Mode.PAIR && !s4Only.experimentalLegacy()
                && "4".equals(s4Only.strategyPolicy().toCsv()),
                "s4-only strategies parse mismatch");
        DesktopProtocolHost.ParsedArgs resume = DesktopProtocolHost.parseArgs(new String[]{"/bin/hci", "resume"});
        assertTrue(resume.mode() == DesktopProtocolHost.Mode.RESUME && !resume.experimentalLegacy(),
                "resume parse mismatch");
        String pairId = UUID.randomUUID().toString();
        DesktopProtocolHost.ParsedArgs confirm = DesktopProtocolHost.parseArgs(
                new String[]{"/bin/hci", "confirm", pairId});
        assertTrue(confirm.mode() == DesktopProtocolHost.Mode.CONFIRM && pairId.equals(confirm.confirmPairId()),
                "confirm parse mismatch");
        DesktopProtocolHost.ParsedArgs account = DesktopProtocolHost.parseArgs(
                new String[]{"/bin/hci", "account"});
        assertTrue(account.mode() == DesktopProtocolHost.Mode.ACCOUNT && account.confirmPairId() == null,
                "account parse mismatch");

        for (String[] invalid : new String[][]{
                {},
                {"/bin/hci"},
                {"/bin/hci", "unknown"},
                {"/bin/hci", "confirm"},
                {"/bin/hci", "confirm", pairId, "extra"},
                {"/bin/hci", "account", "extra"},
                {"/bin/hci", "resume", "--experimental-legacy-pairing"},
                {"/bin/hci", "resume", "--strategies=4,1"},
                {"/bin/hci", "pair", "--strategies=9"},
                {"/bin/hci", "pair", "--strategies="},
                {"/bin/hci", "pair", "--unknown-flag"},
                {"/bin/hci", "pair", "--experimental-legacy-pairing", "extra"},
        }) {
            assertThrowsAny(() -> DesktopProtocolHost.parseArgs(invalid), "Expected rejection");
        }
    }

    private static void testConfirmPairFlow() throws Exception {
        Path root = Files.createTempDirectory("watch-desktop-host-test-");
        PrintStream console = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(captured, true, StandardCharsets.UTF_8);
        try {
            Path identityDir = root.resolve("identity");
            LinuxSecretStore secrets = new LinuxSecretStore(identityDir);
            UUID generationUuid = UUID.randomUUID();
            String pairId = generationUuid.toString();
            byte[] sealed = buildActivatedRecord(generationUuid);
            try {
                secrets.store("pairing.sealed", sealed);
            } finally {
                Arrays.fill(sealed, (byte) 0);
            }

            assertThrowsAny(() -> DesktopProtocolHost.confirmPair(secrets, UUID.randomUUID().toString()),
                    "Expected rejection");
            assertFalse(secrets.contains("owner-confirmed.sealed"), "Mismatched pair wrote owner confirmation");

            System.setOut(capture);
            DesktopProtocolHost.confirmPair(secrets, pairId);
            System.setOut(console);

            byte[] confirmed = secrets.load("owner-confirmed.sealed");
            try {
                assertEquals(pairId, new String(confirmed, StandardCharsets.US_ASCII),
                        "owner-confirmed.sealed mismatch");
            } finally {
                Arrays.fill(confirmed, (byte) 0);
            }
            String pairJson = Files.readString(identityDir.resolve("pair-public.json"), StandardCharsets.UTF_8);
            assertTrue(pairJson.contains("\"pairId\":\"" + pairId + "\"")
                    && pairJson.contains("\"activationConfirmed\":true")
                    && pairJson.contains("\"ownerConfirmed\":true")
                    && pairJson.contains("\"pairingStrategy\":4")
                    && pairJson.contains("\"idsLinkKind\":1"),
                    "pair-public.json incomplete: " + pairJson);
            String stdout = captured.toString(StandardCharsets.UTF_8);
            assertContains(stdout, "LINUX_OWNER_CONFIRMED_V1:" + pairId, "Missing owner confirm wire line");
        } finally {
            System.setOut(console);
            deleteRecursively(root);
        }
    }

    private static void testAccountModeSession() throws Exception {
        Path root = Files.createTempDirectory("watch-desktop-account-mode-");
        String oldFiles = System.getProperty("watch.files");
        java.io.InputStream savedIn = System.in;
        PrintStream savedOut = System.out;
        try {
            System.setProperty("watch.files", root.toString());
            LinuxSecretStore secrets = new LinuxSecretStore(root.resolve("identity"));

            // 1. Clean exit on STOP, using account.log (never protocol.log).
            ByteArrayOutputStream outStop = new ByteArrayOutputStream();
            System.setOut(new PrintStream(outStop, true, StandardCharsets.UTF_8));
            byte[] getStatusFrame;
            try (DesktopAppleAccountIpcCodec.Command cmd = new DesktopAppleAccountIpcCodec.Command(
                    DesktopAppleAccountIpcCodec.Action.GET_STATUS,
                    null, null, null, null, null, null, false, false, null, null, null, null, null)) {
                getStatusFrame = DesktopAppleAccountIpcCodec.encode(cmd);
            }
            String input = DesktopAppleAccountIpcCodec.SEND_PREFIX
                    + BridgeBase64.encodeToString(getStatusFrame, BridgeBase64.NO_WRAP)
                    + "\nSTOP\n";
            System.setIn(new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            DesktopProtocolHost.runAccountSession(secrets);
            assertTrue(Files.exists(root.resolve("account.log")), "account.log must be created");
            assertFalse(Files.exists(root.resolve("protocol.log")), "account mode must not touch protocol.log");

            // 2. Clean exit on stdin EOF without STOP.
            ByteArrayOutputStream outEof = new ByteArrayOutputStream();
            System.setOut(new PrintStream(outEof, true, StandardCharsets.UTF_8));
            System.setIn(new java.io.ByteArrayInputStream(new byte[0]));
            DesktopProtocolHost.runAccountSession(secrets);
            assertTrue(Files.exists(root.resolve("account.previous.log")),
                    "Second run must rotate account.log -> account.previous.log");
        } finally {
            System.setIn(savedIn);
            System.setOut(savedOut);
            if (oldFiles == null) System.clearProperty("watch.files");
            else System.setProperty("watch.files", oldFiles);
            deleteRecursively(root);
        }
    }

    private static void testProtocolJarFingerprint() throws Exception {
        Path root = Files.createTempDirectory("watch-desktop-fp-test-");
        try {
            assertEquals("unknown", DesktopProtocolHost.protocolJarFingerprint(null),
                    "Null directory should return unknown");
            assertEquals("unknown", DesktopProtocolHost.protocolJarFingerprint(root),
                    "Missing manifest should return unknown");
            Path manifest = root.resolve("protocol-manifest.json");
            String windowsSha = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
            Files.writeString(
                    manifest,
                    "{\n  \"artifacts\": {\n    \"watch-windows-protocol.jar\": \"" + windowsSha + "\"\n  }\n}\n",
                    StandardCharsets.UTF_8);
            assertEquals("abcdef012345", DesktopProtocolHost.protocolJarFingerprint(root),
                    "Windows manifest fingerprint mismatch");
            String linuxSha = "99887766554433221100ffeeddccbbaa99887766554433221100ffeeddccbbaa";
            Files.writeString(
                    manifest,
                    "{\"artifacts\":{\"watch-linux-protocol.jar\":\"" + linuxSha + "\"}}",
                    StandardCharsets.UTF_8);
            assertEquals("998877665544", DesktopProtocolHost.protocolJarFingerprint(root),
                    "Linux manifest fingerprint mismatch");
            Files.writeString(
                    manifest,
                    "{\"artifacts\":{\"watch-windows-protocol.jar\":\"NOT_A_VALID_SHA\"}}",
                    StandardCharsets.UTF_8);
            assertEquals("unknown", DesktopProtocolHost.protocolJarFingerprint(root),
                    "Malformed manifest should return unknown");
            assertEquals("unknown", DesktopProtocolHost.protocolGitRevision(root),
                    "Manifest without gitRev should return unknown");
            Files.writeString(
                    manifest,
                    "{\"gitRev\":\"f2e1e167abcd\",\"artifacts\":{\"watch-windows-protocol.jar\":\"" + windowsSha + "\"}}",
                    StandardCharsets.UTF_8);
            assertEquals("f2e1e167abcd", DesktopProtocolHost.protocolGitRevision(root), "Valid gitRev mismatch");
            Files.writeString(
                    manifest,
                    "{\"gitRev\":\"not-hex!\",\"artifacts\":{\"watch-windows-protocol.jar\":\"" + windowsSha + "\"}}",
                    StandardCharsets.UTF_8);
            assertEquals("unknown", DesktopProtocolHost.protocolGitRevision(root),
                    "Malformed gitRev should return unknown");
        } finally {
            deleteRecursively(root);
        }
    }

    private static byte[] buildActivatedRecord(UUID uuid) throws Exception {
        SecureRandom random = new SecureRandom();
        byte[] generation = uuidBytes(uuid);
        var localOob = BleSecureConnectionsCrypto.generateLocalOob(random);
        var localMaterial = AppleNetworkRelayPairingMaterial.generate(random);
        var localAddresses = AppleNetworkRelayInnerAddresses.generate(random);
        var peerOob = BleSecureConnectionsCrypto.generateLocalOob(random);
        var peerMaterial = AppleNetworkRelayPairingMaterial.generate(random);
        var peerAddresses = AppleNetworkRelayInnerAddresses.generate(random);
        var peerSource = ApplePairingNotifyPayloads.createLocalBatch(
                peerOob, peerMaterial, peerAddresses, "Apple Watch Ultra 2", "23U67", "ids-device");
        List<ApplePairingNotifyPayloads.PrivateNotify> notifies = new ArrayList<>(peerSource.notifies().subList(0, 10));
        for (int i = 10; i < peerSource.notifies().size(); i++) {
            peerSource.notifies().get(i).destroy();
        }
        var peer = ApplePairingNotifyPayloads.parsePeerBatch(notifies);

        byte[] bond = BluetoothBondSecretRecord.encode(
                0, new byte[]{1, 2, 3, 4, 5, 6},
                1, new byte[]{11, 12, 13, 14, 15, 16},
                0, new byte[]{21, 22, 23, 24, 25, 26},
                new byte[16], new byte[16], new byte[16], 16);
        List<PairingSessionRecord> records = new ArrayList<>();
        AppleNetworkRelayInnerAddresses swapped = null;
        try {
            byte[] initD = localAddresses.responderClassD();
            byte[] respD = localAddresses.initiatorClassD();
            byte[] initC = localAddresses.responderClassC();
            byte[] respC = localAddresses.initiatorClassC();
            try {
                swapped = AppleNetworkRelayInnerAddresses.fromAuthoritative(initD, respD, initC, respC);
            } finally {
                Arrays.fill(initD, (byte) 0);
                Arrays.fill(respD, (byte) 0);
                Arrays.fill(initC, (byte) 0);
                Arrays.fill(respC, (byte) 0);
            }
            PairingSessionRecord cur = PairingSessionRecord.createPreSmp(
                    generation, new byte[]{0, 1, 2, 3}, localOob, localMaterial, localAddresses, peer,
                    "Watch7,5", "n210ap",
                    "00112233-4455-6677-8899-aabbccddeeff",
                    "10213243-5465-7687-98a9-bacbdcedfe0f",
                    "20314253-6475-8697-a8b9-cadbecfd0e1f");
            records.add(cur);
            cur = cur.withBluetoothBond(bond); records.add(cur);
            cur = cur.withPreludeNegotiated(NrLinkBluetoothPrelude.LocalRole.INITIATOR); records.add(cur);
            cur = cur.withClassDEstablished(swapped); records.add(cur);
            cur = cur.advanceTo(PairingSessionRecord.DurableState.CLASS_C_ESTABLISHED); records.add(cur);
            cur = cur.markIdsAuthenticationAccepted(); records.add(cur);
            for (PairingSessionRecord.DurableState state : new PairingSessionRecord.DurableState[]{
                    PairingSessionRecord.DurableState.IDS_CONTROL_READY,
                    PairingSessionRecord.DurableState.IDS_DATA_READY,
                    PairingSessionRecord.DurableState.INITIAL_PROPERTIES_RECEIVED,
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED
            }) {
                cur = cur.advanceTo(state);
                records.add(cur);
            }
            cur = cur.prepareIsPairedCommit(true); records.add(cur);
            cur = cur.confirmIsPairedCommit(true); records.add(cur);
            cur = cur.advanceTo(PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED); records.add(cur);
            return cur.serialize();
        } finally {
            records.forEach(PairingSessionRecord::destroy);
            if (swapped != null) swapped.destroy();
            Arrays.fill(bond, (byte) 0);
            Arrays.fill(generation, (byte) 0);
            peer.destroy();
            for (var n : notifies) n.destroy();
            peerSource.destroy();
            peerAddresses.destroy();
            peerMaterial.destroy();
            peerOob.destroy();
            localAddresses.destroy();
            localMaterial.destroy();
            localOob.destroy();
        }
    }
}

package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public final class HciCodecAndCreditTest {

    // --- HciCodecTest ---

    @Test
        public void rejectsTruncatedAndImpossibleControllerCreditCounts() {
            HciCodec.CommandComplete truncated = HciCodec.parseCommandComplete(new byte[]{
                    0x0E, 0x06, 0x01, 0x05, 0x10, 0, 0x40, 0});
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseAclDataPacketCount(truncated));
            HciCodec.CommandComplete empty = HciCodec.parseCommandComplete(new byte[]{
                    0x0E, 0x0B, 0x01, 0x05, 0x10, 0, 0x40, 0, 0, 0, 0, 0, 0});
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseAclDataPacketCount(empty));
            HciCodec.CommandComplete impossibleLe = HciCodec.parseCommandComplete(new byte[]{
                    0x0E, 0x07, 0x01, 0x02, 0x20, 0, 0, 0, 1});
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeAclDataPacketCount(impossibleLe));
            // A zero LE count selects the classic pool, regardless of this unused length.
            HciCodec.CommandComplete shared = HciCodec.parseCommandComplete(new byte[]{
                    0x0E, 0x07, 0x01, 0x02, 0x20, 0, 0x40, 0, 0});
            assertEquals(0, HciCodec.parseLeAclDataPacketCount(shared));
        }

    @Test
        public void parsesSyntheticWatchSetupAdvertisement() {
            byte[] event = {
                    0x3E, 0x20, 0x02, 0x01,
                    0x00, 0x01,
                    0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2,
                    0x14,
                    0x02, 0x01, 0x1A,
                    0x10, 0x16, 0x25, (byte) 0xFE, 0x06,
                    0x20, (byte) 0x86, (byte) 0x93, (byte) 0xF4, (byte) 0xCE,
                    0x64, 0x38, 0x50, 0x00, (byte) 0xD0, 0x10, 0x00,
                    (byte) 0xD8
            };

            List<HciCodec.AdvertisingReport> reports =
                    HciCodec.parseLegacyAdvertisingReports(event);

            assertEquals(1, reports.size());
            HciCodec.AdvertisingReport report = reports.get(0);
            assertEquals("C2:02:03:04:05:06", report.addressText());
            assertEquals(-40, report.rssi);
            assertEquals(1, report.setup.headerVersion);
            assertArrayEquals(
                    new byte[]{
                            (byte) 0x86,
                            (byte) 0x93,
                            (byte) 0xF4,
                            (byte) 0xCE
                    },
                    report.setup.candidateIdentifier);
            assertEquals(
                    4,
                    report.setup.decodedIdentifier
                            .pairingStrategy);
            assertEquals(
                    26943,
                    report.setup.decodedIdentifier
                            .advertisingIdentifier);
            assertEquals(
                    "Watch7,5",
                    report.setup.decodedMetadata
                            .productType());
            assertEquals(
                    25,
                    report.setup.decodedMetadata
                            .pairingVersion);
            assertTrue(report.isExpectedTarget());
        }

    @Test
        public void rejectsDistantOrNonConnectableTarget() {
            byte[] data = {
                    0x10, 0x16, 0x25, (byte) 0xFE, 0x06,
                    0x20, (byte) 0x86, (byte) 0x93, (byte) 0xF4, (byte) 0xCE,
                    0x64, 0x38, 0x50, 0x00, (byte) 0xD0, 0x10, 0x00
            };
            HciCodec.WatchSetupPayload setup = HciCodec.parseWatchSetupPayload(data);
            HciCodec.AdvertisingReport distant = new HciCodec.AdvertisingReport(
                    0,
                    1,
                    new byte[6],
                    -95,
                    data,
                    setup);
            HciCodec.AdvertisingReport nonConnectable = new HciCodec.AdvertisingReport(
                    3,
                    1,
                    new byte[6],
                    -20,
                    data,
                    setup);

            assertFalse(distant.isExpectedTarget());
            assertFalse(nonConnectable.isExpectedTarget());
        }

    @Test
        public void acceptsRotatedUltra2IdentifierFromDecodedMetadata() {
            byte[] identifier =
                    WatchSetupMetadataCodec
                            .encodeIdentifier(
                                    4,
                                    51080,
                                    19,
                                    14);
            byte[] data = {
                    0x10, 0x16, 0x25, (byte) 0xFE, 0x06,
                    0x20,
                    identifier[0],
                    identifier[1],
                    identifier[2],
                    identifier[3],
                    0x64, 0x38, 0x50, 0x00,
                    (byte) 0xD0, 0x10, 0x00
            };
            HciCodec.WatchSetupPayload setup =
                    HciCodec.parseWatchSetupPayload(
                            data);
            HciCodec.AdvertisingReport report =
                    new HciCodec.AdvertisingReport(
                            0,
                            1,
                            new byte[6],
                            -30,
                            data,
                            setup);

            assertEquals(
                    "51080",
                    setup.decodedIdentifier
                            .advertisingCode());
            assertTrue(
                    report.isExpectedTarget());
        }

    @Test
        public void buildsProvenLeCreateConnectionParameters() {
            HciCodec.AdvertisingReport target = new HciCodec.AdvertisingReport(
                    0,
                    1,
                    new byte[]{
                            0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2
                    },
                    -31,
                    new byte[0],
                    null);

            assertArrayEquals(
                    new byte[]{
                            0x60, 0x00, 0x60, 0x00, 0x00, 0x01,
                            0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2,
                            0x01, 0x0C, 0x00, 0x10, 0x00,
                            0x00, 0x00, (byte) 0xF4, 0x01,
                            0x00, 0x00, 0x00, 0x00
                    },
                    HciCodec.buildLeCreateConnectionParameters(
                            target,
                            1));
            assertArrayEquals(
                    new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC6},
                    HciCodec.buildLeSetRandomAddressParameters(
                            new byte[]{
                                    0x11, 0x22, 0x33,
                                    0x44, 0x55, (byte) 0xC6
                            }));
        }

    @Test
        public void leFixedChannelsUseNonFlushableStartAndReassembleContinuation() {
            for (int cid : new int[]{0x0004, 0x0005, 0x0006, HciCodec.BT_CL_SIGNALING_CID, 0x0040}) {
                byte[] payload = HciCodec.buildBtClVersionPdu();
                List<byte[]> fragments = HciCodec.buildLeAclL2capFragments(0x0010, cid, payload, 6);
                assertEquals(0, (fragments.get(0)[1] >>> 4) & 3);
                HciCodec.AclReassembler assembler = new HciCodec.AclReassembler();
                HciCodec.L2capPdu reassembled = null;
                for (int index = 0; index < fragments.size(); index++) {
                    if (index > 0) assertEquals(1, (fragments.get(index)[1] >>> 4) & 3);
                    reassembled = assembler.accept(fragments.get(index));
                }
                assertEquals(cid, reassembled.destinationCid);
                assertArrayEquals(payload, reassembled.payload);
            }
        }

    @Test
        public void buildsExactBtClVersionAclWithoutH4Type() {
            assertArrayEquals(
                    new byte[]{
                            0x41, 0x20, 0x0B, 0x00,
                            0x07, 0x00, 0x3A, 0x00,
                            0x09, 0x05, 0x0B, 0x21, 0x15, 0x00, 0x00
                    },
                    HciCodec.buildAclL2cap(
                            0x0041,
                            HciCodec.BT_CL_SIGNALING_CID,
                            HciCodec.buildBtClVersionPdu()));
            assertArrayEquals(
                    new byte[]{0x09, 0x05, 0x0B, 0x33, 0x15, 0x00, 0x00},
                    HciCodec.buildBtClVersionPdu(HciCodec.APPLE_IOS_BT_CL_FEATURES));
            assertArrayEquals(
                    new byte[]{(byte) 0x90, 0x08, 0x00, 0x4C, 0x00, 0x65, 0x00, 0x00, 0x1B, 0x14, 0x00},
                    HciCodec.buildPipeCapabilityExchangePdu(11, 0x18B3L));
        }

    @Test
        public void parsesControllerAclBufferAndFragmentsLargeL2capSdu() {
            HciCodec.CommandComplete bufferSize = HciCodec.parseCommandComplete(
                    new byte[]{
                            0x0E, 0x0B, 0x01, 0x05, 0x10,
                            0x00, (byte) 0xFD, 0x00, 0x00,
                            0x0A, 0x00, 0x00, 0x00
                    });
            assertEquals(253, HciCodec.parseAclDataPacketLength(bufferSize));
            assertEquals(10, HciCodec.parseAclDataPacketCount(bufferSize));

            HciCodec.CommandComplete leBufferSize =
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x07, 0x01, 0x02, 0x20,
                            0x00, (byte) 0xFB, 0x00, 0x0A
                    });
            assertEquals(
                    251,
                    HciCodec.parseLeAclDataPacketLength(leBufferSize));
            assertEquals(10, HciCodec.parseLeAclDataPacketCount(leBufferSize));

            byte[] payload = {
                    0x00, 0x01, 0x02, 0x03, 0x04,
                    0x05, 0x06, 0x07, 0x08, 0x09
            };
            List<byte[]> fragments = HciCodec.buildAclL2capFragments(
                    0x0041,
                    0x0040,
                    payload,
                    6);
            assertEquals(3, fragments.size());
            assertArrayEquals(
                    new byte[]{
                            0x41, 0x00, 0x06, 0x00,
                            0x0A, 0x00, 0x40, 0x00, 0x00, 0x01
                    },
                    fragments.get(0));
            assertArrayEquals(
                    new byte[]{
                            0x41, 0x10, 0x06, 0x00,
                            0x02, 0x03, 0x04, 0x05, 0x06, 0x07
                    },
                    fragments.get(1));
            assertArrayEquals(
                    new byte[]{
                            0x41, 0x10, 0x02, 0x00, 0x08, 0x09
                    },
                    fragments.get(2));

            HciCodec.AclReassembler assembler = new HciCodec.AclReassembler();
            assertNull(assembler.accept(fragments.get(0)));
            assertNull(assembler.accept(fragments.get(1)));
            HciCodec.L2capPdu reassembled =
                    assembler.accept(fragments.get(2));
            assertEquals(0x0041, reassembled.connectionHandle);
            assertEquals(0x0040, reassembled.destinationCid);
            assertArrayEquals(payload, reassembled.payload);
        }

    @Test
        public void parsesSharedLeBufferAndCompletedPacketCredits() {
            HciCodec.CommandComplete sharedBuffer =
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x07, 0x01, 0x02, 0x20,
                            0x00, 0x00, 0x00, 0x00
                    });
            assertEquals(
                    0,
                    HciCodec.parseLeAclDataPacketLength(sharedBuffer));
            assertEquals(0, HciCodec.parseLeAclDataPacketCount(sharedBuffer));

            List<HciCodec.CompletedPackets> completed =
                    HciCodec.parseNumberOfCompletedPackets(new byte[]{
                            0x13, 0x05, 0x01,
                            0x41, 0x00,
                            0x02, 0x00
                    });
            assertEquals(1, completed.size());
            assertEquals(0x0041, completed.get(0).connectionHandle);
            assertEquals(2, completed.get(0).completedPackets);
        }

    @Test
        public void parsesControllerPublicAddress() {
            HciCodec.CommandComplete response =
                    HciCodec.parseCommandComplete(
                            new byte[]{
                                    0x0e, 0x0a, 0x01, 0x09, 0x10,
                                    0x00,
                                    0x11, 0x22, 0x33,
                                    0x44, 0x55, 0x66
                            });

            assertArrayEquals(
                    new byte[]{
                            0x11, 0x22, 0x33,
                            0x44, 0x55, 0x66
                    },
                    HciCodec.parseBdAddr(response));
        }

    @Test
        public void buildsSecureConnectionsStartEncryptionAndParsesEvent() {
            byte[] key = new byte[16];
            for (int index = 0;
                    index < key.length;
                    index++) {
                key[index] = (byte) (0xa0 + index);
            }
            assertArrayEquals(
                    new byte[]{
                            0x41, 0x00,
                            0, 0, 0, 0, 0, 0, 0, 0,
                            0, 0,
                            (byte) 0xa0, (byte) 0xa1,
                            (byte) 0xa2, (byte) 0xa3,
                            (byte) 0xa4, (byte) 0xa5,
                            (byte) 0xa6, (byte) 0xa7,
                            (byte) 0xa8, (byte) 0xa9,
                            (byte) 0xaa, (byte) 0xab,
                            (byte) 0xac, (byte) 0xad,
                            (byte) 0xae, (byte) 0xaf
                    },
                    HciCodec.buildLeStartEncryptionParameters(
                            0x0041,
                            key));

            HciCodec.EncryptionChange change =
                    HciCodec.parseEncryptionChange(
                            new byte[]{
                                    0x08, 0x04, 0x00,
                                    0x41, 0x00, 0x01
                            });
            assertEquals(0, change.status);
            assertEquals(0x0041,
                    change.connectionHandle);
            assertEquals(1,
                    change.encryptionEnabled);
        }

    @Test
        public void encodesTerminusRemoteServicesWithWideLength() {
            byte[] pdu = HciCodec.buildRemoteServicesPdu(0x0B);

            assertArrayEquals(
                    new byte[]{
                            0x01, 0x21, 0x00,
                            0x01, 0x1F, 0x01, 0x00, 0x01, 0x1A,
                            0x63, 0x6F, 0x6D, 0x2E,
                            0x61, 0x70, 0x70, 0x6C, 0x65, 0x2E,
                            0x74, 0x65, 0x72, 0x6D, 0x69, 0x6E, 0x75, 0x73,
                            0x50, 0x61, 0x69, 0x72, 0x69, 0x6E, 0x67, 0x00,
                            0x01
                    },
                    pdu);
            assertEquals(HciCodec.BT_CL_REMOTE_SERVICES, pdu[0] & 0xFF);
            assertEquals(33, (pdu[1] & 0xFF) | ((pdu[2] & 0xFF) << 8));
            assertEquals(1, pdu[3] & 0xFF);
            assertEquals(31, pdu[4] & 0xFF);
            assertEquals(26, pdu[8] & 0xFF);
            assertEquals(0, pdu[pdu.length - 2]);
            assertEquals(1, pdu[pdu.length - 1]);
        }

    @Test
        public void parsesExactLeConnectionAndDisconnectEvents() {
            HciCodec.LeConnectionComplete connection =
                    HciCodec.parseLeConnectionComplete(new byte[]{
                            0x3E, 0x13, 0x01, 0x00,
                            0x41, 0x00, 0x00, 0x01,
                            0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2,
                            0x28, 0x00, 0x00, 0x00, (byte) 0xF4, 0x01, 0x05
                    });
            assertEquals(0, connection.status);
            assertEquals(0x0041, connection.connectionHandle);
            assertEquals(1, connection.peerAddressType);
            assertEquals("C2:02:03:04:05:06",
                    HciCodec.formatLeAddress(connection.peerAddress));

            HciCodec.DisconnectionComplete disconnect =
                    HciCodec.parseDisconnectionComplete(new byte[]{
                            0x05, 0x04, 0x00, 0x41, 0x00, 0x13
                    });
            assertEquals(0, disconnect.status);
            assertEquals(0x0041, disconnect.connectionHandle);
            assertEquals(0x13, disconnect.reason);
        }

    @Test
        public void reassemblesFragmentedIncomingL2capPdu() {
            HciCodec.AclReassembler assembler = new HciCodec.AclReassembler();
            byte[] first = {
                    0x41, 0x20, 0x06, 0x00,
                    0x07, 0x00, 0x3A, 0x00, 0x09, 0x05
            };
            byte[] continuation = {
                    0x41, 0x10, 0x05, 0x00,
                    0x0B, 0x21, 0x15, 0x00, 0x00
            };

            assertNull(assembler.accept(first));
            HciCodec.L2capPdu result = assembler.accept(continuation);

            assertEquals(0x0041, result.connectionHandle);
            assertEquals(0x003A, result.destinationCid);
            assertArrayEquals(
                    HciCodec.buildBtClVersionPdu(),
                    result.payload);
        }

    @Test
        public void parsesCommonAndAcceptChannel() {
            HciCodec.BtClPdu common = HciCodec.parseBtCl(
                    0x0B,
                    new byte[]{0x02, 0x03, 0x00, 0x01, 0x01, 0x00});
            assertEquals(List.of(1), HciCodec.parseCommonServices(common));

            HciCodec.BtClPdu accept = HciCodec.parseBtCl(
                    0x0B,
                    new byte[]{0x04, 0x05, 0x00, 0x00, 0x01, 0x00, 0x41, 0x00});
            HciCodec.AcceptChannel parsed = HciCodec.parseAcceptChannel(accept);
            assertEquals(0, parsed.status);
            assertEquals(1, parsed.serviceId);
            assertEquals(0x0041, parsed.responderLocalCid);
        }

    @Test
        public void encodesAndParsesTimeSyncInformation() {
            byte[] encoded = HciCodec.buildTimeSyncInformation(0x0B);
            HciCodec.BtClPdu pdu = HciCodec.parseBtCl(0x0B, encoded);
            assertEquals(HciCodec.BT_CL_TIME_SYNC_INFO, pdu.opcode);
            assertEquals(18, pdu.payload.length);
        }

    @Test
        public void timeSyncUsesNativeNanosecondsAndLittleEndianLayout() {
            // Native gettimeofday seconds*1e9 + microseconds*1e3, not Unix ms.
            byte[] encoded = HciCodec.buildTimeSyncInformation(
                    0x0B, 0L, 1000L, 0x0102030405060708L, -120);
            assertArrayEquals(new byte[]{
                    0x71, 0x12, 0x00,
                    0x00, (byte) 0xCA, (byte) 0x9A, 0x3B, 0, 0, 0, 0,
                    8, 7, 6, 5, 4, 3, 2, 1,
                    (byte) 0x88, (byte) 0xFF}, encoded);
        }

    @Test
        public void timeSyncCorrectionPublishesAndroidNanosecondTimebase() {
            byte[] encoded = HciCodec.buildTimeSyncCorrection(
                    0x0B, 0L, 0x0102030405060708L);
            assertArrayEquals(new byte[]{
                    0x72, 0x10, 0x00, 8, 7, 6, 5, 4, 3, 2, 1,
                    1, 0, 0, 0, 1, 0, 0, 0}, encoded);
            // Version <=7 uses the native two-byte header.
            assertEquals(18, HciCodec.buildTimeSyncCorrection(7, 0L, 123L).length);
        }

    @Test
        public void buildsLeEventMasksAndPhyDataLengthCommands() {
            assertArrayEquals(new byte[]{0x03, 0, 0, 0, 0, 0, 0, 0}, HciCodec.leEventMask());
            assertArrayEquals(new byte[]{0x6F, 0x08, 0, 0, 0, 0, 0, 0}, HciCodec.leEventMask(true, true));
            assertArrayEquals(new byte[]{0x6F, 0x00, 0, 0, 0, 0, 0, 0}, HciCodec.leEventMask(true, false));
            assertArrayEquals(new byte[]{0x2F, 0x08, 0, 0, 0, 0, 0, 0}, HciCodec.leEventMask(false, true));
            assertArrayEquals(new byte[]{0x2F, 0x00, 0, 0, 0, 0, 0, 0}, HciCodec.leEventMask(false, false));

            assertArrayEquals(new byte[]{0x01, 0x00}, HciCodec.buildWriteLeHostSupportParameters());
            assertArrayEquals(new byte[]{0x42, 0x00}, HciCodec.buildLeReadRemoteFeaturesParameters(0x0042));
            assertArrayEquals(new byte[]{0x42, 0x00}, HciCodec.buildLeReadPhyParameters(0x0042));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.buildLeReadRemoteFeaturesParameters(-1));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.buildLeReadPhyParameters(0x0F00));

            HciCodec.LePhyReadResult readPhy = HciCodec.parseLeReadPhy(
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x08, 0x01, 0x30, 0x20, 0x00, 0x42, (byte) 0xF0, 0x02, 0x01}));
            assertEquals(0x0042, readPhy.connectionHandle);
            assertEquals(2, readPhy.txPhy);
            assertEquals(1, readPhy.rxPhy);

            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(null));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x08, 0x01, 0x31, 0x20, 0x00, 0x42, 0x00, 0x02, 0x02})));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x08, 0x01, 0x30, 0x20, 0x11, 0x42, 0x00, 0x02, 0x02})));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x07, 0x01, 0x30, 0x20, 0x00, 0x42, 0x00, 0x02})));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x08, 0x01, 0x30, 0x20, 0x00, 0x42, 0x00, 0x00, 0x02})));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeReadPhy(HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x08, 0x01, 0x30, 0x20, 0x00, 0x42, 0x00, 0x02, 0x04})));

            assertEquals(2120, HciCodec.recommendedUncodedTxTimeUs(251));
            assertEquals(328, HciCodec.recommendedUncodedTxTimeUs(27));
            assertArrayEquals(
                    new byte[]{(byte) 251, 0x00, 0x48, 0x08},
                    HciCodec.buildLeWriteSuggestedDefaultDataLengthParameters(251, 2120));
            assertArrayEquals(
                    new byte[]{0x42, 0x00, (byte) 251, 0x00, 0x48, 0x08},
                    HciCodec.buildLeSetDataLengthParameters(0x0042, 251, 2120));
            assertArrayEquals(
                    new byte[]{0x00, 0x02, 0x02},
                    HciCodec.buildLeSetDefaultPhyParameters(0, HciCodec.LE_PHY_2M_BIT, HciCodec.LE_PHY_2M_BIT));
            assertArrayEquals(
                    new byte[]{0x42, 0x00, 0x00, 0x02, 0x02, 0x00, 0x00},
                    HciCodec.buildLeSetPhyParameters(
                            0x0042, 0, HciCodec.LE_PHY_2M_BIT, HciCodec.LE_PHY_2M_BIT, 0));

            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.buildLeSetDataLengthParameters(0x0042, 26, 328));
            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.buildLeSetPhyParameters(0x0042, 0, 0x08, 0x02, 0));
        }

    @Test
        public void parsesLeLocalFeaturesMaxDataLengthAndLinkMetaEvents() {
            HciCodec.LeLocalFeatures both = HciCodec.parseLeLocalSupportedFeatures(
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                            0x20, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}));
            assertTrue(both.dataLengthExtension);
            assertTrue(both.phy2m);

            HciCodec.LeLocalFeatures edlOnly = HciCodec.parseLeLocalSupportedFeatures(
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x0C, 0x01, 0x03, 0x20, 0x00,
                            0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}));
            assertTrue(edlOnly.dataLengthExtension);
            assertFalse(edlOnly.phy2m);

            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeLocalSupportedFeatures(
                            HciCodec.parseCommandComplete(new byte[]{
                                    0x0E, 0x04, 0x01, 0x03, 0x20, 0x01})));

            // Coded-PHY max time (17040 us) must clamp to uncoded 2120 us; smaller controller max clamps too.
            HciCodec.LeMaximumDataLength maxCoded = HciCodec.parseLeMaximumDataLength(
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                            (byte) 0xFB, 0x00, (byte) 0x90, 0x42,
                            (byte) 0xFB, 0x00, (byte) 0x90, 0x42}));
            assertEquals(251, maxCoded.suggestedTxOctets());
            assertEquals(2120, maxCoded.suggestedTxTimeUs());

            HciCodec.LeMaximumDataLength maxSmaller = HciCodec.parseLeMaximumDataLength(
                    HciCodec.parseCommandComplete(new byte[]{
                            0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                            (byte) 0x80, 0x00, 0x28, 0x04,
                            (byte) 0x80, 0x00, 0x28, 0x04}));
            assertEquals(128, maxSmaller.suggestedTxOctets());
            assertEquals(1064, maxSmaller.suggestedTxTimeUs());

            org.junit.Assert.assertThrows(IllegalArgumentException.class,
                    () -> HciCodec.parseLeMaximumDataLength(
                            HciCodec.parseCommandComplete(new byte[]{
                                    0x0E, 0x0C, 0x01, 0x2F, 0x20, 0x00,
                                    26, 0x00, 0x48, 0x01, 27, 0x00, 0x48, 0x01})));

            HciCodec.LeReadRemoteFeaturesComplete remote = HciCodec.parseLeReadRemoteFeaturesComplete(new byte[]{
                    0x3E, 12, 0x04, 0x00, 0x42, 0x00, 0x20, 0x01, 0, 0, 0, 0, 0, 0});
            assertEquals(0, remote.status);
            assertEquals(0x0042, remote.connectionHandle);
            assertTrue(remote.dataLengthExtension);
            assertTrue(remote.phy2m);

            HciCodec.LeDataLengthChange dle = HciCodec.parseLeDataLengthChange(new byte[]{
                    0x3E, 11, 0x07, 0x42, 0x00, (byte) 251, 0x00, 0x48, 0x08, (byte) 251, 0x00, 0x48, 0x08});
            assertEquals(0x0042, dle.connectionHandle);
            assertEquals(251, dle.maxTxOctets);
            assertEquals(2120, dle.maxTxTimeUs);
            assertEquals(251, dle.maxRxOctets);
            assertEquals(2120, dle.maxRxTimeUs);

            HciCodec.LePhyUpdateComplete phy = HciCodec.parseLePhyUpdateComplete(new byte[]{
                    0x3E, 6, 0x0C, 0x00, 0x42, 0x00, 0x02, 0x02});
            assertEquals(0, phy.status);
            assertEquals(0x0042, phy.connectionHandle);
            assertEquals(2, phy.txPhy);
            assertEquals(2, phy.rxPhy);

            assertNull(HciCodec.parseLePhyUpdateComplete(new byte[]{0x3E, 5, 0x0C, 0x00, 0x42, 0x00, 0x02}));
            assertNull(HciCodec.parseLeDataLengthChange(new byte[]{0x3E, 10, 0x07, 0x42, 0x00}));
        }

    @Test
        public void buildsExtendedLeMasksScanAndCreateConnectionCommands() {
            assertArrayEquals(
                    new byte[]{0x6F, 0x1A, 0, 0, 0, 0, 0, 0},
                    HciCodec.leEventMask(true, true, true));
            assertArrayEquals(
                    new byte[]{0x2F, 0x12, 0, 0, 0, 0, 0, 0},
                    HciCodec.leEventMask(false, false, true));
            assertArrayEquals(
                    new byte[]{0x01, 0x00, 0x01, 0x01, 0x60, 0x00, 0x60, 0x00},
                    HciCodec.extendedActiveScanParameters(1));
            assertArrayEquals(
                    new byte[]{0x01, 0x00, 0x00, 0x00, 0x00, 0x00},
                    HciCodec.extendedScanEnableParameters(true));
            assertArrayEquals(
                    new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00},
                    HciCodec.extendedScanEnableParameters(false));

            byte[] peerAddr = {0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2};
            assertArrayEquals(
                    new byte[]{
                            0x00, // Initiator_Filter_Policy
                            0x01, // Own_Address_Type (random)
                            0x01, // Peer_Address_Type (random)
                            0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2,
                            0x01, // Initiating_PHYs (LE 1M)
                            0x60, 0x00, 0x60, 0x00,
                            0x0C, 0x00, 0x10, 0x00,
                            0x00, 0x00, (byte) 0xF4, 0x01,
                            0x00, 0x00, 0x00, 0x00
                    },
                    HciCodec.buildLeExtendedCreateConnectionParameters(peerAddr, 1, 1));
        }

    @Test
        public void parsesExtendedAdvertisingReportsAndEnhancedConnectionComplete() {
            byte[] adData = {
                    0x02, 0x01, 0x1A,
                    0x10, 0x16, 0x25, (byte) 0xFE, 0x06,
                    0x20, (byte) 0x86, (byte) 0x93, (byte) 0xF4, (byte) 0xCE,
                    0x64, 0x38, 0x50, 0x00, (byte) 0xD0, 0x10, 0x00
            };
            byte[] extEvent = new byte[4 + 24 + adData.length];
            extEvent[0] = 0x3E;
            extEvent[1] = (byte) (extEvent.length - 2);
            extEvent[2] = 0x0D; // LE Extended Advertising Report
            extEvent[3] = 0x01; // 1 report
            extEvent[4] = 0x13; extEvent[5] = 0x00; // Legacy connectable scannable ADV_IND
            extEvent[6] = 0x03; // Random Identity Address -> normalized to 1
            extEvent[7] = 0x06; extEvent[8] = 0x05; extEvent[9] = 0x04;
            extEvent[10] = 0x03; extEvent[11] = 0x02; extEvent[12] = (byte) 0xC2;
            extEvent[13] = 0x01; // Primary PHY: 1M
            extEvent[17] = (byte) 0xD8; // RSSI = -40 dBm
            extEvent[27] = (byte) adData.length;
            System.arraycopy(adData, 0, extEvent, 28, adData.length);

            List<HciCodec.AdvertisingReport> reports = HciCodec.parseAdvertisingReports(extEvent);
            assertEquals(1, reports.size());
            HciCodec.AdvertisingReport report = reports.get(0);
            assertTrue(report.extendedReport);
            assertEquals(1, report.addressType);
            assertTrue(report.isConnectableUndirected());
            assertTrue(report.isConnectable());
            assertFalse(report.isScanResponse());
            assertTrue(report.isExpectedTarget());

            // Split Extended ADV_IND + Extended SCAN_RSP joins cleanly through WatchSetupTargetSelector.
            byte[] emptyFlags = {0x02, 0x01, 0x1A};
            HciCodec.AdvertisingReport extAdvInd = new HciCodec.AdvertisingReport(
                    0x0013, 1, new byte[]{0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2},
                    -42, emptyFlags, null, true);
            HciCodec.AdvertisingReport extScanRsp = new HciCodec.AdvertisingReport(
                    0x001B, 1, new byte[]{0x06, 0x05, 0x04, 0x03, 0x02, (byte) 0xC2},
                    -41, adData, HciCodec.parseWatchSetupPayload(adData), true);
            assertTrue(extScanRsp.isScanResponse());
            assertFalse(extScanRsp.isConnectable());
            WatchSetupTargetSelector selector = new WatchSetupTargetSelector();
            assertNull(selector.accept(extAdvInd, 100));
            HciCodec.AdvertisingReport combined = selector.accept(extScanRsp, 250);
            assertTrue(combined != null && combined.isExpectedTarget());

            // LE Enhanced Connection Complete v1 (subevent 0x0A, 33 bytes total)
            byte[] enhancedConn = new byte[33];
            enhancedConn[0] = 0x3E;
            enhancedConn[1] = 31;
            enhancedConn[2] = 0x0A;
            enhancedConn[3] = 0x00; // status
            enhancedConn[4] = 0x45; enhancedConn[5] = 0x00; // handle 0x0045
            enhancedConn[6] = 0x00; // central role
            enhancedConn[7] = 0x03; // Random Identity Address -> normalized to 1
            enhancedConn[8] = 0x06; enhancedConn[9] = 0x05; enhancedConn[10] = 0x04;
            enhancedConn[11] = 0x03; enhancedConn[12] = 0x02; enhancedConn[13] = (byte) 0xC2;
            HciCodec.LeConnectionComplete parsed = HciCodec.parseLeConnectionComplete(enhancedConn);
            assertEquals(0, parsed.status);
            assertEquals(0x0045, parsed.connectionHandle);
            assertEquals(1, parsed.peerAddressType);
            assertEquals("C2:02:03:04:05:06", HciCodec.formatLeAddress(parsed.peerAddress));

            // Non-zero status in 0x0A is reported; truncated success 0x0A is ignored.
            HciCodec.LeConnectionComplete failedEnhanced =
                    HciCodec.parseLeConnectionComplete(new byte[]{0x3E, 0x02, 0x0A, 0x3E});
            assertEquals(0x3E, failedEnhanced.status);
            assertNull(HciCodec.parseLeConnectionComplete(new byte[]{
                    0x3E, 0x13, 0x0A, 0x00, 0x45, 0x00, 0x00, 0x01,
                    1, 2, 3, 4, 5, 6, 0, 0, 0, 0, 0, 0, 0}));
        }

    // --- HciAclCreditWindowTest ---

    @Test public void fragmentedSduWaitsForControllerNotPeerAck() throws Exception {
            HciAclCreditWindow credits = new HciAclCreditWindow();
            credits.configure(2);
            credits.connected(1);
            assertTrue(credits.tryReserve(1));
            assertTrue(credits.tryReserve(1));
            assertFalse(credits.tryReserve(1));
            CountDownLatch waiting = new CountDownLatch(1);
            CountDownLatch resumed = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread sender = new Thread(() -> {
                try {
                    waiting.countDown();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (!credits.tryReserve(1)) {
                        if (System.nanoTime() > deadline) throw new AssertionError("Credits not released");
                        credits.awaitCredit(50);
                    }
                    resumed.countDown();
                } catch (Throwable failure) { error.set(failure); }
            });
            sender.start();
            try {
                assertTrue(waiting.await(1, TimeUnit.SECONDS));
                assertFalse(resumed.await(50, TimeUnit.MILLISECONDS));
                credits.complete(1, 1);
                assertTrue(resumed.await(1, TimeUnit.SECONDS));
                sender.join(1000);
                assertNull(error.get());
                assertFalse(credits.tryReserve(1));
                credits.complete(1, 2);
                assertTrue(credits.tryReserve(1));
            } finally { sender.interrupt(); sender.join(1000); }
        }

    @Test public void completionBeforeWaitDoesNotLoseWakeup() throws Exception {
            HciAclCreditWindow credits = new HciAclCreditWindow();
            credits.configure(1); credits.connected(1); credits.tryReserve(1);
            credits.complete(1, 1);
            long start = System.nanoTime();
            credits.awaitCredit(1000);
            assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(500));
            assertTrue(credits.tryReserve(1));
        }

    @Test public void sharedPoolReclaimsOnlyDisconnectedHandle() {
            HciAclCreditWindow credits = new HciAclCreditWindow();
            credits.configure(2); credits.connected(1); credits.connected(2);
            credits.tryReserve(1); credits.tryReserve(2);
            credits.disconnected(1);
            credits.complete(1, 1); // flushed old handle must not refund twice
            credits.complete(99, 500); // unrelated controller event
            assertTrue(credits.tryReserve(2));
            assertFalse(credits.tryReserve(2));
            assertThrows(IllegalStateException.class, () -> credits.tryReserve(1));
            credits.complete(2, 2);
            credits.connected(1); // controller may reuse handle after disconnect
            assertTrue(credits.tryReserve(1));
        }

    @Test public void invalidCompletionsNeverCreateExtraCredits() {
            HciAclCreditWindow credits = new HciAclCreditWindow();
            assertThrows(IllegalArgumentException.class, () -> credits.configure(0));
            assertThrows(IllegalStateException.class, () -> credits.tryReserve(1));
            credits.configure(1); credits.connected(1); credits.tryReserve(1);
            assertThrows(IllegalStateException.class, () -> credits.complete(1, 2));
            assertFalse(credits.tryReserve(1));
            credits.complete(1, 1);
            assertThrows(IllegalStateException.class, () -> credits.complete(1, 1));
            assertTrue(credits.tryReserve(1));
            assertFalse(credits.tryReserve(1));
        }
}

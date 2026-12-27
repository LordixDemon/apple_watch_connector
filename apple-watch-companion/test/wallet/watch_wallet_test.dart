import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_wallet.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/app_store_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/wallet_and_apple_pay_screen.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/rust/rust_core_api.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

const _pairId = '11111111-1111-4111-8111-111111111111';
const _epoch = '22222222-2222-4222-8222-222222222222';
const _reqId = '33333333-3333-4333-8333-333333333333';
const _uploadId = '44444444-4444-4444-8444-444444444444';
const _uniqueId = 'AAAAAAAAAAAAAAAAAAAAAAAAAAA=';

Map<String, dynamic> _walletMap({
  int revision = 3,
  String syncPhase = 'SYNCED',
  List<Map<String, dynamic>>? passes,
}) => {
  'schemaVersion': 1,
  'pair': _pairId,
  'epoch': _epoch,
  'revision': revision,
  'updatedAtMs': 1735250000000,
  'syncPhase': syncPhase,
  'reconciled': true,
  'syncStateVersion': 1,
  'passCount': (passes ?? [_samplePassMap()]).length,
  'lastErrorCode': null,
  'activeTransferUniqueId': null,
  'activeTransferProgressPct': 0,
  'passes': passes ?? [_samplePassMap()],
};

Map<String, dynamic> _samplePassMap() => {
  'uniqueId': _uniqueId,
  'passTypeIdentifier': 'pass.com.example.boarding',
  'organizationName': 'Example Air',
  'description': 'Boarding Pass',
  'logoText': 'Example Air',
  'passStyle': 'boardingPass',
  'expirationDate': '2027-01-01T00:00:00Z',
  'hasBarcode': true,
  'hasNfc': true,
  'fileSizeBytes': 42150,
  'source': 'companion',
};

Map<String, dynamic> _readinessMap({
  bool connected = true,
  int revision = 4,
  bool? applePayReachable = true,
  bool? apnsReachable = true,
  bool? appStoreBagReachable = true,
  bool? appStoreCdnReachable = true,
  int lastProbeAtMs = 1735250000500,
}) => {
  'schemaVersion': 1,
  'pair': connected ? _pairId : null,
  'epoch': connected ? _epoch : null,
  'revision': revision,
  'updatedAtMs': 1735250000500,
  'passcodeKnown': connected,
  'hasPasscodeSet': connected ? true : null,
  'isPasscodeLocked': connected ? false : null,
  'unlockWithPhoneEnabled': connected ? false : null,
  'passcodeSource': connected ? 'passbook_provisioning' : 'none',
  'internetRelayEnabled': connected,
  'internetRelayLegacyS3': false,
  'proxyAnnouncementAcknowledged': connected,
  'activeRelayFlows': connected ? 2 : 0,
  'totalRelayFlowsConnected': connected ? 5 : 0,
  'totalRelayFlowsFailed': 0,
  'socksProxyConfigured': false,
  'socksProxyHostRulesCount': 0,
  'lastProbeAtMs': lastProbeAtMs,
  'applePayEndpointReachable': applePayReachable,
  'apnsEndpointReachable': apnsReachable,
  'appStoreBagReachable': appStoreBagReachable,
  'appStoreCdnReachable': appStoreCdnReachable,
  'probeViaSocksProxy': false,
  'lastProbeErrorCode': null,
};

final class _FakeCoreApi implements CoreApi {
  final Map<String, dynamic> Function(Map<String, dynamic> request) handler;
  final List<Map<String, dynamic>> requests = [];

  _FakeCoreApi(this.handler);

  @override
  Map<String, dynamic> command(Map<String, dynamic> request) {
    requests.add(request);
    return handler(request);
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  group('Phase A5 Models & Canonical Validation', () {
    test(
      'Decodes dual Android JSON string & Desktop Rust Map via unpackWatchBridgeResponse and rejects PII',
      tags: ['unit'],
      () {
        expect(isValidCanonicalWalletUniqueId(_uniqueId), isTrue);
        expect(
          isValidCanonicalWalletUniqueId('abCD0123456789+-EFGHijklMNO='),
          isTrue,
        );
        expect(
          isValidCanonicalWalletUniqueId('abCD0123456789/+-EFGHijklMN='),
          isFalse,
        );
        expect(isValidCanonicalWalletUniqueId('too-short='), isFalse);

        // Android format (JSON String)
        final androidWallet = WatchWalletSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchWalletLive': true,
          'watchWalletJson': jsonEncode(_walletMap()),
        });
        expect(androidWallet, isNotNull);
        expect(androidWallet!.live, isTrue);
        expect(androidWallet.passes, hasLength(1));
        expect(androidWallet.passes.first.organizationName, 'Example Air');
        expect(
          androidWallet.passes.first.passStyle,
          WatchWalletPassStyle.boardingPass,
        );
        expect(androidWallet.passes.first.hasNfc, isTrue);
        expect(androidWallet.passes.first.hasBarcode, isTrue);

        // Desktop Rust format (Map)
        final rustWallet = WatchWalletSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchWalletLive': true,
          'watchWallet': _walletMap(),
        });
        expect(rustWallet, equals(androidWallet));

        // PII keys in pass item must fail-closed!
        final piiPass = {..._samplePassMap(), 'serialNumber': 'SECRET-999'};
        final piiWallet = WatchWalletSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchWalletLive': true,
          'watchWallet': _walletMap(passes: [piiPass]),
        });
        expect(piiWallet, isNull);

        // Dual Readiness decoding + withoutWatchState preserves offline probe!
        final androidReadiness = WatchReadinessSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchReadinessLive': true,
          'watchReadinessJson': jsonEncode(_readinessMap(connected: true)),
        });
        final rustReadiness = WatchReadinessSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchReadinessLive': true,
          'watchReadiness': _readinessMap(connected: true),
        });
        expect(androidReadiness, isNotNull);
        expect(rustReadiness, equals(androidReadiness));

        final offline = androidReadiness!.withoutWatchState();
        expect(offline.live, isFalse);
        expect(offline.pair, isNull);
        expect(offline.passcodeKnown, isFalse);
        expect(offline.hasPasscodeSet, isNull);
        expect(offline.lastProbeAtMs, 1735250000500);
        expect(offline.applePayEndpointReachable, isTrue);
        expect(offline.apnsEndpointReachable, isTrue);
        expect(offline.appStoreBagReachable, isTrue);
        expect(offline.appStoreCdnReachable, isTrue);
      },
    );

    test(
      'Flat camelCase WatchWalletMetadata and WatchReadinessMetadata preserve offline probe across disconnect',
      tags: ['unit'],
      () {
        final onlineConn = WatchConnectionState.fromBridge({
          'connected': true,
          'features': {'watchWallet': true},
          'watchWalletSeq': 2,
          'watchWalletPair': _pairId,
          'watchWalletEpoch': _epoch,
          'watchWalletRevision': 3,
          'watchWalletObservedAt': 1735250000000,
          'watchWalletSyncPhase': 'SYNCED',
          'watchWalletReconciled': true,
          'watchWalletPassCount': 1,
          'watchReadinessSeq': 5,
          'watchReadinessPair': _pairId,
          'watchReadinessEpoch': _epoch,
          'watchReadinessRevision': 4,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessPasscodeKnown': true,
          'watchReadinessHasPasscodeSet': true,
          'watchReadinessProxyAck': true,
          'watchReadinessLastProbeAt': 1735250000500,
        });
        expect(onlineConn.watchWallet.passCount, 1);
        expect(onlineConn.watchWallet.reconciled, isTrue);
        expect(onlineConn.watchReadiness.passcodeKnown, isTrue);
        expect(onlineConn.watchReadiness.hasPasscodeSet, isTrue);
        expect(onlineConn.watchReadiness.proxyAck, isTrue);
        expect(onlineConn.watchReadiness.lastProbeAt, 1735250000500);

        final downgraded = onlineConn.watchReadiness.withoutWatchState();
        expect(downgraded.pair, isNull);
        expect(downgraded.passcodeKnown, isFalse);
        expect(downgraded.hasPasscodeSet, isNull);
        expect(downgraded.proxyAck, isFalse);
        expect(downgraded.lastProbeAt, 1735250000500);
      },
    );

    test(
      'WatchReadinessSnapshot.fromOptionalEmbedded preserves live flag and infers live when omitted',
      tags: ['unit'],
      () {
        final explicitTrue = WatchReadinessSnapshot.fromOptionalEmbedded({
          'watchReadinessLive': true,
          'watchReadiness': _readinessMap(connected: true),
        });
        expect(explicitTrue, isNotNull);
        expect(explicitTrue!.live, isTrue);

        final explicitFalse = WatchReadinessSnapshot.fromOptionalEmbedded({
          'watchReadinessLive': false,
          'watchReadiness': _readinessMap(connected: true),
        });
        expect(explicitFalse, isNotNull);
        expect(explicitFalse!.live, isFalse);

        final omittedConnected = WatchReadinessSnapshot.fromOptionalEmbedded({
          'watchReadiness': _readinessMap(connected: true),
        });
        expect(omittedConnected, isNotNull);
        expect(omittedConnected!.live, isTrue);

        final omittedOffline = WatchReadinessSnapshot.fromOptionalEmbedded({
          'watchReadiness': _readinessMap(connected: false),
        });
        expect(omittedOffline, isNotNull);
        expect(omittedOffline!.live, isFalse);
      },
    );

    test(
      'WatchWalletSnapshot accepts Track A 180/160-char text bounds and rejects passCount mismatch',
      tags: ['unit'],
      () {
        final passType180 = 'pass.com.example:boarding/${'a' * (180 - 26)}';
        expect(passType180.length, 180);
        final org160 = 'O' * 160;
        final logo160 = 'L' * 160;

        final validPass = {
          ..._samplePassMap(),
          'passTypeIdentifier': passType180,
          'organizationName': org160,
          'logoText': logo160,
        };
        final parsed = WatchWalletSnapshot.fromJsonMap(
          _walletMap(passes: [validPass]),
          live: true,
        );
        expect(parsed, isNotNull);
        expect(parsed!.passes.single.passTypeIdentifier, passType180);
        expect(parsed.passes.single.organizationName, org160);
        expect(parsed.passes.single.logoText, logo160);

        // Over-limit passTypeIdentifier / organizationName / logoText rejected.
        expect(
          WatchWalletSnapshot.fromJsonMap(
            _walletMap(
              passes: [
                {...validPass, 'passTypeIdentifier': 'a' * 181},
              ],
            ),
            live: true,
          ),
          isNull,
        );
        expect(
          WatchWalletSnapshot.fromJsonMap(
            _walletMap(
              passes: [
                {...validPass, 'passTypeIdentifier': 'pass.\x7fbad'},
              ],
            ),
            live: true,
          ),
          isNull,
        );
        expect(
          WatchWalletSnapshot.fromJsonMap(
            _walletMap(
              passes: [
                {...validPass, 'organizationName': 'O' * 161},
              ],
            ),
            live: true,
          ),
          isNull,
        );
        expect(
          WatchWalletSnapshot.fromJsonMap(
            _walletMap(
              passes: [
                {...validPass, 'logoText': 'L' * 161},
              ],
            ),
            live: true,
          ),
          isNull,
        );

        // passCount != passes.length rejected.
        final mismatch = _walletMap(passes: [validPass])..['passCount'] = 2;
        expect(WatchWalletSnapshot.fromJsonMap(mismatch, live: true), isNull);
      },
    );
  });

  group('RustBridgeTransport Wallet & Offline Readiness', () {
    test(
      'Readiness commands bypass connected session gate offline and chunk upload encodes base64',
      tags: ['unit'],
      () async {
        var connected = false;
        final api = _FakeCoreApi((req) {
          switch (req['method']) {
            case 'snapshot':
              return {
                'apiVersion': 1,
                'coreVersion': '0.1.1',
                'epoch': 1,
                'phase': connected ? 'OPERATIONAL' : 'IDLE',
                'watchReady': connected,
                'operationalEligible': connected,
                'pairId': connected ? _pairId : null,
                'faceEpoch': connected ? _epoch : null,
                'watchWalletSeq': 1,
                'watchReadinessSeq': 2,
                'watchReadinessRevision': 1,
                'watchReadinessObservedAt': 1735250000500,
                'watchReadinessPasscodeKnown': connected,
                'watchReadinessHasPasscodeSet': connected ? true : null,
                'watchReadinessProxyAck': connected,
                'watchReadinessLastProbeAt': 1735250000500,
                'capabilities': {
                  'platform': 'linux',
                  'operationalIds': true,
                  'features': {'watchWallet': true},
                },
              };
            case 'getWatchReadinessState':
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': connected,
                'watchReadinessSeq': 2,
                'watchReadiness': _readinessMap(connected: connected),
              };
            case 'refreshWatchReadiness':
              return {
                'status': 'QUEUED',
                'accepted': true,
                'watchReadiness': _readinessMap(connected: connected),
              };
            case 'appendWatchWalletPassUpload':
              return {
                'status': 'UPLOADING',
                'accepted': true,
                'uploadId': _uploadId,
                'byteOffset': 4,
                'totalBytes': 4,
              };
            default:
              return {'status': 'OK'};
          }
        });

        final transport = RustBridgeTransport(api, pollInterval: null);
        addTearDown(transport.dispose);
        final sub = transport.events.listen((_) {});
        addTearDown(sub.cancel);
        transport.refresh();

        // Offline readiness succeeds without connected session!
        final offlineGet = await transport.invoke('getWatchReadinessState');
        expect(offlineGet['status'], 'OK');
        expect(offlineGet['watchReadinessLive'], isFalse);

        final offlineRefresh = await transport.invoke('refreshWatchReadiness');
        expect(offlineRefresh['status'], 'QUEUED');

        // Connected chunk upload encodes Uint8List chunk to base64 String!
        connected = true;
        transport.refresh();
        final appendRes = await transport.invoke(
          'appendWatchWalletPassUpload',
          {
            'pairId': _pairId,
            'epoch': _epoch,
            'uploadId': _uploadId,
            'byteOffset': 0,
            'chunk': Uint8List.fromList([1, 2, 3, 4]),
          },
        );
        expect(appendRes['status'], 'UPLOADING');
        final sentAppend = api.requests.lastWhere(
          (r) => r['method'] == 'appendWatchWalletPassUpload',
        );
        expect(sentAppend['chunk'], base64Encode([1, 2, 3, 4]));

        // LOW-1: explicit pairId/epoch on getWatchReadinessState bypass seq cache and forward to Rust.
        final cachedFirst = await transport.invoke('getWatchReadinessState');
        expect(cachedFirst['status'], 'OK');
        final countBeforeExplicit = api.requests
            .where((r) => r['method'] == 'getWatchReadinessState')
            .length;
        final cachedSecond = await transport.invoke('getWatchReadinessState');
        expect(cachedSecond['status'], 'OK');
        expect(
          api.requests
              .where((r) => r['method'] == 'getWatchReadinessState')
              .length,
          countBeforeExplicit,
        );

        const wrongEpoch = '99999999-9999-4999-8999-999999999999';
        await transport.invoke('getWatchReadinessState', {
          'pairId': _pairId,
          'epoch': wrongEpoch,
        });
        final sentExplicit = api.requests.lastWhere(
          (r) => r['method'] == 'getWatchReadinessState',
        );
        expect(sentExplicit['pairId'], _pairId);
        expect(sentExplicit['epoch'], wrongEpoch);
        expect(
          api.requests
              .where((r) => r['method'] == 'getWatchReadinessState')
              .length,
          countBeforeExplicit + 1,
        );
      },
    );
  });

  group('WatchProvider Wallet Upload, Sync & Offline Readiness Cache', () {
    test(
      'Chunked upload streams 64 KiB chunks, deletes Android temp file, and offline readiness survives disconnect',
      tags: ['unit'],
      () async {
        final tempDir = await Directory.systemTemp.createTemp('wallet_test_');
        addTearDown(() async {
          if (await tempDir.exists()) {
            await tempDir.delete(recursive: true);
          }
        });
        final passFile = File('${tempDir.path}/picked.pkpass');
        final bytes = Uint8List.fromList(
          List<int>.generate(70000, (i) => i % 251),
        );
        await passFile.writeAsBytes(bytes);
        final expectedSha = sha256.convert(bytes).toString();

        var receivedBytes = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchReadinessState':
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchReadinessLive': true,
                  'watchReadinessJson': jsonEncode(
                    _readinessMap(connected: true),
                  ),
                };
              case 'getWatchWalletState':
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchWalletLive': true,
                  'watchWalletJson': jsonEncode(_walletMap()),
                };
              case 'beginWatchWalletPassUpload':
                return {
                  'status': 'UPLOADING',
                  'accepted': true,
                  'uploadId': _uploadId,
                  'byteOffset': 0,
                  'totalBytes': bytes.length,
                };
              case 'appendWatchWalletPassUpload':
                final chunk = args!['chunk'] as Uint8List;
                receivedBytes += chunk.length;
                return {
                  'status': 'UPLOADING',
                  'accepted': true,
                  'uploadId': _uploadId,
                  'byteOffset': receivedBytes,
                  'totalBytes': bytes.length,
                };
              case 'finishWatchWalletPassUpload':
                return {
                  'status': 'QUEUED',
                  'accepted': true,
                  'requestId': _reqId,
                  'uploadId': _uploadId,
                };
              default:
                return {'status': 'QUEUED', 'accepted': true};
            }
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.android,
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
          'watchWalletSeq': 1,
          'watchWalletPair': _pairId,
          'watchWalletEpoch': _epoch,
          'watchWalletRevision': 3,
          'watchWalletObservedAt': 1735250000000,
          'watchReadinessSeq': 1,
          'watchReadinessPair': _pairId,
          'watchReadinessEpoch': _epoch,
          'watchReadinessRevision': 4,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessPasscodeKnown': true,
          'watchReadinessHasPasscodeSet': true,
          'watchReadinessProxyAck': true,
          'watchReadinessLastProbeAt': 1735250000500,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));

        // Fetch readiness while online.
        final onlineReadiness = await provider.getWatchReadinessState(
          force: true,
        );
        expect(onlineReadiness, isNotNull);
        expect(onlineReadiness!.applePayEndpointReachable, isTrue);

        // Streamed chunk upload (> 64 KiB -> 2 chunks) deletes Android temp file in finally!
        final receipt = await provider.importWalletPass(
          PickedWalletPassFile(
            path: passFile.path,
            name: 'picked.pkpass',
            totalBytes: bytes.length,
            sha256: expectedSha,
            isTemporaryFile: true,
          ),
        );
        expect(receipt.status, 'QUEUED');
        expect(receipt.requestId, _reqId);
        expect(receivedBytes, bytes.length);
        expect(await passFile.exists(), isFalse);

        // Disconnect preserves offline probe fields in _WatchReadinessCache!
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': true,
          'pairId': _pairId,
          'features': {'watchWallet': true},
          'watchReadinessSeq': 2,
          'watchReadinessRevision': 4,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessLastProbeAt': 1735250000500,
        });
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(provider.watchReadinessSnapshot, isNotNull);
        expect(provider.watchReadinessSnapshot!.live, isFalse);
        expect(
          provider.watchReadinessSnapshot!.applePayEndpointReachable,
          isTrue,
        );
        expect(provider.watchReadinessSnapshot!.lastProbeAtMs, 1735250000500);
      },
    );

    test(
      'Desktop fast-path uses stageWatchWalletPassFromPath for <= 4 MiB .pkpass without deleting user file',
      tags: ['unit'],
      () async {
        final tempDir = await Directory.systemTemp.createTemp('wallet_fast_');
        addTearDown(() async {
          if (await tempDir.exists()) {
            await tempDir.delete(recursive: true);
          }
        });
        final passFile = File('${tempDir.path}/boarding.pkpass');
        final bytes = Uint8List.fromList(
          List<int>.generate(2048, (i) => i % 251),
        );
        await passFile.writeAsBytes(bytes);
        final expectedSha = sha256.convert(bytes).toString();

        Map<String, dynamic>? stagedArgs;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'stageWatchWalletPassFromPath') {
              stagedArgs = args;
              return {
                'status': 'QUEUED',
                'accepted': true,
                'requestId': _reqId,
                'totalBytes': bytes.length,
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.desktop,
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));

        final receipt = await provider.importWalletPass(
          PickedWalletPassFile(
            path: passFile.path,
            name: 'boarding.pkpass',
            totalBytes: bytes.length,
            sha256: expectedSha,
            isTemporaryFile: false,
          ),
        );
        expect(receipt.status, 'QUEUED');
        expect(receipt.requestId, _reqId);
        expect(stagedArgs, {
          'pairId': _pairId,
          'epoch': _epoch,
          'filePath': passFile.path,
          'sha256': expectedSha,
        });
        expect(await passFile.exists(), isTrue);
      },
    );

    test(
      'Connected refreshWatchReadiness preserves live=true on QUEUED and RATE_LIMITED and updates loadedSeq without spurious refetches',
      tags: ['unit'],
      () async {
        var getReadinessCalls = 0;
        var refreshCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchReadinessState':
                getReadinessCalls++;
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchReadinessLive': true,
                  'watchReadiness': _readinessMap(connected: true, revision: 4),
                };
              case 'refreshWatchReadiness':
                refreshCalls++;
                if (refreshCalls == 1) {
                  return {
                    'status': 'QUEUED',
                    'accepted': true,
                    'requestId': _reqId,
                    'watchReadinessLive': true,
                    'watchReadinessSeq': 7,
                    'watchReadinessRevision': 4,
                    'watchReadinessObservedAt': 1735250000500,
                    'watchReadiness': _readinessMap(
                      connected: true,
                      revision: 4,
                    ),
                  };
                }
                return {
                  'status': 'REJECTED',
                  'accepted': false,
                  'errorCode': 'RATE_LIMITED',
                  'watchReadinessLive': true,
                  'watchReadinessSeq': 7,
                  'watchReadinessRevision': 4,
                  'watchReadinessObservedAt': 1735250000500,
                  'watchReadiness': _readinessMap(connected: true, revision: 4),
                };
              default:
                return {'status': 'OK', 'accepted': true};
            }
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        final connectedPayload = {
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
          'watchReadinessSeq': 7,
          'watchReadinessPair': _pairId,
          'watchReadinessEpoch': _epoch,
          'watchReadinessRevision': 4,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessPasscodeKnown': true,
          'watchReadinessHasPasscodeSet': true,
          'watchReadinessProxyAck': true,
          'watchReadinessLastProbeAt': 1735250000500,
        };
        transport.publishConnection(connectedPayload);
        await Future<void>.delayed(const Duration(milliseconds: 30));

        final queuedReceipt = await provider.refreshWatchReadiness();
        expect(queuedReceipt.status, 'QUEUED');
        expect(queuedReceipt.readiness?.live, isTrue);
        expect(provider.watchReadinessSnapshot?.live, isTrue);
        await Future<void>.delayed(const Duration(milliseconds: 20));

        final callsBeforeRateLimited = getReadinessCalls;
        final rlReceipt = await provider.refreshWatchReadiness();
        expect(rlReceipt.errorCode, 'RATE_LIMITED');
        expect(rlReceipt.readiness?.live, isTrue);
        expect(provider.watchReadinessSnapshot?.live, isTrue);

        // Re-publishing same seq must not trigger spurious refetch after RATE_LIMITED receipt.
        transport.publishConnection({...connectedPayload, 'batteryLevel': 88});
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(getReadinessCalls, callsBeforeRateLimited);
      },
    );

    test(
      'Connected with offline probe only (before live readiness arrives) does not trigger spurious getWatchReadinessState refetches',
      tags: ['unit'],
      () async {
        var getReadinessCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchReadinessState') {
              getReadinessCalls++;
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': false,
                'watchReadiness': _readinessMap(connected: false, revision: 1),
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        final baseOfflineProbeWhileConnected = {
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
          'watchReadinessSeq': 1,
          'watchReadinessRevision': 1,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessPasscodeKnown': false,
          'watchReadinessProxyAck': false,
          'watchReadinessLastProbeAt': 1735250000500,
        };
        transport.publishConnection(baseOfflineProbeWhileConnected);
        await Future<void>.delayed(const Duration(milliseconds: 30));
        expect(getReadinessCalls, 1);

        // Subsequent broadcasts with unchanged offline probe metadata must NOT refetch!
        for (var i = 0; i < 4; i++) {
          transport.publishConnection({
            ...baseOfflineProbeWhileConnected,
            'batteryLevel': 80 + i,
          });
          await Future<void>.delayed(const Duration(milliseconds: 15));
        }
        expect(getReadinessCalls, 1);
      },
    );

    test(
      'Unexpected exception during importWalletPass clears isBusy latch and deletes Android temp file',
      tags: ['unit'],
      () async {
        final tempDir = await Directory.systemTemp.createTemp('wallet_err_');
        addTearDown(() async {
          if (await tempDir.exists()) {
            await tempDir.delete(recursive: true);
          }
        });
        final passFile = File('${tempDir.path}/picked.pkpass');
        final bytes = Uint8List.fromList(
          List<int>.generate(1024, (i) => i % 251),
        );
        await passFile.writeAsBytes(bytes);
        final expectedSha = sha256.convert(bytes).toString();

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'beginWatchWalletPassUpload') {
              throw StateError('unexpected bridge crash');
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.android,
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));

        final receipt = await provider.importWalletPass(
          PickedWalletPassFile(
            path: passFile.path,
            name: 'picked.pkpass',
            totalBytes: bytes.length,
            sha256: expectedSha,
            isTemporaryFile: true,
          ),
        );
        expect(receipt.status, 'UNAVAILABLE');
        expect(receipt.accepted, isFalse);
        expect(provider.watchWalletLocalUpload.isBusy, isFalse);
        expect(
          provider.watchWalletLocalUpload.stage,
          WatchWalletLocalUploadStage.failed,
        );
        expect(await passFile.exists(), isFalse);
      },
    );
  });

  group('WalletAndApplePayScreen, AppStoreScreen & MyWatchSections Widgets', () {
    testWidgets(
      'WalletAndApplePayScreen renders passes, removal confirmation dialog, and offline/online Apple Pay readiness',
      tags: ['widget'],
      (tester) async {
        final removedIds = <String>[];
        var refreshReadinessCount = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchWalletState':
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchWalletLive': true,
                  'watchWallet': _walletMap(),
                };
              case 'getWatchReadinessState':
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchReadinessLive': true,
                  'watchReadiness': _readinessMap(connected: true),
                };
              case 'refreshWatchReadiness':
                refreshReadinessCount++;
                return {
                  'status': 'QUEUED',
                  'accepted': true,
                  'watchReadiness': _readinessMap(connected: true),
                };
              case 'removeWatchWalletPass':
                removedIds.add(args!['uniqueId'] as String);
                return {
                  'status': 'QUEUED',
                  'accepted': true,
                  'requestId': _reqId,
                };
              default:
                return {'status': 'OK', 'accepted': true};
            }
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true, 'appleAccount': true},
          'watchWalletSeq': 1,
          'watchWalletPair': _pairId,
          'watchWalletEpoch': _epoch,
          'watchWalletRevision': 3,
          'watchWalletObservedAt': 1735250000000,
          'watchWalletSyncPhase': 'SYNCED',
          'watchWalletReconciled': true,
          'watchWalletPassCount': 1,
          'watchReadinessSeq': 1,
          'watchReadinessPair': _pairId,
          'watchReadinessEpoch': _epoch,
          'watchReadinessRevision': 4,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessPasscodeKnown': true,
          'watchReadinessHasPasscodeSet': true,
          'watchReadinessProxyAck': true,
          'watchReadinessLastProbeAt': 1735250000500,
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: const WalletAndApplePayScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Wallet & Apple Pay'), findsOneWidget);
        expect(find.text('Example Air'), findsOneWidget);
        expect(find.text('Boarding Pass'), findsOneWidget);
        expect(find.text('NFC'), findsOneWidget);
        expect(find.text('Barcode'), findsOneWidget);

        // Tap Remove -> confirm dialog -> removeWatchWalletPass invoked!
        await tester.tap(
          find.byKey(const ValueKey('wallet_pass_remove_$_uniqueId')),
        );
        await tester.pumpAndSettle();
        expect(find.text('Remove Pass from Apple Watch?'), findsOneWidget);
        await tester.tap(
          find.descendant(
            of: find.byType(CupertinoAlertDialog),
            matching: find.text('Remove'),
          ),
        );
        await tester.pumpAndSettle();
        expect(removedIds, [_uniqueId]);

        // Scroll to Section 2 readiness & tap Check Readiness.
        final checkBtn = find.byKey(
          const ValueKey('wallet_check_readiness_row'),
        );
        await tester.ensureVisible(checkBtn);
        await tester.pumpAndSettle();
        await tester.tap(checkBtn);
        await tester.pumpAndSettle();
        expect(refreshReadinessCount, 1);
      },
    );

    testWidgets(
      'AppStoreScreen renders On-Watch App Store Readiness section even when Watch is offline',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': false,
                'watchReadiness': _readinessMap(connected: false),
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': false,
          'features': {'appLayout': true, 'watchWallet': true},
          'watchReadinessSeq': 1,
          'watchReadinessRevision': 1,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessLastProbeAt': 1735250000500,
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: const AppStoreScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('app_store_readiness_section')),
          findsOneWidget,
        );
        expect(find.text('On-Watch App Store Readiness'), findsOneWidget);
        expect(find.text('Reachable'), findsOneWidget);
        expect(
          find.byKey(const ValueKey('app_store_check_readiness_row')),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'MyWatchSettingsGroups displays Wallet & Apple Pay row when ONLY watchWallet is enabled in Group 2',
      tags: ['widget'],
      (tester) async {
        final pushed = <Type>[];
        final conn = WatchConnectionState.fromBridge({
          'features': {'watchWallet': true},
        });
        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: MyWatchSettingsGroups(
                  connection: conn,
                  updateBadge: false,
                  onPushScreen: (w) => pushed.add(w.runtimeType),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('my_watch_wallet_row')),
          findsOneWidget,
        );
        await tester.tap(find.byKey(const ValueKey('my_watch_wallet_row')));
        expect(pushed, [WalletAndApplePayScreen]);
      },
    );

    testWidgets(
      'WalletAndApplePayScreen deletes Android temp .pkpass on unmount during picker and guards concurrent picker double-tap',
      tags: ['widget'],
      (tester) async {
        final tempDir = Directory.systemTemp.createTempSync('wallet_unmount_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });
        final tempPass = File('${tempDir.path}/picked.pkpass');
        final bytes = Uint8List.fromList(
          List<int>.generate(512, (i) => i % 251),
        );
        tempPass.writeAsBytesSync(bytes);
        final digest = sha256.convert(bytes).toString();

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchWalletState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchWalletLive': true,
                'watchWallet': _walletMap(),
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': true,
                'watchReadiness': _readinessMap(connected: true),
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
        });

        var pickerCalls = 0;
        final completer = Completer<PickedWalletPassFile?>();
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: WalletAndApplePayScreen(
                pickPassFile: () {
                  pickerCalls++;
                  return completer.future;
                },
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // Double-tap while picker is open invokes picker only ONCE.
        final importRow = find.byKey(const ValueKey('wallet_import_pass_row'));
        await tester.tap(importRow);
        await tester.pump();
        await tester.tap(importRow);
        await tester.pump();
        expect(pickerCalls, 1);

        // Unmount screen BEFORE picker completes -> resolving temp file deletes it!
        await tester.pumpWidget(const SizedBox.shrink());
        await tester.pump();
        completer.complete(
          PickedWalletPassFile(
            path: tempPass.path,
            name: 'picked.pkpass',
            totalBytes: bytes.length,
            sha256: digest,
            isTemporaryFile: true,
          ),
        );
        await tester.pump();
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 50)),
        );
        expect(tempPass.existsSync(), isFalse);
      },
    );

    testWidgets(
      'WalletAndApplePayScreen localizes picker FormatException in ru locale without leaking raw English and recovers from unexpected import failure',
      tags: ['widget'],
      (tester) async {
        final tempDir = Directory.systemTemp.createTempSync('wallet_l10n_');
        addTearDown(() {
          if (tempDir.existsSync()) {
            tempDir.deleteSync(recursive: true);
          }
        });
        final passFile = File('${tempDir.path}/crash.pkpass');
        final bytes = Uint8List.fromList(List<int>.generate(256, (i) => i));
        passFile.writeAsBytesSync(bytes);
        final digest = sha256.convert(bytes).toString();

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchWalletState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchWalletLive': true,
                'watchWallet': _walletMap(),
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': true,
                'watchReadiness': _readinessMap(connected: true),
              };
            }
            if (method == 'beginWatchWalletPassUpload') {
              throw StateError('boom during import');
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.android,
        );
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'pairId': _pairId,
          'faceCollectionEpoch': _epoch,
          'features': {'watchWallet': true},
        });

        var step = 0;
        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              locale: const Locale('ru'),
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: WalletAndApplePayScreen(
                pickPassFile: () async {
                  step++;
                  if (step == 1) {
                    throw const FormatException('Wallet pass exceeds 8 MiB.');
                  }
                  if (step == 2) {
                    throw const FormatException(
                      'Selected Wallet pass is empty.',
                    );
                  }
                  if (step == 3) {
                    throw const FormatException('Raw English failure text');
                  }
                  return PickedWalletPassFile(
                    path: passFile.path,
                    name: 'crash.pkpass',
                    totalBytes: bytes.length,
                    sha256: digest,
                    isTemporaryFile: true,
                  );
                },
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final sRu = lookupAppLocalizations(const Locale('ru'));
        final importRow = find.byKey(const ValueKey('wallet_import_pass_row'));

        // 1) Oversized -> localized ru banner, no raw English message or raw error code.
        await tester.tap(importRow);
        await tester.pumpAndSettle();
        expect(find.text(sRu.walletPassFileTooLarge), findsOneWidget);
        expect(find.textContaining('OVERSIZED'), findsNothing);
        expect(find.text('Wallet pass exceeds 8 MiB.'), findsNothing);

        // 2) Empty -> localized ru banner.
        await tester.tap(importRow);
        await tester.pumpAndSettle();
        expect(find.text(sRu.walletPassFileEmpty), findsOneWidget);
        expect(find.textContaining('EMPTY_FILE'), findsNothing);
        expect(find.text('Selected Wallet pass is empty.'), findsNothing);

        // 3) Arbitrary FormatException -> localized invalid pass message, no raw English.
        await tester.tap(importRow);
        await tester.pumpAndSettle();
        expect(find.text(sRu.walletPassFileInvalid), findsOneWidget);
        expect(find.textContaining('INVALID_PKPASS'), findsNothing);
        expect(find.text('Raw English failure text'), findsNothing);

        // 4) Unexpected exception in importWalletPass resets busy latch and allows next tap!
        await tester.tap(importRow);
        await tester.pump();
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 50)),
        );
        await tester.pump();
        await tester.pump(Duration.zero);
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 50)),
        );
        await tester.pumpAndSettle();
        expect(provider.watchWalletLocalUpload.isBusy, isFalse);
        expect(find.text('Служба Wallet недоступна.'), findsOneWidget);
        expect(passFile.existsSync(), isFalse);
      },
    );

    testWidgets(
      'AppStoreScreen maps UNAVAILABLE readiness receipt to localized unavailable message and resets probing latch on error',
      tags: ['widget'],
      (tester) async {
        var call = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': false,
                'watchReadiness': _readinessMap(connected: false),
              };
            }
            if (method == 'refreshWatchReadiness') {
              call++;
              if (call == 1) {
                return {'status': 'UNAVAILABLE', 'accepted': false};
              }
              throw StateError('probe boom');
            }
            return {'status': 'OK', 'accepted': true};
          },
        );
        addTearDown(transport.close);

        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        addTearDown(bridge.dispose);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        addTearDown(provider.dispose);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': false,
          'features': {'appLayout': true, 'watchWallet': true},
          'watchReadinessSeq': 1,
          'watchReadinessRevision': 1,
          'watchReadinessObservedAt': 1735250000500,
          'watchReadinessLastProbeAt': 1735250000500,
        });

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchProvider>.value(
            value: provider,
            child: CupertinoApp(
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: const AppStoreScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final checkBtn = find.byKey(
          const ValueKey('app_store_check_readiness_row'),
        );
        await tester.ensureVisible(checkBtn);
        await tester.pumpAndSettle();

        final sEn = lookupAppLocalizations(const Locale('en'));

        // First tap: UNAVAILABLE -> domain-neutral watchReadinessCommandUnavailable, NOT watchReadinessCommandRejected(UNAVAILABLE) or Wallet text.
        await tester.tap(checkBtn);
        await tester.pumpAndSettle();
        expect(find.text(sEn.watchReadinessCommandUnavailable), findsOneWidget);
        expect(
          find.text(sEn.watchReadinessCommandRejected('UNAVAILABLE')),
          findsNothing,
        );
        expect(find.textContaining('Wallet'), findsNothing);

        // Second tap: unexpected error -> latch resets so button stays interactive (no spinner stuck).
        await tester.tap(checkBtn);
        await tester.pumpAndSettle();
        expect(find.text(sEn.watchReadinessCommandUnavailable), findsOneWidget);
        expect(find.byType(CupertinoActivityIndicator), findsNothing);
      },
    );
  });
}

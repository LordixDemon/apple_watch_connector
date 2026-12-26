import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_app_install.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/installed_apps_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/provisioning_profiles_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_app_installer_screen.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/services/watch_face_files.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';
import '../support/test_app.dart';

const _pair = '11111111-1111-4111-8111-111111111111';
const _pairB = '55555555-5555-4555-8555-555555555555';
const _epoch = '22222222-2222-4222-8222-222222222222';
const _epochB = '66666666-6666-4666-8666-666666666666';
const _installId = '33333333-3333-4333-8333-333333333333';
const _installId2 = '99999999-9999-4999-8999-999999999999';
const _uploadId = '44444444-4444-4444-8444-444444444444';
const _reqId = '77777777-7777-4777-8777-777777777777';
const _profileUuid = '88888888-8888-4888-8888-888888888888';

Map<String, dynamic> _sampleInstallJson({
  String pair = _pair,
  String epoch = _epoch,
  int revision = 3,
  int observedAt = 1766700000000,
  String installId = _installId,
  String state = 'STAGE2_TRANSFERRING',
  double progress = 0.5,
  int bytesSent = 50000,
  int totalBytes = 100000,
  String? bundleId = 'com.example.watchapp',
  String? displayName = 'Example Watch',
  String? shortVersion = '1.2.3',
  String profileUdidStatus = 'MATCHED',
  Object? errorCode,
  String? errorDomain,
  int? misErrorCode,
  String? errorMessage,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': observedAt,
  'installId': installId,
  'bundleId': ?bundleId,
  'displayName': ?displayName,
  'shortVersion': ?shortVersion,
  'state': state,
  'progress': progress,
  'bytesSent': bytesSent,
  'totalBytes': totalBytes,
  'profileUdidStatus': profileUdidStatus,
  'errorCode': ?errorCode,
  'errorDomain': ?errorDomain,
  'misErrorCode': ?misErrorCode,
  'errorMessage': ?errorMessage,
};

Map<String, dynamic> _sampleProfilesJson({
  String pair = _pair,
  String epoch = _epoch,
  int revision = 2,
  int observedAt = 1766700001000,
  bool canManage = true,
  List<Map<String, dynamic>>? profiles,
  Map<String, dynamic>? lastError,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': observedAt,
  'canManage': canManage,
  'profiles':
      profiles ??
      [
        {
          'uuid': _profileUuid,
          'name': 'Watch Dev Profile',
          'teamName': 'Example Corp',
          'teamId': 'ABCDE12345',
          'appId': 'ABCDE12345.com.example.watchapp',
          'expirationEpochMs': 1800000000000,
          'expired': false,
          'provisionsAllDevices': false,
        },
      ],
  'lastError': ?lastError,
};

Map<String, dynamic> _connectedPayload({
  String pair = _pair,
  String epoch = _epoch,
  bool connected = true,
  bool hasPair = true,
  bool appInstaller = true,
  bool appManagement = true,
  int? installRev,
  String? installState,
  double? installProgress,
  int? profilesRev,
  int? profilesCount,
}) => {
  'bridgeAvailable': true,
  'identityKnown': true,
  'hasPair': hasPair,
  'operationalEligible': hasPair,
  'activationConfirmed': hasPair,
  'connected': connected,
  'pairId': pair,
  'faceCollectionPair': pair,
  'faceCollectionEpoch': epoch,
  'features': {
    'appInstaller': appInstaller,
    'appManagement': appManagement,
  },
  if (installRev != null) ...{
    'watchAppInstallPair': pair,
    'watchAppInstallEpoch': epoch,
    'watchAppInstallRevision': installRev,
    'watchAppInstallObservedAt': 1766700000000,
    'watchAppInstallState': installState ?? 'STAGE2_TRANSFERRING',
    'watchAppInstallProgress': installProgress ?? 0.5,
    'watchAppInstallBundleId': 'com.example.watchapp',
    'watchAppInstallInstallId': _installId,
  },
  if (profilesRev != null) ...{
    'watchProfilesPair': pair,
    'watchProfilesEpoch': epoch,
    'watchProfilesRevision': profilesRev,
    'watchProfilesObservedAt': 1766700001000,
    'watchProfilesCount': profilesCount ?? 1,
  },
};

final class _FakeWatchFaceFiles extends WatchFaceFiles {
  PickedWatchAppPackage? nextPackage;
  PickedProvisioningProfile? nextProfile;
  Future<PickedWatchAppPackage?> Function()? onPickWatchApp;
  Future<PickedProvisioningProfile?> Function()? onPickProfile;
  Object? nextError;

  @override
  Future<PickedWatchAppPackage?> pickWatchAppPackage() async {
    if (onPickWatchApp != null) return onPickWatchApp!();
    if (nextError != null) throw nextError!;
    return nextPackage;
  }

  @override
  Future<PickedProvisioningProfile?> pickProvisioningProfile() async {
    if (onPickProfile != null) return onPickProfile!();
    if (nextError != null) throw nextError!;
    return nextProfile;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
  });

  group('Phase M4 models and WatchFeatures', () {
    test('WatchAppInstallState and WatchProfilesSnapshot validate strictly', () {
      final install = WatchAppInstallState.fromBridgeResponse({
        'status': 'OK',
        'watchAppInstallJson': jsonEncode(
          _sampleInstallJson(
            state: 'FAILED',
            errorCode: 17,
            errorDomain: 'ACXErrorDomain',
            misErrorCode: -402620395,
            errorMessage: 'Code signature verification failed',
          ),
        ),
        'watchAppInstallLive': true,
      });
      expect(install, isNotNull);
      expect(install!.phase, WatchAppInstallPhase.failed);
      expect(install.errorCode, '17');
      expect(install.misErrorCode, -402620395);
      expect(install.profileUdidStatus, WatchAppProfileUdidStatus.matched);

      // Equality & hashCode consistency.
      final installCopy = WatchAppInstallState.fromJsonMap(
        _sampleInstallJson(
          state: 'FAILED',
          errorCode: '17',
          errorDomain: 'ACXErrorDomain',
          misErrorCode: -402620395,
          errorMessage: 'Code signature verification failed',
        ),
        live: true,
      );
      expect(install, equals(installCopy));
      expect(install.hashCode, equals(installCopy.hashCode));

      // Out-of-range progress and invalid state fail closed.
      expect(
        WatchAppInstallState.fromJsonMap(
          _sampleInstallJson(progress: 1.5),
          live: true,
        ),
        isNull,
      );
      expect(
        WatchAppInstallState.fromJsonMap(
          _sampleInstallJson(state: 'INVALID'),
          live: true,
        ),
        isNull,
      );

      // Profiles snapshot rejects sensitive keys (certs / UDID lists) fail-closed.
      final validProfiles = WatchProfilesSnapshot.fromBridgeResponse({
        'status': 'OK',
        'watchProfilesJson': jsonEncode(
          _sampleProfilesJson(
            lastError: {
              'action': 'install',
              'code': 17,
              'misErrorCode': -402620395,
            },
          ),
        ),
        'watchProfilesLive': true,
      });
      expect(validProfiles, isNotNull);
      expect(validProfiles!.canManage, isTrue);
      expect(validProfiles.profiles.single.uuid, _profileUuid);
      expect(validProfiles.lastError?.action, 'install');
      expect(validProfiles.asOfflineReadOnly().canManage, isFalse);

      for (final forbiddenKey in ['DeveloperCertificates', 'ProvisionedDevices', 'rawBytes']) {
        final leaky = _sampleProfilesJson();
        (leaky['profiles'] as List<Map<String, dynamic>>)[0][forbiddenKey] = 'secret';
        expect(WatchProfilesSnapshot.fromJsonMap(leaky, live: true), isNull);
      }

      // Disconnected metadata fails closed.
      expect(
        WatchAppInstallMetadata.fromBridge({
          'connected': false,
          'watchAppInstallRevision': 3,
          'watchAppInstallObservedAt': 1766700000000,
        }).observed,
        isFalse,
      );
      expect(
        WatchProfilesMetadata.fromBridge({
          'connected': false,
          'watchProfilesRevision': 2,
          'watchProfilesObservedAt': 1766700001000,
        }).observed,
        isFalse,
      );
    });

    test('misErrorCode accepts both signed int32 and unsigned uint32 Apple libmis codes and rejects out-of-range', () {
      for (final validMis in const [-402620395, 3892346901, -2147483648, 4294967295]) {
        final install = WatchAppInstallState.fromJsonMap(
          _sampleInstallJson(state: 'FAILED', errorCode: 17, misErrorCode: validMis),
          live: true,
        );
        expect(install, isNotNull, reason: 'install should accept misErrorCode=$validMis');
        expect(install!.misErrorCode, validMis);

        final profiles = WatchProfilesSnapshot.fromJsonMap(
          _sampleProfilesJson(
            lastError: {
              'action': 'install',
              'code': 17,
              'misErrorCode': validMis,
            },
          ),
          live: true,
        );
        expect(profiles, isNotNull, reason: 'profiles should accept misErrorCode=$validMis');
        expect(profiles!.lastError?.misErrorCode, validMis);
      }

      for (final invalidMis in const [-2147483649, 4294967296]) {
        expect(
          WatchAppInstallState.fromJsonMap(
            _sampleInstallJson(state: 'FAILED', errorCode: 17, misErrorCode: invalidMis),
            live: true,
          ),
          isNull,
          reason: 'install must reject misErrorCode=$invalidMis',
        );
        expect(
          WatchProfilesSnapshot.fromJsonMap(
            _sampleProfilesJson(
              lastError: {
                'action': 'install',
                'code': 17,
                'misErrorCode': invalidMis,
              },
            ),
            live: true,
          ),
          isNull,
          reason: 'profiles must reject misErrorCode=$invalidMis',
        );
      }
    });

    test('WatchFeatures maps all 11 M4 methods to appInstaller', () {
      final features = WatchFeatures.fromMap({'appInstaller': true});
      expect(features.appInstaller, isTrue);
      final missing = WatchFeatures.fromMap({'appManagement': true});
      expect(missing.appInstaller, isFalse);

      for (final method in const [
        'beginWatchAppUpload',
        'appendWatchAppUpload',
        'finishWatchAppUpload',
        'cancelWatchAppUpload',
        'installWatchAppFromPath',
        'cancelWatchAppInstall',
        'getWatchAppInstallState',
        'getWatchProfiles',
        'refreshWatchProfiles',
        'installWatchProfile',
        'removeWatchProfile',
      ]) {
        expect(WatchFeatures.featureForCommand(method), 'appInstaller');
        expect(features.supportsCommand(method), isTrue);
        expect(missing.supportsCommand(method), isFalse);
      }
    });
  });

  group('RustBridgeTransport M4 Base64 encoding and caching', () {
    test('projects M4 metadata, caches getters, and Base64-encodes binary payloads', () async {
      var installGetCalls = 0;
      var profilesGetCalls = 0;
      Map<String, dynamic>? capturedAppend;
      Map<String, dynamic>? capturedProfile;

      final api = FakeCoreApi(
        initialState: {
          'apiVersion': 1,
          'epoch': 1,
          'phase': 'OPERATIONAL',
          'adapterState': 'POWERED_ON',
          'pairId': _pair,
          'operationalEligible': true,
          'activationConfirmed': true,
          'watchReady': true,
          'faceEpoch': _epoch,
          'watchAppInstallSeq': 1,
          'watchAppInstallPair': _pair,
          'watchAppInstallEpoch': _epoch,
          'watchAppInstallRevision': 3,
          'watchAppInstallObservedAt': 1766700000000,
          'watchAppInstallState': 'STAGE2_TRANSFERRING',
          'watchAppInstallProgress': 0.5,
          'watchAppInstallBundleId': 'com.example.watchapp',
          'watchAppInstallInstallId': _installId,
          'watchProfilesSeq': 1,
          'watchProfilesPair': _pair,
          'watchProfilesEpoch': _epoch,
          'watchProfilesRevision': 2,
          'watchProfilesObservedAt': 1766700001000,
          'watchProfilesCount': 1,
          'capabilities': {
            'platform': 'linux',
            'pairing': true,
            'operationalIds': true,
            'features': {'appInstaller': true},
          },
        },
        onCommand: (req) {
          switch (req['method']) {
            case 'getWatchAppInstallState':
              installGetCalls++;
              return {
                'status': 'OK',
                'watchAppInstall': _sampleInstallJson(),
                'watchAppInstallLive': true,
                'watchAppInstallSeq': 1,
              };
            case 'getWatchProfiles':
              profilesGetCalls++;
              return {
                'status': 'OK',
                'watchProfiles': _sampleProfilesJson(),
                'watchProfilesLive': true,
                'watchProfilesSeq': 1,
              };
            case 'appendWatchAppUpload':
              capturedAppend = Map<String, dynamic>.from(req);
              return {'status': 'UPLOADING', 'byteOffset': 4, 'totalBytes': 4};
            case 'installWatchProfile':
              capturedProfile = Map<String, dynamic>.from(req);
              return {'status': 'QUEUED', 'requestId': _reqId};
          }
          return null;
        },
      );

      final transport = RustBridgeTransport(api, pollInterval: null);
      addTearDown(transport.dispose);
      final events = <Map<String, dynamic>>[];
      final sub = transport.events.listen((e) {
        if (e is Map && e['type'] == 'connection') {
          events.add(Map<String, dynamic>.from(e['data'] as Map));
        }
      });
      addTearDown(sub.cancel);
      await Future<void>.delayed(Duration.zero);

      expect(events.last['watchAppInstallState'], 'STAGE2_TRANSFERRING');
      expect(events.last['watchProfilesCount'], 1);

      // Cached getters hit core once per seq.
      await transport.invoke('getWatchAppInstallState');
      await transport.invoke('getWatchAppInstallState');
      expect(installGetCalls, 1);

      await transport.invoke('getWatchProfiles');
      await transport.invoke('getWatchProfiles');
      expect(profilesGetCalls, 1);

      // Uint8List chunk & profileBytes are Base64-encoded for Rust FFI.
      final chunkBytes = Uint8List.fromList([1, 2, 3, 4]);
      final appendResp = await transport.invoke('appendWatchAppUpload', {
        'pairId': _pair,
        'epoch': _epoch,
        'uploadId': _uploadId,
        'byteOffset': 0,
        'chunk': chunkBytes,
      });
      expect(appendResp['status'], 'UPLOADING');
      expect(capturedAppend?['chunk'], base64Encode(chunkBytes));

      final profBytes = Uint8List.fromList(utf8.encode('<plist/>'));
      final profSha = sha256.convert(profBytes).toString();
      final profResp = await transport.invoke('installWatchProfile', {
        'pairId': _pair,
        'epoch': _epoch,
        'profileBytes': profBytes,
        'sha256': profSha,
      });
      expect(profResp['status'], 'QUEUED');
      expect(capturedProfile?['profileBytes'], base64Encode(profBytes));
    });
  });

  group('WatchProvider M4 upload & lifecycle flows', () {
    test('Android path streams 64 KiB chunks, populates preflight, and deletes temp file in finally', () async {
      final tempDir = await Directory.systemTemp.createTemp('watch-m4-android-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final payload = Uint8List.fromList(List<int>.generate(140000, (i) => i % 251));
      final digest = sha256.convert(payload).toString();
      final tempFile = File('${tempDir.path}/picked.ipa.tmp');
      await tempFile.writeAsBytes(payload, flush: true);

      final receivedBytes = BytesBuilder();
      final chunkSizes = <int>[];
      final offsets = <int>[];
      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          switch (method) {
            case 'beginWatchAppUpload':
              expect(args?['totalBytes'], payload.length);
              expect(args?['sha256'], digest);
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': 0,
                'totalBytes': payload.length,
              };
            case 'appendWatchAppUpload':
              final chunk = args?['chunk'] as Uint8List;
              final byteOffset = args?['byteOffset'] as int;
              chunkSizes.add(chunk.length);
              offsets.add(byteOffset);
              receivedBytes.add(chunk);
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': byteOffset + chunk.length,
                'totalBytes': payload.length,
              };
            case 'finishWatchAppUpload':
              expect(args?['sha256'], digest);
              return {
                'status': 'QUEUED',
                'requestId': _reqId,
                'uploadId': _uploadId,
                'bundleId': 'com.example.watchapp',
                'displayName': 'Example Watch',
                'shortVersion': '2.0',
                'profileUdidStatus': 'MATCHED',
              };
            case 'getWatchAppInstallState':
              return {'status': 'OK', 'watchAppInstallLive': false};
          }
          return {'status': 'OK'};
        },
      );

      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.android,
      );
      final provider = WatchProvider(
        storage: SettingsStorage(prefs),
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(_connectedPayload());
      await Future<void>.delayed(Duration.zero);

      final receipt = await provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: tempFile.path,
          name: 'Example.ipa',
          totalBytes: payload.length,
          sha256: digest,
          isTemporaryFile: true,
        ),
      );
      expect(receipt.status, 'QUEUED');
      expect(chunkSizes, [65536, 65536, 140000 - 131072]);
      expect(offsets, [0, 65536, 131072]);
      expect(receivedBytes.toBytes(), payload);
      expect(provider.watchAppLocalUpload.bundleId, 'com.example.watchapp');
      expect(
        provider.watchAppLocalUpload.profileUdidStatus,
        WatchAppProfileUdidStatus.matched,
      );
      // Android temporary cache file MUST be deleted in finally!
      expect(await tempFile.exists(), isFalse);
    });

    test('Desktop uses installWatchAppFromPath fast-path <= 4 MiB and chunks > 4 MiB', () async {
      final tempDir = await Directory.systemTemp.createTemp('watch-m4-desktop-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final smallFile = File('${tempDir.path}/small.ipa');
      await smallFile.writeAsBytes(Uint8List.fromList([1, 2, 3, 4, 5]), flush: true);

      final largeLen = WatchProvider.desktopFastPathMaxBytes + 4096;
      final largeFile = File('${tempDir.path}/large.ipa');
      await largeFile.writeAsBytes(Uint8List(largeLen), flush: true);

      final methodsCalled = <String>[];
      var appendCount = 0;
      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          methodsCalled.add(method);
          switch (method) {
            case 'installWatchAppFromPath':
              return {'status': 'QUEUED', 'requestId': _reqId, 'uploadId': _uploadId};
            case 'beginWatchAppUpload':
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': 0,
                'totalBytes': args?['totalBytes'],
              };
            case 'appendWatchAppUpload':
              appendCount++;
              final chunk = args?['chunk'] as Uint8List;
              final offset = args?['byteOffset'] as int;
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': offset + chunk.length,
                'totalBytes': largeLen,
              };
            case 'finishWatchAppUpload':
              return {'status': 'QUEUED', 'requestId': _reqId, 'uploadId': _uploadId};
            case 'getWatchAppInstallState':
              return {'status': 'OK', 'watchAppInstallLive': false};
          }
          return {'status': 'OK'};
        },
      );

      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.desktop,
      );
      final provider = WatchProvider(
        storage: SettingsStorage(prefs),
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(_connectedPayload());
      await Future<void>.delayed(Duration.zero);

      // <= 4 MiB uses fast path and preserves user's local file.
      final smallRes = await provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: smallFile.path,
          name: 'small.ipa',
          totalBytes: 5,
          isTemporaryFile: false,
        ),
      );
      expect(smallRes.status, 'QUEUED');
      expect(methodsCalled, contains('installWatchAppFromPath'));
      expect(await smallFile.exists(), isTrue);

      // Pair swap clears state cleanly before second test.
      transport.publishConnection(_connectedPayload(pair: _pairB, epoch: _epochB));
      await Future<void>.delayed(Duration.zero);
      methodsCalled.clear();

      // > 4 MiB uses chunked streaming + incremental SHA-256 without installWatchAppFromPath.
      final largeRes = await provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: largeFile.path,
          name: 'large.ipa',
          totalBytes: largeLen,
          isTemporaryFile: false,
        ),
      );
      expect(largeRes.status, 'QUEUED');
      expect(methodsCalled, isNot(contains('installWatchAppFromPath')));
      expect(methodsCalled, contains('beginWatchAppUpload'));
      expect(methodsCalled, contains('finishWatchAppUpload'));
      expect(appendCount, (largeLen / 65536).ceil());
      expect(await largeFile.exists(), isTrue);
    });

    test('Cancel during finishWatchAppUpload does not overwrite to queued and forwards cancelWatchAppInstall', () async {
      final tempDir = await Directory.systemTemp.createTemp('watch-m4-cancel-finish-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final payload = Uint8List.fromList([10, 20, 30, 40]);
      final digest = sha256.convert(payload).toString();
      final tempFile = File('${tempDir.path}/app.ipa.tmp');
      await tempFile.writeAsBytes(payload, flush: true);

      final finishEntered = Completer<void>();
      final finishResult = Completer<Map<String, dynamic>>();
      final cancelledUploadIds = <String>[];
      final cancelledInstallCalls = <Map<String, dynamic>>[];

      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          switch (method) {
            case 'beginWatchAppUpload':
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': 0,
                'totalBytes': payload.length,
              };
            case 'appendWatchAppUpload':
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': payload.length,
                'totalBytes': payload.length,
              };
            case 'finishWatchAppUpload':
              finishEntered.complete();
              return finishResult.future;
            case 'cancelWatchAppUpload':
              cancelledUploadIds.add(args?['uploadId'] as String);
              return {'status': 'CANCELLED'};
            case 'cancelWatchAppInstall':
              cancelledInstallCalls.add(Map<String, dynamic>.from(args ?? {}));
              return {'status': 'QUEUED', 'requestId': _reqId};
          }
          return {'status': 'OK'};
        },
      );

      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.android,
      );
      final provider = WatchProvider(
        storage: SettingsStorage(prefs),
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(_connectedPayload());
      await Future<void>.delayed(Duration.zero);

      final installFuture = provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: tempFile.path,
          name: 'App.ipa',
          totalBytes: payload.length,
          sha256: digest,
          isTemporaryFile: true,
        ),
      );
      await finishEntered.future;
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.finalizing);

      final cancelRes = await provider.cancelWatchAppInstall();
      expect(cancelRes.status, 'CANCELLED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.cancelled);
      expect(cancelledUploadIds, [_uploadId]);

      // Backend returns QUEUED late after user cancelled.
      finishResult.complete({
        'status': 'QUEUED',
        'requestId': _reqId,
        'uploadId': _uploadId,
        'bundleId': 'com.example.watchapp',
      });
      final installRes = await installFuture;
      await Future<void>.delayed(Duration.zero);

      expect(installRes.status, 'CANCELLED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.cancelled);
      expect(cancelledInstallCalls.length, 1);
      expect(cancelledInstallCalls.single['pairId'], _pair);
      expect(cancelledInstallCalls.single['epoch'], _epoch);
      expect(await tempFile.exists(), isFalse);
    });

    test('Cancel during installWatchAppFromPath preserves cancelled state and forwards cancelWatchAppInstall on late QUEUED', () async {
      final tempDir = await Directory.systemTemp.createTemp('watch-m4-cancel-path-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final ipaFile = File('${tempDir.path}/small.ipa');
      await ipaFile.writeAsBytes(Uint8List.fromList([1, 2, 3, 4]), flush: true);

      final pathEntered = Completer<void>();
      final pathResult = Completer<Map<String, dynamic>>();
      final cancelledInstallCalls = <Map<String, dynamic>>[];

      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          switch (method) {
            case 'installWatchAppFromPath':
              pathEntered.complete();
              return pathResult.future;
            case 'cancelWatchAppInstall':
              cancelledInstallCalls.add(Map<String, dynamic>.from(args ?? {}));
              return {'status': 'QUEUED', 'requestId': _reqId};
          }
          return {'status': 'OK'};
        },
      );

      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.desktop,
      );
      final provider = WatchProvider(
        storage: SettingsStorage(prefs),
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(_connectedPayload());
      await Future<void>.delayed(Duration.zero);

      final installFuture = provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: ipaFile.path,
          name: 'small.ipa',
          totalBytes: 4,
          isTemporaryFile: false,
        ),
      );
      await pathEntered.future;
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.preparing);

      final cancelRes = await provider.cancelWatchAppInstall();
      expect(cancelRes.status, 'CANCELLED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.cancelled);

      pathResult.complete({
        'status': 'QUEUED',
        'requestId': _reqId,
        'uploadId': _uploadId,
      });
      final installRes = await installFuture;
      await Future<void>.delayed(Duration.zero);

      expect(installRes.status, 'CANCELLED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.cancelled);
      expect(cancelledInstallCalls.length, 1);
      expect(cancelledInstallCalls.single['pairId'], _pair);
      expect(cancelledInstallCalls.single['epoch'], _epoch);
    });

    test('Second install after COMPLETED or FAILED does not get shadowed by stale terminal snapshot', () async {
      final tempDir = await Directory.systemTemp.createTemp('watch-m4-second-install-');
      addTearDown(() async {
        if (await tempDir.exists()) await tempDir.delete(recursive: true);
      });
      final payload = Uint8List.fromList([7, 8, 9, 10]);
      final digest = sha256.convert(payload).toString();
      final ipaFile = File('${tempDir.path}/second.ipa');
      await ipaFile.writeAsBytes(payload, flush: true);

      var currentBridgeInstall = _sampleInstallJson(
        revision: 5,
        installId: _installId,
        state: 'COMPLETED',
        progress: 1.0,
        bytesSent: 100000,
        totalBytes: 100000,
        bundleId: 'com.example.first',
        displayName: 'First App',
      );

      final transport = FakeBridgeTransport(
        onInvoke: (method, args) async {
          switch (method) {
            case 'getWatchAppInstallState':
              return {
                'status': 'OK',
                'watchAppInstallJson': jsonEncode(currentBridgeInstall),
                'watchAppInstallLive': true,
              };
            case 'beginWatchAppUpload':
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': 0,
                'totalBytes': payload.length,
              };
            case 'appendWatchAppUpload':
              return {
                'status': 'UPLOADING',
                'uploadId': _uploadId,
                'byteOffset': payload.length,
                'totalBytes': payload.length,
              };
            case 'finishWatchAppUpload':
              return {
                'status': 'QUEUED',
                'requestId': _reqId,
                'uploadId': _uploadId,
                'bundleId': 'com.example.second',
                'displayName': 'Second App',
                'shortVersion': '2.0.0',
                'profileUdidStatus': 'MATCHED',
              };
          }
          return {'status': 'OK'};
        },
      );

      final prefs = await SharedPreferences.getInstance();
      final bridge = WatchBridgeService(
        transport: transport,
        platform: CompanionPlatform.android,
      );
      final provider = WatchProvider(
        storage: SettingsStorage(prefs),
        bridge: bridge,
        apiService: NoNetworkWatchFaceApi(),
      );
      addTearDown(() async {
        provider.dispose();
        bridge.dispose();
        await transport.close();
      });

      transport.publishConnection(
        _connectedPayload(installRev: 5, installState: 'COMPLETED', installProgress: 1.0),
      );
      await Future<void>.delayed(Duration.zero);
      await provider.getWatchAppInstallState(force: true);
      expect(provider.watchAppInstallState?.phase, WatchAppInstallPhase.completed);
      expect(provider.watchAppInstallState?.displayName, 'First App');

      // Start Install #2 while bridge still returns Install #1's stale COMPLETED snapshot (rev 5).
      final res2 = await provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: ipaFile.path,
          name: 'Second.ipa',
          totalBytes: payload.length,
          sha256: digest,
          isTemporaryFile: false,
        ),
      );
      await Future<void>.delayed(Duration.zero);

      expect(res2.status, 'QUEUED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.queued);
      expect(provider.watchAppLocalUpload.displayName, 'Second App');
      expect(provider.watchAppLocalUpload.bundleId, 'com.example.second');
      // Stale Install #1 snapshot must NOT shadow Install #2!
      expect(provider.watchAppInstallState, isNull);

      // Even an explicit force refresh while bridge is still on stale rev 5 must keep queued!
      await provider.getWatchAppInstallState(force: true);
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.queued);
      expect(provider.watchAppInstallState, isNull);

      // Once :protocol-runtime emits Install #2's OPENING_CHANNEL (rev 6, new installId),
      // queued transitions cleanly to live Install #2.
      currentBridgeInstall = _sampleInstallJson(
        revision: 6,
        installId: _installId2,
        state: 'OPENING_CHANNEL',
        progress: 0.0,
        bytesSent: 0,
        totalBytes: payload.length,
        bundleId: 'com.example.second',
        displayName: 'Second App',
        shortVersion: '2.0.0',
      );
      transport.publishConnection(
        _connectedPayload(installRev: 6, installState: 'OPENING_CHANNEL', installProgress: 0.0),
      );
      await Future<void>.delayed(Duration.zero);
      await Future<void>.delayed(Duration.zero);

      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.idle);
      expect(provider.watchAppInstallState?.phase, WatchAppInstallPhase.openingChannel);
      expect(provider.watchAppInstallState?.installId, _installId2);

      // Repeat with FAILED terminal state -> Install #3 keeps queued state until newer snapshot arrives.
      currentBridgeInstall = _sampleInstallJson(
        revision: 7,
        installId: _installId2,
        state: 'FAILED',
        progress: 0.0,
        errorCode: 17,
        misErrorCode: 3892346901,
        errorMessage: 'Signing failed',
      );
      await provider.getWatchAppInstallState(force: true);
      expect(provider.watchAppInstallState?.phase, WatchAppInstallPhase.failed);

      final res3 = await provider.installWatchAppPackage(
        PickedWatchAppPackage(
          path: ipaFile.path,
          name: 'Third.ipa',
          totalBytes: payload.length,
          sha256: digest,
          isTemporaryFile: false,
        ),
      );
      await Future<void>.delayed(Duration.zero);
      expect(res3.status, 'QUEUED');
      expect(provider.watchAppLocalUpload.stage, WatchAppLocalUploadStage.queued);
      expect(provider.watchAppInstallState, isNull);
    });
  });

  group('Phase M4 UI screens and localization', () {
    testWidgets(
      'WatchAppInstallerScreen displays live progress, preflight summary, and cancel action',
      tags: ['widget'],
      (tester) async {
        final fakeFiles = _FakeWatchFaceFiles();
        var cancelCalled = false;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppInstallState') {
              return {
                'status': 'OK',
                'watchAppInstallJson': jsonEncode(
                  _sampleInstallJson(
                    state: 'STAGE2_TRANSFERRING',
                    progress: 0.64,
                    bytesSent: 64000,
                    totalBytes: 100000,
                  ),
                ),
                'watchAppInstallLive': true,
              };
            }
            if (method == 'cancelWatchAppInstall') {
              cancelCalled = true;
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          WatchAppInstallerScreen(files: fakeFiles),
          transport: transport,
          initialConnection: _connectedPayload(
            installRev: 3,
            installState: 'STAGE2_TRANSFERRING',
            installProgress: 0.64,
          ),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        expect(find.text('Install Watch App (.ipa)'), findsOneWidget);
        expect(find.text('Transferring app to Apple Watch…'), findsOneWidget);
        expect(find.text('64%'), findsOneWidget);
        expect(find.text('Example Watch'), findsOneWidget);
        expect(find.text('Watch UDID Matched'), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('watch_app_installer_cancel_button')));
        await tester.pump();
        expect(cancelCalled, isTrue);
      },
    );

    testWidgets(
      'ProvisioningProfilesScreen lists profiles, installs, and confirms removal',
      tags: ['widget'],
      (tester) async {
        final fakeFiles = _FakeWatchFaceFiles();
        final sampleProfBytes = Uint8List.fromList(utf8.encode('<plist/>'));
        fakeFiles.nextProfile = PickedProvisioningProfile(
          bytes: sampleProfBytes,
          name: 'dev.mobileprovision',
          sha256: sha256.convert(sampleProfBytes).toString(),
        );
        var installedCalled = false;
        String? removedUuid;

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchProfiles') {
              return {
                'status': 'OK',
                'watchProfilesJson': jsonEncode(_sampleProfilesJson()),
                'watchProfilesLive': true,
              };
            }
            if (method == 'installWatchProfile') {
              installedCalled = true;
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            if (method == 'removeWatchProfile') {
              removedUuid = args?['profileUuid'] as String?;
              return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          ProvisioningProfilesScreen(files: fakeFiles),
          transport: transport,
          initialConnection: _connectedPayload(profilesRev: 2, profilesCount: 1),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        expect(find.text('Provisioning Profiles'), findsOneWidget);
        expect(find.text('Watch Dev Profile'), findsOneWidget);

        // Tap Remove -> CupertinoAlertDialog confirmation -> Remove.
        await tester.tap(find.byKey(const ValueKey('watch_profile_remove_$_profileUuid')));
        await tester.pumpAndSettle();
        expect(find.text('Remove Provisioning Profile?'), findsOneWidget);
        await tester.tap(
          find.descendant(
            of: find.byType(CupertinoAlertDialog),
            matching: find.text('Remove'),
          ),
        );
        await tester.pump();
        expect(removedUuid, _profileUuid);

        // Complete pending op, then tap Install .mobileprovision.
        transport.publishOperation({
          'requestId': _reqId,
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        await tester.tap(find.byKey(const ValueKey('watch_profiles_install_button')));
        await tester.pump();
        expect(installedCalled, isTrue);
        // Picked provisioning profile bytes must be zeroed in finally!
        expect(sampleProfBytes.every((b) => b == 0), isTrue);
      },
    );

    testWidgets(
      'WatchAppInstallerScreen treats queued as active during Install #2',
      tags: ['widget'],
      (tester) async {
        final tempDir = Directory.systemTemp.createTempSync('watch-m4-screen-');
        addTearDown(() {
          if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
        });
        final ipa2 = File('${tempDir.path}/app2.ipa');
        final bytes2 = Uint8List.fromList([5, 6, 7, 8]);
        ipa2.writeAsBytesSync(bytes2, flush: true);

        final fakeFiles = _FakeWatchFaceFiles()
          ..nextPackage = PickedWatchAppPackage(
            path: ipa2.path,
            name: 'App2.ipa',
            totalBytes: bytes2.length,
            sha256: sha256.convert(bytes2).toString(),
            isTemporaryFile: false,
          );
        var cancelCalled = false;
        final finishDone = Completer<void>();

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchAppInstallState':
                return {
                  'status': 'OK',
                  'watchAppInstallJson': jsonEncode(
                    _sampleInstallJson(
                      revision: 5,
                      installId: _installId,
                      state: 'COMPLETED',
                      progress: 1.0,
                      bundleId: 'com.example.old',
                      displayName: 'Old App',
                    ),
                  ),
                  'watchAppInstallLive': true,
                };
              case 'beginWatchAppUpload':
                return {
                  'status': 'UPLOADING',
                  'uploadId': _uploadId,
                  'byteOffset': 0,
                  'totalBytes': bytes2.length,
                };
              case 'appendWatchAppUpload':
                return {
                  'status': 'UPLOADING',
                  'uploadId': _uploadId,
                  'byteOffset': bytes2.length,
                  'totalBytes': bytes2.length,
                };
              case 'finishWatchAppUpload':
                if (!finishDone.isCompleted) finishDone.complete();
                return {
                  'status': 'QUEUED',
                  'requestId': _reqId,
                  'uploadId': _uploadId,
                  'bundleId': 'com.example.newapp',
                  'displayName': 'New App',
                  'shortVersion': '3.0',
                  'profileUdidStatus': 'MATCHED',
                };
              case 'cancelWatchAppInstall':
                cancelCalled = true;
                return {'status': 'QUEUED', 'requestId': _reqId};
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          WatchAppInstallerScreen(files: fakeFiles),
          transport: transport,
          initialConnection: _connectedPayload(
            installRev: 5,
            installState: 'COMPLETED',
            installProgress: 1.0,
          ),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        expect(find.text('Installed on Apple Watch.'), findsOneWidget);
        expect(find.text('Old App'), findsOneWidget);

        // Tap Pick to start Install #2 (real dart:io file reads alternate with FakeAsync timers).
        await tester.tap(find.byKey(const ValueKey('watch_app_installer_pick_button')));
        await tester.pump();
        for (var i = 0; i < 30 && !finishDone.isCompleted; i++) {
          await tester.runAsync(() => Future<void>.delayed(const Duration(milliseconds: 5)));
          await tester.pump(const Duration(milliseconds: 5));
        }
        expect(finishDone.isCompleted, isTrue);
        await tester.pump(const Duration(milliseconds: 20));

        // Queued state is active: shows queued label + Install #2 summary, disables pick, enables cancel!
        expect(find.text('Queued for Apple Watch…'), findsOneWidget);
        expect(find.text('Installed on Apple Watch.'), findsNothing);
        expect(find.text('Old App'), findsNothing);
        expect(find.text('New App'), findsOneWidget);
        expect(find.text('com.example.newapp'), findsOneWidget);
        final pickTile = tester.widget<IosListTile>(
          find.byKey(const ValueKey('watch_app_installer_pick_button')),
        );
        expect(pickTile.enabled, isFalse);
        expect(find.byKey(const ValueKey('watch_app_installer_cancel_button')), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('watch_app_installer_cancel_button')));
        await tester.pump();
        expect(cancelCalled, isTrue);
      },
    );

    testWidgets(
      'WatchAppInstallerScreen deletes picked temporary file if unmounted before picker returns',
      tags: ['widget'],
      (tester) async {
        final tempDir = Directory.systemTemp.createTempSync('watch-m4-unmount-');
        addTearDown(() {
          if (tempDir.existsSync()) tempDir.deleteSync(recursive: true);
        });
        final unmountTemp = File('${tempDir.path}/unmount-leak.ipa.tmp');
        unmountTemp.writeAsBytesSync(Uint8List.fromList([1, 2, 3]), flush: true);
        final pickCompleter = Completer<PickedWatchAppPackage?>();
        final unmountFiles = _FakeWatchFaceFiles()
          ..onPickWatchApp = () => pickCompleter.future;

        await pumpWithWatchProviders(
          tester,
          WatchAppInstallerScreen(files: unmountFiles),
          transport: FakeBridgeTransport(
            onInvoke: (_, _) async => {'status': 'OK', 'watchAppInstallLive': false},
          ),
          initialConnection: _connectedPayload(),
          settle: false,
        );
        await tester.pump();
        await tester.tap(find.byKey(const ValueKey('watch_app_installer_pick_button')));
        await tester.pump();
        // Unmount screen before picker finishes.
        await tester.pumpWidget(const SizedBox.shrink());
        pickCompleter.complete(
          PickedWatchAppPackage(
            path: unmountTemp.path,
            name: 'unmount-leak.ipa',
            totalBytes: 3,
            isTemporaryFile: true,
          ),
        );
        for (var i = 0; i < 20 && unmountTemp.existsSync(); i++) {
          await tester.pump(const Duration(milliseconds: 5));
          await tester.runAsync(() => Future<void>.delayed(const Duration(milliseconds: 5)));
        }
        expect(unmountTemp.existsSync(), isFalse);
      },
    );

    testWidgets(
      'ProvisioningProfilesScreen guards picker/dialog races, wipes bytes on early exit, and tracks pair/transport epoch',
      tags: ['widget'],
      (tester) async {
        final pickCompleter = Completer<PickedProvisioningProfile?>();
        final fakeFiles = _FakeWatchFaceFiles()
          ..onPickProfile = () => pickCompleter.future;
        var installCalls = 0;
        var removeCalls = 0;
        var currentProfilesJson = _sampleProfilesJson();

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchProfiles':
                return {
                  'status': 'OK',
                  'watchProfilesJson': jsonEncode(currentProfilesJson),
                  'watchProfilesLive': true,
                };
              case 'installWatchProfile':
                installCalls++;
                return {'status': 'QUEUED', 'requestId': _reqId};
              case 'removeWatchProfile':
                removeCalls++;
                return {'status': 'QUEUED', 'requestId': _reqId};
              case 'refreshWatchProfiles':
                return {'status': 'REJECTED'};
            }
            return {'status': 'OK'};
          },
        );

        // Start WITHOUT profilesRev so watchProfiles.epoch is null (only faceCollectionEpoch is set!).
        final harness = await pumpWithWatchProviders(
          tester,
          ProvisioningProfilesScreen(files: fakeFiles),
          transport: transport,
          initialConnection: _connectedPayload(pair: _pair, epoch: _epoch),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        // 1. Tap Install -> while picker is open, Install & Refresh & Remove buttons are disabled.
        await tester.tap(find.byKey(const ValueKey('watch_profiles_install_button')));
        await tester.pump();
        final installTileWhilePicking = tester.widget<IosListTile>(
          find.byKey(const ValueKey('watch_profiles_install_button')),
        );
        expect(installTileWhilePicking.enabled, isFalse);
        expect(find.byKey(const ValueKey('watch_profile_remove_$_profileUuid')), findsNothing);

        // Disconnect while picker is open, then resolve picker -> bytes must be zeroed & install NOT called!
        harness.transport.publishConnection(
          _connectedPayload(pair: _pair, epoch: _epoch, connected: false),
        );
        await tester.pump();
        final earlyExitBytes = Uint8List.fromList(utf8.encode('<plist>secret</plist>'));
        pickCompleter.complete(
          PickedProvisioningProfile(
            bytes: earlyExitBytes,
            name: 'secret.mobileprovision',
            sha256: sha256.convert(earlyExitBytes).toString(),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(installCalls, 0);
        expect(earlyExitBytes.every((b) => b == 0), isTrue);

        // 2. Reconnect and test transport epoch change (with watchProfiles.epoch still null) resets error banner.
        harness.transport.publishConnection(_connectedPayload(pair: _pair, epoch: _epoch));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        // Trigger refresh -> rejected -> sets error banner.
        await tester.tap(find.byKey(const ValueKey('watch_profiles_refresh_button')));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(find.text('Request was rejected by Apple Watch.'), findsOneWidget);

        // Change ONLY faceCollectionEpoch (watchProfiles.epoch remains null) -> must reset error banner!
        harness.transport.publishConnection(_connectedPayload(pair: _pair, epoch: _epochB));
        await tester.pump();
        expect(find.text('Request was rejected by Apple Watch.'), findsNothing);

        // Trigger error again, then swap pairId -> must reset error banner!
        await tester.tap(find.byKey(const ValueKey('watch_profiles_refresh_button')));
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(find.text('Request was rejected by Apple Watch.'), findsOneWidget);
        harness.transport.publishConnection(_connectedPayload(pair: _pairB, epoch: _epochB));
        await tester.pump();
        expect(find.text('Request was rejected by Apple Watch.'), findsNothing);

        // 3. Disconnect while removal dialog is open -> confirming does NOT call removeWatchProfile.
        harness.transport.publishConnection(
          _connectedPayload(pair: _pair, epoch: _epoch, profilesRev: 2, profilesCount: 1),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        await harness.provider.getWatchProfiles(force: true);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        await tester.tap(find.byKey(const ValueKey('watch_profile_remove_$_profileUuid')));
        await tester.pumpAndSettle();
        harness.transport.publishConnection(
          _connectedPayload(pair: _pair, epoch: _epoch, connected: false),
        );
        await tester.pump();
        await tester.tap(
          find.descendant(
            of: find.byType(CupertinoAlertDialog),
            matching: find.text('Remove'),
          ),
        );
        await tester.pumpAndSettle();
        expect(removeCalls, 0);
      },
    );

    testWidgets(
      'ProvisioningProfilesScreen localizes error action labels and MIS suffix in Russian',
      tags: ['widget'],
      (tester) async {
        addTearDown(Strings.resetToDefault);
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchProfiles') {
              return {
                'status': 'OK',
                'watchProfilesJson': jsonEncode(
                  _sampleProfilesJson(
                    lastError: {
                      'action': 'install',
                      'code': 17,
                      'misErrorCode': 3892346901,
                    },
                  ),
                ),
                'watchProfilesLive': true,
              };
            }
            return {'status': 'OK'};
          },
        );
        await pumpWithWatchProviders(
          tester,
          ProvisioningProfilesScreen(files: _FakeWatchFaceFiles()),
          transport: transport,
          locale: const Locale('ru'),
          initialConnection: _connectedPayload(profilesRev: 2, profilesCount: 1),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        expect(
          find.text('Последняя ошибка (установка): 17 (ошибка MIS 3892346901)'),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'InstalledAppsScreen and MyWatchSettingsSearchResults gate M4 entries by features.appInstaller',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async => {'status': 'OK', 'watchAppsLive': false},
        );
        final harness = await pumpWithWatchProviders(
          tester,
          const InstalledAppsScreen(),
          transport: transport,
          initialConnection: _connectedPayload(appInstaller: true),
          settle: false,
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));

        expect(find.byKey(const ValueKey('installed_apps_open_installer')), findsOneWidget);
        expect(find.byKey(const ValueKey('installed_apps_open_profiles')), findsOneWidget);

        harness.transport.publishConnection(_connectedPayload(appInstaller: false));
        await tester.pump();
        expect(find.byKey(const ValueKey('installed_apps_open_installer')), findsNothing);
        expect(find.byKey(const ValueKey('installed_apps_open_profiles')), findsNothing);

        // Search results index both screens when appInstaller is enabled.
        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  MyWatchSettingsSearchResults(
                    connection: WatchConnectionState.fromBridge(
                      _connectedPayload(appInstaller: true),
                    ),
                    query: 'ipa',
                    onOpenConnection: () {},
                    onOpenFaceLibrary: () {},
                    onPushScreen: (_) {},
                  ),
                  MyWatchSettingsSearchResults(
                    connection: WatchConnectionState.fromBridge(
                      _connectedPayload(appInstaller: true),
                    ),
                    query: 'mobileprovision',
                    onOpenConnection: () {},
                    onOpenFaceLibrary: () {},
                    onPushScreen: (_) {},
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pump();
        expect(find.text('Install Watch App (.ipa)'), findsOneWidget);
        expect(find.text('Provisioning Profiles'), findsOneWidget);
      },
    );

    test('All 4 locales provide M4 Watch app installer and profile translations', () {
      for (final locale in Strings.supportedLocales) {
        final l10n = lookupAppLocalizations(locale);
        expect(l10n.watchAppInstallerFeature, isNotEmpty);
        expect(l10n.watchAppInstallerTitle, isNotEmpty);
        expect(l10n.watchAppInstallerPickButton, isNotEmpty);
        expect(l10n.watchAppInstallerStageTransferring, isNotEmpty);
        expect(l10n.watchAppInstallerErrorCode('17'), contains('17'));
        expect(l10n.watchProfilesTitle, isNotEmpty);
        expect(l10n.watchProfilesInstallButton, isNotEmpty);
        expect(l10n.watchProfilesRemoveMessage('Dev'), contains('Dev'));
        expect(l10n.watchProfilesActionFetch, isNotEmpty);
        expect(l10n.watchProfilesActionInstall, isNotEmpty);
        expect(l10n.watchProfilesActionRemove, isNotEmpty);
        expect(l10n.watchProfilesErrorCodeWithMis('17', '3892346901'), contains('3892346901'));
        if (locale.languageCode != 'en') {
          expect(l10n.watchProfilesActionFetch, isNot('fetch'));
          expect(l10n.watchProfilesActionInstall, isNot('install'));
          expect(l10n.watchProfilesActionRemove, isNot('remove'));
        }
      }
    });
  });
}

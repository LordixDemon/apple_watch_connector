import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/controllers/watch_observation_controller.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_apple_account.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/app_store_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/apple_account_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/rust/rust_bridge_transport.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_core_api.dart';
import '../support/fake_watch_face_api.dart';

const _delegates = <LocalizationsDelegate<dynamic>>[
  Strings.delegate,
  ...AppLocalizations.localizationsDelegates,
];

const _kPromptIdn = '44444444-4444-4444-8444-444444444444';
const _kAll16Methods = <String>[
  'getAppleAccountState',
  'getWatchAccounts',
  'getWatchAccountSync',
  'refreshWatchAccounts',
  'refreshWatchAnisette',
  'appleAccountBeginSignIn',
  'appleAccountTriggerTwoFactor',
  'appleAccountSubmitTwoFactorCode',
  'appleAccountRequestSmsCode',
  'appleAccountSubmitSmsCode',
  'appleAccountCancelSignIn',
  'appleAccountSignOut',
  'syncWatchAppleAccount',
  'deleteWatchAppleAccount',
  'respondWatchAccountPrompt',
  'cancelWatchAccountPrompt',
];

Map<String, dynamic> _sampleCompanionStatusMap({
  int revision = 1,
  int updatedAtMs = 1766810000000,
  String phase = 'SIGNED_IN',
  bool signedIn = true,
  String? authType = 'hsa2',
  String? anisetteMode = 'watch_direct',
  bool companionAnisetteConfigured = false,
  bool hasPet = true,
  bool hasPlt = true,
  bool hasIdmsData = true,
  bool hasPassbookAuth = true,
  List<String> serviceTokenNames = const [
    'com.apple.gs.idms.pet',
    'com.apple.gs.idms.plt',
  ],
  bool trustedDeviceChallengeSent = false,
  List<Map<String, dynamic>> trustedPhones = const [],
  String? errorCode,
  int? serverErrorCode,
}) => {
  'version': 1,
  'revision': revision,
  'updatedAtMs': updatedAtMs,
  'phase': phase,
  'signedIn': signedIn,
  'authType': ?authType,
  'anisetteMode': ?anisetteMode,
  'companionAnisetteConfigured': companionAnisetteConfigured,
  'hasPet': hasPet,
  'hasPlt': hasPlt,
  'hasIdmsData': hasIdmsData,
  'hasPassbookAuth': hasPassbookAuth,
  'serviceTokenNames': serviceTokenNames,
  'trustedDeviceChallengeSent': trustedDeviceChallengeSent,
  'trustedPhones': trustedPhones,
  'errorCode': ?errorCode,
  'serverErrorCode': ?serverErrorCode,
};

Map<String, dynamic> _sampleWatchAccountsMap({
  int revision = 2,
  bool hasICloud = false,
  bool hasMedia = true,
  bool watchDevicePresent = true,
  bool anisettePresent = true,
  String? lastErrorCode,
}) => {
  'version': 1,
  'pair': kTestPair,
  'epoch': kTestEpoch,
  'revision': revision,
  'observedAtMs': 1766810001000,
  'accounts': [
    if (hasMedia)
      {
        'type': kAppleAccountTypeItunesStore,
        'authenticated': true,
        'primaryAccount': false,
        'managed': false,
        'identifierPresent': true,
        'usernamePresent': true,
        'dsidPresent': true,
        'altDsidPresent': true,
      },
    if (hasICloud)
      {
        'type': kAppleAccountTypeAppleAccount,
        'authenticated': true,
        'primaryAccount': true,
        'managed': false,
        'identifierPresent': true,
        'usernamePresent': true,
        'dsidPresent': true,
        'altDsidPresent': true,
      },
  ],
  'watchDevicePresent': watchDevicePresent,
  'watchDeviceObservedAtMs': 1766810001000,
  'anisettePresent': anisettePresent,
  'anisetteObservedAtMs': 1766810001000,
  'anisetteExpiresAtMs': 1766810061000,
  'lastErrorCode': ?lastErrorCode,
};

Map<String, dynamic> _sampleWatchSyncMap({
  int revision = 3,
  String state = 'IDLE',
  String? pendingPromptIdn,
  String? pendingPromptAccountType,
  String? lastErrorReason,
  Object? lastErrorChain,
  bool includeNullLastErrorChain = false,
}) => {
  'version': 1,
  'pair': kTestPair,
  'epoch': kTestEpoch,
  'revision': revision,
  'observedAtMs': 1766810002000,
  'state': state,
  'pendingPromptIdn': ?pendingPromptIdn,
  'pendingPromptAccountType': ?pendingPromptAccountType,
  'lastErrorReason': ?lastErrorReason,
  if (lastErrorChain != null || includeNullLastErrorChain)
    'lastErrorChain': lastErrorChain,
  'pendingPromptObservedAtMs': pendingPromptIdn != null ? 1766810002000 : 0,
  'verificationPending': false,
};

Map<String, dynamic> _sampleReadinessMap({
  int revision = 1,
  bool passcodeKnown = true,
  bool hasPasscodeSet = true,
  bool isPasscodeLocked = false,
}) => {
  'schemaVersion': 1,
  'pair': kTestPair,
  'epoch': kTestEpoch,
  'revision': revision,
  'updatedAtMs': 1766810003000,
  'passcodeKnown': passcodeKnown,
  'hasPasscodeSet': hasPasscodeSet,
  'isPasscodeLocked': isPasscodeLocked,
  'unlockWithPhoneEnabled': true,
  'passcodeSource': 'passbook_provisioning',
  'internetRelayEnabled': true,
  'internetRelayLegacyS3': false,
  'proxyAnnouncementAcknowledged': true,
  'activeRelayFlows': 0,
  'totalRelayFlowsConnected': 0,
  'totalRelayFlowsFailed': 0,
  'socksProxyConfigured': false,
  'socksProxyHostRulesCount': 0,
  'lastProbeAtMs': 0,
  'probeViaSocksProxy': false,
};

Widget _wrapWithProvider(WatchProvider provider, Widget home) {
  return ChangeNotifierProvider<WatchProvider>.value(
    value: provider,
    child: CupertinoApp(
      locale: const Locale('en'),
      localizationsDelegates: _delegates,
      supportedLocales: Strings.supportedLocales,
      home: home,
    ),
  );
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('Models, validators, and WatchFeatures', () {
    test('validators enforce strict https URLs and 6-digit codes', () {
      expect(
        isValidCompanionAnisetteUrl('https://anisette.example.com'),
        isTrue,
      );
      expect(
        isValidCompanionAnisetteUrl('https://anisette.example.com:8443/v3'),
        isTrue,
      );
      expect(
        isValidCompanionAnisetteUrl('http://anisette.example.com'),
        isFalse,
      );
      expect(
        isValidCompanionAnisetteUrl('https://user:pass@example.com'),
        isFalse,
      );
      expect(isValidCompanionAnisetteUrl('https://example.com/#frag'), isFalse);
      expect(isValidCompanionAnisetteUrl('https://example.com/\nfoo'), isFalse);
      expect(isValidCompanionAnisetteUrl('https://'), isFalse);
      expect(isValidCompanionAnisetteUrl('https://${'a' * 250}.com'), isFalse);

      expect(isValidSixDigitCode('012345'), isTrue);
      expect(isValidSixDigitCode('12345'), isFalse);
      expect(isValidSixDigitCode('1234567'), isFalse);
      expect(isValidSixDigitCode('12ab56'), isFalse);
    });

    test(
      'models parse both Android JSON-string and Desktop map responses and compute Yorktown fallback',
      () {
        final rawStatus = _sampleCompanionStatusMap(
          hasPlt: true,
          hasIdmsData: false,
        );
        final fromAndroid = AppleAccountCompanionStatus.fromBridgeResponse({
          'status': 'OK',
          'appleAccountJson': jsonEncode(rawStatus),
        });
        final fromDesktop = AppleAccountCompanionStatus.fromBridgeResponse({
          'status': 'OK',
          'appleAccount': rawStatus,
        });
        expect(fromAndroid, isNotNull);
        expect(fromAndroid, equals(fromDesktop));
        // M5 rule: requires raw password whenever !hasPlt || !hasIdmsData.
        expect(fromAndroid!.requiresRawPasswordForAppleAccount, isTrue);
        expect(fromAndroid.canSyncAppleAccountPasswordless, isFalse);

        final missingPlt = AppleAccountCompanionStatus.fromJsonMap(
          _sampleCompanionStatusMap(hasPlt: false, hasIdmsData: true),
        )!;
        expect(missingPlt.requiresRawPasswordForAppleAccount, isTrue);

        final yorktownReady = AppleAccountCompanionStatus.fromJsonMap(
          _sampleCompanionStatusMap(
            hasPlt: true,
            hasIdmsData: true,
            serviceTokenNames: const [
              'com.apple.gs.idms.pet',
              'com.apple.gs.idms:custom',
            ],
          ),
        )!;
        expect(yorktownReady.requiresRawPasswordForAppleAccount, isFalse);
        expect(yorktownReady.canSyncAppleAccountPasswordless, isTrue);
        expect(
          yorktownReady.serviceTokenNames,
          contains('com.apple.gs.idms:custom'),
        );

        final badToken = AppleAccountCompanionStatus.fromJsonMap(
          _sampleCompanionStatusMap(
            serviceTokenNames: const ['com.apple.gs.idms/invalid'],
          ),
        );
        expect(badToken, isNull);

        final rawAccounts = _sampleWatchAccountsMap(hasICloud: true);
        final acctAndroid = WatchAccountsInfoSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchAccountsLive': true,
          'watchAccountsJson': jsonEncode(rawAccounts),
        });
        final acctDesktop = WatchAccountsInfoSnapshot.fromBridgeResponse({
          'status': 'OK',
          'watchAccountsLive': true,
          'watchAccounts': rawAccounts,
        });
        expect(acctAndroid, equals(acctDesktop));
        expect(acctAndroid!.iCloudAccount, isNotNull);
        expect(acctAndroid.mediaAccount, isNotNull);

        const unauthLocalLike = WatchAccountEntry(
          type: kAppleAccountTypeItunesStore,
          authenticated: false,
          primaryAccount: false,
          managed: false,
          identifierPresent: true,
          usernamePresent: true,
          dsidPresent: true,
          altDsidPresent: false,
        );
        const authMedia = WatchAccountEntry(
          type: kAppleAccountTypeItunesStore,
          authenticated: true,
          primaryAccount: false,
          managed: false,
          identifierPresent: true,
          usernamePresent: true,
          dsidPresent: true,
          altDsidPresent: false,
        );
        const altDsidMedia = WatchAccountEntry(
          type: kAppleAccountTypeItunesStore,
          authenticated: false,
          primaryAccount: false,
          managed: false,
          identifierPresent: true,
          usernamePresent: true,
          dsidPresent: true,
          altDsidPresent: true,
        );

        WatchAccountsInfoSnapshot snapWith(List<WatchAccountEntry> entries) =>
            WatchAccountsInfoSnapshot(
              pair: kTestPair,
              epoch: kTestEpoch,
              revision: 1,
              observedAtMs: 1766810001000,
              live: true,
              accounts: entries,
            );

        // Single unauthenticated iTunesStore entry must never be hidden.
        expect(snapWith([unauthLocalLike]).mediaAccount, unauthLocalLike);
        // When multiple iTunesStore entries exist, prefer authenticated or altDsidPresent.
        expect(
          snapWith([unauthLocalLike, authMedia]).mediaAccount,
          authMedia,
        );
        expect(
          snapWith([unauthLocalLike, altDsidMedia]).mediaAccount,
          altDsidMedia,
        );
        expect(
          snapWith([authMedia, unauthLocalLike]).mediaAccount,
          authMedia,
        );
        expect(snapWith(const []).mediaAccount, isNull);

        final rawSync = _sampleWatchSyncMap(
          state: 'PROMPT_PENDING',
          pendingPromptIdn: _kPromptIdn,
          pendingPromptAccountType: kAppleAccountTypeAppleAccount,
        );
        final syncAndroid = WatchAccountSyncState.fromBridgeResponse({
          'status': 'OK',
          'watchAccountSyncLive': true,
          'watchAccountSyncJson': jsonEncode(rawSync),
        });
        final syncDesktop = WatchAccountSyncState.fromBridgeResponse({
          'status': 'OK',
          'watchAccountSyncLive': true,
          'watchAccountSync': rawSync,
        });
        expect(syncAndroid, equals(syncDesktop));
        expect(syncAndroid!.hasPendingPrompt, isTrue);
      },
    );

    test(
      'WatchAccountSyncState enforces canonical lastErrorChain validation, offline copy, and equality',
      () {
        const validChain =
            'AKAuthenticationError:-7005 -> NSURLErrorDomain:-1009; com.apple.core_data:134060,0';
        final parsed = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(
            state: 'FAILED',
            lastErrorReason: 'WATCH_REPLY_ERROR',
            lastErrorChain: validChain,
          ),
          live: true,
        );
        expect(parsed, isNotNull);
        expect(parsed!.lastErrorChain, validChain);

        final offline = parsed.asOfflineReadOnly();
        expect(offline.live, isFalse);
        expect(offline.lastErrorChain, validChain);

        final same = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(
            state: 'FAILED',
            lastErrorReason: 'WATCH_REPLY_ERROR',
            lastErrorChain: validChain,
          ),
          live: true,
        )!;
        final different = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(
            state: 'FAILED',
            lastErrorReason: 'WATCH_REPLY_ERROR',
            lastErrorChain: 'NSURLErrorDomain:-1009',
          ),
          live: true,
        )!;
        expect(parsed, equals(same));
        expect(parsed.hashCode, equals(same.hashCode));
        expect(parsed, isNot(equals(different)));

        final singleChar = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(state: 'FAILED', lastErrorChain: 'A'),
          live: true,
        );
        expect(singleChar?.lastErrorChain, 'A');

        final maxChain = 'a' * 256;
        final parsedMax = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(state: 'FAILED', lastErrorChain: maxChain),
          live: true,
        );
        expect(parsedMax?.lastErrorChain, maxChain);

        final explicitNull = WatchAccountSyncState.fromJsonMap(
          _sampleWatchSyncMap(state: 'FAILED', includeNullLastErrorChain: true),
          live: true,
        );
        expect(explicitNull, isNotNull);
        expect(explicitNull!.lastErrorChain, isNull);

        for (final invalid in <Object>[
          '',
          ' ',
          ' bad',
          'bad ',
          'user@icloud.com',
          'NSURLErrorDomain:-1009/path',
          'NSURLErrorDomain:-1009\nnext',
          'a' * 257,
          12345,
          true,
        ]) {
          expect(
            WatchAccountSyncState.fromJsonMap(
              _sampleWatchSyncMap(state: 'FAILED', lastErrorChain: invalid),
              live: true,
            ),
            isNull,
            reason: 'invalid lastErrorChain: $invalid',
          );
        }
      },
    );

    test(
      'Hardware Anisette strings are localized across en, ru, zh, ko',
      () async {
        final en = await AppLocalizations.delegate.load(const Locale('en'));
        final ru = await AppLocalizations.delegate.load(const Locale('ru'));
        final zh = await AppLocalizations.delegate.load(const Locale('zh'));
        final ko = await AppLocalizations.delegate.load(const Locale('ko'));

        expect(en.appleAccountWatchAnisetteOnDemand, 'On-demand');
        expect(en.appleAccountWatchAnisetteUnlockWatch, 'Unlock Watch');
        expect(ru.appleAccountWatchAnisetteOnDemand, 'По запросу');
        expect(ru.appleAccountWatchAnisetteUnlockWatch, 'Разблокируйте часы');
        expect(zh.appleAccountWatchAnisetteOnDemand, '按需获取');
        expect(zh.appleAccountWatchAnisetteUnlockWatch, '请解锁手表');
        expect(ko.appleAccountWatchAnisetteOnDemand, '요청 시');
        expect(ko.appleAccountWatchAnisetteUnlockWatch, '워치 잠금 해제');
      },
    );

    test('WatchFeatures maps all 16 Apple Account methods to appleAccount', () {
      for (final method in _kAll16Methods) {
        expect(
          WatchFeatures.featureForCommand(method),
          'appleAccount',
          reason: method,
        );
      }
      final enabled = WatchFeatures.fromMap({'appleAccount': true});
      final disabled = WatchFeatures.fromMap({'appleAccount': false});
      expect(enabled.appleAccount, isTrue);
      expect(disabled.appleAccount, isFalse);
      for (final method in _kAll16Methods) {
        expect(enabled.supportsCommand(method), isTrue);
        expect(disabled.supportsCommand(method), isFalse);
      }
    });
  });

  group('RustBridgeTransport, WatchObservationController, and WatchProvider', () {
    test(
      'RustBridgeTransport projects offline Apple Account unconditionally, caches by seq, and Base64-encodes sensitive args',
      () async {
        final api = FakeCoreApi(
          initialState: {
            'apiVersion': 1,
            'epoch': 1,
            'phase': 'IDLE',
            'adapterState': 'UNKNOWN',
            'watchReady': false,
            'devices': <Map<String, dynamic>>[],
            'appleAccountRevision': 2,
            'appleAccountUpdatedAt': 1766810000000,
            'appleAccountPhase': 'IDLE',
            'appleAccountSignedIn': false,
            'appleAccountHasPendingPrompt': false,
            'appleAccountSeq': 1,
            'capabilities': {
              'platform': 'windows',
              'discovery': false,
              'pairing': false,
              'operationalIds': false,
              'features': {'appleAccount': true},
            },
          },
          onCommand: (req) {
            if (req['method'] == 'getAppleAccountState') {
              return {
                'status': 'OK',
                'appleAccount': _sampleCompanionStatusMap(
                  revision: 2,
                  phase: 'IDLE',
                  signedIn: false,
                  hasPet: false,
                  hasPlt: false,
                  hasIdmsData: false,
                  hasPassbookAuth: false,
                ),
                'appleAccountRevision': 2,
                'appleAccountUpdatedAt': 1766810000000,
                'appleAccountSeq': 1,
              };
            }
            if (req['method'] == 'appleAccountBeginSignIn') {
              return {'status': 'QUEUED', 'accepted': true};
            }
            return null;
          },
        );
        final transport = RustBridgeTransport(api, pollInterval: null);
        final events = <Map<String, dynamic>>[];
        final sub = transport.events.listen((e) {
          if (e is Map && e['type'] == 'connection') {
            events.add(Map<String, dynamic>.from(e['data'] as Map));
          }
        });
        await flushMicrotasks(2);

        expect(events, isNotEmpty);
        final conn = events.last;
        expect(conn['hasPair'], isFalse);
        expect(conn['connected'], isFalse);
        expect((conn['features'] as Map)['appleAccount'], isTrue);
        expect(conn['appleAccountRevision'], 2);
        expect(conn['appleAccountPhase'], 'IDLE');
        expect(conn['appleAccountSeq'], 1);

        // First read calls Rust; second read with identical seq hits _SeqCachedDomain cache!
        final first = await transport.invoke('getAppleAccountState');
        final second = await transport.invoke('getAppleAccountState');
        expect(first['status'], 'OK');
        expect(second['status'], 'OK');
        expect(
          api.commands.where((c) => c['method'] == 'getAppleAccountState'),
          hasLength(1),
        );

        // Sensitive Uint8List args convert to Base64 under *B64 keys.
        final idBytes = Uint8List.fromList(utf8.encode('user@example.com'));
        final pwBytes = Uint8List.fromList(utf8.encode('hunter2'));
        final res = await transport.invoke('appleAccountBeginSignIn', {
          'appleIdUtf8': idBytes,
          'passwordUtf8': pwBytes,
          'anisetteMode': kAnisetteModeCompanionProxied,
          'companionAnisetteUrl': 'https://anisette.example.com',
        });
        expect(res['status'], 'QUEUED');
        final sent = api.commands.lastWhere(
          (c) => c['method'] == 'appleAccountBeginSignIn',
        );
        expect(
          sent['appleIdB64'],
          base64Encode(utf8.encode('user@example.com')),
        );
        expect(sent['passwordB64'], base64Encode(utf8.encode('hunter2')));
        expect(sent.containsKey('appleIdUtf8'), isFalse);
        expect(sent.containsKey('passwordUtf8'), isFalse);

        await sub.cancel();
        transport.dispose();
      },
    );

    test(
      'WatchObservationController.disconnectLocally preserves Companion status and WatchProvider auto-refreshes unpaired without saving secrets in SettingsStorage',
      () async {
        var currentStatus = _sampleCompanionStatusMap(
          revision: 1,
          phase: 'IDLE',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
        );
        Uint8List? capturedAppleIdRef;
        Uint8List? capturedPasswordRef;

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getAppleAccountState') {
              return {
                'status': 'OK',
                'appleAccountJson': jsonEncode(currentStatus),
              };
            }
            if (method == 'appleAccountBeginSignIn') {
              capturedAppleIdRef = args?['appleIdUtf8'] as Uint8List?;
              capturedPasswordRef = args?['passwordUtf8'] as Uint8List?;
              expect(utf8.decode(capturedAppleIdRef!), 'alice@example.com');
              expect(utf8.decode(capturedPasswordRef!), 's3cr3t!');
              return {'status': 'QUEUED', 'accepted': true};
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final prefs = await SharedPreferences.getInstance();
        final storage = SettingsStorage(prefs);
        final provider = WatchProvider(
          storage: storage,
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        // Publish unpaired + disconnected connection state with appleAccount feature & revision 1.
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 1,
          'appleAccountUpdatedAt': 1766810000000,
          'appleAccountPhase': 'IDLE',
          'appleAccountSignedIn': false,
        });
        await flushMicrotasks(4);

        expect(provider.appleAccountStatus?.revision, 1);
        expect(provider.appleAccountStatus?.signedIn, isFalse);

        // Begin sign-in via BridgeCommands -> Uint8List buffers MUST be zeroed in finally!
        final receipt = await provider.appleAccountBeginSignIn(
          appleId: 'alice@example.com',
          password: 's3cr3t!',
          anisetteMode: kAnisetteModeCompanionProxied,
          companionAnisetteUrl: 'https://anisette.example.com',
        );
        expect(receipt.accepted, isTrue);
        expect(capturedAppleIdRef!.every((b) => b == 0), isTrue);
        expect(capturedPasswordRef!.every((b) => b == 0), isTrue);

        // Advance Companion revision to 2 while STILL unpaired & disconnected -> auto-refreshes!
        currentStatus = _sampleCompanionStatusMap(revision: 2, signedIn: true);
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountUpdatedAt': 1766810005000,
          'appleAccountPhase': 'SIGNED_IN',
          'appleAccountSignedIn': true,
        });
        await flushMicrotasks(4);
        expect(provider.appleAccountStatus?.revision, 2);
        expect(provider.appleAccountStatus?.signedIn, isTrue);

        // Verify zero credentials/emails/tokens in SharedPreferences!
        for (final key in prefs.getKeys()) {
          final val = prefs.get(key)?.toString() ?? '';
          expect(val, isNot(contains('alice@example.com')));
          expect(val, isNot(contains('s3cr3t!')));
          expect(val, isNot(contains('idms')));
        }

        // Verify WatchObservationController.disconnectLocally() preserves Companion metadata
        // while clearing Watch-bound metadata!
        final obs = WatchObservationController(bridge: bridge);
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': true,
          'pairId': kTestPair,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountUpdatedAt': 1766810005000,
          'appleAccountPhase': 'SIGNED_IN',
          'appleAccountSignedIn': true,
          'appleAccountHasPendingPrompt': true,
          'watchAccountsPair': kTestPair,
          'watchAccountsEpoch': kTestEpoch,
          'watchAccountsRevision': 4,
          'watchAccountsObservedAt': 1766810006000,
          'watchAccountSyncPair': kTestPair,
          'watchAccountSyncEpoch': kTestEpoch,
          'watchAccountSyncRevision': 5,
          'watchAccountSyncObservedAt': 1766810006000,
          'watchAccountSyncState': 'PROMPT_PENDING',
        });
        await flushMicrotasks(2);
        expect(obs.watchAppleAccount.appleAccountSignedIn, isTrue);
        expect(obs.watchAppleAccount.appleAccountHasPendingPrompt, isTrue);
        expect(obs.watchAppleAccount.watchAccountsObserved, isTrue);

        obs.disconnectLocally();
        expect(obs.watchAppleAccount.appleAccountSignedIn, isTrue);
        expect(obs.watchAppleAccount.appleAccountRevision, 2);
        expect(
          obs.watchAppleAccount.appleAccountPhase,
          AppleAccountAuthPhase.signedIn,
        );
        expect(obs.watchAppleAccount.appleAccountHasPendingPrompt, isFalse);
        expect(obs.watchAppleAccount.watchAccountsObserved, isFalse);
        expect(obs.watchAppleAccount.watchAccountSyncObserved, isFalse);

        obs.dispose();
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });

  group('AppleAccountScreen & AppStoreScreen widget flows', () {
    testWidgets(
      'sign-in form validates HTTPS URL, clears controllers on submit, and drives HSA2 2FA + -21669 retry + SMS fallback + Cancel',
      (tester) async {
        var companionStatus = _sampleCompanionStatusMap(
          revision: 1,
          phase: 'IDLE',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
        );
        final invoked = <({String method, Map<String, dynamic>? args})>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            invoked.add((method: method, args: args));
            if (method == 'getAppleAccountState') {
              return {
                'status': 'OK',
                'appleAccountJson': jsonEncode(companionStatus),
              };
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 1,
          'appleAccountPhase': 'IDLE',
          'appleAccountSignedIn': false,
        });

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppleAccountScreen()),
        );
        await tester.pumpAndSettle();

        // Offline defaults to Companion Server mode. Rejects HTTP URL inline!
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_anisette_url_field')),
          'http://insecure.example.com',
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_email_field')),
          'alice@example.com',
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_password_field')),
          'pw-1234',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_sign_in_button')),
        );
        await tester.pump();
        expect(
          find.byKey(const ValueKey('apple_account_anisette_url_error')),
          findsOneWidget,
        );
        expect(
          invoked.where((e) => e.method == 'appleAccountBeginSignIn'),
          isEmpty,
        );

        // Fix URL to HTTPS -> submits and clears email & password controllers immediately!
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_anisette_url_field')),
          'https://anisette.example.com',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_sign_in_button')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.where((e) => e.method == 'appleAccountBeginSignIn'),
          hasLength(1),
        );
        final emailField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('apple_account_email_field')),
        );
        final pwField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('apple_account_password_field')),
        );
        expect(emailField.controller!.text, isEmpty);
        expect(pwField.controller!.text, isEmpty);

        // Transition to AWAITING_TWO_FACTOR with trusted phone -> 2FA modal auto-opens!
        companionStatus = _sampleCompanionStatusMap(
          revision: 2,
          phase: 'AWAITING_TWO_FACTOR',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
          trustedDeviceChallengeSent: true,
          trustedPhones: [
            {'id': 1, 'obfuscatedNumber': '••• ••• ••42', 'pushMode': 'sms'},
          ],
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountPhase': 'AWAITING_TWO_FACTOR',
          'appleAccountSignedIn': false,
        });
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          findsOneWidget,
        );

        // Submit 6-digit Trusted Device code.
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          '111111',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_2fa_verify_button')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.where((e) => e.method == 'appleAccountSubmitTwoFactorCode'),
          hasLength(1),
        );

        // Simulate -21669 invalid code -> stays open and shows inline retryable error!
        companionStatus = _sampleCompanionStatusMap(
          revision: 3,
          phase: 'AWAITING_TWO_FACTOR',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
          trustedDeviceChallengeSent: true,
          trustedPhones: [
            {'id': 1, 'obfuscatedNumber': '••• ••• ••42', 'pushMode': 'sms'},
          ],
          errorCode: 'INVALID_SECOND_FACTOR_CODE',
          serverErrorCode: -21669,
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 3,
          'appleAccountPhase': 'AWAITING_TWO_FACTOR',
          'appleAccountSignedIn': false,
        });
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('apple_account_2fa_error_text')),
          findsOneWidget,
        );

        // Tap SMS fallback -> choose trusted phone -> requests SMS code -> submits SMS code.
        await tester.tap(
          find.byKey(const ValueKey('apple_account_2fa_sms_button')),
        );
        await tester.pumpAndSettle();
        await tester.tap(
          find.byKey(const ValueKey('apple_account_sms_phone_1')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.where((e) => e.method == 'appleAccountRequestSmsCode'),
          hasLength(1),
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          '654321',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_2fa_verify_button')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.where((e) => e.method == 'appleAccountSubmitSmsCode'),
          hasLength(1),
        );

        // Cancel closes 2FA modal and invokes appleAccountCancelSignIn.
        await tester.tap(
          find.byKey(const ValueKey('apple_account_2fa_cancel_button')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.where((e) => e.method == 'appleAccountCancelSignIn'),
          hasLength(1),
        );
        expect(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          findsNothing,
        );

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'signed-in Companion + connected Watch supports Sync Media, Sync iCloud (Yorktown & raw password fallback), active prompt respond/cancel, Remove from Watch, and Sign Out with removeFromWatch',
      (tester) async {
        var companionStatus = _sampleCompanionStatusMap(
          revision: 5,
          hasPet: true,
          hasPlt: true,
          hasIdmsData: true,
          hasPassbookAuth: true,
        );
        final watchAccounts = _sampleWatchAccountsMap(
          revision: 2,
          hasMedia: true,
          hasICloud: false,
        );
        final watchSync = _sampleWatchSyncMap(
          revision: 4,
          state: 'PROMPT_PENDING',
          pendingPromptIdn: _kPromptIdn,
          pendingPromptAccountType: kAppleAccountTypeAppleAccount,
        );
        final invoked = <({String method, Map<String, dynamic>? args})>[];
        String? capturedRawPassword;
        String? capturedPromptCred;

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'syncWatchAppleAccount' &&
                args?['rawPasswordUtf8'] is Uint8List) {
              capturedRawPassword = utf8.decode(
                args!['rawPasswordUtf8'] as Uint8List,
              );
            }
            if (method == 'respondWatchAccountPrompt' &&
                args?['credentialUtf8'] is Uint8List) {
              capturedPromptCred = utf8.decode(
                args!['credentialUtf8'] as Uint8List,
              );
            }
            invoked.add((
              method: method,
              args: args != null ? Map<String, dynamic>.from(args) : null,
            ));
            if (method == 'getAppleAccountState') {
              return {'status': 'OK', 'appleAccount': companionStatus};
            }
            if (method == 'getWatchAccounts') {
              return {
                'status': 'OK',
                'watchAccountsLive': true,
                'watchAccounts': watchAccounts,
              };
            }
            if (method == 'getWatchAccountSync') {
              return {
                'status': 'OK',
                'watchAccountSyncLive': true,
                'watchAccountSync': watchSync,
              };
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.desktop,
        );
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': true,
          'pairId': kTestPair,
          'features': {'appleAccount': true},
          'appleAccountRevision': 5,
          'appleAccountPhase': 'SIGNED_IN',
          'appleAccountSignedIn': true,
          'appleAccountHasPendingPrompt': true,
          'watchAccountsPair': kTestPair,
          'watchAccountsEpoch': kTestEpoch,
          'watchAccountsRevision': 2,
          'watchAccountsObservedAt': 1766810001000,
          'watchAccountSyncPair': kTestPair,
          'watchAccountSyncEpoch': kTestEpoch,
          'watchAccountSyncRevision': 4,
          'watchAccountSyncObservedAt': 1766810002000,
          'watchAccountSyncState': 'PROMPT_PENDING',
        });

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppleAccountScreen()),
        );
        await tester.pumpAndSettle();

        Future<void> tapScrolled(Key key, {double delta = 150}) async {
          final finder = find.byKey(key);
          await tester.scrollUntilVisible(
            finder,
            delta,
            scrollable: find.byType(Scrollable).first,
          );
          await Scrollable.ensureVisible(
            tester.element(finder),
            alignment: 0.5,
          );
          await tester.pumpAndSettle();
          await tester.tap(finder);
          await tester.pumpAndSettle();
        }

        // Active Watch prompt respond & cancel.
        await tapScrolled(
          const ValueKey('apple_account_prompt_respond_button'),
        );
        // M8: Submit stays disabled while one-time secret field is empty.
        expect(
          tester
              .widget<CupertinoDialogAction>(
                find.byKey(
                  const ValueKey('apple_account_prompt_credential_submit'),
                ),
              )
              .onPressed,
          isNull,
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_prompt_credential_field')),
          'prompt-pass',
        );
        await tester.pump();
        await tester.tap(
          find.byKey(const ValueKey('apple_account_prompt_credential_submit')),
        );
        await tester.pumpAndSettle();
        expect(capturedPromptCred, 'prompt-pass');

        await tapScrolled(const ValueKey('apple_account_prompt_cancel_button'));
        expect(
          invoked.where((e) => e.method == 'cancelWatchAccountPrompt'),
          hasLength(1),
        );

        // Sync Media & Purchases.
        await tapScrolled(const ValueKey('apple_account_sync_media_button'));
        expect(
          invoked.any(
            (e) =>
                e.method == 'syncWatchAppleAccount' &&
                e.args?['accountType'] == kAppleAccountTypeItunesStore,
          ),
          isTrue,
        );

        // Sync iCloud with Yorktown (PLT + idmsdata present -> NO raw password dialog!).
        await tapScrolled(const ValueKey('apple_account_sync_icloud_button'));
        expect(
          find.byKey(const ValueKey('apple_account_raw_password_field')),
          findsNothing,
        );
        expect(
          invoked.any(
            (e) =>
                e.method == 'syncWatchAppleAccount' &&
                e.args?['accountType'] == kAppleAccountTypeAppleAccount &&
                !e.args!.containsKey('rawPasswordUtf8'),
          ),
          isTrue,
        );

        // Now drop idmsdata (hasPlt=true, hasIdmsData=false) -> Sync iCloud MUST open raw password dialog!
        companionStatus = _sampleCompanionStatusMap(
          revision: 6,
          hasPet: true,
          hasPlt: true,
          hasIdmsData: false,
          hasPassbookAuth: false,
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': true,
          'pairId': kTestPair,
          'features': {'appleAccount': true},
          'appleAccountRevision': 6,
          'appleAccountPhase': 'SIGNED_IN',
          'appleAccountSignedIn': true,
          'watchAccountsPair': kTestPair,
          'watchAccountsEpoch': kTestEpoch,
          'watchAccountsRevision': 2,
          'watchAccountsObservedAt': 1766810001000,
        });
        await tester.pumpAndSettle();

        await tapScrolled(const ValueKey('apple_account_sync_icloud_button'));
        expect(
          find.byKey(const ValueKey('apple_account_raw_password_field')),
          findsOneWidget,
        );
        expect(
          tester
              .widget<CupertinoDialogAction>(
                find.byKey(const ValueKey('apple_account_raw_password_submit')),
              )
              .onPressed,
          isNull,
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_raw_password_field')),
          'one-time-icloud-pw',
        );
        await tester.pump();
        await tester.tap(
          find.byKey(const ValueKey('apple_account_raw_password_submit')),
        );
        await tester.pumpAndSettle();
        expect(capturedRawPassword, 'one-time-icloud-pw');

        // Remove from Watch action sheet.
        await tapScrolled(const ValueKey('apple_account_remove_watch_button'));
        await tester.tap(
          find.byKey(const ValueKey('apple_account_remove_media_action')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.any(
            (e) =>
                e.method == 'deleteWatchAppleAccount' &&
                e.args?['accountType'] == kAppleAccountTypeItunesStore,
          ),
          isTrue,
        );

        // Sign Out dialog with removeFromWatch toggled true.
        await tapScrolled(
          const ValueKey('apple_account_sign_out_button'),
          delta: -150,
        );
        await tester.tap(
          find.byKey(
            const ValueKey('apple_account_signout_remove_watch_switch'),
          ),
        );
        await tester.pump();
        await tester.tap(
          find.byKey(const ValueKey('apple_account_signout_confirm_button')),
        );
        await tester.pumpAndSettle();
        expect(
          invoked.any(
            (e) =>
                e.method == 'appleAccountSignOut' &&
                e.args?['removeFromWatch'] == true,
          ),
          isTrue,
        );

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'AppStoreScreen account notice banner pushes AppleAccountScreen when appleAccount feature is enabled, and MyWatchSettingsGroups shows Apple Account standalone',
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefsLive': true,
                'watchAppPrefs': {
                  'version': 1,
                  'pair': kTestPair,
                  'epoch': kTestEpoch,
                  'revision': 1,
                  'observedAt': 1766810000000,
                  'canEdit': true,
                  'appStore': {
                    'observed': true,
                    'activeDsidPresent': false,
                    'autoDownloadsEnabled': false,
                    'autoUpdatesEnabled': true,
                  },
                },
              };
            }
            return {'status': 'OK'};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': true,
          'connected': true,
          'pairId': kTestPair,
          'features': {'appLayout': true, 'appleAccount': true},
        });

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppStoreScreen()),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('app_store_account_notice_banner')),
          findsOneWidget,
        );
        await tester.tap(
          find.byKey(const ValueKey('app_store_account_notice_banner')),
        );
        await tester.pumpAndSettle();
        expect(find.byType(AppleAccountScreen), findsOneWidget);

        // Standalone MyWatchSettingsGroups with ONLY appleAccount feature enabled
        // renders Apple Account tile and does NOT show General.
        Widget? pushed;
        await tester.pumpWidget(
          CupertinoApp(
            locale: const Locale('en'),
            localizationsDelegates: _delegates,
            supportedLocales: Strings.supportedLocales,
            home: CupertinoPageScaffold(
              child: MyWatchSettingsGroups(
                connection: WatchConnectionState(
                  features: WatchFeatures.fromMap({'appleAccount': true}),
                ),
                updateBadge: false,
                onPushScreen: (w) => pushed = w,
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('my_watch_apple_account_row')),
          findsOneWidget,
        );
        expect(find.text('General'), findsNothing);
        await tester.tap(
          find.byKey(const ValueKey('my_watch_apple_account_row')),
        );
        await tester.pump();
        expect(pushed, isA<AppleAccountScreen>());

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'HSA2 2FA modal and open SMS CupertinoActionSheet both dismiss cleanly when auth phase transitions to ERROR',
      (tester) async {
        var companionStatus = _sampleCompanionStatusMap(
          revision: 1,
          phase: 'AWAITING_TWO_FACTOR',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
          trustedDeviceChallengeSent: true,
          trustedPhones: [
            {'id': 1, 'obfuscatedNumber': '••• ••• ••42', 'pushMode': 'sms'},
          ],
        );
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getAppleAccountState') {
              return {
                'status': 'OK',
                'appleAccountJson': jsonEncode(companionStatus),
              };
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 1,
          'appleAccountPhase': 'AWAITING_TWO_FACTOR',
          'appleAccountSignedIn': false,
        });

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppleAccountScreen()),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          findsOneWidget,
        );

        // Open the SMS trusted-phone CupertinoActionSheet above the 2FA modal.
        await tester.tap(
          find.byKey(const ValueKey('apple_account_2fa_sms_button')),
        );
        await tester.pumpAndSettle();
        expect(find.byType(CupertinoActionSheet), findsOneWidget);
        expect(
          find.byKey(const ValueKey('apple_account_sms_phone_1')),
          findsOneWidget,
        );

        // While the SMS action sheet is open, transition companion status to ERROR.
        companionStatus = _sampleCompanionStatusMap(
          revision: 2,
          updatedAtMs: 1766810005000,
          phase: 'ERROR',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
          errorCode: 'AUTH_SESSION_EXPIRED',
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountUpdatedAt': 1766810005000,
          'appleAccountPhase': 'ERROR',
          'appleAccountSignedIn': false,
        });
        await tester.pumpAndSettle();

        // BOTH the SMS action sheet AND the 2FA modal must be dismissed without popping AppleAccountScreen.
        expect(find.byType(CupertinoActionSheet), findsNothing);
        expect(
          find.byKey(const ValueKey('apple_account_sms_phone_1')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
          findsNothing,
        );
        expect(find.byType(AppleAccountScreen), findsOneWidget);
        expect(
          find.byKey(const ValueKey('apple_account_auth_error_banner')),
          findsOneWidget,
        );

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'AppleAccountScreen guards offline watch_direct Enter submit, clears stale command banner on status updates, and formats unknown authType as em-dash',
      (tester) async {
        var companionStatus = _sampleCompanionStatusMap(
          revision: 1,
          updatedAtMs: 1766810000000,
          phase: 'IDLE',
          signedIn: false,
          hasPet: false,
          hasPlt: false,
          hasIdmsData: false,
          hasPassbookAuth: false,
        );
        final invoked = <String>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            invoked.add(method);
            if (method == 'getAppleAccountState') {
              return {
                'status': 'OK',
                'appleAccountJson': jsonEncode(companionStatus),
              };
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(transport: transport);
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 1,
          'appleAccountUpdatedAt': 1766810000000,
          'appleAccountPhase': 'IDLE',
          'appleAccountSignedIn': false,
        });

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppleAccountScreen()),
        );
        await tester.pumpAndSettle();

        // Switch to Watch Hardware mode while disconnected.
        await tester.tap(find.text('Watch Hardware'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_email_field')),
          'alice@example.com',
        );
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_password_field')),
          'keep-me-intact',
        );
        // Pressing Enter while watchDirectUnavailable must NOT submit or clear controllers.
        await tester.testTextInput.receiveAction(TextInputAction.done);
        await tester.pumpAndSettle();

        expect(invoked.where((m) => m == 'appleAccountBeginSignIn'), isEmpty);
        final emailField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('apple_account_email_field')),
        );
        final pwField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('apple_account_password_field')),
        );
        expect(emailField.controller!.text, 'alice@example.com');
        expect(pwField.controller!.text, 'keep-me-intact');
        expect(pwField.onSubmitted, isNull);

        // Switch to Companion Server, submit valid sign-in -> green command banner shows.
        await tester.tap(find.text('Companion Server'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_anisette_url_field')),
          'https://anisette.example.com',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_sign_in_button')),
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('apple_account_command_banner')),
          findsOneWidget,
        );

        // Subsequent status revision with authType='unknown' clears stale command banner
        // and renders '—' instead of hardcoded 'UNKNOWN'.
        companionStatus = _sampleCompanionStatusMap(
          revision: 2,
          updatedAtMs: 1766810009000,
          phase: 'SIGNED_IN',
          signedIn: true,
          authType: 'unknown',
          anisetteMode: 'companion_proxied',
          companionAnisetteConfigured: true,
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'hasPair': false,
          'connected': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountUpdatedAt': 1766810009000,
          'appleAccountPhase': 'SIGNED_IN',
          'appleAccountSignedIn': true,
        });
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('apple_account_command_banner')),
          findsNothing,
        );
        expect(find.text('UNKNOWN'), findsNothing);
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('apple_account_auth_type_row')),
            matching: find.text('—'),
          ),
          findsOneWidget,
        );

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'Hardware Anisette row renders Ready, On-demand, Unlock Watch, and Unavailable states with 1-tap refreshWatchAnisette',
      (tester) async {
        final companionStatus = _sampleCompanionStatusMap(
          revision: 1,
          phase: 'SIGNED_IN',
          signedIn: true,
        );
        var watchAccounts = _sampleWatchAccountsMap(
          revision: 1,
          anisettePresent: false,
        );
        var readiness = _sampleReadinessMap(
          revision: 1,
          passcodeKnown: true,
          isPasscodeLocked: false,
        );
        final invoked = <String>[];
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            invoked.add(method);
            if (method == 'getAppleAccountState') {
              return {'status': 'OK', 'appleAccount': companionStatus};
            }
            if (method == 'getWatchAccounts') {
              return {
                'status': 'OK',
                'watchAccountsLive': true,
                'watchAccounts': watchAccounts,
              };
            }
            if (method == 'getWatchAccountSync') {
              return {
                'status': 'OK',
                'watchAccountSyncLive': true,
                'watchAccountSync': _sampleWatchSyncMap(revision: 1),
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'watchReadinessLive': true,
                'watchReadiness': readiness,
              };
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );
        final bridge = WatchBridgeService(
          transport: transport,
          platform: CompanionPlatform.desktop,
        );
        final prefs = await SharedPreferences.getInstance();
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );

        void publishState({
          required int accountsRev,
          required int readinessRev,
        }) {
          transport.publishConnection({
            'bridgeAvailable': true,
            'hasPair': true,
            'connected': true,
            'pairId': kTestPair,
            'features': {'appleAccount': true, 'watchWallet': true},
            'appleAccountRevision': 1,
            'appleAccountPhase': 'SIGNED_IN',
            'appleAccountSignedIn': true,
            'watchAccountsPair': kTestPair,
            'watchAccountsEpoch': kTestEpoch,
            'watchAccountsRevision': accountsRev,
            'watchAccountsObservedAt': 1766810001000 + accountsRev,
            'watchAccountSyncPair': kTestPair,
            'watchAccountSyncEpoch': kTestEpoch,
            'watchAccountSyncRevision': 1,
            'watchAccountSyncObservedAt': 1766810002000,
            'watchReadinessPair': kTestPair,
            'watchReadinessEpoch': kTestEpoch,
            'watchReadinessRevision': readinessRev,
            'watchReadinessObservedAt': 1766810003000 + readinessRev,
            'watchReadinessPasscodeKnown': true,
            'watchReadinessHasPasscodeSet': true,
          });
        }

        publishState(accountsRev: 1, readinessRev: 1);

        await tester.pumpWidget(
          _wrapWithProvider(provider, const AppleAccountScreen()),
        );
        await tester.pumpAndSettle();

        expect(invoked, contains('getWatchReadinessState'));

        final rowFinder = find.byKey(
          const ValueKey('apple_account_watch_anisette_row'),
        );
        await tester.scrollUntilVisible(
          rowFinder,
          150,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();

        // 1. On-demand (connected, unlocked, ephemeral cache idle) -> bolt_fill, systemBlue, tappable.
        var tile = tester.widget<IosListTile>(rowFinder);
        expect(tile.trailingText, 'On-demand');
        var icon = tile.trailing! as Icon;
        expect(icon.icon, CupertinoIcons.bolt_fill);
        expect(icon.color, IosColors.systemBlue);
        expect(tile.onTap, isNotNull);

        await tester.tap(rowFinder);
        await tester.pumpAndSettle();
        expect(invoked.where((m) => m == 'refreshWatchAnisette'), hasLength(1));

        // 2. Ready (anisettePresent == true) -> check_mark, systemGreen, tappable.
        watchAccounts = _sampleWatchAccountsMap(
          revision: 2,
          anisettePresent: true,
        );
        publishState(accountsRev: 2, readinessRev: 1);
        await tester.pumpAndSettle();

        tile = tester.widget<IosListTile>(rowFinder);
        expect(tile.trailingText, 'Ready');
        icon = tile.trailing! as Icon;
        expect(icon.icon, CupertinoIcons.check_mark);
        expect(icon.color, IosColors.systemGreen);
        expect(tile.onTap, isNotNull);

        await tester.tap(rowFinder);
        await tester.pumpAndSettle();
        expect(invoked.where((m) => m == 'refreshWatchAnisette'), hasLength(2));

        // 3. Unlock Watch (anisettePresent == false && watchLocked) -> lock_fill, systemOrange, onTap == null.
        watchAccounts = _sampleWatchAccountsMap(
          revision: 3,
          anisettePresent: false,
          lastErrorCode: 'ANISETTE_FAILED',
        );
        readiness = _sampleReadinessMap(
          revision: 2,
          passcodeKnown: true,
          isPasscodeLocked: true,
        );
        publishState(accountsRev: 3, readinessRev: 2);
        await tester.pumpAndSettle();

        tile = tester.widget<IosListTile>(rowFinder);
        expect(tile.trailingText, 'Unlock Watch');
        icon = tile.trailing! as Icon;
        expect(icon.icon, CupertinoIcons.lock_fill);
        expect(icon.color, IosColors.systemOrange);
        expect(tile.onTap, isNull);

        await tester.tap(rowFinder);
        await tester.pumpAndSettle();
        expect(invoked.where((m) => m == 'refreshWatchAnisette'), hasLength(2));

        // 4. Unavailable (unlocked, explicit Anisette error code) -> minus, secondaryLabel, tappable to retry.
        readiness = _sampleReadinessMap(
          revision: 3,
          passcodeKnown: true,
          isPasscodeLocked: false,
        );
        var rev = 4;
        var expectedRefreshes = 2;
        for (final errCode in const [
          'ANISETTE_FAILED',
          'ANISETTE_TIMEOUT',
          'ANISETTE_MALFORMED',
        ]) {
          watchAccounts = _sampleWatchAccountsMap(
            revision: rev,
            anisettePresent: false,
            lastErrorCode: errCode,
          );
          publishState(accountsRev: rev, readinessRev: 3);
          await tester.pumpAndSettle();

          tile = tester.widget<IosListTile>(rowFinder);
          expect(tile.trailingText, 'Unavailable', reason: errCode);
          icon = tile.trailing! as Icon;
          expect(icon.icon, CupertinoIcons.minus, reason: errCode);
          expect(icon.color, IosColors.secondaryLabel, reason: errCode);
          expect(tile.onTap, isNotNull, reason: errCode);

          await tester.tap(rowFinder);
          await tester.pumpAndSettle();
          expectedRefreshes++;
          expect(
            invoked.where((m) => m == 'refreshWatchAnisette'),
            hasLength(expectedRefreshes),
            reason: errCode,
          );
          rev++;
        }

        await tester.pumpWidget(const SizedBox());
        provider.dispose();
        bridge.dispose();
        await transport.close();
      },
    );
  });
}

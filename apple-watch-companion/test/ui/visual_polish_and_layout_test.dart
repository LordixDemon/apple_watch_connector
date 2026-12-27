import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_app_preferences.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/main_navigation_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/app_store_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/apple_account_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/wallet_and_apple_pay_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_app_installer_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_app_ui_helpers.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_connectivity_dialogs.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_connectivity_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_readiness_ui_helpers.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_unlock_screen.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/companion_spacing.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/ios_filled_button.dart';
import 'package:apple_watch_companion/widgets/ios_form_controls.dart';
import 'package:apple_watch_companion/widgets/ios_list_section.dart';
import 'package:apple_watch_companion/widgets/ios_list_tile.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'package:apple_watch_companion/widgets/watch_operation_tracker.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';
import '../support/test_app.dart';

const _kPairA = '11111111-1111-4111-8111-111111111111';
const _kPairB = '44444444-4444-4444-8444-444444444444';
const _kEpochA = '22222222-2222-4222-8222-222222222222';
const _kEpochB = '33333333-3333-4333-8333-333333333333';
const _kReqId = '55555555-5555-4555-8555-555555555555';
const _kBindingA = '66666666-6666-4666-8666-666666666666';
const _kBindingB = '77777777-7777-4777-8777-777777777777';
const _kUniqueA = 'AAAAAAAAAAAAAAAAAAAAAAAAAAA=';
const _kUniqueB = 'BBBBBBBBBBBBBBBBBBBBBBBBBBB=';

double _relativeLuminance(Color c) {
  double linearize(double channel) => channel <= 0.03928
      ? channel / 12.92
      : math.pow((channel + 0.055) / 1.055, 2.4).toDouble();
  return 0.2126 * linearize(c.r) +
      0.7152 * linearize(c.g) +
      0.0722 * linearize(c.b);
}

double _contrastRatio(Color a, Color b) {
  final l1 = _relativeLuminance(a);
  final l2 = _relativeLuminance(b);
  final lighter = math.max(l1, l2);
  final darker = math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

Map<String, dynamic> _walletSnapshotMap({int passCount = 2}) => {
  'schemaVersion': 1,
  'pair': _kPairA,
  'epoch': _kEpochA,
  'revision': 2,
  'updatedAtMs': 1766810000000,
  'syncPhase': 'SYNCED',
  'reconciled': true,
  'syncStateVersion': 1,
  'passCount': passCount,
  'activeTransferProgressPct': 0,
  'passes': [
    if (passCount >= 1)
      {
        'uniqueId': _kUniqueA,
        'passTypeIdentifier': 'pass.com.example.air',
        'organizationName': 'Example Airlines International',
        'description': 'Flight EX104 Boarding Pass',
        'passStyle': 'boardingPass',
        'expirationDate': '2026-12-31T23:59:59Z',
        'hasBarcode': true,
        'hasNfc': true,
        'fileSizeBytes': 124500,
        'source': 'companion',
      },
    if (passCount >= 2)
      {
        'uniqueId': _kUniqueB,
        'passTypeIdentifier': 'pass.com.example.cafe',
        'organizationName': 'Nordic Coffee Roasters',
        'description': 'Loyalty Card',
        'passStyle': 'storeCard',
        'hasBarcode': true,
        'hasNfc': false,
        'fileSizeBytes': 42000,
        'source': 'companion',
      },
  ],
};

Map<String, dynamic> _readinessSnapshotMap({bool connected = true}) => {
  'schemaVersion': 1,
  if (connected) 'pair': _kPairA,
  if (connected) 'epoch': _kEpochA,
  'revision': 3,
  'updatedAtMs': 1766810001000,
  'passcodeKnown': connected,
  if (connected) 'hasPasscodeSet': true,
  if (connected) 'isPasscodeLocked': false,
  'unlockWithPhoneEnabled': false,
  'passcodeSource': connected ? 'passbook_provisioning' : 'none',
  'internetRelayEnabled': connected,
  'internetRelayLegacyS3': false,
  'proxyAnnouncementAcknowledged': connected,
  'activeRelayFlows': connected ? 2 : 0,
  'totalRelayFlowsConnected': 5,
  'totalRelayFlowsFailed': 0,
  'socksProxyConfigured': false,
  'socksProxyHostRulesCount': 0,
  'lastProbeAtMs': 1766810001000,
  'applePayEndpointReachable': true,
  'apnsEndpointReachable': true,
  'appStoreBagReachable': true,
  'appStoreCdnReachable': true,
  'probeViaSocksProxy': false,
};

Map<String, dynamic> _companionAccountMap({
  int revision = 1,
  String phase = 'IDLE',
  bool signedIn = false,
  String? authType,
  bool hasPet = false,
  bool hasPlt = false,
  bool hasIdmsData = false,
  bool hasPassbookAuth = false,
  String? errorCode,
  List<Map<String, dynamic>> trustedPhones = const [],
}) => {
  'version': 1,
  'revision': revision,
  'updatedAtMs': 1766810000000 + revision * 1000,
  'phase': phase,
  'signedIn': signedIn,
  'authType': ?authType,
  'anisetteMode': 'companion_proxied',
  'companionAnisetteConfigured': true,
  'hasPet': hasPet,
  'hasPlt': hasPlt,
  'hasIdmsData': hasIdmsData,
  'hasPassbookAuth': hasPassbookAuth,
  'serviceTokenNames': const <String>[],
  'errorCode': ?errorCode,
  'trustedDeviceChallengeSent': phase == 'AWAITING_TWO_FACTOR',
  'trustedPhones': trustedPhones,
};

Map<String, dynamic> _appPrefsMap({
  String pair = _kPairA,
  String epoch = _kEpochA,
  int revision = 1,
  bool activeDsidPresent = true,
  bool autoDownloadsEnabled = false,
}) => {
  'version': 1,
  'pair': pair,
  'epoch': epoch,
  'revision': revision,
  'observedAt': 1766810000000,
  'canEdit': true,
  'appStore': {
    'observed': true,
    'activeDsidPresent': activeDsidPresent,
    'autoDownloadsEnabled': autoDownloadsEnabled,
    'autoUpdatesEnabled': true,
  },
  'iconPositions': {
    'observed': true,
    'verticalOnly': true,
    'lastReason': 0,
    'nodes': const <Map<String, dynamic>>[],
  },
  'favorites': {
    'observed': true,
    'maxFavorites': 10,
    'bundleIds': const <String>[],
  },
  'liveActivities': {
    'observed': true,
    'globalAllow': true,
    'globalAutoLaunch': true,
    'apps': const <Map<String, dynamic>>[],
  },
  'backlightPrivacy': {
    'observed': true,
    'globalPrivateForApp': false,
    'globalPrivateForNotification': false,
    'globalPrivateForLiveActivities': false,
    'apps': const <Map<String, dynamic>>[],
  },
  'returnToApp': {'observed': true, 'apps': const <Map<String, dynamic>>[]},
  'depthAutoLaunch': {'observed': true, 'behavior': 0, 'threshold': 0},
  'stingQuickSwitch': {
    'observed': true,
    'enabled': false,
    'actionAvailability': const <String, bool>{},
  },
};

Map<String, dynamic> _wcStateMap() => {
  'version': 1,
  'pair': _kPairA,
  'epoch': _kEpochA,
  'revision': 2,
  'observedAt': 1766810000000,
  'daemonReady': true,
  'firstUnlocked': true,
  'endpoint': '/tmp/watchconnectivity.sock',
  'reachableApps': const <String>[],
  'discoveredApps': const <String>[],
  'pendingCallers': const <Map<String, dynamic>>[],
  'activeTransfers': const <Map<String, dynamic>>[],
  'bindings': [
    {
      'bindingId': _kBindingA,
      'watchAppBundleId': 'com.example.DemoWatchApp',
      'displayName': 'Very Long Russian Desktop Plugin Name',
      'pluginName': 'Very Long Russian Desktop Plugin Name',
      'createdAtMs': 1766810000000,
      'connectedClients': 1,
    },
    {
      'bindingId': _kBindingB,
      'watchAppBundleId': 'com.example.SecondWatchApp',
      'displayName': 'Second Plugin',
      'pluginName': 'Second Plugin',
      'createdAtMs': 1766810001000,
      'connectedClients': 0,
    },
  ],
};

Future<void> _pumpNarrowRussian135(
  WidgetTester tester, {
  required Widget screen,
  required FakeBridgeTransport transport,
  required Map<String, dynamic> initialConnection,
  CompanionPlatform platform = CompanionPlatform.desktop,
}) async {
  tester.view.physicalSize = const Size(320, 568);
  tester.view.devicePixelRatio = 1.0;
  addTearDown(tester.view.reset);

  SharedPreferences.setMockInitialValues({});
  final prefs = await SharedPreferences.getInstance();
  final bridge = WatchBridgeService(transport: transport, platform: platform);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
    bridge: bridge,
    apiService: NoNetworkWatchFaceApi(),
  );
  final connection = WatchConnectionProvider(bridge: bridge);
  addTearDown(() async {
    connection.dispose();
    provider.dispose();
    bridge.dispose();
    await transport.close();
  });

  transport.publishConnection(initialConnection);

  await tester.pumpWidget(
    MultiProvider(
      providers: [
        ChangeNotifierProvider<WatchProvider>.value(value: provider),
        ChangeNotifierProvider<WatchConnectionProvider>.value(
          value: connection,
        ),
      ],
      child: MediaQuery(
        data: const MediaQueryData(
          size: Size(320, 568),
          textScaler: TextScaler.linear(1.35),
        ),
        child: CupertinoApp(
          theme: IosTheme.cupertinoDarkTheme,
          locale: const Locale('ru'),
          localizationsDelegates: const [
            Strings.delegate,
            ...AppLocalizations.localizationsDelegates,
          ],
          supportedLocales: Strings.supportedLocales,
          home: screen,
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
  });

  tearDown(Strings.resetToDefault);

  group('C1 & M3: Contrast guarantees for IosFilledButton & IosStatusChip', () {
    testWidgets(
      'IosFilledButton enforces WCAG AA (>= 4.5:1) foreground/background contrast in disabled and enabled states',
      tags: ['widget'],
      (tester) async {
        await tester.pumpWidget(
          CupertinoApp(
            theme: IosTheme.cupertinoDarkTheme,
            home: CupertinoPageScaffold(
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  const IosFilledButton(
                    key: ValueKey('btn_disabled'),
                    onPressed: null,
                    child: Text('Disabled'),
                  ),
                  IosFilledButton(
                    key: const ValueKey('btn_enabled'),
                    onPressed: () {},
                    child: const Text('Enabled'),
                  ),
                ],
              ),
            ),
          ),
        );

        final disabledBtn = tester.widget<CupertinoButton>(
          find.descendant(
            of: find.byKey(const ValueKey('btn_disabled')),
            matching: find.byType(CupertinoButton),
          ),
        );
        expect(
          disabledBtn.foregroundColor,
          IosFilledButton.defaultDisabledForegroundColor,
        );
        expect(disabledBtn.foregroundColor, isNot(CupertinoColors.black));
        expect(disabledBtn.disabledColor, IosColors.tertiarySystemBackground);
        expect(
          _contrastRatio(
            disabledBtn.foregroundColor!,
            disabledBtn.disabledColor,
          ),
          greaterThanOrEqualTo(4.5),
        );

        final enabledBtn = tester.widget<CupertinoButton>(
          find.descendant(
            of: find.byKey(const ValueKey('btn_enabled')),
            matching: find.byType(CupertinoButton),
          ),
        );
        expect(enabledBtn.foregroundColor, CupertinoColors.black);
        expect(
          _contrastRatio(enabledBtn.foregroundColor!, IosColors.systemOrange),
          greaterThanOrEqualTo(4.5),
        );
      },
    );

    test(
      'IosStatusChip foreground colors pass WCAG AA (>= 4.5:1) on dark grouped card surface',
      tags: ['unit'],
      () {
        const cardSurface = IosColors.secondaryGroupedBackground;
        for (final tint in const [
          IosColors.systemBlue,
          IosColors.systemGreen,
          IosColors.systemIndigo,
          IosColors.systemOrange,
          IosColors.systemRed,
        ]) {
          final chipSurface = Color.alphaBlend(
            tint.withValues(alpha: 0.16),
            cardSurface,
          );
          final fg = IosStatusChip.foregroundColorFor(tint);
          expect(
            _contrastRatio(fg, chipSurface),
            greaterThanOrEqualTo(4.5),
            reason: 'Expected >= 4.5:1 contrast for tint $tint',
          );
        }
      },
    );
  });

  group('C2, C3, M4, M5, M7: Readiness banners, validation & 3-state Account', () {
    testWidgets(
      'AppStoreScreen readiness banners are domain-neutral (zero Wallet text) across queued/unavailable/localized/rejected receipts',
      tags: ['widget'],
      (tester) async {
        var step = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': false,
                'watchReadiness': _readinessSnapshotMap(connected: false),
              };
            }
            if (method == 'refreshWatchReadiness') {
              step++;
              return switch (step) {
                1 => {'status': 'QUEUED', 'accepted': true},
                2 => {'status': 'UNAVAILABLE', 'accepted': false},
                3 => {
                  'status': 'REJECTED',
                  'accepted': false,
                  'errorCode': 'SESSION_MISMATCH',
                },
                _ => {
                  'status': 'REJECTED',
                  'accepted': false,
                  'errorCode': 'CUSTOM_DIAG',
                },
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const AppStoreScreen(),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': false,
            'hasPair': false,
            'features': {'appLayout': true, 'watchWallet': true},
          },
        );

        final s = lookupAppLocalizations(const Locale('en'));
        final checkRow = find.byKey(
          const ValueKey('app_store_check_readiness_row'),
        );
        await scrollIntoView(tester, checkRow);

        await tester.tap(checkRow);
        await tester.pumpAndSettle();
        expect(find.text(s.watchReadinessCommandQueued), findsOneWidget);
        expect(find.textContaining('Wallet'), findsNothing);

        await tester.tap(checkRow);
        await tester.pumpAndSettle();
        expect(find.text(s.watchReadinessCommandUnavailable), findsOneWidget);
        expect(find.textContaining('Wallet'), findsNothing);

        await tester.tap(checkRow);
        await tester.pumpAndSettle();
        expect(find.text(s.appleErrorSessionMismatch), findsOneWidget);
        expect(find.textContaining('SESSION_MISMATCH'), findsNothing);
        expect(find.textContaining('Wallet'), findsNothing);

        await tester.tap(checkRow);
        await tester.pumpAndSettle();
        expect(
          find.text(s.watchReadinessCommandRejected('CUSTOM_DIAG')),
          findsOneWidget,
        );
        expect(find.textContaining('Wallet'), findsNothing);
      },
    );

    testWidgets(
      'AppStoreScreen distinguishes Watch-active, Vault-only, and Missing Media & Purchases readiness states (M4)',
      tags: ['widget'],
      (tester) async {
        var activeDsid = false;
        var prefsRev = 1;
        var companionMap = _companionAccountMap(
          revision: 1,
          phase: 'IDLE',
          signedIn: false,
          hasPet: false,
        );
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              return {
                'status': 'OK',
                'watchAppPrefsLive': true,
                'watchAppPrefs': _appPrefsMap(
                  revision: prefsRev,
                  activeDsidPresent: activeDsid,
                ),
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': true,
                'watchReadiness': _readinessSnapshotMap(connected: true),
              };
            }
            if (method == 'getAppleAccountState') {
              return {'status': 'OK', 'appleAccount': companionMap};
            }
            if (method == 'getWatchAccounts') {
              return {
                'status': 'OK',
                'watchAccountsLive': true,
                'watchAccounts': {
                  'version': 1,
                  'pair': _kPairA,
                  'epoch': _kEpochA,
                  'revision': 1,
                  'observedAtMs': 1766810000000,
                  'watchDevicePresent': true,
                  'anisettePresent': true,
                  'accounts': const <Map<String, dynamic>>[],
                },
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );

        final harness = await pumpWithWatchProviders(
          tester,
          const AppStoreScreen(),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'activationConfirmed': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'watchAppPrefsPair': _kPairA,
            'watchAppPrefsEpoch': _kEpochA,
            'watchAppPrefsRevision': 1,
            'watchAppPrefsObservedAt': 1766810000000,
            'features': {
              'appLayout': true,
              'watchWallet': true,
              'appleAccount': true,
            },
            'appleAccountRevision': 1,
          },
        );

        final s = lookupAppLocalizations(const Locale('en'));

        // State 1: Missing (no Watch DSID, no vault PET) -> orange "Sign in required"
        expect(find.text(s.appStoreReadinessAccountMissing), findsOneWidget);
        expect(find.text(s.appStoreReadinessVaultOnly), findsNothing);
        expect(find.text(s.appStoreReadinessAccountReady), findsNothing);

        // State 2: Vault-only (signed in with PET, NOT yet synced to Watch) -> orange "Ready to sync to Watch"
        companionMap = _companionAccountMap(
          revision: 2,
          phase: 'SIGNED_IN',
          signedIn: true,
          authType: 'HSA2',
          hasPet: true,
        );
        await harness.provider.getAppleAccountState(force: true);
        await tester.pumpAndSettle();

        expect(find.text(s.appStoreReadinessVaultOnly), findsOneWidget);
        expect(find.text(s.appStoreReadinessAccountReady), findsNothing);
        final accountRow = find.ancestor(
          of: find.text(s.appStoreReadinessAccountRow),
          matching: find.byType(IosListTile),
        );
        final statusIconVaultOnly = tester.widget<WatchReadinessStatusIcon>(
          find.descendant(
            of: accountRow,
            matching: find.byType(WatchReadinessStatusIcon),
          ),
        );
        expect(statusIconVaultOnly.ok, isFalse);

        // H1: Tappable Apple Account readiness tile renders trailing chevron_forward!
        expect(
          find.descendant(
            of: accountRow,
            matching: find.byIcon(CupertinoIcons.chevron_forward),
          ),
          findsOneWidget,
        );

        // State 3: Active on Watch (`activeDsidPresent: true`) -> green "Ready"
        activeDsid = true;
        prefsRev = 2;
        await harness.provider.getWatchAppPreferences(force: true);
        await tester.pumpAndSettle();

        await scrollIntoView(tester, accountRow);
        expect(find.text(s.appStoreReadinessAccountReady), findsOneWidget);
        final statusIconActive = tester.widget<WatchReadinessStatusIcon>(
          find.descendant(
            of: accountRow,
            matching: find.byType(WatchReadinessStatusIcon),
          ),
        );
        expect(statusIconActive.ok, isTrue);
      },
    );

    testWidgets(
      'AppleAccountScreen validates empty email/password inline (zero INVALID_ARGUMENT), suppresses duplicate error banner (M5), and localizes authType (M7)',
      tags: ['widget'],
      (tester) async {
        var statusMap = _companionAccountMap(revision: 1, phase: 'IDLE');
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getAppleAccountState') {
              return {'status': 'OK', 'appleAccount': statusMap};
            }
            return {'status': 'QUEUED', 'accepted': true};
          },
        );

        final harness = await pumpWithWatchProviders(
          tester,
          const AppleAccountScreen(),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': false,
            'hasPair': false,
            'features': {'appleAccount': true},
            'appleAccountRevision': 1,
          },
        );

        final s = lookupAppLocalizations(const Locale('en'));

        // Empty submit shows inline validation errors, NOT raw INVALID_ARGUMENT.
        await tester.enterText(
          find.byKey(const ValueKey('apple_account_anisette_url_field')),
          'https://anisette.example.com',
        );
        await tester.tap(
          find.byKey(const ValueKey('apple_account_sign_in_button')),
        );
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('apple_account_email_error')),
          findsOneWidget,
        );
        expect(find.text(s.appleAccountEmailRequired), findsOneWidget);
        expect(
          find.byKey(const ValueKey('apple_account_password_error')),
          findsOneWidget,
        );
        expect(find.text(s.appleAccountPasswordRequired), findsOneWidget);
        expect(find.textContaining('INVALID_ARGUMENT'), findsNothing);

        // M5: Auth error status shows localized error on apple_account_auth_error_banner without duplicating command banner.
        statusMap = _companionAccountMap(
          revision: 2,
          phase: 'ERROR',
          errorCode: 'INVALID_CREDENTIALS',
        );
        await harness.provider.getAppleAccountState(force: true);
        await tester.pumpAndSettle();

        expect(
          find.byKey(const ValueKey('apple_account_auth_error_banner')),
          findsOneWidget,
        );
        expect(find.text(s.appleErrorInvalidCredentials), findsOneWidget);
        expect(find.textContaining('INVALID_CREDENTIALS'), findsNothing);
        expect(
          find.byKey(const ValueKey('apple_account_command_banner')),
          findsNothing,
        );

        // M7: Signed-in HSA2 authType displays localized label instead of raw "HSA2".
        statusMap = _companionAccountMap(
          revision: 3,
          phase: 'SIGNED_IN',
          signedIn: true,
          authType: 'HSA2',
          hasPet: true,
          hasPlt: true,
          hasIdmsData: true,
          hasPassbookAuth: true,
        );
        await harness.provider.getAppleAccountState(force: true);
        await tester.pumpAndSettle();

        expect(find.text(s.appleAccountAuthTypeHsa2), findsOneWidget);
        expect(find.text('HSA2'), findsNothing);
      },
    );

    test(
      'localizeWatchAccountOrWalletError maps known codes across all 4 locales and returns null for unknown codes',
      tags: ['unit'],
      () {
        for (final locale in Strings.supportedLocales) {
          final s = lookupAppLocalizations(locale);
          expect(
            localizeWatchAccountOrWalletError('WATCH_NOT_CONNECTED', s),
            s.appleErrorWatchNotConnected,
          );
          expect(
            localizeWatchAccountOrWalletError('SESSION_MISMATCH', s),
            s.appleErrorSessionMismatch,
          );
          expect(
            localizeWatchAccountOrWalletError('INVALID_ANISETTE_URL', s),
            s.appleErrorInvalidAnisetteUrl,
          );
          expect(
            localizeWatchAccountOrWalletError('RATE_LIMITED', s),
            s.appleErrorRateLimited,
          );
          expect(
            localizeWatchAccountOrWalletError('BUSY', s),
            s.appleErrorBusy,
          );
          expect(
            localizeWatchAccountOrWalletError('WALLET_SYNC_TIMEOUT', s),
            s.appleErrorWalletSyncTimeout,
          );
          expect(
            localizeWatchAccountOrWalletError('INVALID_CREDENTIALS', s),
            s.appleErrorInvalidCredentials,
          );
          expect(
            localizeWatchAccountOrWalletError('NETWORK_ERROR', s),
            s.appleErrorNetworkFailed,
          );
          expect(
            localizeWatchAccountOrWalletError('TWO_FACTOR_INVALID_CODE', s),
            s.appleAccountTwoFactorInvalidCode,
          );
          expect(localizeWatchAccountOrWalletError('SOME_UNKNOWN', s), isNull);
        }
      },
    );
  });

  group('H1 & M1: Trailing chevrons and 60 pt leading-aligned dividers', () {
    testWidgets(
      'WalletAndApplePayScreen renders chevron on tappable Apple Account row and 60 pt separator between pass cards',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchWalletState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchWalletLive': true,
                'watchWallet': _walletSnapshotMap(passCount: 2),
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': true,
                'watchReadiness': _readinessSnapshotMap(connected: true),
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WalletAndApplePayScreen(),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'watchWallet': true, 'appleAccount': true},
            'watchWalletSeq': 1,
            'watchWalletPair': _kPairA,
            'watchWalletEpoch': _kEpochA,
            'watchWalletRevision': 2,
            'watchWalletObservedAt': 1766810000000,
            'watchWalletSyncPhase': 'SYNCED',
            'watchWalletReconciled': true,
            'watchWalletPassCount': 2,
          },
        );

        final passRowA = find.byKey(
          const ValueKey('wallet_pass_row_$_kUniqueA'),
        );
        expect(passRowA, findsOneWidget);
        expect(tester.widget(passRowA), isA<IosLeadingAlignedRow>());

        // Verify 60 pt inset divider inside the passes IosListSection.
        final passesSection = find.ancestor(
          of: passRowA,
          matching: find.byType(IosListSection),
        );
        final insetDividers = tester
            .widgetList<Padding>(
              find.descendant(
                of: passesSection,
                matching: find.byType(Padding),
              ),
            )
            .where((p) => p.padding == const EdgeInsets.only(left: 60))
            .toList();
        expect(insetDividers, isNotEmpty);

        // H1: Tappable Apple Account readiness row shows trailing chevron_forward.
        final s = lookupAppLocalizations(const Locale('en'));
        final accountRow = find.ancestor(
          of: find.text(s.walletReadinessAppleAccountRow),
          matching: find.byType(IosListTile),
        );
        await scrollIntoView(tester, accountRow);
        expect(
          find.descendant(
            of: accountRow,
            matching: find.byIcon(CupertinoIcons.chevron_forward),
          ),
          findsOneWidget,
        );
      },
    );

    testWidgets(
      'WatchConnectivityScreen binding rows implement IosLeadingAlignedRow and get 60 pt dividers',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchConnectivityState') {
              return {
                'status': 'OK',
                'watchConnectivityLive': true,
                'watchConnectivityJson': jsonEncode(_wcStateMap()),
              };
            }
            return {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchConnectivityScreen(),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'watchConnectivity': true},
            'watchConnectivityRevision': 2,
          },
        );

        final bindingA = find.byKey(const ValueKey('wc_binding_$_kBindingA'));
        await scrollIntoView(tester, bindingA);
        expect(tester.widget(bindingA), isA<IosLeadingAlignedRow>());

        final bindingsSection = find.ancestor(
          of: bindingA,
          matching: find.byType(IosListSection),
        );
        final insetDividers = tester
            .widgetList<Padding>(
              find.descendant(
                of: bindingsSection,
                matching: find.byType(Padding),
              ),
            )
            .where((p) => p.padding == const EdgeInsets.only(left: 60))
            .toList();
        expect(insetDividers, isNotEmpty);
      },
    );
  });

  group('H2, H3, H4: Zero layout overflow at 320x568 1.35x Russian', () {
    testWidgets(
      'AppleAccountScreen (sign-in segmented control + 2FA dialog) renders cleanly with zero overflow and letterSpacing == 0 on 2FA placeholder',
      tags: ['widget'],
      (tester) async {
        var accountStatus = _companionAccountMap(revision: 1, phase: 'IDLE');
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getAppleAccountState') {
              return {'status': 'OK', 'appleAccount': accountStatus};
            }
            return {'status': 'OK'};
          },
        );

        await _pumpNarrowRussian135(
          tester,
          screen: const AppleAccountScreen(),
          transport: transport,
          initialConnection: {
            'bridgeAvailable': true,
            'connected': false,
            'hasPair': false,
            'features': {'appleAccount': true},
            'appleAccountRevision': 1,
          },
        );

        expect(
          find.byKey(const ValueKey('apple_account_anisette_mode_control')),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);

        // Transition to AWAITING_TWO_FACTOR -> 2FA dialog auto-opens on narrow Russian 1.35x viewport!
        accountStatus = _companionAccountMap(
          revision: 2,
          phase: 'AWAITING_TWO_FACTOR',
          trustedPhones: const [
            {'id': 1, 'obfuscatedNumber': '••• ••• ••42', 'pushMode': 'sms'},
          ],
        );
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': false,
          'features': {'appleAccount': true},
          'appleAccountRevision': 2,
          'appleAccountPhase': 'AWAITING_TWO_FACTOR',
          'appleAccountSignedIn': false,
        });
        await tester.pumpAndSettle();

        final codeField = tester.widget<CupertinoTextField>(
          find.byKey(const ValueKey('apple_account_2fa_code_field')),
        );
        expect(codeField.placeholderStyle?.letterSpacing, 0);
        expect(codeField.placeholderStyle?.fontWeight, FontWeight.w400);
        expect(codeField.autofocus, isTrue);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'WalletAndApplePayScreen, AppStoreScreen, WatchAppInstallerScreen, and WatchConnectivityScreen render with zero overflow at 320x568 1.35x Russian',
      tags: ['widget'],
      (tester) async {
        // 1. WalletAndApplePayScreen
        await _pumpNarrowRussian135(
          tester,
          screen: const WalletAndApplePayScreen(),
          transport: FakeBridgeTransport(
            onInvoke: (method, args) async {
              if (method == 'getWatchWalletState') {
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchWalletLive': true,
                  'watchWallet': _walletSnapshotMap(passCount: 2),
                };
              }
              if (method == 'getWatchReadinessState') {
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchReadinessLive': true,
                  'watchReadiness': _readinessSnapshotMap(connected: true),
                };
              }
              return {'status': 'OK', 'accepted': true};
            },
          ),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'watchWallet': true, 'appleAccount': true},
          },
        );
        expect(tester.takeException(), isNull);

        // 2. AppStoreScreen
        await _pumpNarrowRussian135(
          tester,
          screen: const AppStoreScreen(),
          transport: FakeBridgeTransport(
            onInvoke: (method, args) async {
              if (method == 'getWatchAppPreferences') {
                return {
                  'status': 'OK',
                  'watchAppPrefsLive': true,
                  'watchAppPrefs': _appPrefsMap(activeDsidPresent: true),
                };
              }
              if (method == 'getWatchReadinessState') {
                return {
                  'status': 'OK',
                  'accepted': true,
                  'watchReadinessLive': true,
                  'watchReadiness': _readinessSnapshotMap(connected: true),
                };
              }
              return {'status': 'OK', 'accepted': true};
            },
          ),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {
              'appLayout': true,
              'watchWallet': true,
              'appleAccount': true,
            },
          },
        );
        expect(tester.takeException(), isNull);

        // 3. WatchAppInstallerScreen with Russian "UDID часов не совпадает" badge
        await _pumpNarrowRussian135(
          tester,
          screen: const WatchAppInstallerScreen(),
          transport: FakeBridgeTransport(
            onInvoke: (method, args) async {
              if (method == 'getWatchAppInstallState') {
                return {
                  'status': 'OK',
                  'watchAppInstallLive': true,
                  'watchAppInstall': {
                    'version': 1,
                    'pair': _kPairA,
                    'epoch': _kEpochA,
                    'revision': 2,
                    'observedAt': 1766810000000,
                    'installId': _kReqId,
                    'state': 'FAILED',
                    'progress': 0.25,
                    'bundleId': 'com.example.WatchDemoApp',
                    'displayName': 'Demo Watch App',
                    'shortVersion': '1.2.3',
                    'profileUdidStatus': 'MISMATCH',
                    'bytesSent': 1024,
                    'totalBytes': 4096,
                    'errorCode': 'WATCH_NOT_CONNECTED',
                  },
                };
              }
              return {'status': 'OK'};
            },
          ),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'activationConfirmed': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'appInstaller': true},
            'watchAppInstallPair': _kPairA,
            'watchAppInstallEpoch': _kEpochA,
            'watchAppInstallRevision': 2,
            'watchAppInstallObservedAt': 1766810000000,
            'watchAppInstallState': 'FAILED',
          },
        );
        final sRu = lookupAppLocalizations(const Locale('ru'));
        final errorFinder = find.text(sRu.appleErrorWatchNotConnected);
        await scrollIntoView(tester, errorFinder);
        expect(errorFinder, findsOneWidget);
        final mismatchFinder = find.text(sRu.watchAppInstallerUdidMismatch);
        await scrollIntoView(tester, mismatchFinder);
        expect(mismatchFinder, findsOneWidget);
        expect(tester.takeException(), isNull);

        // 4. WatchConnectivityScreen (Desktop mode with Rotate + Revoke wrapped cleanly)
        await _pumpNarrowRussian135(
          tester,
          screen: const WatchConnectivityScreen(),
          transport: FakeBridgeTransport(
            onInvoke: (method, args) async {
              if (method == 'getWatchConnectivityState') {
                return {
                  'status': 'OK',
                  'watchConnectivityLive': true,
                  'watchConnectivityJson': jsonEncode(_wcStateMap()),
                };
              }
              return {'status': 'OK'};
            },
          ),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'watchConnectivity': true},
            'watchConnectivityRevision': 2,
          },
        );
        final rotateBtn = find.byKey(const ValueKey('wc_rotate_$_kBindingA'));
        await scrollIntoView(tester, rotateBtn);
        expect(rotateBtn, findsOneWidget);
        expect(
          find.byKey(const ValueKey('wc_revoke_$_kBindingA')),
          findsOneWidget,
        );
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('H5 & WatchUnlockScreen: Keyboard chrome & bottom clearance', () {
    testWidgets(
      'MainNavigationScreen hides LiquidGlassTabBar and shrinks bottomClearance when soft keyboard opens',
      tags: ['widget'],
      (tester) async {
        final transport = FakeBridgeTransport();
        SharedPreferences.setMockInitialValues({});
        final prefs = await SharedPreferences.getInstance();
        final bridge = WatchBridgeService(transport: transport);
        final provider = WatchProvider(
          storage: SettingsStorage(prefs),
          bridge: bridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final connection = WatchConnectionProvider(bridge: bridge);
        addTearDown(() async {
          connection.dispose();
          provider.dispose();
          bridge.dispose();
          await transport.close();
        });

        Widget buildWithInsets(double keyboardHeight) => MultiProvider(
          providers: [
            ChangeNotifierProvider<WatchProvider>.value(value: provider),
            ChangeNotifierProvider<WatchConnectionProvider>.value(
              value: connection,
            ),
          ],
          child: MediaQuery(
            data: MediaQueryData(
              size: const Size(390, 844),
              viewInsets: EdgeInsets.only(bottom: keyboardHeight),
            ),
            child: CupertinoApp(
              theme: IosTheme.cupertinoDarkTheme,
              localizationsDelegates: const [
                Strings.delegate,
                ...AppLocalizations.localizationsDelegates,
              ],
              supportedLocales: Strings.supportedLocales,
              home: const MainNavigationScreen(),
            ),
          ),
        );

        await tester.pumpWidget(buildWithInsets(0));
        await tester.pump(const Duration(milliseconds: 100));

        expect(find.byType(LiquidGlassTabBar), findsOneWidget);
        final scopeClosed = tester.widget<LiquidGlassChromeScope>(
          find.byType(LiquidGlassChromeScope),
        );
        expect(
          scopeClosed.bottomClearance,
          CompanionSpacing.floatingTabBarClearance,
        );

        await tester.pumpWidget(buildWithInsets(300));
        await tester.pump(const Duration(milliseconds: 100));

        expect(find.byType(LiquidGlassTabBar), findsNothing);
        final scopeOpen = tester.widget<LiquidGlassChromeScope>(
          find.byType(LiquidGlassChromeScope),
        );
        expect(scopeOpen.bottomClearance, 16.0);
      },
    );

    testWidgets(
      'WatchUnlockScreen uses IosSubpageScaffold bottomClearance without redundant SafeArea',
      tags: ['widget'],
      (tester) async {
        await pumpWithWatchProviders(
          tester,
          const LiquidGlassChromeScope(
            bottomClearance: 106,
            child: WatchUnlockScreen(),
          ),
        );

        expect(
          find.descendant(
            of: find.byType(WatchUnlockScreen),
            matching: find.byType(SafeArea),
          ),
          findsNothing,
        );
        final listView = tester.widget<ListView>(
          find.descendant(
            of: find.byType(WatchUnlockScreen),
            matching: find.byType(ListView),
          ),
        );
        final padding = listView.padding! as EdgeInsets;
        expect(padding.bottom, 106.0);
        expect(
          padding.top,
          greaterThanOrEqualTo(CompanionSpacing.navBarTopOffset),
        );
      },
    );
  });

  group('WatchOperationTracker & WatchAppPrefsCommandController unit tests', () {
    test(
      'WatchOperationTracker (completeOnAppAck: false, handleUnknownAsFailure: false) handles full lifecycle, silent mode, reset, and dispose',
      tags: ['unit'],
      () async {
        final controller = StreamController<Map<String, dynamic>>.broadcast();
        addTearDown(controller.close);

        var confirmedCalls = 0;
        final tracker = WatchOperationTracker(
          stream: controller.stream,
          completeOnAppAck: false,
          handleUnknownAsFailure: false,
          onConfirmed: () => confirmedCalls++,
        );

        expect(tracker.phase, WatchOperationPhase.idle);
        expect(tracker.showBanner, isFalse);

        // Silent submit stays hidden.
        tracker.beginSubmit(silent: true);
        expect(tracker.isBusy, isTrue);
        expect(tracker.showBanner, isFalse);
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-silent'));
        expect(tracker.phase, WatchOperationPhase.queued);
        expect(tracker.showBanner, isFalse);
        controller.add({
          'requestId': 'req-silent',
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.confirmed);
        expect(tracker.showBanner, isFalse);
        expect(confirmedCalls, 1);

        // Visible submit: ignores other requestId, stays queued on ACK & UNKNOWN, completes on APP_RESPONSE_RECEIVED.
        tracker.beginSubmit();
        expect(tracker.showBanner, isTrue);
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-1'));
        controller.add({'requestId': 'other', 'status': 'FAILED'});
        controller.add({'requestId': 'req-1', 'status': 'HAL_ACCEPTED'});
        controller.add({'requestId': 'req-1', 'status': 'IDS_QUEUED'});
        controller.add({'requestId': 'req-1', 'status': 'APP_ACK_RECEIVED'});
        controller.add({'requestId': 'req-1', 'status': 'UNKNOWN'});
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.queued);
        expect(confirmedCalls, 1);

        controller.add({
          'requestId': 'req-1',
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.confirmed);
        expect(tracker.isBusy, isFalse);
        expect(confirmedCalls, 2);

        // reset(clearStatus: false) preserves terminal confirmed status.
        tracker.reset(clearStatus: false);
        expect(tracker.phase, WatchOperationPhase.confirmed);

        // reset(clearStatus: false) cancels an in-flight queued operation to idle.
        tracker.beginSubmit();
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-2'));
        tracker.reset(clearStatus: false);
        expect(tracker.phase, WatchOperationPhase.idle);
        expect(tracker.pendingRequestId, isNull);

        // Unavailable & Rejected receipts.
        tracker.beginSubmit();
        tracker.attachReceipt((status: 'UNAVAILABLE', requestId: null));
        expect(tracker.phase, WatchOperationPhase.unavailable);
        expect(tracker.isError, isTrue);

        tracker.beginSubmit();
        tracker.attachReceipt((status: 'REJECTED', requestId: null));
        expect(tracker.phase, WatchOperationPhase.rejected);

        // Stream REJECTED / FAILED / EXPIRED.
        tracker.beginSubmit();
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-3'));
        controller.add({'requestId': 'req-3', 'status': 'EXPIRED'});
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.failed);

        // Dispose cancels subscription cleanly.
        tracker.dispose();
        controller.add({
          'requestId': 'req-3',
          'status': 'APP_RESPONSE_RECEIVED',
        });
        await Future<void>.delayed(Duration.zero);
        expect(confirmedCalls, 2);
      },
    );

    test(
      'WatchOperationTracker (completeOnAppAck: true, handleUnknownAsFailure: true) confirms on APP_ACK_RECEIVED and fails on UNKNOWN',
      tags: ['unit'],
      () async {
        final controller = StreamController<Map<String, dynamic>>.broadcast();
        addTearDown(controller.close);

        var confirmedCalls = 0;
        final tracker = WatchOperationTracker(
          stream: controller.stream,
          completeOnAppAck: true,
          handleUnknownAsFailure: true,
          onConfirmed: () => confirmedCalls++,
        );
        addTearDown(tracker.dispose);

        tracker.beginSubmit();
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-ack'));
        controller.add({'requestId': 'req-ack', 'status': 'APP_ACK_RECEIVED'});
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.confirmed);
        expect(confirmedCalls, 1);

        tracker.beginSubmit();
        tracker.attachReceipt((status: 'QUEUED', requestId: 'req-unk'));
        controller.add({'requestId': 'req-unk', 'status': 'UNKNOWN'});
        await Future<void>.delayed(Duration.zero);
        expect(tracker.phase, WatchOperationPhase.failed);
        expect(tracker.isError, isTrue);
      },
    );

    test(
      'WatchAppPrefsCommandController confirms on APP_ACK_RECEIVED, refreshes prefs, and cancels on disconnect or pair/epoch swap',
      tags: ['unit'],
      () async {
        var getPrefsCalls = 0;
        var currentPair = _kPairA;
        var currentEpoch = _kEpochA;
        Completer<Map<String, dynamic>>? pendingUpdate;

        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchAppPreferences') {
              getPrefsCalls++;
              return {
                'status': 'OK',
                'watchAppPrefsLive': true,
                'watchAppPrefs': _appPrefsMap(
                  pair: currentPair,
                  epoch: currentEpoch,
                ),
              };
            }
            if (method == 'updateWatchAppPreferences') {
              final pending = pendingUpdate;
              if (pending != null) {
                return pending.future;
              }
              return {'status': 'QUEUED', 'requestId': _kReqId};
            }
            return {'status': 'OK'};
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
          'activationConfirmed': true,
          'pairId': _kPairA,
          'faceCollectionEpoch': _kEpochA,
          'watchAppPrefsPair': _kPairA,
          'watchAppPrefsEpoch': _kEpochA,
          'watchAppPrefsRevision': 1,
          'watchAppPrefsObservedAt': 1766810000000,
          'features': {'appLayout': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        await provider.getWatchAppPreferences(force: true);
        final callsAfterInitial = getPrefsCalls;

        final controller = WatchAppPrefsCommandController(provider: provider);
        addTearDown(controller.dispose);

        // 1. Happy path: submit -> QUEUED -> APP_ACK_RECEIVED -> confirmed + force refresh!
        await controller.submitDelta(
          WatchAppPreferencesSnapshot.encodeAppStoreDelta(
            autoDownloadsEnabled: true,
          ),
        );
        expect(controller.phase, WatchOperationPhase.queued);

        transport.publishOperation({
          'requestId': _kReqId,
          'status': 'APP_ACK_RECEIVED',
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(controller.phase, WatchOperationPhase.confirmed);
        expect(getPrefsCalls, greaterThan(callsAfterInitial));

        // 2. Disconnect while queued cancels cleanly!
        await controller.submitDelta(
          WatchAppPreferencesSnapshot.encodeAppStoreDelta(
            autoDownloadsEnabled: false,
          ),
        );
        expect(controller.phase, WatchOperationPhase.queued);
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': false,
          'hasPair': true,
          'pairId': _kPairA,
          'features': {'appLayout': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        expect(controller.phase, WatchOperationPhase.idle);
        expect(controller.isBusy, isFalse);

        // 3. Reconnect onto epoch B while an update is in-flight -> cancels cleanly after await!
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'activationConfirmed': true,
          'pairId': _kPairA,
          'faceCollectionEpoch': _kEpochA,
          'watchAppPrefsPair': _kPairA,
          'watchAppPrefsEpoch': _kEpochA,
          'watchAppPrefsRevision': 1,
          'watchAppPrefsObservedAt': 1766810000000,
          'features': {'appLayout': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        await provider.getWatchAppPreferences(force: true);

        pendingUpdate = Completer<Map<String, dynamic>>();
        final inFlight = controller.submitDelta(
          WatchAppPreferencesSnapshot.encodeAppStoreDelta(
            autoDownloadsEnabled: true,
          ),
        );
        expect(controller.phase, WatchOperationPhase.submitting);

        currentPair = _kPairB;
        currentEpoch = _kEpochB;
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'hasPair': true,
          'activationConfirmed': true,
          'pairId': _kPairB,
          'faceCollectionEpoch': _kEpochB,
          'watchAppPrefsPair': _kPairB,
          'watchAppPrefsEpoch': _kEpochB,
          'watchAppPrefsRevision': 1,
          'watchAppPrefsObservedAt': 1766810000000,
          'features': {'appLayout': true},
        });
        await Future<void>.delayed(const Duration(milliseconds: 20));
        await provider.getWatchAppPreferences(force: true);
        pendingUpdate.complete({'status': 'QUEUED', 'requestId': _kReqId});
        await inFlight;

        expect(controller.phase, WatchOperationPhase.idle);
        expect(controller.isBusy, isFalse);
      },
    );
  });

  group('Track F2 regressions: Wallet banners & WatchConnectivity dialog disposal', () {
    testWidgets(
      'WalletAndApplePayScreen shows distinct picker error alongside stale wallet.lastErrorCode and preserves it across unrelated readiness updates',
      tags: ['widget'],
      (tester) async {
        var readinessRev = 3;
        var lastProbeAtMs = 1766810001000;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'getWatchWalletState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchWalletLive': true,
                'watchWallet': {
                  ..._walletSnapshotMap(passCount: 1),
                  'lastErrorCode': 'WALLET_SYNC_TIMEOUT',
                },
              };
            }
            if (method == 'getWatchReadinessState') {
              return {
                'status': 'OK',
                'accepted': true,
                'watchReadinessLive': true,
                'watchReadiness': {
                  ..._readinessSnapshotMap(connected: true),
                  'revision': readinessRev,
                  'updatedAtMs': lastProbeAtMs,
                  'lastProbeAtMs': lastProbeAtMs,
                },
              };
            }
            return {'status': 'OK', 'accepted': true};
          },
        );

        final harness = await pumpWithWatchProviders(
          tester,
          WalletAndApplePayScreen(
            pickPassFile: () async {
              throw const FormatException('Wallet pass exceeds 8 MiB.');
            },
          ),
          transport: transport,
          locale: const Locale('en'),
          initialConnection: {
            'bridgeAvailable': true,
            'connected': true,
            'hasPair': true,
            'pairId': _kPairA,
            'faceCollectionEpoch': _kEpochA,
            'features': {'watchWallet': true, 'appleAccount': true},
            'watchWalletSeq': 1,
            'watchWalletPair': _kPairA,
            'watchWalletEpoch': _kEpochA,
            'watchWalletRevision': 2,
            'watchWalletObservedAt': 1766810000000,
            'watchWalletSyncPhase': 'SYNCED',
            'watchWalletReconciled': true,
            'watchWalletPassCount': 1,
            'watchReadinessSeq': 1,
            'watchReadinessPair': _kPairA,
            'watchReadinessEpoch': _kEpochA,
            'watchReadinessRevision': 3,
            'watchReadinessObservedAt': 1766810001000,
            'watchReadinessPasscodeKnown': true,
            'watchReadinessHasPasscodeSet': true,
            'watchReadinessProxyAck': true,
            'watchReadinessLastProbeAt': 1766810001000,
          },
        );

        final s = lookupAppLocalizations(const Locale('en'));
        expect(find.text(s.appleErrorWalletSyncTimeout), findsOneWidget);

        // Trigger distinct local .pkpass picker error -> must NOT be swallowed by stale wallet.lastErrorCode!
        await tester.tap(find.byKey(const ValueKey('wallet_import_pass_row')));
        await tester.pumpAndSettle();
        expect(find.text(s.walletPassFileTooLarge), findsOneWidget);
        expect(find.text(s.appleErrorWalletSyncTimeout), findsOneWidget);

        // Unrelated readiness snapshot update must NOT wipe the fresh error banner!
        readinessRev = 4;
        lastProbeAtMs = 1766810009000;
        await harness.provider.getWatchReadinessState(force: true);
        await tester.pumpAndSettle();
        expect(find.text(s.walletPassFileTooLarge), findsOneWidget);
        expect(find.text(s.appleErrorWalletSyncTimeout), findsOneWidget);
      },
    );

    testWidgets(
      'showWatchConnectivityApproveDialog submitted or cancelled while focused disposes controllers after exit transition with zero exceptions',
      tags: ['widget'],
      (tester) async {
        WatchConnectivityApprovalInput? lastResult;
        var dialogFinished = false;

        await tester.pumpWidget(
          CupertinoApp(
            theme: IosTheme.cupertinoDarkTheme,
            locale: const Locale('en'),
            localizationsDelegates: const [
              Strings.delegate,
              ...AppLocalizations.localizationsDelegates,
            ],
            supportedLocales: Strings.supportedLocales,
            home: Builder(
              builder: (context) => CupertinoPageScaffold(
                child: Center(
                  child: CupertinoButton(
                    key: const ValueKey('open_wc_approve_dialog'),
                    onPressed: () async {
                      dialogFinished = false;
                      lastResult = await showWatchConnectivityApproveDialog(
                        context,
                        isDesktop: true,
                      );
                      dialogFinished = true;
                    },
                    child: const Text('Open'),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        // 1. Submit while watch bundle field has active focus.
        await tester.tap(find.byKey(const ValueKey('open_wc_approve_dialog')));
        await tester.pumpAndSettle();

        await tester.enterText(
          find.byKey(const ValueKey('wc_field_plugin_name')),
          'Focused Plugin',
        );
        await tester.tap(find.byKey(const ValueKey('wc_field_watch_bundle')));
        await tester.pump();
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_watch_bundle')),
          'com.example.FocusedWatch',
        );
        await tester.testTextInput.receiveAction(TextInputAction.done);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        await tester.pumpAndSettle();

        expect(tester.takeException(), isNull);
        expect(dialogFinished, isTrue);
        expect(lastResult?.watchBundleId, 'com.example.FocusedWatch');
        expect(lastResult?.name, 'Focused Plugin');

        // 2. Cancel while plugin name field has active focus.
        await tester.tap(find.byKey(const ValueKey('open_wc_approve_dialog')));
        await tester.pumpAndSettle();

        await tester.tap(find.byKey(const ValueKey('wc_field_plugin_name')));
        await tester.pump();
        await tester.enterText(
          find.byKey(const ValueKey('wc_field_plugin_name')),
          'Cancelled Plugin',
        );
        await tester.tap(
          find.descendant(
            of: find.byType(CupertinoAlertDialog),
            matching: find.text('Cancel'),
          ),
        );
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 50));
        await tester.pumpAndSettle();

        expect(tester.takeException(), isNull);
        expect(dialogFinished, isTrue);
        expect(lastResult, isNull);
      },
    );
  });
}

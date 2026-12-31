import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/screens/my_watch/clock_sync_screen.dart';
import 'package:apple_watch_companion/screens/my_watch/my_watch_sections.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_unlock_screen.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/watch_status_banner.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/test_app.dart';

Map<String, dynamic> _unlockStatus({
  bool watchUnlockSupported = true,
  bool androidUnlockPrivilege = true,
  bool watchUnlockEnrolled = false,
  bool watchUnlockEnabled = false,
  bool canEnableWatchUnlock = true,
  bool androidTrustAgentActive = false,
  bool androidUnlockEligibilityArmed = false,
  bool phoneCredentialRequired = false,
  bool watchConnected = true,
  bool unlockWatchReady = true,
  bool unlockWatchEnabled = false,
  bool unlockWatchSetupPending = false,
  bool unlockWatchWhenWorn = false,
  bool phoneDeviceSecure = true,
  String lastPromptResult = '',
}) => {
  'status': 'OK',
  'watchUnlockSupported': watchUnlockSupported,
  'androidUnlockPrivilege': androidUnlockPrivilege,
  'watchUnlockEnrolled': watchUnlockEnrolled,
  'watchUnlockEnabled': watchUnlockEnabled,
  'canEnableWatchUnlock': canEnableWatchUnlock,
  'androidTrustAgentActive': androidTrustAgentActive,
  'androidUnlockEligibilityArmed': androidUnlockEligibilityArmed,
  'phoneCredentialRequired': phoneCredentialRequired,
  'watchConnected': watchConnected,
  'unlockWatchReady': unlockWatchReady,
  'unlockWatchEnabled': unlockWatchEnabled,
  'unlockWatchSetupPending': unlockWatchSetupPending,
  'unlockWatchWhenWorn': unlockWatchWhenWorn,
  'phoneDeviceSecure': phoneDeviceSecure,
  'lastPromptResult': lastPromptResult,
};

Map<String, dynamic> _androidUnlockConnection({
  bool connected = true,
  bool watchUnlock = true,
}) => watchSettingsConnectionPayload(
  connected: connected,
  hasPair: true,
  features: {
    'watchSettings': true,
    'telemetry': true,
    'watchUnlock': watchUnlock,
  },
);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('WatchFeatures.watchUnlock Desktop fail-closed & sections gating', () {
    test(
      'WatchFeatures gates all 6 unlock commands under watchUnlock and fails closed on Desktop',
      tags: ['unit'],
      () async {
        final desktopFeatures = WatchFeatures.fromMap({
          'watchSettings': true,
          'telemetry': true,
          'watchUnlock': false,
        });
        expect(desktopFeatures.known, isTrue);
        expect(desktopFeatures.watchUnlock, isFalse);

        final androidFeatures = WatchFeatures.fromMap({'watchUnlock': true});
        expect(androidFeatures.watchUnlock, isTrue);

        const unlockMethods = [
          'openWatchUnlockSettings',
          'getWatchUnlockStatus',
          'disableWatchUnlock',
          'startUnlockWatchWithPhone',
          'stopUnlockWatchWithPhone',
          'setUnlockWatchWhenWorn',
        ];
        for (final method in unlockMethods) {
          expect(WatchFeatures.featureForCommand(method), 'watchUnlock');
          expect(desktopFeatures.supportsCommand(method), isFalse);
          expect(androidFeatures.supportsCommand(method), isTrue);
        }

        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': {'watchSettings': true, 'telemetry': true},
        });
        await Future<void>.delayed(Duration.zero);

        for (final method in unlockMethods) {
          expect(await bridge.invokeBridgeMethod(method), {
            'status': 'UNSUPPORTED_OPERATION',
          });
        }
        expect(transport.invokedMethods, isEmpty);
        expect(await bridge.getWatchUnlockStatus(), {'status': 'UNAVAILABLE'});
        expect(
          await bridge.startUnlockWatchWithPhone(),
          'UNSUPPORTED_OPERATION',
        );
        expect(await bridge.stopUnlockWatchWithPhone(), isFalse);
        expect(await bridge.setUnlockWatchWhenWorn(true), isFalse);
        expect(await bridge.openWatchUnlockPrompt('enable'), isFalse);
        expect(await bridge.openWatchUnlockPrompt('reset'), isFalse);
        expect(await bridge.openWatchUnlockPrompt('check'), isFalse);
        expect(await bridge.disableWatchUnlock(), isFalse);

        bridge.dispose();
        await transport.close();
      },
    );

    testWidgets(
      'MyWatchSettingsGroups and Search gate Watch Unlock on Android + watchUnlock feature',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));

        Widget buildSections(WatchConnectionState state) => CupertinoApp(
          localizationsDelegates: const [
            Strings.delegate,
            ...AppLocalizations.localizationsDelegates,
          ],
          supportedLocales: Strings.supportedLocales,
          home: CupertinoPageScaffold(
            child: SingleChildScrollView(
              child: Column(
                children: [
                  MyWatchSettingsGroups(
                    connection: state,
                    updateBadge: false,
                    onPushScreen: (_) {},
                  ),
                  MyWatchSettingsSearchResults(
                    connection: state,
                    query: 'unlock',
                    onOpenConnection: () {},
                    onOpenFaceLibrary: () {},
                    onPushScreen: (_) {},
                  ),
                ],
              ),
            ),
          ),
        );

        // Android with unknown features (offline discoverability): shown in both.
        debugDefaultTargetPlatformOverride = TargetPlatform.android;
        try {
          await tester.pumpWidget(
            buildSections(const WatchConnectionState(connected: false)),
          );
          expect(find.text(s.androidWatchUnlock), findsNWidgets(2));

          // Android with known features and watchUnlock=true: shown in both.
          await tester.pumpWidget(
            buildSections(
              WatchConnectionState.fromBridge({
                'features': {'watchUnlock': true, 'watchSettings': true},
              }),
            ),
          );
          expect(find.text(s.androidWatchUnlock), findsNWidgets(2));

          // Android with known features and watchUnlock=false: hidden in both.
          await tester.pumpWidget(
            buildSections(
              WatchConnectionState.fromBridge({
                'features': {'watchUnlock': false, 'watchSettings': true},
              }),
            ),
          );
          expect(find.text(s.androidWatchUnlock), findsNothing);
        } finally {
          debugDefaultTargetPlatformOverride = null;
        }

        // Desktop: hidden even when features are unknown or watchUnlock=true.
        debugDefaultTargetPlatformOverride = TargetPlatform.macOS;
        try {
          await tester.pumpWidget(
            buildSections(
              WatchConnectionState.fromBridge({
                'features': {'watchUnlock': true, 'watchSettings': true},
              }),
            ),
          );
          expect(find.text(s.androidWatchUnlock), findsNothing);
        } finally {
          debugDefaultTargetPlatformOverride = null;
        }
      },
    );
  });

  group('WatchUnlockScreen Phone-unlocks-Watch flows', () {
    testWidgets(
      'Setup toggle STARTED polls every 1s until enabled, enables whenWorn, and stops offline',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus();
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchUnlockStatus':
                return status;
              case 'startUnlockWatchWithPhone':
                status = _unlockStatus(unlockWatchSetupPending: true);
                return const {'status': 'STARTED'};
              case 'stopUnlockWatchWithPhone':
                status = _unlockStatus(
                  watchConnected: false,
                  unlockWatchEnabled: false,
                  unlockWatchSetupPending: false,
                  unlockWatchWhenWorn: false,
                );
                return const {'status': 'STOPPED'};
              case 'setUnlockWatchWhenWorn':
                status = _unlockStatus(
                  unlockWatchEnabled: true,
                  unlockWatchWhenWorn: args?['value'] == true,
                );
                return const {'status': 'STORED'};
              default:
                return const {'status': 'OK'};
            }
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );
        final whenWornSwitch = find.byKey(
          const ValueKey('watch_unlock_when_worn_switch'),
        );

        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(
          tester.widget<CupertinoSwitch>(whenWornSwitch).onChanged,
          isNull,
        );

        // Tap Phone-unlocks-Watch ON -> STARTED -> pending banner + 1s poll.
        await tester.tap(watchSwitch);
        await tester.pump();
        expect(transport.invokedMethods, contains('startUnlockWatchWithPhone'));
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsOneWidget,
        );
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);
        expect(find.text(s.unlockStatusSetupPending), findsOneWidget);

        // Advance 1s while still pending -> still polling.
        await tester.pump(const Duration(seconds: 1));
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);

        // Bridge completes setup -> next 1s poll clears banner and enables whenWorn.
        status = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
          unlockWatchWhenWorn: false,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();

        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(
          tester.widget<CupertinoSwitch>(whenWornSwitch).onChanged,
          isNotNull,
        );

        // Toggle whenWorn ON.
        await tester.tap(whenWornSwitch);
        await tester.pumpAndSettle();
        expect(
          transport.calls.where((c) => c.method == 'setUnlockWatchWhenWorn'),
          hasLength(1),
        );
        expect(
          transport.calls
              .firstWhere((c) => c.method == 'setUnlockWatchWhenWorn')
              .arguments,
          {'value': true},
        );
        expect(tester.widget<CupertinoSwitch>(whenWornSwitch).value, isTrue);

        // Disconnect watch -> disabling Phone-unlocks-Watch still succeeds offline!
        status = _unlockStatus(
          watchConnected: false,
          unlockWatchReady: false,
          unlockWatchEnabled: true,
          unlockWatchWhenWorn: true,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();

        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(
          tester.widget<CupertinoSwitch>(watchSwitch).onChanged,
          isNotNull,
        );
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();

        expect(transport.invokedMethods, contains('stopUnlockWatchWithPhone'));
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsNothing);
      },
    );

    testWidgets(
      'Reopening screen with unlockWatchSetupPending auto-resumes 1s poll and times out after 120s',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(unlockWatchSetupPending: true);
        var pollCount = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              pollCount++;
              return status;
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
          settle: false,
        );
        await tester.pump();
        await tester.pump();

        expect(pollCount, 1);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);

        // Auto-resumed 1s poll fires cleanly.
        await tester.pump(const Duration(seconds: 1));
        expect(pollCount, greaterThanOrEqualTo(2));

        // Transition to enabled completes polling and settles with zero active timers.
        status = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(
          tester
              .widget<CupertinoSwitch>(
                find.byKey(
                  const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
                ),
              )
              .value,
          isTrue,
        );

        // Now test 120s bounded timeout when pending never completes.
        status = _unlockStatus(unlockWatchSetupPending: true);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pump();
        await tester.pump();
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);

        await tester.pump(const Duration(seconds: 120));
        await tester.pumpAndSettle();
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsOneWidget);
        expect(find.byType(WatchStatusBanner), findsOneWidget);
      },
    );

    testWidgets(
      'INSECURE_DEVICE and NOT_CONNECTED display WatchStatusBanner errors',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var nextStartStatus = 'INSECURE_DEVICE';
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') return _unlockStatus();
            if (method == 'startUnlockWatchWithPhone') {
              return {'status': nextStartStatus};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();

        expect(
          find.descendant(
            of: find.byType(WatchStatusBanner),
            matching: find.text(s.unlockWatchSecurePhoneRequired),
          ),
          findsOneWidget,
        );

        nextStartStatus = 'NOT_CONNECTED';
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();

        expect(
          find.descendant(
            of: find.byType(WatchStatusBanner),
            matching: find.text(s.unlockStatusConnectWatch),
          ),
          findsOneWidget,
        );
      },
    );
  });

  group('WatchUnlockScreen Android-unlocks-with-Watch flows & concurrency', () {
    testWidgets(
      'Enable prompt, disable clearing promptResult, Reset confirm dialog, and lastPromptResult banners',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(
          watchUnlockEnrolled: true,
          watchUnlockEnabled: false,
          canEnableWatchUnlock: true,
          lastPromptResult: 'credential',
        );
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            switch (method) {
              case 'getWatchUnlockStatus':
                return status;
              case 'openWatchUnlockSettings':
                return const {'status': 'OPENED'};
              case 'disableWatchUnlock':
                status = _unlockStatus(
                  watchUnlockEnrolled: true,
                  watchUnlockEnabled: false,
                  lastPromptResult: '',
                );
                return const {'status': 'DISABLED'};
              default:
                return const {'status': 'OK'};
            }
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        // Displays credential cancelled banner from lastPromptResult.
        expect(
          find.descendant(
            of: find.byType(WatchStatusBanner),
            matching: find.text(s.unlockStatusCredentialCancelled),
          ),
          findsOneWidget,
        );

        // Check connect and failed prompt banners on resumed refresh.
        status = _unlockStatus(
          watchUnlockEnrolled: true,
          lastPromptResult: 'connect',
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byType(WatchStatusBanner),
            matching: find.text(s.unlockStatusConnectWatch),
          ),
          findsOneWidget,
        );

        status = _unlockStatus(
          watchUnlockEnrolled: true,
          lastPromptResult: 'failed',
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(
          find.descendant(
            of: find.byType(WatchStatusBanner),
            matching: find.text(s.unlockStatusFailed),
          ),
          findsOneWidget,
        );

        // Turn Android-unlocks-with-Watch ON -> openWatchUnlockSettings(action: enable).
        final phoneSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_switch'),
        );
        await scrollIntoView(tester, phoneSwitch);
        await tester.tap(phoneSwitch);
        await tester.pumpAndSettle();
        expect(
          transport.calls
              .where((c) => c.method == 'openWatchUnlockSettings')
              .last
              .arguments,
          {'action': 'enable'},
        );

        // Simulate return from prompt with enabled=true + failed cleared + enrolled=true.
        status = _unlockStatus(
          watchUnlockEnrolled: true,
          watchUnlockEnabled: true,
          androidTrustAgentActive: true,
          androidUnlockEligibilityArmed: true,
          lastPromptResult: 'failed',
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(tester.widget<CupertinoSwitch>(phoneSwitch).value, isTrue);
        expect(find.text(s.unlockStatusFailed), findsOneWidget);

        // Tap Reset row -> cancel dialog -> no prompt call.
        final resetTile = find.byKey(const ValueKey('watch_unlock_reset_tile'));
        await scrollIntoView(tester, resetTile);
        await tester.tap(resetTile);
        await tester.pumpAndSettle();
        expect(find.text(s.unlockPhoneWithWatchResetConfirm), findsOneWidget);
        await tester.tap(
          find.byKey(const ValueKey('watch_unlock_reset_cancel_button')),
        );
        await tester.pumpAndSettle();
        expect(
          transport.calls
              .where((c) => c.method == 'openWatchUnlockSettings')
              .length,
          1,
        );

        // Tap Reset row -> confirm dialog -> openWatchUnlockSettings(action: reset).
        await tester.tap(resetTile);
        await tester.pumpAndSettle();
        await tester.tap(
          find.byKey(const ValueKey('watch_unlock_reset_confirm_button')),
        );
        await tester.pumpAndSettle();
        expect(
          transport.calls
              .where((c) => c.method == 'openWatchUnlockSettings')
              .last
              .arguments,
          {'action': 'reset'},
        );

        // Turn OFF -> calls disableWatchUnlock() and clears promptResult banner.
        await scrollIntoView(tester, phoneSwitch);
        await tester.tap(phoneSwitch);
        await tester.pumpAndSettle();
        expect(transport.invokedMethods, contains('disableWatchUnlock'));
        expect(find.text(s.unlockStatusFailed), findsNothing);
        expect(tester.widget<CupertinoSwitch>(phoneSwitch).value, isFalse);
      },
    );

    testWidgets(
      'AppLifecycleState.resumed refresh and user switch tap are never dropped during active 1s poll',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        Completer<Map<String, dynamic>>? pendingPoll;
        var statusCallIndex = 0;
        var currentStatus = _unlockStatus(
          unlockWatchSetupPending: true,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );

        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCallIndex++;
              // Hold the 2nd status call (first 1s periodic poll) open!
              if (statusCallIndex == 2) {
                pendingPoll = Completer<Map<String, dynamic>>();
                return pendingPoll!.future;
              }
              return currentStatus;
            }
            if (method == 'openWatchUnlockSettings') {
              return const {'status': 'OPENED'};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
          settle: false,
        );
        await tester.pump();
        await tester.pump();
        expect(statusCallIndex, 1);

        // Trigger the 1s periodic poll; it stays in flight on pendingPoll.
        await tester.pump(const Duration(seconds: 1));
        expect(statusCallIndex, 2);
        expect(pendingPoll, isNotNull);

        // While 1s poll is in flight, tapping phone unlock switch is NOT dropped!
        final phoneSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_switch'),
        );
        await tester.tap(phoneSwitch);
        await tester.pump();
        expect(
          transport.calls
              .where((c) => c.method == 'openWatchUnlockSettings')
              .last
              .arguments,
          {'action': 'enable'},
        );

        // While 1s poll is STILL in flight, AppLifecycleState.resumed arrives
        // with updated Bridge state (watchUnlockEnabled: true, unlockWatchEnabled: true).
        currentStatus = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
          watchUnlockEnrolled: true,
          watchUnlockEnabled: true,
          androidTrustAgentActive: true,
          androidUnlockEligibilityArmed: true,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pump();

        // Now resolve the stale in-flight poll with stale pending state; the
        // queued resumed refresh MUST run immediately and apply fresh state.
        pendingPoll!.complete(_unlockStatus(unlockWatchSetupPending: true));
        await tester.pumpAndSettle();

        expect(statusCallIndex, greaterThanOrEqualTo(3));
        expect(tester.widget<CupertinoSwitch>(phoneSwitch).value, isTrue);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(find.text(s.unlockStatusActive), findsNWidgets(2));
      },
    );

    testWidgets(
      'WatchUnlockScreen renders cleanly with zero overflow on 320x568 at 1.35x Russian locale',
      tags: ['widget'],
      (tester) async {
        tester.view.physicalSize = const Size(320, 568);
        tester.view.devicePixelRatio = 1.0;
        addTearDown(tester.view.reset);

        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              return _unlockStatus(
                watchUnlockEnrolled: true,
                watchUnlockEnabled: true,
                phoneCredentialRequired: true,
                unlockWatchEnabled: true,
                unlockWatchWhenWorn: true,
                phoneDeviceSecure: false,
              );
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          MediaQuery(
            data: const MediaQueryData(
              size: Size(320, 568),
              textScaler: TextScaler.linear(1.35),
            ),
            child: const WatchUnlockScreen(),
          ),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
          locale: const Locale('ru'),
        );

        final ru = lookupAppLocalizations(const Locale('ru'));
        expect(find.text(ru.unlockWatchWithPhoneTitle), findsOneWidget);
        expect(find.text(ru.unlockWatchSecurePhoneRequired), findsOneWidget);
        await scrollIntoView(
          tester,
          find.text(ru.unlockStatusPhoneCredentialRequired),
        );
        expect(
          find.text(ru.unlockStatusPhoneCredentialRequired),
          findsOneWidget,
        );
        await scrollIntoView(
          tester,
          find.byKey(const ValueKey('watch_unlock_reset_tile')),
        );
        expect(find.text(ru.unlockPhoneWithWatchReset), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'Displays unsupported Android and missing privilege status and disables phone unlock toggle',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(
          watchUnlockSupported: false,
          androidUnlockPrivilege: false,
          canEnableWatchUnlock: false,
        );
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') return status;
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        expect(find.text(s.unlockStatusUnsupportedAndroid), findsOneWidget);
        expect(
          tester
              .widget<CupertinoSwitch>(
                find.byKey(const ValueKey('watch_unlock_phone_switch')),
              )
              .onChanged,
          isNull,
        );

        status = _unlockStatus(
          watchUnlockSupported: true,
          androidUnlockPrivilege: false,
          canEnableWatchUnlock: false,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();

        expect(find.text(s.unlockStatusNeedsPrivilege), findsOneWidget);
        expect(
          tester
              .widget<CupertinoSwitch>(
                find.byKey(const ValueKey('watch_unlock_phone_switch')),
              )
              .onChanged,
          isNull,
        );
      },
    );

    testWidgets(
      'Watch-side setup failure (setupPending true -> false with enabled false) surfaces error, flips switch OFF, and stops timers',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus();
        var statusCalls = 0;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCalls++;
              return status;
            }
            if (method == 'startUnlockWatchWithPhone') {
              status = _unlockStatus(unlockWatchSetupPending: true);
              return const {'status': 'STARTED'};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );
        await tester.tap(watchSwitch);
        await tester.pump();
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);
        expect(find.text(s.unlockStatusSetupPending), findsOneWidget);

        // First 1s poll confirms setupPending=true from Bridge.
        await tester.pump(const Duration(seconds: 1));
        expect(statusCalls, 2);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);

        // Watch reports PAIRED_UNLOCK_SETUP_RESULT:failed -> pending=false, enabled=false.
        status = _unlockStatus(
          unlockWatchEnabled: false,
          unlockWatchSetupPending: false,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();

        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsOneWidget);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(find.text(s.unlockStatusSetupPending), findsNothing);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);

        // Verify zero active timers remain (no more status polls fire).
        final callsAfterFailure = statusCalls;
        await tester.pump(const Duration(seconds: 5));
        expect(statusCalls, callsAfterFailure);
      },
    );

    testWidgets(
      'Toggling OFF during in-flight 1s poll after STARTED keeps switch OFF and discards stale poll',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus();
        var statusCalls = 0;
        Completer<Map<String, dynamic>>? pendingPoll;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCalls++;
              if (statusCalls == 2) {
                pendingPoll = Completer<Map<String, dynamic>>();
                return pendingPoll!.future;
              }
              return status;
            }
            if (method == 'startUnlockWatchWithPhone') {
              status = _unlockStatus(unlockWatchSetupPending: true);
              return const {'status': 'STARTED'};
            }
            if (method == 'stopUnlockWatchWithPhone') {
              status = _unlockStatus(
                unlockWatchEnabled: false,
                unlockWatchSetupPending: false,
              );
              return const {'status': 'STOPPED'};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );

        // Start setup -> STARTED -> 1s poll starts.
        await tester.tap(watchSwitch);
        await tester.pump();
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);

        // Advance 1s so the first 1s poll is in flight on pendingPoll.
        await tester.pump(const Duration(seconds: 1));
        expect(statusCalls, 2);
        expect(pendingPoll, isNotNull);

        // User immediately toggles OFF while the 1s poll is still in flight.
        await tester.tap(watchSwitch);
        await tester.pump();
        await tester.pump();

        expect(transport.invokedMethods, contains('stopUnlockWatchWithPhone'));
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(find.text(s.unlockStatusSetupPending), findsNothing);

        // Resolve the stale in-flight poll with pending=true; it must NOT
        // overwrite state or resurrect _setupPollTimer.
        pendingPoll!.complete(_unlockStatus(unlockWatchSetupPending: true));
        await tester.pumpAndSettle();

        expect(statusCalls, 3);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsNothing);
        expect(find.text(s.unlockStatusSetupPending), findsNothing);

        // Advance time to prove no poll timer was resurrected.
        await tester.pump(const Duration(seconds: 5));
        expect(statusCalls, 3);
      },
    );

    testWidgets(
      '120s timeout invalidates in-flight 1s poll, flips switch OFF, hides pending subtitle, and supports manual retry',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(unlockWatchSetupPending: true);
        var statusCalls = 0;
        var holdNextPoll = false;
        Completer<Map<String, dynamic>>? inFlightPoll;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCalls++;
              if (holdNextPoll && inFlightPoll == null) {
                inFlightPoll = Completer<Map<String, dynamic>>();
                return inFlightPoll!.future;
              }
              return status;
            }
            if (method == 'startUnlockWatchWithPhone') {
              status = _unlockStatus(unlockWatchSetupPending: true);
              return const {'status': 'STARTED'};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
          settle: false,
        );
        await tester.pump();
        await tester.pump();

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(find.text(s.unlockStatusSetupPending), findsOneWidget);

        // Advance to t=118s with normal polls, then hold the t=119s poll open.
        await tester.pump(const Duration(seconds: 118));
        holdNextPoll = true;
        await tester.pump(const Duration(seconds: 1));
        expect(inFlightPoll, isNotNull);

        // Advance 1s to t=120s -> timeout fires while t=119s poll is in flight.
        await tester.pump(const Duration(seconds: 1));
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsOneWidget);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(find.text(s.unlockStatusSetupPending), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);

        // Complete the stale in-flight poll AFTER the 120s timeout.
        inFlightPoll!.complete(_unlockStatus(unlockWatchSetupPending: true));
        await tester.pumpAndSettle();

        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsOneWidget);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isFalse);
        expect(find.text(s.unlockStatusSetupPending), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);

        // Verify zero timers were resurrected.
        final callsAfterTimeout = statusCalls;
        await tester.pump(const Duration(seconds: 5));
        expect(statusCalls, callsAfterTimeout);

        // Manual retry clears _watchSetupFailed cleanly and completes setup.
        holdNextPoll = false;
        await tester.tap(watchSwitch);
        await tester.pump();
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);

        status = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsNothing);
      },
    );

    testWidgets(
      'AppLifecycleState.resumed during in-flight startUnlockWatchWithPhone queues refresh and does not falsely fail STARTED',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus();
        var statusCalls = 0;
        Completer<Map<String, dynamic>>? startCompleter;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCalls++;
              return status;
            }
            if (method == 'startUnlockWatchWithPhone') {
              startCompleter = Completer<Map<String, dynamic>>();
              return startCompleter!.future;
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );
        expect(statusCalls, 1);

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );
        await tester.tap(watchSwitch);
        await tester.pump();
        expect(startCompleter, isNotNull);

        // External resumed arrives while startUnlockWatchWithPhone is in flight:
        // must queue instead of running a concurrent IPC call mid-action.
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pump();
        expect(statusCalls, 1);

        // Bridge finishes starting setup and returns STARTED.
        status = _unlockStatus(unlockWatchSetupPending: true);
        startCompleter!.complete(const {'status': 'STARTED'});
        await tester.pump();
        await tester.pump();

        // Queued refresh drained cleanly post-action without failing STARTED.
        expect(statusCalls, 2);
        expect(find.text(s.unlockWatchWithPhoneSetupFailed), findsNothing);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsOneWidget);
        expect(find.text(s.unlockStatusSetupPending), findsOneWidget);
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);

        // Finish setup cleanly so no timers remain active.
        status = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(tester.widget<CupertinoSwitch>(watchSwitch).value, isTrue);
        expect(find.text(s.unlockWatchWithPhoneSetupPrompt), findsNothing);
      },
    );

    testWidgets(
      'Recovery clears notConnected/insecureDevice banners, Bridge disconnect prevents banner stacking, and blocks post-dialog reset',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(
          watchConnected: false,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );
        var nextStartStatus = 'NOT_CONNECTED';
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') return status;
            if (method == 'startUnlockWatchWithPhone') {
              return {'status': nextStartStatus};
            }
            if (method == 'openWatchUnlockSettings') {
              return const {'status': 'OPENED'};
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        final watchSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_unlocks_watch_switch'),
        );

        // 1. notConnected error clears automatically when watchConnected -> true.
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsOneWidget,
        );
        expect(find.text(s.unlockStatusConnectWatch), findsOneWidget);

        status = _unlockStatus(
          watchConnected: true,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsNothing,
        );
        expect(find.text(s.unlockStatusConnectWatch), findsNothing);

        // 2. insecureDevice error clears automatically when phoneDeviceSecure -> true.
        status = _unlockStatus(
          phoneDeviceSecure: false,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );
        nextStartStatus = 'INSECURE_DEVICE';
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();
        expect(find.text(s.unlockWatchSecurePhoneRequired), findsOneWidget);

        status = _unlockStatus(
          phoneDeviceSecure: true,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsNothing,
        );
        expect(find.text(s.unlockWatchSecurePhoneRequired), findsNothing);

        // 3. Bridge disconnect clears stale error banners (no stacking) and
        // aborts an already-open Reset confirmation dialog on confirm.
        status = _unlockStatus(
          watchConnected: false,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
          lastPromptResult: 'failed',
        );
        nextStartStatus = 'NOT_CONNECTED';
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        await tester.tap(watchSwitch);
        await tester.pumpAndSettle();
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_banner')),
          findsOneWidget,
        );
        expect(find.byType(WatchStatusBanner), findsNWidgets(2));

        // Open Reset confirm dialog while still available.
        final resetTile = find.byKey(const ValueKey('watch_unlock_reset_tile'));
        await scrollIntoView(tester, resetTile);
        await tester.tap(resetTile);
        await tester.pumpAndSettle();
        expect(find.text(s.unlockPhoneWithWatchResetConfirm), findsOneWidget);

        // Bridge disconnects while dialog is open.
        status = const {'status': 'UNAVAILABLE'};
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();

        // Confirm dialog after disconnect -> must NOT invoke reset prompt.
        await tester.tap(
          find.byKey(const ValueKey('watch_unlock_reset_confirm_button')),
        );
        await tester.pumpAndSettle();
        expect(
          transport.calls.where((c) => c.method == 'openWatchUnlockSettings'),
          isEmpty,
        );

        // Single clean unavailable banner, zero stacked stale error banners.
        expect(find.byType(WatchStatusBanner), findsOneWidget);
        expect(
          find.byKey(const ValueKey('watch_unlock_unavailable_banner')),
          findsOneWidget,
        );
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_unlocks_watch_banner')),
          findsNothing,
        );
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_banner')),
          findsNothing,
        );
        expect(find.text(s.unlockStatusConnectWatch), findsNothing);
        expect(find.text(s.unlockStatusFailed), findsNothing);
      },
    );

    testWidgets(
      'Phone-unlock bridgeUnavailable banner survives queued resumed refresh and 1s setup poll, then clears on idle resumed',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        var status = _unlockStatus(
          unlockWatchSetupPending: true,
          watchUnlockEnrolled: false,
          canEnableWatchUnlock: true,
        );
        var statusCalls = 0;
        Completer<Map<String, dynamic>>? promptCompleter;
        final transport = FakeBridgeTransport(
          onInvoke: (method, _) async {
            if (method == 'getWatchUnlockStatus') {
              statusCalls++;
              return status;
            }
            if (method == 'openWatchUnlockSettings') {
              promptCompleter = Completer<Map<String, dynamic>>();
              return promptCompleter!.future;
            }
            return const {'status': 'OK'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const WatchUnlockScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
          settle: false,
        );
        await tester.pump();
        await tester.pump();
        expect(statusCalls, 1);
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_banner')),
          findsNothing,
        );

        // Tap phone-unlock switch -> openWatchUnlockPrompt('enable') in flight.
        final phoneSwitch = find.byKey(
          const ValueKey('watch_unlock_phone_switch'),
        );
        await tester.tap(phoneSwitch);
        await tester.pump();
        expect(promptCompleter, isNotNull);

        // (a) AppLifecycleState.resumed arrives while prompt IPC is in flight,
        // queuing a refresh that returns 'OK', while openWatchUnlockPrompt fails.
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pump();
        expect(statusCalls, 1);

        status = _unlockStatus(
          unlockWatchSetupPending: true,
          watchUnlockEnrolled: true,
          canEnableWatchUnlock: true,
        );
        promptCompleter!.complete(const {'status': 'UNAVAILABLE'});
        await tester.pump();
        await tester.pump();

        expect(statusCalls, 2);
        expect(
          find.byKey(const ValueKey('watch_unlock_reset_tile')),
          findsOneWidget,
        );
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('watch_unlock_phone_banner')),
            matching: find.text(s.bridgeUnavailableHint),
          ),
          findsOneWidget,
        );

        // (b) Subsequent 1s Phone-unlocks-Watch setup poll returning 'OK'
        // does NOT wipe watch_unlock_phone_banner.
        await tester.pump(const Duration(seconds: 1));
        await tester.pump();
        expect(statusCalls, 3);
        expect(
          find.descendant(
            of: find.byKey(const ValueKey('watch_unlock_phone_banner')),
            matching: find.text(s.bridgeUnavailableHint),
          ),
          findsOneWidget,
        );

        // (c) Later idle AppLifecycleState.resumed returning 'OK' DOES clear
        // watch_unlock_phone_banner.
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pump();
        await tester.pump();
        expect(statusCalls, 4);
        expect(
          find.byKey(const ValueKey('watch_unlock_phone_banner')),
          findsNothing,
        );
        expect(find.text(s.bridgeUnavailableHint), findsNothing);

        // Complete pending setup cleanly so zero timers remain active.
        status = _unlockStatus(
          unlockWatchEnabled: true,
          unlockWatchSetupPending: false,
          watchUnlockEnrolled: true,
        );
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
      },
    );
  });

  group('ClockSyncScreen alarm snooze note', () {
    testWidgets(
      'Shows clockAlarmSnoozeNote on Alarms tab only when alarmsEnabled is true',
      tags: ['widget'],
      (tester) async {
        final s = lookupAppLocalizations(const Locale('en'));
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        var alarmsEnabled = false;
        final transport = FakeBridgeTransport(
          onInvoke: (method, args) async {
            if (method == 'setClockSync' && args?['mode'] == 'alarms') {
              alarmsEnabled = args?['value'] == true;
              return const {'status': 'SAVED'};
            }
            if (method == 'getClockSync') {
              return {
                'status': 'CLOCK_STATUS',
                'clockAppAvailable': true,
                'pairId': '11111111-1111-4111-8111-111111111111',
                'epoch': '22222222-2222-4222-8222-222222222222',
                'alarms': {
                  'status': 'READY',
                  'alarmsEnabled': alarmsEnabled,
                  'alarms': [
                    {
                      'id': 'a1',
                      'label': 'Morning',
                      'hour': 7,
                      'minute': 30,
                      'enabled': true,
                    },
                  ],
                },
                'timers': {
                  'status': 'READY',
                  'timersEnabled': true,
                  'timers': const [],
                },
              };
            }
            return const {'status': 'QUEUED'};
          },
        );

        await pumpWithWatchProviders(
          tester,
          const ClockSyncScreen(),
          transport: transport,
          initialConnection: _androidUnlockConnection(),
        );

        // Disabled -> snooze note hidden.
        final shareSwitch = find.byKey(const ValueKey('clock_share_switch'));
        await scrollIntoView(tester, shareSwitch);
        expect(find.text(s.clockAlarmSnoozeNote), findsNothing);

        // Enable alarms sharing -> snooze note visible below alarms section.
        await tester.tap(shareSwitch);
        await tester.pumpAndSettle();
        await scrollIntoView(
          tester,
          find.byKey(const ValueKey('clock_alarm_snooze_note')),
        );
        expect(find.text(s.clockAlarmSnoozeNote), findsOneWidget);

        // Switch to Timers tab -> snooze note hidden.
        await scrollIntoView(tester, find.text(s.clockTimers));
        await tester.tap(find.text(s.clockTimers));
        await tester.pumpAndSettle();
        expect(find.text(s.clockAlarmSnoozeNote), findsNothing);

        await tester.pumpWidget(const SizedBox());
      },
    );
  });
}

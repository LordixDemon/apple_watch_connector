import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/phone_find_state.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/models/watch_features.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/my_watch/watch_unlock_screen.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/phone_find_panel.dart';
import 'package:apple_watch_companion/widgets/watch_features_panel.dart';
import '../support/channel_mocks.dart';
import '../support/fake_bridge_transport.dart';

Map<String, dynamic> _phoneFindSnapshot({
  bool active = true,
  int behavior = 1,
  bool played = true,
}) => {
  'bridgeAvailable': true,
  'phoneFindAvailable': true,
  'phoneFlashPermission': true,
  'phoneFindKnown': true,
  'phoneFindActive': active,
  'phoneFindBehavior': behavior,
  'phoneFindLocalProbe': true,
  'phoneFindDidPlay': played,
  'phoneFindObservedAt': 1000000,
};

class _UnlockProvider extends ChangeNotifier implements WatchProvider {
  bool available = false;
  final List<String> promptActions = [];

  @override
  Future<Map<String, dynamic>> getWatchUnlockStatus() async {
    if (!available) return const {'status': 'UNAVAILABLE'};
    return const {
      'status': 'OK',
      'watchUnlockSupported': true,
      'androidUnlockPrivilege': true,
      'watchUnlockEnrolled': false,
      'watchUnlockEnabled': false,
      'canEnableWatchUnlock': true,
      'androidTrustAgentActive': false,
      'androidUnlockEligibilityArmed': false,
      'phoneCredentialRequired': false,
      'watchConnected': true,
      'unlockWatchReady': true,
      'unlockWatchEnabled': false,
      'unlockWatchSetupPending': false,
      'unlockWatchWhenWorn': false,
      'phoneDeviceSecure': true,
      'lastPromptResult': '',
    };
  }

  @override
  Future<bool> openWatchUnlockPrompt(String action) async {
    promptActions.add(action);
    return available;
  }

  @override
  Future<bool> openWatchUnlockSettings() => openWatchUnlockPrompt('enable');

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Phone Find state and service', () {
    test(
      'Invalid, absent and disconnected state cannot manufacture an active phone signal',
      tags: ['unit'],
      () {
        expect(PhoneFindState.fromBridge({}).observedAt, isNull);
        expect(
          PhoneFindState.fromBridge({
            ..._phoneFindSnapshot(),
            'bridgeAvailable': false,
          }).active,
          isFalse,
        );
        expect(
          PhoneFindState.fromBridge(_phoneFindSnapshot(behavior: 4)).observedAt,
          isNull,
        );
        expect(
          PhoneFindState.fromBridge(
            _phoneFindSnapshot(played: false),
          ).observedAt,
          isNull,
        );
        expect(
          PhoneFindState.fromBridge(_phoneFindSnapshot(behavior: 2)).active,
          isTrue,
        );
        expect(
          PhoneFindState.fromBridge(
            _phoneFindSnapshot(active: false, behavior: 4),
          ).didPlay,
          isTrue,
        );
      },
    );

    test(
      'Service only accepts exact phone stop receipt and never replays a ping event',
      tags: ['unit'],
      () async {
        var status = 'QUEUED';
        final methods = <String>[];
        mockBridgeChannel((call) async {
          methods.add(call.method);
          return {'status': status};
        });
        final events = StreamController<dynamic>();
        final bridge = WatchBridgeService(events: events.stream);
        final states = <PhoneFindState>[];
        final subscription = bridge.phoneFindStateStream.listen(states.add);
        events.add({'type': 'pingPhone'});
        await Future<void>.delayed(Duration.zero);
        expect(states, isEmpty);
        expect(methods, isEmpty);
        events.add({
          'type': 'connection',
          'data': {..._phoneFindSnapshot(), 'connected': true},
        });
        await Future<void>.delayed(Duration.zero);
        expect(states.last.active, isTrue);
        expect(await bridge.stopPhonePing(), isFalse);
        status = 'APPLIED';
        expect(await bridge.stopPhonePing(), isFalse);
        status = 'STOPPED';
        expect(await bridge.stopPhonePing(), isTrue);
        expect(
          bridge.phoneFindState.active,
          isTrue,
        ); // Receipt is not a new hardware snapshot.
        events.add({
          'type': 'connection',
          'data': {'connected': false, 'bridgeAvailable': false},
        });
        await Future<void>.delayed(Duration.zero);
        expect(states.last.observedAt, isNull);
        await subscription.cancel();
        bridge.dispose();
        await events.close();
      },
    );
  });

  group('WatchFeatures gating', () {
    test(
      'Activation and connection cannot imply feature support',
      tags: ['unit'],
      () {
        final state = WatchConnectionState.fromBridge({
          'connected': true,
          'activationConfirmed': true,
          'features': <String, bool>{},
        });
        expect(state.features.known, isTrue);
        expect(state.features.nativeFaces, isFalse);
        expect(state.features.watchSettings, isFalse);
        expect(WatchFeatures.fromMap(null).known, isFalse);
        expect(
          WatchFeatures.fromMap({'nativeFaces': 'true'}).nativeFaces,
          isFalse,
        );
      },
    );

    test(
      'Unsupported service commands never reach the transport',
      tags: ['unit'],
      () async {
        final transport = FakeBridgeTransport();
        final bridge = WatchBridgeService(transport: transport);
        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'features': <String, bool>{},
        });
        await Future<void>.delayed(Duration.zero);
        for (final method in [
          'addNativeFace',
          'setWatchSetting',
          'sendNotification',
          'stopPhonePing',
        ]) {
          expect(await bridge.invokeBridgeMethod(method), {
            'status': 'UNSUPPORTED_OPERATION',
          });
        }
        expect(transport.invokedMethods, isEmpty);
        expect(await bridge.invokeBridgeMethod('disconnectWatch'), {
          'status': 'QUEUED',
        });
        transport.publishConnection({
          'features': {'nativeFaces': true},
        });
        await Future<void>.delayed(Duration.zero);
        expect(await bridge.invokeBridgeMethod('refreshFaceCollection'), {
          'status': 'QUEUED',
        });
        expect(await bridge.invokeBridgeMethod('setWatchSetting'), {
          'status': 'UNSUPPORTED_OPERATION',
        });

        // Desktop Watch-only features gate watchNotificationSetting on watchSettings,
        // sendNotification/notificationDiagnostics on watchNotifications, and keep
        // Android NotificationListenerService methods gated on notificationRelay.
        transport.publishConnection({
          'features': {'watchSettings': true, 'watchNotifications': true},
        });
        await Future<void>.delayed(Duration.zero);
        expect(
          await bridge.invokeBridgeMethod('setNotificationRelay', {
            'mode': 'watchNotificationSetting',
            'setting': 'coverToMute',
            'enabled': false,
          }),
          {'status': 'QUEUED'},
        );
        expect(
          await bridge.invokeBridgeMethod('sendNotification', {'title': 'T'}),
          {'status': 'QUEUED'},
        );
        expect(await bridge.invokeBridgeMethod('notificationDiagnostics'), {
          'status': 'QUEUED',
        });
        for (final androidOnly in [
          ('listNotificationApps', null),
          (
            'getNotificationAppIcons',
            {
              'packages': ['com.whatsapp'],
            },
          ),
          ('retryPendingNotifications', null),
          ('requestNotificationAccess', null),
          ('setNotificationRelay', {'value': true}),
        ]) {
          expect(
            await bridge.invokeBridgeMethod(androidOnly.$1, androidOnly.$2),
            {'status': 'UNSUPPORTED_OPERATION'},
          );
        }

        bridge.dispose();
        await transport.close();
      },
    );
  });

  group('Phone Find, Features, and Watch Unlock UI', () {
    testWidgets(
      'Stop waits for actual observation and handles refusal without optimistic idle',
      tags: ['widget'],
      (tester) async {
        var state = PhoneFindState.fromBridge(_phoneFindSnapshot());
        final reply = Completer<bool>();
        int calls = 0;
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: PhoneFindPanel(
              state: state,
              clock: () => DateTime.fromMillisecondsSinceEpoch(1000000),
              stop: () {
                calls++;
                return reply.future;
              },
              permission: () async => false,
            ),
          ),
        );
        await tester.pumpWidget(panel());
        expect(find.text("Sound and flashlight are on"), findsOneWidget);
        expect(find.text("Local APK Test"), findsOneWidget);
        await tester.tap(find.text("Stop Alert"));
        await tester.pump();
        expect(calls, 1);
        expect(find.text("Stopping…"), findsOneWidget);
        reply.complete(false);
        await tester.pump();
        expect(find.text("Stop not confirmed"), findsOneWidget);
        expect(find.text("Sound and flashlight are on"), findsOneWidget);
        state = PhoneFindState.fromBridge({
          ..._phoneFindSnapshot(active: false),
          'phoneFindObservedAt': 1000001,
        });
        await tester.pumpWidget(panel());
        expect(find.text("Alert stopped"), findsOneWidget);
        expect(find.text("Stop not confirmed"), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Stale active state retains safe stop; offline state removes the action',
      tags: ['widget'],
      (tester) async {
        var now = DateTime.fromMillisecondsSinceEpoch(1000000);
        var state = PhoneFindState.fromBridge(_phoneFindSnapshot(behavior: 2));
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: PhoneFindPanel(
              state: state,
              clock: () => now,
              stop: () async => true,
              permission: () async => false,
            ),
          ),
        );
        await tester.pumpWidget(panel());
        expect(find.text("Flashlight is on"), findsOneWidget);
        now = now.add(const Duration(seconds: 6));
        await tester.pump(const Duration(seconds: 6));
        expect(find.text("Alert status is stale"), findsOneWidget);
        expect(find.text("Stop Alert"), findsOneWidget);
        state = const PhoneFindState();
        await tester.pumpWidget(panel());
        expect(find.text("Phone service unavailable"), findsOneWidget);
        expect(find.text("Stop Alert"), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Opening permission does not grant it and None is not shown as playback',
      tags: ['widget'],
      (tester) async {
        var state = PhoneFindState.fromBridge({
          ..._phoneFindSnapshot(active: false, behavior: 4),
          'phoneFlashPermission': false,
        });
        Widget panel() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: PhoneFindPanel(
              state: state,
              stop: () async => false,
              permission: () async => true,
            ),
          ),
        );
        await tester.pumpWidget(panel());
        expect(find.text("Request had no sound or flashlight"), findsOneWidget);
        await tester.tap(find.text("Allow Flashlight"));
        await tester.pump();
        expect(find.text("Allow Flashlight"), findsOneWidget);
        state = PhoneFindState.fromBridge(
          _phoneFindSnapshot(active: false, behavior: 4),
        );
        await tester.pumpWidget(panel());
        expect(find.text("Allow Flashlight"), findsNothing);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Unavailable groups stay explicit at compact width',
      tags: ['widget'],
      (tester) async {
        tester.view.physicalSize = const Size(320, 568);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: SingleChildScrollView(
                child: WatchFeaturesPanel(
                  state: WatchConnectionState.fromBridge({
                    'features': <String, bool>{},
                    'wifiAvailable': false,
                  }),
                ),
              ),
            ),
          ),
        );
        expect(find.text('Available Features'), findsOneWidget);
        expect(find.text('Not supported yet'), findsNWidgets(15));
        expect(find.text('Available'), findsNothing);
        expect(find.text('Wallet & Apple Pay'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    test(
      'WatchFeatures gates all 10 Wallet and Readiness methods under watchWallet',
      tags: ['unit'],
      () {
        final disabled = WatchFeatures.fromMap({'watchWallet': false});
        final enabled = WatchFeatures.fromMap({'watchWallet': true});
        expect(disabled.watchWallet, isFalse);
        expect(enabled.watchWallet, isTrue);
        for (final method in const [
          'getWatchWalletState',
          'refreshWatchWallet',
          'stageWatchWalletPassFromPath',
          'beginWatchWalletPassUpload',
          'appendWatchWalletPassUpload',
          'finishWatchWalletPassUpload',
          'cancelWatchWalletPassUpload',
          'removeWatchWalletPass',
          'getWatchReadinessState',
          'refreshWatchReadiness',
        ]) {
          expect(WatchFeatures.featureForCommand(method), 'watchWallet');
          expect(disabled.supportsCommand(method), isFalse, reason: method);
          expect(enabled.supportsCommand(method), isTrue, reason: method);
        }
      },
    );

    for (final locale in Strings.supportedLocales) {
      testWidgets(
        'Watch unlock handles Bridge availability in ${locale.languageCode}',
        tags: ['widget'],
        (tester) async {
          final provider = _UnlockProvider();
          await tester.pumpWidget(
            ChangeNotifierProvider<WatchProvider>.value(
              value: provider,
              child: CupertinoApp(
                locale: locale,
                localizationsDelegates: AppLocalizations.localizationsDelegates,
                supportedLocales: Strings.supportedLocales,
                home: const WatchUnlockScreen(),
              ),
            ),
          );
          await tester.pumpAndSettle();
          final strings = lookupAppLocalizations(locale);
          expect(find.text(strings.androidWatchUnlockDetails), findsOneWidget);
          expect(
            find.byKey(const ValueKey('watch_unlock_unavailable_banner')),
            findsOneWidget,
          );
          expect(find.text(strings.bridgeUnavailableHint), findsOneWidget);
          expect(
            tester
                .widget<CupertinoSwitch>(
                  find.byKey(const ValueKey('watch_unlock_phone_switch')),
                )
                .onChanged,
            isNull,
          );

          provider.available = true;
          tester.binding.handleAppLifecycleStateChanged(
            AppLifecycleState.resumed,
          );
          await tester.pumpAndSettle();

          expect(
            find.byKey(const ValueKey('watch_unlock_unavailable_banner')),
            findsNothing,
          );
          final phoneSwitch = find.byKey(
            const ValueKey('watch_unlock_phone_switch'),
          );
          await tester.ensureVisible(phoneSwitch);
          await tester.tap(phoneSwitch);
          await tester.pumpAndSettle();
          expect(provider.promptActions, ['enable']);
        },
      );
    }
  });

  group('Calendar feature gating', () {
    test(
      'Calendar phone services commands require phoneServices and probe is absent',
      tags: ['unit'],
      () {
        for (final method in [
          'getCalendarStatus',
          'setCalendarEnabled',
          'syncCalendar',
          'requestCalendarPermission',
        ]) {
          expect(WatchFeatures.featureForCommand(method), 'phoneServices');
        }
        expect(WatchFeatures.featureForCommand('syncEventKitProbe'), isNot('phoneServices'));
        final disabled = WatchFeatures.fromMap({'phoneServices': false});
        expect(disabled.supportsCommand('setCalendarEnabled'), isFalse);
        expect(disabled.supportsCommand('syncCalendar'), isFalse);
        final enabled = WatchFeatures.fromMap({'phoneServices': true});
        expect(enabled.supportsCommand('setCalendarEnabled'), isTrue);
        expect(enabled.supportsCommand('syncCalendar'), isTrue);
      },
    );
  });
}

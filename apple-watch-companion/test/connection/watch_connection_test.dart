import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations_en.dart';
import 'package:apple_watch_companion/l10n/strings.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/providers/watch_connection_provider.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/screens/connection/watch_connection_screen.dart';
import 'package:apple_watch_companion/screens/connection/watch_diagnostics_screen.dart';
import 'package:apple_watch_companion/screens/connection/widgets/connection_action_section.dart';
import 'package:apple_watch_companion/screens/connection/widgets/saved_watch_section.dart';
import 'package:apple_watch_companion/services/companion_platform.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/theme/ios_theme.dart';
import 'package:apple_watch_companion/widgets/watch_connection_card.dart';
import 'package:apple_watch_companion/widgets/watch_setup_panel.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

void main() {
  const token = '125c3d32-adf0-4d49-bc7c-6ed0f7b8a999';
  late FakeBridgeTransport transport;
  late WatchBridgeService bridge;
  late WatchConnectionProvider connection;
  Completer<dynamic>? pendingInvoke;

  Future<void> observe(Map<String, dynamic> data) async {
    final observed = bridge.connectionStream.first;
    transport.publishConnection({
      'bridgeAvailable': true,
      'identityKnown': true,
      'bluetoothPermission': true,
      ...data,
    });
    await observed;
    await Future<void>.value();
  }

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    Strings.resetToDefault();
    pendingInvoke = null;
    transport = FakeBridgeTransport(
      onInvoke: (method, args) =>
          pendingInvoke?.future ?? Future.value({'status': 'QUEUED'}),
    );
    bridge = WatchBridgeService(transport: transport);
    connection = WatchConnectionProvider(bridge: bridge);
  });

  tearDown(() async {
    Strings.resetToDefault();
    connection.dispose();
    bridge.dispose();
    await transport.close();
  });

  group('WatchConnectionProvider state and commands', () {
    test(
      'No fixed hardware exists before identity, and foreign identity clears old readings',
      tags: ['unit'],
      () async {
        expect(bridge.currentDevice.modelIdentifier, '—');
        expect(bridge.currentDevice.caseMaterial, '—');
        await observe({
          'hasPair': true,
          'pairId': 'first',
          'productType': 'Watch7,5',
          'connected': true,
          'batteryLevel': 66,
        });
        expect(bridge.currentDevice.name, 'Apple Watch Ultra 2');
        expect(bridge.currentDevice.id, 'first');
        await observe({
          'hasPair': true,
          'pairId': 'second',
          'productType': 'Watch99,1',
        });
        expect(bridge.currentDevice.name, 'Apple Watch (Watch99,1)');
        expect(bridge.currentDevice.caseSize, '—');
        expect(bridge.currentDevice.batteryLevel, -1);
        expect(bridge.currentDevice.activeFaceId, '');
      },
    );

    test(
      'Ultra 1 identity is displayed without assuming Ultra 2 hardware',
      tags: ['unit'],
      () async {
        await observe({
          'hasPair': true,
          'pairId': 'ultra-first-generation',
          'productType': 'Watch6,18',
          'connected': true,
          'operationalEligible': true,
          'batteryLevel': 51,
        });
        expect(connection.state.modelName, 'Apple Watch Ultra');
        expect(bridge.currentDevice.modelIdentifier, 'Watch6,18');
        expect(bridge.currentDevice.name, 'Apple Watch Ultra');
        expect(bridge.currentDevice.caseSize, '49 mm');
        expect(bridge.currentDevice.batteryLevel, 51);
      },
    );

    test(
      'Disconnected saved identity remains selectable without showing connected telemetry',
      tags: ['unit'],
      () async {
        await observe({
          'hasPair': true,
          'pairId': 'same-pair',
          'productType': 'Watch7,5',
          'operationalEligible': true,
        });
        expect(connection.state.canConnect, isTrue);
        expect(connection.state.canPair, isFalse);
        await connection.connect();
        expect(transport.calls.single.method, 'connectWatch');
        expect(transport.calls.single.arguments, {'pairId': 'same-pair'});
        expect(connection.state.connected, isFalse);
        expect(connection.state.status, 'DISCONNECTED');
      },
    );

    test(
      'Unknown store and saved pair never permit a fresh pair',
      tags: ['unit'],
      () async {
        expect(await connection.pair(), 'REJECTED');
        await observe({'hasPair': true, 'pairId': 'saved'});
        expect(await connection.pair(), 'REJECTED');
        expect(transport.calls, isEmpty);
        await observe({'hasPair': false});
        expect(await connection.pair(), 'QUEUED');
        expect(connection.state.setupRunning, isFalse);
      },
    );

    test(
      'Optical recognition requires an explicit matching idle pair request and never implies completion',
      tags: ['unit'],
      () async {
        expect(
          await connection.pairOptically(token, previousPair: null),
          'REJECTED',
        );
        await observe({'hasPair': false});
        expect(
          await connection.pairOptically('invalid', previousPair: null),
          'REJECTED',
        );
        expect(
          await connection.pairOptically(token, previousPair: null),
          'QUEUED',
        );
        expect(transport.calls.single.method, 'beginOpticalPairing');
        expect(transport.calls.single.arguments, {'opticalToken': token});
        expect(connection.state.hasPair, isFalse);
        expect(connection.state.connected, isFalse);
        transport.calls.clear();
        await observe({'hasPair': true, 'pairId': 'saved'});
        expect(
          await connection.pairOptically(token, previousPair: null),
          'REJECTED',
        );
        expect(
          await connection.pairOptically(token, previousPair: 'other'),
          'REJECTED',
        );
        expect(
          await connection.pairOptically(token, previousPair: 'saved'),
          'QUEUED',
        );
        expect(transport.calls.single.method, 'replacePairOptically');
        expect(transport.calls.single.arguments, {
          'pairId': 'saved',
          'opticalToken': token,
        });
        expect(connection.state.operationalEligible, isFalse);
        transport.calls.clear();
        await observe({
          'hasPair': true,
          'pairId': 'saved',
          'setupRunning': true,
        });
        expect(
          await connection.pairOptically(token, previousPair: 'saved'),
          'REJECTED',
        );
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'PIN is accepted only during native PIN request; receipt does not finish setup',
      tags: ['unit'],
      () async {
        expect(await connection.submitPin('123456'), 'REJECTED');
        await observe({
          'setupRunning': true,
          'pinRequired': true,
          'setupPhase': 'PIN_REQUIRED',
        });
        expect(await connection.submitPin('１２３４５６'), 'REJECTED');
        expect(await connection.submitPin('123456'), 'QUEUED');
        expect(connection.state.setupPhase, 'PIN_REQUIRED');
        expect(connection.state.connected, isFalse);
        expect(connection.state.operationalEligible, isFalse);
        await observe({'setupRunning': true, 'setupPhase': 'SYNCING'});
        expect(await connection.submitPin('123456'), 'REJECTED');
      },
    );

    test(
      'Selection accepts only an observed opaque candidate during discovery',
      tags: ['unit'],
      () async {
        await observe({
          'setupRunning': true,
          'setupPhase': 'DISCOVERING',
          'discoveredWatches': [
            {
              'token': token,
              'productType': 'Watch7,5',
              'watchOs': '26.2',
              'rssi': -50,
            },
            {
              'token': 'bad',
              'productType': 'Watch7,5',
              'watchOs': '26.2',
              'rssi': -50,
            },
          ],
        });
        expect(connection.state.discoveredWatches.length, 1);
        expect(await connection.selectWatch('unknown'), 'REJECTED');
        expect(await connection.selectWatch(token), 'QUEUED');
        expect(transport.calls.single.method, 'selectDiscoveredWatch');
        expect(transport.calls.single.arguments, {'discoveryToken': token});
        await observe({'setupRunning': true, 'setupPhase': 'SECURITY'});
        expect(await connection.selectWatch(token), 'REJECTED');
      },
    );

    test(
      'Pending command blocks repeated taps and late receipt does not invent state',
      tags: ['unit'],
      () async {
        pendingInvoke = Completer();
        final result = connection.command('disconnectWatch');
        expect(await connection.command('beginPairing'), 'BUSY');
        pendingInvoke!.complete({'status': 'QUEUED'});
        expect(await result, 'QUEUED');
        expect(connection.state, isA<WatchConnectionState>());
        expect(connection.state.connected, isFalse);
      },
    );

    test(
      'IPC loss clears connected identity projections and permissions',
      tags: ['unit'],
      () async {
        await observe({
          'connected': true,
          'hasPair': true,
          'pairId': 'pair',
          'productType': 'Watch7,5',
        });
        final lost = bridge.connectionStream.first;
        transport.controller.addError(StateError('Binder unavailable'));
        await lost;
        expect(connection.state.bridgeAvailable, isFalse);
        expect(connection.state.canPair, isFalse);
        expect(bridge.currentDevice.modelIdentifier, '—');
      },
    );

    test(
      'Activation cannot remain labeled as activating or imply a watch face',
      tags: ['unit'],
      () {
        const state = WatchConnectionState(
          hasPair: true,
          activationConfirmed: true,
          setupRunning: true,
          setupPhase: 'ACTIVATING',
        );
        expect(state.effectiveSetupPhase, 'ACTIVATED');
        expect(state.setupWorking, isFalse);
        expect(state.needsWatchConfirmation, isTrue);
        expect(state.operationalEligible, isFalse);
      },
    );

    test(
      'Progress clears queued receipts, including receipts arriving late',
      tags: ['unit'],
      () async {
        await observe({'setupRunning': true, 'setupPhase': 'ACTIVATING'});
        await connection.command('activationResponse');
        expect(connection.receipt, 'QUEUED');
        await observe({
          'setupRunning': true,
          'setupPhase': 'ACTIVATED',
          'activationConfirmed': true,
        });
        expect(connection.receipt, isNull);
        pendingInvoke = Completer();
        final command = connection.command('confirmSetup');
        await observe({'setupRunning': true, 'setupPhase': 'STOPPING'});
        pendingInvoke!.complete({'status': 'QUEUED'});
        expect(await command, 'QUEUED');
        expect(connection.receipt, isNull);
        expect(connection.state.operationalEligible, isFalse);
      },
    );

    test(
      'Completion and resume actions remain bound to the pair shown in the dialog',
      tags: ['unit'],
      () async {
        await observe({
          'hasPair': true,
          'pairId': 'first',
          'activationConfirmed': true,
        });
        expect(connection.state.canConfirmSetup, isTrue);
        await observe({
          'hasPair': true,
          'pairId': 'second',
          'activationConfirmed': true,
        });
        expect(await connection.confirmSetup('first'), 'REJECTED');
        expect(await connection.resumeSetup('first'), 'REJECTED');
        expect(transport.calls, isEmpty);
        await observe({
          'hasPair': true,
          'pairId': 'second',
          'activationConfirmed': true,
          'operationalEligible': true,
        });
        expect(await connection.confirmSetup('second'), 'REJECTED');
        expect(await connection.resumeSetup('second'), 'REJECTED');
        expect(transport.calls, isEmpty);
      },
    );

    test(
      'WatchConnectionProvider suppresses UI rebuilds on journal-only updates and notifies once on command completion',
      tags: ['unit'],
      () async {
        var notifications = 0;
        connection.addListener(() => notifications++);

        transport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': 'pair-1',
          'bridgeJournal': 'line 1',
        });
        await Future<void>.delayed(Duration.zero);
        expect(notifications, 1);
        expect(connection.journalListenable.value, 'line 1');

        // Journal-only updates update journalListenable without rebuilding WatchConnectionProvider listeners.
        for (var i = 2; i <= 5; i++) {
          transport.publishConnection({
            'bridgeAvailable': true,
            'connected': true,
            'pairId': 'pair-1',
            'bridgeJournal': 'line $i',
          });
        }
        await Future<void>.delayed(Duration.zero);
        expect(notifications, 1);
        expect(connection.journalListenable.value, 'line 5');
        expect(connection.state.journal, 'line 5');

        // Command emits once for sending=true and once on completion (2 total, not 3).
        notifications = 0;
        expect(await connection.command('disconnectWatch'), 'QUEUED');
        expect(notifications, 2);
      },
    );

    test(
      'WatchConnectionProvider survives late stream events after dispose and resets sending on unexpected error',
      tags: ['unit'],
      () async {
        final errTransport = FakeBridgeTransport(
          onInvoke: (method, arguments) async => throw StateError('boom'),
        );
        final errBridge = WatchBridgeService(transport: errTransport);
        final errProvider = WatchConnectionProvider(bridge: errBridge);

        var notifications = 0;
        errProvider.addListener(() => notifications++);

        final receipt = await errProvider.command('disconnectWatch');
        expect(receipt, 'UNAVAILABLE');
        expect(errProvider.sending, isFalse);
        expect(notifications, 2);

        // Disposing twice is idempotent and late events do not throw.
        errProvider.dispose();
        errProvider.dispose();
        errTransport.publishConnection({
          'bridgeAvailable': true,
          'connected': true,
          'pairId': 'late-pair',
        });
        await Future<void>.delayed(Duration.zero);

        errBridge.dispose();
        await errTransport.close();
      },
    );

    test(
      'ConnectionPrimaryActionSection maps every receipt status cleanly',
      tags: ['unit'],
      () {
        final s = AppLocalizationsEn();
        expect(
          ConnectionPrimaryActionSection.receiptMessage('APPLIED', s),
          s.bluetoothAdapterSaved,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage('QUEUED', s),
          s.connectionRequestAccepted,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage('OPENED', s),
          s.connectionPermissionRequired,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage(
            'PERMISSION_REQUIRED',
            s,
          ),
          s.connectionPermissionRequired,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage('BUSY', s),
          s.connectionBusy,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage(
            'WATCH_PROTOCOL_UNAVAILABLE',
            s,
          ),
          s.watchPairingUnavailable,
        );
        expect(
          ConnectionPrimaryActionSection.receiptMessage('OTHER', s),
          s.connectionRequestRejected,
        );
      },
    );
  });

  group('WatchConnectionScreen, WatchConnectionCard, and WatchSetupPanel UI', () {
    testWidgets(
      'Every setup surface follows observed phases; delivery is not completion',
      tags: ['widget'],
      (tester) async {
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              home: Consumer<WatchConnectionProvider>(
                builder: (_, value, _) => CupertinoPageScaffold(
                  child: Column(
                    children: [
                      WatchConnectionCard(state: value.state),
                      WatchSetupPanel(connection: value),
                    ],
                  ),
                ),
              ),
            ),
          ),
        );
        const stages = [
          ('STARTING', 'Starting the watch session…', true),
          ('DISCOVERING', 'Looking for a watch…', true),
          ('CONNECTING', 'Connecting to the discovered watch…', true),
          ('SECURITY', 'Establishing a secure pair…', true),
          ('IDS', 'Connecting watch services…', true),
          ('REGISTRY', 'Reading watch configuration…', true),
          ('CONFIGURING', 'Applying watch settings…', true),
          ('ACTIVATING', 'Activating with Apple…', true),
          ('ACTIVATED', 'Watch activated', false),
          ('SYNCING', 'Synchronizing watch setup…', true),
          (
            'WAITING_FOR_WATCH',
            'Initial synchronization sent. Check your watch.',
            false,
          ),
          (
            'VERIFYING_RECONNECT',
            'Watch setup observed. Connection verification pending.',
            false,
          ),
          ('STOPPING', 'Disconnecting…', true),
          ('STOPPED', 'Setup connection stopped', false),
          (
            'FAILED',
            'The setup session ended with an error. Check the journal.',
            false,
          ),
          ('VERIFIED', 'Watch setup complete', false),
        ];
        for (final (phase, label, working) in stages) {
          await tester.runAsync(
            () => observe({
              'setupRunning': true,
              'setupPhase': phase,
              'hasPair': true,
              'pairId': 'pair',
            }),
          );
          await tester.pump();
          expect(find.text(label), findsNWidgets(2), reason: phase);
          expect(
            find.byType(CupertinoActivityIndicator),
            working ? findsNWidgets(2) : findsNothing,
            reason: phase,
          );
          expect(connection.state.operationalEligible, isFalse, reason: phase);
        }
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Visible-face confirmation works during the retained setup session',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(
          () => observe({
            'hasPair': true,
            'pairId': 'actual-pair',
            'activationConfirmed': true,
            'setupRunning': true,
            'setupPhase': 'WAITING_FOR_WATCH',
          }),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              theme: IosTheme.cupertinoDarkTheme,
              home: const WatchConnectionScreen(),
            ),
          ),
        );
        final finish = find.text('Finish setup');
        await tester.ensureVisible(finish);
        await tester.tap(finish);
        await tester.pumpAndSettle();
        expect(
          find.text('Does your watch show its watch face?'),
          findsOneWidget,
        );
        await tester.tap(find.text('The watch face is visible'));
        await tester.pumpAndSettle();
        expect(transport.calls.single.method, 'confirmSetup');
        expect(transport.calls.single.arguments, {'pairId': 'actual-pair'});
        expect(connection.state.operationalEligible, isFalse);
        expect(connection.state.effectiveSetupPhase, 'WAITING_FOR_WATCH');
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Activated idle pair finishes instead of resuming; native completion removes stale setup UI',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(
          () => observe({
            'hasPair': true,
            'pairId': 'actual-pair',
            'activationConfirmed': true,
            'setupPhase': 'FAILED',
          }),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              theme: IosTheme.cupertinoDarkTheme,
              home: const WatchConnectionScreen(),
            ),
          ),
        );
        expect(find.text('Continue setup'), findsNothing);
        expect(find.text('Finish setup'), findsOneWidget);
        await tester.ensureVisible(find.text('Finish setup'));
        await tester.tap(find.text('Finish setup'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('The watch face is visible'));
        await tester.pumpAndSettle();
        expect(transport.calls.single.method, 'confirmSetup');
        expect(connection.state.operationalEligible, isFalse);
        await tester.runAsync(
          () => observe({
            'hasPair': true,
            'pairId': 'actual-pair',
            'activationConfirmed': true,
            'operationalEligible': true,
            'setupRunning': true,
            'setupPhase': 'FAILED',
            'connected': true,
            'bluetoothLink': true,
            'connectionStatus': 'CONNECTED',
          }),
        );
        await tester.pump();
        expect(find.text('Continue setup'), findsNothing);
        expect(find.text('Finish setup'), findsNothing);
        expect(find.text('Stop setup'), findsNothing);
        expect(find.byType(WatchSetupPanel), findsNothing);
        tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position
            .jumpTo(0);
        await tester.pump();
        expect(find.text('Disconnect'), findsOneWidget);
        expect(WatchConnectionCard.statusText(connection.state), 'Connected');
        expect(find.text('Connected'), findsOneWidget);
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Activation-only retry requires the explicit still-setting-up choice',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(
          () => observe({
            'hasPair': true,
            'pairId': 'actual-pair',
            'activationConfirmed': true,
            'setupPhase': 'WAITING_FOR_WATCH',
          }),
        );
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              theme: IosTheme.cupertinoDarkTheme,
              home: const WatchConnectionScreen(),
            ),
          ),
        );
        final retry = find.text('My watch still shows setup');
        await tester.ensureVisible(retry);
        await tester.tap(retry);
        await tester.pumpAndSettle();
        expect(transport.calls, isEmpty);
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(transport.calls, isEmpty);
        await tester.tap(retry);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Resume synchronization').last);
        await tester.pumpAndSettle();
        expect(transport.calls.single.method, 'resumeSetup');
        expect(transport.calls.single.arguments, {'pairId': 'actual-pair'});
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Empty store offers real camera recognition and PIN fallback without a fake model',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(() => observe({'hasPair': false}));
        await tester.pump();
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              theme: IosTheme.cupertinoDarkTheme,
              home: const WatchConnectionScreen(),
            ),
          ),
        );
        expect(find.text('No paired watch'), findsOneWidget);
        expect(find.text('Apple Watch Ultra 2'), findsNothing);
        expect(find.text('Pair with Camera'), findsOneWidget);
        await tester.tap(find.text('Pair Apple Watch'));
        await tester.pump();
        expect(transport.calls.single.method, 'beginPairing');
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'PIN and activation forms clear secrets before waiting for receipt',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(
          () => observe({
            'setupRunning': true,
            'pinRequired': true,
            'setupPhase': 'PIN_REQUIRED',
          }),
        );
        await tester.pump();
        await tester.pumpWidget(
          ChangeNotifierProvider.value(
            value: connection,
            child: CupertinoApp(
              home: CupertinoPageScaffold(
                child: SafeArea(
                  child: Consumer<WatchConnectionProvider>(
                    builder: (_, value, _) =>
                        WatchSetupPanel(connection: value),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.enterText(find.byType(CupertinoTextField), '123456');
        await tester.pump();
        pendingInvoke = Completer();
        await tester.tap(find.text('Send code'));
        await tester.pump();
        expect(
          tester
              .widget<CupertinoTextField>(find.byType(CupertinoTextField))
              .controller!
              .text,
          '',
        );
        expect(transport.calls.single.arguments!['pin'], '123456');
        pendingInvoke!.complete({'status': 'QUEUED'});
        await tester.pump();
        await tester.runAsync(
          () => observe({
            'setupRunning': true,
            'setupPhase': 'ACTIVATION_INPUT',
            'activationChallengeId': 9,
            'activationFields': ['login', 'password'],
          }),
        );
        await tester.pump();
        await tester.enterText(
          find.byType(CupertinoTextField).at(0),
          'owner@example.test',
        );
        await tester.enterText(
          find.byType(CupertinoTextField).at(1),
          'test-password',
        );
        await tester.pump();
        pendingInvoke = Completer();
        await tester.tap(find.text('Continue activation'));
        await tester.pump();
        for (final input in tester.widgetList<CupertinoTextField>(
          find.byType(CupertinoTextField),
        )) {
          expect(input.controller!.text, '');
        }
        expect(connection.state.challengeId, 9);
        pendingInvoke!.complete({'status': 'QUEUED'});
        await tester.pump();
        await tester.pumpWidget(const SizedBox());
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'WatchConnectionCard never displays -1% sentinel battery',
      tags: ['widget'],
      (tester) async {
        final state = WatchConnectionState.fromBridge({
          'bridgeAvailable': true,
          'identityKnown': true,
          'hasPair': true,
          'connected': true,
          'operationalEligible': true,
          'productType': 'Watch7,12',
          'pairId': '11111111-1111-4111-8111-111111111111',
        });
        await tester.pumpWidget(
          CupertinoApp(
            home: Center(
              child: SizedBox(
                width: 360,
                child: WatchConnectionCard(
                  state: state,
                  batteryLevel: -1,
                  isCharging: false,
                ),
              ),
            ),
          ),
        );
        expect(tester.takeException(), isNull);
        expect(find.text('-1%'), findsNothing);
        expect(find.text('Apple Watch Ultra 3'), findsOneWidget);
        expect(find.text('49 mm'), findsOneWidget);
      },
    );

    testWidgets(
      'WatchConnectionScreen lets owner remove a saved watch after confirmation',
      tags: ['widget'],
      (tester) async {
        final removeTransport = FakeBridgeTransport();
        removeTransport.onInvoke = (method, arguments) async {
          if (method == 'unpairWatch') {
            removeTransport.publishConnection({
              'bridgeAvailable': true,
              'identityKnown': true,
              'hasPair': false,
              'connected': false,
              'bluetoothPermission': true,
            });
            return {'status': 'APPLIED'};
          }
          return {'status': 'QUEUED'};
        };
        final removeBridge = WatchBridgeService(transport: removeTransport);
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final provider = WatchProvider(
          storage: storage,
          bridge: removeBridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final removeConn = WatchConnectionProvider(bridge: removeBridge);

        removeTransport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'hasPair': true,
          'pairId': token,
          'productType': 'Watch7,5',
          'operationalEligible': true,
          'connected': false,
          'bluetoothPermission': true,
        });

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: provider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: removeConn,
              ),
            ],
            child: const CupertinoApp(home: WatchConnectionScreen()),
          ),
        );
        await tester.pumpAndSettle();

        await tester.drag(find.byType(Scrollable).first, const Offset(0, -600));
        await tester.pumpAndSettle();
        await tester.ensureVisible(find.text('Remove Saved Watch'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Remove Saved Watch'));
        await tester.pumpAndSettle();

        expect(find.text('Remove Watch'), findsOneWidget);
        await tester.tap(find.text('Remove Watch'));
        await tester.pumpAndSettle();

        expect(
          removeTransport.calls.any(
            (c) => c.method == 'unpairWatch' && c.arguments?['pairId'] == token,
          ),
          isTrue,
        );
        expect(removeConn.state.hasPair, isFalse);
        expect(find.text('No paired watch'), findsOneWidget);
        expect(tester.takeException(), isNull);

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        removeConn.dispose();
        provider.dispose();
        removeBridge.dispose();
        await removeTransport.close();
      },
    );

    testWidgets(
      'SavedWatchSection renders forget action when paired or identity unknown',
      tags: ['widget'],
      (tester) async {
        var forgetTapped = false;
        await tester.pumpWidget(
          CupertinoApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            locale: const Locale('en'),
            home: CupertinoPageScaffold(
              child: ListView(
                children: [
                  SavedWatchSection(
                    state: const WatchConnectionState(
                      bridgeAvailable: true,
                      identityKnown: false,
                      hasPair: false,
                    ),
                    enabled: true,
                    onForgetWatch: () => forgetTapped = true,
                  ),
                ],
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('Remove Saved Watch'), findsOneWidget);
        await tester.tap(find.text('Remove Saved Watch'));
        expect(forgetTapped, isTrue);
      },
    );

    testWidgets(
      'PingWatchListTile enforces 3s cooldown after QUEUED, reports errors, and clears on disconnect',
      tags: ['widget'],
      (tester) async {
        var calls = 0;
        var nextStatus = 'QUEUED';
        var connected = true;

        Widget buildTile() => CupertinoApp(
          home: CupertinoPageScaffold(
            child: PingWatchListTile(
              enabled: true,
              connected: connected,
              onPing: () async {
                calls++;
                return nextStatus;
              },
            ),
          ),
        );

        await tester.pumpWidget(buildTile());
        expect(find.text('Ping Apple Watch'), findsOneWidget);

        // Tap -> QUEUED -> shows green receipt and blocks repeat taps during 3s cooldown.
        await tester.tap(find.byKey(const ValueKey('ping-watch-tile')));
        await tester.pump();
        expect(calls, 1);
        expect(find.text('Ping sent to Apple Watch.'), findsOneWidget);

        await tester.tap(find.byKey(const ValueKey('ping-watch-tile')));
        await tester.pump();
        expect(calls, 1);

        // After 3s cooldown expires, tile re-enables and can report an error receipt.
        await tester.pump(const Duration(seconds: 3));
        nextStatus = 'UNAVAILABLE';
        await tester.tap(find.byKey(const ValueKey('ping-watch-tile')));
        await tester.pump();
        expect(calls, 2);
        expect(find.text('Could not ping Apple Watch.'), findsOneWidget);

        // Disconnect clears inline receipt.
        connected = false;
        await tester.pumpWidget(buildTile());
        expect(find.text('Could not ping Apple Watch.'), findsNothing);
      },
    );

    testWidgets(
      'Wi-Fi credentials dialog initializes saved security/hidden and forwards WPA3 + hidden on submit',
      tags: ['widget'],
      (tester) async {
        await tester.runAsync(
          () => observe({
            'hasPair': true,
            'pairId': token,
            'connected': true,
            'operationalEligible': true,
            'wifiAvailable': true,
            'savedWifiSsid': 'HomeNet',
            'wifiSavedSecurity': 'WPA2_WPA3_TRANSITION',
            'wifiSavedHidden': true,
          }),
        );
        expect(connection.state.wifiSavedSecurity, 'WPA2_WPA3_TRANSITION');
        expect(connection.state.wifiSavedHidden, isTrue);

        await tester.pumpWidget(
          ChangeNotifierProvider<WatchConnectionProvider>.value(
            value: connection,
            child: const CupertinoApp(home: WatchConnectionScreen()),
          ),
        );
        await tester.pumpAndSettle();

        final wifiTile = find.text('Send phone Wi-Fi network');
        await tester.ensureVisible(wifiTile);
        await tester.tap(wifiTile);
        await tester.pumpAndSettle();

        // Initialized from WatchConnectionState.
        final selector = tester
            .widget<CupertinoSlidingSegmentedControl<String>>(
              find.byKey(const ValueKey('wifi-security-selector')),
            );
        expect(selector.groupValue, 'WPA2_WPA3_TRANSITION');
        expect(
          tester
              .widget<CupertinoSwitch>(
                find.byKey(const ValueKey('wifi-hidden-switch')),
              )
              .value,
          isTrue,
        );

        // Switch security to WPA3_SAE, keep hidden true, enter valid password, and send.
        await tester.tap(find.text('WPA3'));
        await tester.pumpAndSettle();
        await tester.enterText(
          find.byKey(const ValueKey('wifi-password-field')),
          'CorrectHorse123',
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Save & Send to Watch'));
        await tester.pumpAndSettle();

        final syncCall = transport.calls.lastWhere(
          (c) => c.method == 'syncWifi',
        );
        expect(syncCall.arguments?['ssid'], 'HomeNet');
        expect(syncCall.arguments?['password'], 'CorrectHorse123');
        expect(syncCall.arguments?['security'], 'WPA3_SAE');
        expect(syncCall.arguments?['hidden'], isTrue);

        await tester.tap(find.text('OK'));
        await tester.pumpAndSettle();
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'WatchDiagnosticsScreen exposes cross-platform Sysdiagnose inventory and collect confirmation on Desktop',
      tags: ['widget'],
      (tester) async {
        const pair = '11111111-1111-4111-8111-111111111111';
        const epoch = '22222222-2222-4222-8222-222222222222';
        final diagTransport = FakeBridgeTransport(
          onInvoke: (method, args) async => {'status': 'QUEUED'},
        );
        final diagBridge = WatchBridgeService(
          transport: diagTransport,
          platform: CompanionPlatform.desktop,
        );
        final storage = SettingsStorage(await SharedPreferences.getInstance());
        final diagProvider = WatchProvider(
          storage: storage,
          bridge: diagBridge,
          apiService: NoNetworkWatchFaceApi(),
        );
        final diagConn = WatchConnectionProvider(bridge: diagBridge);

        diagTransport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'hasPair': true,
          'connected': true,
          'pairId': pair,
          'faceCollectionPair': pair,
          'faceCollectionEpoch': epoch,
          'sysdiagnoseObservedAt': 1750000001000,
          'sysdiagnoseEntryCount': 2,
          'sysdiagnoseArchives': [
            'sysdiagnose_2026_watch.tar.gz',
            '../bad-traversal.tar.gz',
            'sysdiagnose_2026_second.tar.gz',
          ],
        });

        await tester.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider<WatchProvider>.value(value: diagProvider),
              ChangeNotifierProvider<WatchConnectionProvider>.value(
                value: diagConn,
              ),
            ],
            child: const CupertinoApp(home: WatchDiagnosticsScreen()),
          ),
        );
        await tester.pumpAndSettle();

        // Visible on desktop (outside androidDiagnostics guard).
        await tester.scrollUntilVisible(
          find.text('Watch Sysdiagnose'),
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(find.text('Watch Sysdiagnose'), findsOneWidget);
        await tester.scrollUntilVisible(
          find.text('sysdiagnose_2026_second.tar.gz'),
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        expect(find.text('2 archives on Apple Watch'), findsOneWidget);
        expect(find.text('sysdiagnose_2026_watch.tar.gz'), findsOneWidget);
        expect(find.text('sysdiagnose_2026_second.tar.gz'), findsOneWidget);
        expect(find.text('../bad-traversal.tar.gz'), findsNothing);

        // Tap List Archives -> sends listWatchSysdiagnose with pairId/epoch.
        final listTile = find.byKey(const ValueKey('sysdiagnose-list-tile'));
        await tester.ensureVisible(listTile);
        await tester.tap(listTile);
        await tester.pumpAndSettle();
        expect(
          diagTransport.calls
              .lastWhere((c) => c.method == 'listWatchSysdiagnose')
              .arguments,
          {'pairId': pair, 'epoch': epoch},
        );

        // Tap Collect -> confirmation dialog -> Collect -> sends collectWatchSysdiagnose.
        final collectTile = find.byKey(
          const ValueKey('sysdiagnose-collect-tile'),
        );
        await tester.scrollUntilVisible(
          collectTile,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(collectTile);
        await tester.pumpAndSettle();
        expect(find.text('Collect Watch Sysdiagnose?'), findsOneWidget);
        await tester.tap(find.widgetWithText(CupertinoDialogAction, 'Collect'));
        await tester.pumpAndSettle();
        expect(
          diagTransport.calls
              .lastWhere((c) => c.method == 'collectWatchSysdiagnose')
              .arguments,
          {'pairId': pair, 'epoch': epoch},
        );

        // Empty inventory (entryCount: 0) renders localized empty message.
        diagTransport.publishConnection({
          'bridgeAvailable': true,
          'identityKnown': true,
          'hasPair': true,
          'connected': true,
          'pairId': pair,
          'faceCollectionPair': pair,
          'faceCollectionEpoch': epoch,
          'sysdiagnoseObservedAt': 1750000002000,
          'sysdiagnoseEntryCount': 0,
          'sysdiagnoseArchives': <String>[],
        });
        await tester.pumpAndSettle();
        expect(
          find.text('No sysdiagnose archives on Apple Watch'),
          findsOneWidget,
        );

        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        diagConn.dispose();
        diagProvider.dispose();
        diagBridge.dispose();
        await diagTransport.close();
      },
    );
  });
}

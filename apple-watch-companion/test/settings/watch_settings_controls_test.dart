import 'dart:async';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/providers/watch_provider.dart';
import 'package:apple_watch_companion/services/settings_storage.dart';
import 'package:apple_watch_companion/services/watch_bridge_service.dart';
import 'package:apple_watch_companion/widgets/ios_list_section.dart';
import 'package:apple_watch_companion/widgets/liquid_glass/ios26_controls.dart';
import 'package:apple_watch_companion/widgets/watch_settings_controls.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../support/bridge_fixtures.dart';
import '../support/fake_bridge_transport.dart';
import '../support/fake_watch_face_api.dart';

Future<
  ({
    FakeBridgeTransport transport,
    WatchBridgeService bridge,
    WatchProvider provider,
  })
>
_createHarness() async {
  SharedPreferences.setMockInitialValues({});
  final prefs = await SharedPreferences.getInstance();
  final transport = FakeBridgeTransport();
  final bridge = WatchBridgeService(transport: transport);
  final provider = WatchProvider(
    storage: SettingsStorage(prefs),
    bridge: bridge,
    apiService: NoNetworkWatchFaceApi(),
  );
  return (transport: transport, bridge: bridge, provider: provider);
}

void _emitSnapshot(
  FakeBridgeTransport transport, {
  bool connected = true,
  bool hasPair = true,
  bool bridgeAvailable = true,
  Map<String, dynamic> watchSettings = const {},
  Map<String, bool> features = const {'watchSettings': true},
}) {
  transport.publishConnection(
    watchSettingsConnectionPayload(
      connected: connected,
      hasPair: hasPair,
      bridgeAvailable: bridgeAvailable,
      watchSettings: watchSettings,
      features: features,
    ),
  );
}

void main() {
  group('WatchSettingCommandController', () {
    test(
      'WatchSettingCommandController handles optimistic updates, QUEUED/STORED receipts, rollback on error, rapid edits, and safe dispose',
      tags: ['unit'],
      () async {
        final h = await _createHarness();
        final controller = WatchSettingCommandController(
          pendingTimeout: const Duration(seconds: 5),
        );
        addTearDown(() async {
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });

        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER', ms: 1000),
            'NIGHTSTAND_MODE': watchSettingObs(false, 'BOOLEAN', ms: 1000),
          },
        );
        await flushMicrotasks();

        // 1) Optimistic update + QUEUED receipt clears cleanly on newer observation.
        final queuedCompleter = Completer<Map<String, dynamic>>();
        h.transport.onInvoke = (_, _) => queuedCompleter.future;
        final pendingFuture = controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          2,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          2,
        );
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isTrue,
        );
        expect(
          controller.isInFlight(NativeWatchSetting.brightnessLevel),
          isTrue,
        );

        // Unrelated snapshot with same stale timestamp must NOT flicker back to 1.
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          2,
        );

        queuedCompleter.complete({'status': 'QUEUED'});
        final queuedResult = await pendingFuture;
        expect(queuedResult, const BridgeCommandResult('QUEUED'));
        expect(queuedResult.isQueued, isTrue);
        expect(queuedResult.isAccepted, isTrue);
        expect(queuedResult.isError, isFalse);
        expect(controller.errorStatus, isNull);
        expect(controller.hasStoredOffline, isFalse);
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isTrue,
        );
        expect(
          controller.isInFlight(NativeWatchSetting.brightnessLevel),
          isFalse,
        );

        // Newer Watch observation confirms and clears pending flag.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(2, 'INTEGER', ms: 2000),
            'NIGHTSTAND_MODE': watchSettingObs(false, 'BOOLEAN', ms: 1000),
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isFalse,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          2,
        );

        // 2) Offline STORED receipt is non-error and sets offline info cue.
        h.transport.onInvoke = (_, _) async => {'status': 'STORED'};
        final storedResult = await controller.setValue(
          h.provider,
          NativeWatchSetting.nightstandMode,
          true,
        );
        expect(storedResult, const BridgeCommandResult('STORED'));
        expect(storedResult.isStored, isTrue);
        expect(storedResult.isAccepted, isTrue);
        expect(storedResult.isError, isFalse);
        expect(controller.hasStoredOffline, isTrue);
        expect(controller.errorStatus, isNull);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.nightstandMode,
            h.provider.nativeSettings,
          ),
          isTrue,
        );
        controller.dismissStoredNotice();
        expect(controller.hasStoredOffline, isFalse);

        // 3) REJECTED / UNAVAILABLE reverts optimistic value cleanly and sets errorStatus.
        h.transport.onInvoke = (_, _) async => {'status': 'REJECTED'};
        final rejectedResult = await controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          0,
        );
        expect(rejectedResult, const BridgeCommandResult('REJECTED'));
        expect(rejectedResult.isError, isTrue);
        expect(controller.errorStatus, 'REJECTED');
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isFalse,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          2,
        );
        controller.clearError();
        expect(controller.errorStatus, isNull);

        h.transport.onInvoke = (_, _) async => {'status': 'UNAVAILABLE'};
        final unavailableResult = await controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          0,
        );
        expect(unavailableResult.status, 'UNAVAILABLE');
        expect(controller.errorStatus, 'UNAVAILABLE');
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          2,
        );

        // 4) Rapid consecutive edits: late failure from edit #1 never clobbers edit #2.
        final firstEdit = Completer<Map<String, dynamic>>();
        final secondEdit = Completer<Map<String, dynamic>>();
        var callNum = 0;
        h.transport.onInvoke = (_, _) =>
            (++callNum == 1 ? firstEdit : secondEdit).future;

        final f1 = controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          0,
        );
        final f2 = controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          1,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          1,
        );
        firstEdit.complete({'status': 'REJECTED'});
        await f1;
        // Edit #2 still owns the optimistic value 1 with no error.
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          1,
        );
        expect(controller.errorStatus, isNull);
        secondEdit.complete({'status': 'QUEUED'});
        await f2;
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          1,
        );

        // 5) Safe disposal while command is in flight never throws.
        final disposableController = WatchSettingCommandController();
        var listenerCalls = 0;
        disposableController.addListener(() => listenerCalls++);
        final lateCompleter = Completer<Map<String, dynamic>>();
        h.transport.onInvoke = (_, _) => lateCompleter.future;
        final lateFuture = disposableController.setValue(
          h.provider,
          NativeWatchSetting.boldText,
          true,
        );
        final callsBeforeDispose = listenerCalls;
        disposableController.dispose();
        lateCompleter.complete({'status': 'QUEUED'});
        await lateFuture;
        expect(listenerCalls, callsBeforeDispose);
      },
    );

    test(
      'WatchSettingCommandController prevents premature rollback on older Watch echoes, overlapping phone writes, and clears on newer Watch tombstones',
      tags: ['unit'],
      () async {
        final h = await _createHarness();
        final controller = WatchSettingCommandController(
          pendingTimeout: const Duration(seconds: 5),
        );
        addTearDown(() async {
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });

        // 1) Older Watch echo (observedAtMs < baselinePhoneWriteMs and ==) after a
        //    phone write must NOT roll back optimistic state.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': {
              'value': 2,
              'valueType': 'INTEGER',
              'origin': 'phone',
              'phoneWriteMs': 5000,
            },
          },
        );
        await flushMicrotasks();

        h.transport.onInvoke = (_, _) async => {'status': 'QUEUED'};
        await controller.setValue(
          h.provider,
          NativeWatchSetting.brightnessLevel,
          0,
        );
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isTrue,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          0,
        );

        // Older Watch echo (4000 < 5000) must NOT confirm or roll back to 1.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER', ms: 4000),
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isTrue,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          0,
        );

        // Equal-timestamp Watch echo (5000 <= 5000) also must NOT roll back.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(1, 'INTEGER', ms: 5000),
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isTrue,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          0,
        );

        // Genuinely newer Watch observation (6000 > 5000) confirms and clears.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BRIGHTNESS_LEVEL': watchSettingObs(0, 'INTEGER', ms: 6000),
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.isPending(NativeWatchSetting.brightnessLevel),
          isFalse,
        );
        expect(
          controller.effectiveInt(
            NativeWatchSetting.brightnessLevel,
            h.provider.nativeSettings,
          ),
          0,
        );

        // 2a) Overlapping rapid Edit #1 (false -> true) -> Edit #2 (true -> false)
        //     with a prior baseline where Edit #1's phone snapshot arrives before
        //     Edit #2's receipt must NOT snap UI back to Edit #1's value.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'NIGHTSTAND_MODE': watchSettingObs(false, 'BOOLEAN', ms: 1000),
          },
        );
        await flushMicrotasks();

        final edit1Completer = Completer<Map<String, dynamic>>();
        final edit2Completer = Completer<Map<String, dynamic>>();
        var overlapCall = 0;
        h.transport.onInvoke = (_, _) =>
            (++overlapCall == 1 ? edit1Completer : edit2Completer).future;

        final edit1Future = controller.setValue(
          h.provider,
          NativeWatchSetting.nightstandMode,
          true,
        );
        final edit2Future = controller.setValue(
          h.provider,
          NativeWatchSetting.nightstandMode,
          false,
        );

        // Edit #1's phone snapshot arrives BEFORE Edit #2's receipt.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'NIGHTSTAND_MODE': {
              'value': true,
              'valueType': 'BOOLEAN',
              'origin': 'phone',
              'phoneWriteMs': 2000,
            },
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);

        edit1Completer.complete({'status': 'QUEUED'});
        await edit1Future;
        edit2Completer.complete({'status': 'QUEUED'});
        await edit2Future;

        // Edit #2's optimistic value (false) must stay intact, NOT snap to true.
        expect(controller.isPending(NativeWatchSetting.nightstandMode), isTrue);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.nightstandMode,
            h.provider.nativeSettings,
          ),
          isFalse,
        );

        // Once Edit #2's matching phone snapshot arrives, pending clears cleanly.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'NIGHTSTAND_MODE': {
              'value': false,
              'valueType': 'BOOLEAN',
              'origin': 'phone',
              'phoneWriteMs': 2005,
            },
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(
          controller.isPending(NativeWatchSetting.nightstandMode),
          isFalse,
        );
        expect(
          controller.effectiveBool(
            NativeWatchSetting.nightstandMode,
            h.provider.nativeSettings,
          ),
          isFalse,
        );

        // 2b) Same rapid overlapping edit when baseline is null (no prior observation).
        final noBase1 = Completer<Map<String, dynamic>>();
        final noBase2 = Completer<Map<String, dynamic>>();
        var noBaseCall = 0;
        h.transport.onInvoke = (_, _) =>
            (++noBaseCall == 1 ? noBase1 : noBase2).future;

        final nb1Future = controller.setValue(
          h.provider,
          NativeWatchSetting.boldText,
          true,
        );
        final nb2Future = controller.setValue(
          h.provider,
          NativeWatchSetting.boldText,
          false,
        );

        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BOLD_TEXT': {
              'value': true,
              'valueType': 'BOOLEAN',
              'origin': 'phone',
              'phoneWriteMs': 3000,
            },
          },
        );
        await flushMicrotasks();
        noBase1.complete({'status': 'QUEUED'});
        await nb1Future;
        noBase2.complete({'status': 'QUEUED'});
        await nb2Future;

        expect(controller.isPending(NativeWatchSetting.boldText), isTrue);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.boldText,
            h.provider.nativeSettings,
          ),
          isFalse,
        );

        _emitSnapshot(
          h.transport,
          watchSettings: {
            'BOLD_TEXT': {
              'value': false,
              'valueType': 'BOOLEAN',
              'origin': 'phone',
              'phoneWriteMs': 3005,
            },
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(controller.isPending(NativeWatchSetting.boldText), isFalse);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.boldText,
            h.provider.nativeSettings,
          ),
          isFalse,
        );

        // 3) Newer Watch tombstone (value == null, origin == watch, newer timestamp)
        //    cleanly clears optimistic state; older tombstone does NOT.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'COVER_TO_MUTE': watchSettingObs(false, 'BOOLEAN', ms: 4000),
          },
        );
        await flushMicrotasks();

        h.transport.onInvoke = (_, _) async => {'status': 'QUEUED'};
        await controller.setValue(
          h.provider,
          NativeWatchSetting.coverToMute,
          true,
        );
        expect(controller.isPending(NativeWatchSetting.coverToMute), isTrue);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.coverToMute,
            h.provider.nativeSettings,
          ),
          isTrue,
        );

        // Older Watch tombstone (3500 <= 4000) must NOT clear pending.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'COVER_TO_MUTE': {
              'value': null,
              'valueType': 'BOOLEAN',
              'origin': 'watch',
              'observedAtMs': 3500,
            },
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(controller.isPending(NativeWatchSetting.coverToMute), isTrue);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.coverToMute,
            h.provider.nativeSettings,
          ),
          isTrue,
        );

        // Newer Watch tombstone (5000 > 4000) cleanly clears optimistic state.
        _emitSnapshot(
          h.transport,
          watchSettings: {
            'COVER_TO_MUTE': {
              'value': null,
              'valueType': 'BOOLEAN',
              'origin': 'watch',
              'observedAtMs': 5000,
            },
          },
        );
        await flushMicrotasks();
        controller.syncFromSettings(h.provider.nativeSettings);
        expect(controller.isPending(NativeWatchSetting.coverToMute), isFalse);
        expect(
          controller.effectiveBool(
            NativeWatchSetting.coverToMute,
            h.provider.nativeSettings,
          ),
          isNull,
        );
      },
    );
  });

  group('Watch settings control widgets', () {
    testWidgets(
      'WatchSettingStatusBanner renders unpaired, error, and dismissible offline-stored cues',
      tags: ['widget'],
      (tester) async {
        final h = await _createHarness();
        final controller = WatchSettingCommandController();
        addTearDown(() async {
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });

        // Unpaired state.
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: WatchSettingStatusBanner(
                controller: controller,
                hasPair: false,
              ),
            ),
          ),
        );
        expect(
          find.text('Pair an Apple Watch to view and change Watch settings.'),
          findsOneWidget,
        );

        // Paired state with STORED offline cue + dismiss.
        _emitSnapshot(h.transport, connected: false, hasPair: true);
        h.transport.onInvoke = (_, _) async => {'status': 'STORED'};
        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: WatchSettingStatusBanner(
                controller: controller,
                hasPair: true,
              ),
            ),
          ),
        );
        await controller.setValue(
          h.provider,
          NativeWatchSetting.nightstandMode,
          true,
        );
        await tester.pump();
        expect(
          find.text(
            'Saved on this device. Changes will sync when your Apple Watch connects.',
          ),
          findsOneWidget,
        );
        await tester.tap(find.byIcon(CupertinoIcons.xmark_circle_fill));
        await tester.pump();
        expect(
          find.text(
            'Saved on this device. Changes will sync when your Apple Watch connects.',
          ),
          findsNothing,
        );

        // REJECTED error banner + dismiss.
        h.transport.onInvoke = (_, _) async => {'status': 'REJECTED'};
        await controller.setValue(
          h.provider,
          NativeWatchSetting.nightstandMode,
          false,
        );
        await tester.pump();
        expect(
          find.text(
            'This setting change was rejected. Try again when your Apple Watch is ready.',
          ),
          findsOneWidget,
        );
        await tester.tap(find.byIcon(CupertinoIcons.xmark_circle_fill));
        await tester.pump();
        expect(
          find.text(
            'This setting change was rejected. Try again when your Apple Watch is ready.',
          ),
          findsNothing,
        );
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'WatchSettingSliderRow emits 0 commands during drag and exactly 1 command on onChangeEnd',
      tags: ['widget'],
      (tester) async {
        final h = await _createHarness();
        final controller = WatchSettingCommandController();
        addTearDown(() async {
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });

        _emitSnapshot(
          h.transport,
          watchSettings: {
            'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT', ms: 1000),
          },
        );

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: ListenableBuilder(
                listenable: h.provider,
                builder: (context, _) => Center(
                  child: SizedBox(
                    width: 360,
                    child: IosListSection(
                      children: [
                        WatchSettingSliderRow.continuous(
                          setting: NativeWatchSetting.tapticTimeSpeed,
                          title: 'Taptic Time Speed',
                          controller: controller,
                          settings: h.provider.nativeSettings,
                          provider: h.provider,
                          min: 0.5,
                          max: 2.0,
                          defaultValue: 1.0,
                          divisions: 15,
                          valueLabelBuilder: (v) =>
                              '${(v as num).toDouble().toStringAsFixed(1)}×',
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('1.0×'), findsOneWidget);
        final sliderFinder = find.byType(Ios26Slider);
        final center = tester.getCenter(sliderFinder);

        // Drag across multiple incremental positions without lifting finger.
        final gesture = await tester.startGesture(center);
        await gesture.moveBy(const Offset(25, 0));
        await tester.pump();
        await gesture.moveBy(const Offset(35, 0));
        await tester.pump();
        await gesture.moveBy(const Offset(45, 0));
        await tester.pump();
        await gesture.moveBy(const Offset(45, 0));
        await tester.pump();

        // Zero bridge commands emitted while dragging; live preview updated.
        expect(h.transport.watchSettingCalls, isEmpty);
        expect(find.text('1.0×'), findsNothing);

        // Release finger -> commits exactly 1 command on onChangeEnd!
        await gesture.up();
        await tester.pumpAndSettle();

        final settingCalls = h.transport.watchSettingCalls;
        expect(settingCalls, hasLength(1));
        expect(settingCalls.single['setting'], 'TAPTIC_TIME_SPEED');
        final sentSpeed = settingCalls.single['value'] as double;
        expect(sentSpeed, greaterThan(1.0));
        expect(sentSpeed, lessThanOrEqualTo(2.0));

        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Disabling WatchSettingSliderRow mid-drag clears drag preview cleanly without emitting commands',
      tags: ['widget'],
      (tester) async {
        final h = await _createHarness();
        final controller = WatchSettingCommandController();
        final rowEnabled = ValueNotifier<bool>(true);
        addTearDown(() async {
          rowEnabled.dispose();
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });

        _emitSnapshot(
          h.transport,
          watchSettings: {
            'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT', ms: 1000),
          },
        );

        await tester.pumpWidget(
          CupertinoApp(
            home: CupertinoPageScaffold(
              child: ListenableBuilder(
                listenable: Listenable.merge([h.provider, rowEnabled]),
                builder: (context, _) => Center(
                  child: SizedBox(
                    width: 360,
                    child: IosListSection(
                      children: [
                        WatchSettingSliderRow.continuous(
                          setting: NativeWatchSetting.tapticTimeSpeed,
                          title: 'Taptic Time Speed',
                          controller: controller,
                          settings: h.provider.nativeSettings,
                          provider: h.provider,
                          enabled: rowEnabled.value,
                          min: 0.5,
                          max: 2.0,
                          defaultValue: 1.0,
                          divisions: 15,
                          valueLabelBuilder: (v) =>
                              '${(v as num).toDouble().toStringAsFixed(1)}×',
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('1.0×'), findsOneWidget);
        final center = tester.getCenter(find.byType(Ios26Slider));

        // 1) Disable via `enabled: false` mid-drag -> preview immediately reverts.
        final drag1 = await tester.startGesture(center);
        await drag1.moveBy(const Offset(90, 0));
        await tester.pump();
        expect(find.text('1.0×'), findsNothing);

        rowEnabled.value = false;
        await tester.pump();
        await tester.pump();
        expect(tester.takeException(), isNull);
        expect(find.text('1.0×'), findsOneWidget);

        await drag1.up();
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls, isEmpty);

        // Re-enabling must still show 1.0× (no stuck drag preview).
        rowEnabled.value = true;
        await tester.pumpAndSettle();
        expect(find.text('1.0×'), findsOneWidget);

        // 2) Feature disabled mid-drag (`watchSettings: false`) -> preview reverts to 1.0×.
        final drag2 = await tester.startGesture(center);
        await drag2.moveBy(const Offset(90, 0));
        await tester.pump();
        expect(find.text('1.0×'), findsNothing);

        _emitSnapshot(
          h.transport,
          hasPair: true,
          connected: true,
          features: const {'watchSettings': false},
          watchSettings: {
            'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT', ms: 1000),
          },
        );
        await tester.pump();
        await tester.pump();
        expect(tester.takeException(), isNull);
        expect(find.text('1.0×'), findsOneWidget);

        await drag2.up();
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls, isEmpty);

        // 3) Re-enable feature, start drag, then unpair mid-drag (`hasPair: false`)
        //    -> drag preview clears immediately (shows "Not received", not dragged value).
        _emitSnapshot(
          h.transport,
          hasPair: true,
          connected: true,
          features: const {'watchSettings': true},
          watchSettings: {
            'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT', ms: 1000),
          },
        );
        await tester.pumpAndSettle();
        final drag3 = await tester.startGesture(center);
        await drag3.moveBy(const Offset(90, 0));
        await tester.pump();
        expect(find.text('1.0×'), findsNothing);
        expect(find.text('Not received'), findsNothing);

        _emitSnapshot(h.transport, hasPair: false, connected: false);
        await tester.pump();
        await tester.pump();
        expect(tester.takeException(), isNull);
        expect(find.text('Not received'), findsOneWidget);

        await drag3.up();
        await tester.pumpAndSettle();
        expect(h.transport.watchSettingCalls, isEmpty);

        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Ios26Slider renders safely at 0 and 0.5 track widths without ArgumentError or overflow',
      tags: ['widget'],
      (tester) async {
        for (final width in [0.0, 0.5, 32.5]) {
          for (final divisions in [null, 5]) {
            await tester.pumpWidget(
              CupertinoApp(
                home: CupertinoPageScaffold(
                  child: Align(
                    alignment: Alignment.topLeft,
                    child: SizedBox(
                      width: width,
                      child: Ios26Slider(
                        value: 0.5,
                        divisions: divisions,
                        onChanged: (_) {},
                      ),
                    ),
                  ),
                ),
              ),
            );
            await tester.pump();
            expect(
              tester.takeException(),
              isNull,
              reason: 'width=$width, divisions=$divisions threw',
            );
          }
        }
        await tester.pumpWidget(const SizedBox());
      },
    );

    testWidgets(
      'Radio rows, picker sheet rows, Ios26Slider, and WatchSettingSwitchRow expose Semantics and >= 44 pt switch tap target',
      tags: ['widget'],
      (tester) async {
        final semantics = tester.ensureSemantics();
        final h = await _createHarness();
        final controller = WatchSettingCommandController();
        addTearDown(() async {
          controller.dispose();
          h.provider.dispose();
          h.bridge.dispose();
          await h.transport.close();
        });
        try {
          _emitSnapshot(
            h.transport,
            watchSettings: {
              'WAKE_DURATION': watchSettingObs(15, 'INTEGER', ms: 1000),
              'CHIMES_SCHEDULE': watchSettingObs(2, 'INTEGER', ms: 1000),
              'TAPTIC_TIME_SPEED': watchSettingObs(1.0, 'FLOAT', ms: 1000),
              'NIGHTSTAND_MODE': watchSettingObs(true, 'BOOLEAN', ms: 1000),
            },
          );

          await tester.pumpWidget(
            CupertinoApp(
              home: CupertinoPageScaffold(
                child: ListenableBuilder(
                  listenable: h.provider,
                  builder: (context, _) => ListView(
                    children: [
                      IosListSection(
                        children: [
                          WatchSettingSwitchRow(
                            setting: NativeWatchSetting.nightstandMode,
                            title: 'Nightstand Mode',
                            controller: controller,
                            settings: h.provider.nativeSettings,
                            provider: h.provider,
                          ),
                          WatchSettingPickerRow<int>(
                            setting: NativeWatchSetting.chimesSchedule,
                            title: 'Schedule',
                            controller: controller,
                            settings: h.provider.nativeSettings,
                            provider: h.provider,
                            options: const [
                              WatchSettingOption(value: 1, title: 'Hourly'),
                              WatchSettingOption(
                                value: 2,
                                title: 'Every 30 Min',
                              ),
                            ],
                          ),
                          WatchSettingSliderRow.continuous(
                            setting: NativeWatchSetting.tapticTimeSpeed,
                            title: 'Speed',
                            controller: controller,
                            settings: h.provider.nativeSettings,
                            provider: h.provider,
                            min: 0.5,
                            max: 2.0,
                            defaultValue: 1.0,
                            divisions: 15,
                          ),
                        ],
                      ),
                      WatchSettingRadioSection<int>(
                        setting: NativeWatchSetting.wakeDuration,
                        controller: controller,
                        settings: h.provider.nativeSettings,
                        provider: h.provider,
                        options: const [
                          WatchSettingOption(value: 15, title: 'Wake 15s'),
                          WatchSettingOption(value: 70, title: 'Wake 70s'),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
            ),
          );
          await tester.pumpAndSettle();

          // Switch tap target is >= 44 pt without distorting 52 pt tile height.
          final switchSize = tester.getSize(find.byType(Ios26Switch));
          expect(switchSize.height, greaterThanOrEqualTo(44.0));
          expect(switchSize.width, greaterThanOrEqualTo(44.0));
          expect(
            tester.getSize(find.byType(WatchSettingSwitchRow)).height,
            52.0,
          );

          // Ios26Slider exposes slider: true and semantic value/actions.
          expect(
            tester.getSemantics(find.byType(Ios26Slider)),
            matchesSemantics(
              isSlider: true,
              isEnabled: true,
              hasEnabledState: true,
              value: '33%',
              increasedValue: '40%',
              decreasedValue: '27%',
              hasIncreaseAction: true,
              hasDecreaseAction: true,
            ),
          );

          // Radio rows expose selected: true / false.
          expect(
            tester.getSemantics(find.text('Wake 15s')),
            matchesSemantics(
              label: 'Wake 15s',
              isButton: true,
              isFocusable: true,
              isSelected: true,
              isInMutuallyExclusiveGroup: true,
              hasSelectedState: true,
              hasFocusAction: true,
              hasTapAction: true,
            ),
          );
          expect(
            tester.getSemantics(find.text('Wake 70s')),
            matchesSemantics(
              label: 'Wake 70s',
              isButton: true,
              isFocusable: true,
              isSelected: false,
              isInMutuallyExclusiveGroup: true,
              hasSelectedState: true,
              hasFocusAction: true,
              hasTapAction: true,
            ),
          );

          // Modal picker sheet rows expose selected: true / false.
          await tester.tap(find.text('Schedule'));
          await tester.pumpAndSettle();
          expect(
            tester.getSemantics(find.text('Hourly')),
            matchesSemantics(
              label: 'Hourly',
              isButton: true,
              isFocusable: true,
              isSelected: false,
              isInMutuallyExclusiveGroup: true,
              hasSelectedState: true,
              hasFocusAction: true,
              hasTapAction: true,
            ),
          );
          expect(
            tester.getSemantics(find.text('Every 30 Min').last),
            matchesSemantics(
              label: 'Every 30 Min',
              isButton: true,
              isFocusable: true,
              isSelected: true,
              isInMutuallyExclusiveGroup: true,
              hasSelectedState: true,
              hasFocusAction: true,
              hasTapAction: true,
            ),
          );

          // Post-await editability guard: if watch becomes unpaired while picker
          // modal is open, selecting an option must NOT emit setWatchSetting.
          _emitSnapshot(h.transport, hasPair: false, connected: false);
          await tester.pump();
          await tester.pump();
          await tester.tap(find.text('Hourly'));
          await tester.pumpAndSettle();
          expect(h.transport.watchSettingCalls, isEmpty);

          await tester.pumpWidget(const SizedBox());
        } finally {
          semantics.dispose();
        }
      },
    );
  });
}

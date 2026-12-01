import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations.dart';
import 'package:apple_watch_companion/l10n/generated/app_localizations_en.dart';
import 'package:apple_watch_companion/models/health/health_json.dart';
import 'package:apple_watch_companion/models/health_metrics.dart';
import 'package:apple_watch_companion/models/native_face_collection.dart';
import 'package:apple_watch_companion/models/native_monogram_mirror.dart';
import 'package:apple_watch_companion/models/native_pigment_mirror.dart';
import 'package:apple_watch_companion/models/native_watch_settings.dart';
import 'package:apple_watch_companion/models/software_update_state.dart';
import 'package:apple_watch_companion/models/watch_connection_state.dart';
import 'package:apple_watch_companion/screens/connection/widgets/connection_action_section.dart';
import 'package:apple_watch_companion/screens/connection/widgets/saved_watch_section.dart';
import 'package:apple_watch_companion/services/bridge_commands.dart';
import 'package:apple_watch_companion/theme/ios_colors.dart';
import 'package:apple_watch_companion/widgets/health/health_empty_state.dart';
import 'package:apple_watch_companion/widgets/health/health_primitives.dart';
import 'package:apple_watch_companion/widgets/health/legacy_measurements_card.dart';

final class _FakeBridgeCommands with BridgeCommands {
  final Future<dynamic> Function(String method, Map<String, dynamic>? args)
  handler;

  _FakeBridgeCommands(this.handler);

  @override
  SoftwareUpdateState softwareUpdate = const SoftwareUpdateState();

  @override
  NativeFaceCollection faceCollection = const NativeFaceCollection();

  @override
  NativePigmentMirror? pigmentMirror;

  @override
  NativeMonogramMirror? monogramMirror;

  @override
  Future<dynamic> invokeBridgeMethod(
    String method, [
    Map<String, dynamic>? args,
  ]) => handler(method, args);
}

void main() {
  group('HealthJson safe parsing helpers', () {
    test('nonNegativeInt and positiveInt reject invalid, fractional, and non-finite values', () {
      expect(HealthJson.nonNegativeInt(0), 0);
      expect(HealthJson.nonNegativeInt(42), 42);
      expect(HealthJson.nonNegativeInt(7.0), 7);
      expect(HealthJson.nonNegativeInt(-1), isNull);
      expect(HealthJson.nonNegativeInt(7.5), isNull);
      expect(HealthJson.nonNegativeInt(double.nan), isNull);
      expect(HealthJson.nonNegativeInt(double.infinity), isNull);
      expect(HealthJson.nonNegativeInt('42'), isNull);
      expect(HealthJson.nonNegativeInt(null), isNull);

      expect(HealthJson.positiveInt(0), isNull);
      expect(HealthJson.positiveInt(-3), isNull);
      expect(HealthJson.positiveInt(1), 1);
      expect(HealthJson.positiveInt(12.0), 12);
    });

    test('finiteDouble, nonNegativeDouble, and positiveDouble enforce numeric bounds', () {
      expect(HealthJson.finiteDouble(-4.5), -4.5);
      expect(HealthJson.finiteDouble(0), 0.0);
      expect(HealthJson.finiteDouble(double.nan), isNull);
      expect(HealthJson.finiteDouble(double.negativeInfinity), isNull);
      expect(HealthJson.finiteDouble('1.2'), isNull);

      expect(HealthJson.nonNegativeDouble(0), 0.0);
      expect(HealthJson.nonNegativeDouble(1.25), 1.25);
      expect(HealthJson.nonNegativeDouble(-0.01), isNull);

      expect(HealthJson.positiveDouble(0), isNull);
      expect(HealthJson.positiveDouble(-1), isNull);
      expect(HealthJson.positiveDouble(0.5), 0.5);
    });

    test('optionalString, trimmedNonEmptyString, and boundedList decode cleanly', () {
      expect(HealthJson.optionalString('abc'), 'abc');
      expect(HealthJson.optionalString(123), isNull);

      expect(HealthJson.trimmedNonEmptyString('  Run  '), 'Run');
      expect(HealthJson.trimmedNonEmptyString('   '), isNull);
      expect(HealthJson.trimmedNonEmptyString(42), isNull);

      final parsed = HealthJson.boundedList<int>(
        [1, 'bad', 2, 3, 4],
        3,
        HealthJson.nonNegativeInt,
      );
      expect(parsed, [1, 2]);
      expect(() => parsed.add(9), throwsUnsupportedError);
      expect(HealthJson.boundedList<int>('not-a-list', 5, HealthJson.nonNegativeInt), isEmpty);
    });
  });

  group('HealthFormat helpers', () {
    test('formats minutes, numbers, clocks, and clamps progress safely', () {
      expect(HealthFormat.formatMinutes(-5), '0m');
      expect(HealthFormat.formatMinutes(0), '0m');
      expect(HealthFormat.formatMinutes(45), '45m');
      expect(HealthFormat.formatMinutes(120), '2h');
      expect(HealthFormat.formatMinutes(135), '2h 15m');

      expect(HealthFormat.compactNumber(72.0), '72');
      expect(HealthFormat.compactNumber(72.45), '72.5');
      expect(HealthFormat.compactNumber(1.234, decimals: 2), '1.23');

      expect(HealthFormat.clock(0), '—');
      expect(HealthFormat.clock(-10), '—');
      expect(HealthFormat.clock(1796137200000), matches(RegExp(r'^\d{2}:\d{2}$')));

      expect(HealthFormat.safeProgress(50, 100), 0.5);
      expect(HealthFormat.safeProgress(200, 100), 1.0);
      expect(HealthFormat.safeProgress(200, 100, max: 1.5), 1.5);
      expect(HealthFormat.safeProgress(50, 0), 0.0);
      expect(HealthFormat.safeProgress(double.nan, 100), 0.0);
      expect(HealthFormat.safeProgress(50, double.infinity), 0.0);
    });
  });

  group('Extracted Health UI primitives', () {
    testWidgets('HealthSectionCard, HealthMetricGrid, HealthProgressBar, HealthEmptyState, and LegacyMeasurementsCard render cleanly', (
      tester,
    ) async {
      var synced = false;
      await tester.pumpWidget(
        CupertinoApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          locale: const Locale('en'),
          home: CupertinoPageScaffold(
            child: ListView(
              children: [
                const HealthSectionCard(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      HealthSectionTitle('METRICS'),
                      SizedBox(height: 8),
                      HealthMetricGrid(
                        minTileWidth: 110,
                        children: [
                          HealthMetricTile(
                            icon: CupertinoIcons.heart_fill,
                            color: IosColors.systemRed,
                            label: 'Heart Rate',
                            value: '72',
                            unit: 'bpm',
                            detail: '58–94',
                          ),
                          HealthMetricTile(
                            icon: CupertinoIcons.drop_fill,
                            color: IosColors.systemBlue,
                            label: 'Blood Oxygen',
                            value: '98',
                            unit: '%',
                            accentUnit: false,
                          ),
                        ],
                      ),
                      SizedBox(height: 8),
                      HealthProgressBar(
                        title: 'Deep',
                        valueText: '1h 30m',
                        progress: 0.4,
                        color: IosColors.systemIndigo,
                      ),
                    ],
                  ),
                ),
                LegacyMeasurementsCard(
                  health: HealthMetrics(
                    heartRateBpm: 68,
                    heartRateTimestamp: DateTime.fromMillisecondsSinceEpoch(
                      1796137200000,
                    ),
                    stepCount: 4200,
                    distanceMeters: 3100,
                    activeCalories: 350,
                    calorieGoal: 500,
                    exerciseMinutes: 20,
                    exerciseGoalMinutes: 30,
                    standHours: 8,
                    standGoalHours: 12,
                  ),
                ),
                HealthEmptyState(
                  connected: true,
                  syncing: false,
                  onSync: () => synced = true,
                  statusMessage: 'Queued',
                ),
              ],
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(tester.takeException(), isNull);
      expect(find.text('METRICS'), findsOneWidget);
      expect(find.text('72'), findsOneWidget);
      expect(find.text('Deep'), findsOneWidget);
      expect(find.text('4200'), findsOneWidget);

      await tester.ensureVisible(find.text('Sync Now'));
      await tester.tap(find.text('Sync Now'));
      expect(synced, isTrue);
    });
  });

  group('Extracted Connection widgets & BridgeCommands helpers', () {
    test('ConnectionPrimaryActionSection maps every receipt status cleanly', () {
      final s = AppLocalizationsEn();
      expect(ConnectionPrimaryActionSection.receiptMessage('APPLIED', s), s.bluetoothAdapterSaved);
      expect(ConnectionPrimaryActionSection.receiptMessage('QUEUED', s), s.connectionRequestAccepted);
      expect(ConnectionPrimaryActionSection.receiptMessage('OPENED', s), s.connectionPermissionRequired);
      expect(ConnectionPrimaryActionSection.receiptMessage('PERMISSION_REQUIRED', s), s.connectionPermissionRequired);
      expect(ConnectionPrimaryActionSection.receiptMessage('BUSY', s), s.connectionBusy);
      expect(ConnectionPrimaryActionSection.receiptMessage('WATCH_PROTOCOL_UNAVAILABLE', s), s.watchPairingUnavailable);
      expect(ConnectionPrimaryActionSection.receiptMessage('OTHER', s), s.connectionRequestRejected);
    });

    testWidgets('SavedWatchSection renders forget action when paired or identity unknown', (
      tester,
    ) async {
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
    });

    test('BridgeCommands receipt and expected-status helpers map receipts and exceptions consistently', () async {
      final calls = <(String, Map<String, dynamic>?)>[];
      final bridge = _FakeBridgeCommands((method, args) async {
        calls.add((method, args));
        return switch (method) {
          'setWatchSetting' => {'status': 'QUEUED'},
          'setNotificationRelay' => {'status': 'STORED'},
          'retryPendingNotifications' => throw PlatformException(code: 'TIMEOUT'),
          'stopPhonePing' => {'status': 'STOPPED'},
          'requestPhoneFlashPermission' => {'status': 'OPENED'},
          'requestNotificationAccess' => throw MissingPluginException(),
          'setActiveFace' => {
            'status': 'QUEUED',
            'requestId': '11111111-1111-4111-8111-111111111111',
            'faceId': 'not-a-uuid',
          },
          _ => {'status': 'UNAVAILABLE'},
        };
      });

      expect(await bridge.setWatchSetting(NativeWatchSetting.rightWrist, true), 'QUEUED');
      expect(await bridge.setNotificationRelay(true, mode: 'onlyWhenScreenOff'), 'STORED');
      expect(await bridge.retryPendingNotifications(), 'UNKNOWN');
      expect(await bridge.stopPhonePing(), isTrue);
      expect(await bridge.requestPhoneFlashPermission(), isTrue);
      expect(await bridge.requestNotificationAccess(), isFalse);

      final faceReceipt = await bridge.selectNativeFace('face-1');
      expect(faceReceipt.status, 'QUEUED');
      expect(faceReceipt.faceId, isNull);
      expect(bridge.nativeFaceRequestId, '11111111-1111-4111-8111-111111111111');
      expect(calls.first.$1, 'setWatchSetting');
      expect(calls.first.$2, {'setting': NativeWatchSetting.rightWrist.wireName, 'value': true});
    });
  });
}

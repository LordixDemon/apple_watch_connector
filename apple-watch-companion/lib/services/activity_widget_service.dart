import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../models/health_dashboard.dart';

/// Keeps the Android home-screen Activity Rings widget in sync with the latest
/// observed Health dashboard. Widget state is written to app-private Android
/// storage and never includes pairing identifiers, sample UUIDs, or history.
final class ActivityWidgetService {
  ActivityWidgetService._();

  static const String channelName =
      'dev.applewatchandroid.companion/activity_widget';
  static const MethodChannel _channel = MethodChannel(channelName);

  /// Optional test hook overriding MethodChannel invocations while preserving
  /// Android platform gating and payload construction.
  @visibleForTesting
  static Future<void> Function(String method, Object? arguments)?
  debugInvokeOverride;

  static bool get _isAndroid =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  /// Builds the minimal widget snapshot payload (`9` ring fields + `allowOlder`).
  /// Returns `null` when no ring totals were observed so the widget never wipes
  /// an existing snapshot or fabricates zeroes.
  static Map<String, Object?>? payloadFromDashboard(
    HealthDashboard dashboard, {
    bool allowOlder = false,
  }) {
    final activity = dashboard.activity;
    if (activity.activeEnergyKcal == null &&
        activity.exerciseMinutes == null &&
        activity.standHours == null) {
      return null;
    }
    return <String, Object?>{
      if (activity.dateIso != null) 'dateIso': activity.dateIso,
      if (activity.activeEnergyKcal != null)
        'activeEnergyKcal': activity.activeEnergyKcal,
      if (activity.activeEnergyGoalKcal != null)
        'activeEnergyGoalKcal': activity.activeEnergyGoalKcal,
      if (activity.exerciseMinutes != null)
        'exerciseMinutes': activity.exerciseMinutes,
      if (activity.exerciseGoalMinutes != null)
        'exerciseGoalMinutes': activity.exerciseGoalMinutes,
      if (activity.standHours != null) 'standHours': activity.standHours,
      if (activity.standHourGoal != null)
        'standHourGoal': activity.standHourGoal,
      'ringsPaused': activity.ringsPaused,
      'generatedAtMs': dashboard.generatedAtMs,
      'allowOlder': allowOlder,
    };
  }

  /// Pushes the latest ring totals to the Android home-screen widget.
  /// Empty ring data is a no-op; only unpair / pair switch calls [clear].
  static Future<void> update(
    HealthDashboard dashboard, {
    bool allowOlder = false,
  }) async {
    if (!_isAndroid) return;
    final payload = payloadFromDashboard(dashboard, allowOlder: allowOlder);
    if (payload == null) return;
    try {
      await _invoke('update', payload);
    } on MissingPluginException {
      // Non-Android shells and unit tests without the native adapter.
    } on PlatformException catch (error) {
      debugPrint('Activity widget update skipped: ${error.code}');
    }
  }

  /// Removes the stored snapshot and renders the widget's empty state.
  static Future<void> clear() async {
    if (!_isAndroid) return;
    try {
      await _invoke('clear');
    } on MissingPluginException {
      // Non-Android shells and unit tests without the native adapter.
    } on PlatformException catch (error) {
      debugPrint('Activity widget clear skipped: ${error.code}');
    }
  }

  static Future<void> _invoke(String method, [Object? arguments]) {
    final override = debugInvokeOverride;
    if (override != null) {
      return override(method, arguments);
    }
    return _channel.invokeMethod<void>(method, arguments);
  }
}

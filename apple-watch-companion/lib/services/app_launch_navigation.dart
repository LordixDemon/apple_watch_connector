import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Bridges validated Android launch intents (such as an Activity Rings widget
/// tap) into tab requests handled by the main navigation shell.
final class AppLaunchNavigation {
  AppLaunchNavigation._();

  static const String channelName =
      'dev.applewatchandroid.companion/navigation';
  static const String healthTab = 'health';
  static const Set<String> allowedTabs = {healthTab};
  static const MethodChannel _channel = MethodChannel(channelName);

  static final StreamController<String> _requests =
      StreamController<String>.broadcast();
  static Stream<String> get requests => _requests.stream;

  static String? _pendingTab;
  static bool _initialized = false;

  static bool get _isAndroid =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  /// Registers the native-to-Dart method call handler once per isolate.
  static void ensureInitialized() {
    if (_initialized) return;
    _initialized = true;
    _channel.setMethodCallHandler(handleMethodCall);
  }

  /// Handles inbound native `openTab` method calls.
  static Future<Object?> handleMethodCall(MethodCall call) async {
    if (call.method != 'openTab') return null;
    final tab = _tabFromArguments(call.arguments);
    if (tab != null) requestTab(tab);
    return null;
  }

  static String? _tabFromArguments(Object? arguments) {
    final raw = arguments is Map ? arguments['tab'] : arguments;
    return raw is String && allowedTabs.contains(raw) ? raw : null;
  }

  /// Reads a one-shot tab requested by the Activity's launch intent.
  static Future<void> consumeInitialTab() async {
    if (!_isAndroid) return;
    ensureInitialized();
    try {
      final tab = await _channel.invokeMethod<String>('getPendingTab');
      if (tab != null && allowedTabs.contains(tab)) {
        requestTab(tab);
      }
    } on MissingPluginException {
      // Desktop and unit-test shells without the Android adapter.
    } on PlatformException catch (error) {
      debugPrint('App launch navigation skipped: ${error.code}');
    }
  }

  /// Delivers a validated tab request to active listeners immediately without
  /// leaving a stale buffered entry, or buffers it until a navigation shell
  /// mounts and calls [takePendingTab].
  static void requestTab(String tab) {
    if (!allowedTabs.contains(tab)) return;
    if (!_requests.isClosed && _requests.hasListener) {
      _pendingTab = null;
      _requests.add(tab);
    } else {
      _pendingTab = tab;
    }
  }

  static String? takePendingTab() {
    final tab = _pendingTab;
    _pendingTab = null;
    return tab;
  }

  @visibleForTesting
  static void resetForTest() {
    _pendingTab = null;
    _initialized = false;
    _channel.setMethodCallHandler(null);
  }
}

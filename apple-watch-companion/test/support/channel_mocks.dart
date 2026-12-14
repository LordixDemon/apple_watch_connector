import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const kBridgeChannel = MethodChannel('dev.applewatchandroid.companion/bridge');
const kTextChannel = MethodChannel('dev.applewatchandroid.companion/text');

/// Registers a mock handler for [kBridgeChannel] and clears it automatically
/// during test teardown.
void mockBridgeChannel(Future<dynamic>? Function(MethodCall call)? handler) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockMethodCallHandler(kBridgeChannel, handler);
  addTearDown(() => messenger.setMockMethodCallHandler(kBridgeChannel, null));
}

/// Registers a mock handler for [kTextChannel] and clears it automatically
/// during test teardown.
void mockTextChannel(Future<dynamic>? Function(MethodCall call)? handler) {
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  messenger.setMockMethodCallHandler(kTextChannel, handler);
  addTearDown(() => messenger.setMockMethodCallHandler(kTextChannel, null));
}

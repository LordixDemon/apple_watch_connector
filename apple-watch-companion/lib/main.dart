import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'services/settings_storage.dart';
import 'app/companion_app.dart';
import 'app/companion_scope.dart';
export 'app/companion_app.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  // Bound Flutter's decoded image cache so fast scrolling across 230 watch
  // face previews never bloats GPU texture memory on OLED Android devices.
  PaintingBinding.instance.imageCache
    ..maximumSize = 240
    ..maximumSizeBytes = 48 << 20;

  // System bars belong to the Android shell; enable true edge-to-edge on Pixel
  // so floating iOS 26.2 Liquid Glass tab chrome floats directly above gestures.
  if (defaultTargetPlatform == TargetPlatform.android) {
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    SystemChrome.setSystemUIOverlayStyle(
      const SystemUiOverlayStyle(
        statusBarColor: Colors.transparent,
        statusBarIconBrightness: Brightness.light,
        systemNavigationBarColor: Colors.transparent,
        systemNavigationBarDividerColor: Colors.transparent,
        systemNavigationBarIconBrightness: Brightness.light,
        systemNavigationBarContrastEnforced: false,
      ),
    );
  }

  final storage = await SettingsStorage.init();
  runApp(
    CompanionScope(storage: storage, child: const AppleWatchCompanionApp()),
  );
}

import '../../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../models/native_watch_settings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/native_watch_settings_panel.dart';

class OrientationScreen extends StatelessWidget {
  const OrientationScreen({super.key});
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final settings = context.select<WatchProvider, NativeWatchSettings>(
      (p) => p.nativeSettings,
    );
    final setWatchSetting = context.read<WatchProvider>().setWatchSetting;
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: CupertinoNavigationBar(
        backgroundColor: IosColors.barBackground,
        border: const Border(
          bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
        middle: Text(
          s.orientationTime,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
        previousPageTitle: s.general,
      ),
      child: SafeArea(
        child: ListView(
          children: [
            const SizedBox(height: 12),
            NativeWatchSettingsPanel(
              settings: settings,
              onChange: setWatchSetting,
            ),
          ],
        ),
      ),
    );
  }
}

import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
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
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.orientationTime,
        previousPageTitle: s.general,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          NativeWatchSettingsPanel(
            settings: settings,
            onChange: setWatchSetting,
          ),
        ],
      ),
    );
  }
}

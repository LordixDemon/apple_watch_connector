import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/watch_device.dart';
import '../../models/watch_telemetry.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_telemetry_panel.dart';

class StorageScreen extends StatelessWidget {
  const StorageScreen({super.key});
  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final watch = context.select<WatchProvider, WatchDevice>((p) => p.device);
    final refreshDeviceInfo = context.read<WatchProvider>().refreshDeviceInfo;
    final data = watch.telemetry;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.storage,
        previousPageTitle: s.general,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              4,
              CompanionSpacing.pageInset,
              12,
            ),
            child: WatchTelemetryPanel(
              telemetry: data,
              connected: watch.isConnected,
              refresh: refreshDeviceInfo,
            ),
          ),
          IosListSection(
            header: s.watchStorage,
            children: [
              IosListTile(
                title: s.available,
                trailingText: WatchTelemetry.formatBytes(
                  data.availableStorageBytes,
                ),
                showChevron: false,
              ),
              IosListTile(
                title: s.reclaimable,
                trailingText: WatchTelemetry.formatBytes(
                  data.purgeableSpaceBytes,
                ),
                showChevron: false,
              ),
              IosListTile(
                title: s.purgeableData,
                trailingText: WatchTelemetry.formatBytes(
                  data.userDeletableSpaceBytes,
                ),
                showChevron: false,
              ),
            ],
          ),
          IosListSection(
            header: s.watchContent,
            children: [
              IosListTile(
                title: s.userApps,
                trailingText: data.numberOfApps?.toString() ?? '—',
                showChevron: false,
              ),
              IosListTile(
                title: s.songs,
                trailingText: data.numberOfSongs?.toString() ?? '—',
                showChevron: false,
              ),
              IosListTile(
                title: s.photos,
                trailingText: data.numberOfPhotos?.toString() ?? '—',
                showChevron: false,
              ),
            ],
          ),
        ],
      ),
    );
  }
}

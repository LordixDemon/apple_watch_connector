import '../../l10n/strings.dart';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../models/native_watch_settings.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_provider.dart';
import '../../providers/watch_connection_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import 'about_device_screen.dart';
import 'software_update_screen.dart';
import 'storage_screen.dart';
import 'orientation_screen.dart';

class GeneralSettingsScreen extends StatelessWidget {
  const GeneralSettingsScreen({super.key});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final rightWrist = context.select<WatchProvider, bool?>(
      (p) => p.nativeSettings.values[NativeWatchSetting.rightWrist]?.value,
    );
    final updateAvailable = context.select<WatchProvider, bool>((p) {
      final phase = p.softwareUpdate.phase;
      return p.softwareUpdate.connected &&
          (phase == 'AVAILABLE' || phase == 'PREPARED');
    });
    final features = context.select<WatchConnectionProvider, WatchFeatures>(
      (c) => c.state.features,
    );
    final softwareUpdatesAvailable = features.softwareUpdates;
    final watchSettingsAvailable = features.watchSettings;
    final telemetryAvailable = features.telemetry;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.general,
        previousPageTitle: s.myWatch,
      ),
      child: SafeArea(
        child: ListView(
          children: [
            const SizedBox(height: 12),
            IosListSection(
              children: [
                IosListTile(
                  title: s.about,
                  onTap: () {
                    Navigator.of(context).push(
                      CupertinoPageRoute(
                        builder: (_) => const AboutDeviceScreen(),
                      ),
                    );
                  },
                ),
                if (softwareUpdatesAvailable)
                  IosListTile(
                    title: s.softwareUpdate,
                    trailing: updateAvailable
                        ? Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 7,
                                  vertical: 2,
                                ),
                                decoration: BoxDecoration(
                                  color: IosColors.systemRed,
                                  borderRadius: BorderRadius.circular(10),
                                ),
                                child: const Text(
                                  '1',
                                  style: TextStyle(
                                    color: CupertinoColors.white,
                                    fontSize: 12,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                              ),
                              const SizedBox(width: 6),
                              const Icon(
                                CupertinoIcons.chevron_forward,
                                color: IosColors.systemGray2,
                                size: 14,
                              ),
                            ],
                          )
                        : null,
                    onTap: () {
                      Navigator.of(context).push(
                        CupertinoPageRoute(
                          builder: (_) => const SoftwareUpdateScreen(),
                        ),
                      );
                    },
                  ),
                if (telemetryAvailable || !features.known)
                  IosListTile(
                    title: s.storage,
                    onTap: () {
                      Navigator.of(context).push(
                        CupertinoPageRoute(
                          builder: (_) => const StorageScreen(),
                        ),
                      );
                    },
                  ),
              ],
            ),
            if (watchSettingsAvailable || !features.known)
              IosListSection(
                children: [
                  IosListTile(
                    title: s.orientationTime,
                    trailingText: switch (rightWrist) {
                      true => s.rightWrist,
                      false => s.leftWrist,
                      null => s.notReceived,
                    },
                    onTap: () {
                      Navigator.of(context).push(
                        CupertinoPageRoute(
                          builder: (_) => const OrientationScreen(),
                        ),
                      );
                    },
                  ),
                ],
              ),
          ],
        ),
      ),
    );
  }
}

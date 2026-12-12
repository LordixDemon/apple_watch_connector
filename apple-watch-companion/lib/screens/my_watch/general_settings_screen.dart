import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/native_watch_settings.dart';
import '../../models/notification_relay_state.dart';
import '../../models/watch_features.dart';
import '../../providers/watch_connection_provider.dart';
import '../../providers/watch_provider.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'about_device_screen.dart';
import 'orientation_screen.dart';
import 'software_update_screen.dart';
import 'storage_screen.dart';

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
    final notifications = context.select<WatchProvider, NotificationRelayState>(
      (p) => p.notifications,
    );
    final features = context.select<WatchConnectionProvider, WatchFeatures>(
      (c) => c.state.features,
    );
    final softwareUpdatesAvailable = features.softwareUpdates;
    final watchSettingsAvailable = features.watchSettings;
    final telemetryAvailable = features.telemetry;
    final showCompanionServices =
        notifications.available &&
        (notifications.nowPlayingEnabled != null ||
            notifications.weatherMapsCompass != null);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.general,
        previousPageTitle: s.myWatch,
      ),
      child: ListView(
        padding: EdgeInsets.only(
          top: MediaQuery.paddingOf(context).top + 66,
          bottom: bottomClearance,
        ),
        children: [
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
                              width: 22,
                              height: 22,
                              alignment: Alignment.center,
                              decoration: const BoxDecoration(
                                color: IosColors.systemRed,
                                shape: BoxShape.circle,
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
          if (showCompanionServices)
            CompanionServicesSection(
              nowPlayingEnabled: notifications.nowPlayingEnabled,
              weatherMapsCompass: notifications.weatherMapsCompass,
              setFeature: (mode, enabled) => context
                  .read<WatchProvider>()
                  .setNotificationRelay(enabled, mode: mode),
            ),
        ],
      ),
    );
  }
}

/// Companion media & live services controls relocated from Notifications into General.
class CompanionServicesSection extends StatefulWidget {
  final bool? nowPlayingEnabled;
  final bool? weatherMapsCompass;
  final Future<String> Function(String mode, bool enabled) setFeature;

  const CompanionServicesSection({
    super.key,
    required this.nowPlayingEnabled,
    required this.weatherMapsCompass,
    required this.setFeature,
  });

  @override
  State<CompanionServicesSection> createState() =>
      _CompanionServicesSectionState();
}

class _CompanionServicesSectionState extends State<CompanionServicesSection> {
  final Set<String> _busyKeys = {};
  String? _error;

  Future<void> _toggle(String mode, bool enabled) async {
    setState(() {
      _busyKeys.add(mode);
      _error = null;
    });
    final status = await widget.setFeature(mode, enabled);
    if (!mounted) return;
    setState(() {
      _busyKeys.remove(mode);
      if (status != 'STORED') {
        _error = Strings.of(context).notificationSettingsFailed;
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        IosListSection(
          header: s.companionServicesSection,
          footer: _error == null ? s.companionServicesFooter : null,
          children: [
            if (widget.nowPlayingEnabled != null)
              IosListTile(
                title: s.nowPlayingEnabled,
                icon: CupertinoIcons.play_circle_fill,
                iconBackgroundColor: IosColors.systemPink,
                trailing: CupertinoSwitch(
                  value: widget.nowPlayingEnabled!,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: _busyKeys.contains('nowPlayingEnabled')
                      ? null
                      : (v) => _toggle('nowPlayingEnabled', v),
                ),
                showChevron: false,
              ),
            if (widget.weatherMapsCompass != null)
              IosListTile(
                title: s.weatherMapsCompass,
                icon: CupertinoIcons.location_fill,
                iconBackgroundColor: IosColors.systemBlue,
                trailing: CupertinoSwitch(
                  value: widget.weatherMapsCompass!,
                  activeTrackColor: IosColors.systemGreen,
                  onChanged: _busyKeys.contains('weatherMapsCompass')
                      ? null
                      : (v) => _toggle('weatherMapsCompass', v),
                ),
                showChevron: false,
              ),
          ],
        ),
        if (_error != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(32, 0, 32, 10),
            child: Text(
              _error!,
              style: const TextStyle(
                color: IosColors.systemRed,
                fontSize: 13,
                height: 1.35,
              ),
            ),
          ),
      ],
    );
  }
}

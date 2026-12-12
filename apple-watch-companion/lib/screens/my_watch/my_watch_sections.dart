import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import '../../l10n/strings.dart';
import '../../models/watch_connection_state.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../connection/watch_diagnostics_screen.dart';
import 'about_device_screen.dart';
import 'clock_sync_screen.dart';
import 'general_settings_screen.dart';
import 'health_activity_screen.dart';
import 'notifications_screen.dart';
import 'orientation_screen.dart';
import 'phone_services_screen.dart';
import 'software_update_screen.dart';
import 'storage_screen.dart';
import 'watch_unlock_screen.dart';

class MyWatchSettingsGroups extends StatelessWidget {
  final WatchConnectionState connection;
  final bool updateBadge;
  final ValueChanged<Widget> onPushScreen;

  const MyWatchSettingsGroups({
    super.key,
    required this.connection,
    required this.updateBadge,
    required this.onPushScreen,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        // Group 1: Watch interactive surfaces (Notifications, Health)
        if (connection.features.notifications ||
            connection.features.watchNotifications ||
            connection.features.health ||
            connection.features.phoneServices ||
            defaultTargetPlatform == TargetPlatform.android)
          IosListSection(
            margin: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              10,
              CompanionSpacing.pageInset,
              8,
            ),
            children: [
              if (connection.features.notifications ||
                  connection.features.watchNotifications)
                IosListTile(
                  icon: CupertinoIcons.bell_fill,
                  iconBackgroundColor: IosColors.systemRed,
                  title: s.notifications,
                  onTap: () => onPushScreen(const NotificationsScreen()),
                ),
              if (connection.features.phoneServices)
                IosListTile(
                  icon: CupertinoIcons.phone_fill,
                  iconBackgroundColor: IosColors.systemGreen,
                  title: s.phoneServices,
                  onTap: () => onPushScreen(const PhoneServicesScreen()),
                ),
              if (defaultTargetPlatform == TargetPlatform.android)
                IosListTile(
                  icon: CupertinoIcons.lock_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.androidWatchUnlock,
                  onTap: () => onPushScreen(const WatchUnlockScreen()),
                ),
              if (connection.features.health)
                IosListTile(
                  icon: CupertinoIcons.heart_fill,
                  iconBackgroundColor: IosColors.activityRed,
                  title: s.activityHealth,
                  onTap: () => onPushScreen(const HealthActivityScreen()),
                ),
              if (defaultTargetPlatform == TargetPlatform.android)
                IosListTile(
                  icon: CupertinoIcons.clock_fill,
                  iconBackgroundColor: IosColors.systemOrange,
                  title: s.clockSyncTitle,
                  onTap: () => onPushScreen(const ClockSyncScreen()),
                ),
            ],
          ),
        // Group 2: System Settings (General, Orientation, Updates, Storage)
        if (connection.features.watchSettings ||
            connection.features.telemetry ||
            connection.features.softwareUpdates)
          IosListSection(
            margin: const EdgeInsets.fromLTRB(
              CompanionSpacing.pageInset,
              8,
              CompanionSpacing.pageInset,
              12,
            ),
            children: [
              IosListTile(
                icon: CupertinoIcons.gear_alt_fill,
                iconBackgroundColor: IosColors.systemGray,
                title: s.general,
                trailing: updateBadge ? const MyWatchUpdateCountBadge() : null,
                onTap: () => onPushScreen(const GeneralSettingsScreen()),
              ),
              if (connection.features.watchSettings)
                IosListTile(
                  icon: CupertinoIcons.arrow_2_circlepath,
                  iconBackgroundColor: IosColors.systemBlue,
                  title: s.orientationTime,
                  onTap: () => onPushScreen(const OrientationScreen()),
                ),
              if (connection.features.softwareUpdates)
                IosListTile(
                  icon: CupertinoIcons.arrow_down_circle_fill,
                  iconBackgroundColor: IosColors.systemIndigo,
                  title: s.softwareUpdate,
                  trailing: updateBadge
                      ? const MyWatchUpdateCountBadge()
                      : null,
                  onTap: () => onPushScreen(const SoftwareUpdateScreen()),
                ),
              if (connection.features.telemetry)
                IosListTile(
                  icon: CupertinoIcons.tray_full_fill,
                  iconBackgroundColor: IosColors.systemTeal,
                  title: s.storage,
                  onTap: () => onPushScreen(const StorageScreen()),
                ),
            ],
          ),
      ],
    );
  }
}

class MyWatchSettingsSearchResults extends StatelessWidget {
  final WatchConnectionState connection;
  final String query;
  final VoidCallback onOpenConnection;
  final VoidCallback onOpenFaceLibrary;
  final ValueChanged<Widget> onPushScreen;

  const MyWatchSettingsSearchResults({
    super.key,
    required this.connection,
    required this.query,
    required this.onOpenConnection,
    required this.onOpenFaceLibrary,
    required this.onPushScreen,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final entries =
        <
          ({
            String title,
            String keywords,
            IconData icon,
            Color color,
            VoidCallback onTap,
          })
        >[
          (
            title: s.allWatches,
            keywords:
                'watch pair bluetooth wifi connect disconnect unpair часы пара',
            icon: CupertinoIcons.link,
            color: IosColors.systemOrange,
            onTap: onOpenConnection,
          ),
          if (connection.features.nativeFaces)
            (
              title: s.myFaces,
              keywords: 'faces циферблаты edit reorder delete',
              icon: CupertinoIcons.square_grid_2x2_fill,
              color: IosColors.systemOrange,
              onTap: onOpenFaceLibrary,
            ),
          if (defaultTargetPlatform == TargetPlatform.android)
            (
              title: s.androidWatchUnlock,
              keywords: 'unlock passcode fingerprint разблокировка 解锁 잠금',
              icon: CupertinoIcons.lock_fill,
              color: IosColors.systemIndigo,
              onTap: () => onPushScreen(const WatchUnlockScreen()),
            ),
          if (connection.features.notifications ||
              connection.features.watchNotifications)
            (
              title: s.notifications,
              keywords: 'notifications mirror alerts sms уведомления',
              icon: CupertinoIcons.bell_fill,
              color: IosColors.systemRed,
              onTap: () => onPushScreen(const NotificationsScreen()),
            ),
          if (connection.features.phoneServices)
            (
              title: s.phoneServices,
              keywords: 'phone calls sms messages contacts recents',
              icon: CupertinoIcons.phone_fill,
              color: IosColors.systemGreen,
              onTap: () => onPushScreen(const PhoneServicesScreen()),
            ),
          if (connection.features.health)
            (
              title: s.activityHealth,
              keywords:
                  'health fitness rings heart sleep ecg workouts здоровье фитнес пульс сон',
              icon: CupertinoIcons.heart_fill,
              color: IosColors.activityRed,
              onTap: () => onPushScreen(const HealthActivityScreen()),
            ),
          if (defaultTargetPlatform == TargetPlatform.android)
            (
              title: s.clockSyncTitle,
              keywords: '${s.clockAlarms} ${s.clockTimers} ${s.clockCities}',
              icon: CupertinoIcons.clock_fill,
              color: IosColors.systemOrange,
              onTap: () => onPushScreen(const ClockSyncScreen()),
            ),
          if (connection.features.watchSettings ||
              connection.features.telemetry ||
              connection.features.softwareUpdates) ...[
            (
              title: s.general,
              keywords:
                  'general основные settings now playing media weather maps compass воспроизведение погода карты компас',
              icon: CupertinoIcons.gear_alt_fill,
              color: IosColors.systemGray,
              onTap: () => onPushScreen(const GeneralSettingsScreen()),
            ),
            (
              title: s.about,
              keywords:
                  'about model serial mac wifi seid об устройстве о часах',
              icon: CupertinoIcons.info_circle_fill,
              color: IosColors.systemBlue,
              onTap: () => onPushScreen(const AboutDeviceScreen()),
            ),
          ],
          if (connection.features.watchSettings)
            (
              title: s.orientationTime,
              keywords:
                  'orientation wrist crown left right 24 положение запястье',
              icon: CupertinoIcons.arrow_2_circlepath,
              color: IosColors.systemBlue,
              onTap: () => onPushScreen(const OrientationScreen()),
            ),
          if (connection.features.softwareUpdates)
            (
              title: s.softwareUpdate,
              keywords: 'software update watchos ota обновление по',
              icon: CupertinoIcons.arrow_down_circle_fill,
              color: IosColors.systemIndigo,
              onTap: () => onPushScreen(const SoftwareUpdateScreen()),
            ),
          if (connection.features.telemetry)
            (
              title: s.storage,
              keywords: 'storage capacity memory songs photos хранилище память',
              icon: CupertinoIcons.tray_full_fill,
              color: IosColors.systemTeal,
              onTap: () => onPushScreen(const StorageScreen()),
            ),
          (
            title: s.watchDiagnostics,
            keywords: 'diagnostics logs bridge hal диагностика журнал',
            icon: CupertinoIcons.waveform_path_ecg,
            color: IosColors.systemGreen,
            onTap: () => onPushScreen(const WatchDiagnosticsScreen()),
          ),
        ];

    final matches = entries
        .where(
          (e) =>
              e.title.toLowerCase().contains(query) ||
              e.keywords.toLowerCase().contains(query),
        )
        .toList(growable: false);

    if (matches.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 36),
        child: Center(
          child: Text(
            s.searchSettingsNoMatches,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 16,
            ),
          ),
        ),
      );
    }

    return IosListSection(
      margin: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        8,
        CompanionSpacing.pageInset,
        12,
      ),
      children: [
        for (final match in matches)
          IosListTile(
            icon: match.icon,
            iconBackgroundColor: match.color,
            title: match.title,
            onTap: match.onTap,
          ),
      ],
    );
  }
}

class MyWatchSettingsSearchPill extends StatelessWidget {
  final TextEditingController controller;
  final String placeholder;
  final ValueChanged<String> onChanged;

  const MyWatchSettingsSearchPill({
    super.key,
    required this.controller,
    required this.placeholder,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: 44,
      child: CupertinoSearchTextField(
        controller: controller,
        onChanged: onChanged,
        placeholder: placeholder,
        placeholderStyle: const TextStyle(
          color: IosColors.secondaryLabel,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        style: const TextStyle(
          color: IosColors.label,
          fontSize: 16,
          letterSpacing: -0.32,
        ),
        backgroundColor: IosColors.searchFieldBackground,
        borderRadius: BorderRadius.circular(22),
        prefixInsets: const EdgeInsetsDirectional.fromSTEB(14, 0, 6, 0),
        suffixInsets: const EdgeInsetsDirectional.fromSTEB(0, 0, 12, 0),
        itemColor: IosColors.secondaryLabel,
        itemSize: 18,
      ),
    );
  }
}

class MyWatchHeaderBatteryBadge extends StatelessWidget {
  final int level;
  final bool charging;
  final VoidCallback onTap;

  const MyWatchHeaderBatteryBadge({
    super.key,
    required this.level,
    required this.charging,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final tint = charging
        ? IosColors.systemGreen
        : level <= 20
        ? IosColors.systemRed
        : IosColors.systemGreen;
    return LiquidGlassPillButton(
      label: '$level%',
      leadingIcon: charging
          ? CupertinoIcons.bolt_fill
          : CupertinoIcons.battery_75_percent,
      textColor: tint,
      padding: const EdgeInsets.symmetric(horizontal: 11),
      onPressed: onTap,
    );
  }
}

class MyWatchUpdateCountBadge extends StatelessWidget {
  const MyWatchUpdateCountBadge({super.key});

  @override
  Widget build(BuildContext context) {
    return Row(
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
    );
  }
}

import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../liquid_glass/liquid_glass_surface.dart';
import 'health_primitives.dart';

/// Navigation bar trailing action pill for Live Heart Rate, Health Sync, and Export.
class HealthNavTrailingActions extends StatelessWidget {
  final bool connected;
  final bool monitorActive;
  final bool syncing;
  final bool hasDashboard;
  final VoidCallback onOpenLiveHeartRate;
  final VoidCallback onSync;
  final VoidCallback onExport;
  final String? settingsLabel;
  final VoidCallback? onSettings;

  const HealthNavTrailingActions({
    super.key,
    required this.connected,
    required this.monitorActive,
    required this.syncing,
    required this.hasDashboard,
    required this.onOpenLiveHeartRate,
    required this.onSync,
    required this.onExport,
    this.settingsLabel,
    this.onSettings,
  });

  @override
  Widget build(BuildContext context) {
    final actions = <Widget>[
      if (connected)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: onOpenLiveHeartRate,
          child: Icon(
            CupertinoIcons.heart_fill,
            size: 18,
            color: monitorActive ? IosColors.systemGreen : IosColors.systemPink,
          ),
        ),
      if (connected)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: syncing ? null : onSync,
          child: syncing
              ? const CupertinoActivityIndicator(radius: 9)
              : const Icon(
                  CupertinoIcons.arrow_2_circlepath,
                  size: 19,
                  color: IosColors.fitnessLime,
                ),
        ),
      if (hasDashboard)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: onExport,
          child: const Icon(
            CupertinoIcons.share,
            size: 19,
            color: IosColors.label,
          ),
        ),
      if (onSettings != null)
        Semantics(
          label: settingsLabel,
          button: true,
          child: CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(34, 34),
            onPressed: onSettings,
            child: const Icon(
              CupertinoIcons.gear,
              size: 19,
              color: IosColors.label,
            ),
          ),
        ),
    ];

    if (actions.isEmpty) return const SizedBox.shrink();
    return LiquidGlassActionPill(height: 36, actions: actions);
  }
}

/// Top segmented mode control switching between Fitness summary (0) and Health browse (1).
class HealthModeSwitcher extends StatelessWidget {
  final int mode;
  final ValueChanged<int> onModeChanged;

  const HealthModeSwitcher({
    super.key,
    required this.mode,
    required this.onModeChanged,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        6,
        CompanionSpacing.pageInset,
        14,
      ),
      child: CupertinoSlidingSegmentedControl<int>(
        groupValue: mode,
        backgroundColor: IosColors.glassFill,
        thumbColor: IosColors.tertiarySystemBackground,
        children: {
          0: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
            child: Text(
              s.fitnessMode,
              style: TextStyle(
                color: mode == 0 ? IosColors.fitnessLime : IosColors.label,
                fontSize: 14,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
          1: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
            child: Text(
              s.healthMode,
              style: TextStyle(
                color: mode == 1 ? IosColors.systemBlue : IosColors.label,
                fontSize: 14,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        },
        onValueChanged: (value) {
          if (value != null) {
            onModeChanged(value);
          }
        },
      ),
    );
  }
}

/// Transient feedback banner for Health sync and export actions.
class HealthStatusBanner extends StatelessWidget {
  final String message;
  final bool isError;

  const HealthStatusBanner({
    super.key,
    required this.message,
    required this.isError,
  });

  @override
  Widget build(BuildContext context) {
    final color = isError ? IosColors.systemOrange : IosColors.systemGreen;
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        0,
        CompanionSpacing.pageInset,
        12,
      ),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.14),
          borderRadius: BorderRadius.circular(18),
        ),
        child: Text(
          message,
          style: TextStyle(
            color: color,
            fontSize: 13,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

/// Live / Synced / Cached status indicator strip above the Health dashboard cards.
class HealthDashboardStatusHeader extends StatelessWidget {
  final HealthDashboard dashboard;
  final bool connected;
  final bool isCached;
  final LiveHeartRateState liveHeartRate;

  const HealthDashboardStatusHeader({
    super.key,
    required this.dashboard,
    required this.connected,
    required this.isCached,
    required this.liveHeartRate,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final nowMs = DateTime.now().millisecondsSinceEpoch;
    final hrFresh = liveHeartRate.isFreshAt(
      nowMs,
      maxAge: const Duration(minutes: 5),
    );
    final latestSampleTs = dashboard.vitals.heartRate?.timestampMs ?? 0;
    final sampleFresh =
        latestSampleTs > 0 &&
        (nowMs - latestSampleTs).abs() <=
            const Duration(minutes: 5).inMilliseconds;

    final Color badgeColor;
    final String badgeLabel;
    if (!connected || isCached || !dashboard.live) {
      badgeColor = IosColors.systemOrange;
      badgeLabel = s.healthCached;
    } else if (liveHeartRate.monitorActive || hrFresh || sampleFresh) {
      badgeColor = IosColors.systemGreen;
      badgeLabel = s.live;
    } else {
      badgeColor = IosColors.systemBlue;
      badgeLabel = u.syncedBadge;
    }

    final totalSamples =
        dashboard.quantityCount +
        dashboard.categoryCount +
        dashboard.workoutCount;
    return Padding(
      padding: const EdgeInsets.symmetric(
        horizontal: CompanionSpacing.pageInset + 4,
      ),
      child: Row(
        children: [
          Container(
            width: 8,
            height: 8,
            decoration: BoxDecoration(
              color: badgeColor,
              shape: BoxShape.circle,
            ),
          ),
          const SizedBox(width: 6),
          Text(
            badgeLabel,
            style: TextStyle(
              color: badgeColor,
              fontSize: 11,
              fontWeight: FontWeight.w800,
              letterSpacing: 0.4,
            ),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              s.healthLastUpdated(
                HealthFormat.clock(dashboard.generatedAtMs),
                totalSamples,
              ),
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
        ],
      ),
    );
  }
}

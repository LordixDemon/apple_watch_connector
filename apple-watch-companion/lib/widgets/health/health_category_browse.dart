import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../models/sleep_summary.dart';
import '../../providers/watch_provider.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../ios_list_section.dart';
import '../ios_list_tile.dart';
import '../ios_nav_bar.dart';
import '../liquid_glass/ios26_controls.dart';
import '../liquid_glass/liquid_glass_tab_bar.dart';
import 'activity_rings_card.dart';
import 'ecg_section_card.dart';
import 'fitness_bento_metrics.dart';
import 'health_primitives.dart';
import 'heart_rate_detail_screen.dart';
import 'sleep_hypnogram_card.dart';
import 'ultra_performance_card.dart';
import 'vitals_section_card.dart';
import 'workouts_section_card.dart';

/// iOS 26.2 Health.app Summary & Categories view (`health/01_summary_top.png` &
/// `health/04_browse_top.png`) with pinned metric cards and Ambient Top-Glow
/// category drill-downs (`Heart`, `Sleep`, `Vitals`, `Activity`, `Workouts`, `Ultra`).
class HealthCategoryBrowseView extends StatelessWidget {
  final HealthDashboard? dashboard;
  final LiveHeartRateState? liveHeartRate;
  final bool connected;
  final SleepSummary? sleep;
  final List<SleepTimelineSegment> sleepSegments;
  final Future<void> Function(WorkoutItem)? onExportGpx;

  const HealthCategoryBrowseView({
    super.key,
    required this.dashboard,
    this.liveHeartRate,
    this.connected = false,
    required this.sleep,
    required this.sleepSegments,
    this.onExportGpx,
  });

  int? _sleepScore(SleepSummary? s) {
    if (s == null || s.asleepMinutes <= 0) return null;
    // Honest derived score (0..100) from observed duration vs 8h (480m) & awake ratio.
    final durationRatio = (s.asleepMinutes / 480.0).clamp(0.0, 1.0);
    final total = s.asleepMinutes + s.awakeMinutes;
    final efficiency = total > 0 ? s.asleepMinutes / total : 1.0;
    final score = (durationRatio * 70 + efficiency * 30).round().clamp(1, 100);
    return score;
  }

  double? _effectiveHeartRateBpm(VitalsDashboard? vitals) {
    final hist = vitals?.heartRate;
    final live = liveHeartRate;
    if (live != null &&
        live.hasReading &&
        live.sampleTimestampMs != null &&
        (hist == null || live.sampleTimestampMs! >= hist.timestampMs)) {
      return live.bpm;
    }
    return hist?.value;
  }

  void _openHeartRateMonitor(
    BuildContext context, {
    bool autoStartLive = false,
  }) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HeartRateDetailScreen(autoStartLive: autoStartLive),
      ),
    );
  }

  void _openReactiveCategory(
    BuildContext context, {
    required String title,
    required Color glowColor,
    required Color tintColor,
    required List<Widget> Function(
      BuildContext ctx,
      HealthDashboard? liveDash,
      LiveHeartRateState liveHr,
      SleepSummary? liveSleep,
      bool isConnected,
    )
    builder,
  }) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HealthCategoryDetailScreen.reactive(
          title: title,
          glowColor: glowColor,
          tintColor: tintColor,
          builder: builder,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final act = dashboard?.activity;
    final vitals = dashboard?.vitals;
    final sleepScore = _sleepScore(sleep);
    final hrBpm = _effectiveHeartRateBpm(vitals);
    final hrLiveActive = connected && (liveHeartRate?.monitorActive ?? false);

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset + 4,
            4,
            CompanionSpacing.pageInset + 4,
            10,
          ),
          child: Text(
            s.pinnedSection,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 22,
              fontWeight: FontWeight.w700,
              letterSpacing: -0.45,
            ),
          ),
        ),
        if (hrBpm != null || connected)
          _HealthPinnedCard(
            icon: CupertinoIcons.heart_fill,
            accentColor: IosColors.systemPink,
            title: s.heartRate,
            value: hrBpm != null ? '${hrBpm.round()} ${s.bpm}' : u.measureShort,
            liveBadge: hrLiveActive ? s.live : null,
            onTap: () => _openHeartRateMonitor(context),
          ),
        if (act != null && act.hasAnyData)
          _HealthPinnedCard(
            icon: CupertinoIcons.flame_fill,
            accentColor: IosColors.healthActivityAccent,
            title: s.activity,
            value: act.activeEnergyKcal != null
                ? '${act.activeEnergyKcal!.round()} ${u.kcal}'
                : (act.steps != null ? '${act.steps!.round()}' : '—'),
            onTap: () => _openReactiveCategory(
              context,
              title: s.activity,
              glowColor: IosColors.healthActivityGlow,
              tintColor: IosColors.healthActivityAccent,
              builder: (_, liveDash, _, _, _) {
                final cur = liveDash?.activity ?? act;
                return [
                  ActivityRingsCard(activity: cur),
                  const SizedBox(height: 14),
                  FitnessBentoMetricRow(activity: cur),
                ];
              },
            ),
          ),
        if (sleep != null)
          _HealthPinnedCard(
            icon: CupertinoIcons.bed_double_fill,
            accentColor: IosColors.systemIndigo,
            title: sleepScore != null ? s.sleepScoreLabel : s.sleepCategory,
            value: sleepScore != null
                ? '$sleepScore / 100'
                : u.formatDurationSeconds(sleep!.asleepMinutes * 60.0),
            onTap: () => _openReactiveCategory(
              context,
              title: s.sleepCategory,
              glowColor: IosColors.healthSleepGlow,
              tintColor: IosColors.systemIndigo,
              builder: (_, liveDash, _, liveSleep, _) {
                final curSleep = liveSleep ?? liveDash?.sleep ?? sleep!;
                final curSegs = liveDash?.sleepSegments ?? sleepSegments;
                return [
                  SleepHypnogramCard(sleep: curSleep, segments: curSegs),
                ];
              },
            ),
          ),
        const SizedBox(height: 8),
        Padding(
          padding: const EdgeInsets.fromLTRB(
            CompanionSpacing.pageInset + 4,
            8,
            CompanionSpacing.pageInset + 4,
            6,
          ),
          child: Text(
            s.healthCategories,
            style: const TextStyle(
              color: IosColors.label,
              fontSize: 22,
              fontWeight: FontWeight.w700,
              letterSpacing: -0.45,
            ),
          ),
        ),
        IosListSection(
          children: [
            if (act != null && act.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.flame_fill,
                  color: IosColors.healthActivityAccent,
                  size: 24,
                ),
                title: s.activity,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.activity,
                  glowColor: IosColors.healthActivityGlow,
                  tintColor: IosColors.healthActivityAccent,
                  builder: (_, liveDash, _, _, _) {
                    final cur = liveDash?.activity ?? act;
                    return [
                      ActivityRingsCard(activity: cur),
                      const SizedBox(height: 14),
                      FitnessBentoMetricRow(activity: cur),
                    ];
                  },
                ),
              ),
            if ((vitals != null && vitals.hasAnyData) || connected)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.heart_fill,
                  color: IosColors.systemPink,
                  size: 24,
                ),
                title: s.heartCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.heartCategory,
                  glowColor: IosColors.healthHeartGlow,
                  tintColor: IosColors.systemPink,
                  builder: (ctx, liveDash, liveHr, _, isConn) {
                    final curVitals =
                        liveDash?.vitals ?? vitals ?? const VitalsDashboard();
                    final curEcg =
                        liveDash?.ecgRecords ??
                        dashboard?.ecgRecords ??
                        const [];
                    return [
                      VitalsSectionCard(
                        vitals: curVitals,
                        liveHeartRate: liveHr,
                        connected: isConn,
                        onOpenHeartRate: () => _openHeartRateMonitor(ctx),
                        onMeasureHeartRate: () =>
                            _openHeartRateMonitor(ctx, autoStartLive: true),
                      ),
                      if (curEcg.isNotEmpty) ...[
                        const SizedBox(height: 14),
                        EcgSectionCard(recordings: curEcg),
                      ],
                    ];
                  },
                ),
              ),
            if (sleep != null)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.bed_double_fill,
                  color: IosColors.systemIndigo,
                  size: 24,
                ),
                title: s.sleepCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.sleepCategory,
                  glowColor: IosColors.healthSleepGlow,
                  tintColor: IosColors.systemIndigo,
                  builder: (_, liveDash, _, liveSleep, _) {
                    final curSleep = liveSleep ?? liveDash?.sleep ?? sleep!;
                    final curSegs = liveDash?.sleepSegments ?? sleepSegments;
                    return [
                      SleepHypnogramCard(sleep: curSleep, segments: curSegs),
                    ];
                  },
                ),
              ),
            if (vitals != null && vitals.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.waveform_path_ecg,
                  color: IosColors.systemRed,
                  size: 24,
                ),
                title: s.vitalsCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.vitalsCategory,
                  glowColor: IosColors.healthVitalsGlow,
                  tintColor: IosColors.systemRed,
                  builder: (ctx, liveDash, liveHr, _, isConn) => [
                    VitalsSectionCard(
                      vitals: liveDash?.vitals ?? vitals,
                      liveHeartRate: liveHr,
                      connected: isConn,
                      onOpenHeartRate: () => _openHeartRateMonitor(ctx),
                      onMeasureHeartRate: () =>
                          _openHeartRateMonitor(ctx, autoStartLive: true),
                    ),
                  ],
                ),
              ),
            if (dashboard != null && dashboard!.workouts.isNotEmpty)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.sportscourt_fill,
                  color: IosColors.fitnessLime,
                  size: 24,
                ),
                title: s.workoutsCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.workoutsCategory,
                  glowColor: IosColors.healthWorkoutsGlow,
                  tintColor: IosColors.fitnessLime,
                  builder: (_, liveDash, _, _, _) => [
                    WorkoutsSectionCard(
                      workouts: liveDash?.workouts ?? dashboard!.workouts,
                      onExportGpx: onExportGpx,
                    ),
                  ],
                ),
              ),
            if (dashboard != null && dashboard!.performance.hasAnyData)
              IosListTile(
                leading: const Icon(
                  CupertinoIcons.speedometer,
                  color: IosColors.systemOrange,
                  size: 24,
                ),
                title: s.ultraCategory,
                onTap: () => _openReactiveCategory(
                  context,
                  title: s.ultraCategory,
                  glowColor: IosColors.healthActivityGlow,
                  tintColor: IosColors.systemOrange,
                  builder: (_, liveDash, _, _, _) => [
                    UltraPerformanceCard(
                      performance:
                          liveDash?.performance ?? dashboard!.performance,
                    ),
                  ],
                ),
              ),
          ],
        ),
      ],
    );
  }
}

class _HealthPinnedCard extends StatelessWidget {
  final IconData icon;
  final Color accentColor;
  final String title;
  final String value;
  final String? liveBadge;
  final VoidCallback onTap;

  const _HealthPinnedCard({
    required this.icon,
    required this.accentColor,
    required this.title,
    required this.value,
    this.liveBadge,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        CompanionSpacing.pageInset,
        0,
        CompanionSpacing.pageInset,
        12,
      ),
      child: GestureDetector(
        onTap: onTap,
        child: Container(
          constraints: const BoxConstraints(minHeight: 118),
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: IosColors.secondaryGroupedBackground,
            borderRadius: BorderRadius.circular(CompanionSpacing.cardRadius),
            border: Border.all(
              color: liveBadge != null
                  ? accentColor.withValues(alpha: 0.4)
                  : IosColors.cardSpecularBorder,
              width: liveBadge != null ? 0.8 : 0.5,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Row(
                children: [
                  Icon(icon, color: accentColor, size: 17),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: accentColor,
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  if (liveBadge != null) ...[
                    Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 8,
                        vertical: 2,
                      ),
                      decoration: BoxDecoration(
                        color: IosColors.systemGreen.withValues(alpha: 0.18),
                        borderRadius: BorderRadius.circular(999),
                      ),
                      child: Text(
                        liveBadge!,
                        style: const TextStyle(
                          color: IosColors.systemGreen,
                          fontSize: 10.5,
                          fontWeight: FontWeight.w800,
                        ),
                      ),
                    ),
                    const SizedBox(width: 6),
                  ],
                  const Icon(
                    CupertinoIcons.chevron_forward,
                    color: IosColors.systemGray2,
                    size: 14,
                  ),
                ],
              ),
              const SizedBox(height: 24),
              Text(
                value,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 28,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.5,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

typedef HealthCategoryReactiveBuilder =
    List<Widget> Function(
      BuildContext context,
      HealthDashboard? dashboard,
      LiveHeartRateState liveHeartRate,
      SleepSummary? sleep,
      bool connected,
    );

typedef _CategoryDetailSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  LiveHeartRateState liveHeartRate,
  SleepSummary? sleep,
});

/// iOS 26.2 Health.app category detail screen with Ambient Top-Glow gradient
/// (`health/08_cat_heart.png`, `09_cat_sleep.png`, `10_cat_vitals.png`).
/// Supports both static `children` and live reactive `WatchProvider` updates.
class HealthCategoryDetailScreen extends StatelessWidget {
  final String title;
  final Color glowColor;
  final Color tintColor;
  final List<Widget>? children;
  final HealthCategoryReactiveBuilder? reactiveBuilder;

  const HealthCategoryDetailScreen({
    super.key,
    required this.title,
    required this.glowColor,
    required this.tintColor,
    required List<Widget> this.children,
  }) : reactiveBuilder = null;

  const HealthCategoryDetailScreen.reactive({
    super.key,
    required this.title,
    required this.glowColor,
    required this.tintColor,
    required HealthCategoryReactiveBuilder builder,
  }) : reactiveBuilder = builder,
       children = null;

  @override
  Widget build(BuildContext context) {
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);
    final List<Widget> bodyWidgets;
    bool allowPullToRefresh = false;

    if (reactiveBuilder != null) {
      final slice = context.select<WatchProvider, _CategoryDetailSlice>(
        (p) => (
          connected: p.device.isConnected,
          dashboard: p.healthDashboard,
          liveHeartRate: p.liveHeartRate,
          sleep: p.sleep,
        ),
      );
      allowPullToRefresh = slice.connected;
      bodyWidgets = reactiveBuilder!(
        context,
        slice.dashboard,
        slice.liveHeartRate,
        slice.sleep,
        slice.connected,
      );
    } else {
      bodyWidgets = children ?? const <Widget>[];
    }

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: title,
        backTintBorderColor: tintColor.withValues(alpha: 0.55),
      ),
      child: AmbientTopGlow(
        glowColor: glowColor,
        child: CustomScrollView(
          physics: const BouncingScrollPhysics(
            parent: AlwaysScrollableScrollPhysics(),
          ),
          slivers: [
            SliverToBoxAdapter(
              child: SizedBox(
                height: MediaQuery.paddingOf(context).top + 56,
              ),
            ),
            if (allowPullToRefresh)
              CupertinoSliverRefreshControl(
                onRefresh: () async {
                  await context.read<WatchProvider>().pullHealth();
                },
              ),
            SliverList(
              delegate: SliverChildListDelegate([
                Padding(
                  padding: const EdgeInsets.fromLTRB(
                    CompanionSpacing.pageInset + 2,
                    10,
                    CompanionSpacing.pageInset + 2,
                    16,
                  ),
                  child: Text(
                    title,
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 32,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 0.2,
                    ),
                  ),
                ),
                ...bodyWidgets,
                SizedBox(height: bottomClearance),
              ]),
            ),
          ],
        ),
      ),
    );
  }
}

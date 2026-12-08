import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../models/health_metrics.dart';
import '../../models/sleep_summary.dart';
import '../../providers/watch_provider.dart';
import '../../services/health_export_service.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/health/activity_rings_card.dart';
import '../../widgets/health/ecg_section_card.dart';
import '../../widgets/health/fitness_bento_widgets.dart';
import '../../widgets/health/health_empty_state.dart';
import '../../widgets/health/health_primitives.dart';
import '../../widgets/health/heart_rate_detail_screen.dart';
import '../../widgets/health/legacy_measurements_card.dart';
import '../../widgets/health/sleep_hypnogram_card.dart';
import '../../widgets/health/ultra_performance_card.dart';
import '../../widgets/health/vitals_section_card.dart';
import '../../widgets/health/workouts_section_card.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/ios26_controls.dart';
import '../../widgets/liquid_glass/liquid_glass_surface.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';

typedef _HealthScreenSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  bool isCached,
  LiveHeartRateState liveHeartRate,
  bool hasHealthObservation,
  HealthMetrics health,
  SleepSummary? sleep,
});

/// Flagship iOS 26.2 Fitness & Health hub combining:
/// - **Fitness mode** (default): Activity Rings, 2-col Bento Steps/Distance,
///   Trends Bento, Live Heart Rate & Vitals, ECG, Ultra Performance, Sleep Hypnogram & Workouts
/// - **Health mode**: Ambient Top-Glow Pinned Summary cards + Health Categories
///   drilling into reactive category-tinted Ambient Top-Glow detail views
class HealthActivityScreen extends StatefulWidget {
  const HealthActivityScreen({super.key});

  @override
  State<HealthActivityScreen> createState() => _HealthActivityScreenState();
}

class _HealthActivityScreenState extends State<HealthActivityScreen> {
  int _mode = 0; // 0 = Fitness (full summary), 1 = Health (categories & pinned)
  bool _syncing = false;
  String? _statusMessage;
  bool _statusIsError = false;
  int? _statusBaselineGeneratedAtMs;
  int? _baselineSyncCompletedAtMs;
  Timer? _syncTimeoutTimer;
  Timer? _bannerDismissTimer;

  @override
  void dispose() {
    _syncTimeoutTimer?.cancel();
    _bannerDismissTimer?.cancel();
    super.dispose();
  }

  void _scheduleBannerDismiss() {
    _bannerDismissTimer?.cancel();
    _bannerDismissTimer = Timer(const Duration(milliseconds: 3500), () {
      if (mounted) {
        setState(() => _statusMessage = null);
      }
    });
  }

  void _openHeartRateMonitor({bool autoStartLive = false}) {
    Navigator.of(context).push(
      CupertinoPageRoute(
        builder: (_) => HeartRateDetailScreen(autoStartLive: autoStartLive),
      ),
    );
  }

  Future<void> _syncNow(AppLocalizations s) async {
    if (_syncing) return;
    final provider = context.read<WatchProvider>();
    final u = HealthUnits.of(s.localeName);
    final baselineGen = provider.healthDashboard?.generatedAtMs;
    final baselineSync = provider.liveHeartRate.healthSyncCompletedAtMs;
    _syncTimeoutTimer?.cancel();
    _bannerDismissTimer?.cancel();
    setState(() {
      _syncing = true;
      _statusMessage = null;
      _statusBaselineGeneratedAtMs = baselineGen;
      _baselineSyncCompletedAtMs = baselineSync;
    });
    final status = await provider.pullHealth();
    if (!mounted) return;
    if (status == 'QUEUED' || status == 'OK') {
      setState(() {
        _statusIsError = false;
        _statusMessage = s.healthSyncQueued;
      });
      _scheduleBannerDismiss();
      _syncTimeoutTimer = Timer(const Duration(seconds: 4), () {
        if (mounted && _syncing) {
          setState(() => _syncing = false);
        }
      });
      return;
    }
    if (status == 'RATE_LIMITED') {
      setState(() {
        _syncing = false;
        _statusIsError = false;
        _statusMessage = u.healthSyncRateLimited;
      });
      _scheduleBannerDismiss();
      return;
    }
    setState(() {
      _syncing = false;
      _statusIsError = true;
      _statusMessage = s.healthSyncUnavailable;
    });
  }

  Future<void> _showExportSheet(
    HealthDashboard dashboard,
    AppLocalizations s,
  ) async {
    await showCupertinoModalPopup<void>(
      context: context,
      builder: (sheetCtx) => CupertinoActionSheet(
        title: Text(s.healthExportTitle),
        actions: [
          CupertinoActionSheetAction(
            onPressed: () {
              Navigator.of(sheetCtx).pop();
              _runExportAction(
                () => HealthExportService.saveExport(dashboard, csv: false),
                s,
              );
            },
            child: Text(s.healthExportJson),
          ),
          CupertinoActionSheetAction(
            onPressed: () {
              Navigator.of(sheetCtx).pop();
              _runExportAction(
                () => HealthExportService.saveExport(dashboard, csv: true),
                s,
              );
            },
            child: Text(s.healthExportCsv),
          ),
        ],
        cancelButton: CupertinoActionSheetAction(
          isDefaultAction: true,
          onPressed: () => Navigator.of(sheetCtx).pop(),
          child: Text(s.cancel),
        ),
      ),
    );
  }

  Future<void> _runExportAction(
    Future<String?> Function() save,
    AppLocalizations s,
  ) async {
    try {
      final path = await save();
      if (!mounted || path == null) return;
      setState(() {
        _statusIsError = false;
        _statusMessage = s.healthExportSaved;
      });
      _scheduleBannerDismiss();
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _statusIsError = true;
        _statusMessage = s.healthExportFailed;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final slice = context.select<WatchProvider, _HealthScreenSlice>(
      (p) => (
        connected: p.device.isConnected,
        dashboard: p.healthDashboard,
        isCached: p.isHealthCached,
        liveHeartRate: p.liveHeartRate,
        hasHealthObservation: p.hasHealthObservation,
        health: p.health,
        sleep: p.sleep,
      ),
    );
    final dashboard = slice.dashboard;
    final liveHr = slice.liveHeartRate;

    if (_syncing) {
      final genAdvanced =
          dashboard != null &&
          _statusBaselineGeneratedAtMs != null &&
          dashboard.generatedAtMs != _statusBaselineGeneratedAtMs;
      final syncCompletedAdvanced =
          liveHr.healthSyncCompletedAtMs != null &&
          liveHr.healthSyncCompletedAtMs != _baselineSyncCompletedAtMs;
      if (genAdvanced || syncCompletedAdvanced || !slice.connected) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted && _syncing) {
            _syncTimeoutTimer?.cancel();
            setState(() => _syncing = false);
          }
        });
      }
    }

    final effectiveSleep = slice.sleep ?? dashboard?.sleep;
    final sleepSegments =
        dashboard?.sleepSegments ?? const <SleepTimelineSegment>[];
    final s = Strings.of(context);
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    final actionChildren = <Widget>[
      if (slice.connected)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: () => _openHeartRateMonitor(autoStartLive: true),
          child: Icon(
            CupertinoIcons.heart_fill,
            size: 18,
            color: liveHr.monitorActive
                ? IosColors.systemGreen
                : IosColors.systemPink,
          ),
        ),
      if (slice.connected)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: _syncing ? null : () => _syncNow(s),
          child: _syncing
              ? const CupertinoActivityIndicator(radius: 9)
              : const Icon(
                  CupertinoIcons.arrow_2_circlepath,
                  size: 19,
                  color: IosColors.fitnessLime,
                ),
        ),
      if (dashboard != null)
        CupertinoButton(
          padding: const EdgeInsets.symmetric(horizontal: 6),
          minimumSize: const Size(34, 34),
          onPressed: () => _showExportSheet(dashboard, s),
          child: const Icon(
            CupertinoIcons.share,
            size: 19,
            color: IosColors.label,
          ),
        ),
    ];

    final trailingActions = actionChildren.isEmpty
        ? null
        : LiquidGlassActionPill(height: 36, actions: actionChildren);

    final isEmpty =
        dashboard == null &&
        !liveHr.hasReading &&
        !slice.hasHealthObservation &&
        effectiveSleep == null;
    final showStatusBanner =
        _statusMessage != null &&
        (_statusIsError ||
            dashboard == null ||
            _statusBaselineGeneratedAtMs == null ||
            dashboard.generatedAtMs == _statusBaselineGeneratedAtMs);

    final glowColor = _mode == 1
        ? IosColors.healthActivityGlow
        : const Color(0xFF1A2A0A);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: s.activityHealth,
        previousPageTitle: s.myWatch,
        trailing: trailingActions,
      ),
      child: AmbientTopGlow(
        glowColor: glowColor,
        height: 280,
        child: isEmpty
            ? SafeArea(
                child: HealthEmptyState(
                  connected: slice.connected,
                  syncing: _syncing,
                  onSync: () => _syncNow(s),
                  onOpenLiveHeartRate: slice.connected
                      ? () => _openHeartRateMonitor(autoStartLive: true)
                      : null,
                  statusMessage: _statusMessage,
                  statusIsError: _statusIsError,
                ),
              )
            : Align(
                alignment: Alignment.topCenter,
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 880),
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
                      if (slice.connected)
                        CupertinoSliverRefreshControl(
                          onRefresh: () => _syncNow(s),
                        ),
                      SliverList(
                        delegate: SliverChildListDelegate([
                          Padding(
                            padding: const EdgeInsets.fromLTRB(
                              CompanionSpacing.pageInset,
                              6,
                              CompanionSpacing.pageInset,
                              14,
                            ),
                            child: CupertinoSlidingSegmentedControl<int>(
                              groupValue: _mode,
                              backgroundColor: IosColors.glassFill,
                              thumbColor: IosColors.tertiarySystemBackground,
                              children: {
                                0: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 14,
                                    vertical: 6,
                                  ),
                                  child: Text(
                                    s.fitnessMode,
                                    style: TextStyle(
                                      color: _mode == 0
                                          ? IosColors.fitnessLime
                                          : IosColors.label,
                                      fontSize: 14,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ),
                                1: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 14,
                                    vertical: 6,
                                  ),
                                  child: Text(
                                    s.healthMode,
                                    style: TextStyle(
                                      color: _mode == 1
                                          ? IosColors.systemBlue
                                          : IosColors.label,
                                      fontSize: 14,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                ),
                              },
                              onValueChanged: (value) {
                                if (value != null) {
                                  setState(() => _mode = value);
                                }
                              },
                            ),
                          ),
                          if (showStatusBanner)
                            _StatusBanner(
                              message: _statusMessage!,
                              isError: _statusIsError,
                            ),
                          if (dashboard != null) ...[
                            _DashboardStatusHeader(
                              dashboard: dashboard,
                              connected: slice.connected,
                              isCached: slice.isCached,
                              liveHeartRate: liveHr,
                            ),
                            const SizedBox(height: 12),
                          ],
                          if (_mode == 1)
                            HealthCategoryBrowseView(
                              dashboard: dashboard,
                              liveHeartRate: liveHr,
                              connected: slice.connected,
                              sleep: effectiveSleep,
                              sleepSegments: sleepSegments,
                              onExportGpx: (w) => _runExportAction(
                                () => HealthExportService.saveWorkoutGpx(w),
                                s,
                              ),
                            )
                          else ...[
                            if (dashboard != null) ...[
                              if (dashboard.activity.hasAnyData) ...[
                                ActivityRingsCard(activity: dashboard.activity),
                                const SizedBox(height: 12),
                                FitnessBentoMetricRow(
                                  activity: dashboard.activity,
                                ),
                                const SizedBox(height: 14),
                                FitnessTrendsBentoCard(dashboard: dashboard),
                                const SizedBox(height: 16),
                              ],
                              if (dashboard.vitals.hasAnyData ||
                                  liveHr.hasReading) ...[
                                VitalsSectionCard(
                                  vitals: dashboard.vitals,
                                  liveHeartRate: liveHr,
                                  connected: slice.connected,
                                  onOpenHeartRate: () =>
                                      _openHeartRateMonitor(),
                                  onMeasureHeartRate: () =>
                                      _openHeartRateMonitor(
                                        autoStartLive: true,
                                      ),
                                ),
                                const SizedBox(height: 16),
                              ],
                              if (dashboard.ecgRecords.isNotEmpty) ...[
                                EcgSectionCard(
                                  recordings: dashboard.ecgRecords,
                                ),
                                const SizedBox(height: 16),
                              ],
                              if (dashboard.performance.hasAnyData) ...[
                                UltraPerformanceCard(
                                  performance: dashboard.performance,
                                ),
                                const SizedBox(height: 16),
                              ],
                            ] else if (liveHr.hasReading) ...[
                              VitalsSectionCard(
                                vitals: const VitalsDashboard(),
                                liveHeartRate: liveHr,
                                connected: slice.connected,
                                onOpenHeartRate: () => _openHeartRateMonitor(),
                                onMeasureHeartRate: () =>
                                    _openHeartRateMonitor(autoStartLive: true),
                              ),
                              const SizedBox(height: 16),
                            ] else if (slice.hasHealthObservation) ...[
                              LegacyMeasurementsCard(health: slice.health),
                              const SizedBox(height: 16),
                            ],
                            if (effectiveSleep != null) ...[
                              SleepHypnogramCard(
                                sleep: effectiveSleep,
                                segments: sleepSegments,
                              ),
                              const SizedBox(height: 16),
                            ],
                            if (dashboard != null &&
                                dashboard.workouts.isNotEmpty) ...[
                              WorkoutsSectionCard(
                                workouts: dashboard.workouts,
                                onExportGpx: (w) => _runExportAction(
                                  () => HealthExportService.saveWorkoutGpx(w),
                                  s,
                                ),
                              ),
                              const SizedBox(height: 16),
                            ],
                          ],
                          SizedBox(height: bottomClearance),
                        ]),
                      ),
                    ],
                  ),
                ),
              ),
      ),
    );
  }
}

class _StatusBanner extends StatelessWidget {
  final String message;
  final bool isError;

  const _StatusBanner({required this.message, required this.isError});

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

class _DashboardStatusHeader extends StatelessWidget {
  final HealthDashboard dashboard;
  final bool connected;
  final bool isCached;
  final LiveHeartRateState liveHeartRate;

  const _DashboardStatusHeader({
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

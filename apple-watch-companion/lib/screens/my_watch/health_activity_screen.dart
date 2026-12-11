import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../models/health_metrics.dart';
import '../../models/sleep_summary.dart';
import '../../providers/watch_provider.dart';
import '../../services/health_export_service.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/health/activity_rings_card.dart';
import '../../widgets/health/ecg_section_card.dart';
import '../../widgets/health/fitness_bento_widgets.dart';
import '../../widgets/health/health_dashboard_sections.dart';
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
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'health_sharing_screen.dart';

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
          CupertinoActionSheetAction(
            onPressed: () {
              Navigator.of(sheetCtx).pop();
              _runExportAction(
                () => HealthExportService.saveAppleHealthXml(
                  dashboard,
                  locale: s.localeName,
                ),
                s,
              );
            },
            child: Text(s.healthExportAppleXml),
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

    final hasSharing = context.select<WatchProvider, bool>(
      (p) =>
          p.healthSharing.connectAvailable ||
          p.healthSharing.historyStatus != null,
    );
    final trailingActions = (slice.connected || dashboard != null || hasSharing)
        ? HealthNavTrailingActions(
            connected: slice.connected,
            monitorActive: liveHr.monitorActive,
            syncing: _syncing,
            hasDashboard: dashboard != null,
            onOpenLiveHeartRate: () =>
                _openHeartRateMonitor(autoStartLive: true),
            onSync: () => _syncNow(s),
            settingsLabel: s.healthSharingSettings,
            onSettings: hasSharing
                ? () => Navigator.of(context).push(
                    CupertinoPageRoute(
                      builder: (_) => const HealthSharingScreen(),
                    ),
                  )
                : null,
            onExport: () {
              if (dashboard != null) {
                _showExportSheet(dashboard, s);
              }
            },
          )
        : null;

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
                          HealthModeSwitcher(
                            mode: _mode,
                            onModeChanged: (value) =>
                                setState(() => _mode = value),
                          ),
                          if (showStatusBanner)
                            HealthStatusBanner(
                              message: _statusMessage!,
                              isError: _statusIsError,
                            ),
                          if (dashboard != null) ...[
                            HealthDashboardStatusHeader(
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
                                sleepSevenDayTrend:
                                    dashboard?.sleepSevenDayTrend ?? const [],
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

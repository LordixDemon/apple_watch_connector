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
import '../../widgets/health/health_empty_state.dart';
import '../../widgets/health/health_primitives.dart';
import '../../widgets/health/legacy_measurements_card.dart';
import '../../widgets/health/sleep_hypnogram_card.dart';
import '../../widgets/health/ultra_performance_card.dart';
import '../../widgets/health/vitals_section_card.dart';
import '../../widgets/health/workouts_section_card.dart';

typedef _HealthScreenSlice = ({
  bool connected,
  HealthDashboard? dashboard,
  bool hasHealthObservation,
  HealthMetrics health,
  SleepSummary? sleep,
});

class HealthActivityScreen extends StatefulWidget {
  const HealthActivityScreen({super.key});

  @override
  State<HealthActivityScreen> createState() => _HealthActivityScreenState();
}

class _HealthActivityScreenState extends State<HealthActivityScreen> {
  bool _syncing = false;
  String? _statusMessage;
  bool _statusIsError = false;
  int? _statusBaselineGeneratedAtMs;

  Future<void> _syncNow(AppLocalizations s) async {
    if (_syncing) return;
    final provider = context.read<WatchProvider>();
    final baseline = provider.healthDashboard?.generatedAtMs;
    setState(() {
      _syncing = true;
      _statusMessage = null;
      _statusBaselineGeneratedAtMs = baseline;
    });
    final status = await provider.pullHealth();
    if (!mounted) return;
    final ok = status == 'QUEUED' || status == 'OK';
    setState(() {
      _syncing = false;
      _statusIsError = !ok;
      _statusMessage = ok ? s.healthSyncQueued : s.healthSyncUnavailable;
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
        hasHealthObservation: p.hasHealthObservation,
        health: p.health,
        sleep: p.sleep,
      ),
    );
    final dashboard = slice.dashboard;
    final effectiveSleep = slice.sleep ?? dashboard?.sleep;
    final sleepSegments =
        dashboard?.sleepSegments ?? const <SleepTimelineSegment>[];
    final s = Strings.of(context);

    final trailingActions = Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (slice.connected)
          CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(44, 44),
            onPressed: _syncing ? null : () => _syncNow(s),
            child: _syncing
                ? const CupertinoActivityIndicator(radius: 9)
                : const Icon(CupertinoIcons.arrow_2_circlepath, size: 20),
          ),
        if (dashboard != null)
          CupertinoButton(
            padding: const EdgeInsets.symmetric(horizontal: 6),
            minimumSize: const Size(44, 44),
            onPressed: () => _showExportSheet(dashboard, s),
            child: const Icon(CupertinoIcons.share, size: 20),
          ),
      ],
    );

    final isEmpty =
        dashboard == null &&
        !slice.hasHealthObservation &&
        effectiveSleep == null;
    final showStatusBanner =
        _statusMessage != null &&
        (_statusIsError ||
            dashboard == null ||
            _statusBaselineGeneratedAtMs == null ||
            dashboard.generatedAtMs == _statusBaselineGeneratedAtMs);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: CupertinoNavigationBar(
        backgroundColor: IosColors.barBackground,
        border: const Border(
          bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
        middle: Text(
          s.activityHealth,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
        previousPageTitle: s.myWatch,
        trailing: trailingActions,
      ),
      child: SafeArea(
        child: isEmpty
            ? HealthEmptyState(
                connected: slice.connected,
                syncing: _syncing,
                onSync: () => _syncNow(s),
                statusMessage: _statusMessage,
                statusIsError: _statusIsError,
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
                      if (slice.connected)
                        CupertinoSliverRefreshControl(
                          onRefresh: () => _syncNow(s),
                        ),
                      SliverList(
                        delegate: SliverChildListDelegate([
                          const SizedBox(height: 12),
                          if (showStatusBanner)
                            _StatusBanner(
                              message: _statusMessage!,
                              isError: _statusIsError,
                            ),
                          if (dashboard != null) ...[
                            _DashboardStatusHeader(dashboard: dashboard),
                            const SizedBox(height: 12),
                            if (dashboard.activity.hasAnyData) ...[
                              ActivityRingsCard(activity: dashboard.activity),
                              const SizedBox(height: 16),
                            ],
                            if (dashboard.vitals.hasAnyData) ...[
                              VitalsSectionCard(vitals: dashboard.vitals),
                              const SizedBox(height: 16),
                            ],
                            if (dashboard.ecgRecords.isNotEmpty) ...[
                              EcgSectionCard(recordings: dashboard.ecgRecords),
                              const SizedBox(height: 16),
                            ],
                            if (dashboard.performance.hasAnyData) ...[
                              UltraPerformanceCard(
                                performance: dashboard.performance,
                              ),
                              const SizedBox(height: 16),
                            ],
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
                          const SizedBox(height: 24),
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
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.14),
          borderRadius: BorderRadius.circular(12),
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

  const _DashboardStatusHeader({required this.dashboard});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final badgeColor = dashboard.live
        ? IosColors.systemGreen
        : IosColors.systemOrange;
    final totalSamples =
        dashboard.quantityCount +
        dashboard.categoryCount +
        dashboard.workoutCount;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 18),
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
            dashboard.live ? s.live : s.healthCached,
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

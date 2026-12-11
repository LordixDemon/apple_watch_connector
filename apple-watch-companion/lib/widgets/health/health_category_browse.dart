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

  int? _estimatedSleepEfficiency(SleepSummary? s) {
    if (s == null || s.asleepMinutes <= 0) return null;
    // Locally derived efficiency estimate (0..100) from observed duration vs 8h (480m)
    // and awake ratio — explicitly labeled as an estimate, distinct from Apple's native
    // HKDataTypeAppleSleepScore (type code 341).
    final durationRatio = (s.asleepMinutes / 480.0).clamp(0.0, 1.0);
    final total = s.asleepMinutes + s.awakeMinutes;
    final efficiency = total > 0 ? s.asleepMinutes / total : 1.0;
    final score = (durationRatio * 70 + efficiency * 30).round().clamp(1, 100);
    return score;
  }

  static bool _hasBodyMeasurements(VitalsDashboard? v) =>
      v != null &&
      (v.bodyMassKg != null ||
          v.heightM != null ||
          v.bmi != null ||
          v.bodyFatPct != null ||
          v.leanBodyMassKg != null ||
          v.waistCircumferenceM != null);

  static bool _hasMobility(PerformanceDashboard? p, VitalsDashboard? v) =>
      (p != null &&
          (p.walkingSpeedMps != null ||
              p.walkingStepLengthM != null ||
              p.walkingDoubleSupportPct != null ||
              p.walkingAsymmetryPct != null ||
              p.walkingSteadinessPct != null ||
              p.sixMinuteWalkDistanceM != null ||
              p.stairAscentSpeedMps != null ||
              p.stairDescentSpeedMps != null)) ||
      (v != null && v.walkingSteadinessEvents30d > 0);

  static bool _hasHearing(VitalsDashboard? v) =>
      v != null &&
      (v.environmentalAudioDb != null ||
          v.headphoneAudioDb != null ||
          v.environmentalSoundReductionDb != null ||
          v.audioExposureEvents7d > 0 ||
          v.headphoneAudioExposureEvents7d > 0);

  static bool _hasCycleOrSymptoms(WellnessDashboard? w, VitalsDashboard? v) =>
      (w != null && (w.hasCycleData || w.recentSymptoms7d.isNotEmpty)) ||
      (v?.basalBodyTemperatureC != null);

  static bool _hasMindfulnessOrHygiene(
    ActivityDashboard? a,
    WellnessDashboard? w,
  ) =>
      (a != null &&
          (a.mindfulMinutes != null || a.timeInDaylightMinutes != null)) ||
      (w != null && w.hasHygieneData);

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
    final perf = dashboard?.performance;
    final wellness = dashboard?.wellness;
    final sleepTrend =
        dashboard?.sleepSevenDayTrend ?? const <DailySleepPoint>[];
    final sleepEfficiency = _estimatedSleepEfficiency(sleep);
    final hrBpm = _effectiveHeartRateBpm(vitals);
    final hrLiveActive = connected && (liveHeartRate?.monitorActive ?? false);

    final categoryTiles = <Widget>[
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
                  liveDash?.ecgRecords ?? dashboard?.ecgRecords ?? const [];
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
              final curTrend = liveDash?.sleepSevenDayTrend ?? sleepTrend;
              return [
                SleepHypnogramCard(
                  sleep: curSleep,
                  segments: curSegs,
                  sleepSevenDayTrend: curTrend,
                ),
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
      if (_hasBodyMeasurements(vitals))
        IosListTile(
          leading: const Icon(
            CupertinoIcons.person_crop_circle_fill,
            color: IosColors.systemPurple,
            size: 24,
          ),
          title: s.bodyMeasurementsCategory,
          onTap: () => _openReactiveCategory(
            context,
            title: s.bodyMeasurementsCategory,
            glowColor: IosColors.healthSleepGlow,
            tintColor: IosColors.systemPurple,
            builder: (ctx, liveDash, _, _, _) => [
              _BodyMeasurementsDetailCard(
                vitals: liveDash?.vitals ?? vitals ?? const VitalsDashboard(),
              ),
            ],
          ),
        ),
      if (_hasMobility(perf, vitals))
        IosListTile(
          leading: const Icon(
            CupertinoIcons.person_fill,
            color: IosColors.systemTeal,
            size: 24,
          ),
          title: s.mobilityCategory,
          onTap: () => _openReactiveCategory(
            context,
            title: s.mobilityCategory,
            glowColor: IosColors.healthHearingGlow,
            tintColor: IosColors.systemTeal,
            builder: (ctx, liveDash, _, _, _) => [
              _MobilityDetailCard(
                performance:
                    liveDash?.performance ??
                    perf ??
                    const PerformanceDashboard(),
                vitals: liveDash?.vitals ?? vitals ?? const VitalsDashboard(),
              ),
            ],
          ),
        ),
      if (_hasHearing(vitals))
        IosListTile(
          leading: const Icon(
            CupertinoIcons.ear,
            color: IosColors.systemBlue,
            size: 24,
          ),
          title: s.hearingCategory,
          onTap: () => _openReactiveCategory(
            context,
            title: s.hearingCategory,
            glowColor: IosColors.healthHearingGlow,
            tintColor: IosColors.systemBlue,
            builder: (ctx, liveDash, _, _, _) => [
              _HearingDetailCard(
                vitals: liveDash?.vitals ?? vitals ?? const VitalsDashboard(),
              ),
            ],
          ),
        ),
      if (_hasCycleOrSymptoms(wellness, vitals))
        IosListTile(
          leading: const Icon(
            CupertinoIcons.heart_circle_fill,
            color: IosColors.systemPink,
            size: 24,
          ),
          title: s.cycleSymptomsCategory,
          onTap: () => _openReactiveCategory(
            context,
            title: s.cycleSymptomsCategory,
            glowColor: IosColors.healthHeartGlow,
            tintColor: IosColors.systemPink,
            builder: (ctx, liveDash, _, _, _) => [
              _CycleSymptomsDetailCard(
                wellness:
                    liveDash?.wellness ?? wellness ?? const WellnessDashboard(),
                vitals: liveDash?.vitals ?? vitals ?? const VitalsDashboard(),
              ),
            ],
          ),
        ),
      if (_hasMindfulnessOrHygiene(act, wellness))
        IosListTile(
          leading: const Icon(
            CupertinoIcons.sparkles,
            color: IosColors.systemTeal,
            size: 24,
          ),
          title: s.mindfulnessHygieneCategory,
          onTap: () => _openReactiveCategory(
            context,
            title: s.mindfulnessHygieneCategory,
            glowColor: IosColors.healthHearingGlow,
            tintColor: IosColors.systemTeal,
            builder: (ctx, liveDash, _, _, _) => [
              _MindfulnessHygieneDetailCard(
                activity:
                    liveDash?.activity ?? act ?? const ActivityDashboard(),
                wellness:
                    liveDash?.wellness ?? wellness ?? const WellnessDashboard(),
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
      if (perf != null && perf.hasAnyData)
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
                performance: liveDash?.performance ?? perf,
              ),
            ],
          ),
        ),
    ];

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
            title: sleepEfficiency != null
                ? s.sleepScoreLabel
                : s.sleepCategory,
            value: sleepEfficiency != null
                ? '$sleepEfficiency / 100'
                : u.formatDurationSeconds(sleep!.asleepMinutes * 60.0),
            onTap: () => _openReactiveCategory(
              context,
              title: s.sleepCategory,
              glowColor: IosColors.healthSleepGlow,
              tintColor: IosColors.systemIndigo,
              builder: (_, liveDash, _, liveSleep, _) {
                final curSleep = liveSleep ?? liveDash?.sleep ?? sleep!;
                final curSegs = liveDash?.sleepSegments ?? sleepSegments;
                final curTrend = liveDash?.sleepSevenDayTrend ?? sleepTrend;
                return [
                  SleepHypnogramCard(
                    sleep: curSleep,
                    segments: curSegs,
                    sleepSevenDayTrend: curTrend,
                  ),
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
        if (categoryTiles.isEmpty)
          HealthSectionCard(
            child: Text(
              s.healthNoObservedCategories,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 13.5,
              ),
            ),
          )
        else
          IosListSection(children: categoryTiles),
      ],
    );
  }
}

class _BodyMeasurementsDetailCard extends StatelessWidget {
  final VitalsDashboard vitals;

  const _BodyMeasurementsDetailCard({required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (vitals.bodyMassKg case final weight?)
        HealthMetricTile(
          icon: CupertinoIcons.person_crop_circle,
          color: IosColors.systemPurple,
          label: s.healthBodyMass,
          value: HealthFormat.compactNumber(weight.value),
          unit: u.kg,
        ),
      if (vitals.heightM case final height?)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_up_down,
          color: IosColors.systemPurple,
          label: s.healthHeight,
          value: (height.value * 100.0).round().toString(),
          unit: u.cm,
        ),
      if (vitals.bmi case final bmi?)
        HealthMetricTile(
          icon: CupertinoIcons.chart_bar_fill,
          color: IosColors.systemPurple,
          label: s.healthBmi,
          value: HealthFormat.compactNumber(bmi.value),
        ),
      if (vitals.bodyFatPct case final fat?)
        HealthMetricTile(
          icon: CupertinoIcons.chart_pie_fill,
          color: IosColors.systemPurple,
          label: s.healthBodyFat,
          value: HealthFormat.compactNumber(fat.value),
          unit: '%',
        ),
      if (vitals.leanBodyMassKg case final lean?)
        HealthMetricTile(
          icon: CupertinoIcons.person_fill,
          color: IosColors.systemPurple,
          label: s.healthLeanBodyMass,
          value: HealthFormat.compactNumber(lean.value),
          unit: u.kg,
        ),
      if (vitals.waistCircumferenceM case final waist?)
        HealthMetricTile(
          icon: CupertinoIcons.resize_h,
          color: IosColors.systemPurple,
          label: s.healthWaistCircumference,
          value: HealthFormat.compactNumber(waist.value * 100.0),
          unit: u.cm,
        ),
    ];
    if (tiles.isEmpty) return const SizedBox.shrink();
    return HealthSectionCard(child: HealthMetricGrid(children: tiles));
  }
}

class _MobilityDetailCard extends StatelessWidget {
  final PerformanceDashboard performance;
  final VitalsDashboard vitals;

  const _MobilityDetailCard({required this.performance, required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final p = performance;
    final tiles = <Widget>[
      if (p.walkingSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.person_fill,
          color: IosColors.systemTeal,
          label: s.healthWalkingSpeed,
          value: HealthFormat.compactNumber(p.walkingSpeedMps!.value * 3.6),
          unit: u.kmh,
        ),
      if (p.walkingStepLengthM != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_left_right,
          color: IosColors.systemIndigo,
          label: s.healthStepLength,
          value: HealthFormat.compactNumber(
            p.walkingStepLengthM!.value * 100.0,
            decimals: 0,
          ),
          unit: u.cm,
        ),
      if (p.walkingDoubleSupportPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.equal_circle_fill,
          color: IosColors.systemPurple,
          label: s.healthDoubleSupport,
          value: HealthFormat.compactNumber(p.walkingDoubleSupportPct!.value),
          unit: '%',
        ),
      if (p.walkingAsymmetryPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.slider_horizontal_3,
          color: IosColors.systemPurple,
          label: s.healthWalkingAsymmetry,
          value: HealthFormat.compactNumber(p.walkingAsymmetryPct!.value),
          unit: '%',
        ),
      if (p.walkingSteadinessPct != null)
        HealthMetricTile(
          icon: CupertinoIcons.checkmark_shield_fill,
          color: IosColors.systemGreen,
          label: s.healthWalkingSteadiness,
          value: HealthFormat.compactNumber(
            p.walkingSteadinessPct!.value,
            decimals: 0,
          ),
          unit: '%',
        ),
      if (p.sixMinuteWalkDistanceM != null)
        HealthMetricTile(
          icon: CupertinoIcons.flag_fill,
          color: IosColors.systemBlue,
          label: s.healthSixMinWalk,
          value: HealthFormat.compactNumber(
            p.sixMinuteWalkDistanceM!.value,
            decimals: 0,
          ),
          unit: u.meter,
        ),
      if (p.stairAscentSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_up_right,
          color: IosColors.systemGreen,
          label: s.healthStairAscent,
          value: HealthFormat.compactNumber(
            p.stairAscentSpeedMps!.value,
            decimals: 2,
          ),
          unit: u.mps,
        ),
      if (p.stairDescentSpeedMps != null)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_down_right,
          color: IosColors.systemTeal,
          label: s.healthStairDescent,
          value: HealthFormat.compactNumber(
            p.stairDescentSpeedMps!.value,
            decimals: 2,
          ),
          unit: u.mps,
        ),
    ];
    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (tiles.isNotEmpty) HealthMetricGrid(children: tiles),
          if (vitals.walkingSteadinessEvents30d > 0) ...[
            if (tiles.isNotEmpty) const SizedBox(height: 12),
            Text(
              s.healthAlertWalkingSteadiness(vitals.walkingSteadinessEvents30d),
              style: const TextStyle(
                color: IosColors.systemOrange,
                fontSize: 13,
                fontWeight: FontWeight.w600,
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _HearingDetailCard extends StatelessWidget {
  final VitalsDashboard vitals;

  const _HearingDetailCard({required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (vitals.environmentalAudioDb case final env?)
        HealthMetricTile(
          icon: CupertinoIcons.ear,
          color: IosColors.systemYellow,
          label: s.healthAudioExposure,
          value: env.value.round().toString(),
          unit: u.db,
        ),
      if (vitals.headphoneAudioDb case final hp?)
        HealthMetricTile(
          icon: CupertinoIcons.headphones,
          color: IosColors.systemBlue,
          label: s.healthHeadphoneAudio,
          value: hp.value.round().toString(),
          unit: u.db,
        ),
      if (vitals.environmentalSoundReductionDb case final sr?)
        HealthMetricTile(
          icon: CupertinoIcons.speaker_slash_fill,
          color: IosColors.systemTeal,
          label: s.healthSoundReduction,
          value: sr.value.round().toString(),
          unit: u.db,
        ),
    ];
    final alertParts = <String>[
      if (vitals.audioExposureEvents7d > 0)
        s.healthAlertAudioExposure(vitals.audioExposureEvents7d),
      if (vitals.headphoneAudioExposureEvents7d > 0)
        s.healthAlertHeadphoneAudio(vitals.headphoneAudioExposureEvents7d),
    ];
    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (tiles.isNotEmpty) HealthMetricGrid(children: tiles),
          if (alertParts.isNotEmpty) ...[
            if (tiles.isNotEmpty) const SizedBox(height: 12),
            Text(
              alertParts.join(' · '),
              style: const TextStyle(
                color: IosColors.systemOrange,
                fontSize: 13,
                fontWeight: FontWeight.w600,
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _CycleSymptomsDetailCard extends StatelessWidget {
  final WellnessDashboard wellness;
  final VitalsDashboard vitals;

  const _CycleSymptomsDetailCard({
    required this.wellness,
    required this.vitals,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (wellness.menstrualFlowLatest case final flow?)
        HealthMetricTile(
          icon: CupertinoIcons.drop_fill,
          color: IosColors.systemPink,
          label: s.healthMenstrualFlow,
          value: u.localizeMenstrualFlow(flow.value),
          detail: HealthFormat.dateTime(flow.timestampMs),
        ),
      if (vitals.basalBodyTemperatureC case final bbt?)
        HealthMetricTile(
          icon: CupertinoIcons.thermometer,
          color: IosColors.systemRed,
          label: s.healthBasalBodyTemp,
          value: bbt.value.toStringAsFixed(2),
          unit: '°C',
        ),
      if (wellness.ovulationTestLatest case final ov?)
        HealthMetricTile(
          icon: CupertinoIcons.checkmark_circle_fill,
          color: IosColors.systemPurple,
          label: s.healthOvulationTest,
          value: u.localizeOvulationTest(ov.value),
          detail: HealthFormat.dateTime(ov.timestampMs),
        ),
      if (wellness.cervicalMucusLatest case final cm?)
        HealthMetricTile(
          icon: CupertinoIcons.circle_grid_hex_fill,
          color: IosColors.systemTeal,
          label: s.healthCervicalMucus,
          value: u.localizeCervicalMucus(cm.value),
          detail: HealthFormat.dateTime(cm.timestampMs),
        ),
      if (wellness.intermenstrualBleedingEvents30d > 0)
        HealthMetricTile(
          icon: CupertinoIcons.exclamationmark_circle_fill,
          color: IosColors.systemOrange,
          label: s.healthIntermenstrualBleeding,
          value: '${wellness.intermenstrualBleedingEvents30d}',
        ),
    ];
    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (tiles.isNotEmpty) HealthMetricGrid(children: tiles),
          if (wellness.recentSymptoms7d.isNotEmpty) ...[
            if (tiles.isNotEmpty) const SizedBox(height: 16),
            HealthSectionTitle(s.healthRecentSymptoms),
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                for (final entry in wellness.recentSymptoms7d.entries)
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 6,
                    ),
                    decoration: BoxDecoration(
                      color: IosColors.systemPink.withValues(alpha: 0.14),
                      borderRadius: BorderRadius.circular(999),
                      border: Border.all(
                        color: IosColors.systemPink.withValues(alpha: 0.4),
                      ),
                    ),
                    child: Text(
                      '${u.localizeSymptomKey(entry.key)} ×${entry.value}',
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
              ],
            ),
          ],
        ],
      ),
    );
  }
}

class _MindfulnessHygieneDetailCard extends StatelessWidget {
  final ActivityDashboard activity;
  final WellnessDashboard wellness;

  const _MindfulnessHygieneDetailCard({
    required this.activity,
    required this.wellness,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (activity.mindfulMinutes != null)
        HealthMetricTile(
          icon: CupertinoIcons.sparkles,
          color: IosColors.systemTeal,
          label: s.healthMindful,
          value: activity.mindfulMinutes!.round().toString(),
          unit: u.min,
        ),
      if (activity.timeInDaylightMinutes != null)
        HealthMetricTile(
          icon: CupertinoIcons.sun_max_fill,
          color: IosColors.systemOrange,
          label: s.healthDaylight,
          value: activity.timeInDaylightMinutes!.round().toString(),
          unit: u.min,
        ),
      if (wellness.handwashingEventsToday > 0)
        HealthMetricTile(
          icon: CupertinoIcons.hand_raised_fill,
          color: IosColors.systemBlue,
          label: s.healthHandwashing,
          value: '${wellness.handwashingEventsToday}',
          detail: wellness.handwashingAvgDurationSec != null
              ? '${u.avgLabel} ${wellness.handwashingAvgDurationSec!.round()} ${u.sec}'
              : null,
        ),
      if (wellness.toothbrushingEventsToday > 0)
        HealthMetricTile(
          icon: CupertinoIcons.smiley_fill,
          color: IosColors.systemGreen,
          label: s.healthToothbrushing,
          value: '${wellness.toothbrushingEventsToday}',
        ),
    ];
    if (tiles.isEmpty) return const SizedBox.shrink();
    return HealthSectionCard(child: HealthMetricGrid(children: tiles));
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

import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/health_dashboard.dart';
import '../../../theme/ios_colors.dart';
import '../health_primitives.dart';

/// Heart-category vitals metrics summary grid (Resting HR, Walking HR,
/// Recovery, HRV, VO2 Max) plus compact 7-day cardiac alert banner.
class HeartMetricsSummaryCard extends StatelessWidget {
  final VitalsDashboard vitals;

  const HeartMetricsSummaryCard({super.key, required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final tiles = <Widget>[
      if (vitals.restingHeartRateBpm case final rhr?)
        HealthMetricTile(
          icon: CupertinoIcons.heart,
          color: IosColors.systemPink,
          label: s.healthRestingHr,
          value: rhr.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(rhr.timestampMs),
        ),
      if (vitals.walkingHeartRateAvgBpm case final whr?)
        HealthMetricTile(
          icon: CupertinoIcons.person_fill,
          color: IosColors.systemRed,
          label: s.healthWalkingHr,
          value: whr.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(whr.timestampMs),
        ),
      if (vitals.heartRateRecoveryBpm case final rec?)
        HealthMetricTile(
          icon: CupertinoIcons.arrow_down_circle_fill,
          color: IosColors.systemGreen,
          label: s.healthHrRecovery,
          value: rec.value.round().toString(),
          unit: s.bpm,
          detail: HealthFormat.clock(rec.timestampMs),
        ),
      if (vitals.hrvSdnnMs case final hrv?)
        HealthMetricTile(
          icon: CupertinoIcons.waveform_path_ecg,
          color: IosColors.systemTeal,
          label: s.healthHrv,
          value: hrv.value.round().toString(),
          unit: u.ms,
          detail: HealthFormat.clock(hrv.timestampMs),
        ),
      if (vitals.vo2Max case final vo2?)
        HealthMetricTile(
          icon: CupertinoIcons.gauge,
          color: IosColors.activityGreen,
          label: s.healthVo2Max,
          value: HealthFormat.compactNumber(vo2.value),
          unit: 'VO2',
          detail: HealthFormat.clock(vo2.timestampMs),
        ),
    ];

    if (tiles.isEmpty && !vitals.hasAlerts) return const SizedBox.shrink();

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(s.heartCategory.toUpperCase()),
          if (tiles.isNotEmpty) ...[
            const SizedBox(height: 12),
            HealthMetricGrid(minTileWidth: 110, children: tiles),
          ],
          if (vitals.hasAlerts) ...[
            const SizedBox(height: 12),
            HeartAlertsCompactBanner(vitals: vitals),
          ],
        ],
      ),
    );
  }
}

/// Compact 7-day high/low heart rate and irregular rhythm alerts banner.
class HeartAlertsCompactBanner extends StatelessWidget {
  final VitalsDashboard vitals;

  const HeartAlertsCompactBanner({super.key, required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final parts = <String>[
      if (vitals.highHeartRateEvents7d > 0)
        s.healthAlertHighHr(vitals.highHeartRateEvents7d),
      if (vitals.lowHeartRateEvents7d > 0)
        s.healthAlertLowHr(vitals.lowHeartRateEvents7d),
      if (vitals.irregularRhythmEvents7d > 0)
        s.healthAlertIrregularRhythm(vitals.irregularRhythmEvents7d),
    ];
    if (parts.isEmpty) return const SizedBox.shrink();
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: IosColors.systemOrange.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(
          color: IosColors.systemOrange.withValues(alpha: 0.45),
        ),
      ),
      child: Row(
        children: [
          const Icon(
            CupertinoIcons.exclamationmark_triangle_fill,
            color: IosColors.systemOrange,
            size: 18,
          ),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              parts.join(' · '),
              style: const TextStyle(color: IosColors.label, fontSize: 12.5),
            ),
          ),
        ],
      ),
    );
  }
}

/// Chronological list of the 12 most recent heart rate samples with zone tags.
class RecentHeartReadingsCard extends StatelessWidget {
  final List<TimedMetricPoint> points;
  final bool latestIsLive;

  const RecentHeartReadingsCard({
    super.key,
    required this.points,
    required this.latestIsLive,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final recent = points.reversed.take(12).toList(growable: false);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          HealthSectionTitle(u.recentReadingsTitle),
          const SizedBox(height: 10),
          for (var i = 0; i < recent.length; i++) ...[
            if (i > 0)
              Container(
                height: 0.5,
                margin: const EdgeInsets.symmetric(vertical: 8),
                color: IosColors.separator.withValues(alpha: 0.5),
              ),
            RecentReadingRow(
              point: recent[i],
              isLiveTop: i == 0 && latestIsLive,
            ),
          ],
        ],
      ),
    );
  }
}

/// Single reading row in [RecentHeartReadingsCard].
class RecentReadingRow extends StatelessWidget {
  final TimedMetricPoint point;
  final bool isLiveTop;

  const RecentReadingRow({
    super.key,
    required this.point,
    required this.isLiveTop,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final zone = u.heartRateZone(point.value);

    return Row(
      children: [
        Container(
          width: 8,
          height: 8,
          decoration: BoxDecoration(
            color: isLiveTop ? IosColors.systemGreen : zone.color,
            shape: BoxShape.circle,
          ),
        ),
        const SizedBox(width: 10),
        Text(
          '${point.value.round()}',
          style: const TextStyle(
            color: IosColors.label,
            fontSize: 17,
            fontWeight: FontWeight.w800,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
        const SizedBox(width: 4),
        Text(
          s.bpm,
          style: const TextStyle(
            color: IosColors.systemPink,
            fontSize: 12,
            fontWeight: FontWeight.w700,
          ),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            zone.label,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
              color: zone.color,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
        Text(
          HealthFormat.clock(point.timestampMs),
          style: const TextStyle(
            color: IosColors.secondaryLabel,
            fontSize: 12.5,
            fontFeatures: [FontFeature.tabularFigures()],
          ),
        ),
      ],
    );
  }
}

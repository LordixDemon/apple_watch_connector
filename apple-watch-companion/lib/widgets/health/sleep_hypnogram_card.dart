import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../models/sleep_summary.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Sleep Stages card with Apple-Health-style 4-lane Hypnogram timeline painter,
/// stage duration breakdown, In Bed union, and explicit coverage/overlap diagnostics.
class SleepHypnogramCard extends StatelessWidget {
  final SleepSummary sleep;
  final List<SleepTimelineSegment> segments;

  const SleepHypnogramCard({
    super.key,
    required this.sleep,
    this.segments = const [],
  });

  static String formatMinutes(int minutes, {String? locale}) =>
      HealthFormat.formatMinutes(minutes, locale: locale);

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    String fmt(int m) => formatMinutes(m, locale: s.localeName);
    final totalStageMinutes =
        sleep.deepMinutes +
        sleep.coreMinutes +
        sleep.remMinutes +
        sleep.awakeMinutes +
        sleep.unspecifiedMinutes;
    final denominator = totalStageMinutes > 0 ? totalStageMinutes : 1;

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          SizedBox(
            width: double.infinity,
            child: Wrap(
              alignment: WrapAlignment.spaceBetween,
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              runSpacing: 4,
              children: [
                HealthSectionTitle(s.sleepStages),
                Text(
                  '${s.sleepAsleep}: ${fmt(sleep.asleepMinutes)}',
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 13,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ],
            ),
          ),
          if (segments.isNotEmpty &&
              sleep.sessionEndMs > sleep.sessionStartMs) ...[
            const SizedBox(height: 14),
            Container(
              padding: const EdgeInsets.fromLTRB(10, 10, 10, 8),
              decoration: BoxDecoration(
                color: HealthColors.metricTileBackground,
                borderRadius: BorderRadius.circular(12),
              ),
              child: Column(
                children: [
                  SizedBox(
                    height: 92,
                    width: double.infinity,
                    child: Row(
                      children: [
                        SizedBox(
                          width: 44,
                          child: Column(
                            mainAxisAlignment: MainAxisAlignment.spaceAround,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                s.sleepAwake,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.systemOrange,
                                  fontSize: 9,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              Text(
                                s.sleepRem,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.systemTeal,
                                  fontSize: 9,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              Text(
                                s.sleepCore,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.systemBlue,
                                  fontSize: 9,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              Text(
                                s.sleepDeep,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.systemIndigo,
                                  fontSize: 9,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ],
                          ),
                        ),
                        const SizedBox(width: 6),
                        Expanded(
                          child: CustomPaint(
                            painter: _SleepHypnogramPainter(
                              sessionStartMs: sleep.sessionStartMs,
                              sessionEndMs: sleep.sessionEndMs,
                              segments: segments,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 6),
                  Row(
                    mainAxisAlignment: MainAxisAlignment.spaceBetween,
                    children: [
                      Text(
                        HealthFormat.clock(sleep.sessionStartMs),
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 10,
                        ),
                      ),
                      Text(
                        HealthFormat.clock(sleep.sessionEndMs),
                        style: const TextStyle(
                          color: IosColors.secondaryLabel,
                          fontSize: 10,
                        ),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ],
          const SizedBox(height: 14),
          HealthProgressBar(
            title: s.sleepDeep,
            valueText: fmt(sleep.deepMinutes),
            progress: HealthFormat.safeProgress(sleep.deepMinutes, denominator),
            color: IosColors.systemIndigo,
          ),
          const SizedBox(height: 10),
          HealthProgressBar(
            title: s.sleepCore,
            valueText: fmt(sleep.coreMinutes),
            progress: HealthFormat.safeProgress(sleep.coreMinutes, denominator),
            color: IosColors.systemBlue,
          ),
          const SizedBox(height: 10),
          HealthProgressBar(
            title: s.sleepRem,
            valueText: fmt(sleep.remMinutes),
            progress: HealthFormat.safeProgress(sleep.remMinutes, denominator),
            color: IosColors.systemTeal,
          ),
          const SizedBox(height: 10),
          HealthProgressBar(
            title: s.sleepAwake,
            valueText: fmt(sleep.awakeMinutes),
            progress: HealthFormat.safeProgress(
              sleep.awakeMinutes,
              denominator,
            ),
            color: IosColors.systemOrange,
          ),
          if (sleep.unspecifiedMinutes > 0) ...[
            const SizedBox(height: 10),
            HealthProgressBar(
              title: s.sleepUnspecified,
              valueText: fmt(sleep.unspecifiedMinutes),
              progress: HealthFormat.safeProgress(
                sleep.unspecifiedMinutes,
                denominator,
              ),
              color: IosColors.systemPurple,
            ),
          ],
          if (sleep.inBedMinutes case final inBed?) ...[
            const SizedBox(height: 12),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Expanded(
                  child: Text(
                    s.sleepInBed,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 13,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                const SizedBox(width: 8),
                Text(
                  fmt(inBed),
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 13,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ],
            ),
          ],
          if (sleep.uncoveredMinutes > 0) ...[
            const SizedBox(height: 10),
            Text(
              s.sleepCoverageGapNote(sleep.uncoveredMinutes),
              style: const TextStyle(
                color: IosColors.systemOrange,
                fontSize: 12,
              ),
            ),
          ],
          if (sleep.overlapMinutes > 0) ...[
            const SizedBox(height: 4),
            Text(
              s.sleepOverlapNote(sleep.overlapMinutes),
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _SleepHypnogramPainter extends CustomPainter {
  final int sessionStartMs;
  final int sessionEndMs;
  final List<SleepTimelineSegment> segments;

  final Paint _guidePaint = Paint()
    ..color = IosColors.separator.withValues(alpha: 0.3)
    ..strokeWidth = 0.7;
  final Paint _connectorPaint = Paint()
    ..color = IosColors.separator.withValues(alpha: 0.55)
    ..strokeWidth = 1.2;
  final Paint _segmentPaint = Paint();

  _SleepHypnogramPainter({
    required this.sessionStartMs,
    required this.sessionEndMs,
    required this.segments,
  });

  // Lane index top-to-bottom: 0=Awake, 1=REM, 2=Core/Unspecified, 3=Deep
  static int _laneFor(int stageCode) => switch (stageCode) {
    2 => 0,
    5 => 1,
    3 || 1 => 2,
    4 => 3,
    _ => 2,
  };

  static Color _colorFor(int stageCode) => switch (stageCode) {
    2 => IosColors.systemOrange,
    5 => IosColors.systemTeal,
    3 => IosColors.systemBlue,
    4 => IosColors.systemIndigo,
    1 => IosColors.systemPurple,
    _ => IosColors.systemBlue,
  };

  @override
  void paint(Canvas canvas, Size size) {
    final spanMs = math.max(1, sessionEndMs - sessionStartMs);
    const lanes = 4;
    final laneH = size.height / lanes;
    final barH = laneH * 0.62;

    for (var i = 1; i < lanes; i++) {
      final y = laneH * i;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), _guidePaint);
    }

    double? prevRightX;
    double? prevCenterY;
    int? prevEndMs;

    for (final seg in segments) {
      final x1 =
          ((seg.startMs - sessionStartMs) / spanMs).clamp(0.0, 1.0) *
          size.width;
      final x2 =
          ((seg.endMs - sessionStartMs) / spanMs).clamp(0.0, 1.0) * size.width;
      final width = math.max(2.0, x2 - x1);
      final lane = _laneFor(seg.stageCode);
      final top = lane * laneH + (laneH - barH) / 2;
      final centerY = top + barH / 2;

      if (prevRightX != null &&
          prevCenterY != null &&
          prevEndMs != null &&
          (seg.startMs - prevEndMs).abs() <= 90000) {
        canvas.drawLine(
          Offset(prevRightX, prevCenterY),
          Offset(x1, centerY),
          _connectorPaint,
        );
      }

      final rrect = RRect.fromRectAndRadius(
        Rect.fromLTWH(x1, top, width, barH),
        const Radius.circular(3.5),
      );
      _segmentPaint.color = _colorFor(seg.stageCode);
      canvas.drawRRect(rrect, _segmentPaint);

      prevRightX = x1 + width;
      prevCenterY = centerY;
      prevEndMs = seg.endMs;
    }
  }

  @override
  bool shouldRepaint(covariant _SleepHypnogramPainter oldDelegate) =>
      oldDelegate.sessionStartMs != sessionStartMs ||
      oldDelegate.sessionEndMs != sessionEndMs ||
      oldDelegate.segments != segments;
}

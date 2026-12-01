import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Heart Rate hero tile with intraday sparkline chart and daily min/max/avg range.
class HeartRateHeroCard extends StatelessWidget {
  final VitalsDashboard vitals;

  const HeartRateHeroCard({super.key, required this.vitals});

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final latest = vitals.heartRate;
    final hasRange =
        vitals.heartRateTodayMin != null &&
        vitals.heartRateTodayMax != null &&
        vitals.heartRateTodayAvg != null;

    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                CupertinoIcons.heart_fill,
                color: IosColors.systemRed,
                size: 18,
              ),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  s.heartRate,
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 14,
                    fontWeight: FontWeight.w700,
                  ),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              if (latest != null) ...[
                const SizedBox(width: 8),
                Text(
                  HealthFormat.clock(latest.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                  ),
                ),
              ],
            ],
          ),
          if (latest != null) ...[
            const SizedBox(height: 8),
            Row(
              crossAxisAlignment: CrossAxisAlignment.baseline,
              textBaseline: TextBaseline.alphabetic,
              children: [
                Text(
                  latest.value.round().toString(),
                  style: const TextStyle(
                    color: IosColors.label,
                    fontSize: 34,
                    fontWeight: FontWeight.w800,
                  ),
                ),
                const SizedBox(width: 6),
                Text(
                  s.bpm,
                  style: const TextStyle(
                    color: IosColors.systemRed,
                    fontSize: 14,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ],
            ),
          ],
          if (hasRange) ...[
            const SizedBox(height: 2),
            Text(
              s.healthTodayRange(
                vitals.heartRateTodayMin!.round().toString(),
                vitals.heartRateTodayMax!.round().toString(),
                vitals.heartRateTodayAvg!.round().toString(),
              ),
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
            ),
          ],
          if (vitals.heartRateSeries.isNotEmpty) ...[
            const SizedBox(height: 12),
            SizedBox(
              height: 112,
              width: double.infinity,
              child: CustomPaint(
                painter: _HeartRateChartPainter(points: vitals.heartRateSeries),
              ),
            ),
            const SizedBox(height: 4),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Text(
                  HealthFormat.clock(vitals.heartRateSeries.first.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10,
                  ),
                ),
                if (vitals.heartRateSeries.length > 1)
                  Text(
                    HealthFormat.clock(vitals.heartRateSeries.last.timestampMs),
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 10,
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

class _HeartRateChartPainter extends CustomPainter {
  final List<TimedMetricPoint> points;

  const _HeartRateChartPainter({required this.points});

  @override
  void paint(Canvas canvas, Size size) {
    if (points.isEmpty || size.width <= 10 || size.height <= 10) return;

    double minV = double.infinity;
    double maxV = double.negativeInfinity;
    for (final p in points) {
      if (p.value < minV) minV = p.value;
      if (p.value > maxV) maxV = p.value;
    }
    final pad = math.max(5.0, (maxV - minV) * 0.15);
    final yMin = math.max(30.0, (minV - pad).floorToDouble());
    final yMax = math.max(yMin + 10.0, (maxV + pad).ceilToDouble());

    final minTs = points.first.timestampMs;
    final maxTs = points.last.timestampMs;
    final tsSpan = math.max(1, maxTs - minTs);

    const topPad = 8.0;
    const bottomPad = 8.0;
    final plotH = size.height - topPad - bottomPad;
    final plotW = size.width - 34.0;
    if (plotW <= 4 || plotH <= 4) return;

    final gridPaint = Paint()
      ..color = IosColors.separator.withValues(alpha: 0.4)
      ..strokeWidth = 0.8;

    for (final frac in const [0.0, 0.5, 1.0]) {
      final y = topPad + plotH * frac;
      canvas.drawLine(Offset(0, y), Offset(plotW, y), gridPaint);
      final labelVal = (yMax - (yMax - yMin) * frac).round().toString();
      final tp = TextPainter(
        text: TextSpan(
          text: labelVal,
          style: const TextStyle(
            color: IosColors.secondaryLabel,
            fontSize: 10,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, Offset(plotW + 6, y - tp.height / 2));
      tp.dispose();
    }

    Offset ptToOffset(TimedMetricPoint p) {
      final x = points.length == 1
          ? plotW / 2
          : ((p.timestampMs - minTs) / tsSpan).clamp(0.0, 1.0) * plotW;
      final normY = ((p.value - yMin) / (yMax - yMin)).clamp(0.0, 1.0);
      final y = topPad + plotH * (1.0 - normY);
      return Offset(x, y);
    }

    final offsets = points.map(ptToOffset).toList(growable: false);

    if (offsets.length >= 2) {
      final fillPath = Path()..moveTo(offsets.first.dx, topPad + plotH);
      for (final o in offsets) {
        fillPath.lineTo(o.dx, o.dy);
      }
      fillPath.lineTo(offsets.last.dx, topPad + plotH);
      fillPath.close();

      final fillPaint = Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [
            IosColors.systemRed.withValues(alpha: 0.28),
            IosColors.systemRed.withValues(alpha: 0.0),
          ],
        ).createShader(Rect.fromLTWH(0, topPad, plotW, plotH));
      canvas.drawPath(fillPath, fillPaint);

      final linePath = Path()..moveTo(offsets.first.dx, offsets.first.dy);
      for (var i = 1; i < offsets.length; i++) {
        linePath.lineTo(offsets[i].dx, offsets[i].dy);
      }
      final linePaint = Paint()
        ..color = IosColors.systemRed
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.0
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round;
      canvas.drawPath(linePath, linePaint);
    }

    final dotPaint = Paint()..color = IosColors.systemRed;
    final dotRadius = offsets.length > 40 ? 2.2 : 3.2;
    for (final o in offsets) {
      canvas.drawCircle(o, dotRadius, dotPaint);
    }
  }

  @override
  bool shouldRepaint(covariant _HeartRateChartPainter oldDelegate) =>
      oldDelegate.points != points;
}

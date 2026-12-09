import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';
import 'health_primitives.dart';

/// Heart Rate hero tile with intraday sparkline chart, daily min/max/avg range,
/// live Watch HR merge, and one-tap navigation to the real-time Heart Rate screen.
class HeartRateHeroCard extends StatelessWidget {
  final VitalsDashboard vitals;
  final LiveHeartRateState? liveHeartRate;
  final bool connected;
  final VoidCallback? onOpenDetail;
  final VoidCallback? onMeasureNow;

  const HeartRateHeroCard({
    super.key,
    required this.vitals,
    this.liveHeartRate,
    this.connected = false,
    this.onOpenDetail,
    this.onMeasureNow,
  });

  TimedMetricPoint? _effectiveLatest() {
    final hist = vitals.heartRate;
    final live = liveHeartRate;
    if (live != null &&
        live.hasReading &&
        live.sampleTimestampMs != null &&
        live.sampleTimestampMs! > 0) {
      final livePt = TimedMetricPoint(
        timestampMs: live.sampleTimestampMs!,
        value: live.bpm!,
      );
      if (hist == null || livePt.timestampMs >= hist.timestampMs) {
        return livePt;
      }
    }
    return hist;
  }

  List<TimedMetricPoint> _effectiveSeries(TimedMetricPoint? latest) {
    final base = vitals.heartRateSeries;
    if (latest == null) return base;
    if (base.isEmpty) return [latest];
    if (latest.timestampMs > base.last.timestampMs) {
      return [...base, latest];
    }
    return base;
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final latest = _effectiveLatest();
    final series = _effectiveSeries(latest);
    final hasRange =
        vitals.heartRateTodayMin != null &&
        vitals.heartRateTodayMax != null &&
        vitals.heartRateTodayAvg != null;
    final liveActive = connected && (liveHeartRate?.monitorActive ?? false);

    final content = Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(14),
        border: liveActive
            ? Border.all(
                color: IosColors.systemPink.withValues(alpha: 0.45),
                width: 0.8,
              )
            : null,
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
              if (connected && onMeasureNow != null) ...[
                const SizedBox(width: 8),
                GestureDetector(
                  onTap: onMeasureNow,
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 9,
                      vertical: 4,
                    ),
                    decoration: BoxDecoration(
                      color: liveActive
                          ? IosColors.systemGreen.withValues(alpha: 0.20)
                          : IosColors.systemPink.withValues(alpha: 0.18),
                      borderRadius: BorderRadius.circular(999),
                      border: Border.all(
                        color: liveActive
                            ? IosColors.systemGreen.withValues(alpha: 0.45)
                            : IosColors.systemPink.withValues(alpha: 0.42),
                        width: 0.6,
                      ),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (liveActive) ...[
                          Container(
                            width: 6,
                            height: 6,
                            decoration: const BoxDecoration(
                              color: IosColors.systemGreen,
                              shape: BoxShape.circle,
                            ),
                          ),
                          const SizedBox(width: 5),
                        ],
                        Text(
                          liveActive ? s.live : u.measureShort,
                          style: TextStyle(
                            color: liveActive
                                ? IosColors.systemGreen
                                : IosColors.systemPink,
                            fontSize: 11,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
              if (latest != null) ...[
                const SizedBox(width: 8),
                Text(
                  HealthFormat.clock(latest.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              ],
              if (onOpenDetail != null) ...[
                const SizedBox(width: 4),
                const Icon(
                  CupertinoIcons.chevron_forward,
                  color: IosColors.systemGray2,
                  size: 13,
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
                    fontFeatures: [FontFeature.tabularFigures()],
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
          if (series.isNotEmpty) ...[
            const SizedBox(height: 12),
            SizedBox(
              height: 112,
              width: double.infinity,
              child: CustomPaint(
                painter: _HeartRateChartPainter(points: series),
              ),
            ),
            const SizedBox(height: 4),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Text(
                  HealthFormat.clock(series.first.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10,
                  ),
                ),
                if (series.length > 1)
                  Text(
                    HealthFormat.clock(series.last.timestampMs),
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

    if (onOpenDetail == null) return content;
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onOpenDetail,
      child: content,
    );
  }
}

class _HeartRateChartPainter extends CustomPainter {
  final List<TimedMetricPoint> points;

  static const _axisLabelStyle = TextStyle(
    color: IosColors.secondaryLabel,
    fontSize: 10,
  );

  final Paint _gridPaint = Paint()
    ..color = IosColors.separator.withValues(alpha: 0.4)
    ..strokeWidth = 0.8;
  final Paint _fillPaint = Paint();
  final Paint _linePaint = Paint()
    ..color = IosColors.systemRed
    ..style = PaintingStyle.stroke
    ..strokeWidth = 2.0
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _dotPaint = Paint()..color = IosColors.systemRed;
  final Path _fillPath = Path();
  final Path _linePath = Path();
  final TextPainter _labelPainter = TextPainter(
    textDirection: TextDirection.ltr,
  );
  final LinearGradient _fillGradient = LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: [
      IosColors.systemRed.withValues(alpha: 0.28),
      IosColors.systemRed.withValues(alpha: 0.0),
    ],
  );
  Rect? _lastShaderRect;

  _HeartRateChartPainter({required this.points});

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

    for (final frac in const [0.0, 0.5, 1.0]) {
      final y = topPad + plotH * frac;
      canvas.drawLine(Offset(0, y), Offset(plotW, y), _gridPaint);
      final labelVal = (yMax - (yMax - yMin) * frac).round().toString();
      _labelPainter
        ..text = TextSpan(text: labelVal, style: _axisLabelStyle)
        ..layout();
      _labelPainter.paint(
        canvas,
        Offset(plotW + 6, y - _labelPainter.height / 2),
      );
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
      _fillPath
        ..reset()
        ..moveTo(offsets.first.dx, topPad + plotH);
      for (final o in offsets) {
        _fillPath.lineTo(o.dx, o.dy);
      }
      _fillPath
        ..lineTo(offsets.last.dx, topPad + plotH)
        ..close();

      final shaderRect = Rect.fromLTWH(0, topPad, plotW, plotH);
      if (_lastShaderRect != shaderRect) {
        _fillPaint.shader = _fillGradient.createShader(shaderRect);
        _lastShaderRect = shaderRect;
      }
      canvas.drawPath(_fillPath, _fillPaint);

      _linePath
        ..reset()
        ..moveTo(offsets.first.dx, offsets.first.dy);
      for (var i = 1; i < offsets.length; i++) {
        _linePath.lineTo(offsets[i].dx, offsets[i].dy);
      }
      canvas.drawPath(_linePath, _linePaint);
    }

    final dotRadius = offsets.length > 40 ? 2.2 : 3.2;
    for (final o in offsets) {
      canvas.drawCircle(o, dotRadius, _dotPaint);
    }
  }

  @override
  bool shouldRepaint(covariant _HeartRateChartPainter oldDelegate) =>
      oldDelegate.points != points;
}

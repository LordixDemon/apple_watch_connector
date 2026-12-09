import 'dart:async';
import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../../l10n/strings.dart';
import '../../../models/health_dashboard.dart';
import '../../../theme/health_colors.dart';
import '../../../theme/ios_colors.dart';
import '../health_primitives.dart';

/// Touch-scrubbable intraday heart rate chart card with min/avg/max summary pills.
class InteractiveHeartRateChartCard extends StatefulWidget {
  final List<TimedMetricPoint> points;
  final VitalsDashboard? vitals;
  final bool latestIsLive;

  const InteractiveHeartRateChartCard({
    super.key,
    required this.points,
    required this.vitals,
    required this.latestIsLive,
  });

  @override
  State<InteractiveHeartRateChartCard> createState() =>
      _InteractiveHeartRateChartCardState();
}

class _InteractiveHeartRateChartCardState
    extends State<InteractiveHeartRateChartCard> {
  int? _selectedIndex;

  void _selectForDx(double dx, double width) {
    final pts = widget.points;
    if (pts.isEmpty) return;
    final plotW = math.max(1.0, width - 34.0);
    final norm = (dx / plotW).clamp(0.0, 1.0);
    final minTs = pts.first.timestampMs;
    final maxTs = pts.last.timestampMs;
    final span = maxTs - minTs;
    int best = 0;
    if (pts.length == 1 || span <= 0) {
      best = 0;
    } else {
      final targetTs = minTs + norm * span;
      double bestDist = double.infinity;
      for (var i = 0; i < pts.length; i++) {
        final d = (pts[i].timestampMs - targetTs).abs();
        if (d < bestDist) {
          bestDist = d;
          best = i;
        }
      }
    }
    if (best != _selectedIndex) {
      unawaited(HapticFeedback.selectionClick());
      setState(() => _selectedIndex = best);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final u = HealthUnits.of(s.localeName);
    final pts = widget.points;
    final selected = _selectedIndex != null && _selectedIndex! < pts.length
        ? pts[_selectedIndex!]
        : null;

    double minV = double.infinity;
    double maxV = double.negativeInfinity;
    double sum = 0;
    for (final p in pts) {
      if (p.value < minV) minV = p.value;
      if (p.value > maxV) maxV = p.value;
      sum += p.value;
    }
    final displayMin = widget.vitals?.heartRateTodayMin ?? minV;
    final displayMax = widget.vitals?.heartRateTodayMax ?? maxV;
    final displayAvg =
        widget.vitals?.heartRateTodayAvg ??
        (pts.isNotEmpty ? sum / pts.length : 0.0);

    return HealthSectionCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(child: HealthSectionTitle(u.intradayChartTitle)),
              if (selected != null)
                Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 10,
                    vertical: 4,
                  ),
                  decoration: BoxDecoration(
                    color: IosColors.systemPink.withValues(alpha: 0.18),
                    borderRadius: BorderRadius.circular(999),
                  ),
                  child: Text(
                    '${selected.value.round()} ${s.bpm} · ${HealthFormat.clock(selected.timestampMs)}',
                    style: const TextStyle(
                      color: IosColors.label,
                      fontSize: 12,
                      fontWeight: FontWeight.w700,
                      fontFeatures: [FontFeature.tabularFigures()],
                    ),
                  ),
                )
              else
                Text(
                  u.scrubChartHint,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 11,
                  ),
                ),
            ],
          ),
          const SizedBox(height: 14),
          LayoutBuilder(
            builder: (context, constraints) => GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTapDown: (d) =>
                  _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragStart: (d) =>
                  _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragUpdate: (d) =>
                  _selectForDx(d.localPosition.dx, constraints.maxWidth),
              onHorizontalDragEnd: (_) => setState(() => _selectedIndex = null),
              child: SizedBox(
                height: 168,
                width: double.infinity,
                child: CustomPaint(
                  painter: ScrubbableHeartRatePainter(
                    points: pts,
                    selectedIndex: _selectedIndex,
                    highlightLastAsLive: widget.latestIsLive,
                  ),
                ),
              ),
            ),
          ),
          const SizedBox(height: 6),
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(
                HealthFormat.clock(pts.first.timestampMs),
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 10.5,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
              if (pts.length > 2)
                Text(
                  HealthFormat.clock(pts[pts.length ~/ 2].timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10.5,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              if (pts.length > 1)
                Text(
                  HealthFormat.clock(pts.last.timestampMs),
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 10.5,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
            ],
          ),
          const SizedBox(height: 14),
          Row(
            children: [
              Expanded(
                child: RangeStatPill(
                  label: u.minLabel,
                  value: displayMin.isFinite ? '${displayMin.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemTeal,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: RangeStatPill(
                  label: u.avgLabel,
                  value: displayAvg > 0 ? '${displayAvg.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemPink,
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: RangeStatPill(
                  label: u.maxLabel,
                  value: displayMax.isFinite ? '${displayMax.round()}' : '—',
                  unit: s.bpm,
                  color: IosColors.systemOrange,
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Compact summary stat pill displaying Min / Avg / Max BPM beneath the chart.
class RangeStatPill extends StatelessWidget {
  final String label;
  final String value;
  final String unit;
  final Color color;

  const RangeStatPill({
    super.key,
    required this.label,
    required this.value,
    required this.unit,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 10),
      decoration: BoxDecoration(
        color: HealthColors.metricTileBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 11,
              fontWeight: FontWeight.w600,
            ),
          ),
          const SizedBox(height: 4),
          Row(
            crossAxisAlignment: CrossAxisAlignment.baseline,
            textBaseline: TextBaseline.alphabetic,
            children: [
              Text(
                value,
                style: const TextStyle(
                  color: IosColors.label,
                  fontSize: 20,
                  fontWeight: FontWeight.w800,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
              const SizedBox(width: 3),
              Flexible(
                child: Text(
                  unit,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: color,
                    fontSize: 10.5,
                    fontWeight: FontWeight.w700,
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// Scrubbable intraday heart rate area/line chart painter with hoisted paints and paths.
class ScrubbableHeartRatePainter extends CustomPainter {
  final List<TimedMetricPoint> points;
  final int? selectedIndex;
  final bool highlightLastAsLive;

  static const _axisLabelStyle = TextStyle(
    color: IosColors.secondaryLabel,
    fontSize: 10,
    fontFeatures: [FontFeature.tabularFigures()],
  );

  final Paint _gridPaint = Paint()
    ..color = IosColors.separator.withValues(alpha: 0.42)
    ..strokeWidth = 0.8;
  final Paint _fillPaint = Paint();
  final Paint _linePaint = Paint()
    ..color = IosColors.systemPink
    ..style = PaintingStyle.stroke
    ..strokeWidth = 2.2
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _dotPaint = Paint()..color = IosColors.systemPink;
  final Paint _liveHaloPaint = Paint()
    ..color = IosColors.systemGreen.withValues(alpha: 0.28);
  final Paint _liveDotPaint = Paint()..color = IosColors.systemGreen;
  final Paint _selectedLinePaint = Paint()
    ..color = IosColors.label.withValues(alpha: 0.55)
    ..strokeWidth = 1.2;
  final Paint _selectedHaloPaint = Paint()
    ..color = IosColors.systemPink.withValues(alpha: 0.35);
  final Paint _selectedDotPaint = Paint()..color = IosColors.label;
  final Path _fillPath = Path();
  final Path _linePath = Path();
  final TextPainter _labelPainter = TextPainter(
    textDirection: TextDirection.ltr,
  );
  final LinearGradient _fillGradient = LinearGradient(
    begin: Alignment.topCenter,
    end: Alignment.bottomCenter,
    colors: [
      IosColors.systemPink.withValues(alpha: 0.30),
      IosColors.systemPink.withValues(alpha: 0.0),
    ],
  );
  Rect? _lastShaderRect;

  ScrubbableHeartRatePainter({
    required this.points,
    required this.selectedIndex,
    required this.highlightLastAsLive,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (points.isEmpty || size.width <= 10 || size.height <= 10) return;

    double minV = double.infinity;
    double maxV = double.negativeInfinity;
    for (final p in points) {
      if (p.value < minV) minV = p.value;
      if (p.value > maxV) maxV = p.value;
    }
    final pad = math.max(6.0, (maxV - minV) * 0.16);
    final yMin = math.max(30.0, (minV - pad).floorToDouble());
    final yMax = math.max(yMin + 12.0, (maxV + pad).ceilToDouble());

    final minTs = points.first.timestampMs;
    final maxTs = points.last.timestampMs;
    final tsSpan = math.max(1, maxTs - minTs);

    const topPad = 10.0;
    const bottomPad = 10.0;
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

    final dotRadius = offsets.length > 48 ? 2.1 : 3.2;
    for (final o in offsets) {
      canvas.drawCircle(o, dotRadius, _dotPaint);
    }

    if (highlightLastAsLive && offsets.isNotEmpty) {
      final last = offsets.last;
      canvas.drawCircle(last, 7.0, _liveHaloPaint);
      canvas.drawCircle(last, 3.8, _liveDotPaint);
    }

    if (selectedIndex != null &&
        selectedIndex! >= 0 &&
        selectedIndex! < offsets.length) {
      final sel = offsets[selectedIndex!];
      canvas.drawLine(
        Offset(sel.dx, topPad),
        Offset(sel.dx, topPad + plotH),
        _selectedLinePaint,
      );
      canvas.drawCircle(sel, 8.5, _selectedHaloPaint);
      canvas.drawCircle(sel, 4.5, _selectedDotPaint);
    }
  }

  @override
  bool shouldRepaint(covariant ScrubbableHeartRatePainter oldDelegate) =>
      oldDelegate.points != points ||
      oldDelegate.selectedIndex != selectedIndex ||
      oldDelegate.highlightLastAsLive != highlightLastAsLive;
}

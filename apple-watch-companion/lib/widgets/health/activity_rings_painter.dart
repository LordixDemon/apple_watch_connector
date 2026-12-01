import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../theme/ios_colors.dart';

/// Concentric Move / Exercise / Stand ring painter for the Activity dashboard card.
class ActivityDashboardRingsPainter extends CustomPainter {
  final double moveProgress;
  final double exerciseProgress;
  final double standProgress;

  const ActivityDashboardRingsPainter({
    required this.moveProgress,
    required this.exerciseProgress,
    required this.standProgress,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final maxRadius = math.min(size.width, size.height) / 2 - 7;
    const strokeWidth = 11.0;
    const gap = 3.5;

    _drawRing(
      canvas,
      center,
      maxRadius,
      strokeWidth,
      moveProgress,
      IosColors.activityRed,
    );
    _drawRing(
      canvas,
      center,
      maxRadius - (strokeWidth + gap),
      strokeWidth,
      exerciseProgress,
      IosColors.activityGreen,
    );
    _drawRing(
      canvas,
      center,
      maxRadius - 2 * (strokeWidth + gap),
      strokeWidth,
      standProgress,
      IosColors.activityBlue,
    );
  }

  void _drawRing(
    Canvas canvas,
    Offset center,
    double radius,
    double strokeWidth,
    double progress,
    Color color,
  ) {
    if (radius <= 2) return;
    final rect = Rect.fromCircle(center: center, radius: radius);
    final trackPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..color = color.withValues(alpha: 0.20);
    canvas.drawArc(rect, 0, math.pi * 2, false, trackPaint);

    if (progress <= 0 || !progress.isFinite) return;
    final sweep = (progress.clamp(0.0, 1.0)) * math.pi * 2;
    final arcPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round
      ..color = color;
    canvas.drawArc(rect, -math.pi / 2, sweep, false, arcPaint);
  }

  @override
  bool shouldRepaint(covariant ActivityDashboardRingsPainter oldDelegate) =>
      oldDelegate.moveProgress != moveProgress ||
      oldDelegate.exerciseProgress != exerciseProgress ||
      oldDelegate.standProgress != standProgress;
}

class ActivityRingStatRow extends StatelessWidget {
  final String title;
  final Color color;
  final String valueText;
  final bool goalUnobserved;
  final String goalHint;

  const ActivityRingStatRow({
    super.key,
    required this.title,
    required this.color,
    required this.valueText,
    required this.goalUnobserved,
    required this.goalHint,
  });

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          title,
          style: const TextStyle(
            color: IosColors.secondaryLabel,
            fontSize: 12,
            fontWeight: FontWeight.w600,
          ),
        ),
        const SizedBox(height: 1),
        Text(
          valueText,
          style: TextStyle(
            color: color,
            fontSize: 16,
            fontWeight: FontWeight.w800,
          ),
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
        if (goalUnobserved)
          Text(
            goalHint,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 10,
            ),
          ),
      ],
    );
  }
}

class StandHoursStrip extends StatelessWidget {
  final List<int> stoodHours;

  const StandHoursStrip({super.key, required this.stoodHours});

  @override
  Widget build(BuildContext context) {
    final stoodSet = stoodHours.toSet();
    return Column(
      children: [
        SizedBox(
          height: 24,
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: List.generate(24, (hour) {
              final stood = stoodSet.contains(hour);
              return Expanded(
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 1.5),
                  child: Container(
                    height: stood ? 22 : 6,
                    decoration: BoxDecoration(
                      color: stood
                          ? IosColors.activityBlue
                          : IosColors.activityBlue.withValues(alpha: 0.18),
                      borderRadius: BorderRadius.circular(2),
                    ),
                  ),
                ),
              );
            }),
          ),
        ),
        const SizedBox(height: 4),
        const Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Text(
              '00',
              style: TextStyle(color: IosColors.secondaryLabel, fontSize: 10),
            ),
            Text(
              '06',
              style: TextStyle(color: IosColors.secondaryLabel, fontSize: 10),
            ),
            Text(
              '12',
              style: TextStyle(color: IosColors.secondaryLabel, fontSize: 10),
            ),
            Text(
              '18',
              style: TextStyle(color: IosColors.secondaryLabel, fontSize: 10),
            ),
            Text(
              '24',
              style: TextStyle(color: IosColors.secondaryLabel, fontSize: 10),
            ),
          ],
        ),
      ],
    );
  }
}

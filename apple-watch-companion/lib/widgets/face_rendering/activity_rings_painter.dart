import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../theme/ios_colors.dart';

class ActivityRingsPainter extends CustomPainter {
  final double moveProgress;
  final double exerciseProgress;
  final double standProgress;
  final bool showCenterTime;
  final DateTime time;
  final Color primaryColor;

  final Paint _bgPaint = Paint()..style = PaintingStyle.stroke;
  final Paint _arcPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeCap = StrokeCap.round;
  final TextPainter _textPainter = TextPainter(
    textDirection: TextDirection.ltr,
  );

  ActivityRingsPainter({
    required this.moveProgress,
    required this.exerciseProgress,
    required this.standProgress,
    required this.showCenterTime,
    required this.time,
    required this.primaryColor,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final stroke = size.width * 0.11;

    final rMove = (size.width / 2) - stroke / 2;
    final rExercise = rMove - stroke * 1.15;
    final rStand = rExercise - stroke * 1.15;

    _drawRing(
      canvas,
      center,
      rMove,
      stroke,
      moveProgress,
      IosColors.activityRed,
    );
    _drawRing(
      canvas,
      center,
      rExercise,
      stroke,
      exerciseProgress,
      IosColors.activityGreen,
    );
    _drawRing(
      canvas,
      center,
      rStand,
      stroke,
      standProgress,
      IosColors.activityBlue,
    );

    if (showCenterTime) {
      final hour = time.hour.toString().padLeft(2, '0');
      final min = time.minute.toString().padLeft(2, '0');
      _textPainter.text = TextSpan(
        text: '$hour:$min',
        style: TextStyle(
          color: Colors.white,
          fontSize: size.width * 0.22,
          fontWeight: FontWeight.w800,
          letterSpacing: -1,
        ),
      );
      _textPainter.layout();
      _textPainter.paint(
        canvas,
        Offset(
          center.dx - _textPainter.width / 2,
          center.dy - _textPainter.height / 2,
        ),
      );
    }
  }

  void _drawRing(
    Canvas canvas,
    Offset center,
    double radius,
    double stroke,
    double progress,
    Color color,
  ) {
    // Track background
    _bgPaint
      ..color = color.withValues(alpha: 0.2)
      ..strokeWidth = stroke;
    canvas.drawCircle(center, radius, _bgPaint);

    // Active sweep arc
    _arcPaint
      ..color = color
      ..strokeWidth = stroke;

    final sweepAngle = (progress.clamp(0.0, 1.5)) * 2 * math.pi;
    canvas.drawArc(
      Rect.fromCircle(center: center, radius: radius),
      -math.pi / 2,
      sweepAngle,
      false,
      _arcPaint,
    );
  }

  @override
  bool shouldRepaint(covariant ActivityRingsPainter oldDelegate) =>
      oldDelegate.moveProgress != moveProgress ||
      oldDelegate.exerciseProgress != exerciseProgress ||
      oldDelegate.standProgress != standProgress ||
      oldDelegate.showCenterTime != showCenterTime ||
      oldDelegate.primaryColor != primaryColor ||
      (showCenterTime &&
          (oldDelegate.time.hour != time.hour ||
              oldDelegate.time.minute != time.minute));
}

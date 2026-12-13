import 'dart:math' as math;
import 'package:flutter/material.dart';

class ChronographPainter extends CustomPainter {
  final Color primaryColor;
  final DateTime time;

  final Paint _scalePaint;
  final Paint _subdialFillPaint = Paint()
    ..color = const Color(0xFF1E1E22)
    ..style = PaintingStyle.fill;
  final Paint _subdialStrokePaint;
  final Paint _handPaint;

  ChronographPainter({required this.primaryColor, required this.time})
    : _scalePaint = Paint()
        ..color = primaryColor.withValues(alpha: 0.25)
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.5,
      _subdialStrokePaint = Paint()
        ..color = primaryColor.withValues(alpha: 0.4)
        ..style = PaintingStyle.stroke
        ..strokeWidth = 0.8,
      _handPaint = Paint()
        ..color = primaryColor
        ..strokeWidth = 1.2
        ..strokeCap = StrokeCap.round;

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);

    // Main tachymeter scale
    canvas.drawCircle(center, size.width * 0.44, _scalePaint);

    // Subdial 1: 60-second subdial
    final sub1Center = Offset(center.dx, center.dy - size.width * 0.16);
    _drawSubdial(
      canvas,
      sub1Center,
      size.width * 0.12,
      (time.second / 60.0) * 2 * math.pi,
    );

    // Subdial 2: 30-minute subdial
    final sub2Center = Offset(center.dx, center.dy + size.width * 0.16);
    _drawSubdial(
      canvas,
      sub2Center,
      size.width * 0.12,
      (time.minute / 30.0) * 2 * math.pi,
    );
  }

  void _drawSubdial(
    Canvas canvas,
    Offset center,
    double radius,
    double handAngle,
  ) {
    canvas.drawCircle(center, radius, _subdialFillPaint);
    canvas.drawCircle(center, radius, _subdialStrokePaint);

    // Small subdial hand
    canvas.drawLine(
      center,
      Offset(
        center.dx + radius * 0.8 * math.sin(handAngle),
        center.dy - radius * 0.8 * math.cos(handAngle),
      ),
      _handPaint,
    );
  }

  @override
  bool shouldRepaint(covariant ChronographPainter oldDelegate) =>
      oldDelegate.primaryColor != primaryColor ||
      oldDelegate.time.minute != time.minute ||
      oldDelegate.time.second != time.second;
}

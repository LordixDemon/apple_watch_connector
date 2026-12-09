import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../../models/watch_face.dart';

class WayfinderPainter extends CustomPainter {
  static const _cardinals = ['N', 'E', 'S', 'W'];

  final Color color;
  final bool nightMode;
  final BezelStyle bezelStyle;
  final DateTime time;

  final Color _activeColor;
  final Paint _tickPaint = Paint()..style = PaintingStyle.stroke;
  final Paint _innerTrackPaint;
  final Paint _crossHairPaint;
  final TextPainter _textPainter = TextPainter(
    textDirection: TextDirection.ltr,
  );

  WayfinderPainter({
    required this.color,
    required this.nightMode,
    required this.bezelStyle,
    required this.time,
  }) : _activeColor = nightMode ? const Color(0xFFFF2D55) : color,
       _innerTrackPaint = Paint()
         ..color = (nightMode ? const Color(0xFFFF2D55) : color).withValues(
           alpha: 0.25,
         )
         ..style = PaintingStyle.stroke
         ..strokeWidth = 0.8,
       _crossHairPaint = Paint()
         ..color = (nightMode ? const Color(0xFFFF2D55) : color).withValues(
           alpha: 0.2,
         )
         ..strokeWidth = 0.8;

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final radius = size.width * 0.45;
    final activeColor = _activeColor;

    // Outer bezel boundary
    _tickPaint
      ..color = activeColor
      ..strokeWidth = 1.0;
    canvas.drawCircle(center, radius, _tickPaint);

    // Inner dial track
    final innerRadius = radius * 0.78;
    canvas.drawCircle(center, innerRadius, _innerTrackPaint);

    // 60-second / degree ticks
    for (int i = 0; i < 60; i++) {
      final angle = (i * 6) * math.pi / 180;
      final isMajor = i % 5 == 0;
      final len = isMajor ? size.width * 0.045 : size.width * 0.02;

      final p1 = Offset(
        center.dx + radius * math.sin(angle),
        center.dy - radius * math.cos(angle),
      );
      final p2 = Offset(
        center.dx + (radius - len) * math.sin(angle),
        center.dy - (radius - len) * math.cos(angle),
      );

      _tickPaint
        ..strokeWidth = isMajor ? 1.8 : 0.8
        ..color = isMajor ? activeColor : activeColor.withValues(alpha: 0.6);
      canvas.drawLine(p1, p2, _tickPaint);
    }

    // Compass Cardinal Marks (N, E, S, W)
    for (int j = 0; j < 4; j++) {
      final angle = (j * 90) * math.pi / 180;
      final dist = radius * 0.88;
      final pos = Offset(
        center.dx + dist * math.sin(angle),
        center.dy - dist * math.cos(angle),
      );

      _textPainter.text = TextSpan(
        text: _cardinals[j],
        style: TextStyle(
          color: _cardinals[j] == 'N' && !nightMode
              ? const Color(0xFFFF3B30)
              : activeColor,
          fontSize: size.width * 0.045,
          fontWeight: FontWeight.w900,
        ),
      );
      _textPainter.layout();
      _textPainter.paint(
        canvas,
        Offset(
          pos.dx - _textPainter.width / 2,
          pos.dy - _textPainter.height / 2,
        ),
      );
    }

    // Center crosshair
    canvas.drawLine(
      Offset(center.dx - 12, center.dy),
      Offset(center.dx + 12, center.dy),
      _crossHairPaint,
    );
    canvas.drawLine(
      Offset(center.dx, center.dy - 12),
      Offset(center.dx, center.dy + 12),
      _crossHairPaint,
    );
  }

  @override
  bool shouldRepaint(covariant WayfinderPainter oldDelegate) =>
      color != oldDelegate.color ||
      nightMode != oldDelegate.nightMode ||
      bezelStyle != oldDelegate.bezelStyle;
}

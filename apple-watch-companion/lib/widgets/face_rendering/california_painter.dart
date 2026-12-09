import 'dart:math' as math;
import 'package:flutter/material.dart';

class CaliforniaPainter extends CustomPainter {
  static const _numerals = <int, String>{
    0: 'XII',
    1: 'I',
    2: 'II',
    3: '—',
    4: '4',
    5: '5',
    6: '—',
    7: '7',
    8: '8',
    9: '—',
    10: 'X',
    11: 'XI',
  };

  final Color primaryColor;
  final bool nightMode;

  final Color _activeColor;
  final Paint _framePaint;
  final TextPainter _textPainter = TextPainter(
    textDirection: TextDirection.ltr,
  );

  CaliforniaPainter({required this.primaryColor, required this.nightMode})
    : _activeColor = nightMode ? const Color(0xFFFF2D55) : primaryColor,
      _framePaint = Paint()
        ..color = (nightMode ? const Color(0xFFFF2D55) : primaryColor)
            .withValues(alpha: 0.3)
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.0;

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);

    // Track frame
    final rect = Rect.fromCenter(
      center: center,
      width: size.width * 0.82,
      height: size.height * 0.82,
    );
    canvas.drawRRect(
      RRect.fromRectAndRadius(rect, const Radius.circular(24)),
      _framePaint,
    );

    // California numerals: Roman on top (XII, I, II, X, XI), Arabic on bottom (4, 5, 7, 8)
    final rText = size.width * 0.33;
    for (final entry in _numerals.entries) {
      final angle = (entry.key * 30) * math.pi / 180;
      final pos = Offset(
        center.dx + rText * math.sin(angle),
        center.dy - rText * math.cos(angle),
      );

      _textPainter.text = TextSpan(
        text: entry.value,
        style: TextStyle(
          color: _activeColor,
          fontSize: size.width * 0.055,
          fontWeight: FontWeight.w800,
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
  }

  @override
  bool shouldRepaint(covariant CaliforniaPainter oldDelegate) =>
      primaryColor != oldDelegate.primaryColor ||
      nightMode != oldDelegate.nightMode;
}

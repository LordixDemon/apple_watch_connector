import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';

/// Renders procedural watch bezels, superellipse dial tick rings, and micro
/// bezel inscriptions (compass cardinals, Roman/California/Arabic indices,
/// tachymeter, aviation HUD ladders, and world cities).
abstract final class CustomFaceBezelPainter {
  static void paintBezel(Canvas canvas, Size size, CustomFaceDesign design) {
    final color = design.bezelColor.withValues(alpha: design.bezelOpacity);
    final margin = size.width * 0.048;
    final inner = Rect.fromLTWH(
      margin,
      margin,
      size.width - margin * 2,
      size.height - margin * 2,
    );
    final cornerR = size.width * 0.22;

    switch (design.bezelKind) {
      case CustomBezelKind.none:
        return;
      case CustomBezelKind.analogTicks:
        _paintRectDialTicks(canvas, size, color, count: 60, majorEvery: 5);
      case CustomBezelKind.tachymeter:
        canvas.drawRRect(
          RRect.fromRectAndRadius(inner, Radius.circular(cornerR)),
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.008
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45),
        );
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          accent12: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'TACHYMETRE',
          Offset(size.width * 0.5, size.height * 0.036),
          size.width * 0.036,
          color,
        );
      case CustomBezelKind.compassBezel:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.65),
          count: 72,
          majorEvery: 6,
          insetFactor: 0.036,
        );
        final lblSize = size.width * 0.052;
        _drawMicroBezelLabel(
          canvas,
          'N',
          Offset(size.width * 0.5, size.height * 0.052),
          lblSize,
          const Color(0xFFFF453A).withValues(alpha: design.bezelOpacity),
        );
        _drawMicroBezelLabel(
          canvas,
          'S',
          Offset(size.width * 0.5, size.height * 0.948),
          lblSize,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'W',
          Offset(size.width * 0.062, size.height * 0.5),
          lblSize,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'E',
          Offset(size.width * 0.938, size.height * 0.5),
          lblSize,
          color,
        );
      case CustomBezelKind.diverBezel:
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          boldMajor: true,
        );
        final pipW = size.width * 0.064;
        final pipH = size.width * 0.055;
        final topY = size.height * 0.025;
        canvas.drawPath(
          Path()
            ..moveTo(size.width * 0.5 - pipW / 2, topY)
            ..lineTo(size.width * 0.5 + pipW / 2, topY)
            ..lineTo(size.width * 0.5, topY + pipH)
            ..close(),
          Paint()..color = color,
        );
      case CustomBezelKind.luxuryRim:
        final outer = RRect.fromRectAndRadius(inner, Radius.circular(cornerR));
        final inset2 = inner.deflate(size.width * 0.022);
        final innerRR = RRect.fromRectAndRadius(
          inset2,
          Radius.circular(math.max(4, cornerR - size.width * 0.022)),
        );
        canvas.drawRRect(
          outer,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.011
            ..color = color,
        );
        canvas.drawRRect(
          innerRR,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.0045
            ..color = color.withValues(alpha: design.bezelOpacity * 0.55),
        );
        final d = size.width * 0.018;
        for (final pt in [
          Offset(size.width * 0.5, inner.top),
          Offset(size.width * 0.5, inner.bottom),
          Offset(inner.left, size.height * 0.5),
          Offset(inner.right, size.height * 0.5),
        ]) {
          canvas.drawPath(
            Path()
              ..moveTo(pt.dx, pt.dy - d)
              ..lineTo(pt.dx + d, pt.dy)
              ..lineTo(pt.dx, pt.dy + d)
              ..lineTo(pt.dx - d, pt.dy)
              ..close(),
            Paint()..color = color,
          );
        }
      case CustomBezelKind.hudBrackets:
        final stroke = Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.width * 0.013
          ..strokeCap = StrokeCap.square
          ..color = color;
        final arm = size.width * 0.14;
        final m = size.width * 0.068;
        for (final (origin, sx, sy) in [
          (Offset(m, m), 1.0, 1.0),
          (Offset(size.width - m, m), -1.0, 1.0),
          (Offset(m, size.height - m), 1.0, -1.0),
          (Offset(size.width - m, size.height - m), -1.0, -1.0),
        ]) {
          canvas.drawPath(
            Path()
              ..moveTo(origin.dx + sx * arm, origin.dy)
              ..lineTo(origin.dx, origin.dy)
              ..lineTo(origin.dx, origin.dy + sy * arm),
            stroke,
          );
        }
        final dash = Paint()
          ..strokeWidth = size.width * 0.006
          ..color = color.withValues(alpha: design.bezelOpacity * 0.55);
        canvas.drawLine(
          Offset(size.width * 0.43, m * 0.72),
          Offset(size.width * 0.57, m * 0.72),
          dash,
        );
        canvas.drawLine(
          Offset(size.width * 0.43, size.height - m * 0.72),
          Offset(size.width * 0.57, size.height - m * 0.72),
          dash,
        );
      case CustomBezelKind.neonFrame:
        final rr = RRect.fromRectAndRadius(inner, Radius.circular(cornerR));
        canvas.drawRRect(
          rr,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.026
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45)
            ..maskFilter = MaskFilter.blur(
              BlurStyle.normal,
              size.width * 0.024,
            ),
        );
        canvas.drawRRect(
          rr,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.011
            ..color = color,
        );
      case CustomBezelKind.romanDial:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.5),
          count: 60,
          majorEvery: 5,
          insetFactor: 0.036,
        );
        final fs = size.width * 0.058;
        _drawMicroBezelLabel(
          canvas,
          'XII',
          Offset(size.width * 0.5, size.height * 0.075),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'VI',
          Offset(size.width * 0.5, size.height * 0.925),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'IX',
          Offset(size.width * 0.115, size.height * 0.5),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'III',
          Offset(size.width * 0.885, size.height * 0.5),
          fs,
          color,
          serif: true,
        );
      case CustomBezelKind.californiaDial:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.45),
          count: 60,
          majorEvery: 5,
        );
        final fs = size.width * 0.056;
        // Classic California dial: Roman top, Arabic bottom, triangle at 12!
        final pip = Path()
          ..moveTo(size.width * 0.5 - size.width * 0.03, size.height * 0.04)
          ..lineTo(size.width * 0.5 + size.width * 0.03, size.height * 0.04)
          ..lineTo(size.width * 0.5, size.height * 0.08)
          ..close();
        canvas.drawPath(pip, Paint()..color = color);
        _drawMicroBezelLabel(
          canvas,
          'X',
          Offset(size.width * 0.14, size.height * 0.22),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'II',
          Offset(size.width * 0.86, size.height * 0.22),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          '8',
          Offset(size.width * 0.14, size.height * 0.78),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '4',
          Offset(size.width * 0.86, size.height * 0.78),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '6',
          Offset(size.width * 0.5, size.height * 0.93),
          fs,
          color,
        );
      case CustomBezelKind.racingArabic:
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          boldMajor: true,
          accent12: true,
        );
        final fs = size.width * 0.068;
        _drawMicroBezelLabel(
          canvas,
          '12',
          Offset(size.width * 0.5, size.height * 0.072),
          fs,
          const Color(0xFFFF453A).withValues(alpha: design.bezelOpacity),
        );
        _drawMicroBezelLabel(
          canvas,
          '6',
          Offset(size.width * 0.5, size.height * 0.928),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '9',
          Offset(size.width * 0.088, size.height * 0.5),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '3',
          Offset(size.width * 0.912, size.height * 0.5),
          fs,
          color,
        );
      case CustomBezelKind.aviationHud:
        final p = Paint()
          ..color = color
          ..strokeWidth = size.width * 0.007
          ..style = PaintingStyle.stroke;
        // Left & right altitude/speed vertical ladders
        for (final side in [0.065, 0.935]) {
          final x = size.width * side;
          canvas.drawLine(
            Offset(x, size.height * 0.24),
            Offset(x, size.height * 0.76),
            p,
          );
          for (var i = 0; i <= 8; i++) {
            final y = size.height * (0.24 + i * 0.065);
            final tick = size.width * (i % 2 == 0 ? 0.036 : 0.02);
            canvas.drawLine(
              Offset(x, y),
              Offset(side < 0.5 ? x + tick : x - tick, y),
              p,
            );
          }
        }
        // Top heading tape
        canvas.drawLine(
          Offset(size.width * 0.20, size.height * 0.06),
          Offset(size.width * 0.80, size.height * 0.06),
          p,
        );
        _drawMicroBezelLabel(
          canvas,
          '270   N   090',
          Offset(size.width * 0.5, size.height * 0.042),
          size.width * 0.036,
          color,
        );
      case CustomBezelKind.worldCities:
        canvas.drawRRect(
          RRect.fromRectAndRadius(inner, Radius.circular(cornerR)),
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.005
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45),
        );
        final fs = size.width * 0.038;
        _drawMicroBezelLabel(
          canvas,
          'LON · PAR · DXB',
          Offset(size.width * 0.5, size.height * 0.042),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'NYC · TYO · SYD',
          Offset(size.width * 0.5, size.height * 0.958),
          fs,
          color,
        );
    }
  }

  static void _paintRectDialTicks(
    Canvas canvas,
    Size size,
    Color color, {
    required int count,
    required int majorEvery,
    double insetFactor = 0.044,
    bool boldMajor = false,
    bool accent12 = false,
  }) {
    final c = Offset(size.width / 2, size.height / 2);
    final rx = size.width * (0.5 - insetFactor);
    final ry = size.height * (0.5 - insetFactor);

    for (var i = 0; i < count; i++) {
      final a = (i / count) * math.pi * 2 - math.pi / 2;
      final cosA = math.cos(a);
      final sinA = math.sin(a);
      const n = 4.2;
      final denom = math.pow(
        math.pow(cosA.abs() / rx, n) + math.pow(sinA.abs() / ry, n),
        1.0 / n,
      );
      final rEdge = 1.0 / denom;
      final isMajor = i % majorEvery == 0;
      final tickLen =
          size.width * (isMajor ? (boldMajor ? 0.056 : 0.042) : 0.021);
      final pOuter = c + Offset(cosA * rEdge, sinA * rEdge);
      final pInner =
          c + Offset(cosA * (rEdge - tickLen), sinA * (rEdge - tickLen));
      final tickColor = (accent12 && i == 0)
          ? const Color(0xFFFF453A)
          : (isMajor ? color : color.withValues(alpha: color.a * 0.55));
      canvas.drawLine(
        pOuter,
        pInner,
        Paint()
          ..color = tickColor
          ..strokeWidth =
              size.width * (isMajor ? (boldMajor ? 0.015 : 0.010) : 0.0045)
          ..strokeCap = StrokeCap.round,
      );
    }
  }

  static void _drawMicroBezelLabel(
    Canvas canvas,
    String text,
    Offset center,
    double fontSize,
    Color color, {
    bool serif = false,
  }) {
    final tp = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(
          color: color,
          fontSize: fontSize,
          fontFamily: serif ? 'Georgia' : null,
          fontWeight: serif ? FontWeight.w600 : FontWeight.w800,
          letterSpacing: fontSize * 0.12,
        ),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(canvas, center - Offset(tp.width / 2, tp.height / 2));
  }
}

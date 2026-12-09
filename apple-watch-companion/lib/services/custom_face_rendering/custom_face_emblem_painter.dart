import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';

/// Vector emblem renderer supporting all 24 [CustomEmblemShape] graphics with
/// dual-stop gradients and optional bloom glow.
abstract final class CustomFaceEmblemPainter {
  static void paintEmblem(
    Canvas canvas,
    Size size,
    CustomEmblemLayer layer,
  ) {
    final center = Offset(layer.x * size.width, layer.y * size.height);
    final dim = layer.size * size.width;
    final primary = layer.color.withValues(alpha: layer.opacity);
    final secondary = layer.secondaryColor.withValues(alpha: layer.opacity);

    canvas.save();
    canvas.translate(center.dx, center.dy);
    canvas.rotate(layer.rotationDeg * math.pi / 180);

    final fillPaint = Paint()
      ..shader = ui.Gradient.linear(
        Offset(-dim * 0.4, -dim * 0.5),
        Offset(dim * 0.4, dim * 0.5),
        [secondary, primary],
      );
    final strokePaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..strokeWidth = dim * 0.075
      ..shader = ui.Gradient.linear(
        Offset(-dim * 0.4, -dim * 0.5),
        Offset(dim * 0.4, dim * 0.5),
        [secondary, primary],
      );
    final glowPaint = layer.glow
        ? (Paint()
          ..color =
              primary.withValues(alpha: (layer.opacity * 0.55).clamp(0, 1))
          ..maskFilter = MaskFilter.blur(BlurStyle.normal, dim * 0.14))
        : null;

    void drawFilledPath(Path p, {Paint? overridePaint}) {
      if (glowPaint != null) canvas.drawPath(p, glowPaint);
      canvas.drawPath(p, overridePaint ?? fillPaint);
    }

    final r = dim * 0.5;
    switch (layer.shape) {
      case CustomEmblemShape.mountainPeak:
        final backPeak = Path()
          ..moveTo(-r * 1.15, r * 0.72)
          ..lineTo(-r * 0.35, -r * 0.36)
          ..lineTo(r * 0.28, r * 0.72)
          ..close();
        drawFilledPath(
          backPeak,
          overridePaint: Paint()
            ..color = Color.lerp(primary, const Color(0xFF000000), 0.32)!
                .withValues(alpha: layer.opacity),
        );
        final mainPeak = Path()
          ..moveTo(-r * 0.72, r * 0.78)
          ..lineTo(r * 0.08, -r * 0.85)
          ..lineTo(r * 1.02, r * 0.78)
          ..close();
        drawFilledPath(mainPeak);
        final snow = Path()
          ..moveTo(r * 0.08, -r * 0.85)
          ..lineTo(-r * 0.18, -r * 0.28)
          ..lineTo(r * 0.02, -r * 0.12)
          ..lineTo(r * 0.18, -r * 0.30)
          ..lineTo(r * 0.36, -r * 0.24)
          ..close();
        canvas.drawPath(
          snow,
          Paint()..color = secondary.withValues(alpha: layer.opacity * 0.92),
        );
      case CustomEmblemShape.mountainRange:
        final range = Path()
          ..moveTo(-r * 1.15, r * 0.55)
          ..lineTo(-r * 0.78, -r * 0.25)
          ..lineTo(-r * 0.48, r * 0.08)
          ..lineTo(-r * 0.08, -r * 0.56)
          ..lineTo(r * 0.28, r * 0.02)
          ..lineTo(r * 0.65, -r * 0.32)
          ..lineTo(r * 1.15, r * 0.55)
          ..close();
        drawFilledPath(range);
        canvas.drawPath(
          range,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.045
            ..color = secondary.withValues(alpha: layer.opacity * 0.85),
        );
      case CustomEmblemShape.compassRose:
        drawFilledPath(
          _starPath(4, r * 0.62, r * 0.16, angleOffset: math.pi / 4),
          overridePaint: Paint()
            ..color = primary.withValues(alpha: layer.opacity * 0.65),
        );
        drawFilledPath(_starPath(4, r, r * 0.24));
        canvas.drawCircle(
          Offset.zero,
          r * 0.14,
          Paint()..color = const Color(0xFF0A0A0E),
        );
        canvas.drawCircle(Offset.zero, r * 0.08, Paint()..color = secondary);
      case CustomEmblemShape.crown:
        final crown = Path()
          ..moveTo(-r * 0.82, r * 0.55)
          ..lineTo(-r * 0.95, -r * 0.35)
          ..lineTo(-r * 0.42, r * 0.05)
          ..lineTo(0, -r * 0.72)
          ..lineTo(r * 0.42, r * 0.05)
          ..lineTo(r * 0.95, -r * 0.35)
          ..lineTo(r * 0.82, r * 0.55)
          ..close();
        drawFilledPath(crown);
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTRB(-r * 0.82, r * 0.58, r * 0.82, r * 0.74),
            Radius.circular(r * 0.08),
          ),
          Paint()..color = secondary,
        );
        for (final tip in [
          Offset(-r * 0.95, -r * 0.42),
          Offset(0, -r * 0.80),
          Offset(r * 0.95, -r * 0.42),
        ]) {
          canvas.drawCircle(tip, r * 0.09, Paint()..color = secondary);
        }
      case CustomEmblemShape.lightning:
        drawFilledPath(
          Path()
            ..moveTo(r * 0.14, -r * 0.92)
            ..lineTo(-r * 0.56, r * 0.08)
            ..lineTo(-r * 0.04, r * 0.08)
            ..lineTo(-r * 0.24, r * 0.92)
            ..lineTo(r * 0.58, -r * 0.12)
            ..lineTo(r * 0.06, -r * 0.12)
            ..close(),
        );
      case CustomEmblemShape.star:
        drawFilledPath(_starPath(5, r * 0.94, r * 0.40));
      case CustomEmblemShape.diamond:
        final gem = Path()
          ..moveTo(0, -r * 0.92)
          ..lineTo(r * 0.74, -r * 0.18)
          ..lineTo(0, r * 0.92)
          ..lineTo(-r * 0.74, -r * 0.18)
          ..close();
        drawFilledPath(gem);
        canvas.drawPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..lineTo(r * 0.34, -r * 0.18)
            ..lineTo(0, r * 0.92)
            ..lineTo(-r * 0.34, -r * 0.18)
            ..close(),
          Paint()..color = const Color(0x38FFFFFF),
        );
      case CustomEmblemShape.crescent:
        final outer = Path()
          ..addOval(Rect.fromCircle(center: Offset.zero, radius: r * 0.85));
        final inner = Path()
          ..addOval(
            Rect.fromCircle(
              center: Offset(r * 0.34, -r * 0.18),
              radius: r * 0.70,
            ),
          );
        drawFilledPath(Path.combine(PathOperation.difference, outer, inner));
      case CustomEmblemShape.shield:
        final shield = Path()
          ..moveTo(0, -r * 0.88)
          ..lineTo(r * 0.76, -r * 0.56)
          ..quadraticBezierTo(r * 0.74, r * 0.38, 0, r * 0.92)
          ..quadraticBezierTo(-r * 0.74, r * 0.38, -r * 0.76, -r * 0.56)
          ..close();
        drawFilledPath(shield);
        canvas.drawPath(
          shield,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.08
            ..color = secondary,
        );
      case CustomEmblemShape.wave:
        drawFilledPath(
          Path()
            ..moveTo(-r * 0.92, r * 0.36)
            ..cubicTo(-r * 0.55, -r * 0.72, r * 0.25, -r * 0.88, r * 0.56, -r * 0.28)
            ..cubicTo(r * 0.22, -r * 0.42, -r * 0.05, -r * 0.08, r * 0.18, r * 0.14)
            ..cubicTo(r * 0.44, r * 0.26, r * 0.72, r * 0.06, r * 0.94, r * 0.36)
            ..lineTo(r * 0.94, r * 0.62)
            ..lineTo(-r * 0.92, r * 0.62)
            ..close(),
        );
      case CustomEmblemShape.ringOrbit:
        final coreR = r * 0.42;
        if (glowPaint != null) {
          canvas.drawCircle(Offset.zero, coreR * 1.25, glowPaint);
        }
        canvas.drawCircle(
          Offset.zero,
          coreR,
          Paint()
            ..shader = ui.Gradient.radial(
              Offset(-coreR * 0.32, -coreR * 0.32),
              coreR * 1.45,
              [secondary, primary, const Color(0xFF0A0A16)],
              const [0.0, 0.55, 1.0],
            ),
        );
        final ringRect = Rect.fromCenter(
          center: Offset.zero,
          width: r * 1.95,
          height: r * 0.58,
        );
        if (glowPaint != null) {
          canvas.drawOval(
            ringRect,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = r * 0.16
              ..color = secondary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.12),
          );
        }
        canvas.drawOval(
          ringRect,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.10
            ..shader = ui.Gradient.linear(
              Offset(-r, 0),
              Offset(r, 0),
              [primary, secondary, primary],
              const [0.0, 0.5, 1.0],
            ),
        );
      case CustomEmblemShape.flame:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..cubicTo(r * 0.58, -r * 0.32, r * 0.76, r * 0.34, 0, r * 0.90)
            ..cubicTo(-r * 0.76, r * 0.34, -r * 0.58, -r * 0.32, 0, -r * 0.92)
            ..close(),
        );
        canvas.drawPath(
          Path()
            ..moveTo(0, -r * 0.22)
            ..cubicTo(r * 0.30, r * 0.14, r * 0.32, r * 0.56, 0, r * 0.76)
            ..cubicTo(-r * 0.32, r * 0.56, -r * 0.30, r * 0.14, 0, -r * 0.22)
            ..close(),
          Paint()..color = secondary,
        );
      case CustomEmblemShape.heart:
        drawFilledPath(
          Path()
            ..moveTo(0, r * 0.76)
            ..cubicTo(-r * 1.08, r * 0.12, -r * 0.96, -r * 0.84, 0, -r * 0.30)
            ..cubicTo(r * 0.96, -r * 0.84, r * 1.08, r * 0.12, 0, r * 0.76)
            ..close(),
        );
      case CustomEmblemShape.anchor:
        final p = Path()
          ..moveTo(0, -r * 0.55)
          ..lineTo(0, r * 0.72)
          ..moveTo(-r * 0.42, -r * 0.22)
          ..lineTo(r * 0.42, -r * 0.22)
          ..moveTo(-r * 0.68, r * 0.24)
          ..quadraticBezierTo(-r * 0.52, r * 0.82, 0, r * 0.76)
          ..quadraticBezierTo(r * 0.52, r * 0.82, r * 0.68, r * 0.24);
        if (glowPaint != null) {
          canvas.drawPath(
            p,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.11
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(p, strokePaint);
        canvas.drawCircle(
          Offset(0, -r * 0.68),
          r * 0.18,
          strokePaint,
        );
      case CustomEmblemShape.airplane:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.90)
            ..lineTo(r * 0.14, -r * 0.22)
            ..lineTo(r * 0.90, r * 0.12)
            ..lineTo(r * 0.90, r * 0.28)
            ..lineTo(r * 0.14, r * 0.14)
            ..lineTo(r * 0.12, r * 0.62)
            ..lineTo(r * 0.42, r * 0.80)
            ..lineTo(r * 0.42, r * 0.90)
            ..lineTo(0, r * 0.78)
            ..lineTo(-r * 0.42, r * 0.90)
            ..lineTo(-r * 0.42, r * 0.80)
            ..lineTo(-r * 0.12, r * 0.62)
            ..lineTo(-r * 0.14, r * 0.14)
            ..lineTo(-r * 0.90, r * 0.28)
            ..lineTo(-r * 0.90, r * 0.12)
            ..lineTo(-r * 0.14, -r * 0.22)
            ..close(),
        );
      case CustomEmblemShape.steeringWheel:
        final wheel = Path()
          ..addOval(Rect.fromCircle(center: Offset.zero, radius: r * 0.82))
          ..moveTo(-r * 0.78, -r * 0.05)
          ..lineTo(r * 0.78, -r * 0.05)
          ..moveTo(0, r * 0.15)
          ..lineTo(0, r * 0.80);
        if (glowPaint != null) {
          canvas.drawPath(
            wheel,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.12
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(wheel, strokePaint);
        canvas.drawCircle(Offset.zero, r * 0.22, fillPaint);
      case CustomEmblemShape.sunburst:
        drawFilledPath(_starPath(12, r * 0.92, r * 0.52));
        canvas.drawCircle(Offset.zero, r * 0.34, Paint()..color = secondary);
      case CustomEmblemShape.hexagon:
        final hex = Path();
        for (var i = 0; i < 6; i++) {
          final a = i * math.pi / 3 - math.pi / 6;
          final pt = Offset(math.cos(a) * r * 0.88, math.sin(a) * r * 0.88);
          if (i == 0) {
            hex.moveTo(pt.dx, pt.dy);
          } else {
            hex.lineTo(pt.dx, pt.dy);
          }
        }
        hex.close();
        drawFilledPath(hex);
        canvas.drawPath(
          hex,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.08
            ..color = secondary,
        );
      case CustomEmblemShape.infinity:
        final inf = Path()
          ..moveTo(0, 0)
          ..cubicTo(r * 0.45, -r * 0.65, r * 0.95, -r * 0.45, r * 0.92, 0)
          ..cubicTo(r * 0.95, r * 0.45, r * 0.45, r * 0.65, 0, 0)
          ..cubicTo(-r * 0.45, -r * 0.65, -r * 0.95, -r * 0.45, -r * 0.92, 0)
          ..cubicTo(-r * 0.95, r * 0.45, -r * 0.45, r * 0.65, 0, 0);
        if (glowPaint != null) {
          canvas.drawPath(
            inf,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.13
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(inf, strokePaint);
      case CustomEmblemShape.musicNote:
        final stem = Path()
          ..moveTo(-r * 0.12, r * 0.52)
          ..lineTo(-r * 0.12, -r * 0.62)
          ..lineTo(r * 0.62, -r * 0.80)
          ..lineTo(r * 0.62, r * 0.38);
        if (glowPaint != null) {
          canvas.drawCircle(Offset(-r * 0.32, r * 0.56), r * 0.28, glowPaint);
          canvas.drawCircle(Offset(r * 0.42, r * 0.42), r * 0.28, glowPaint);
          canvas.drawPath(
            stem,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.12
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.14),
          );
        }
        canvas.drawCircle(Offset(-r * 0.32, r * 0.56), r * 0.24, fillPaint);
        canvas.drawCircle(Offset(r * 0.42, r * 0.42), r * 0.24, fillPaint);
        canvas.drawPath(stem, strokePaint);
      case CustomEmblemShape.paw:
        drawFilledPath(
          Path()
            ..addOval(
              Rect.fromCenter(
                center: Offset(0, r * 0.28),
                width: r * 0.95,
                height: r * 0.76,
              ),
            ),
        );
        for (final toe in [
          Offset(-r * 0.56, -r * 0.18),
          Offset(-r * 0.20, -r * 0.52),
          Offset(r * 0.20, -r * 0.52),
          Offset(r * 0.56, -r * 0.18),
        ]) {
          canvas.drawOval(
            Rect.fromCenter(center: toe, width: r * 0.32, height: r * 0.42),
            Paint()..color = secondary,
          );
        }
      case CustomEmblemShape.rocket:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..quadraticBezierTo(r * 0.42, -r * 0.35, r * 0.34, r * 0.42)
            ..lineTo(-r * 0.34, r * 0.42)
            ..quadraticBezierTo(-r * 0.42, -r * 0.35, 0, -r * 0.92)
            ..close(),
        );
        // Fins + window
        canvas.drawPath(
          Path()
            ..moveTo(-r * 0.34, r * 0.12)
            ..lineTo(-r * 0.68, r * 0.58)
            ..lineTo(-r * 0.30, r * 0.46)
            ..close()
            ..moveTo(r * 0.34, r * 0.12)
            ..lineTo(r * 0.68, r * 0.58)
            ..lineTo(r * 0.30, r * 0.46)
            ..close(),
          Paint()..color = secondary,
        );
        canvas.drawCircle(
          Offset(0, -r * 0.14),
          r * 0.17,
          Paint()..color = const Color(0xFF0A1020),
        );
      case CustomEmblemShape.leaf:
        final leaf = Path()
          ..moveTo(0, -r * 0.90)
          ..cubicTo(r * 0.78, -r * 0.42, r * 0.74, r * 0.46, 0, r * 0.85)
          ..cubicTo(-r * 0.74, r * 0.46, -r * 0.78, -r * 0.42, 0, -r * 0.90)
          ..close();
        drawFilledPath(leaf);
        canvas.drawLine(
          Offset(0, -r * 0.62),
          Offset(0, r * 0.88),
          Paint()
            ..color = secondary
            ..strokeWidth = r * 0.08
            ..strokeCap = StrokeCap.round,
        );
      case CustomEmblemShape.skull:
        drawFilledPath(
          Path()
            ..addOval(
              Rect.fromCenter(
                center: Offset(0, -r * 0.12),
                width: r * 1.45,
                height: r * 1.32,
              ),
            )
            ..addRRect(
              RRect.fromRectAndRadius(
                Rect.fromCenter(
                  center: Offset(0, r * 0.54),
                  width: r * 0.84,
                  height: r * 0.52,
                ),
                Radius.circular(r * 0.16),
              ),
            ),
        );
        final eye = Paint()..color = const Color(0xFF0A0A0E);
        canvas.drawCircle(Offset(-r * 0.30, -r * 0.08), r * 0.20, eye);
        canvas.drawCircle(Offset(r * 0.30, -r * 0.08), r * 0.20, eye);
        canvas.drawPath(
          Path()
            ..moveTo(0, r * 0.14)
            ..lineTo(-r * 0.10, r * 0.34)
            ..lineTo(r * 0.10, r * 0.34)
            ..close(),
          eye,
        );
    }

    canvas.restore();
  }

  static Path _starPath(
    int points,
    double outerR,
    double innerR, {
    double angleOffset = 0,
  }) {
    final path = Path();
    for (var i = 0; i < points * 2; i++) {
      final r = i.isEven ? outerR : innerR;
      final a = (i * math.pi / points) - math.pi / 2 + angleOffset;
      final pt = Offset(math.cos(a) * r, math.sin(a) * r);
      if (i == 0) {
        path.moveTo(pt.dx, pt.dy);
      } else {
        path.lineTo(pt.dx, pt.dy);
      }
    }
    return path..close();
  }
}

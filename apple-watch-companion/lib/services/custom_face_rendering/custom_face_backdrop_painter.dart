import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';
import '../native_face_photos.dart';
import 'custom_face_backdrop_textures.dart';

/// Core procedural watch face backdrop, photo crop, post-processing overlays
/// (film grain, brightness/contrast grading, legibility scrim), and watchOS
/// 26.2 `NTKParmesan` live photo-style color filter matrices.
abstract final class CustomFaceBackdropPainter {
  static void paintPhotoOnly(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
    ui.Image userPhoto,
  ) {
    final rect = Offset.zero & size;
    final aspect = (size.width / size.height).clamp(0.65, 1.0);
    final src = NativeFacePhotos.cropForSize(
      userPhoto.width,
      userPhoto.height,
      aspect,
      design.photoZoom,
      design.photoOffsetX,
      design.photoOffsetY,
    );
    canvas.drawImageRect(
      userPhoto,
      src,
      rect,
      Paint()..filterQuality = FilterQuality.high,
    );
  }

  static void paintBackground(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    double motionPhase = 0.0,
    ColorFilter? colorFilter,
  }) {
    final rect = Offset.zero & size;
    final c1 = design.primaryColor;
    final c2 = design.secondaryColor;
    final c3 = design.tertiaryColor;
    final accent = design.accentColor;

    if (design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null) {
      canvas.drawRect(rect, Paint()..color = const Color(0xFF000000));
      paintPhotoOnly(canvas, size, design, userPhoto);
      return;
    }

    switch (design.backgroundKind) {
      case CustomBackgroundKind.solid:
        canvas.drawRect(
          rect,
          Paint()
            ..color = c1
            ..colorFilter = colorFilter,
        );
      case CustomBackgroundKind.linearGradient:
      case CustomBackgroundKind.photo:
        final rad = design.gradientAngleDeg * math.pi / 180;
        final dx = math.cos(rad) * size.width * 0.6;
        final dy = math.sin(rad) * size.height * 0.6;
        final center = rect.center;
        canvas.drawRect(
          rect,
          Paint()
            ..colorFilter = colorFilter
            ..shader = c3 != null
                ? ui.Gradient.linear(
                    center - Offset(dx, dy),
                    center + Offset(dx, dy),
                    [c1, c2, c3],
                    const [0.0, 0.5, 1.0],
                  )
                : ui.Gradient.linear(
                    center - Offset(dx, dy),
                    center + Offset(dx, dy),
                    [c1, c2],
                  ),
        );
      case CustomBackgroundKind.radialGradient:
        canvas.drawRect(
          rect,
          Paint()
            ..colorFilter = colorFilter
            ..shader = c3 != null
                ? ui.Gradient.radial(
                    Offset(size.width * 0.5, size.height * 0.42),
                    size.longestSide * 0.72,
                    [c3, c2, c1],
                    const [0.0, 0.45, 1.0],
                  )
                : ui.Gradient.radial(
                    Offset(size.width * 0.5, size.height * 0.42),
                    size.longestSide * 0.72,
                    [c2, c1],
                  ),
        );
      case CustomBackgroundKind.guilloche:
        _paintGuilloche(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.carbonFiber:
        _paintCarbonFiber(canvas, size, c1, c2);
      case CustomBackgroundKind.brushedTitanium:
        _paintBrushedTitanium(canvas, size, c1, c2, motionPhase);
      case CustomBackgroundKind.topographic:
        _paintTopographic(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.cyberGrid:
        CustomFaceBackdropTextures.paintCyberGrid(
          canvas,
          size,
          c1,
          c2,
          accent,
          motionPhase,
        );
      case CustomBackgroundKind.nebula:
        CustomFaceBackdropTextures.paintNebula(
          canvas,
          size,
          c1,
          c2,
          accent,
          motionPhase,
        );
      case CustomBackgroundKind.meteorite:
        CustomFaceBackdropTextures.paintMeteorite(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.damascus:
        CustomFaceBackdropTextures.paintDamascus(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.clousDeParis:
        CustomFaceBackdropTextures.paintClousDeParis(
          canvas,
          size,
          c1,
          c2,
          accent,
        );
      case CustomBackgroundKind.aurora:
        CustomFaceBackdropTextures.paintAurora(
          canvas,
          size,
          c1,
          c2,
          c3 ?? accent,
          accent,
          motionPhase,
        );
      case CustomBackgroundKind.circuitPcb:
        CustomFaceBackdropTextures.paintCircuitPcb(
          canvas,
          size,
          c1,
          c2,
          accent,
        );
      case CustomBackgroundKind.matrix:
        _paintMatrix(canvas, size, c1, accent, motionPhase);
      case CustomBackgroundKind.liquidGlass:
        CustomFaceBackdropTextures.paintLiquidGlass(
          canvas,
          size,
          c1,
          c2,
          c3,
          accent,
          motionPhase,
        );
      case CustomBackgroundKind.marble:
        CustomFaceBackdropTextures.paintMarble(canvas, size, c1, c2, accent);
    }
  }

  static void _paintGuilloche(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    final rect = Offset.zero & size;
    final center = rect.center;
    canvas.drawRect(
      rect,
      Paint()
        ..shader = ui.Gradient.radial(center, size.longestSide * 0.72, [
          c2,
          c1,
        ]),
    );
    final rayPaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = size.width * 0.0025;
    const rays = 72;
    for (var i = 0; i < rays; i++) {
      final a = (i / rays) * math.pi * 2;
      final alpha = (0.04 + 0.05 * math.sin(a * 4).abs()).clamp(0.02, 0.12);
      rayPaint.color = accent.withValues(alpha: alpha);
      canvas.drawLine(
        center,
        center + Offset(math.cos(a), math.sin(a)) * (size.longestSide * 0.75),
        rayPaint,
      );
    }
    final wavePaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = size.width * 0.003;
    final maxR = size.longestSide * 0.62;
    const rings = 22;
    for (var rIdx = 2; rIdx < rings; rIdx++) {
      final baseR = (rIdx / rings) * maxR;
      final amp = size.width * 0.006;
      final path = Path();
      const steps = 96;
      for (var s = 0; s <= steps; s++) {
        final theta = (s / steps) * math.pi * 2;
        final wave = math.sin(theta * 24 + (rIdx.isOdd ? math.pi : 0)) * amp;
        final rr = baseR + wave;
        final pt = center + Offset(math.cos(theta) * rr, math.sin(theta) * rr);
        if (s == 0) {
          path.moveTo(pt.dx, pt.dy);
        } else {
          path.lineTo(pt.dx, pt.dy);
        }
      }
      path.close();
      wavePaint.color = accent.withValues(alpha: rIdx.isEven ? 0.14 : 0.07);
      canvas.drawPath(path, wavePaint);
    }
  }

  static void _paintCarbonFiber(Canvas canvas, Size size, Color c1, Color c2) {
    final rect = Offset.zero & size;
    canvas.drawRect(rect, Paint()..color = c1);
    final cell = math.max(8.0, size.width / 22);
    final light = Color.lerp(c2, const Color(0xFFFFFFFF), 0.14)!;
    final mid = c2;
    final dark = Color.lerp(c1, const Color(0xFF000000), 0.35)!;

    final cols = (size.width / cell).ceil() + 2;
    final rows = (size.height / cell).ceil() + 2;
    for (var y = -1; y < rows; y++) {
      for (var x = -1; x < cols; x++) {
        final phase = (x + y) % 4;
        final tile = Rect.fromLTWH(x * cell, y * cell, cell, cell);
        if (phase == 0 || phase == 1) {
          canvas.drawRect(
            tile,
            Paint()
              ..shader = ui.Gradient.linear(
                tile.topLeft,
                tile.bottomLeft,
                [dark, light, dark],
                const [0.0, 0.5, 1.0],
              ),
          );
        } else {
          canvas.drawRect(
            tile,
            Paint()
              ..shader = ui.Gradient.linear(
                tile.topLeft,
                tile.topRight,
                [dark, mid, dark],
                const [0.0, 0.5, 1.0],
              ),
          );
        }
      }
    }
    canvas.drawRect(
      rect,
      Paint()
        ..shader = ui.Gradient.linear(
          Offset.zero,
          Offset(size.width, size.height),
          const [Color(0x18FFFFFF), Color(0x00FFFFFF), Color(0x10FFFFFF)],
          const [0.0, 0.52, 1.0],
        ),
    );
  }

  static void _paintBrushedTitanium(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    double phase,
  ) {
    final rect = Offset.zero & size;
    final hi = Color.lerp(c2, const Color(0xFFFFFFFF), 0.24)!;
    final shift = (0.5 + math.sin(phase * math.pi * 2) * 0.18).clamp(0.2, 0.8);
    canvas.drawRect(
      rect,
      Paint()
        ..shader = ui.Gradient.linear(
          Offset.zero,
          Offset(size.width, size.height),
          [c1, c2, hi, c2, c1],
          [0.0, shift - 0.18, shift, shift + 0.18, 1.0],
        ),
    );
    final rng = math.Random(262);
    final linePaint = Paint()..strokeWidth = math.max(1.0, size.height / 420);
    for (var i = 0; i < 160; i++) {
      final y = (i / 160) * size.height;
      final bright = rng.nextBool();
      final alpha = 0.03 + rng.nextDouble() * 0.06;
      linePaint.color = bright
          ? Color.fromRGBO(255, 255, 255, alpha)
          : Color.fromRGBO(0, 0, 0, alpha * 1.4);
      canvas.drawLine(Offset(0, y), Offset(size.width, y), linePaint);
    }
  }

  static void _paintTopographic(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(
      rect,
      Paint()
        ..shader = ui.Gradient.linear(
          Offset.zero,
          Offset(size.width * 0.3, size.height),
          [c1, c2, c1],
          const [0.0, 0.5, 1.0],
        ),
    );
    final gridPaint = Paint()
      ..color = const Color(0x10FFFFFF)
      ..strokeWidth = math.max(0.8, size.width * 0.002);
    for (var i = 1; i < 6; i++) {
      final x = size.width * (i / 6);
      canvas.drawLine(Offset(x, 0), Offset(x, size.height), gridPaint);
    }
    for (var i = 1; i < 7; i++) {
      final y = size.height * (i / 7);
      canvas.drawLine(Offset(0, y), Offset(size.width, y), gridPaint);
    }

    void drawPeakContours(Offset center, double maxR, int count, int seed) {
      for (var ring = 1; ring <= count; ring++) {
        final rBase = (ring / count) * maxR;
        final isIndex = ring % 3 == 0;
        final path = Path();
        const pts = 84;
        for (var i = 0; i <= pts; i++) {
          final a = (i / pts) * math.pi * 2;
          final warp =
              1.0 +
              0.16 * math.sin(a * 2 + seed) +
              0.11 * math.cos(a * 3 - seed * 1.7) +
              0.06 * math.sin(a * 5 + ring * 0.3);
          final r = rBase * warp;
          final p = center + Offset(math.cos(a) * r, math.sin(a) * r * 1.15);
          if (i == 0) {
            path.moveTo(p.dx, p.dy);
          } else {
            path.lineTo(p.dx, p.dy);
          }
        }
        path.close();
        canvas.drawPath(
          path,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * (isIndex ? 0.0055 : 0.0028)
            ..color = isIndex
                ? accent.withValues(alpha: 0.42)
                : const Color(0x3894C5FF),
        );
      }
    }

    drawPeakContours(
      Offset(size.width * 0.28, size.height * 0.72),
      size.width * 0.85,
      11,
      1,
    );
    drawPeakContours(
      Offset(size.width * 0.82, size.height * 0.22),
      size.width * 0.58,
      7,
      4,
    );
  }

  /// Cascading digital cyber rain columns.
  static void _paintMatrix(
    Canvas canvas,
    Size size,
    Color c1,
    Color accent,
    double phase,
  ) {
    canvas.drawRect(Offset.zero & size, Paint()..color = c1);
    const cols = 18;
    final colW = size.width / cols;
    final rng = math.Random(2026);
    for (var c = 0; c < cols; c++) {
      final x = c * colW + colW * 0.5;
      final speed = 1 + rng.nextInt(2);
      final headY = ((rng.nextDouble() + phase * speed) % 1.25) * size.height;
      final tailLen = size.height * (0.28 + rng.nextDouble() * 0.42);
      const segments = 14;
      for (var s = 0; s < segments; s++) {
        final t = s / segments;
        final sy = headY - t * tailLen;
        if (sy < -10 || sy > size.height + 10) continue;
        final alpha = (1.0 - t) * (s == 0 ? 0.95 : 0.55);
        final col = s == 0
            ? const Color(0xFFFFFFFF)
            : accent.withValues(alpha: alpha.clamp(0.0, 1.0));
        final w = colW * (0.25 + rng.nextDouble() * 0.25);
        final h = size.height * 0.012;
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromCenter(center: Offset(x, sy), width: w, height: h),
            const Radius.circular(2),
          ),
          Paint()..color = col,
        );
      }
    }
  }

  static void paintFilmGrain(Canvas canvas, Size size, double strength) {
    final rng = math.Random(55109);
    final count = (strength * 1400).round().clamp(80, 900);
    final dotR = math.max(0.8, size.width / 320);
    final paint = Paint();
    for (var i = 0; i < count; i++) {
      final bright = rng.nextBool();
      final a = (strength * (0.16 + rng.nextDouble() * 0.25)).clamp(0.02, 0.35);
      paint.color = bright
          ? Color.fromRGBO(255, 255, 255, a)
          : Color.fromRGBO(0, 0, 0, a);
      canvas.drawRect(
        Rect.fromLTWH(
          rng.nextDouble() * size.width,
          rng.nextDouble() * size.height,
          dotR,
          dotR,
        ),
        paint,
      );
    }
  }

  static void paintGradingOverlay(
    Canvas canvas,
    Rect rect,
    double brightness,
    double contrast,
  ) {
    if (brightness > 0.005) {
      canvas.drawRect(
        rect,
        Paint()
          ..color = Color.fromRGBO(255, 255, 255, brightness.clamp(0.0, 0.4)),
      );
    } else if (brightness < -0.005) {
      canvas.drawRect(
        rect,
        Paint()
          ..color = Color.fromRGBO(0, 0, 0, (-brightness).clamp(0.0, 0.55)),
      );
    }
    if ((contrast - 1.0).abs() > 0.02) {
      final lift = (contrast - 1.0).clamp(-0.4, 0.5);
      canvas.drawRect(
        rect,
        Paint()
          ..blendMode = lift > 0 ? BlendMode.overlay : BlendMode.softLight
          ..color = lift > 0
              ? Color.fromRGBO(255, 255, 255, lift * 0.35)
              : Color.fromRGBO(128, 128, 128, -lift * 0.5),
      );
    }
  }

  static void paintTimeScrim(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
  ) {
    final spec = design.timeLayoutSpec;
    final alpha = design.timeScrim.clamp(0.0, 0.8);
    if (spec.stacked) {
      final isLeft = spec.alignment == 0;
      canvas.drawRect(
        Offset.zero & size,
        Paint()
          ..shader = ui.Gradient.linear(
            Offset(isLeft ? 0 : size.width, 0),
            Offset(isLeft ? size.width * 0.65 : size.width * 0.35, 0),
            [Color.fromRGBO(0, 0, 0, alpha), const Color(0x00000000)],
          ),
      );
    } else {
      final isTop = spec.alignment == 0;
      canvas.drawRect(
        Offset.zero & size,
        Paint()
          ..shader = ui.Gradient.linear(
            Offset(0, isTop ? 0 : size.height),
            Offset(0, isTop ? size.height * 0.52 : size.height * 0.48),
            [Color.fromRGBO(0, 0, 0, alpha), const Color(0x00000000)],
          ),
      );
    }
  }
}

import 'dart:math' as math;
import 'dart:ui';

/// Extended procedural watch face backdrop textures (sci-fi, horology,
/// natural stone, aurora, and liquid glass) used by [CustomFaceBackdropPainter].
abstract final class CustomFaceBackdropTextures {
  static void paintCyberGrid(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
    double phase,
  ) {
    final rect = Offset.zero & size;
    final horizonY = size.height * 0.54;
    canvas.drawRect(
      rect,
      Paint()
        ..shader = Gradient.linear(
          Offset.zero,
          Offset(0, size.height),
          [c1, c2, const Color(0xFF15042B), c1],
          const [0.0, 0.45, 0.56, 1.0],
        ),
    );
    final sunCenter = Offset(size.width * 0.5, horizonY - size.width * 0.06);
    final sunR = size.width * 0.29;
    canvas.save();
    canvas.clipRect(Rect.fromLTWH(0, 0, size.width, horizonY));
    canvas.drawCircle(
      sunCenter,
      sunR * 1.5,
      Paint()
        ..shader = Gradient.radial(
          sunCenter,
          sunR * 1.5,
          [const Color(0x55FF2E97), const Color(0x00FF2E97)],
        ),
    );
    canvas.drawCircle(
      sunCenter,
      sunR,
      Paint()
        ..shader = Gradient.linear(
          Offset(0, sunCenter.dy - sunR),
          Offset(0, sunCenter.dy + sunR),
          const [Color(0xFFFFE45E), Color(0xFFFF4D8D), Color(0xFF9B2CFF)],
          const [0.0, 0.5, 1.0],
        ),
    );
    final slicePaint = Paint()..color = c2;
    for (var i = 0; i < 5; i++) {
      final sy = sunCenter.dy + sunR * (0.1 + i * 0.17);
      canvas.drawRect(
        Rect.fromLTWH(
          sunCenter.dx - sunR,
          sy,
          sunR * 2,
          size.height * (0.008 + i * 0.003),
        ),
        slicePaint,
      );
    }
    canvas.restore();

    canvas.drawLine(
      Offset(0, horizonY),
      Offset(size.width, horizonY),
      Paint()
        ..color = accent
        ..strokeWidth = size.width * 0.009
        ..maskFilter = MaskFilter.blur(BlurStyle.normal, size.width * 0.015),
    );
    canvas.drawLine(
      Offset(0, horizonY),
      Offset(size.width, horizonY),
      Paint()
        ..color = const Color(0xFFFFFFFF)
        ..strokeWidth = size.width * 0.004,
    );

    final gridPaint = Paint()
      ..color = accent.withValues(alpha: 0.55)
      ..strokeWidth = math.max(1.0, size.width * 0.0035);
    final floorH = size.height - horizonY;
    for (var i = 1; i <= 9; i++) {
      final f = ((i + phase * 2.0) % 9.0) / 9.0;
      final t = math.pow(f, 1.9).toDouble();
      final y = horizonY + floorH * t;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), gridPaint);
    }
    final vp = Offset(size.width * 0.5, horizonY);
    for (var i = -6; i <= 6; i++) {
      final bx = size.width * 0.5 + i * size.width * 0.24;
      canvas.drawLine(vp, Offset(bx, size.height), gridPaint);
    }
  }

  static void paintNebula(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
    double phase,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(rect, Paint()..color = c1);
    final drift = math.sin(phase * math.pi * 2) * size.width * 0.06;

    void cloud(Offset center, double r, Color color, double alpha) {
      canvas.drawCircle(
        center,
        r,
        Paint()
          ..shader = Gradient.radial(
            center,
            r,
            [color.withValues(alpha: alpha), color.withValues(alpha: 0.0)],
          ),
      );
    }

    cloud(
      Offset(size.width * 0.25 + drift, size.height * 0.30),
      size.width * 0.78,
      c2,
      0.85,
    );
    cloud(
      Offset(size.width * 0.78 - drift, size.height * 0.68),
      size.width * 0.72,
      accent,
      0.58,
    );
    cloud(
      Offset(size.width * 0.52, size.height * 0.48),
      size.width * 0.55,
      Color.lerp(c2, accent, 0.5)!,
      0.42,
    );

    final rng = math.Random(42026);
    final starPaint = Paint();
    for (var i = 0; i < 85; i++) {
      final sx = rng.nextDouble() * size.width;
      final sy = rng.nextDouble() * size.height;
      final sr = size.width * (0.002 + rng.nextDouble() * 0.006);
      final twinkle = 0.6 + 0.4 * math.sin(phase * math.pi * 2 + i);
      final alpha = (0.25 + rng.nextDouble() * 0.75) * twinkle;
      starPaint.color = Color.fromRGBO(255, 255, 255, alpha.clamp(0.0, 1.0));
      canvas.drawCircle(Offset(sx, sy), sr, starPaint);
      if (i % 11 == 0) {
        final glint = sr * 3.6;
        final gp = Paint()
          ..color = accent.withValues(alpha: (alpha * 0.65).clamp(0.0, 1.0))
          ..strokeWidth = sr * 0.65;
        canvas.drawLine(Offset(sx - glint, sy), Offset(sx + glint, sy), gp);
        canvas.drawLine(Offset(sx, sy - glint), Offset(sx, sy + glint), gp);
      }
    }
  }

  /// Authentic Rolex-style Gibeon Meteorite Widmanstätten cross-hatched iron-nickel crystal pattern.
  static void paintMeteorite(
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
        ..shader = Gradient.linear(
          Offset.zero,
          Offset(size.width, size.height),
          [c1, c2, c1],
          const [0.0, 0.48, 1.0],
        ),
    );
    final rng = math.Random(9012);
    final angles = const [-0.62, 0.55, 1.38, -1.15];
    for (var i = 0; i < 42; i++) {
      final angle = angles[i % angles.length];
      final cx = rng.nextDouble() * size.width;
      final cy = rng.nextDouble() * size.height;
      final bandW = size.width * (0.025 + rng.nextDouble() * 0.055);
      final bandLen = size.longestSide * 1.4;
      final shade = rng.nextDouble();
      final col = Color.lerp(
        Color.lerp(c1, c2, shade)!,
        accent,
        rng.nextDouble() * 0.25,
      )!.withValues(alpha: 0.22 + rng.nextDouble() * 0.32);

      canvas.save();
      canvas.translate(cx, cy);
      canvas.rotate(angle);
      final strip = Rect.fromCenter(
        center: Offset.zero,
        width: bandLen,
        height: bandW,
      );
      canvas.drawRect(
        strip,
        Paint()
          ..shader = Gradient.linear(
            strip.topCenter,
            strip.bottomCenter,
            [col.withValues(alpha: 0.05), col, col.withValues(alpha: 0.05)],
            const [0.0, 0.5, 1.0],
          ),
      );
      canvas.drawLine(
        strip.topLeft,
        strip.topRight,
        Paint()
          ..color = const Color(0x28FFFFFF)
          ..strokeWidth = size.width * 0.0025,
      );
      canvas.restore();
    }
  }

  /// Forged Damascus folded-steel organic flowing ripples.
  static void paintDamascus(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(rect, Paint()..color = c1);
    const steps = 46;
    for (var i = -6; i < steps; i++) {
      final baseY = (i / (steps - 8)) * size.height;
      final path = Path();
      const segs = 36;
      for (var s = 0; s <= segs; s++) {
        final x = (s / segs) * size.width;
        final nx = x / size.width;
        final wave =
            math.sin(nx * math.pi * 3.0 + i * 0.45) * size.height * 0.055 +
            math.cos(nx * math.pi * 6.0 - i * 0.28) * size.height * 0.022;
        final y = baseY + wave;
        if (s == 0) {
          path.moveTo(x, y);
        } else {
          path.lineTo(x, y);
        }
      }
      final isGoldVein = i % 9 == 0;
      canvas.drawPath(
        path,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.height * (isGoldVein ? 0.007 : 0.012)
          ..color = isGoldVein
              ? accent.withValues(alpha: 0.36)
              : (i.isEven
                    ? c2.withValues(alpha: 0.72)
                    : Color.lerp(c2, const Color(0xFFFFFFFF), 0.16)!
                          .withValues(alpha: 0.25)),
      );
    }
  }

  /// Swiss horology Clous de Paris (hobnail pyramid) 3D-shaded dial.
  static void paintClousDeParis(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    canvas.drawRect(Offset.zero & size, Paint()..color = c1);
    final cell = math.max(10.0, size.width / 18);
    final hi = Color.lerp(c2, accent, 0.32)!;
    final mid = c2;
    final dark = Color.lerp(c1, const Color(0xFF000000), 0.45)!;
    final cols = (size.width / cell).ceil() + 1;
    final rows = (size.height / cell).ceil() + 1;
    for (var y = 0; y < rows; y++) {
      for (var x = 0; x < cols; x++) {
        final l = x * cell;
        final t = y * cell;
        final r = l + cell;
        final b = t + cell;
        final cx = l + cell * 0.5;
        final cy = t + cell * 0.5;
        // 4 pyramid facets per hobnail
        canvas.drawPath(
          Path()
            ..moveTo(l, t)
            ..lineTo(r, t)
            ..lineTo(cx, cy)
            ..close(),
          Paint()..color = hi.withValues(alpha: 0.65),
        );
        canvas.drawPath(
          Path()
            ..moveTo(l, t)
            ..lineTo(cx, cy)
            ..lineTo(l, b)
            ..close(),
          Paint()..color = mid.withValues(alpha: 0.8),
        );
        canvas.drawPath(
          Path()
            ..moveTo(r, t)
            ..lineTo(r, b)
            ..lineTo(cx, cy)
            ..close(),
          Paint()..color = dark.withValues(alpha: 0.85),
        );
        canvas.drawPath(
          Path()
            ..moveTo(l, b)
            ..lineTo(cx, cy)
            ..lineTo(r, b)
            ..close(),
          Paint()..color = c1.withValues(alpha: 0.9),
        );
      }
    }
  }

  /// Northern Lights sweeping aurora ribbons over starry Arctic night sky.
  static void paintAurora(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color c3,
    Color accent,
    double phase,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(
      rect,
      Paint()
        ..shader = Gradient.linear(
          Offset.zero,
          Offset(0, size.height),
          [c1, Color.lerp(c1, c2, 0.18)!, c1],
          const [0.0, 0.45, 1.0],
        ),
    );
    // Crisp polar stars
    final rng = math.Random(7731);
    for (var i = 0; i < 60; i++) {
      canvas.drawCircle(
        Offset(
          rng.nextDouble() * size.width,
          rng.nextDouble() * size.height * 0.65,
        ),
        size.width * (0.002 + rng.nextDouble() * 0.004),
        Paint()
          ..color = Color.fromRGBO(255, 255, 255, 0.3 + rng.nextDouble() * 0.6),
      );
    }
    // 3 flowing glowing aurora curtains
    void ribbon(double yBase, Color col, double amp, double freq, double shift) {
      final path = Path()..moveTo(-20, yBase);
      for (var i = 0; i <= 32; i++) {
        final x = (i / 32) * (size.width + 40) - 20;
        final y =
            yBase +
            math.sin((i / 32) * math.pi * freq + shift + phase * math.pi * 2) *
                amp;
        path.lineTo(x, y);
      }
      for (var i = 32; i >= 0; i--) {
        final x = (i / 32) * (size.width + 40) - 20;
        final y =
            yBase -
            size.height * 0.22 +
            math.sin((i / 32) * math.pi * freq + shift + phase * math.pi * 2) *
                amp *
                0.7;
        path.lineTo(x, y);
      }
      path.close();
      canvas.drawPath(
        path,
        Paint()
          ..shader = Gradient.linear(
            Offset(0, yBase - size.height * 0.25),
            Offset(0, yBase + amp),
            [
              col.withValues(alpha: 0.0),
              col.withValues(alpha: 0.55),
              col.withValues(alpha: 0.12),
            ],
            const [0.0, 0.55, 1.0],
          )
          ..maskFilter = MaskFilter.blur(BlurStyle.normal, size.width * 0.04),
      );
    }

    ribbon(size.height * 0.42, c2, size.height * 0.07, 2.2, 0.4);
    ribbon(size.height * 0.34, c3, size.height * 0.06, 2.8, 1.7);
    ribbon(size.height * 0.28, accent, size.height * 0.05, 1.8, 3.0);
  }

  /// Precision PCB gold/emerald circuit board traces and vias.
  static void paintCircuitPcb(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    canvas.drawRect(
      Offset.zero & size,
      Paint()
        ..shader = Gradient.radial(
          Offset(size.width * 0.5, size.height * 0.5),
          size.longestSide * 0.72,
          [c2, c1],
        ),
    );
    final rng = math.Random(1337);
    final tracePaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = size.width * 0.0065
      ..strokeCap = StrokeCap.round
      ..color = accent.withValues(alpha: 0.34);
    final viaOuter = Paint()..color = accent.withValues(alpha: 0.58);
    final viaHole = Paint()..color = c1;
    final grid = size.width / 12;

    for (var i = 0; i < 24; i++) {
      var gx = rng.nextInt(13) * grid;
      var gy = rng.nextInt(15) * grid;
      final path = Path()..moveTo(gx, gy);
      final segs = 2 + rng.nextInt(4);
      for (var s = 0; s < segs; s++) {
        final dir = rng.nextInt(4);
        final step = (1 + rng.nextInt(3)) * grid;
        if (dir == 0) {
          gx += step;
        } else if (dir == 1) {
          gy += step;
        } else if (dir == 2) {
          gx += step * 0.7;
          gy += step * 0.7;
        } else {
          gx -= step * 0.7;
          gy += step * 0.7;
        }
        path.lineTo(gx, gy);
      }
      canvas.drawPath(path, tracePaint);
      canvas.drawCircle(Offset(gx, gy), size.width * 0.014, viaOuter);
      canvas.drawCircle(Offset(gx, gy), size.width * 0.006, viaHole);
    }
  }

  /// Iridescent layered Liquid Glass silk waves.
  static void paintLiquidGlass(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color? c3,
    Color accent,
    double phase,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(
      rect,
      Paint()
        ..shader = c3 != null
            ? Gradient.linear(
                Offset.zero,
                Offset(size.width, size.height),
                [c1, c2, c3],
                const [0.0, 0.52, 1.0],
              )
            : Gradient.linear(
                Offset.zero,
                Offset(size.width, size.height),
                [c1, c2],
              ),
    );
    for (var i = 0; i < 6; i++) {
      final yBase = size.height * (0.14 + i * 0.15);
      final path = Path()..moveTo(0, size.height);
      for (var s = 0; s <= 28; s++) {
        final x = (s / 28) * size.width;
        final y =
            yBase +
            math.sin((s / 28) * math.pi * 2.2 + i * 0.9 + phase * math.pi * 2) *
                size.height *
                0.075;
        path.lineTo(x, y);
      }
      path.lineTo(size.width, size.height);
      path.close();
      final endTint = c3 != null ? Color.lerp(c3, accent, 0.45)! : accent;
      final col = Color.lerp(c2, endTint, i / 5.0)!;
      canvas.drawPath(
        path,
        Paint()
          ..shader = Gradient.linear(
            Offset(0, yBase - size.height * 0.08),
            Offset(0, yBase + size.height * 0.25),
            [col.withValues(alpha: 0.42), col.withValues(alpha: 0.05)],
          ),
      );
      canvas.drawPath(
        path,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.width * 0.004
          ..color = const Color(0x38FFFFFF),
      );
    }
  }

  /// Luxury dark obsidian marble with branching gold veins.
  static void paintMarble(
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
        ..shader = Gradient.linear(
          Offset.zero,
          Offset(size.width, size.height),
          [c1, c2, c1],
          const [0.0, 0.52, 1.0],
        ),
    );
    final rng = math.Random(8842);
    for (var i = 0; i < 12; i++) {
      final path = Path();
      var x = rng.nextDouble() * size.width * 0.3;
      var y = rng.nextDouble() * size.height;
      path.moveTo(x, y);
      for (var s = 0; s < 14; s++) {
        x += size.width * (0.06 + rng.nextDouble() * 0.07);
        y += (rng.nextDouble() - 0.48) * size.height * 0.14;
        path.lineTo(x, y);
      }
      final gold = i % 3 == 0;
      canvas.drawPath(
        path,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.width * (gold ? 0.0055 : 0.018)
          ..color = gold
              ? accent.withValues(alpha: 0.48)
              : const Color(0x18FFFFFF)
          ..maskFilter = gold
              ? null
              : MaskFilter.blur(BlurStyle.normal, size.width * 0.025),
      );
    }
  }
}

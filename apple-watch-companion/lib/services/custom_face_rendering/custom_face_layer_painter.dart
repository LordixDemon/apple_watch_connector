import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';
import '../native_complication_visuals.dart';
import 'custom_face_backdrop_painter.dart';
import 'custom_face_color_filters.dart';

/// Paints individual layer primitives: 3D photo depth cutouts, brush mask
/// strokes & editor highlights, stickers, complication frame pods, and
/// Kaleidoscope wedges with analog hands.
abstract final class CustomFaceLayerPainter {
  /// Clips the exact cropped user photo through the user's painted 3D brush
  /// mask (supporting additive strokes + eraser strokes with soft feathered
  /// edges) directly onto the foreground layer in front of the watchOS clock.
  static void paintPhotoDepthCutout(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
    ui.Image userPhoto,
  ) {
    final rect = Offset.zero & size;
    // Outer saveLayer holds final masked photo pixels on transparent canvas.
    canvas.saveLayer(rect, Paint());
    _paintBrushMaskShape(
      canvas,
      size,
      design.depthBrushStrokes,
      const Color(0xFFFFFFFF),
    );

    // Draw the exact cropped user photo clipped strictly inside painted mask!
    final srcInPaint = Paint()..blendMode = BlendMode.srcIn;
    if ((design.saturation - 1.0).abs() > 0.02) {
      srcInPaint.colorFilter = ColorFilter.matrix(
        CustomFaceColorFilters.saturationMatrix(design.saturation),
      );
    }
    canvas.saveLayer(rect, srcInPaint);
    CustomFaceBackdropPainter.paintPhotoOnly(canvas, size, design, userPhoto);
    if (design.brightness.abs() > 0.005 ||
        (design.contrast - 1.0).abs() > 0.005) {
      CustomFaceBackdropPainter.paintGradingOverlay(
        canvas,
        rect,
        design.brightness,
        design.contrast,
      );
    }
    canvas.restore();
    canvas.restore();
  }

  static void _paintBrushMaskShape(
    Canvas canvas,
    Size size,
    List<CustomDepthBrushStroke> strokes,
    Color color,
  ) {
    for (final stroke in strokes) {
      if (stroke.points.isEmpty) continue;
      final r = stroke.radius * size.width;
      final paint = Paint()
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round
        ..strokeWidth = r * 2
        ..blendMode = stroke.erase ? BlendMode.clear : BlendMode.srcOver
        ..color = color
        ..maskFilter = MaskFilter.blur(
          BlurStyle.normal,
          math.max(1.5, r * 0.16),
        );

      if (stroke.points.length == 1) {
        final pt = Offset(
          stroke.points.first.dx * size.width,
          stroke.points.first.dy * size.height,
        );
        canvas.drawCircle(
          pt,
          r,
          Paint()
            ..blendMode = stroke.erase ? BlendMode.clear : BlendMode.srcOver
            ..color = color
            ..maskFilter = MaskFilter.blur(
              BlurStyle.normal,
              math.max(1.5, r * 0.16),
            ),
        );
      } else {
        final path = Path()
          ..moveTo(
            stroke.points.first.dx * size.width,
            stroke.points.first.dy * size.height,
          );
        for (var i = 1; i < stroke.points.length; i++) {
          path.lineTo(
            stroke.points[i].dx * size.width,
            stroke.points[i].dy * size.height,
          );
        }
        canvas.drawPath(path, paint);
      }
    }
  }

  /// Translucent ruby highlight drawn ONLY while the user is actively painting
  /// in 3D Depth Brush mode inside the Studio stage.
  static void paintDepthBrushEditorHighlight(
    Canvas canvas,
    Size size,
    List<CustomDepthBrushStroke> strokes,
  ) {
    if (strokes.isEmpty || size.width <= 0 || size.height <= 0) return;
    canvas.saveLayer(
      Offset.zero & size,
      Paint()..color = const Color(0x66FFFFFF),
    );
    _paintBrushMaskShape(canvas, size, strokes, const Color(0xFFFF453A));
    canvas.restore();
  }

  static void paintSticker(
    Canvas canvas,
    Size size,
    CustomStickerLayer layer,
    ui.Image image,
  ) {
    final src = Rect.fromLTWH(
      0,
      0,
      image.width.toDouble(),
      image.height.toDouble(),
    );
    if (layer.fullCanvas) {
      canvas.drawImageRect(
        image,
        src,
        Offset.zero & size,
        Paint()
          ..filterQuality = FilterQuality.high
          ..color = Color.fromRGBO(255, 255, 255, layer.opacity),
      );
      return;
    }
    final center = Offset(layer.x * size.width, layer.y * size.height);
    final targetW = layer.size * size.width;
    final aspect = image.width / math.max(1, image.height);
    final drawW = aspect >= 1.0 ? targetW : targetW * aspect;
    final drawH = aspect >= 1.0 ? targetW / aspect : targetW;
    final dst = Rect.fromCenter(center: Offset.zero, width: drawW, height: drawH);

    canvas.save();
    canvas.translate(center.dx, center.dy);
    canvas.rotate(layer.rotationDeg * math.pi / 180);

    if (layer.dropShadow) {
      final shadowPaint = Paint()
        ..colorFilter = ColorFilter.mode(
          Color.fromRGBO(0, 0, 0, (0.45 * layer.opacity).clamp(0.0, 1.0)),
          BlendMode.srcIn,
        )
        ..maskFilter = MaskFilter.blur(BlurStyle.normal, size.width * 0.022);
      canvas.drawImageRect(
        image,
        src,
        dst.shift(Offset(0, size.height * 0.012)),
        shadowPaint,
      );
    }

    canvas.drawImageRect(
      image,
      src,
      dst,
      Paint()
        ..filterQuality = FilterQuality.high
        ..color = Color.fromRGBO(255, 255, 255, layer.opacity),
    );
    canvas.restore();
  }

  static void paintComplicationPods(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
  ) {
    const family = 'bundle:com.apple.NTKParmesanFaceBundle';
    final frames = NativeComplicationVisuals.isLoaded
        ? NativeComplicationVisuals.slotFrames(family, {
            'position': design.timePositionToken,
            'typeface': design.typeface,
            'style': design.photoStyle,
          })
        : const <String, NativeSlotRect>{};

    final podColor = design.complicationPodColor;
    for (final slot in const ['top', 'bottom']) {
      final comp = design.photosComplications[slot];
      if (comp == null || comp.isEmpty) continue;
      final nr = frames[slot];
      final rawRect = nr != null
          ? Rect.fromLTWH(
              nr.nx * size.width - size.width * 0.024,
              nr.ny * size.height - size.height * 0.008,
              nr.nw * size.width + size.width * 0.048,
              nr.nh * size.height + size.height * 0.016,
            )
          : Rect.fromLTWH(
              size.width * (0.2891 - 0.024),
              size.height * ((slot == 'top' ? 0.05447 : 0.8677) - 0.008),
              size.width * (0.4218 + 0.048),
              size.height * (0.06615 + 0.016),
            );
      final rect = Rect.fromLTRB(
        rawRect.left.clamp(size.width * 0.02, size.width * 0.96),
        rawRect.top.clamp(size.height * 0.015, size.height * 0.96),
        rawRect.right.clamp(size.width * 0.04, size.width * 0.98),
        rawRect.bottom.clamp(size.height * 0.04, size.height * 0.985),
      );
      final rr = RRect.fromRectAndRadius(
        rect,
        Radius.circular(rect.height * 0.48),
      );
      switch (design.complicationPodStyle) {
        case CustomComplicationPodStyle.none:
          break;
        case CustomComplicationPodStyle.frostedGlass:
          canvas.drawRRect(rr, Paint()..color = const Color(0x6612141C));
          canvas.drawRRect(
            rr,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = size.width * 0.005
              ..color = podColor.withValues(alpha: 0.42),
          );
        case CustomComplicationPodStyle.neonOutline:
          canvas.drawRRect(rr, Paint()..color = const Color(0x7806080E));
          canvas.drawRRect(
            rr,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = size.width * 0.015
              ..color = podColor.withValues(alpha: 0.42)
              ..maskFilter = MaskFilter.blur(
                BlurStyle.normal,
                size.width * 0.014,
              ),
          );
          canvas.drawRRect(
            rr,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = size.width * 0.007
              ..color = podColor,
          );
        case CustomComplicationPodStyle.metallicRing:
          canvas.drawRRect(rr, Paint()..color = const Color(0x700A0A0D));
          canvas.drawRRect(
            rr,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = size.width * 0.008
              ..shader = ui.Gradient.linear(
                rect.topLeft,
                rect.bottomRight,
                [
                  podColor.withValues(alpha: 0.9),
                  podColor.withValues(alpha: 0.35),
                  podColor.withValues(alpha: 0.9),
                ],
                const [0.0, 0.5, 1.0],
              ),
          );
        case CustomComplicationPodStyle.tacticalHud:
          canvas.drawRect(rect, Paint()..color = const Color(0x5A040A06));
          final arm = rect.height * 0.36;
          final sp = Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.008
            ..color = podColor;
          for (final (ox, oy, sx, sy) in [
            (rect.left, rect.top, 1.0, 1.0),
            (rect.right, rect.top, -1.0, 1.0),
            (rect.left, rect.bottom, 1.0, -1.0),
            (rect.right, rect.bottom, -1.0, -1.0),
          ]) {
            canvas.drawPath(
              Path()
                ..moveTo(ox + sx * arm, oy)
                ..lineTo(ox, oy)
                ..lineTo(ox, oy + sy * arm),
              sp,
            );
          }
      }
    }
  }

  /// Paints a live 12-wedge mirror Kaleidoscope preview + Apple Watch analog
  /// hands for `CustomFaceEngine.kaleidoscopeStudio`.
  static void paintKaleidoscopePreview(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    double crownAngleRad = 0.0,
    required void Function(Canvas canvas, Size size) paintBaseArtwork,
  }) {
    if (size.width <= 0 || size.height <= 0) return;
    final rect = Offset.zero & size;
    canvas.drawRect(rect, Paint()..color = const Color(0xFF000000));

    final center = rect.center;
    final radius = switch (design.kaleidoscopeStyle) {
      'fullscreen facet' => size.longestSide * 0.72,
      'faceted' => size.width * 0.48,
      'limit' => size.width * 0.44,
      _ => size.width * 0.47,
    };

    canvas.save();
    if (design.kaleidoscopeStyle != 'fullscreen facet') {
      final clip = Path()
        ..addOval(Rect.fromCircle(center: center, radius: radius));
      canvas.clipPath(clip);
    }

    const wedges = 12;
    final wedgeAngle = (math.pi * 2) / wedges;
    for (var i = 0; i < wedges; i++) {
      canvas.save();
      canvas.translate(center.dx, center.dy);
      canvas.rotate(i * wedgeAngle + crownAngleRad);
      if (i.isOdd) canvas.scale(1.0, -1.0);
      final wedgePath = Path()
        ..moveTo(0, 0)
        ..lineTo(radius * 1.4, -radius * 1.4 * math.tan(wedgeAngle / 2) - 1.5)
        ..lineTo(radius * 1.4, radius * 1.4 * math.tan(wedgeAngle / 2) + 1.5)
        ..close();
      canvas.clipPath(wedgePath);
      canvas.translate(-size.width * 0.5, -size.height * 0.5);
      canvas.translate(
        math.cos(crownAngleRad * 1.7) * size.width * 0.14,
        math.sin(crownAngleRad * 1.3) * size.height * 0.14,
      );
      paintBaseArtwork(canvas, size);
      canvas.restore();
    }

    if (design.kaleidoscopeStyle == 'limit') {
      final rosette = Paint()
        ..shader = ui.Gradient.radial(
          center,
          radius,
          [const Color(0x00000000), const Color(0xB8000000)],
          const [0.68, 1.0],
        );
      canvas.drawCircle(center, radius, rosette);
    } else if (design.kaleidoscopeStyle == 'faceted') {
      canvas.drawCircle(
        center,
        radius,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.width * 0.012
          ..color = const Color(0x33FFFFFF),
      );
    }
    canvas.restore();

    _paintAnalogHands(canvas, size);
  }

  static void _paintAnalogHands(Canvas canvas, Size size) {
    final c = Offset(size.width / 2, size.height / 2);
    final r = size.width * 0.44;

    void drawHand(
      double angleDeg,
      double length,
      double width,
      double stemLen,
    ) {
      final rad = (angleDeg - 90) * math.pi / 180;
      final dir = Offset(math.cos(rad), math.sin(rad));
      canvas.drawLine(
        c + const Offset(0, 1.5),
        c + dir * length + const Offset(0, 1.5),
        Paint()
          ..color = const Color(0x66000000)
          ..strokeWidth = width
          ..strokeCap = StrokeCap.round,
      );
      canvas.drawLine(
        c,
        c + dir * stemLen,
        Paint()
          ..color = const Color(0xFFFFFFFF)
          ..strokeWidth = width * 0.35
          ..strokeCap = StrokeCap.round,
      );
      canvas.drawLine(
        c + dir * stemLen,
        c + dir * length,
        Paint()
          ..color = const Color(0xFFFFFFFF)
          ..strokeWidth = width
          ..strokeCap = StrokeCap.round,
      );
    }

    drawHand(304.5, r * 0.56, size.width * 0.046, r * 0.14);
    drawHand(54.0, r * 0.88, size.width * 0.044, r * 0.14);

    canvas.drawLine(
      c + Offset(0, -r * 0.18),
      c + Offset(0, r * 0.94),
      Paint()
        ..color = const Color(0xFFEAEAEA)
        ..strokeWidth = size.width * 0.01
        ..strokeCap = StrokeCap.round,
    );
    canvas.drawCircle(
      c,
      size.width * 0.028,
      Paint()..color = const Color(0xFFFFFFFF),
    );
    canvas.drawCircle(
      c,
      size.width * 0.012,
      Paint()..color = const Color(0xFF222222),
    );
  }
}

import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';

/// Typography renderer for simulated watchOS 26.2 Parmesan digital clocks and
/// straight or curved dial text layers (with optional pill backdrops, gradient
/// fills, strokes, and glow).
abstract final class CustomFaceTextPainter {
  /// Paints the simulated live watchOS 26.2 clock inside the Studio preview
  /// using the exact normalized rects from `NTKParmesanTimeLayout`.
  static void paintSimulatedParmesanClock(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    String hours = '10',
    String minutes = '09',
  }) {
    if (size.width <= 0 || size.height <= 0) return;
    final spec = design.timeLayoutSpec;
    final nr = spec.normalizedRect;
    var box = Rect.fromLTWH(
      nr.left * size.width,
      nr.top * size.height,
      nr.width * size.width,
      nr.height * size.height,
    );
    final hasTopComp = design.photosComplications['top']?.isNotEmpty == true;
    final hasBottomComp =
        design.photosComplications['bottom']?.isNotEmpty == true;
    final minTop = hasTopComp ? size.height * 0.142 : 0.0;
    final maxBottom = hasBottomComp ? size.height * 0.858 : size.height;
    if (spec.stacked) {
      final top = math.max(box.top, minTop);
      final bottom = math.min(box.bottom, maxBottom);
      if (bottom > top + size.height * 0.20) {
        box = Rect.fromLTRB(box.left, top, box.right, bottom);
      }
    } else {
      if (box.top < minTop) {
        box = box.shift(Offset(0, minTop - box.top));
      }
      if (box.bottom > maxBottom) {
        box = box.shift(Offset(0, maxBottom - box.bottom));
      }
    }

    final color = StudioTimeColorOption.previewColorFor(design.timeColorToken);
    final isGlass = design.timeColorToken.startsWith('time.glass');

    final fontFamily = switch (design.typeface) {
      'classic' => 'Georgia',
      'rounded' => '.SF UI Rounded',
      _ => null,
    };
    final fontWeight = switch (design.typeface) {
      'classic' => FontWeight.w500,
      'rounded' => FontWeight.w700,
      _ => FontWeight.w600,
    };

    final shadows = <Shadow>[
      Shadow(
        color: isGlass ? const Color(0x66000000) : const Color(0x55000000),
        blurRadius: size.width * 0.03,
        offset: Offset(0, size.height * 0.008),
      ),
    ];

    if (spec.stacked) {
      final fontSize = box.height * 0.49;
      final style = TextStyle(
        color: color,
        fontSize: fontSize,
        fontWeight: fontWeight,
        fontFamily: fontFamily,
        height: 0.88,
        letterSpacing: -fontSize * 0.04,
        shadows: shadows,
        fontFeatures: const [ui.FontFeature.tabularFigures()],
      );
      final align = spec.alignment == 0 ? TextAlign.left : TextAlign.right;
      _drawAlignedText(
        canvas,
        hours,
        style,
        Rect.fromLTWH(box.left, box.top, box.width, box.height * 0.50),
        align,
      );
      _drawAlignedText(
        canvas,
        minutes,
        style,
        Rect.fromLTWH(
          box.left,
          box.top + box.height * 0.48,
          box.width,
          box.height * 0.50,
        ),
        align,
      );
    } else {
      final fontSize = box.height * (spec.scale == 2 ? 0.82 : 0.78);
      final style = TextStyle(
        color: color,
        fontSize: fontSize,
        fontWeight: fontWeight,
        fontFamily: fontFamily,
        height: 1.0,
        letterSpacing: -fontSize * 0.03,
        shadows: shadows,
        fontFeatures: const [ui.FontFeature.tabularFigures()],
      );
      final align = spec.scale == 0 ? TextAlign.right : TextAlign.center;
      _drawAlignedText(canvas, '$hours:$minutes', style, box, align);
    }
  }

  static void _drawAlignedText(
    Canvas canvas,
    String text,
    TextStyle style,
    Rect box,
    TextAlign align,
  ) {
    final tp = TextPainter(
      text: TextSpan(text: text, style: style),
      textAlign: align,
      textDirection: TextDirection.ltr,
      maxLines: 1,
    )..layout(minWidth: box.width, maxWidth: box.width * 1.15);
    final dy = box.top + (box.height - tp.height) * 0.5;
    final dx = switch (align) {
      TextAlign.right => box.right - tp.width,
      TextAlign.center => box.left + (box.width - tp.width) * 0.5,
      _ => box.left,
    };
    tp.paint(canvas, Offset(dx, dy));
  }

  static void paintTextLayer(Canvas canvas, Size size, CustomTextLayer layer) {
    final scale = size.width / 211.0;
    final label = layer.uppercase ? layer.text.toUpperCase() : layer.text;
    final fontSize = layer.fontSize * scale;
    final fontFamily = switch (layer.fontStyle) {
      CustomTextFontStyle.serif => 'Georgia',
      CustomTextFontStyle.mono => 'monospace',
      CustomTextFontStyle.condensed => null,
      CustomTextFontStyle.sans => null,
    };
    final effectiveSpacing = layer.fontStyle == CustomTextFontStyle.condensed
        ? math.max(0.0, layer.letterSpacing * 0.45) * scale
        : layer.letterSpacing * scale;

    final baseColor = layer.color.withValues(alpha: layer.opacity);
    final shadows = [
      Shadow(
        color: layer.glow
            ? baseColor.withValues(alpha: 0.72)
            : Color.fromRGBO(0, 0, 0, 0.55 * layer.opacity),
        blurRadius: (layer.glow ? 8.0 : 3.0) * scale,
      ),
    ];

    if (layer.arcMode != CustomTextArcMode.none) {
      _paintCurvedText(
        canvas,
        size,
        label,
        layer,
        fontSize,
        fontFamily,
        effectiveSpacing,
        baseColor,
        shadows,
        scale,
      );
      return;
    }

    final baseStyle = TextStyle(
      color: baseColor,
      fontSize: fontSize,
      fontFamily: fontFamily,
      fontWeight: layer.bold ? FontWeight.w700 : FontWeight.w500,
      letterSpacing: effectiveSpacing,
      shadows: shadows,
    );
    final measuredTp = TextPainter(
      text: TextSpan(text: label, style: baseStyle),
      textAlign: TextAlign.center,
      textDirection: TextDirection.ltr,
      maxLines: 2,
    )..layout(maxWidth: size.width * 0.86);

    final tp = layer.gradientEndColor == null
        ? measuredTp
        : (TextPainter(
            text: TextSpan(
              text: label,
              style: TextStyle(
                foreground: Paint()
                  ..shader = ui.Gradient.linear(
                    Offset.zero,
                    Offset(
                      math.max(1.0, measuredTp.width),
                      math.max(1.0, measuredTp.height),
                    ),
                    [
                      baseColor,
                      layer.gradientEndColor!.withValues(alpha: layer.opacity),
                    ],
                  ),
                fontSize: fontSize,
                fontFamily: fontFamily,
                fontWeight: layer.bold ? FontWeight.w700 : FontWeight.w500,
                letterSpacing: effectiveSpacing,
                shadows: shadows,
              ),
            ),
            textAlign: TextAlign.center,
            textDirection: TextDirection.ltr,
            maxLines: 2,
          )..layout(maxWidth: size.width * 0.86));

    final center = Offset(layer.x * size.width, layer.y * size.height);
    canvas.save();
    canvas.translate(center.dx, center.dy);
    if (layer.rotationDeg.abs() > 0.1) {
      canvas.rotate(layer.rotationDeg * math.pi / 180);
    }

    final topLeft = Offset(-tp.width / 2, -tp.height / 2);
    if (layer.pillBackground) {
      final padH = 8.0 * scale;
      final padV = 3.5 * scale;
      final pill = RRect.fromRectAndRadius(
        Rect.fromLTWH(
          topLeft.dx - padH,
          topLeft.dy - padV,
          tp.width + padH * 2,
          tp.height + padV * 2,
        ),
        Radius.circular(100 * scale),
      );
      canvas.drawRRect(pill, Paint()..color = const Color(0xB8090B12));
      canvas.drawRRect(
        pill,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 1.1 * scale
          ..color = baseColor.withValues(alpha: 0.65),
      );
    }

    canvas.translate(topLeft.dx, topLeft.dy);
    if (layer.strokeWidth > 0.1) {
      final strokeTp = TextPainter(
        text: TextSpan(
          text: label,
          style: TextStyle(
            fontSize: fontSize,
            fontFamily: fontFamily,
            fontWeight: layer.bold ? FontWeight.w700 : FontWeight.w500,
            letterSpacing: effectiveSpacing,
            foreground: Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = layer.strokeWidth * scale
              ..color = layer.strokeColor.withValues(alpha: layer.opacity),
          ),
        ),
        textAlign: TextAlign.center,
        textDirection: TextDirection.ltr,
        maxLines: 2,
      )..layout(maxWidth: size.width * 0.86);
      strokeTp.paint(canvas, Offset.zero);
    }

    tp.paint(canvas, Offset.zero);
    canvas.restore();
  }

  /// Visual center point of a curved text inscription along its dial arc.
  static Offset curvedTextAnchor(Size size, CustomTextLayer layer) {
    final radius = layer.arcRadius * size.width;
    final baseAngle = layer.arcMode == CustomTextArcMode.topArc
        ? -math.pi / 2
        : math.pi / 2;
    final angle = baseAngle + layer.rotationDeg * math.pi / 180;
    return Offset(size.width * 0.5, size.height * 0.5) +
        Offset(math.cos(angle) * radius, math.sin(angle) * radius);
  }

  /// Renders Rolex / Omega style curved bezel inscription along top or bottom arc.
  static void _paintCurvedText(
    Canvas canvas,
    Size size,
    String text,
    CustomTextLayer layer,
    double fontSize,
    String? fontFamily,
    double effectiveSpacing,
    Color baseColor,
    List<Shadow> shadows,
    double scale,
  ) {
    final glyphs = text.characters.toList();
    if (glyphs.isEmpty) return;
    final radius = math.max(12.0, layer.arcRadius * size.width);
    final isTop = layer.arcMode == CustomTextArcMode.topArc;
    final pivot = Offset(size.width * 0.5, size.height * 0.5);
    final endColor = layer.gradientEndColor?.withValues(alpha: layer.opacity);

    final glyphPainters = <TextPainter>[];
    final strokePainters = <TextPainter?>[];
    final advances = <double>[];
    var totalArcLen = 0.0;

    for (var i = 0; i < glyphs.length; i++) {
      final t = glyphs.length <= 1 ? 0.0 : i / (glyphs.length - 1);
      final glyphColor = endColor != null
          ? Color.lerp(baseColor, endColor, t)!
          : baseColor;
      final tp = TextPainter(
        text: TextSpan(
          text: glyphs[i],
          style: TextStyle(
            color: glyphColor,
            fontSize: fontSize,
            fontFamily: fontFamily,
            fontWeight: layer.bold ? FontWeight.w700 : FontWeight.w500,
            shadows: shadows,
          ),
        ),
        textDirection: TextDirection.ltr,
      )..layout();
      glyphPainters.add(tp);
      if (layer.strokeWidth > 0.1) {
        strokePainters.add(
          TextPainter(
            text: TextSpan(
              text: glyphs[i],
              style: TextStyle(
                fontSize: fontSize,
                fontFamily: fontFamily,
                fontWeight: layer.bold ? FontWeight.w700 : FontWeight.w500,
                foreground: Paint()
                  ..style = PaintingStyle.stroke
                  ..strokeWidth = layer.strokeWidth * scale
                  ..color = layer.strokeColor.withValues(alpha: layer.opacity),
              ),
            ),
            textDirection: TextDirection.ltr,
          )..layout(),
        );
      } else {
        strokePainters.add(null);
      }
      final adv = math.max(fontSize * 0.28, tp.width) + effectiveSpacing;
      advances.add(adv);
      totalArcLen += adv;
    }

    final maxArcLen = radius * math.pi * 1.65;
    final compress = totalArcLen > maxArcLen && totalArcLen > 0
        ? maxArcLen / totalArcLen
        : 1.0;
    final totalSweep = (totalArcLen * compress) / radius;
    final centerAngle =
        (isTop ? -math.pi / 2 : math.pi / 2) +
        layer.rotationDeg * math.pi / 180;

    var cursor = -totalSweep / 2;
    for (var i = 0; i < glyphs.length; i++) {
      final stepAngle = (advances[i] * compress) / radius;
      final midOffset = cursor + stepAngle / 2;
      cursor += stepAngle;
      final angle = isTop ? centerAngle + midOffset : centerAngle - midOffset;
      final pos =
          pivot + Offset(math.cos(angle) * radius, math.sin(angle) * radius);

      canvas.save();
      canvas.translate(pos.dx, pos.dy);
      canvas.rotate(isTop ? angle + math.pi / 2 : angle - math.pi / 2);
      final stp = strokePainters[i];
      if (stp != null) {
        stp.paint(canvas, Offset(-stp.width / 2, -stp.height / 2));
      }
      final tp = glyphPainters[i];
      tp.paint(canvas, Offset(-tp.width / 2, -tp.height / 2));
      canvas.restore();
    }
  }
}

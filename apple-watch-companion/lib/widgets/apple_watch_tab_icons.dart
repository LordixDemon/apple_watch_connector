import 'dart:math' as math;
import 'package:flutter/cupertino.dart';

/// Authentic iOS Watch.app bottom tab bar silhouette icon (front watch face).
class AppleWatchTabIcon extends StatelessWidget {
  final Color? color;
  final double size;
  const AppleWatchTabIcon({super.key, this.color, this.size = 24});

  @override
  Widget build(BuildContext context) {
    final resolvedColor =
        color ?? IconTheme.of(context).color ?? CupertinoColors.white;
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _AppleWatchGlyphPainter(resolvedColor)),
    );
  }
}

/// Authentic iOS 26.2 `applewatch.side.right` glyph used for the "My Watch" tab:
/// rounded side profile of the watch case with curved sport loop band.
class AppleWatchSideTabIcon extends StatelessWidget {
  final Color? color;
  final double size;
  const AppleWatchSideTabIcon({super.key, this.color, this.size = 25});

  @override
  Widget build(BuildContext context) {
    final resolvedColor =
        color ?? IconTheme.of(context).color ?? CupertinoColors.white;
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _AppleWatchSidePainter(resolvedColor)),
    );
  }
}

/// Authentic iOS 26.2 `activity.rings.closed` glyph used for Fitness & Health tab.
class ActivityRingsTabIcon extends StatelessWidget {
  final Color? color;
  final double size;
  const ActivityRingsTabIcon({super.key, this.color, this.size = 25});

  @override
  Widget build(BuildContext context) {
    final resolvedColor =
        color ?? IconTheme.of(context).color ?? CupertinoColors.white;
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _ActivityRingsGlyphPainter(resolvedColor)),
    );
  }
}

class _AppleWatchSidePainter extends CustomPainter {
  final Color color;
  final Paint _bandStroke;
  final Paint _caseFill;
  final Paint _innerCut;

  _AppleWatchSidePainter(this.color)
    : _bandStroke = Paint()
        ..color = color
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round,
      _caseFill = Paint()
        ..color = color
        ..style = PaintingStyle.fill,
      _innerCut = Paint()
        ..color = CupertinoColors.black.withValues(alpha: 0.35)
        ..style = PaintingStyle.fill;

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;

    // Curved strap loop (right 270 deg oval)
    _bandStroke.strokeWidth = w * 0.085;

    final loopRect = Rect.fromLTWH(w * 0.24, h * 0.14, w * 0.62, h * 0.72);
    canvas.drawArc(
      loopRect,
      -math.pi * 0.62,
      math.pi * 1.24,
      false,
      _bandStroke,
    );

    // Watch case profile on left
    final caseRect = Rect.fromLTWH(w * 0.15, h * 0.23, w * 0.22, h * 0.54);
    canvas.drawRRect(
      RRect.fromRectAndRadius(caseRect, Radius.circular(w * 0.09)),
      _caseFill,
    );

    // Inner display bevel highlight cut
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(w * 0.19, h * 0.30, w * 0.10, h * 0.40),
        Radius.circular(w * 0.045),
      ),
      _innerCut,
    );

    // Subtle Digital Crown on outer left edge
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(w * 0.09, h * 0.37, w * 0.07, h * 0.15),
        Radius.circular(w * 0.03),
      ),
      _caseFill,
    );
  }

  @override
  bool shouldRepaint(_AppleWatchSidePainter oldDelegate) =>
      oldDelegate.color != color;
}

class _ActivityRingsGlyphPainter extends CustomPainter {
  final Color color;
  final Paint _ringPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeCap = StrokeCap.round;

  _ActivityRingsGlyphPainter(this.color);

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final maxR = math.min(size.width, size.height) * 0.44;
    final strokeW = math.min(size.width, size.height) * 0.095;
    final gap = strokeW * 1.38;

    _ringPaint.strokeWidth = strokeW;
    for (var i = 0; i < 3; i++) {
      final r = maxR - i * gap;
      if (r <= 1.2) continue;
      _ringPaint.color = color.withValues(alpha: 1.0 - i * 0.12);
      canvas.drawCircle(center, r, _ringPaint);
    }
  }

  @override
  bool shouldRepaint(_ActivityRingsGlyphPainter oldDelegate) =>
      oldDelegate.color != color;
}

class _AppleWatchGlyphPainter extends CustomPainter {
  final Color color;
  final Paint _fillPaint;
  final Paint _innerPaint;

  _AppleWatchGlyphPainter(this.color)
    : _fillPaint = Paint()
        ..color = color
        ..style = PaintingStyle.fill,
      _innerPaint = Paint()
        ..color = CupertinoColors.black.withValues(alpha: 0.45)
        ..style = PaintingStyle.stroke
        ..strokeCap = StrokeCap.round;

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;

    // Top & bottom watch strap stubs
    final strapW = w * 0.36;
    final strapX = (w - strapW) / 2;
    canvas.drawRRect(
      RRect.fromRectAndCorners(
        Rect.fromLTWH(strapX, h * 0.06, strapW, h * 0.14),
        topLeft: Radius.circular(w * 0.08),
        topRight: Radius.circular(w * 0.08),
      ),
      _fillPaint,
    );
    canvas.drawRRect(
      RRect.fromRectAndCorners(
        Rect.fromLTWH(strapX, h * 0.80, strapW, h * 0.14),
        bottomLeft: Radius.circular(w * 0.08),
        bottomRight: Radius.circular(w * 0.08),
      ),
      _fillPaint,
    );

    // Watch body rounded rectangle
    final bodyRect = Rect.fromLTWH(w * 0.22, h * 0.18, w * 0.56, h * 0.64);
    final bodyRRect = RRect.fromRectAndRadius(
      bodyRect,
      Radius.circular(w * 0.15),
    );
    canvas.drawRRect(bodyRRect, _fillPaint);

    // Subtle Digital Crown nub on right
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(w * 0.78, h * 0.34, w * 0.075, h * 0.15),
        Radius.circular(w * 0.03),
      ),
      _fillPaint,
    );

    // Inner watch dial cutout using dark stroke for legibility
    _innerPaint.strokeWidth = w * 0.06;
    final center = bodyRect.center;
    canvas.drawLine(
      center,
      Offset(center.dx, center.dy - bodyRect.height * 0.2),
      _innerPaint,
    );
    canvas.drawLine(
      center,
      Offset(
        center.dx + bodyRect.width * 0.18,
        center.dy + bodyRect.height * 0.08,
      ),
      _innerPaint,
    );
  }

  @override
  bool shouldRepaint(_AppleWatchGlyphPainter oldDelegate) =>
      oldDelegate.color != color;
}

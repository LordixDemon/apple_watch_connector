import 'package:flutter/cupertino.dart';

/// Authentic iOS Watch.app bottom tab bar silhouette icon for "My Watch".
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

class _AppleWatchGlyphPainter extends CustomPainter {
  final Color color;
  const _AppleWatchGlyphPainter(this.color);

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    final fill = Paint()
      ..color = color
      ..style = PaintingStyle.fill;

    // Top & bottom watch strap stubs
    final strapW = w * 0.36;
    final strapX = (w - strapW) / 2;
    canvas.drawRRect(
      RRect.fromRectAndCorners(
        Rect.fromLTWH(strapX, h * 0.06, strapW, h * 0.14),
        topLeft: Radius.circular(w * 0.08),
        topRight: Radius.circular(w * 0.08),
      ),
      fill,
    );
    canvas.drawRRect(
      RRect.fromRectAndCorners(
        Rect.fromLTWH(strapX, h * 0.80, strapW, h * 0.14),
        bottomLeft: Radius.circular(w * 0.08),
        bottomRight: Radius.circular(w * 0.08),
      ),
      fill,
    );

    // Watch body rounded rectangle
    final bodyRect = Rect.fromLTWH(w * 0.22, h * 0.18, w * 0.56, h * 0.64);
    final bodyRRect = RRect.fromRectAndRadius(
      bodyRect,
      Radius.circular(w * 0.15),
    );
    canvas.drawRRect(bodyRRect, fill);

    // Subtle Digital Crown nub on right
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(w * 0.78, h * 0.34, w * 0.075, h * 0.15),
        Radius.circular(w * 0.03),
      ),
      fill,
    );

    // Inner watch dial cutout using dark stroke for legibility
    final innerPaint = Paint()
      ..color = CupertinoColors.black.withValues(alpha: 0.45)
      ..style = PaintingStyle.stroke
      ..strokeWidth = w * 0.06
      ..strokeCap = StrokeCap.round;
    final center = bodyRect.center;
    canvas.drawLine(
      center,
      Offset(center.dx, center.dy - bodyRect.height * 0.2),
      innerPaint,
    );
    canvas.drawLine(
      center,
      Offset(center.dx + bodyRect.width * 0.18, center.dy + bodyRect.height * 0.08),
      innerPaint,
    );
  }

  @override
  bool shouldRepaint(_AppleWatchGlyphPainter oldDelegate) =>
      oldDelegate.color != color;
}

import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../models/health_dashboard.dart';
import '../../theme/health_colors.dart';
import '../../theme/ios_colors.dart';

/// Topographic mini-map route trace painter for outdoor workouts with GPS tracks.
class WorkoutRoutePainter extends CustomPainter {
  final List<WorkoutRoutePoint> points;

  final Paint _gridPaint = Paint()
    ..color = HealthColors.routeMapGrid
    ..strokeWidth = 0.6;
  final Paint _glowPaint = Paint()
    ..color = IosColors.activityGreen.withValues(alpha: 0.30)
    ..style = PaintingStyle.stroke
    ..strokeWidth = 6.0
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _linePaint = Paint()
    ..color = IosColors.activityGreen
    ..style = PaintingStyle.stroke
    ..strokeWidth = 2.4
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _strokePaint = Paint()
    ..color = HealthColors.routeMarkerStroke
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.2;
  final Paint _startDotPaint = Paint()..color = IosColors.systemGreen;
  final Paint _endDotPaint = Paint()..color = IosColors.activityRed;
  final Path _routePath = Path();

  WorkoutRoutePainter({required this.points});

  @override
  void paint(Canvas canvas, Size size) {
    if (points.length < 2 || size.width <= 0 || size.height <= 0) return;

    for (var i = 1; i < 4; i++) {
      final y = size.height * i / 4.0;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), _gridPaint);
    }
    for (var i = 1; i < 6; i++) {
      final x = size.width * i / 6.0;
      canvas.drawLine(Offset(x, 0), Offset(x, size.height), _gridPaint);
    }

    var minLat = points.first.latitude;
    var maxLat = points.first.latitude;
    var minLon = points.first.longitude;
    var maxLon = points.first.longitude;
    for (final p in points) {
      if (p.latitude < minLat) minLat = p.latitude;
      if (p.latitude > maxLat) maxLat = p.latitude;
      if (p.longitude < minLon) minLon = p.longitude;
      if (p.longitude > maxLon) maxLon = p.longitude;
    }

    final midLatRad = ((minLat + maxLat) * 0.5) * math.pi / 180.0;
    final lonScale = math.cos(midLatRad).abs().clamp(0.15, 1.0);
    final rawW = math.max(1e-6, (maxLon - minLon) * lonScale);
    final rawH = math.max(1e-6, maxLat - minLat);

    const pad = 14.0;
    final availW = math.max(1.0, size.width - pad * 2);
    final availH = math.max(1.0, size.height - pad * 2);
    final scale = math.min(availW / rawW, availH / rawH);
    final offsetX = (size.width - rawW * scale) / 2.0;
    final offsetY = (size.height - rawH * scale) / 2.0;

    Offset project(WorkoutRoutePoint pt) {
      final x = offsetX + (pt.longitude - minLon) * lonScale * scale;
      final y = offsetY + (maxLat - pt.latitude) * scale;
      return Offset(x, y);
    }

    _routePath.reset();
    Offset? firstPt;
    Offset? lastPt;
    for (var i = 0; i < points.length; i++) {
      final o = project(points[i]);
      if (i == 0) {
        _routePath.moveTo(o.dx, o.dy);
        firstPt = o;
      } else {
        _routePath.lineTo(o.dx, o.dy);
      }
      lastPt = o;
    }

    canvas.drawPath(_routePath, _glowPaint);
    canvas.drawPath(_routePath, _linePaint);

    if (firstPt != null) {
      canvas.drawCircle(firstPt, 4.5, _startDotPaint);
      canvas.drawCircle(firstPt, 4.5, _strokePaint);
    }
    if (lastPt != null) {
      canvas.drawCircle(lastPt, 4.5, _endDotPaint);
      canvas.drawCircle(lastPt, 4.5, _strokePaint);
    }
  }

  @override
  bool shouldRepaint(covariant WorkoutRoutePainter oldDelegate) =>
      oldDelegate.points != points;
}

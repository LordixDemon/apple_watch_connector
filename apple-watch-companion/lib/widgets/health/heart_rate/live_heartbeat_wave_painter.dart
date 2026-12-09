import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../../theme/health_colors.dart';
import '../../../theme/ios_colors.dart';

/// Live monitor visual mode driven strictly by observed Watch telemetry freshness.
enum HeartbeatWaveMode { liveBeat, listening, idle }

/// Evaluates a realistic dual-peak cardiac lub-dub systolic scale pulse.
double lubDubScale(double t) {
  if (t < 0.14) {
    final p = t / 0.14;
    return 1.0 + 0.22 * math.sin(p * math.pi * 0.5);
  }
  if (t < 0.25) {
    final p = (t - 0.14) / 0.11;
    return 1.22 - 0.17 * p;
  }
  if (t < 0.36) {
    final p = (t - 0.25) / 0.11;
    return 1.05 + 0.09 * math.sin(p * math.pi);
  }
  if (t < 0.52) {
    final p = (t - 0.36) / 0.16;
    return 1.05 - 0.05 * p;
  }
  return 1.0;
}

/// Real-time scrolling cardiac monitor trace locked mathematically to live BPM.
class LiveHeartbeatWavePainter extends CustomPainter {
  final HeartbeatWaveMode mode;
  final double bpm;
  final Animation<double>? waveAnimation;
  final double _fixedPhase;

  final Paint _fineGridPaint = Paint()
    ..color = HealthColors.ecgGridFine
    ..strokeWidth = 0.55;
  final Paint _majorGridPaint = Paint()
    ..color = HealthColors.ecgGridMajor
    ..strokeWidth = 0.85;
  final Paint _baselinePaint = Paint()
    ..color = IosColors.systemPink.withValues(alpha: 0.34)
    ..strokeWidth = 1.4;
  final Paint _glowPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 4.2
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _strokePaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.9
    ..strokeCap = StrokeCap.round
    ..strokeJoin = StrokeJoin.round;
  final Paint _cursorHaloPaint = Paint();
  final Paint _cursorCorePaint = Paint()..color = IosColors.label;
  final Path _tracePath = Path();

  LiveHeartbeatWavePainter({
    required this.mode,
    required this.bpm,
    this.waveAnimation,
    double phase = 0.0,
  }) : _fixedPhase = phase,
       super(repaint: waveAnimation);

  double get phase => waveAnimation?.value ?? _fixedPhase;

  static double _cardiacSample(double cycleT) {
    // Realistic Lead-I P-QRS-T complex normalized to [-0.35, +1.0].
    double v = 0.0;
    // P wave
    final dp = (cycleT - 0.14) / 0.045;
    v += 0.14 * math.exp(-dp * dp);
    // Q dip
    final dq = (cycleT - 0.235) / 0.014;
    v -= 0.16 * math.exp(-dq * dq);
    // R spike
    final dr = (cycleT - 0.26) / 0.015;
    v += 1.00 * math.exp(-dr * dr);
    // S dip
    final ds = (cycleT - 0.295) / 0.017;
    v -= 0.28 * math.exp(-ds * ds);
    // T wave
    final dt = (cycleT - 0.47) / 0.068;
    v += 0.24 * math.exp(-dt * dt);
    return v;
  }

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 4 || size.height <= 4) return;

    const minorStep = 8.0;
    var col = 0;
    for (double x = 0; x <= size.width; x += minorStep, col++) {
      canvas.drawLine(
        Offset(x, 0),
        Offset(x, size.height),
        col % 5 == 0 ? _majorGridPaint : _fineGridPaint,
      );
    }
    var row = 0;
    for (double y = 0; y <= size.height; y += minorStep, row++) {
      canvas.drawLine(
        Offset(0, y),
        Offset(size.width, y),
        row % 5 == 0 ? _majorGridPaint : _fineGridPaint,
      );
    }

    final midY = size.height * 0.62;
    if (mode == HeartbeatWaveMode.idle) {
      canvas.drawLine(
        Offset(0, midY),
        Offset(size.width, midY),
        _baselinePaint,
      );
      return;
    }

    const windowSec = 4.0;
    final currentPhase = phase;
    final headX = currentPhase * size.width;
    final gapW = math.max(12.0, size.width * 0.045);
    final beatPeriodSec = (60.0 / bpm.clamp(30.0, 220.0));
    final amp = size.height * 0.48;

    _tracePath.reset();
    var inSegment = false;
    var hasPoints = false;
    final step = math.max(1.5, size.width / 220.0);

    for (double x = 0; x <= size.width; x += step) {
      final distAhead = (x - headX + size.width) % size.width;
      if (distAhead < gapW) {
        inSegment = false;
        continue;
      }
      final tSec = (x / size.width) * windowSec;
      final double y;
      if (mode == HeartbeatWaveMode.liveBeat) {
        final cycleT = (tSec % beatPeriodSec) / beatPeriodSec;
        y = midY - _cardiacSample(cycleT) * amp;
      } else {
        // Gentle low-amplitude searching ripple while waiting for Watch sensor.
        y =
            midY -
            math.sin((tSec * 2.4 + currentPhase * 6.283) * math.pi) *
                3.0 *
                math.exp(-((x - headX).abs() / (size.width * 0.25)));
      }
      if (!inSegment) {
        _tracePath.moveTo(x, y);
        inSegment = true;
        hasPoints = true;
      } else {
        _tracePath.lineTo(x, y);
      }
    }

    final traceColor = mode == HeartbeatWaveMode.liveBeat
        ? IosColors.systemPink
        : IosColors.systemOrange;
    _glowPaint.color = traceColor.withValues(alpha: 0.32);
    _strokePaint.color = traceColor;

    if (hasPoints) {
      canvas.drawPath(_tracePath, _glowPaint);
      canvas.drawPath(_tracePath, _strokePaint);
    }

    // Phosphor leading cursor dot at scan head.
    final headTSec = (headX / size.width) * windowSec;
    final headY = mode == HeartbeatWaveMode.liveBeat
        ? midY - _cardiacSample((headTSec % beatPeriodSec) / beatPeriodSec) * amp
        : midY;
    _cursorHaloPaint.color = traceColor.withValues(alpha: 0.35);
    canvas.drawCircle(Offset(headX, headY), 5.5, _cursorHaloPaint);
    canvas.drawCircle(Offset(headX, headY), 2.6, _cursorCorePaint);
  }

  @override
  bool shouldRepaint(covariant LiveHeartbeatWavePainter oldDelegate) =>
      oldDelegate.mode != mode ||
      oldDelegate.bpm != bpm ||
      oldDelegate.waveAnimation != waveAnimation ||
      oldDelegate._fixedPhase != _fixedPhase;
}

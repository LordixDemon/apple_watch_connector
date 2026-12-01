import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import '../models/watch_face.dart';
import '../theme/ios_colors.dart';
import 'face_rendering/activity_rings_painter.dart';
import 'face_rendering/california_painter.dart';
import 'face_rendering/chronograph_painter.dart';
import 'face_rendering/digital_dials.dart';
import 'face_rendering/hands_painter.dart';
import 'face_rendering/infograph_painter.dart';
import 'face_rendering/solar_dial_painter.dart';
import 'face_rendering/wayfinder_painter.dart';

/// Authentic 60fps vector-rendered Apple Watch face view with live animations,
/// smooth sweeping hands, dynamic solar path, animated activity rings, and Time Travel scrub.
class WatchFaceView extends StatefulWidget {
  final WatchFace face;
  final double size;
  final bool showLiveTime;
  final DateTime? displayTime;
  final double?
  scrubSeconds; // For interactive Digital Crown / Time Travel scrub
  final VoidCallback? onTap;
  final bool showBezel;

  const WatchFaceView({
    super.key,
    required this.face,
    this.size = 180,
    this.showLiveTime = false,
    this.displayTime,
    this.scrubSeconds,
    this.onTap,
    this.showBezel = true,
  });

  @override
  State<WatchFaceView> createState() => _WatchFaceViewState();
}

class _WatchFaceViewState extends State<WatchFaceView>
    with SingleTickerProviderStateMixin {
  late Ticker _ticker;
  DateTime _currentTime = DateTime.now();

  @override
  void initState() {
    super.initState();
    _currentTime = widget.displayTime ?? DateTime.now();
    _ticker = createTicker((_) {
      if (widget.showLiveTime && mounted) {
        setState(() {
          _currentTime = DateTime.now();
        });
      }
    });

    if (widget.showLiveTime) {
      _ticker.start();
    }
  }

  @override
  void didUpdateWidget(WatchFaceView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.showLiveTime != oldWidget.showLiveTime) {
      if (widget.showLiveTime) {
        _ticker.start();
      } else {
        _ticker.stop();
      }
    }
    if (widget.displayTime != null) {
      _currentTime = widget.displayTime!;
    }
  }

  @override
  void dispose() {
    _ticker.dispose();
    super.dispose();
  }

  DateTime get effectiveTime {
    var base =
        widget.displayTime ??
        (widget.showLiveTime ? _currentTime : DateTime.now());
    if (widget.scrubSeconds != null) {
      base = base.add(
        Duration(milliseconds: (widget.scrubSeconds! * 1000).toInt()),
      );
    }
    return base;
  }

  @override
  Widget build(BuildContext context) {
    final size = widget.size;
    final face = widget.face;
    final time = effectiveTime;

    return GestureDetector(
      onTap: widget.onTap,
      child: Container(
        width: size,
        height: size * 1.22, // 49mm Ultra aspect ratio (410x502)
        decoration: BoxDecoration(
          color: Colors.black,
          borderRadius: BorderRadius.circular(size * 0.22),
          border: widget.showBezel
              ? Border.all(
                  color: face.nightMode
                      ? IosColors.nightModeRed.withValues(alpha: 0.4)
                      : IosColors.watchCaseBorder,
                  width: 2.0,
                )
              : null,
          boxShadow: widget.showBezel
              ? [
                  BoxShadow(
                    color: face.nightMode
                        ? IosColors.nightModeRed.withValues(alpha: 0.2)
                        : Colors.black.withValues(alpha: 0.5),
                    blurRadius: 18,
                    spreadRadius: 2,
                    offset: const Offset(0, 4),
                  ),
                ]
              : null,
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(size * 0.22),
          child: Stack(
            alignment: Alignment.center,
            children: [
              _buildFaceDial(time),
              WatchFaceComplicationsOverlay(face: face, size: size),
              if (_isAnalogFamily(face.family)) _buildAnalogHands(time),
              IgnorePointer(
                child: Container(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topLeft,
                      end: Alignment.bottomRight,
                      colors: [
                        Colors.white.withValues(alpha: 0.05),
                        Colors.transparent,
                        Colors.black.withValues(alpha: 0.15),
                      ],
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  static bool _isAnalogFamily(WatchFaceFamily family) => switch (family) {
    WatchFaceFamily.wayfinder ||
    WatchFaceFamily.california ||
    WatchFaceFamily.chronographPro ||
    WatchFaceFamily.infograph ||
    WatchFaceFamily.solarDial ||
    WatchFaceFamily.activityAnalog => true,
    _ => false,
  };

  Widget _buildFaceDial(DateTime time) {
    final face = widget.face;
    final size = widget.size;
    final dialSize = Size(size, size * 1.22);

    return switch (face.family) {
      WatchFaceFamily.wayfinder => CustomPaint(
        size: dialSize,
        painter: WayfinderPainter(
          color: face.primaryColor,
          nightMode: face.nightMode,
          bezelStyle: face.bezelStyle,
          time: time,
        ),
      ),
      WatchFaceFamily.ultraModular => UltraModularDial(
        face: face,
        size: size,
        time: time,
      ),
      WatchFaceFamily.modular => ModularDial(
        face: face,
        size: size,
        time: time,
      ),
      WatchFaceFamily.california => CustomPaint(
        size: dialSize,
        painter: CaliforniaPainter(
          primaryColor: face.primaryColor,
          nightMode: face.nightMode,
        ),
      ),
      WatchFaceFamily.chronographPro => CustomPaint(
        size: dialSize,
        painter: ChronographPainter(
          primaryColor: face.primaryColor,
          time: time,
        ),
      ),
      WatchFaceFamily.infograph => CustomPaint(
        size: dialSize,
        painter: InfographPainter(
          primaryColor: face.primaryColor,
          nightMode: face.nightMode,
        ),
      ),
      WatchFaceFamily.solarDial => CustomPaint(
        size: dialSize,
        painter: SolarDialPainter(
          primaryColor: face.primaryColor,
          time: time,
        ),
      ),
      WatchFaceFamily.activityAnalog || WatchFaceFamily.activityDigital =>
        Center(
          child: CustomPaint(
            size: Size(size * 0.72, size * 0.72),
            painter: ActivityRingsPainter(
              moveProgress: 0.82,
              exerciseProgress: 0.65,
              standProgress: 0.90,
              showCenterTime: face.family != WatchFaceFamily.activityAnalog,
              time: time,
              primaryColor: face.primaryColor,
            ),
          ),
        ),
      WatchFaceFamily.nike => NikeDial(face: face, size: size, time: time),
    };
  }

  Widget _buildAnalogHands(DateTime time) {
    final size = widget.size;
    final face = widget.face;

    return CustomPaint(
      size: Size(size, size * 1.22),
      painter: HandsPainter(
        time: time,
        accentColor: face.nightMode
            ? IosColors.nightModeRed
            : face.primaryColor,
        isNightMode: face.nightMode,
      ),
    );
  }
}

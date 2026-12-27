import 'dart:async';
import 'dart:math' as math;
import 'package:camera/camera.dart';
import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import '../../l10n/strings.dart';
import '../../services/optical/optical_capture.dart';
import '../../services/optical/optical_frame.dart';
import '../../services/optical/optical_reader.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_filled_button.dart';

/// Diagnostic capture remains separate from the live recognition mode.
class OpticalPairingLabScreen extends StatelessWidget {
  const OpticalPairingLabScreen({super.key});
  @override
  Widget build(BuildContext context) => const OpticalPairingCameraScreen();
}

class OpticalPairingCameraScreen extends StatefulWidget {
  final bool recognize;
  const OpticalPairingCameraScreen({super.key, this.recognize = false});
  @override
  State<OpticalPairingCameraScreen> createState() =>
      _OpticalPairingLabScreenState();
}

class _OpticalPairingLabScreenState extends State<OpticalPairingCameraScreen>
    with WidgetsBindingObserver {
  CameraController? _camera;
  OpticalCapture? _capture;
  OpticalReader? _reader;
  OpticalCandidate? _candidate;
  Future<void> _operations = Future.value();
  Future<void>? _frameWrite;
  bool _foreground = true, _leaving = false, _recording = false;
  bool _busy = true, _error = false;
  bool _noMatch = false;
  bool _noCamera = false;
  bool _permissionDenied = false;
  int _frames = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _queue(_open);
  }

  void _queue(Future<void> Function() operation) {
    _operations = _operations.then((_) => operation()).catchError((Object _) {
      if (mounted && !_leaving) {
        setState(() {
          _error = true;
          _busy = false;
          _recording = false;
        });
      }
    });
  }

  Future<void> _open() async {
    if (!_foreground || _leaving || _camera != null) {
      return;
    }
    if (mounted) {
      setState(() {
        _busy = true;
        _error = false;
        _noMatch = false;
        _noCamera = false;
        _permissionDenied = false;
      });
    }
    final cameras = await availableCameras();
    if (!_foreground || _leaving || !mounted) {
      return;
    }
    if (cameras.isEmpty) {
      if (mounted && !_leaving) {
        setState(() {
          _noCamera = true;
          _error = true;
          _busy = false;
        });
      }
      return;
    }
    final description = cameras.firstWhere(
      (c) => c.lensDirection == CameraLensDirection.back,
      orElse: () => cameras.first,
    );
    final controller = CameraController(
      description,
      ResolutionPreset.high,
      enableAudio: false,
      imageFormatGroup: ImageFormatGroup.yuv420,
    );
    _camera = controller;
    try {
      await controller.initialize();
      if (!_foreground || _leaving) {
        await _close();
        return;
      }
      // Some Android camera HALs reject explicit auto-focus or auto-exposure
      // locks even when preview streaming works normally.
      try {
        await controller.setFocusMode(FocusMode.auto);
      } catch (_) {}
      try {
        await controller.setExposureMode(ExposureMode.auto);
      } catch (_) {}
      if (mounted) {
        setState(() => _busy = false);
        if (widget.recognize && _foreground && !_leaving) {
          _queue(_record);
        }
      }
    } on CameraException catch (e) {
      if (e.code == 'CameraAccessDenied' ||
          e.code == 'CameraAccessDeniedWithoutPrompt' ||
          e.code == 'CameraAccessRestricted') {
        _permissionDenied = true;
      }
      await _close();
      rethrow;
    } catch (_) {
      await _close();
      rethrow;
    }
  }

  Future<void> _close() async {
    final controller = _camera;
    _camera = null;
    _recording = false;
    if (controller != null) {
      try {
        if (controller.value.isStreamingImages) {
          await controller.stopImageStream();
        }
      } finally {
        try {
          await _frameWrite;
          try {
            await _capture?.close(discard: _leaving);
          } finally {
            _capture = null;
            try {
              await _reader?.close();
            } finally {
              _reader = null;
            }
          }
        } finally {
          await controller.dispose();
        }
      }
    }
    if (mounted && !_leaving) {
      setState(() => _busy = false);
    }
  }

  Future<void> _record() async {
    final controller = _camera;
    if (controller == null ||
        !controller.value.isInitialized ||
        _recording ||
        !_foreground ||
        _leaving) {
      return;
    }
    if (widget.recognize) {
      _reader = OpticalReader();
      _candidate = null;
    } else {
      _capture = await OpticalCapture.start();
    }
    if (!mounted || !_foreground || _leaving) {
      await _close();
      return;
    }
    setState(() {
      _frames = 0;
      _recording = true;
      _error = false;
      _noMatch = false;
      _noCamera = false;
      _permissionDenied = false;
    });
    await controller.startImageStream((image) {
      if (!_recording || _frameWrite != null || !_foreground || _leaving) {
        return;
      }
      _frameWrite = _writeFrame(
        image,
        controller.description.sensorOrientation,
      ).whenComplete(() => _frameWrite = null);
    });
  }

  Future<void> _writeFrame(CameraImage image, int rotation) async {
    try {
      if (image.format.group != ImageFormatGroup.yuv420 ||
          image.planes.length != 3) {
        throw const FormatException('Unsupported camera format');
      }
      final u = image.planes[1], v = image.planes[2];
      final frame = OpticalFrame.fromYuv420(
        image.width,
        image.height,
        OpticalPlane(u.bytes, u.bytesPerRow, u.bytesPerPixel ?? 1),
        OpticalPlane(v.bytes, v.bytesPerRow, v.bytesPerPixel ?? 1),
      );
      final capture = _capture;
      if (widget.recognize) {
        _candidate = await _reader?.add(frame);
      } else {
        await capture?.add(frame, rotation);
      }
      if (mounted && !_leaving) {
        setState(
          () => _frames = widget.recognize
              ? _reader?.frames ?? _frames
              : capture?.frames ?? _frames,
        );
      }
      if (_candidate != null ||
          (widget.recognize && _frames >= 90) ||
          capture?.full == true) {
        if (widget.recognize && _candidate == null) {
          _error = true;
          _noMatch = true;
        }
        _recording = false;
        _queue(_finish);
      }
    } catch (_) {
      _recording = false;
      if (mounted && !_leaving) {
        setState(() => _error = true);
      }
      _queue(_finish);
    }
  }

  Future<void> _finish() async {
    _recording = false;
    if (_camera?.value.isStreamingImages == true) {
      await _camera?.stopImageStream();
    }
    await _frameWrite;
    try {
      await _capture?.close(discard: _error);
    } finally {
      _capture = null;
      try {
        await _reader?.close();
      } finally {
        _reader = null;
      }
    }
    if (mounted && !_leaving) {
      setState(() {});
      if (_candidate != null) {
        HapticFeedback.mediumImpact();
        Navigator.pop(context, _candidate);
      }
    }
  }

  Future<void> _restart() async {
    await _close();
    await OpticalCapture.clear();
    await _open();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _foreground = state == AppLifecycleState.resumed;
    if (_foreground) {
      _queue(_open);
    } else {
      _queue(_close);
    }
  }

  @override
  void dispose() {
    _leaving = true;
    WidgetsBinding.instance.removeObserver(this);
    _queue(() async {
      try {
        await _close();
      } finally {
        await OpticalCapture.clear();
      }
    });
    super.dispose();
  }

  Widget _buildCameraLayer(BuildContext context, CameraController? camera) {
    if (camera?.value.isInitialized == true) {
      final rawRatio = camera!.value.aspectRatio;
      final ratio = rawRatio > 0 ? rawRatio : 16 / 9;
      final isLandscape =
          MediaQuery.orientationOf(context) == Orientation.landscape;
      final boxWidth = isLandscape ? 100.0 * ratio : 100.0;
      final boxHeight = isLandscape ? 100.0 : 100.0 * ratio;
      return Positioned.fill(
        child: ClipRect(
          child: FittedBox(
            fit: BoxFit.cover,
            child: SizedBox(
              width: boxWidth,
              height: boxHeight,
              child: CameraPreview(camera),
            ),
          ),
        ),
      );
    }
    return Positioned.fill(
      child: ColoredBox(
        color: IosColors.systemBackground,
        child: Center(
          child: _busy
              ? const CupertinoActivityIndicator(radius: 14)
              : const Icon(
                  CupertinoIcons.camera,
                  size: 48,
                  color: IosColors.tertiaryLabel,
                ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context), camera = _camera;
    final padding = MediaQuery.paddingOf(context);
    final isLandscape =
        MediaQuery.orientationOf(context) == Orientation.landscape;
    final statusMessage = _error
        ? _permissionDenied
              ? s.opticalCameraPermissionDenied
              : _noCamera
              ? s.opticalNoCamera
              : _noMatch
              ? s.opticalNoMatch
              : s.opticalCameraError
        : widget.recognize
        ? s.opticalScanHint
        : s.opticalCaptureHint;
    final progress = widget.recognize ? (_frames / 90.0).clamp(0.0, 1.0) : 0.0;
    final topReserve = padding.top + 54.0;
    final bottomReserve = padding.bottom + (isLandscape ? 148.0 : 216.0);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: CupertinoNavigationBar(
        backgroundColor: const Color(0xA6000000),
        border: null,
        middle: Text(
          widget.recognize ? s.opticalScanTitle : s.opticalPairingLab,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: const TextStyle(
            color: IosColors.label,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
      child: Stack(
        fit: StackFit.expand,
        children: [
          _buildCameraLayer(context, camera),
          IgnorePointer(
            child: CustomPaint(
              painter: OpticalViewfinderOverlayPainter(
                scanning: _recording,
                hasError: _error,
                topReserve: topReserve,
                bottomReserve: bottomReserve,
              ),
            ),
          ),
          SafeArea(
            child: Align(
              alignment: Alignment.bottomCenter,
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 460),
                child: Padding(
                  padding: EdgeInsets.fromLTRB(
                    16,
                    0,
                    16,
                    isLandscape ? 10 : 16,
                  ),
                  child: Container(
                    padding: EdgeInsets.fromLTRB(
                      18,
                      isLandscape ? 12 : 16,
                      18,
                      isLandscape ? 12 : 16,
                    ),
                    decoration: BoxDecoration(
                      color: const Color(0xE01C1C1E),
                      borderRadius: BorderRadius.circular(22),
                      border: Border.all(
                        color: IosColors.hairlineBorder,
                        width: 0.5,
                      ),
                    ),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        Row(
                          mainAxisAlignment: MainAxisAlignment.center,
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            if (_error)
                              const Padding(
                                padding: EdgeInsets.only(right: 6, top: 2),
                                child: Icon(
                                  CupertinoIcons.exclamationmark_circle_fill,
                                  size: 16,
                                  color: IosColors.systemOrange,
                                ),
                              ),
                            Flexible(
                              child: Text(
                                statusMessage,
                                textAlign: TextAlign.center,
                                maxLines: isLandscape ? 2 : 4,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.label,
                                  fontSize: 14,
                                  height: 1.35,
                                  letterSpacing: -0.15,
                                ),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        if (widget.recognize &&
                            (_recording || _frames > 0)) ...[
                          ClipRRect(
                            borderRadius: BorderRadius.circular(3),
                            child: SizedBox(
                              height: 4,
                              child: Stack(
                                fit: StackFit.expand,
                                children: [
                                  const ColoredBox(
                                    color: IosColors.tertiarySystemBackground,
                                  ),
                                  FractionallySizedBox(
                                    alignment: Alignment.centerLeft,
                                    widthFactor: progress,
                                    child: const ColoredBox(
                                      color: IosColors.systemOrange,
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                          const SizedBox(height: 8),
                        ],
                        Text(
                          widget.recognize
                              ? s.opticalAnalyzedFrames(_frames)
                              : s.opticalFrames(_frames),
                          textAlign: TextAlign.center,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 13,
                            fontFeatures: [FontFeature.tabularFigures()],
                          ),
                        ),
                        const SizedBox(height: 12),
                        IosFilledButton(
                          borderRadius: BorderRadius.circular(14),
                          padding: const EdgeInsets.symmetric(
                            vertical: 14,
                            horizontal: 20,
                          ),
                          onPressed: _recording
                              ? () => _queue(_finish)
                              : _busy
                              ? null
                              : _error
                              ? (_noMatch && camera?.value.isInitialized == true
                                    ? () => _queue(_record)
                                    : () => _queue(_restart))
                              : () => _queue(_record),
                          child: Text(
                            _recording
                                ? s.opticalStopCapture
                                : _error
                                ? s.opticalRetry
                                : widget.recognize
                                ? s.opticalScan
                                : s.opticalCapture,
                            style: const TextStyle(
                              fontSize: 17,
                              fontWeight: FontWeight.w600,
                              letterSpacing: -0.41,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Paints Apple's signature Watch.app optical pairing mask: a dim dark surround
/// with a centered Apple Watch squircle cutout, subtle Digital Crown silhouette,
/// and precision alignment border safely bounded across portrait and landscape.
class OpticalViewfinderOverlayPainter extends CustomPainter {
  final bool scanning;
  final bool hasError;
  final double topReserve;
  final double bottomReserve;

  final Paint _scrimPaint = Paint()..color = const Color(0xB8000000);
  final Paint _outerBodyPaint = Paint()
    ..color = CupertinoColors.white.withValues(alpha: 0.24)
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.25;
  final Paint _crownPaint = Paint()
    ..color = CupertinoColors.white.withValues(alpha: 0.30);
  final Path _scrimPath = Path();
  final Paint _borderPaint = Paint()..style = PaintingStyle.stroke;

  OpticalViewfinderOverlayPainter({
    required this.scanning,
    required this.hasError,
    this.topReserve = 72.0,
    this.bottomReserve = 216.0,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 0 || size.height <= 0) return;

    final safeTop = topReserve.clamp(0.0, size.height);
    final safeBottom = bottomReserve.clamp(0.0, size.height - safeTop);
    final availableHeight = math.max(0.0, size.height - safeTop - safeBottom);
    final maxWidthFromHeight = math.max(40.0, (availableHeight - 28.0) / 1.22);
    final preferredWidth = (size.width * 0.56).clamp(120.0, 240.0);
    final cutoutWidth = math
        .min(preferredWidth, maxWidthFromHeight)
        .clamp(40.0, math.max(40.0, size.width - 40.0))
        .toDouble();
    final cutoutHeight = cutoutWidth * 1.22;

    final minY = safeTop + cutoutHeight / 2 + 12.0;
    final maxY = size.height - safeBottom - cutoutHeight / 2 - 12.0;
    final centerY =
        (minY <= maxY
                ? (safeTop + availableHeight / 2).clamp(minY, maxY)
                : (safeTop + (size.height - safeBottom)) / 2)
            .toDouble();

    final cutoutRect = Rect.fromCenter(
      center: Offset(size.width / 2, centerY),
      width: cutoutWidth,
      height: cutoutHeight,
    );
    final cutoutRRect = RRect.fromRectAndRadius(
      cutoutRect,
      Radius.circular(cutoutWidth * 0.24),
    );

    _scrimPath
      ..reset()
      ..fillType = PathFillType.evenOdd
      ..addRect(Offset.zero & size)
      ..addRRect(cutoutRRect);
    canvas.drawPath(_scrimPath, _scrimPaint);

    final bodyMargin = (cutoutWidth * 0.048).clamp(4.0, 10.0);
    final outerBodyRect = cutoutRect.inflate(bodyMargin);
    final outerBodyRRect = RRect.fromRectAndRadius(
      outerBodyRect,
      Radius.circular(cutoutWidth * 0.27),
    );
    canvas.drawRRect(outerBodyRRect, _outerBodyPaint);

    final crownWidth = (cutoutWidth * 0.036).clamp(4.0, 8.0);
    final crownRect = RRect.fromRectAndCorners(
      Rect.fromLTWH(
        outerBodyRect.right,
        outerBodyRect.top + outerBodyRect.height * 0.20,
        crownWidth,
        outerBodyRect.height * 0.20,
      ),
      topRight: Radius.circular(crownWidth / 2),
      bottomRight: Radius.circular(crownWidth / 2),
    );
    canvas.drawRRect(crownRect, _crownPaint);

    final borderColor = scanning
        ? IosColors.systemOrange
        : hasError
        ? IosColors.systemRed.withValues(alpha: 0.85)
        : CupertinoColors.white.withValues(alpha: 0.92);
    _borderPaint
      ..color = borderColor
      ..strokeWidth = scanning ? 2.5 : 1.75;
    canvas.drawRRect(cutoutRRect, _borderPaint);
  }

  @override
  bool shouldRepaint(OpticalViewfinderOverlayPainter oldDelegate) =>
      oldDelegate.scanning != scanning ||
      oldDelegate.hasError != hasError ||
      oldDelegate.topReserve != topReserve ||
      oldDelegate.bottomReserve != bottomReserve;
}

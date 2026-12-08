import 'dart:convert';
import 'dart:math' as math;
import 'dart:typed_data';
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import 'package:image/image.dart' as img;
import '../models/custom_face_design.dart';
import 'native_complication_visuals.dart';
import 'native_face_photos.dart';

/// Rendered native Watch assets ready for [CustomFacePackager].
final class RenderedCustomFaceAssets {
  final Uint8List baseJpeg;
  final int width;
  final int height;
  final Uint8List? foregroundMaskPng;
  final double aotBrightness;
  final int timeAlignment;
  final int timeScale;
  final CustomMotionClip? motionClip;
  final Uint8List? motionVideoBytes;

  const RenderedCustomFaceAssets({
    required this.baseJpeg,
    required this.width,
    required this.height,
    this.foregroundMaskPng,
    this.aotBrightness = 0.15,
    this.timeAlignment = 0,
    this.timeScale = 1,
    this.motionClip,
    this.motionVideoBytes,
  });
}

/// Unified high-DPI renderer shared between the interactive 60 FPS Studio
/// preview and the native Watch export pipeline (`552×672` for Parmesan v2 +
/// fullColor `mask.style = 1`, `512×512` for live Metal Kaleidoscope).
abstract final class CustomFaceRenderer {
  static const int parmesanWidth = 552;
  static const int parmesanHeight = 672;
  static const int kaleidoscopeSize = 512;

  static const int minResourceBytes = 1000;
  static const int maxParmesanBytes = 4000000;
  static const int maxKaleidoscopeBytes = 2000000;

  /// Returns `true` only when there is at least one visible foreground element
  /// that will actually paint pixels onto the watchOS `mask.style = 1` RGBA
  /// layer (skipping missing sticker files or unset photos so we never emit an
  /// empty transparent `mask.png`).
  static bool hasPaintableForeground(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) {
    if (design.engine != CustomFaceEngine.photosStudio) return false;
    if (design.bezelKind != CustomBezelKind.none && design.bezelInFrontOfClock) {
      return true;
    }
    if (design.emblemLayers.any((e) => e.visible && e.inFrontOfClock)) {
      return true;
    }
    if (design.textLayers.any(
      (t) => t.visible && t.inFrontOfClock && t.text.trim().isNotEmpty,
    )) {
      return true;
    }
    if (design.stickerLayers.any(
      (s) =>
          s.visible &&
          s.inFrontOfClock &&
          stickerImages.containsKey(s.imagePath),
    )) {
      return true;
    }
    if (design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null &&
        design.depthBrushStrokes.any((s) => !s.erase && s.points.isNotEmpty)) {
      return true;
    }
    return false;
  }

  /// Renders the Watch-ready JPEG (and optional fullColor RGBA foreground mask
  /// PNG when [hasPaintableForeground] is true).
  static Future<RenderedCustomFaceAssets> renderForWatch(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    Uint8List? motionVideoBytes,
  }) async {
    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      final rgba = await _rasterize(
        kaleidoscopeSize,
        kaleidoscopeSize,
        (canvas, size) {
          paintBackgroundAndBaseLayers(
            canvas,
            size,
            design,
            userPhoto: userPhoto,
            stickerImages: stickerImages,
            includeForegroundLayersInBase: true,
          );
        },
      );
      final jpeg = await compute(_encodeJpegBounded, (
        kaleidoscopeSize,
        kaleidoscopeSize,
        rgba,
        maxKaleidoscopeBytes,
      ));
      return RenderedCustomFaceAssets(
        baseJpeg: jpeg,
        width: kaleidoscopeSize,
        height: kaleidoscopeSize,
      );
    }

    final hasFg = hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    final baseRgba = await _rasterize(parmesanWidth, parmesanHeight, (
      canvas,
      size,
    ) {
      paintBackgroundAndBaseLayers(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
        includeForegroundLayersInBase: !hasFg,
      );
    });
    final baseJpeg = await compute(_encodeJpegBounded, (
      parmesanWidth,
      parmesanHeight,
      baseRgba,
      maxParmesanBytes,
    ));

    Uint8List? maskPng;
    if (hasFg) {
      final fgRgba = await _rasterize(parmesanWidth, parmesanHeight, (
        canvas,
        size,
      ) {
        paintForegroundDepthLayers(
          canvas,
          size,
          design,
          userPhoto: userPhoto,
          stickerImages: stickerImages,
        );
      });
      maskPng = await compute(_encodePngBounded, (
        parmesanWidth,
        parmesanHeight,
        fgRgba,
      ));
    }

    return RenderedCustomFaceAssets(
      baseJpeg: baseJpeg,
      width: parmesanWidth,
      height: parmesanHeight,
      foregroundMaskPng: maskPng,
      aotBrightness: design.aotBrightness,
      timeAlignment: design.timeAlignment,
      timeScale: design.timeScale,
      motionClip: design.motionClip,
      motionVideoBytes: motionVideoBytes,
    );
  }

  /// Renders a single procedural animation frame (0..1 phase) at `422×514` RGBA
  /// for encoding into a live watchOS 26.2 `.mov` motion clip!
  static Future<Uint8List> renderMotionFrameRgba(
    CustomFaceDesign design,
    double phase, {
    int width = 422,
    int height = 514,
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) {
    final animated = design.copyWith(
      gradientAngleDeg: (design.gradientAngleDeg + phase * 360.0) % 360.0,
      brightness: (design.brightness + math.sin(phase * math.pi * 2) * 0.08)
          .clamp(-0.35, 0.35),
      photoZoom: design.backgroundKind == CustomBackgroundKind.photo
          ? (design.photoZoom + math.sin(phase * math.pi) * 0.14).clamp(
              1.0,
              4.0,
            )
          : design.photoZoom,
    );
    final hasFg = hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    return _rasterize(width, height, (canvas, size) {
      paintBackgroundAndBaseLayers(
        canvas,
        size,
        animated,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
        includeForegroundLayersInBase: !hasFg,
        motionPhase: phase,
      );
    });
  }

  static Future<Uint8List> _rasterize(
    int width,
    int height,
    void Function(Canvas canvas, Size size) painter,
  ) async {
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(
      recorder,
      Rect.fromLTWH(0, 0, width.toDouble(), height.toDouble()),
    );
    painter(canvas, Size(width.toDouble(), height.toDouble()));
    final picture = recorder.endRecording();
    ui.Image? raster;
    try {
      raster = await picture.toImage(width, height);
      final data = await raster.toByteData(format: ui.ImageByteFormat.rawRgba);
      if (data == null) {
        throw const FormatException('Custom face rasterization failed.');
      }
      return Uint8List.fromList(
        data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes),
      );
    } finally {
      raster?.dispose();
      picture.dispose();
    }
  }

  static Uint8List _encodeJpegBounded((int, int, Uint8List, int) args) {
    final (w, h, rgba, maxBytes) = args;
    final decoded = img.Image.fromBytes(
      width: w,
      height: h,
      bytes: rgba.buffer,
      bytesOffset: rgba.offsetInBytes,
      numChannels: 4,
    );
    var quality = 92;
    var encoded = Uint8List.fromList(img.encodeJpg(decoded, quality: quality));
    while (encoded.length > maxBytes && quality > 45) {
      quality -= 10;
      encoded = Uint8List.fromList(img.encodeJpg(decoded, quality: quality));
    }
    if (encoded.length < minResourceBytes) {
      encoded = _padJpegMinimumBytes(encoded, minResourceBytes + 128);
    }
    if (encoded.length < minResourceBytes || encoded.length > maxBytes) {
      throw const FormatException('Rendered JPEG exceeds native Watch limits.');
    }
    return encoded;
  }

  static Uint8List _encodePngBounded((int, int, Uint8List) args) {
    final (w, h, rgba) = args;
    final decoded = img.Image.fromBytes(
      width: w,
      height: h,
      bytes: rgba.buffer,
      bytesOffset: rgba.offsetInBytes,
      numChannels: 4,
    );
    var encoded = Uint8List.fromList(img.encodePng(decoded, level: 6));
    if (encoded.length < minResourceBytes) {
      encoded = ensurePngMinBytes(encoded, minResourceBytes + 256);
    }
    if (encoded.length < minResourceBytes ||
        encoded.length > maxParmesanBytes) {
      throw const FormatException(
        'Rendered foreground PNG exceeds native Watch limits.',
      );
    }
    return encoded;
  }

  static Uint8List _padJpegMinimumBytes(Uint8List jpeg, int targetBytes) {
    if (jpeg.length >= targetBytes || jpeg.length < 4) return jpeg;
    if (jpeg[jpeg.length - 2] != 0xFF || jpeg[jpeg.length - 1] != 0xD9) {
      return jpeg;
    }
    final need = math.max(16, targetBytes - jpeg.length);
    final payloadLen = math.min(need, 65000);
    final segLen = payloadLen + 2;
    final out = BytesBuilder(copy: false)
      ..add(jpeg.sublist(0, jpeg.length - 2))
      ..add([0xFF, 0xFE, (segLen >> 8) & 0xFF, segLen & 0xFF])
      ..add(Uint8List(payloadLen)..fillRange(0, payloadLen, 0x20))
      ..add(const [0xFF, 0xD9]);
    return out.toBytes();
  }

  @visibleForTesting
  static Uint8List ensurePngMinBytes(Uint8List png, int targetBytes) {
    if (png.length >= targetBytes || png.length < 24) return png;
    final iendOffset = png.length - 12;
    if (png[iendOffset + 4] != 0x49 ||
        png[iendOffset + 5] != 0x45 ||
        png[iendOffset + 6] != 0x4E ||
        png[iendOffset + 7] != 0x44) {
      return png;
    }
    final padLen = math.max(64, targetBytes - png.length);
    final key = ascii.encode('StudioDepth');
    final data = Uint8List(key.length + 1 + padLen);
    data.setRange(0, key.length, key);
    data[key.length] = 0;
    data.fillRange(key.length + 1, data.length, 0x20);

    const type = [0x74, 0x45, 0x58, 0x74]; // 'tEXt'
    final crcInput = Uint8List(4 + data.length)
      ..setRange(0, 4, type)
      ..setRange(4, 4 + data.length, data);
    final crc = _crc32(crcInput);

    final chunk = BytesBuilder(copy: false)
      ..add(_uint32be(data.length))
      ..add(type)
      ..add(data)
      ..add(_uint32be(crc));

    final out = BytesBuilder(copy: false)
      ..add(png.sublist(0, iendOffset))
      ..add(chunk.toBytes())
      ..add(png.sublist(iendOffset));
    return out.toBytes();
  }

  static List<int> _uint32be(int v) => [
    (v >> 24) & 0xFF,
    (v >> 16) & 0xFF,
    (v >> 8) & 0xFF,
    v & 0xFF,
  ];

  static int _crc32(Uint8List bytes) {
    var crc = 0xFFFFFFFF;
    for (final b in bytes) {
      crc ^= b;
      for (var i = 0; i < 8; i++) {
        crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xEDB88320 : (crc >>> 1);
      }
    }
    return (~crc) & 0xFFFFFFFF;
  }

  /// Paints background canvas, blur/saturation/grain/grading/vignette/scrim,
  /// complication pods, and all non-foreground layers.
  static void paintBackgroundAndBaseLayers(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    bool includeForegroundLayersInBase = false,
    double motionPhase = 0.0,
  }) {
    if (size.width <= 0 || size.height <= 0) return;
    final rect = Offset.zero & size;

    // 1. Background fill (with optional Gaussian bokeh blur & saturation!)
    final needsLayer =
        design.blurAmount > 0.1 || (design.saturation - 1.0).abs() > 0.02;
    if (needsLayer) {
      final layerPaint = Paint();
      if (design.blurAmount > 0.1) {
        final sigma = design.blurAmount * (size.width / 211.0);
        layerPaint.imageFilter = ui.ImageFilter.blur(
          sigmaX: sigma,
          sigmaY: sigma,
          tileMode: ui.TileMode.clamp,
        );
      }
      if ((design.saturation - 1.0).abs() > 0.02) {
        layerPaint.colorFilter = ColorFilter.matrix(
          _saturationMatrix(design.saturation),
        );
      }
      canvas.saveLayer(rect, layerPaint);
      _paintBackground(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        motionPhase: motionPhase,
      );
      canvas.restore();
    } else {
      _paintBackground(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        motionPhase: motionPhase,
      );
    }

    // 2. Brightness / Contrast grading
    if (design.brightness.abs() > 0.005 ||
        (design.contrast - 1.0).abs() > 0.005) {
      _paintGradingOverlay(canvas, rect, design.brightness, design.contrast);
    }

    // 3. Organic Film Grain
    if (design.filmGrain > 0.01) {
      _paintFilmGrain(canvas, size, design.filmGrain);
    }

    // 4. Vignette
    if (design.vignette > 0.01) {
      final vignettePaint = Paint()
        ..shader = ui.Gradient.radial(
          rect.center,
          size.longestSide * 0.65,
          [
            const Color(0x00000000),
            Color.fromRGBO(0, 0, 0, (design.vignette * 0.85).clamp(0.0, 0.92)),
          ],
          const [0.42, 1.0],
        );
      canvas.drawRect(rect, vignettePaint);
    }

    // 5. Time legibility scrim
    if (design.engine == CustomFaceEngine.photosStudio &&
        design.timeScrim > 0.01) {
      _paintTimeScrim(canvas, size, design);
    }

    // 6. Complication Frame Pods aligned to exact watchOS 26.2 slot coords!
    if (design.complicationPodStyle != CustomComplicationPodStyle.none &&
        design.engine == CustomFaceEngine.photosStudio) {
      _paintComplicationPods(canvas, size, design);
    }

    // 7. Base bezel
    if (design.bezelKind != CustomBezelKind.none &&
        (includeForegroundLayersInBase || !design.bezelInFrontOfClock)) {
      _paintBezel(canvas, size, design);
    }

    // 8. Base stickers
    for (final sticker in design.stickerLayers) {
      if (!sticker.visible) continue;
      if (includeForegroundLayersInBase || !sticker.inFrontOfClock) {
        final imgObj = stickerImages[sticker.imagePath];
        if (imgObj != null) _paintSticker(canvas, size, sticker, imgObj);
      }
    }

    // 9. Base emblems
    for (final emblem in design.emblemLayers) {
      if (!emblem.visible) continue;
      if (includeForegroundLayersInBase || !emblem.inFrontOfClock) {
        _paintEmblem(canvas, size, emblem);
      }
    }

    // 10. Base text layers
    for (final text in design.textLayers) {
      if (!text.visible || text.text.trim().isEmpty) continue;
      if (includeForegroundLayersInBase || !text.inFrontOfClock) {
        _paintTextLayer(canvas, size, text);
      }
    }
  }

  /// Paints ONLY foreground 3D elements (`inFrontOfClock` bezel/stickers/
  /// emblems/text AND painted 3D photo depth cutout strokes) onto a
  /// transparent RGBA canvas exported directly as `mask.style = 1`!
  static void paintForegroundDepthLayers(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) {
    if (size.width <= 0 || size.height <= 0) return;
    // 1. Painted 3D Photo Cutout (clips the user's photo through brush strokes!)
    if (design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null &&
        design.depthBrushStrokes.any((s) => !s.erase && s.points.isNotEmpty)) {
      _paintPhotoDepthCutout(canvas, size, design, userPhoto);
    }

    // 2. Foreground Bezel
    if (design.bezelKind != CustomBezelKind.none &&
        design.bezelInFrontOfClock) {
      _paintBezel(canvas, size, design);
    }

    // 3. Foreground PNG Stickers
    for (final sticker in design.stickerLayers) {
      if (!sticker.visible || !sticker.inFrontOfClock) continue;
      final imgObj = stickerImages[sticker.imagePath];
      if (imgObj != null) _paintSticker(canvas, size, sticker, imgObj);
    }

    // 4. Foreground Emblems
    for (final emblem in design.emblemLayers) {
      if (emblem.visible && emblem.inFrontOfClock) {
        _paintEmblem(canvas, size, emblem);
      }
    }

    // 5. Foreground Text
    for (final text in design.textLayers) {
      if (text.visible &&
          text.inFrontOfClock &&
          text.text.trim().isNotEmpty) {
        _paintTextLayer(canvas, size, text);
      }
    }
  }

  /// Clips the exact cropped user photo through the user's painted 3D brush
  /// mask (supporting additive strokes + eraser strokes with soft feathered
  /// edges) directly onto the foreground layer in front of the watchOS clock.
  static void _paintPhotoDepthCutout(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
    ui.Image userPhoto,
  ) {
    final rect = Offset.zero & size;
    // Outer saveLayer holds final masked photo pixels on transparent canvas.
    canvas.saveLayer(rect, Paint());
    _paintBrushMaskShape(canvas, size, design.depthBrushStrokes, const Color(0xFFFFFFFF));

    // Draw the exact cropped user photo clipped strictly inside painted mask!
    final srcInPaint = Paint()..blendMode = BlendMode.srcIn;
    if ((design.saturation - 1.0).abs() > 0.02) {
      srcInPaint.colorFilter = ColorFilter.matrix(
        _saturationMatrix(design.saturation),
      );
    }
    canvas.saveLayer(rect, srcInPaint);
    _paintPhotoOnly(canvas, size, design, userPhoto);
    if (design.brightness.abs() > 0.005 ||
        (design.contrast - 1.0).abs() > 0.005) {
      _paintGradingOverlay(canvas, rect, design.brightness, design.contrast);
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
        ..maskFilter = MaskFilter.blur(BlurStyle.normal, math.max(1.5, r * 0.16));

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

  static void _paintSticker(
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

  static void _paintComplicationPods(
    Canvas canvas,
    Size size,
    CustomFaceDesign design,
  ) {
    final family = 'bundle:com.apple.NTKParmesanFaceBundle';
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
      final rr = RRect.fromRectAndRadius(rect, Radius.circular(rect.height * 0.48));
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

  /// Paints a live 12-wedge mirror Kaleidoscope preview + Apple Watch analog
  /// hands for `CustomFaceEngine.kaleidoscopeStudio`.
  static void paintKaleidoscopePreview(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    double crownAngleRad = 0.0,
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
      paintBackgroundAndBaseLayers(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
        includeForegroundLayersInBase: true,
      );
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

    void drawHand(double angleDeg, double length, double width, double stemLen) {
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

  static void _paintPhotoOnly(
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

  static void _paintBackground(
    Canvas canvas,
    Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    double motionPhase = 0.0,
  }) {
    final rect = Offset.zero & size;
    final c1 = design.primaryColor;
    final c2 = design.secondaryColor;
    final c3 = design.tertiaryColor;
    final accent = design.accentColor;

    if (design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null) {
      canvas.drawRect(rect, Paint()..color = const Color(0xFF000000));
      _paintPhotoOnly(canvas, size, design, userPhoto);
      return;
    }

    switch (design.backgroundKind) {
      case CustomBackgroundKind.solid:
        canvas.drawRect(rect, Paint()..color = c1);
      case CustomBackgroundKind.linearGradient:
      case CustomBackgroundKind.photo:
        final rad = design.gradientAngleDeg * math.pi / 180;
        final dx = math.cos(rad) * size.width * 0.6;
        final dy = math.sin(rad) * size.height * 0.6;
        final center = rect.center;
        canvas.drawRect(
          rect,
          Paint()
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
        _paintCyberGrid(canvas, size, c1, c2, accent, motionPhase);
      case CustomBackgroundKind.nebula:
        _paintNebula(canvas, size, c1, c2, accent, motionPhase);
      case CustomBackgroundKind.meteorite:
        _paintMeteorite(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.damascus:
        _paintDamascus(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.clousDeParis:
        _paintClousDeParis(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.aurora:
        _paintAurora(canvas, size, c1, c2, c3 ?? accent, accent, motionPhase);
      case CustomBackgroundKind.circuitPcb:
        _paintCircuitPcb(canvas, size, c1, c2, accent);
      case CustomBackgroundKind.matrix:
        _paintMatrix(canvas, size, c1, accent, motionPhase);
      case CustomBackgroundKind.liquidGlass:
        _paintLiquidGlass(canvas, size, c1, c2, c3, accent, motionPhase);
      case CustomBackgroundKind.marble:
        _paintMarble(canvas, size, c1, c2, accent);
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
        ..shader = ui.Gradient.radial(
          center,
          size.longestSide * 0.72,
          [c2, c1],
        ),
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
        center +
            Offset(math.cos(a), math.sin(a)) * (size.longestSide * 0.75),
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

  static void _paintCyberGrid(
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
        ..shader = ui.Gradient.linear(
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
        ..shader = ui.Gradient.radial(
          sunCenter,
          sunR * 1.5,
          [const Color(0x55FF2E97), const Color(0x00FF2E97)],
        ),
    );
    canvas.drawCircle(
      sunCenter,
      sunR,
      Paint()
        ..shader = ui.Gradient.linear(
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

  static void _paintNebula(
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
          ..shader = ui.Gradient.radial(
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
  static void _paintMeteorite(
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
          ..shader = ui.Gradient.linear(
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
  static void _paintDamascus(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    final rect = Offset.zero & size;
    canvas.drawRect(rect, Paint()..color = c1);
    final steps = 46;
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
  static void _paintClousDeParis(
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
  static void _paintAurora(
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
        ..shader = ui.Gradient.linear(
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
        Offset(rng.nextDouble() * size.width, rng.nextDouble() * size.height * 0.65),
        size.width * (0.002 + rng.nextDouble() * 0.004),
        Paint()..color = Color.fromRGBO(255, 255, 255, 0.3 + rng.nextDouble() * 0.6),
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
          ..shader = ui.Gradient.linear(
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
  static void _paintCircuitPcb(
    Canvas canvas,
    Size size,
    Color c1,
    Color c2,
    Color accent,
  ) {
    canvas.drawRect(
      Offset.zero & size,
      Paint()
        ..shader = ui.Gradient.radial(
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

  /// Cascading digital cyber rain columns.
  static void _paintMatrix(
    Canvas canvas,
    Size size,
    Color c1,
    Color accent,
    double phase,
  ) {
    canvas.drawRect(Offset.zero & size, Paint()..color = c1);
    final cols = 18;
    final colW = size.width / cols;
    final rng = math.Random(2026);
    for (var c = 0; c < cols; c++) {
      final x = c * colW + colW * 0.5;
      final speed = 1 + rng.nextInt(2);
      final headY =
          ((rng.nextDouble() + phase * speed) % 1.25) * size.height;
      final tailLen = size.height * (0.28 + rng.nextDouble() * 0.42);
      final segments = 14;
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

  /// Iridescent layered Liquid Glass silk waves.
  static void _paintLiquidGlass(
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
            ? ui.Gradient.linear(
                Offset.zero,
                Offset(size.width, size.height),
                [c1, c2, c3],
                const [0.0, 0.52, 1.0],
              )
            : ui.Gradient.linear(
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
          ..shader = ui.Gradient.linear(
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
  static void _paintMarble(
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

  static void _paintFilmGrain(Canvas canvas, Size size, double strength) {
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

  static List<double> _saturationMatrix(double s) {
    final inv = 1.0 - s;
    final r = 0.2126 * inv;
    final g = 0.7152 * inv;
    final b = 0.0722 * inv;
    return [
      r + s, g, b, 0, 0,
      r, g + s, b, 0, 0,
      r, g, b + s, 0, 0,
      0, 0, 0, 1, 0,
    ];
  }

  static void _paintGradingOverlay(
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

  static void _paintTimeScrim(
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

  static void _paintBezel(Canvas canvas, Size size, CustomFaceDesign design) {
    final color = design.bezelColor.withValues(alpha: design.bezelOpacity);
    final margin = size.width * 0.048;
    final inner = Rect.fromLTWH(
      margin,
      margin,
      size.width - margin * 2,
      size.height - margin * 2,
    );
    final cornerR = size.width * 0.22;

    switch (design.bezelKind) {
      case CustomBezelKind.none:
        return;
      case CustomBezelKind.analogTicks:
        _paintRectDialTicks(canvas, size, color, count: 60, majorEvery: 5);
      case CustomBezelKind.tachymeter:
        canvas.drawRRect(
          RRect.fromRectAndRadius(inner, Radius.circular(cornerR)),
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.008
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45),
        );
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          accent12: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'TACHYMETRE',
          Offset(size.width * 0.5, size.height * 0.036),
          size.width * 0.036,
          color,
        );
      case CustomBezelKind.compassBezel:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.65),
          count: 72,
          majorEvery: 6,
          insetFactor: 0.036,
        );
        final lblSize = size.width * 0.052;
        _drawMicroBezelLabel(
          canvas,
          'N',
          Offset(size.width * 0.5, size.height * 0.052),
          lblSize,
          const Color(0xFFFF453A).withValues(alpha: design.bezelOpacity),
        );
        _drawMicroBezelLabel(
          canvas,
          'S',
          Offset(size.width * 0.5, size.height * 0.948),
          lblSize,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'W',
          Offset(size.width * 0.062, size.height * 0.5),
          lblSize,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'E',
          Offset(size.width * 0.938, size.height * 0.5),
          lblSize,
          color,
        );
      case CustomBezelKind.diverBezel:
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          boldMajor: true,
        );
        final pipW = size.width * 0.064;
        final pipH = size.width * 0.055;
        final topY = size.height * 0.025;
        canvas.drawPath(
          Path()
            ..moveTo(size.width * 0.5 - pipW / 2, topY)
            ..lineTo(size.width * 0.5 + pipW / 2, topY)
            ..lineTo(size.width * 0.5, topY + pipH)
            ..close(),
          Paint()..color = color,
        );
      case CustomBezelKind.luxuryRim:
        final outer = RRect.fromRectAndRadius(inner, Radius.circular(cornerR));
        final inset2 = inner.deflate(size.width * 0.022);
        final innerRR = RRect.fromRectAndRadius(
          inset2,
          Radius.circular(math.max(4, cornerR - size.width * 0.022)),
        );
        canvas.drawRRect(
          outer,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.011
            ..color = color,
        );
        canvas.drawRRect(
          innerRR,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.0045
            ..color = color.withValues(alpha: design.bezelOpacity * 0.55),
        );
        final d = size.width * 0.018;
        for (final pt in [
          Offset(size.width * 0.5, inner.top),
          Offset(size.width * 0.5, inner.bottom),
          Offset(inner.left, size.height * 0.5),
          Offset(inner.right, size.height * 0.5),
        ]) {
          canvas.drawPath(
            Path()
              ..moveTo(pt.dx, pt.dy - d)
              ..lineTo(pt.dx + d, pt.dy)
              ..lineTo(pt.dx, pt.dy + d)
              ..lineTo(pt.dx - d, pt.dy)
              ..close(),
            Paint()..color = color,
          );
        }
      case CustomBezelKind.hudBrackets:
        final stroke = Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = size.width * 0.013
          ..strokeCap = StrokeCap.square
          ..color = color;
        final arm = size.width * 0.14;
        final m = size.width * 0.068;
        for (final (origin, sx, sy) in [
          (Offset(m, m), 1.0, 1.0),
          (Offset(size.width - m, m), -1.0, 1.0),
          (Offset(m, size.height - m), 1.0, -1.0),
          (Offset(size.width - m, size.height - m), -1.0, -1.0),
        ]) {
          canvas.drawPath(
            Path()
              ..moveTo(origin.dx + sx * arm, origin.dy)
              ..lineTo(origin.dx, origin.dy)
              ..lineTo(origin.dx, origin.dy + sy * arm),
            stroke,
          );
        }
        final dash = Paint()
          ..strokeWidth = size.width * 0.006
          ..color = color.withValues(alpha: design.bezelOpacity * 0.55);
        canvas.drawLine(
          Offset(size.width * 0.43, m * 0.72),
          Offset(size.width * 0.57, m * 0.72),
          dash,
        );
        canvas.drawLine(
          Offset(size.width * 0.43, size.height - m * 0.72),
          Offset(size.width * 0.57, size.height - m * 0.72),
          dash,
        );
      case CustomBezelKind.neonFrame:
        final rr = RRect.fromRectAndRadius(inner, Radius.circular(cornerR));
        canvas.drawRRect(
          rr,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.026
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45)
            ..maskFilter = MaskFilter.blur(
              BlurStyle.normal,
              size.width * 0.024,
            ),
        );
        canvas.drawRRect(
          rr,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.011
            ..color = color,
        );
      case CustomBezelKind.romanDial:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.5),
          count: 60,
          majorEvery: 5,
          insetFactor: 0.036,
        );
        final fs = size.width * 0.058;
        _drawMicroBezelLabel(
          canvas,
          'XII',
          Offset(size.width * 0.5, size.height * 0.075),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'VI',
          Offset(size.width * 0.5, size.height * 0.925),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'IX',
          Offset(size.width * 0.115, size.height * 0.5),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'III',
          Offset(size.width * 0.885, size.height * 0.5),
          fs,
          color,
          serif: true,
        );
      case CustomBezelKind.californiaDial:
        _paintRectDialTicks(
          canvas,
          size,
          color.withValues(alpha: design.bezelOpacity * 0.45),
          count: 60,
          majorEvery: 5,
        );
        final fs = size.width * 0.056;
        // Classic California dial: Roman top, Arabic bottom, triangle at 12!
        final pip = Path()
          ..moveTo(size.width * 0.5 - size.width * 0.03, size.height * 0.04)
          ..lineTo(size.width * 0.5 + size.width * 0.03, size.height * 0.04)
          ..lineTo(size.width * 0.5, size.height * 0.08)
          ..close();
        canvas.drawPath(pip, Paint()..color = color);
        _drawMicroBezelLabel(
          canvas,
          'X',
          Offset(size.width * 0.14, size.height * 0.22),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          'II',
          Offset(size.width * 0.86, size.height * 0.22),
          fs,
          color,
          serif: true,
        );
        _drawMicroBezelLabel(
          canvas,
          '8',
          Offset(size.width * 0.14, size.height * 0.78),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '4',
          Offset(size.width * 0.86, size.height * 0.78),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '6',
          Offset(size.width * 0.5, size.height * 0.93),
          fs,
          color,
        );
      case CustomBezelKind.racingArabic:
        _paintRectDialTicks(
          canvas,
          size,
          color,
          count: 60,
          majorEvery: 5,
          boldMajor: true,
          accent12: true,
        );
        final fs = size.width * 0.068;
        _drawMicroBezelLabel(
          canvas,
          '12',
          Offset(size.width * 0.5, size.height * 0.072),
          fs,
          const Color(0xFFFF453A).withValues(alpha: design.bezelOpacity),
        );
        _drawMicroBezelLabel(
          canvas,
          '6',
          Offset(size.width * 0.5, size.height * 0.928),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '9',
          Offset(size.width * 0.088, size.height * 0.5),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          '3',
          Offset(size.width * 0.912, size.height * 0.5),
          fs,
          color,
        );
      case CustomBezelKind.aviationHud:
        final p = Paint()
          ..color = color
          ..strokeWidth = size.width * 0.007
          ..style = PaintingStyle.stroke;
        // Left & right altitude/speed vertical ladders
        for (final side in [0.065, 0.935]) {
          final x = size.width * side;
          canvas.drawLine(
            Offset(x, size.height * 0.24),
            Offset(x, size.height * 0.76),
            p,
          );
          for (var i = 0; i <= 8; i++) {
            final y = size.height * (0.24 + i * 0.065);
            final tick = size.width * (i % 2 == 0 ? 0.036 : 0.02);
            canvas.drawLine(
              Offset(x, y),
              Offset(side < 0.5 ? x + tick : x - tick, y),
              p,
            );
          }
        }
        // Top heading tape
        canvas.drawLine(
          Offset(size.width * 0.20, size.height * 0.06),
          Offset(size.width * 0.80, size.height * 0.06),
          p,
        );
        _drawMicroBezelLabel(
          canvas,
          '270   N   090',
          Offset(size.width * 0.5, size.height * 0.042),
          size.width * 0.036,
          color,
        );
      case CustomBezelKind.worldCities:
        canvas.drawRRect(
          RRect.fromRectAndRadius(inner, Radius.circular(cornerR)),
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = size.width * 0.005
            ..color = color.withValues(alpha: design.bezelOpacity * 0.45),
        );
        final fs = size.width * 0.038;
        _drawMicroBezelLabel(
          canvas,
          'LON · PAR · DXB',
          Offset(size.width * 0.5, size.height * 0.042),
          fs,
          color,
        );
        _drawMicroBezelLabel(
          canvas,
          'NYC · TYO · SYD',
          Offset(size.width * 0.5, size.height * 0.958),
          fs,
          color,
        );
    }
  }

  static void _paintRectDialTicks(
    Canvas canvas,
    Size size,
    Color color, {
    required int count,
    required int majorEvery,
    double insetFactor = 0.044,
    bool boldMajor = false,
    bool accent12 = false,
  }) {
    final c = Offset(size.width / 2, size.height / 2);
    final rx = size.width * (0.5 - insetFactor);
    final ry = size.height * (0.5 - insetFactor);

    for (var i = 0; i < count; i++) {
      final a = (i / count) * math.pi * 2 - math.pi / 2;
      final cosA = math.cos(a);
      final sinA = math.sin(a);
      const n = 4.2;
      final denom = math.pow(
        math.pow(cosA.abs() / rx, n) + math.pow(sinA.abs() / ry, n),
        1.0 / n,
      );
      final rEdge = 1.0 / denom;
      final isMajor = i % majorEvery == 0;
      final tickLen =
          size.width * (isMajor ? (boldMajor ? 0.056 : 0.042) : 0.021);
      final pOuter = c + Offset(cosA * rEdge, sinA * rEdge);
      final pInner =
          c + Offset(cosA * (rEdge - tickLen), sinA * (rEdge - tickLen));
      final tickColor = (accent12 && i == 0)
          ? const Color(0xFFFF453A)
          : (isMajor ? color : color.withValues(alpha: color.a * 0.55));
      canvas.drawLine(
        pOuter,
        pInner,
        Paint()
          ..color = tickColor
          ..strokeWidth =
              size.width * (isMajor ? (boldMajor ? 0.015 : 0.010) : 0.0045)
          ..strokeCap = StrokeCap.round,
      );
    }
  }

  static void _drawMicroBezelLabel(
    Canvas canvas,
    String text,
    Offset center,
    double fontSize,
    Color color, {
    bool serif = false,
  }) {
    final tp = TextPainter(
      text: TextSpan(
        text: text,
        style: TextStyle(
          color: color,
          fontSize: fontSize,
          fontFamily: serif ? 'Georgia' : null,
          fontWeight: serif ? FontWeight.w600 : FontWeight.w800,
          letterSpacing: fontSize * 0.12,
        ),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(canvas, center - Offset(tp.width / 2, tp.height / 2));
  }

  static void _paintEmblem(
    Canvas canvas,
    Size size,
    CustomEmblemLayer layer,
  ) {
    final center = Offset(layer.x * size.width, layer.y * size.height);
    final dim = layer.size * size.width;
    final primary = layer.color.withValues(alpha: layer.opacity);
    final secondary = layer.secondaryColor.withValues(alpha: layer.opacity);

    canvas.save();
    canvas.translate(center.dx, center.dy);
    canvas.rotate(layer.rotationDeg * math.pi / 180);

    final fillPaint = Paint()
      ..shader = ui.Gradient.linear(
        Offset(-dim * 0.4, -dim * 0.5),
        Offset(dim * 0.4, dim * 0.5),
        [secondary, primary],
      );
    final strokePaint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      ..strokeWidth = dim * 0.075
      ..shader = ui.Gradient.linear(
        Offset(-dim * 0.4, -dim * 0.5),
        Offset(dim * 0.4, dim * 0.5),
        [secondary, primary],
      );
    final glowPaint = layer.glow
        ? (Paint()
          ..color =
              primary.withValues(alpha: (layer.opacity * 0.55).clamp(0, 1))
          ..maskFilter = MaskFilter.blur(BlurStyle.normal, dim * 0.14))
        : null;

    void drawFilledPath(Path p, {Paint? overridePaint}) {
      if (glowPaint != null) canvas.drawPath(p, glowPaint);
      canvas.drawPath(p, overridePaint ?? fillPaint);
    }

    final r = dim * 0.5;
    switch (layer.shape) {
      case CustomEmblemShape.mountainPeak:
        final backPeak = Path()
          ..moveTo(-r * 1.15, r * 0.72)
          ..lineTo(-r * 0.35, -r * 0.36)
          ..lineTo(r * 0.28, r * 0.72)
          ..close();
        drawFilledPath(
          backPeak,
          overridePaint: Paint()
            ..color = Color.lerp(primary, const Color(0xFF000000), 0.32)!
                .withValues(alpha: layer.opacity),
        );
        final mainPeak = Path()
          ..moveTo(-r * 0.72, r * 0.78)
          ..lineTo(r * 0.08, -r * 0.85)
          ..lineTo(r * 1.02, r * 0.78)
          ..close();
        drawFilledPath(mainPeak);
        final snow = Path()
          ..moveTo(r * 0.08, -r * 0.85)
          ..lineTo(-r * 0.18, -r * 0.28)
          ..lineTo(r * 0.02, -r * 0.12)
          ..lineTo(r * 0.18, -r * 0.30)
          ..lineTo(r * 0.36, -r * 0.24)
          ..close();
        canvas.drawPath(
          snow,
          Paint()..color = secondary.withValues(alpha: layer.opacity * 0.92),
        );
      case CustomEmblemShape.mountainRange:
        final range = Path()
          ..moveTo(-r * 1.15, r * 0.55)
          ..lineTo(-r * 0.78, -r * 0.25)
          ..lineTo(-r * 0.48, r * 0.08)
          ..lineTo(-r * 0.08, -r * 0.56)
          ..lineTo(r * 0.28, r * 0.02)
          ..lineTo(r * 0.65, -r * 0.32)
          ..lineTo(r * 1.15, r * 0.55)
          ..close();
        drawFilledPath(range);
        canvas.drawPath(
          range,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.045
            ..color = secondary.withValues(alpha: layer.opacity * 0.85),
        );
      case CustomEmblemShape.compassRose:
        drawFilledPath(
          _starPath(4, r * 0.62, r * 0.16, angleOffset: math.pi / 4),
          overridePaint: Paint()
            ..color = primary.withValues(alpha: layer.opacity * 0.65),
        );
        drawFilledPath(_starPath(4, r, r * 0.24));
        canvas.drawCircle(
          Offset.zero,
          r * 0.14,
          Paint()..color = const Color(0xFF0A0A0E),
        );
        canvas.drawCircle(Offset.zero, r * 0.08, Paint()..color = secondary);
      case CustomEmblemShape.crown:
        final crown = Path()
          ..moveTo(-r * 0.82, r * 0.55)
          ..lineTo(-r * 0.95, -r * 0.35)
          ..lineTo(-r * 0.42, r * 0.05)
          ..lineTo(0, -r * 0.72)
          ..lineTo(r * 0.42, r * 0.05)
          ..lineTo(r * 0.95, -r * 0.35)
          ..lineTo(r * 0.82, r * 0.55)
          ..close();
        drawFilledPath(crown);
        canvas.drawRRect(
          RRect.fromRectAndRadius(
            Rect.fromLTRB(-r * 0.82, r * 0.58, r * 0.82, r * 0.74),
            Radius.circular(r * 0.08),
          ),
          Paint()..color = secondary,
        );
        for (final tip in [
          Offset(-r * 0.95, -r * 0.42),
          Offset(0, -r * 0.80),
          Offset(r * 0.95, -r * 0.42),
        ]) {
          canvas.drawCircle(tip, r * 0.09, Paint()..color = secondary);
        }
      case CustomEmblemShape.lightning:
        drawFilledPath(
          Path()
            ..moveTo(r * 0.14, -r * 0.92)
            ..lineTo(-r * 0.56, r * 0.08)
            ..lineTo(-r * 0.04, r * 0.08)
            ..lineTo(-r * 0.24, r * 0.92)
            ..lineTo(r * 0.58, -r * 0.12)
            ..lineTo(r * 0.06, -r * 0.12)
            ..close(),
        );
      case CustomEmblemShape.star:
        drawFilledPath(_starPath(5, r * 0.94, r * 0.40));
      case CustomEmblemShape.diamond:
        final gem = Path()
          ..moveTo(0, -r * 0.92)
          ..lineTo(r * 0.74, -r * 0.18)
          ..lineTo(0, r * 0.92)
          ..lineTo(-r * 0.74, -r * 0.18)
          ..close();
        drawFilledPath(gem);
        canvas.drawPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..lineTo(r * 0.34, -r * 0.18)
            ..lineTo(0, r * 0.92)
            ..lineTo(-r * 0.34, -r * 0.18)
            ..close(),
          Paint()..color = const Color(0x38FFFFFF),
        );
      case CustomEmblemShape.crescent:
        final outer = Path()
          ..addOval(Rect.fromCircle(center: Offset.zero, radius: r * 0.85));
        final inner = Path()
          ..addOval(
            Rect.fromCircle(
              center: Offset(r * 0.34, -r * 0.18),
              radius: r * 0.70,
            ),
          );
        drawFilledPath(Path.combine(PathOperation.difference, outer, inner));
      case CustomEmblemShape.shield:
        final shield = Path()
          ..moveTo(0, -r * 0.88)
          ..lineTo(r * 0.76, -r * 0.56)
          ..quadraticBezierTo(r * 0.74, r * 0.38, 0, r * 0.92)
          ..quadraticBezierTo(-r * 0.74, r * 0.38, -r * 0.76, -r * 0.56)
          ..close();
        drawFilledPath(shield);
        canvas.drawPath(
          shield,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.08
            ..color = secondary,
        );
      case CustomEmblemShape.wave:
        drawFilledPath(
          Path()
            ..moveTo(-r * 0.92, r * 0.36)
            ..cubicTo(-r * 0.55, -r * 0.72, r * 0.25, -r * 0.88, r * 0.56, -r * 0.28)
            ..cubicTo(r * 0.22, -r * 0.42, -r * 0.05, -r * 0.08, r * 0.18, r * 0.14)
            ..cubicTo(r * 0.44, r * 0.26, r * 0.72, r * 0.06, r * 0.94, r * 0.36)
            ..lineTo(r * 0.94, r * 0.62)
            ..lineTo(-r * 0.92, r * 0.62)
            ..close(),
        );
      case CustomEmblemShape.ringOrbit:
        final coreR = r * 0.42;
        if (glowPaint != null) {
          canvas.drawCircle(Offset.zero, coreR * 1.25, glowPaint);
        }
        canvas.drawCircle(
          Offset.zero,
          coreR,
          Paint()
            ..shader = ui.Gradient.radial(
              Offset(-coreR * 0.32, -coreR * 0.32),
              coreR * 1.45,
              [secondary, primary, const Color(0xFF0A0A16)],
              const [0.0, 0.55, 1.0],
            ),
        );
        final ringRect = Rect.fromCenter(
          center: Offset.zero,
          width: r * 1.95,
          height: r * 0.58,
        );
        if (glowPaint != null) {
          canvas.drawOval(
            ringRect,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = r * 0.16
              ..color = secondary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.12),
          );
        }
        canvas.drawOval(
          ringRect,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.10
            ..shader = ui.Gradient.linear(
              Offset(-r, 0),
              Offset(r, 0),
              [primary, secondary, primary],
              const [0.0, 0.5, 1.0],
            ),
        );
      case CustomEmblemShape.flame:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..cubicTo(r * 0.58, -r * 0.32, r * 0.76, r * 0.34, 0, r * 0.90)
            ..cubicTo(-r * 0.76, r * 0.34, -r * 0.58, -r * 0.32, 0, -r * 0.92)
            ..close(),
        );
        canvas.drawPath(
          Path()
            ..moveTo(0, -r * 0.22)
            ..cubicTo(r * 0.30, r * 0.14, r * 0.32, r * 0.56, 0, r * 0.76)
            ..cubicTo(-r * 0.32, r * 0.56, -r * 0.30, r * 0.14, 0, -r * 0.22)
            ..close(),
          Paint()..color = secondary,
        );
      case CustomEmblemShape.heart:
        drawFilledPath(
          Path()
            ..moveTo(0, r * 0.76)
            ..cubicTo(-r * 1.08, r * 0.12, -r * 0.96, -r * 0.84, 0, -r * 0.30)
            ..cubicTo(r * 0.96, -r * 0.84, r * 1.08, r * 0.12, 0, r * 0.76)
            ..close(),
        );
      case CustomEmblemShape.anchor:
        final p = Path()
          ..moveTo(0, -r * 0.55)
          ..lineTo(0, r * 0.72)
          ..moveTo(-r * 0.42, -r * 0.22)
          ..lineTo(r * 0.42, -r * 0.22)
          ..moveTo(-r * 0.68, r * 0.24)
          ..quadraticBezierTo(-r * 0.52, r * 0.82, 0, r * 0.76)
          ..quadraticBezierTo(r * 0.52, r * 0.82, r * 0.68, r * 0.24);
        if (glowPaint != null) {
          canvas.drawPath(
            p,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.11
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(p, strokePaint);
        canvas.drawCircle(
          Offset(0, -r * 0.68),
          r * 0.18,
          strokePaint,
        );
      case CustomEmblemShape.airplane:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.90)
            ..lineTo(r * 0.14, -r * 0.22)
            ..lineTo(r * 0.90, r * 0.12)
            ..lineTo(r * 0.90, r * 0.28)
            ..lineTo(r * 0.14, r * 0.14)
            ..lineTo(r * 0.12, r * 0.62)
            ..lineTo(r * 0.42, r * 0.80)
            ..lineTo(r * 0.42, r * 0.90)
            ..lineTo(0, r * 0.78)
            ..lineTo(-r * 0.42, r * 0.90)
            ..lineTo(-r * 0.42, r * 0.80)
            ..lineTo(-r * 0.12, r * 0.62)
            ..lineTo(-r * 0.14, r * 0.14)
            ..lineTo(-r * 0.90, r * 0.28)
            ..lineTo(-r * 0.90, r * 0.12)
            ..lineTo(-r * 0.14, -r * 0.22)
            ..close(),
        );
      case CustomEmblemShape.steeringWheel:
        final wheel = Path()
          ..addOval(Rect.fromCircle(center: Offset.zero, radius: r * 0.82))
          ..moveTo(-r * 0.78, -r * 0.05)
          ..lineTo(r * 0.78, -r * 0.05)
          ..moveTo(0, r * 0.15)
          ..lineTo(0, r * 0.80);
        if (glowPaint != null) {
          canvas.drawPath(
            wheel,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.12
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(wheel, strokePaint);
        canvas.drawCircle(Offset.zero, r * 0.22, fillPaint);
      case CustomEmblemShape.sunburst:
        drawFilledPath(_starPath(12, r * 0.92, r * 0.52));
        canvas.drawCircle(Offset.zero, r * 0.34, Paint()..color = secondary);
      case CustomEmblemShape.hexagon:
        final hex = Path();
        for (var i = 0; i < 6; i++) {
          final a = i * math.pi / 3 - math.pi / 6;
          final pt = Offset(math.cos(a) * r * 0.88, math.sin(a) * r * 0.88);
          if (i == 0) {
            hex.moveTo(pt.dx, pt.dy);
          } else {
            hex.lineTo(pt.dx, pt.dy);
          }
        }
        hex.close();
        drawFilledPath(hex);
        canvas.drawPath(
          hex,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = r * 0.08
            ..color = secondary,
        );
      case CustomEmblemShape.infinity:
        final inf = Path()
          ..moveTo(0, 0)
          ..cubicTo(r * 0.45, -r * 0.65, r * 0.95, -r * 0.45, r * 0.92, 0)
          ..cubicTo(r * 0.95, r * 0.45, r * 0.45, r * 0.65, 0, 0)
          ..cubicTo(-r * 0.45, -r * 0.65, -r * 0.95, -r * 0.45, -r * 0.92, 0)
          ..cubicTo(-r * 0.95, r * 0.45, -r * 0.45, r * 0.65, 0, 0);
        if (glowPaint != null) {
          canvas.drawPath(
            inf,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.13
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.15),
          );
        }
        canvas.drawPath(inf, strokePaint);
      case CustomEmblemShape.musicNote:
        final stem = Path()
          ..moveTo(-r * 0.12, r * 0.52)
          ..lineTo(-r * 0.12, -r * 0.62)
          ..lineTo(r * 0.62, -r * 0.80)
          ..lineTo(r * 0.62, r * 0.38);
        if (glowPaint != null) {
          canvas.drawCircle(Offset(-r * 0.32, r * 0.56), r * 0.28, glowPaint);
          canvas.drawCircle(Offset(r * 0.42, r * 0.42), r * 0.28, glowPaint);
          canvas.drawPath(
            stem,
            Paint()
              ..style = PaintingStyle.stroke
              ..strokeWidth = dim * 0.12
              ..color = primary.withValues(alpha: layer.opacity * 0.45)
              ..maskFilter = MaskFilter.blur(BlurStyle.normal, r * 0.14),
          );
        }
        canvas.drawCircle(Offset(-r * 0.32, r * 0.56), r * 0.24, fillPaint);
        canvas.drawCircle(Offset(r * 0.42, r * 0.42), r * 0.24, fillPaint);
        canvas.drawPath(stem, strokePaint);
      case CustomEmblemShape.paw:
        drawFilledPath(
          Path()
            ..addOval(
              Rect.fromCenter(
                center: Offset(0, r * 0.28),
                width: r * 0.95,
                height: r * 0.76,
              ),
            ),
        );
        for (final toe in [
          Offset(-r * 0.56, -r * 0.18),
          Offset(-r * 0.20, -r * 0.52),
          Offset(r * 0.20, -r * 0.52),
          Offset(r * 0.56, -r * 0.18),
        ]) {
          canvas.drawOval(
            Rect.fromCenter(center: toe, width: r * 0.32, height: r * 0.42),
            Paint()..color = secondary,
          );
        }
      case CustomEmblemShape.rocket:
        drawFilledPath(
          Path()
            ..moveTo(0, -r * 0.92)
            ..quadraticBezierTo(r * 0.42, -r * 0.35, r * 0.34, r * 0.42)
            ..lineTo(-r * 0.34, r * 0.42)
            ..quadraticBezierTo(-r * 0.42, -r * 0.35, 0, -r * 0.92)
            ..close(),
        );
        // Fins + window
        canvas.drawPath(
          Path()
            ..moveTo(-r * 0.34, r * 0.12)
            ..lineTo(-r * 0.68, r * 0.58)
            ..lineTo(-r * 0.30, r * 0.46)
            ..close()
            ..moveTo(r * 0.34, r * 0.12)
            ..lineTo(r * 0.68, r * 0.58)
            ..lineTo(r * 0.30, r * 0.46)
            ..close(),
          Paint()..color = secondary,
        );
        canvas.drawCircle(
          Offset(0, -r * 0.14),
          r * 0.17,
          Paint()..color = const Color(0xFF0A1020),
        );
      case CustomEmblemShape.leaf:
        final leaf = Path()
          ..moveTo(0, -r * 0.90)
          ..cubicTo(r * 0.78, -r * 0.42, r * 0.74, r * 0.46, 0, r * 0.85)
          ..cubicTo(-r * 0.74, r * 0.46, -r * 0.78, -r * 0.42, 0, -r * 0.90)
          ..close();
        drawFilledPath(leaf);
        canvas.drawLine(
          Offset(0, -r * 0.62),
          Offset(0, r * 0.88),
          Paint()
            ..color = secondary
            ..strokeWidth = r * 0.08
            ..strokeCap = StrokeCap.round,
        );
      case CustomEmblemShape.skull:
        drawFilledPath(
          Path()
            ..addOval(
              Rect.fromCenter(
                center: Offset(0, -r * 0.12),
                width: r * 1.45,
                height: r * 1.32,
              ),
            )
            ..addRRect(
              RRect.fromRectAndRadius(
                Rect.fromCenter(
                  center: Offset(0, r * 0.54),
                  width: r * 0.84,
                  height: r * 0.52,
                ),
                Radius.circular(r * 0.16),
              ),
            ),
        );
        final eye = Paint()..color = const Color(0xFF0A0A0E);
        canvas.drawCircle(Offset(-r * 0.30, -r * 0.08), r * 0.20, eye);
        canvas.drawCircle(Offset(r * 0.30, -r * 0.08), r * 0.20, eye);
        canvas.drawPath(
          Path()
            ..moveTo(0, r * 0.14)
            ..lineTo(-r * 0.10, r * 0.34)
            ..lineTo(r * 0.10, r * 0.34)
            ..close(),
          eye,
        );
    }

    canvas.restore();
  }

  static Path _starPath(
    int points,
    double outerR,
    double innerR, {
    double angleOffset = 0,
  }) {
    final path = Path();
    for (var i = 0; i < points * 2; i++) {
      final r = i.isEven ? outerR : innerR;
      final a = (i * math.pi / points) - math.pi / 2 + angleOffset;
      final pt = Offset(math.cos(a) * r, math.sin(a) * r);
      if (i == 0) {
        path.moveTo(pt.dx, pt.dy);
      } else {
        path.lineTo(pt.dx, pt.dy);
      }
    }
    return path..close();
  }

  static void _paintTextLayer(Canvas canvas, Size size, CustomTextLayer layer) {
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

  /// Approximates the watchOS 26.2 Photos (`NTKParmesan`) live style color
  /// filter for previewing `bw`, `monotone`, `duotone`, `tritone`,
  /// `colorBackdrop`, and `colorBackdropMono` without mutating the exported
  /// master JPEG.
  static ColorFilter? watchOsPhotoStyleFilter(CustomFaceDesign design) {
    final styleToken = design.styleColorToken ?? '';
    switch (design.photoStyle) {
      case 'bw':
        return ColorFilter.matrix(_saturationMatrix(0.0));
      case 'monotone':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        final dark = Color.lerp(const Color(0xFF000000), tint, 0.24)!;
        final light = Color.lerp(tint, const Color(0xFFFFFFFF), 0.32)!;
        return ColorFilter.matrix(_duotoneMatrix(dark, light));
      case 'duotone':
        final (primary, secondary) = StudioTimeColorOption.duotoneColorsFor(
          styleToken.isEmpty ? 'standard.red' : styleToken,
        );
        final pLum = primary.computeLuminance();
        final sLum = secondary.computeLuminance();
        final dark = pLum <= sLum
            ? Color.lerp(const Color(0xFF05070D), primary, 0.58)!
            : Color.lerp(const Color(0xFF05070D), secondary, 0.58)!;
        final light = pLum <= sLum ? secondary : primary;
        return ColorFilter.matrix(_duotoneMatrix(dark, light));
      case 'tritone':
        final (shadow, mid, hi) = StudioTimeColorOption.tritoneColorsFor(
          styleToken.isEmpty ? 'tritone.tritone-01' : styleToken,
        );
        return ColorFilter.matrix(_tritoneMatrix(shadow, mid, hi));
      case 'colorBackdrop':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        return ColorFilter.matrix(_backdropTintMatrix(tint, monochrome: false));
      case 'colorBackdropMono':
        final tint = StudioTimeColorOption.previewColorFor(
          styleToken.isEmpty ? design.timeColorToken : styleToken,
        );
        return ColorFilter.matrix(_backdropTintMatrix(tint, monochrome: true));
      default:
        return null;
    }
  }

  static List<double> _duotoneMatrix(Color dark, Color light) {
    final dr = dark.r;
    final dg = dark.g;
    final db = dark.b;
    final lr = light.r - dr;
    final lg = light.g - dg;
    final lb = light.b - db;
    return [
      lr * 0.2126, lr * 0.7152, lr * 0.0722, 0, dr * 255.0,
      lg * 0.2126, lg * 0.7152, lg * 0.0722, 0, dg * 255.0,
      lb * 0.2126, lb * 0.7152, lb * 0.0722, 0, db * 255.0,
      0, 0, 0, 1, 0,
    ];
  }

  static List<double> _tritoneMatrix(Color shadow, Color mid, Color hi) {
    final sr = shadow.r;
    final sg = shadow.g;
    final sb = shadow.b;
    final mr = mid.r;
    final mg = mid.g;
    final mb = mid.b;
    final hr = hi.r;
    final hg = hi.g;
    final hb = hi.b;
    return [
      (mr - sr) * 0.55 + (hr - mr) * 0.35, (hr - sr) * 0.45, (mr - sr) * 0.15, 0, sr * 255.0,
      (mr - sg) * 0.20, (mg - sg) * 0.55 + (hg - mg) * 0.45, (hg - sg) * 0.25, 0, sg * 255.0,
      (mb - sb) * 0.15, (hb - sb) * 0.30, (mb - sb) * 0.45 + (hb - mb) * 0.50, 0, sb * 255.0,
      0, 0, 0, 1, 0,
    ];
  }

  static List<double> _backdropTintMatrix(
    Color tint, {
    required bool monochrome,
  }) {
    const strength = 0.52;
    final inv = 1.0 - strength;
    final tr = tint.r * strength * 255.0;
    final tg = tint.g * strength * 255.0;
    final tb = tint.b * strength * 255.0;
    if (monochrome) {
      return [
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tr,
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tg,
        inv * 0.2126, inv * 0.7152, inv * 0.0722, 0, tb,
        0, 0, 0, 1, 0,
      ];
    }
    return [
      inv, 0, 0, 0, tr,
      0, inv, 0, 0, tg,
      0, 0, inv, 0, tb,
      0, 0, 0, 1, 0,
    ];
  }
}

/// Interactive Flutter `CustomPainter` rendering the full Watch stage preview
/// (Background -> Simulated WatchOS Clock -> 3D Foreground Depth Overlay, OR
/// Live 12-Wedge Mirror Kaleidoscope + Analog Hands + Magnetic Snap Guides +
/// 3D Photo Brush Painting Highlight).
class CustomFaceStagePainter extends CustomPainter {
  final CustomFaceDesign design;
  final ui.Image? userPhoto;
  final Map<String, ui.Image> stickerImages;
  final double kaleidoscopeAngleRad;
  final String? selectedLayerId;
  final bool showDepthBrushOverlay;
  final bool showSnapX;
  final bool showSnapY;

  const CustomFaceStagePainter({
    required this.design,
    this.userPhoto,
    this.stickerImages = const {},
    this.kaleidoscopeAngleRad = 0.0,
    this.selectedLayerId,
    this.showDepthBrushOverlay = false,
    this.showSnapX = false,
    this.showSnapY = false,
  });

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 0 || size.height <= 0) return;
    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      CustomFaceRenderer.paintKaleidoscopePreview(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
        crownAngleRad: kaleidoscopeAngleRad,
      );
      return;
    }

    final rect = Offset.zero & size;
    final styleFilter = CustomFaceRenderer.watchOsPhotoStyleFilter(design);
    final tintForeground =
        styleFilter != null &&
        design.photoStyle != 'colorBackdrop' &&
        design.photoStyle != 'colorBackdropMono';

    if (styleFilter != null) {
      canvas.saveLayer(rect, Paint()..colorFilter = styleFilter);
    }
    CustomFaceRenderer.paintBackgroundAndBaseLayers(
      canvas,
      size,
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
      includeForegroundLayersInBase: false,
    );
    if (styleFilter != null) {
      canvas.restore();
    }

    CustomFaceRenderer.paintSimulatedParmesanClock(canvas, size, design);

    if (CustomFaceRenderer.hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    )) {
      if (tintForeground) {
        canvas.saveLayer(rect, Paint()..colorFilter = styleFilter);
      }
      CustomFaceRenderer.paintForegroundDepthLayers(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
      );
      if (tintForeground) {
        canvas.restore();
      }
    }

    if (showDepthBrushOverlay) {
      CustomFaceRenderer.paintDepthBrushEditorHighlight(
        canvas,
        size,
        design.depthBrushStrokes,
      );
    }

    // Magnetic center alignment hairlines while dragging
    if (showSnapX || showSnapY) {
      final guide = Paint()
        ..color = const Color(0xAAFF9F0A)
        ..strokeWidth = 1.0;
      if (showSnapX) {
        canvas.drawLine(
          Offset(size.width * 0.5, 0),
          Offset(size.width * 0.5, size.height),
          guide,
        );
      }
      if (showSnapY) {
        canvas.drawLine(
          Offset(0, size.height * 0.5),
          Offset(size.width, size.height * 0.5),
          guide,
        );
      }
    }

    if (selectedLayerId != null && !showDepthBrushOverlay) {
      Offset? anchor;
      for (final s in design.stickerLayers) {
        if (s.id == selectedLayerId) {
          anchor = Offset(s.x * size.width, s.y * size.height);
        }
      }
      for (final e in design.emblemLayers) {
        if (e.id == selectedLayerId) {
          anchor = Offset(e.x * size.width, e.y * size.height);
        }
      }
      for (final t in design.textLayers) {
        if (t.id == selectedLayerId) {
          anchor = t.arcMode == CustomTextArcMode.none
              ? Offset(t.x * size.width, t.y * size.height)
              : CustomFaceRenderer.curvedTextAnchor(size, t);
        }
      }
      if (anchor != null) {
        canvas.drawCircle(
          anchor,
          size.width * 0.045,
          Paint()
            ..style = PaintingStyle.stroke
            ..strokeWidth = 1.5
            ..color = const Color(0xCCFF9F0A),
        );
      }
    }
  }

  @override
  bool shouldRepaint(covariant CustomFaceStagePainter old) =>
      old.design != design ||
      old.userPhoto != userPhoto ||
      old.stickerImages != stickerImages ||
      old.kaleidoscopeAngleRad != kaleidoscopeAngleRad ||
      old.selectedLayerId != selectedLayerId ||
      old.showDepthBrushOverlay != showDepthBrushOverlay ||
      old.showSnapX != showSnapX ||
      old.showSnapY != showSnapY;
}

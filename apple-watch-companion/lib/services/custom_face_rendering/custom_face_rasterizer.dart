import 'dart:convert';
import 'dart:math' as math;
import 'dart:typed_data' show BytesBuilder;
import 'dart:ui' as ui;
import 'package:flutter/foundation.dart';
import 'package:image/image.dart' as img;
import '../../models/custom_face_design.dart';
import 'custom_face_compositor.dart';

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

/// Off-screen high-DPI rasterizer and bounded JPEG/PNG encoder for Watch export
/// (`552×672` Parmesan v2 + `mask.style = 1` RGBA PNG, `512×512` Kaleidoscope,
/// and `422×514` Live Motion RGBA frames).
abstract final class CustomFaceRasterizer {
  static const int parmesanWidth = 552;
  static const int parmesanHeight = 672;
  static const int kaleidoscopeSize = 512;

  static const int minResourceBytes = 1000;
  static const int maxParmesanBytes = 4000000;
  static const int maxKaleidoscopeBytes = 2000000;

  /// Renders the Watch-ready JPEG (and optional fullColor RGBA foreground mask
  /// PNG when [CustomFaceLayerPainter.hasPaintableForeground] is true).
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
          CustomFaceCompositor.paintBackgroundAndBaseLayers(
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

    final hasFg = CustomFaceCompositor.hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    final baseRgba = await _rasterize(parmesanWidth, parmesanHeight, (
      canvas,
      size,
    ) {
      CustomFaceCompositor.paintBackgroundAndBaseLayers(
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
        CustomFaceCompositor.paintForegroundDepthLayers(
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
    final hasFg = CustomFaceCompositor.hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    return _rasterize(width, height, (canvas, size) {
      CustomFaceCompositor.paintBackgroundAndBaseLayers(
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
    void Function(ui.Canvas canvas, ui.Size size) painter,
  ) async {
    final recorder = ui.PictureRecorder();
    final canvas = ui.Canvas(
      recorder,
      ui.Rect.fromLTWH(0, 0, width.toDouble(), height.toDouble()),
    );
    painter(canvas, ui.Size(width.toDouble(), height.toDouble()));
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
}

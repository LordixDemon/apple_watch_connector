import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';
import 'custom_face_backdrop_painter.dart';
import 'custom_face_bezel_painter.dart';
import 'custom_face_color_filters.dart';
import 'custom_face_emblem_painter.dart';
import 'custom_face_layer_painter.dart';
import 'custom_face_text_painter.dart';

/// Orchestrates full base and foreground 3D depth layer passes across backdrop,
/// post-processing, complication pods, bezels, stickers, emblems, and text.
abstract final class CustomFaceCompositor {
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
          CustomFaceColorFilters.saturationMatrix(design.saturation),
        );
      }
      canvas.saveLayer(rect, layerPaint);
      CustomFaceBackdropPainter.paintBackground(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        motionPhase: motionPhase,
      );
      canvas.restore();
    } else {
      CustomFaceBackdropPainter.paintBackground(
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
      CustomFaceBackdropPainter.paintGradingOverlay(
        canvas,
        rect,
        design.brightness,
        design.contrast,
      );
    }

    // 3. Organic Film Grain
    if (design.filmGrain > 0.01) {
      CustomFaceBackdropPainter.paintFilmGrain(canvas, size, design.filmGrain);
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
      CustomFaceBackdropPainter.paintTimeScrim(canvas, size, design);
    }

    // 6. Complication Frame Pods aligned to exact watchOS 26.2 slot coords!
    if (design.complicationPodStyle != CustomComplicationPodStyle.none &&
        design.engine == CustomFaceEngine.photosStudio) {
      CustomFaceLayerPainter.paintComplicationPods(canvas, size, design);
    }

    // 7. Base bezel
    if (design.bezelKind != CustomBezelKind.none &&
        (includeForegroundLayersInBase || !design.bezelInFrontOfClock)) {
      CustomFaceBezelPainter.paintBezel(canvas, size, design);
    }

    // 8. Base stickers
    for (final sticker in design.stickerLayers) {
      if (!sticker.visible) continue;
      if (includeForegroundLayersInBase || !sticker.inFrontOfClock) {
        final imgObj = stickerImages[sticker.imagePath];
        if (imgObj != null) {
          CustomFaceLayerPainter.paintSticker(canvas, size, sticker, imgObj);
        }
      }
    }

    // 9. Base emblems
    for (final emblem in design.emblemLayers) {
      if (!emblem.visible) continue;
      if (includeForegroundLayersInBase || !emblem.inFrontOfClock) {
        CustomFaceEmblemPainter.paintEmblem(canvas, size, emblem);
      }
    }

    // 10. Base text layers
    for (final text in design.textLayers) {
      if (!text.visible || text.text.trim().isEmpty) continue;
      if (includeForegroundLayersInBase || !text.inFrontOfClock) {
        CustomFaceTextPainter.paintTextLayer(canvas, size, text);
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
      CustomFaceLayerPainter.paintPhotoDepthCutout(
        canvas,
        size,
        design,
        userPhoto,
      );
    }

    // 2. Foreground Bezel
    if (design.bezelKind != CustomBezelKind.none &&
        design.bezelInFrontOfClock) {
      CustomFaceBezelPainter.paintBezel(canvas, size, design);
    }

    // 3. Foreground PNG Stickers
    for (final sticker in design.stickerLayers) {
      if (!sticker.visible || !sticker.inFrontOfClock) continue;
      final imgObj = stickerImages[sticker.imagePath];
      if (imgObj != null) {
        CustomFaceLayerPainter.paintSticker(canvas, size, sticker, imgObj);
      }
    }

    // 4. Foreground Emblems
    for (final emblem in design.emblemLayers) {
      if (emblem.visible && emblem.inFrontOfClock) {
        CustomFaceEmblemPainter.paintEmblem(canvas, size, emblem);
      }
    }

    // 5. Foreground Text
    for (final text in design.textLayers) {
      if (text.visible &&
          text.inFrontOfClock &&
          text.text.trim().isNotEmpty) {
        CustomFaceTextPainter.paintTextLayer(canvas, size, text);
      }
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
    CustomFaceLayerPainter.paintKaleidoscopePreview(
      canvas,
      size,
      design,
      crownAngleRad: crownAngleRad,
      paintBaseArtwork: (c, s) => paintBackgroundAndBaseLayers(
        c,
        s,
        design,
        userPhoto: userPhoto,
        stickerImages: stickerImages,
        includeForegroundLayersInBase: true,
      ),
    );
  }
}

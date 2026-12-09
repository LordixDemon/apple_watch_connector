import 'dart:ui' as ui;
import 'package:flutter/foundation.dart';
import '../models/custom_face_design.dart';
import 'custom_face_rendering/custom_face_color_filters.dart';
import 'custom_face_rendering/custom_face_compositor.dart';
import 'custom_face_rendering/custom_face_layer_painter.dart';
import 'custom_face_rendering/custom_face_rasterizer.dart';
import 'custom_face_rendering/custom_face_text_painter.dart';

export 'custom_face_rendering/custom_face_rasterizer.dart'
    show RenderedCustomFaceAssets;
export 'custom_face_rendering/custom_face_stage_painter.dart'
    show CustomFaceStagePainter;

/// Unified high-DPI renderer shared between the interactive 60 FPS Studio
/// preview and the native Watch export pipeline (`552×672` for Parmesan v2 +
/// fullColor `mask.style = 1`, `512×512` for live Metal Kaleidoscope).
abstract final class CustomFaceRenderer {
  static const int parmesanWidth = CustomFaceRasterizer.parmesanWidth;
  static const int parmesanHeight = CustomFaceRasterizer.parmesanHeight;
  static const int kaleidoscopeSize = CustomFaceRasterizer.kaleidoscopeSize;

  static const int minResourceBytes = CustomFaceRasterizer.minResourceBytes;
  static const int maxParmesanBytes = CustomFaceRasterizer.maxParmesanBytes;
  static const int maxKaleidoscopeBytes =
      CustomFaceRasterizer.maxKaleidoscopeBytes;

  /// Returns `true` only when there is at least one visible foreground element
  /// that will actually paint pixels onto the watchOS `mask.style = 1` RGBA
  /// layer (skipping missing sticker files or unset photos so we never emit an
  /// empty transparent `mask.png`).
  static bool hasPaintableForeground(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) => CustomFaceCompositor.hasPaintableForeground(
    design,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
  );

  /// Renders the Watch-ready JPEG (and optional fullColor RGBA foreground mask
  /// PNG when [hasPaintableForeground] is true).
  static Future<RenderedCustomFaceAssets> renderForWatch(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    Uint8List? motionVideoBytes,
  }) => CustomFaceRasterizer.renderForWatch(
    design,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
    motionVideoBytes: motionVideoBytes,
  );

  /// Renders a single procedural animation frame (0..1 phase) at `422×514` RGBA
  /// for encoding into a live watchOS 26.2 `.mov` motion clip!
  static Future<Uint8List> renderMotionFrameRgba(
    CustomFaceDesign design,
    double phase, {
    int width = 422,
    int height = 514,
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) => CustomFaceRasterizer.renderMotionFrameRgba(
    design,
    phase,
    width: width,
    height: height,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
  );

  @visibleForTesting
  static Uint8List ensurePngMinBytes(Uint8List png, int targetBytes) =>
      CustomFaceRasterizer.ensurePngMinBytes(png, targetBytes);

  /// Paints background canvas, blur/saturation/grain/grading/vignette/scrim,
  /// complication pods, and all non-foreground layers.
  static void paintBackgroundAndBaseLayers(
    ui.Canvas canvas,
    ui.Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    bool includeForegroundLayersInBase = false,
    double motionPhase = 0.0,
  }) => CustomFaceCompositor.paintBackgroundAndBaseLayers(
    canvas,
    size,
    design,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
    includeForegroundLayersInBase: includeForegroundLayersInBase,
    motionPhase: motionPhase,
  );

  /// Paints ONLY foreground 3D elements (`inFrontOfClock` bezel/stickers/
  /// emblems/text AND painted 3D photo depth cutout strokes) onto a
  /// transparent RGBA canvas exported directly as `mask.style = 1`!
  static void paintForegroundDepthLayers(
    ui.Canvas canvas,
    ui.Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
  }) => CustomFaceCompositor.paintForegroundDepthLayers(
    canvas,
    size,
    design,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
  );

  /// Translucent ruby highlight drawn ONLY while the user is actively painting
  /// in 3D Depth Brush mode inside the Studio stage.
  static void paintDepthBrushEditorHighlight(
    ui.Canvas canvas,
    ui.Size size,
    List<CustomDepthBrushStroke> strokes,
  ) => CustomFaceLayerPainter.paintDepthBrushEditorHighlight(
    canvas,
    size,
    strokes,
  );

  /// Paints the simulated live watchOS 26.2 clock inside the Studio preview
  /// using the exact normalized rects from `NTKParmesanTimeLayout`.
  static void paintSimulatedParmesanClock(
    ui.Canvas canvas,
    ui.Size size,
    CustomFaceDesign design, {
    String hours = '10',
    String minutes = '09',
  }) => CustomFaceTextPainter.paintSimulatedParmesanClock(
    canvas,
    size,
    design,
    hours: hours,
    minutes: minutes,
  );

  /// Paints a live 12-wedge mirror Kaleidoscope preview + Apple Watch analog
  /// hands for `CustomFaceEngine.kaleidoscopeStudio`.
  static void paintKaleidoscopePreview(
    ui.Canvas canvas,
    ui.Size size,
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    Map<String, ui.Image> stickerImages = const {},
    double crownAngleRad = 0.0,
  }) => CustomFaceCompositor.paintKaleidoscopePreview(
    canvas,
    size,
    design,
    userPhoto: userPhoto,
    stickerImages: stickerImages,
    crownAngleRad: crownAngleRad,
  );

  /// Visual center point of a curved text inscription along its dial arc.
  static ui.Offset curvedTextAnchor(ui.Size size, CustomTextLayer layer) =>
      CustomFaceTextPainter.curvedTextAnchor(size, layer);

  /// Approximates the watchOS 26.2 Photos (`NTKParmesan`) live style color
  /// filter for previewing `bw`, `monotone`, `duotone`, `tritone`,
  /// `colorBackdrop`, and `colorBackdropMono` without mutating the exported
  /// master JPEG.
  static ui.ColorFilter? watchOsPhotoStyleFilter(CustomFaceDesign design) =>
      CustomFaceColorFilters.watchOsPhotoStyleFilter(design);
}

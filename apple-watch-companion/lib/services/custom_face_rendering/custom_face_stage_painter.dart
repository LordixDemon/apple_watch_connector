import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../models/custom_face_design.dart';
import 'custom_face_backdrop_painter.dart';
import 'custom_face_color_filters.dart';
import 'custom_face_compositor.dart';
import 'custom_face_layer_painter.dart';
import 'custom_face_text_painter.dart';

/// Interactive Flutter `CustomPainter` rendering the full Watch stage preview
/// (Background -> Simulated WatchOS Clock -> 3D Foreground Depth Overlay, OR
/// Live 12-Wedge Mirror Kaleidoscope + Analog Hands + Magnetic Snap Guides +
/// 3D Photo Brush Painting Highlight).
class CustomFaceStagePainter extends CustomPainter {
  static final Paint _styleLayerPaint = Paint();
  static final Paint _snapGuidePaint = Paint()
    ..color = const Color(0xAAFF9F0A)
    ..strokeWidth = 1.0;
  static final Paint _selectionRingPaint = Paint()
    ..style = PaintingStyle.stroke
    ..strokeWidth = 1.5
    ..color = const Color(0xCCFF9F0A);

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

  bool _canApplyStyleFilterDirectlyToBase() {
    final isSingleRectBackdrop =
        design.backgroundKind == CustomBackgroundKind.solid ||
        design.backgroundKind == CustomBackgroundKind.linearGradient ||
        design.backgroundKind == CustomBackgroundKind.radialGradient ||
        (design.backgroundKind == CustomBackgroundKind.photo &&
            userPhoto == null);
    if (!isSingleRectBackdrop) return false;
    if (design.blurAmount > 0.1 ||
        (design.saturation - 1.0).abs() > 0.02 ||
        design.brightness.abs() > 0.005 ||
        (design.contrast - 1.0).abs() > 0.005 ||
        design.filmGrain > 0.01 ||
        design.vignette > 0.01 ||
        design.timeScrim > 0.01 ||
        design.complicationPodStyle != CustomComplicationPodStyle.none) {
      return false;
    }
    if (design.bezelKind != CustomBezelKind.none &&
        !design.bezelInFrontOfClock) {
      return false;
    }
    if (design.stickerLayers.any(
      (s) =>
          s.visible &&
          !s.inFrontOfClock &&
          stickerImages.containsKey(s.imagePath),
    )) {
      return false;
    }
    if (design.emblemLayers.any((e) => e.visible && !e.inFrontOfClock)) {
      return false;
    }
    if (design.textLayers.any(
      (t) => t.visible && !t.inFrontOfClock && t.text.trim().isNotEmpty,
    )) {
      return false;
    }
    return true;
  }

  @override
  void paint(Canvas canvas, Size size) {
    if (size.width <= 0 || size.height <= 0) return;
    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      CustomFaceCompositor.paintKaleidoscopePreview(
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
    final styleFilter = CustomFaceColorFilters.watchOsPhotoStyleFilter(design);
    final tintForeground =
        styleFilter != null &&
        design.photoStyle != 'colorBackdrop' &&
        design.photoStyle != 'colorBackdropMono';

    if (styleFilter != null && _canApplyStyleFilterDirectlyToBase()) {
      CustomFaceBackdropPainter.paintBackground(
        canvas,
        size,
        design,
        userPhoto: userPhoto,
        colorFilter: styleFilter,
      );
    } else {
      if (styleFilter != null) {
        _styleLayerPaint.colorFilter = styleFilter;
        canvas.saveLayer(rect, _styleLayerPaint);
        _styleLayerPaint.colorFilter = null;
      }
      CustomFaceCompositor.paintBackgroundAndBaseLayers(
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
    }

    CustomFaceTextPainter.paintSimulatedParmesanClock(canvas, size, design);

    if (CustomFaceCompositor.hasPaintableForeground(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    )) {
      if (tintForeground) {
        _styleLayerPaint.colorFilter = styleFilter;
        canvas.saveLayer(rect, _styleLayerPaint);
        _styleLayerPaint.colorFilter = null;
      }
      CustomFaceCompositor.paintForegroundDepthLayers(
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
      CustomFaceLayerPainter.paintDepthBrushEditorHighlight(
        canvas,
        size,
        design.depthBrushStrokes,
      );
    }

    // Magnetic center alignment hairlines while dragging
    if (showSnapX || showSnapY) {
      if (showSnapX) {
        canvas.drawLine(
          Offset(size.width * 0.5, 0),
          Offset(size.width * 0.5, size.height),
          _snapGuidePaint,
        );
      }
      if (showSnapY) {
        canvas.drawLine(
          Offset(0, size.height * 0.5),
          Offset(size.width, size.height * 0.5),
          _snapGuidePaint,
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
              : CustomFaceTextPainter.curvedTextAnchor(size, t);
        }
      }
      if (anchor != null) {
        canvas.drawCircle(anchor, size.width * 0.045, _selectionRingPaint);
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

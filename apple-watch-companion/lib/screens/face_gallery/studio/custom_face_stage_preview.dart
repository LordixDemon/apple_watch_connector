import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import 'package:flutter/gestures.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/custom_face_renderer.dart';
import '../../../services/native_complication_visuals.dart';
import '../../../services/native_face_gallery.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/apple_watch_case_frame.dart';

/// Interactive Watch stage inside [AppleWatchCaseFrame] showing the live
/// custom canvas, PNG stickers, simulated watchOS 26.2 clock / Kaleidoscope
/// hands, 3D foreground depth overlay, 3D Photo Depth Brush painting mode,
/// magnetic center snap guides, AND live watchOS 26.2 complication sprites.
class CustomFaceStagePreview extends StatelessWidget {
  final CustomFaceDesign design;
  final double screenWidth;
  final AppleWatchFinish finish;
  final ui.Image? userPhoto;
  final Map<String, ui.Image> stickerImages;
  final double kaleidoscopeAngleRad;
  final String? selectedLayerId;
  final bool brushMode;
  final bool showSnapX;
  final bool showSnapY;
  final VoidCallback? onDragStart;
  final void Function(Offset normalizedDelta)? onDragCanvas;
  final VoidCallback? onDragEnd;
  final void Function(Offset normalizedPoint)? onBrushStart;
  final void Function(Offset normalizedPoint)? onBrushUpdate;
  final VoidCallback? onBrushEnd;

  const CustomFaceStagePreview({
    super.key,
    required this.design,
    required this.screenWidth,
    required this.finish,
    this.userPhoto,
    this.stickerImages = const {},
    this.kaleidoscopeAngleRad = 0.0,
    this.selectedLayerId,
    this.brushMode = false,
    this.showSnapX = false,
    this.showSnapY = false,
    this.onDragStart,
    this.onDragCanvas,
    this.onDragEnd,
    this.onBrushStart,
    this.onBrushUpdate,
    this.onBrushEnd,
  });

  @override
  Widget build(BuildContext context) {
    final screenHeight = screenWidth * 1.22;
    final dpr = MediaQuery.devicePixelRatioOf(context);

    Widget screen = SizedBox(
      width: screenWidth,
      height: screenHeight,
      child: Stack(
        fit: StackFit.expand,
        children: [
          CustomPaint(
            painter: CustomFaceStagePainter(
              design: design,
              userPhoto: userPhoto,
              stickerImages: stickerImages,
              kaleidoscopeAngleRad: kaleidoscopeAngleRad,
              selectedLayerId: selectedLayerId,
              showDepthBrushOverlay: brushMode,
              showSnapX: showSnapX,
              showSnapY: showSnapY,
            ),
            size: Size(screenWidth, screenHeight),
          ),
          ..._buildComplicationSprites(screenWidth, screenHeight, dpr),
        ],
      ),
    );

    final canPanPhoto =
        design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null;
    final eagerStageDrag = selectedLayerId != null || canPanPhoto;

    if (brushMode && onBrushStart != null && onBrushUpdate != null) {
      Offset normalize(Offset local) => Offset(
        screenWidth <= 0 ? 0.5 : (local.dx / screenWidth).clamp(0.0, 1.0),
        screenHeight <= 0 ? 0.5 : (local.dy / screenHeight).clamp(0.0, 1.0),
      );
      screen = RawGestureDetector(
        behavior: HitTestBehavior.opaque,
        gestures: {
          _EagerPanGestureRecognizer:
              GestureRecognizerFactoryWithHandlers<_EagerPanGestureRecognizer>(
                _EagerPanGestureRecognizer.new,
                (instance) {
                  instance.onStart = (d) =>
                      onBrushStart!(normalize(d.localPosition));
                  instance.onUpdate = (d) =>
                      onBrushUpdate!(normalize(d.localPosition));
                  instance.onEnd = (_) => onBrushEnd?.call();
                  instance.onCancel = () => onBrushEnd?.call();
                },
              ),
        },
        child: screen,
      );
    } else if (onDragCanvas != null && eagerStageDrag) {
      screen = RawGestureDetector(
        behavior: HitTestBehavior.opaque,
        gestures: {
          _EagerPanGestureRecognizer:
              GestureRecognizerFactoryWithHandlers<_EagerPanGestureRecognizer>(
                _EagerPanGestureRecognizer.new,
                (instance) {
                  instance.onStart = (_) => onDragStart?.call();
                  instance.onUpdate = (details) {
                    if (screenWidth <= 0 || screenHeight <= 0) return;
                    onDragCanvas!(
                      Offset(
                        details.delta.dx / screenWidth,
                        details.delta.dy / screenHeight,
                      ),
                    );
                  };
                  instance.onEnd = (_) => onDragEnd?.call();
                  instance.onCancel = () => onDragEnd?.call();
                },
              ),
        },
        child: screen,
      );
    } else if (onDragCanvas != null &&
        design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      screen = GestureDetector(
        behavior: HitTestBehavior.opaque,
        onHorizontalDragStart: (_) => onDragStart?.call(),
        onHorizontalDragUpdate: (details) {
          if (screenWidth <= 0 || screenHeight <= 0) return;
          onDragCanvas!(Offset(details.delta.dx / screenWidth, 0));
        },
        onHorizontalDragEnd: (_) => onDragEnd?.call(),
        onHorizontalDragCancel: () => onDragEnd?.call(),
        child: screen,
      );
    }

    return RepaintBoundary(
      child: AppleWatchCaseFrame(
        screenWidth: screenWidth,
        finish: finish,
        showBands: true,
        child: screen,
      ),
    );
  }

  List<Widget> _buildComplicationSprites(double w, double h, double dpr) {
    if (!NativeComplicationVisuals.isLoaded) return const [];
    final isKaleido = design.engine == CustomFaceEngine.kaleidoscopeStudio;
    final comps = isKaleido
        ? design.kaleidoscopeComplications
        : design.photosComplications;
    if (comps.isEmpty) return const [];

    final customization = isKaleido
        ? {'style': design.kaleidoscopeStyle, 'content': 'asset custom'}
        : {
            'position': design.timePositionToken,
            'typeface': design.typeface,
            'style': design.photoStyle,
          };

    var frames = NativeComplicationVisuals.slotFrames(
      isKaleido
          ? 'type:kaleidoscope'
          : 'bundle:com.apple.NTKParmesanFaceBundle',
      customization,
    );
    if (isKaleido && frames.isEmpty) {
      frames = NativeComplicationVisuals.slotFrames(
        'type:kaleidoscope rich',
        customization,
      );
    }
    if (frames.isEmpty) return const [];
    final profile = isKaleido
        ? (NativeFaceGallery.profile('type:kaleidoscope') ??
              NativeFaceGallery.profile('type:kaleidoscope rich'))
        : NativeFaceGallery.profile('bundle:com.apple.NTKParmesanFaceBundle');
    final slotFamilies =
        profile?.slotFamilies ??
        (isKaleido
            ? const {
                'top left': [8],
                'top right': [8],
                'bottom center': [3],
              }
            : const {
                'top': [6],
                'bottom': [6],
              });

    final widgets = <Widget>[];
    for (final entry in comps.entries) {
      final slot = entry.key;
      final value = entry.value;
      if (value.isEmpty) continue;
      final rect = frames[slot];
      if (rect == null || rect.nw <= 0 || rect.nh <= 0) continue;
      final matched = NativeComplicationVisuals.matchConfiguration(value);
      final asset = matched?.artworkAssetForSlot(slot, slotFamilies[slot]);
      if (asset == null) continue;
      final slotW = rect.nw * w;
      final slotH = rect.nh * h;
      final targetPx = (slotW * dpr).ceil().clamp(16, 384);
      Widget sprite = Image(
        image: ResizeImage(ExactAssetImage(asset), width: targetPx),
        fit: BoxFit.contain,
        filterQuality: FilterQuality.medium,
        errorBuilder: (_, _, _) => const SizedBox.shrink(),
      );
      if (rect.clips) sprite = ClipRect(child: sprite);
      widgets.add(
        Positioned(
          left: rect.nx * w,
          top: rect.ny * h,
          width: slotW,
          height: slotH,
          child: IgnorePointer(child: sprite),
        ),
      );
    }
    return widgets;
  }
}

class _EagerPanGestureRecognizer extends PanGestureRecognizer {
  @override
  void addAllowedPointer(PointerDownEvent event) {
    super.addAllowedPointer(event);
    resolve(GestureDisposition.accepted);
  }
}

/// Compact watch-face card preview for Presets, Slides & Saved Designs strips.
class CustomFaceMiniPreview extends StatelessWidget {
  final CustomFaceDesign design;
  final double width;
  final bool selected;
  final ui.Image? userPhoto;
  final Map<String, ui.Image> stickerImages;

  const CustomFaceMiniPreview({
    super.key,
    required this.design,
    this.width = 62,
    this.selected = false,
    this.userPhoto,
    this.stickerImages = const {},
  });

  @override
  Widget build(BuildContext context) {
    final height = width * 1.22;
    return RepaintBoundary(
      child: Container(
        width: width + 6,
        height: height + 6,
        padding: const EdgeInsets.all(2),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(width * 0.26),
          border: Border.all(
            color: selected ? IosColors.systemOrange : const Color(0xFF333338),
            width: selected ? 2.0 : 1.0,
          ),
          color: const Color(0xFF0A0A0D),
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(width * 0.22),
          child: CustomPaint(
            painter: CustomFaceStagePainter(
              design: design,
              userPhoto: userPhoto,
              stickerImages: stickerImages,
            ),
            size: Size(width, height),
          ),
        ),
      ),
    );
  }
}

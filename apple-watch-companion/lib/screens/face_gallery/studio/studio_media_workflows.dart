import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/widgets.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/custom_face_palette_extractor.dart';
import '../../../services/custom_face_studio_storage.dart';
import '../../../services/custom_face_video_service.dart';
import '../../../services/native_face_photos.dart';
import '../../../services/watch_face_files.dart';

/// Result of a single stage drag update (layer move, photo pan, or crown spin).
final class StudioDragUpdate {
  final CustomFaceDesign? design;
  final bool snapX;
  final bool snapY;
  final double? crownAngleRad;

  const StudioDragUpdate({
    this.design,
    this.snapX = false,
    this.snapY = false,
    this.crownAngleRad,
  });
}

/// Manages decoded `ui.Image` instances for the Studio screen with generation
/// guards and post-frame deferred disposal so CustomPainters never draw a
/// disposed texture.
final class StudioMediaCache {
  ui.Image? _userPhoto;
  String? _loadedPhotoPath;
  int _loadGen = 0;
  final Map<String, ui.Image> _stickerImages = {};

  ui.Image? get userPhoto => _userPhoto;
  Map<String, ui.Image> get stickerImages => _stickerImages;

  static void deferDisposeImage(ui.Image? image) {
    if (image == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) => image.dispose());
  }

  void setUserPhoto(ui.Image image, String path) {
    final old = _userPhoto;
    _loadedPhotoPath = path;
    ++_loadGen;
    _userPhoto = image;
    deferDisposeImage(old);
  }

  void setStickerImage(String path, ui.Image image) {
    final old = _stickerImages[path];
    _stickerImages[path] = image;
    deferDisposeImage(old);
  }

  /// Synchronizes cached photo & sticker `ui.Image`s with [design].
  /// Calls [onUpdated] whenever the decoded cache changes while mounted.
  Future<void> syncForDesign(
    CustomFaceDesign design, {
    required bool Function() isMounted,
    required void Function({bool clearedPhoto}) onUpdated,
  }) async {
    final gen = ++_loadGen;
    final targetPhotoPath = design.photoPath;
    if (targetPhotoPath == null || targetPhotoPath.isEmpty) {
      if (_userPhoto != null || _loadedPhotoPath != null) {
        final old = _userPhoto;
        _loadedPhotoPath = null;
        _userPhoto = null;
        if (isMounted()) onUpdated(clearedPhoto: true);
        deferDisposeImage(old);
      }
    } else if (targetPhotoPath != _loadedPhotoPath || _userPhoto == null) {
      await _loadPhotoFromPath(
        targetPhotoPath,
        gen,
        isMounted: isMounted,
        onUpdated: onUpdated,
      );
    }

    if (gen != _loadGen || !isMounted()) return;
    final stickers = [...design.stickerLayers];
    for (final st in stickers) {
      if (gen != _loadGen || !isMounted()) return;
      if (st.imagePath.isNotEmpty &&
          !_stickerImages.containsKey(st.imagePath)) {
        await _loadStickerFromPath(
          st.imagePath,
          gen,
          isMounted: isMounted,
          onUpdated: onUpdated,
        );
      }
    }
  }

  Future<void> _loadPhotoFromPath(
    String path,
    int gen, {
    required bool Function() isMounted,
    required void Function({bool clearedPhoto}) onUpdated,
  }) async {
    final bytes = await CustomFaceStudioStorage.readPhotoBytes(path);
    if (gen != _loadGen || !isMounted()) return;
    if (bytes == null) {
      _clearPhoto(onUpdated);
      return;
    }
    try {
      final decoded = await NativeFacePhotos.decode(bytes);
      if (gen != _loadGen || !isMounted()) {
        decoded.dispose();
        return;
      }
      final old = _userPhoto;
      _loadedPhotoPath = path;
      _userPhoto = decoded;
      onUpdated(clearedPhoto: false);
      deferDisposeImage(old);
    } on Exception {
      if (gen != _loadGen || !isMounted()) return;
      _clearPhoto(onUpdated);
    }
  }

  void _clearPhoto(void Function({bool clearedPhoto}) onUpdated) {
    final old = _userPhoto;
    _loadedPhotoPath = null;
    _userPhoto = null;
    onUpdated(clearedPhoto: true);
    deferDisposeImage(old);
  }

  Future<void> _loadStickerFromPath(
    String path,
    int gen, {
    required bool Function() isMounted,
    required void Function({bool clearedPhoto}) onUpdated,
  }) async {
    final bytes = await CustomFaceStudioStorage.readBytes(path);
    if (bytes == null || gen != _loadGen || !isMounted()) return;
    try {
      final codec = await ui.instantiateImageCodec(bytes);
      final frame = await codec.getNextFrame();
      codec.dispose();
      if (gen != _loadGen || !isMounted()) {
        frame.image.dispose();
        return;
      }
      final old = _stickerImages[path];
      _stickerImages[path] = frame.image;
      onUpdated(clearedPhoto: false);
      deferDisposeImage(old);
    } on Exception {
      // Ignore invalid cached sticker image.
    }
  }

  void dispose() {
    ++_loadGen;
    _userPhoto?.dispose();
    _userPhoto = null;
    for (final img in _stickerImages.values) {
      img.dispose();
    }
    _stickerImages.clear();
  }
}

/// Media picking, image decoding, Auto-Theme palette extraction, Live Motion
/// video workflows, and 3D Photo Depth Brush mutation helpers.
abstract final class StudioMediaWorkflows {
  static CustomFaceDesign _applyPhotoBackdrop(
    CustomFaceDesign design,
    String savedPath,
  ) => design.copyWith(
    backgroundKind: CustomBackgroundKind.photo,
    photoPath: savedPath,
    photoZoom: 1.0,
    photoOffsetX: 0.5,
    photoOffsetY: 0.5,
    depthBrushStrokes: const [],
  );

  static Future<CustomFaceDesign?> pickPhotoIntoCache({
    required WatchFaceFiles files,
    required StudioMediaCache cache,
    required CustomFaceDesign design,
    required bool Function() isMounted,
  }) async {
    final bytes = await files.openPhoto();
    if (bytes == null || !isMounted()) return null;
    final decoded = await NativeFacePhotos.decode(bytes);
    final savedPath = await CustomFaceStudioStorage.savePhotoBytes(bytes);
    if (!isMounted()) {
      decoded.dispose();
      return null;
    }
    if (savedPath == null) {
      decoded.dispose();
      throw const FormatException('Could not save photo to local storage.');
    }
    cache.setUserPhoto(decoded, savedPath);
    return _applyPhotoBackdrop(design, savedPath);
  }

  static Future<CustomFaceDesign> extractAutoTheme(
    ui.Image photo,
    CustomFaceDesign design,
  ) async {
    final theme = await CustomFacePaletteExtractor.extract(photo);
    return design.copyWith(
      primaryColorValue: theme.primaryColorValue,
      secondaryColorValue: theme.secondaryColorValue,
      accentColorValue: theme.accentColorValue,
      bezelColorValue: theme.accentColorValue,
      complicationPodColorValue: theme.accentColorValue,
      timeColorToken: theme.watchTimeColorToken,
    );
  }

  static Future<({CustomFaceDesign design, String layerId})?>
  pickStickerIntoCache({
    required WatchFaceFiles files,
    required StudioMediaCache cache,
    required CustomFaceDesign design,
    required int layerNonce,
    required bool Function() isMounted,
  }) async {
    final picked = await files.openSticker();
    if (picked == null || !isMounted()) return null;
    final (bytes, filename) = picked;
    final codec = await ui.instantiateImageCodec(bytes);
    final frame = await codec.getNextFrame();
    codec.dispose();
    final savedPath = await CustomFaceStudioStorage.saveStickerBytes(bytes);
    if (!isMounted() || savedPath == null) {
      frame.image.dispose();
      return null;
    }
    cache.setStickerImage(savedPath, frame.image);
    final id = 'stk-$layerNonce-${DateTime.now().millisecondsSinceEpoch}';
    final cleanLabel = filename.replaceAll(RegExp(r'\.[^.]+$'), '');
    final layer = CustomStickerLayer(
      id: id,
      imagePath: savedPath,
      label: cleanLabel.isEmpty
          ? 'PNG'
          : cleanLabel.substring(0, math.min(cleanLabel.length, 16)),
      x: 0.5,
      y: 0.62,
      size: 0.45,
      inFrontOfClock: design.engine == CustomFaceEngine.photosStudio,
    );
    return (
      design: design.copyWith(stickerLayers: [...design.stickerLayers, layer]),
      layerId: id,
    );
  }

  static Future<CustomFaceDesign?> importMotionIntoCache({
    required WatchFaceFiles files,
    required StudioMediaCache cache,
    required CustomFaceDesign design,
    required bool Function() isMounted,
  }) async {
    final inputPath = await files.openVideo();
    if (inputPath == null || !isMounted()) return null;
    final imported = await CustomFaceVideoService.importVideoFile(inputPath);
    if (!isMounted()) return null;
    var next = design.copyWith(motionClip: imported.clip);
    if (imported.posterJpeg != null) {
      final savedPoster = await CustomFaceStudioStorage.savePhotoBytes(
        imported.posterJpeg!,
      );
      if (savedPoster != null) {
        final decoded = await NativeFacePhotos.decode(imported.posterJpeg!);
        if (!isMounted()) {
          decoded.dispose();
          return null;
        }
        cache.setUserPhoto(decoded, savedPoster);
        next = _applyPhotoBackdrop(next, savedPoster);
      }
    }
    return next;
  }

  static Future<CustomMotionClip> generateProceduralMotion(
    CustomFaceDesign design, {
    ui.Image? userPhoto,
    required Map<String, ui.Image> stickerImages,
  }) {
    return CustomFaceVideoService.generateProceduralMotion(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
  }

  // --- Interactive 3D Depth Brush helpers ---

  static CustomFaceDesign startBrushStroke(
    CustomFaceDesign design,
    Offset pt, {
    required double radius,
    required bool erase,
  }) {
    final stroke = CustomDepthBrushStroke(
      points: [pt],
      radius: radius,
      erase: erase,
    );
    return design.copyWith(
      depthBrushStrokes: [...design.depthBrushStrokes, stroke],
    );
  }

  static CustomFaceDesign? appendBrushPoint(
    CustomFaceDesign design,
    Offset pt,
  ) {
    final strokes = design.depthBrushStrokes;
    if (strokes.isEmpty) return null;
    final last = strokes.last;
    if (last.points.isNotEmpty && (last.points.last - pt).distance < 0.008) {
      return null;
    }
    final updated = CustomDepthBrushStroke(
      points: [...last.points, pt],
      radius: last.radius,
      erase: last.erase,
    );
    return design.copyWith(
      depthBrushStrokes: [...strokes.sublist(0, strokes.length - 1), updated],
    );
  }

  static CustomFaceDesign? undoBrushStroke(CustomFaceDesign design) {
    if (design.depthBrushStrokes.isEmpty) return null;
    return design.copyWith(
      depthBrushStrokes: design.depthBrushStrokes.sublist(
        0,
        design.depthBrushStrokes.length - 1,
      ),
    );
  }

  static ({CustomFaceDesign design, String layerId})? appendEmblem(
    CustomFaceDesign design, {
    required int layerNonce,
  }) {
    if (design.emblemLayers.length >= 8) return null;
    final layer = CustomEmblemLayer(
      id: 'emb-$layerNonce-${DateTime.now().millisecondsSinceEpoch}',
      shape: CustomEmblemShape.mountainPeak,
      x: 0.5,
      y: 0.62,
      size: 0.44,
      colorValue: design.accentColorValue,
      secondaryColorValue: 0xFFFFFFFF,
      glow: true,
      inFrontOfClock: design.engine == CustomFaceEngine.photosStudio,
    );
    return (
      design: design.copyWith(emblemLayers: [...design.emblemLayers, layer]),
      layerId: layer.id,
    );
  }

  static ({CustomFaceDesign design, String layerId})? appendText(
    CustomFaceDesign design, {
    required int layerNonce,
  }) {
    if (design.textLayers.length >= 6) return null;
    final layer = CustomTextLayer(
      id: 'txt-$layerNonce-${DateTime.now().millisecondsSinceEpoch}',
      text: 'CUSTOM',
      x: 0.5,
      y: 0.84,
      fontSize: 12,
      letterSpacing: 2.5,
      colorValue: 0xFFFFFFFF,
      bold: true,
      uppercase: true,
      inFrontOfClock: design.engine == CustomFaceEngine.photosStudio,
    );
    return (
      design: design.copyWith(textLayers: [...design.textLayers, layer]),
      layerId: layer.id,
    );
  }

  static CustomFaceDesign? addSlide(CustomFaceDesign design) {
    if (design.totalSlideCount >= NativeFacePhotos.maxPhotos) return null;
    return design.addNewSlide(
      slideId: 'slide-${DateTime.now().microsecondsSinceEpoch}',
    );
  }

  static CustomFaceDesign? selectSlide(CustomFaceDesign design, int index) {
    if (index < 0 ||
        index >= design.totalSlideCount ||
        index == design.normalizedActiveSlideIndex) {
      return null;
    }
    return design.switchActiveSlide(index);
  }
}

/// Tracks raw un-snapped layer drag coordinates and magnetic center-snap guides.
final class StudioStageDragController {
  double? _rawX;
  double? _rawY;
  double? _rawDeg;

  /// Prepares raw anchor state for a stage drag and returns true when the
  /// caller should begin a continuous undo transaction.
  bool beginDrag(
    CustomFaceDesign design, {
    required String? selectedLayerId,
    required ui.Image? userPhoto,
  }) {
    _rawX = null;
    _rawY = null;
    _rawDeg = null;
    if (selectedLayerId != null) {
      for (final s in design.stickerLayers) {
        if (s.id == selectedLayerId) {
          _rawX = s.x;
          _rawY = s.y;
          break;
        }
      }
      for (final e in design.emblemLayers) {
        if (e.id == selectedLayerId) {
          _rawX = e.x;
          _rawY = e.y;
          break;
        }
      }
      for (final t in design.textLayers) {
        if (t.id == selectedLayerId) {
          _rawX = t.x;
          _rawY = t.y;
          _rawDeg = t.rotationDeg;
          break;
        }
      }
      return true;
    }
    return design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null;
  }

  StudioDragUpdate? updateDrag(
    CustomFaceDesign design,
    Offset delta, {
    required String? selectedLayerId,
    required ui.Image? userPhoto,
    required double crownAngleRad,
  }) {
    double snap(double raw, void Function(bool) onSnap) {
      if ((raw - 0.5).abs() < 0.022) {
        onSnap(true);
        return 0.5;
      }
      onSnap(false);
      return raw;
    }

    if (selectedLayerId != null) {
      var snapX = false;
      var snapY = false;

      final stkIdx = design.stickerLayers.indexWhere(
        (s) => s.id == selectedLayerId,
      );
      if (stkIdx >= 0) {
        final next = [...design.stickerLayers];
        final cur = next[stkIdx];
        if (cur.fullCanvas) return null;
        final rawX = ((_rawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
        final rawY = ((_rawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
        _rawX = rawX;
        _rawY = rawY;
        next[stkIdx] = cur.copyWith(
          x: snap(rawX, (s) => snapX = s),
          y: snap(rawY, (s) => snapY = s),
        );
        return StudioDragUpdate(
          design: design.copyWith(stickerLayers: next),
          snapX: snapX,
          snapY: snapY,
        );
      }

      final embIdx = design.emblemLayers.indexWhere(
        (e) => e.id == selectedLayerId,
      );
      if (embIdx >= 0) {
        final next = [...design.emblemLayers];
        final cur = next[embIdx];
        final rawX = ((_rawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
        final rawY = ((_rawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
        _rawX = rawX;
        _rawY = rawY;
        next[embIdx] = cur.copyWith(
          x: snap(rawX, (s) => snapX = s),
          y: snap(rawY, (s) => snapY = s),
        );
        return StudioDragUpdate(
          design: design.copyWith(emblemLayers: next),
          snapX: snapX,
          snapY: snapY,
        );
      }

      final txtIdx = design.textLayers.indexWhere(
        (t) => t.id == selectedLayerId,
      );
      if (txtIdx >= 0) {
        final next = [...design.textLayers];
        final cur = next[txtIdx];
        if (cur.arcMode != CustomTextArcMode.none) {
          final rawDeg = ((_rawDeg ?? cur.rotationDeg) + delta.dx * 180.0)
              .clamp(-180.0, 180.0);
          _rawDeg = rawDeg;
          var nextDeg = rawDeg;
          if (rawDeg.abs() < 4.0) {
            nextDeg = 0.0;
            snapX = true;
          }
          next[txtIdx] = cur.copyWith(rotationDeg: nextDeg);
        } else {
          final rawX = ((_rawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
          final rawY = ((_rawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
          _rawX = rawX;
          _rawY = rawY;
          next[txtIdx] = cur.copyWith(
            x: snap(rawX, (s) => snapX = s),
            y: snap(rawY, (s) => snapY = s),
          );
        }
        return StudioDragUpdate(
          design: design.copyWith(textLayers: next),
          snapX: snapX,
          snapY: snapY,
        );
      }
    }

    if (design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null) {
      return StudioDragUpdate(
        design: design.copyWith(
          photoOffsetX: design.photoOffsetX - delta.dx,
          photoOffsetY: design.photoOffsetY - delta.dy,
        ),
      );
    }

    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      return StudioDragUpdate(
        crownAngleRad: (crownAngleRad + delta.dx * 3.0) % (math.pi * 2),
      );
    }

    return null;
  }

  void reset() {
    _rawX = null;
    _rawY = null;
    _rawDeg = null;
  }
}

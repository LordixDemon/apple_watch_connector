import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../../controllers/native_face_controller.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../models/native_face_collection.dart';
import '../../../providers/watch_provider.dart';
import '../../../services/custom_face_packager.dart';
import '../../../services/custom_face_palette_extractor.dart';
import '../../../services/custom_face_studio_storage.dart';
import '../../../services/custom_face_video_service.dart';
import '../../../services/native_complication_choices.dart';
import '../../../services/native_complication_presentation.dart';
import '../../../services/native_complication_visuals.dart';
import '../../../services/native_face_gallery.dart';
import '../../../services/native_face_photos.dart';
import '../../../services/watch_face_files.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/apple_watch_case_frame.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import '../../../widgets/ios_nav_bar.dart';
import '../native_complication_picker.dart';
import '../native_face_presentation.dart';
import 'custom_face_stage_preview.dart';
import 'custom_face_studio_panels.dart';

/// Pro Custom Watch Face Studio producing watchOS 26.2-verified `.watchface`
/// packages with:
/// - Interactive 3D Photo Depth Brush & transparent PNG Stickers over live clock
/// - Live Motion `.mov` animation on wrist raise (`NTKParmesanAssetVideoInfo`)
/// - Multi-slide cycling albums (up to 24 slides per watch face)
/// - Full 186 watchOS time colors, 184 style colors, 15 numeral scripts, AOD
/// - 18 procedural canvases, 13 horology bezels, curved text, complication pods
/// - 40-step Undo/Redo, Auto-Theme from Photo, Surprise Me, and `.watchface` Remix
/// - Live 60 FPS Digital Crown custom Metal Kaleidoscope engine
class CustomFaceStudioScreen extends StatefulWidget {
  final CustomFaceDesign? initialDesign;
  final WatchFaceFiles? files;

  const CustomFaceStudioScreen({
    super.key,
    this.initialDesign,
    this.files,
  });

  @override
  State<CustomFaceStudioScreen> createState() => _CustomFaceStudioScreenState();
}

class _CustomFaceStudioScreenState extends State<CustomFaceStudioScreen> {
  late CustomFaceHistory _history;
  List<CustomFaceDesign> _savedDrafts = const [];
  ui.Image? _userPhoto;
  String? _loadedPhotoPath;
  int _mediaLoadGen = 0;
  final Map<String, ui.Image> _stickerImages = {};
  int _tab = 0; // 0: Presets, 1: Backdrop, 2: Dial & 3D, 3: Clock/Motion, 4: Widgets
  String? _selectedLayerId;
  double _crownAngleRad = 0.35;
  bool _brushMode = false;
  bool _brushErasing = false;
  double _brushRadius = 0.075;
  bool _showSnapX = false;
  bool _showSnapY = false;
  double? _dragRawX;
  double? _dragRawY;
  double? _dragRawDeg;
  bool _pickingPhoto = false;
  bool _pickingSticker = false;
  bool _autoTheming = false;
  bool _encodingMotion = false;
  bool _importingRemix = false;
  bool _exporting = false;
  bool _submitting = false;
  String? _statusMessage;
  bool _statusIsError = false;
  int _layerNonce = 0;

  CustomFaceDesign get _design => _history.current;
  WatchFaceFiles get _files => widget.files ?? WatchFaceFiles();

  @override
  void initState() {
    super.initState();
    final initial =
        widget.initialDesign ??
        CustomFacePresets.all().first.copyWith(
          id: 'custom-${DateTime.now().millisecondsSinceEpoch}',
        );
    _history = CustomFaceHistory(initial);
    unawaited(_bootstrap());
  }

  Future<void> _bootstrap() async {
    try {
      await NativeFaceGallery.load();
    } on Exception {
      // Studio remains functional even if gallery catalog failed to load.
    }
    final drafts = await CustomFaceStudioStorage.loadAll();
    if (!mounted) return;
    setState(() => _savedDrafts = drafts);
    await _syncMediaForActiveDesign();
  }

  void _deferDisposeImage(ui.Image? image) {
    if (image == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) => image.dispose());
  }

  bool _hasLayerId(CustomFaceDesign design, String? id) {
    if (id == null) return false;
    return design.stickerLayers.any((s) => s.id == id) ||
        design.emblemLayers.any((e) => e.id == id) ||
        design.textLayers.any((t) => t.id == id);
  }

  Future<void> _syncMediaForActiveDesign() async {
    final gen = ++_mediaLoadGen;
    final targetPhotoPath = _design.photoPath;
    if (targetPhotoPath == null || targetPhotoPath.isEmpty) {
      if (_userPhoto != null || _loadedPhotoPath != null) {
        final old = _userPhoto;
        _loadedPhotoPath = null;
        if (mounted) {
          setState(() {
            _userPhoto = null;
            _brushMode = false;
          });
        } else {
          _userPhoto = null;
        }
        _deferDisposeImage(old);
      }
    } else if (targetPhotoPath != _loadedPhotoPath || _userPhoto == null) {
      await _loadPhotoFromPath(targetPhotoPath, gen);
    }

    if (gen != _mediaLoadGen || !mounted) return;
    final stickers = [..._design.stickerLayers];
    for (final st in stickers) {
      if (gen != _mediaLoadGen || !mounted) return;
      if (st.imagePath.isNotEmpty &&
          !_stickerImages.containsKey(st.imagePath)) {
        await _loadStickerFromPath(st.imagePath, gen);
      }
    }
  }

  Future<void> _loadPhotoFromPath(String path, int gen) async {
    final bytes = await CustomFaceStudioStorage.readPhotoBytes(path);
    if (gen != _mediaLoadGen || !mounted) return;
    if (bytes == null) {
      final old = _userPhoto;
      _loadedPhotoPath = null;
      setState(() {
        _userPhoto = null;
        _brushMode = false;
      });
      _deferDisposeImage(old);
      return;
    }
    try {
      final decoded = await NativeFacePhotos.decode(bytes);
      if (gen != _mediaLoadGen || !mounted) {
        decoded.dispose();
        return;
      }
      final old = _userPhoto;
      _loadedPhotoPath = path;
      setState(() => _userPhoto = decoded);
      _deferDisposeImage(old);
    } on Exception {
      if (gen != _mediaLoadGen || !mounted) return;
      final old = _userPhoto;
      _loadedPhotoPath = null;
      setState(() {
        _userPhoto = null;
        _brushMode = false;
      });
      _deferDisposeImage(old);
    }
  }

  Future<void> _loadStickerFromPath(String path, int gen) async {
    final bytes = await CustomFaceStudioStorage.readBytes(path);
    if (bytes == null || gen != _mediaLoadGen || !mounted) return;
    try {
      final codec = await ui.instantiateImageCodec(bytes);
      final frame = await codec.getNextFrame();
      codec.dispose();
      if (gen != _mediaLoadGen || !mounted) {
        frame.image.dispose();
        return;
      }
      final old = _stickerImages[path];
      setState(() => _stickerImages[path] = frame.image);
      _deferDisposeImage(old);
    } on Exception {
      // Ignore invalid cached sticker image.
    }
  }

  @override
  void dispose() {
    _userPhoto?.dispose();
    for (final img in _stickerImages.values) {
      img.dispose();
    }
    _stickerImages.clear();
    super.dispose();
  }

  void _updateDesign(CustomFaceDesign next, {bool recordUndo = true}) {
    setState(() {
      if (recordUndo) {
        _history.record(next);
      } else {
        _history.replaceCurrent(next);
      }
      if (next.engine != CustomFaceEngine.photosStudio ||
          next.backgroundKind != CustomBackgroundKind.photo ||
          _userPhoto == null) {
        _brushMode = false;
      }
      if (!_hasLayerId(next, _selectedLayerId)) {
        _selectedLayerId = null;
      }
      _statusMessage = null;
      _statusIsError = false;
    });
  }

  void _beginContinuousEdit() {
    _history.beginTransaction();
  }

  void _updateDesignContinuous(CustomFaceDesign next) {
    setState(() {
      _history.updateTransaction(next);
      _statusMessage = null;
      _statusIsError = false;
    });
  }

  void _endContinuousEdit() {
    setState(() => _history.endTransaction());
  }

  void _undo() {
    final prev = _history.undo();
    if (prev == null) return;
    setState(() {
      if (!_hasLayerId(prev, _selectedLayerId)) {
        _selectedLayerId = null;
      }
      if (prev.engine != CustomFaceEngine.photosStudio ||
          prev.backgroundKind != CustomBackgroundKind.photo) {
        _brushMode = false;
      }
      _statusMessage = null;
    });
    unawaited(_syncMediaForActiveDesign());
  }

  void _redo() {
    final next = _history.redo();
    if (next == null) return;
    setState(() {
      if (!_hasLayerId(next, _selectedLayerId)) {
        _selectedLayerId = null;
      }
      if (next.engine != CustomFaceEngine.photosStudio ||
          next.backgroundKind != CustomBackgroundKind.photo) {
        _brushMode = false;
      }
      _statusMessage = null;
    });
    unawaited(_syncMediaForActiveDesign());
  }

  void _setStatus(String message, {bool isError = false}) {
    if (!mounted) return;
    setState(() {
      _statusMessage = message;
      _statusIsError = isError;
    });
  }

  Future<void> _pickPhoto() async {
    if (_pickingPhoto) return;
    setState(() => _pickingPhoto = true);
    try {
      final bytes = await _files.openPhoto();
      if (bytes == null || !mounted) return;
      final decoded = await NativeFacePhotos.decode(bytes);
      final savedPath = await CustomFaceStudioStorage.savePhotoBytes(bytes);
      if (!mounted) {
        decoded.dispose();
        return;
      }
      if (savedPath == null) {
        decoded.dispose();
        throw const FormatException('Could not save photo to local storage.');
      }
      final old = _userPhoto;
      _loadedPhotoPath = savedPath;
      ++_mediaLoadGen;
      setState(() {
        _userPhoto = decoded;
        _history.record(
          _design.copyWith(
            backgroundKind: CustomBackgroundKind.photo,
            photoPath: savedPath,
            photoZoom: 1.0,
            photoOffsetX: 0.5,
            photoOffsetY: 0.5,
            depthBrushStrokes: const [],
          ),
        );
        _selectedLayerId = null;
        _statusMessage = null;
      });
      _deferDisposeImage(old);
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _pickingPhoto = false);
    }
  }

  Future<void> _autoThemeFromPhoto() async {
    final photo = _userPhoto;
    if (photo == null || _autoTheming) return;
    setState(() => _autoTheming = true);
    try {
      final theme = await CustomFacePaletteExtractor.extract(photo);
      if (!mounted) return;
      _updateDesign(
        _design.copyWith(
          primaryColorValue: theme.primaryColorValue,
          secondaryColorValue: theme.secondaryColorValue,
          accentColorValue: theme.accentColorValue,
          bezelColorValue: theme.accentColorValue,
          complicationPodColorValue: theme.accentColorValue,
          timeColorToken: theme.watchTimeColorToken,
        ),
      );
    } finally {
      if (mounted) setState(() => _autoTheming = false);
    }
  }

  Future<void> _pickSticker() async {
    if (_pickingSticker || _design.stickerLayers.length >= 4) return;
    setState(() => _pickingSticker = true);
    try {
      final picked = await _files.openSticker();
      if (picked == null || !mounted) return;
      final (bytes, filename) = picked;
      final codec = await ui.instantiateImageCodec(bytes);
      final frame = await codec.getNextFrame();
      codec.dispose();
      final savedPath = await CustomFaceStudioStorage.saveStickerBytes(bytes);
      if (!mounted || savedPath == null) {
        frame.image.dispose();
        return;
      }
      final oldSticker = _stickerImages[savedPath];
      _stickerImages[savedPath] = frame.image;
      _deferDisposeImage(oldSticker);
      final id = 'stk-${++_layerNonce}-${DateTime.now().millisecondsSinceEpoch}';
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
        inFrontOfClock: _design.engine == CustomFaceEngine.photosStudio,
      );
      setState(() {
        _history.record(
          _design.copyWith(stickerLayers: [..._design.stickerLayers, layer]),
        );
        _selectedLayerId = id;
        _brushMode = false;
      });
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _pickingSticker = false);
    }
  }

  Future<void> _importMotionVideo() async {
    if (_encodingMotion) return;
    setState(() => _encodingMotion = true);
    try {
      final inputPath = await _files.openVideo();
      if (inputPath == null || !mounted) return;
      final imported = await CustomFaceVideoService.importVideoFile(inputPath);
      if (!mounted) return;
      var next = _design.copyWith(motionClip: imported.clip);
      if (imported.posterJpeg != null) {
        final savedPoster = await CustomFaceStudioStorage.savePhotoBytes(
          imported.posterJpeg!,
        );
        if (savedPoster != null) {
          final decoded = await NativeFacePhotos.decode(imported.posterJpeg!);
          if (mounted) {
            final old = _userPhoto;
            _loadedPhotoPath = savedPoster;
            ++_mediaLoadGen;
            _userPhoto = decoded;
            _deferDisposeImage(old);
            next = next.copyWith(
              backgroundKind: CustomBackgroundKind.photo,
              photoPath: savedPoster,
              photoZoom: 1.0,
              photoOffsetX: 0.5,
              photoOffsetY: 0.5,
              depthBrushStrokes: const [],
            );
          } else {
            decoded.dispose();
          }
        }
      }
      _updateDesign(next);
      if (mounted) {
        _setStatus(Strings.of(context).customFaceMotionActive);
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _encodingMotion = false);
    }
  }

  Future<void> _generateProceduralMotion() async {
    if (_encodingMotion) return;
    setState(() => _encodingMotion = true);
    try {
      final clip = await CustomFaceVideoService.generateProceduralMotion(
        _design,
        userPhoto: _userPhoto,
        stickerImages: _stickerImages,
      );
      if (!mounted) return;
      _updateDesign(_design.copyWith(motionClip: clip));
      _setStatus(Strings.of(context).customFaceMotionActive);
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _encodingMotion = false);
    }
  }

  Future<void> _remixWatchFace() async {
    if (_importingRemix) return;
    setState(() => _importingRemix = true);
    try {
      final zipBytes = await _files.open();
      if (zipBytes == null || !mounted) return;
      final remixed = await CustomFacePackager.importForRemix(zipBytes);
      if (!mounted) return;
      setState(() {
        _history.record(remixed);
        _selectedLayerId = null;
        _brushMode = false;
      });
      await _syncMediaForActiveDesign();
      if (mounted) {
        _setStatus(Strings.of(context).customFaceRemixImport);
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _importingRemix = false);
    }
  }

  void _surpriseMe() {
    final locale = Strings.of(context).localeName;
    final next = CustomFacePresets.randomize(
      id: 'custom-${DateTime.now().millisecondsSinceEpoch}',
      locale: locale,
    );
    setState(() {
      _history.record(next);
      _selectedLayerId = null;
      _brushMode = false;
      _statusMessage = null;
    });
    unawaited(_syncMediaForActiveDesign());
  }

  // Interactive 3D Depth Brush Painting
  void _onBrushStart(Offset pt) {
    final stroke = CustomDepthBrushStroke(
      points: [pt],
      radius: _brushRadius,
      erase: _brushErasing,
    );
    _updateDesign(
      _design.copyWith(
        depthBrushStrokes: [..._design.depthBrushStrokes, stroke],
      ),
    );
  }

  void _onBrushUpdate(Offset pt) {
    final strokes = _design.depthBrushStrokes;
    if (strokes.isEmpty) return;
    final last = strokes.last;
    if (last.points.isNotEmpty &&
        (last.points.last - pt).distance < 0.008) {
      return;
    }
    final updated = CustomDepthBrushStroke(
      points: [...last.points, pt],
      radius: last.radius,
      erase: last.erase,
    );
    _updateDesign(
      _design.copyWith(
        depthBrushStrokes: [
          ...strokes.sublist(0, strokes.length - 1),
          updated,
        ],
      ),
      recordUndo: false,
    );
  }

  void _onBrushEnd() {
    // Stroke already committed in history on start.
  }

  // Dragging selected layer or photo with magnetic snap-to-center guides
  void _handleDragStart() {
    _dragRawX = null;
    _dragRawY = null;
    _dragRawDeg = null;
    if (_selectedLayerId != null) {
      for (final s in _design.stickerLayers) {
        if (s.id == _selectedLayerId) {
          _dragRawX = s.x;
          _dragRawY = s.y;
          break;
        }
      }
      for (final e in _design.emblemLayers) {
        if (e.id == _selectedLayerId) {
          _dragRawX = e.x;
          _dragRawY = e.y;
          break;
        }
      }
      for (final t in _design.textLayers) {
        if (t.id == _selectedLayerId) {
          _dragRawX = t.x;
          _dragRawY = t.y;
          _dragRawDeg = t.rotationDeg;
          break;
        }
      }
      _beginContinuousEdit();
    } else if (_design.backgroundKind == CustomBackgroundKind.photo &&
        _userPhoto != null) {
      _beginContinuousEdit();
    }
  }

  void _handleStageDrag(Offset delta) {
    double snap(double raw, bool Function(bool) onSnap) {
      if ((raw - 0.5).abs() < 0.022) {
        onSnap(true);
        return 0.5;
      }
      onSnap(false);
      return raw;
    }

    if (_selectedLayerId != null) {
      var snapX = false;
      var snapY = false;

      final stkIdx = _design.stickerLayers.indexWhere(
        (s) => s.id == _selectedLayerId,
      );
      if (stkIdx >= 0) {
        final next = [..._design.stickerLayers];
        final cur = next[stkIdx];
        if (cur.fullCanvas) return;
        final rawX = ((_dragRawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
        final rawY = ((_dragRawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
        _dragRawX = rawX;
        _dragRawY = rawY;
        final nx = snap(rawX, (s) => snapX = s);
        final ny = snap(rawY, (s) => snapY = s);
        next[stkIdx] = cur.copyWith(x: nx, y: ny);
        setState(() {
          _showSnapX = snapX;
          _showSnapY = snapY;
          _history.updateTransaction(_design.copyWith(stickerLayers: next));
        });
        return;
      }

      final embIdx = _design.emblemLayers.indexWhere(
        (e) => e.id == _selectedLayerId,
      );
      if (embIdx >= 0) {
        final next = [..._design.emblemLayers];
        final cur = next[embIdx];
        final rawX = ((_dragRawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
        final rawY = ((_dragRawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
        _dragRawX = rawX;
        _dragRawY = rawY;
        final nx = snap(rawX, (s) => snapX = s);
        final ny = snap(rawY, (s) => snapY = s);
        next[embIdx] = cur.copyWith(x: nx, y: ny);
        setState(() {
          _showSnapX = snapX;
          _showSnapY = snapY;
          _history.updateTransaction(_design.copyWith(emblemLayers: next));
        });
        return;
      }

      final txtIdx = _design.textLayers.indexWhere(
        (t) => t.id == _selectedLayerId,
      );
      if (txtIdx >= 0) {
        final next = [..._design.textLayers];
        final cur = next[txtIdx];
        if (cur.arcMode != CustomTextArcMode.none) {
          final rawDeg = ((_dragRawDeg ?? cur.rotationDeg) + delta.dx * 180.0)
              .clamp(-180.0, 180.0);
          _dragRawDeg = rawDeg;
          var nextDeg = rawDeg;
          if (rawDeg.abs() < 4.0) {
            nextDeg = 0.0;
            snapX = true;
          }
          next[txtIdx] = cur.copyWith(rotationDeg: nextDeg);
        } else {
          final rawX = ((_dragRawX ?? cur.x) + delta.dx).clamp(0.05, 0.95);
          final rawY = ((_dragRawY ?? cur.y) + delta.dy).clamp(0.05, 0.95);
          _dragRawX = rawX;
          _dragRawY = rawY;
          final nx = snap(rawX, (s) => snapX = s);
          final ny = snap(rawY, (s) => snapY = s);
          next[txtIdx] = cur.copyWith(x: nx, y: ny);
        }
        setState(() {
          _showSnapX = snapX;
          _showSnapY = snapY;
          _history.updateTransaction(_design.copyWith(textLayers: next));
        });
        return;
      }
    }

    if (_design.backgroundKind == CustomBackgroundKind.photo &&
        _userPhoto != null) {
      _updateDesignContinuous(
        _design.copyWith(
          photoOffsetX: _design.photoOffsetX - delta.dx,
          photoOffsetY: _design.photoOffsetY - delta.dy,
        ),
      );
    } else if (_design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      setState(() {
        _crownAngleRad = (_crownAngleRad + delta.dx * 3.0) % (math.pi * 2);
      });
    }
  }

  void _handleDragEnd() {
    _dragRawX = null;
    _dragRawY = null;
    _dragRawDeg = null;
    setState(() {
      _history.endTransaction();
      _showSnapX = false;
      _showSnapY = false;
    });
  }

  // Multi-Slide Album Actions (up to 24 cycling slides in canonical order!)
  void _addSlide() {
    if (_design.totalSlideCount >= NativeFacePhotos.maxPhotos) return;
    final next = _design.addNewSlide(
      slideId: 'slide-${DateTime.now().microsecondsSinceEpoch}',
    );
    _updateDesign(next);
    setState(() {
      _selectedLayerId = null;
      _brushMode = false;
    });
  }

  void _selectSlide(int index) {
    if (index < 0 ||
        index >= _design.totalSlideCount ||
        index == _design.normalizedActiveSlideIndex) {
      return;
    }
    _updateDesign(_design.switchActiveSlide(index));
    setState(() {
      _selectedLayerId = null;
      _brushMode = false;
    });
    unawaited(_syncMediaForActiveDesign());
  }

  void _deleteActiveSlide() {
    if (_design.extraSlides.isEmpty) return;
    _updateDesign(_design.deleteActiveSlide());
    setState(() {
      _selectedLayerId = null;
      _brushMode = false;
    });
    unawaited(_syncMediaForActiveDesign());
  }

  void _addEmblem() {
    if (_design.emblemLayers.length >= 8) return;
    final id = 'emb-${++_layerNonce}-${DateTime.now().millisecondsSinceEpoch}';
    final layer = CustomEmblemLayer(
      id: id,
      shape: CustomEmblemShape.mountainPeak,
      x: 0.5,
      y: 0.62,
      size: 0.44,
      colorValue: _design.accentColorValue,
      secondaryColorValue: 0xFFFFFFFF,
      glow: true,
      inFrontOfClock: _design.engine == CustomFaceEngine.photosStudio,
    );
    setState(() {
      _history.record(
        _design.copyWith(emblemLayers: [..._design.emblemLayers, layer]),
      );
      _selectedLayerId = id;
      _brushMode = false;
    });
  }

  void _addText() {
    if (_design.textLayers.length >= 6) return;
    final id = 'txt-${++_layerNonce}-${DateTime.now().millisecondsSinceEpoch}';
    final layer = CustomTextLayer(
      id: id,
      text: 'CUSTOM',
      x: 0.5,
      y: 0.84,
      fontSize: 12,
      letterSpacing: 2.5,
      colorValue: 0xFFFFFFFF,
      bold: true,
      uppercase: true,
      inFrontOfClock: _design.engine == CustomFaceEngine.photosStudio,
    );
    setState(() {
      _history.record(
        _design.copyWith(textLayers: [..._design.textLayers, layer]),
      );
      _selectedLayerId = id;
      _brushMode = false;
    });
  }

  Future<void> _saveDraft() async {
    final s = Strings.of(context);
    final drafts = await CustomFaceStudioStorage.save(_design);
    if (!mounted) return;
    setState(() => _savedDrafts = drafts);
    _setStatus(s.customFaceDraftSaved);
  }

  Future<void> _deleteDraft(String id) async {
    final drafts = await CustomFaceStudioStorage.delete(id);
    if (!mounted) return;
    setState(() => _savedDrafts = drafts);
  }

  Future<void> _renameDesign() async {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final ctrl = TextEditingController(text: _design.name);
    final result = await showCupertinoDialog<String>(
      context: context,
      builder: (ctx) => CupertinoAlertDialog(
        title: Text(ru ? 'Название циферблата' : 'Watch Face Name'),
        content: Padding(
          padding: const EdgeInsets.only(top: 12),
          child: CupertinoTextField(
            controller: ctrl,
            autofocus: true,
            maxLength: 36,
            placeholder: s.customFaceStudioTitle,
          ),
        ),
        actions: [
          CupertinoDialogAction(
            onPressed: () => Navigator.of(ctx).pop(),
            child: Text(s.cancel),
          ),
          CupertinoDialogAction(
            isDefaultAction: true,
            onPressed: () => Navigator.of(ctx).pop(ctrl.text.trim()),
            child: Text(s.save),
          ),
        ],
      ),
    );
    ctrl.dispose();
    if (result != null && result.isNotEmpty && mounted) {
      _updateDesign(_design.copyWith(name: result));
    }
  }

  Future<void> _exportWatchFace() async {
    if (_exporting || _submitting) return;
    final s = Strings.of(context);
    setState(() => _exporting = true);
    try {
      final bytes = await CustomFacePackager.package(
        _design,
        userPhoto: _userPhoto,
        stickerImages: _stickerImages,
      );
      final safeName = _design.name
          .toLowerCase()
          .replaceAll(RegExp(r'[^a-z0-9а-яё_-]+'), '_')
          .replaceAll(RegExp(r'_+'), '_')
          .replaceAll(RegExp(r'^_|_$'), '');
      final filename =
          '${safeName.isEmpty ? 'custom_face' : safeName}.watchface';
      final saved = await _files.save(bytes, filename);
      if (saved && mounted) {
        _setStatus(s.customFaceExported);
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _exporting = false);
    }
  }

  Future<void> _installOnWatch(NativeFaceController controller) async {
    if (_submitting || _exporting || !controller.canMutate) return;
    final s = Strings.of(context);
    setState(() {
      _submitting = true;
      _statusMessage = null;
      _statusIsError = false;
    });
    try {
      final bytes = await CustomFacePackager.package(
        _design,
        userPhoto: _userPhoto,
        stickerImages: _stickerImages,
      );
      if (!mounted) return;
      final ok = await controller.import(bytes);
      if (!mounted) return;
      if (ok) {
        final drafts = await CustomFaceStudioStorage.save(_design);
        if (!mounted) return;
        setState(() => _savedDrafts = drafts);
        _setStatus(nativeFaceStatus(controller.result, refresh: false));
      } else {
        final msg = nativeFaceStatus(controller.result, refresh: false);
        _setStatus(
          msg.isEmpty ? s.nativeFaceRejected : msg,
          isError: true,
        );
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    } finally {
      if (mounted) setState(() => _submitting = false);
    }
  }

  Future<void> _pickComplication(
    String slot,
    NativeFaceCollection collection,
  ) async {
    final s = Strings.of(context);
    final isKaleido = _design.engine == CustomFaceEngine.kaleidoscopeStudio;
    final profile = isKaleido
        ? (NativeFaceGallery.profile('type:kaleidoscope') ??
              NativeFaceGallery.profile('type:kaleidoscope rich'))
        : NativeFaceGallery.profile('bundle:com.apple.NTKParmesanFaceBundle');
    final currentMap = isKaleido
        ? _design.kaleidoscopeComplications
        : _design.photosComplications;
    final currentValue = currentMap[slot];
    final presentation = NativeComplicationPresentation(
      collection.complicationCatalog,
    );

    final items = profile != null
        ? NativeComplicationChoices.pickerItemsForTemplateSlot(
            profile,
            slot,
            collection,
            template: currentValue,
            locale: s.localeName,
          )
        : _fallbackBuiltinPickerItems(
            slot,
            isKaleido
                ? (slot == 'bottom center' ? const [3] : const [8])
                : const [6],
            s.localeName,
          );

    final picked = await pushNativeComplicationPicker(
      context,
      title: _slotLabel(slot, s.localeName),
      items: items,
      currentValue: currentValue,
      presentation: presentation,
    );
    if (picked == null || !mounted) return;

    final nextMap = Map<String, Map<String, dynamic>>.from(currentMap);
    if (picked.isEmpty) {
      nextMap.remove(slot);
    } else {
      final decoded = jsonDecode(picked);
      if (decoded is Map) {
        nextMap[slot] = Map<String, dynamic>.from(decoded);
      }
    }
    _updateDesign(
      isKaleido
          ? _design.copyWith(kaleidoscopeComplications: nextMap)
          : _design.copyWith(photosComplications: nextMap),
    );
  }

  List<NativeComplicationPickerItem> _fallbackBuiltinPickerItems(
    String slot,
    List<int> families,
    String locale,
  ) {
    final builtins = NativeComplicationVisuals.pickableForFamilies(families);
    return [
      for (final b in builtins)
        if (b.wire != null)
          NativeComplicationPickerItem(
            title: b.title(locale),
            section: b.sectionTitle(locale),
            value: b.wire!,
            artworkAsset: b.artworkAssetForSlot(slot, families),
          ),
    ];
  }

  static String _slotLabel(String slot, String locale) {
    final ru = locale.toLowerCase().startsWith('ru');
    return switch (slot) {
      'top' => ru ? 'Сверху' : 'Top',
      'bottom' => ru ? 'Снизу' : 'Bottom',
      'top left' => ru ? 'Сверху слева' : 'Top Left',
      'top right' => ru ? 'Сверху справа' : 'Top Right',
      'bottom center' => ru ? 'Снизу по центру' : 'Bottom Center',
      _ => slot,
    };
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final controller = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    final finish = AppleWatchFinish.maybeOf(context);
    final presets = CustomFacePresets.all(locale: s.localeName);
    final isKaleido = _design.engine == CustomFaceEngine.kaleidoscopeStudio;

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: _design.name,
        trailing: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 6),
              minimumSize: const Size(32, 32),
              onPressed: _renameDesign,
              child: const Icon(
                CupertinoIcons.pencil,
                size: 19,
                color: IosColors.systemOrange,
              ),
            ),
            Semantics(
              label: s.customFaceSaveDraft,
              button: true,
              child: CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 6),
                minimumSize: const Size(32, 32),
                onPressed: _saveDraft,
                child: const Icon(
                  CupertinoIcons.bookmark,
                  size: 19,
                  color: IosColors.systemOrange,
                ),
              ),
            ),
            Semantics(
              label: s.customFaceExportPackage,
              button: true,
              child: CupertinoButton(
                padding: const EdgeInsets.only(left: 6),
                minimumSize: const Size(32, 32),
                onPressed: _exporting || _submitting ? null : _exportWatchFace,
                child: _exporting
                    ? const CupertinoActivityIndicator(radius: 9)
                    : const Icon(
                        CupertinoIcons.share,
                        size: 19,
                        color: IosColors.systemOrange,
                      ),
              ),
            ),
          ],
        ),
      ),
      child: SafeArea(
        child: ListenableBuilder(
          listenable: controller,
          builder: (context, _) {
            final canInstall =
                controller.canMutate && !_submitting && !_exporting;
            return Column(
              children: [
                // Scrollable Stage + Active Tool Panel
                Expanded(
                  child: ListView(
                    padding: const EdgeInsets.only(bottom: 16),
                    children: [
                      // Watch Stage + Undo/Redo + Engine Switcher + Multi-Slide Strip
                      LayoutBuilder(
                        builder: (context, constraints) {
                          final screenW = (constraints.maxWidth * 0.42)
                              .clamp(112.0, 158.0);
                          return Container(
                            padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
                            decoration: const BoxDecoration(
                              gradient: LinearGradient(
                                begin: Alignment.topCenter,
                                end: Alignment.bottomCenter,
                                colors: [
                                  Color(0xFF14151A),
                                  IosColors.systemBackground,
                                ],
                              ),
                            ),
                            child: Column(
                              children: [
                                // Compact Undo / Redo / Brush-Active Toolbar
                                Row(
                                  children: [
                                    _StageActionPill(
                                      icon: CupertinoIcons.arrow_uturn_left,
                                      label: s.customFaceUndo,
                                      enabled: _history.canUndo,
                                      onTap: _undo,
                                    ),
                                    const SizedBox(width: 6),
                                    _StageActionPill(
                                      icon: CupertinoIcons.arrow_uturn_right,
                                      label: s.customFaceRedo,
                                      enabled: _history.canRedo,
                                      onTap: _redo,
                                    ),
                                    const Spacer(),
                                    if (_brushMode)
                                      GestureDetector(
                                        onTap: () =>
                                            setState(() => _brushMode = false),
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(
                                            horizontal: 9,
                                            vertical: 4,
                                          ),
                                          decoration: BoxDecoration(
                                            color: IosColors.systemRed,
                                            borderRadius: BorderRadius.circular(
                                              12,
                                            ),
                                          ),
                                          child: Text(
                                            s.nativeFaceImportDone,
                                            style: const TextStyle(
                                              color: Color(0xFFFFFFFF),
                                              fontSize: 11,
                                              fontWeight: FontWeight.w700,
                                            ),
                                          ),
                                        ),
                                      ),
                                  ],
                                ),
                                const SizedBox(height: 6),
                                CustomFaceStagePreview(
                                  design: _design,
                                  screenWidth: screenW,
                                  finish: finish,
                                  userPhoto: _userPhoto,
                                  stickerImages: _stickerImages,
                                  kaleidoscopeAngleRad: _crownAngleRad,
                                  selectedLayerId: _selectedLayerId,
                                  brushMode: _brushMode,
                                  showSnapX: _showSnapX,
                                  showSnapY: _showSnapY,
                                  onDragStart: _handleDragStart,
                                  onDragCanvas: _handleStageDrag,
                                  onDragEnd: _handleDragEnd,
                                  onBrushStart: _onBrushStart,
                                  onBrushUpdate: _onBrushUpdate,
                                  onBrushEnd: _onBrushEnd,
                                ),
                                const SizedBox(height: 10),
                                // Engine Switcher
                                Wrap(
                                  alignment: WrapAlignment.center,
                                  crossAxisAlignment: WrapCrossAlignment.center,
                                  spacing: 8,
                                  runSpacing: 6,
                                  children: [
                                    _EngineChip(
                                      label: s.customFaceEnginePhotos3d,
                                      icon: CupertinoIcons.layers_fill,
                                      selected: !isKaleido,
                                      onTap: () => _updateDesign(
                                        _design.copyWith(
                                          engine:
                                              CustomFaceEngine.photosStudio,
                                        ),
                                      ),
                                    ),
                                    _EngineChip(
                                      label: s.customFaceEngineKaleidoscope,
                                      icon: CupertinoIcons.sparkles,
                                      selected: isKaleido,
                                      onTap: () {
                                        setState(() => _brushMode = false);
                                        _updateDesign(
                                          _design.copyWith(
                                            engine: CustomFaceEngine
                                                .kaleidoscopeStudio,
                                          ),
                                        );
                                      },
                                    ),
                                  ],
                                ),
                                // Active Feature Badges (3D Depth / Live Motion)
                                if (_design.hasForegroundDepthLayer ||
                                    _design.hasMotionVideo)
                                  Padding(
                                    padding: const EdgeInsets.only(top: 6),
                                    child: Wrap(
                                      alignment: WrapAlignment.center,
                                      spacing: 6,
                                      runSpacing: 4,
                                      children: [
                                        if (_design.hasForegroundDepthLayer)
                                          _StatusBadge(
                                            icon: CupertinoIcons.cube_box_fill,
                                            label: s.customFaceDepthBadge,
                                            color: IosColors.systemOrange,
                                          ),
                                        if (_design.hasMotionVideo)
                                          _StatusBadge(
                                            icon:
                                                CupertinoIcons.play_circle_fill,
                                            label: s.customFaceMotionActive,
                                            color: IosColors.systemGreen,
                                          ),
                                      ],
                                    ),
                                  ),
                                // Multi-Slide Cycling Album Strip (Photos Studio)
                                if (!isKaleido) _buildSlidesStrip(s),
                              ],
                            ),
                          );
                        },
                      ),

                      // 5-Tab Studio Tool Strip
                      _buildTabBar(s, isKaleido),

                      // Active Tool Panel
                      switch (_tab) {
                        0 => StudioPresetsPanel(
                          current: _design,
                          presets: presets,
                          savedDrafts: _savedDrafts,
                          importingRemix: _importingRemix,
                          onSurpriseMe: _surpriseMe,
                          onRemixImport: _remixWatchFace,
                          onApplyPreset: (preset) {
                            setState(() {
                              _history.record(
                                preset.copyWith(
                                  id: 'custom-${DateTime.now().millisecondsSinceEpoch}',
                                ),
                              );
                              _selectedLayerId = null;
                              _brushMode = false;
                              _statusMessage = null;
                            });
                            unawaited(_syncMediaForActiveDesign());
                          },
                          onOpenDraft: (draft) {
                            setState(() {
                              _history.record(draft);
                              _selectedLayerId = null;
                              _brushMode = false;
                              _statusMessage = null;
                            });
                            unawaited(_syncMediaForActiveDesign());
                          },
                          onDeleteDraft: _deleteDraft,
                        ),
                        1 => StudioBackdropPanel(
                          design: _design,
                          userPhoto: _userPhoto,
                          pickingPhoto: _pickingPhoto,
                          autoTheming: _autoTheming,
                          encodingMotion: _encodingMotion,
                          brushMode: _brushMode,
                          brushErasing: _brushErasing,
                          brushRadius: _brushRadius,
                          onPickPhoto: _pickPhoto,
                          onAutoTheme: _autoThemeFromPhoto,
                          onSetBrushMode: (v) => setState(() {
                            _brushMode = v;
                            if (v) _selectedLayerId = null;
                          }),
                          onSetBrushErasing: (v) =>
                              setState(() => _brushErasing = v),
                          onSetBrushRadius: (v) =>
                              setState(() => _brushRadius = v),
                          onUndoBrushStroke: () {
                            if (_design.depthBrushStrokes.isEmpty) return;
                            _updateDesign(
                              _design.copyWith(
                                depthBrushStrokes: _design.depthBrushStrokes
                                    .sublist(
                                      0,
                                      _design.depthBrushStrokes.length - 1,
                                    ),
                              ),
                            );
                          },
                          onClearBrushStrokes: () => _updateDesign(
                            _design.copyWith(depthBrushStrokes: const []),
                          ),
                          onImportMotionVideo: _importMotionVideo,
                          onGenerateProceduralMotion: _generateProceduralMotion,
                          onRemoveMotionClip: () => _updateDesign(
                            _design.copyWith(clearMotionClip: true),
                          ),
                          onChange: _updateDesign,
                          onContinuousStart: _beginContinuousEdit,
                          onContinuousChange: _updateDesignContinuous,
                          onContinuousEnd: _endContinuousEdit,
                        ),
                        2 => StudioLayersPanel(
                          design: _design,
                          selectedLayerId: _selectedLayerId,
                          pickingSticker: _pickingSticker,
                          onSelectLayer: (id) => setState(() {
                            _selectedLayerId = id;
                            if (id != null) _brushMode = false;
                          }),
                          onChange: _updateDesign,
                          onContinuousStart: _beginContinuousEdit,
                          onContinuousChange: _updateDesignContinuous,
                          onContinuousEnd: _endContinuousEdit,
                          onAddSticker: _pickSticker,
                          onAddEmblem: _addEmblem,
                          onAddText: _addText,
                        ),
                        3 => StudioClockOrMotionPanel(
                          design: _design,
                          crownAngleRad: _crownAngleRad,
                          onCrownAngleChanged: (v) =>
                              setState(() => _crownAngleRad = v),
                          onChange: _updateDesign,
                        ),
                        _ => _buildComplicationsPanel(
                          s,
                          controller.collection,
                          isKaleido,
                        ),
                      },
                    ],
                  ),
                ),

                // Sticky Bottom Install Bar
                Container(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 10),
                  decoration: const BoxDecoration(
                    color: IosColors.barBackground,
                    border: Border(
                      top: BorderSide(
                        color: IosColors.hairlineBorder,
                        width: 0.5,
                      ),
                    ),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (_statusMessage != null && _statusMessage!.isNotEmpty)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 6),
                          child: Text(
                            _statusMessage!,
                            textAlign: TextAlign.center,
                            style: TextStyle(
                              color: _statusIsError
                                  ? IosColors.systemRed
                                  : IosColors.systemGreen,
                              fontSize: 12,
                              fontWeight: FontWeight.w500,
                            ),
                          ),
                        ),
                      SizedBox(
                        width: double.infinity,
                        child: CupertinoButton(
                          color: IosColors.systemOrange,
                          disabledColor: const Color(0xFF3A3A3E),
                          padding: const EdgeInsets.symmetric(vertical: 12),
                          borderRadius: BorderRadius.circular(12),
                          onPressed: canInstall
                              ? () => _installOnWatch(controller)
                              : null,
                          child: _submitting
                              ? const CupertinoActivityIndicator(
                                  color: Color(0xFFFFFFFF),
                                )
                              : Text(
                                  s.customFaceAddToWatch,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    color: canInstall
                                        ? const Color(0xFF000000)
                                        : IosColors.secondaryLabel,
                                    fontSize: 16,
                                    fontWeight: FontWeight.w700,
                                  ),
                                ),
                        ),
                      ),
                      if (!controller.canMutate && !_submitting)
                        Padding(
                          padding: const EdgeInsets.only(top: 5),
                          child: Text(
                            s.customFaceConnectToInstall,
                            textAlign: TextAlign.center,
                            style: const TextStyle(
                              color: IosColors.secondaryLabel,
                              fontSize: 11,
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }

  Widget _buildSlidesStrip(AppLocalizations s) {
    final total = _design.totalSlideCount;
    final activeIdx = _design.normalizedActiveSlideIndex;
    final textScale = MediaQuery.textScalerOf(context).scale(1.0);
    final stripHeight = (30.0 * textScale).clamp(30.0, 52.0);
    return Padding(
      padding: const EdgeInsets.only(top: 8),
      child: SizedBox(
        height: stripHeight,
        child: ListView(
          scrollDirection: Axis.horizontal,
          shrinkWrap: true,
          children: [
            for (var i = 0; i < total; i++) ...[
              if (i > 0) const SizedBox(width: 6),
              if (i == activeIdx)
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    color: IosColors.systemOrange,
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        '${i + 1}/$total',
                        style: const TextStyle(
                          color: Color(0xFF000000),
                          fontSize: 11,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      if (total > 1) ...[
                        const SizedBox(width: 4),
                        GestureDetector(
                          onTap: _deleteActiveSlide,
                          child: const Icon(
                            CupertinoIcons.xmark_circle_fill,
                            size: 14,
                            color: Color(0xCC000000),
                          ),
                        ),
                      ],
                    ],
                  ),
                )
              else
                GestureDetector(
                  onTap: () => _selectSlide(i),
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 10),
                    alignment: Alignment.center,
                    decoration: BoxDecoration(
                      color: IosColors.secondarySystemBackground,
                      borderRadius: BorderRadius.circular(14),
                      border: Border.all(color: const Color(0x33FFFFFF)),
                    ),
                    child: Text(
                      '${i + 1}',
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 11,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ),
            ],
            if (total < NativeFacePhotos.maxPhotos) ...[
              const SizedBox(width: 6),
              GestureDetector(
                onTap: _addSlide,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    color: IosColors.tertiarySystemBackground,
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(
                      color: const Color(0x66FF9F0A),
                      width: 0.8,
                    ),
                  ),
                  child: Text(
                    '+ ${s.customFaceAddSlide}',
                    style: const TextStyle(
                      color: IosColors.systemOrange,
                      fontSize: 11,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildTabBar(AppLocalizations s, bool isKaleido) {
    final textScale = MediaQuery.textScalerOf(context).scale(1.0);
    final barHeight = (44.0 * textScale).clamp(44.0, 74.0);
    final tabs = [
      (idx: 0, label: s.customFaceTabPresets, icon: CupertinoIcons.wand_stars),
      (idx: 1, label: s.customFaceTabBackdrop, icon: CupertinoIcons.photo),
      (idx: 2, label: s.customFaceTabLayers, icon: CupertinoIcons.layers),
      (
        idx: 3,
        label: isKaleido ? s.customFaceTabMotion : s.customFaceTabClock,
        icon: isKaleido ? CupertinoIcons.sparkles : CupertinoIcons.clock,
      ),
      (
        idx: 4,
        label: s.customFaceTabComplications,
        icon: CupertinoIcons.square_grid_2x2,
      ),
    ];

    return Container(
      height: barHeight,
      margin: const EdgeInsets.only(top: 4),
      decoration: const BoxDecoration(
        border: Border(
          top: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
          bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
        ),
      ),
      child: ListView.separated(
        key: const ValueKey('studio-tab-bar'),
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
        itemCount: tabs.length,
        separatorBuilder: (_, _) => const SizedBox(width: 6),
        itemBuilder: (_, i) {
          final t = tabs[i];
          final active = _tab == t.idx;
          return GestureDetector(
            onTap: () => setState(() => _tab = t.idx),
            child: Container(
              alignment: Alignment.center,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
              decoration: BoxDecoration(
                color: active
                    ? IosColors.secondarySystemBackground
                    : const Color(0x00000000),
                borderRadius: BorderRadius.circular(16),
                border: active
                    ? Border.all(color: IosColors.systemOrange, width: 1.2)
                    : null,
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    t.icon,
                    size: 14,
                    color: active
                        ? IosColors.systemOrange
                        : IosColors.secondaryLabel,
                  ),
                  const SizedBox(width: 5),
                  Text(
                    t.label,
                    style: TextStyle(
                      color: active ? IosColors.label : IosColors.secondaryLabel,
                      fontSize: 13,
                      fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }

  Widget _buildComplicationsPanel(
    AppLocalizations s,
    NativeFaceCollection collection,
    bool isKaleido,
  ) {
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final slots = isKaleido
        ? const ['top left', 'top right', 'bottom center']
        : const ['top', 'bottom'];
    final map = isKaleido
        ? _design.kaleidoscopeComplications
        : _design.photosComplications;
    final presentation = NativeComplicationPresentation(
      collection.complicationCatalog,
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        IosListSection(
          header: s.nativeFaceComplications,
          children: [
            for (final slot in slots)
              IosListTile(
                title: _slotLabel(slot, s.localeName),
                trailingText: map[slot] == null || map[slot]!.isEmpty
                    ? s.nativeFaceNoComplication
                    : presentation.title(map[slot]!, slot: slot),
                onTap: () => _pickComplication(slot, collection),
              ),
          ],
        ),
        if (!isKaleido)
          StudioPillStrip<CustomComplicationPodStyle>(
            title: s.customFaceComplicationPods,
            items: [
              (
                value: CustomComplicationPodStyle.none,
                label: ru ? 'Нет' : 'None',
                icon: null,
              ),
              (
                value: CustomComplicationPodStyle.frostedGlass,
                label: ru ? 'Стекло' : 'Frosted',
                icon: CupertinoIcons.drop,
              ),
              (
                value: CustomComplicationPodStyle.neonOutline,
                label: ru ? 'Неон' : 'Neon',
                icon: CupertinoIcons.sparkles,
              ),
              (
                value: CustomComplicationPodStyle.metallicRing,
                label: ru ? 'Металл' : 'Metallic',
                icon: CupertinoIcons.circle,
              ),
              (
                value: CustomComplicationPodStyle.tacticalHud,
                label: 'HUD',
                icon: CupertinoIcons.viewfinder,
              ),
            ],
            selected: _design.complicationPodStyle,
            onSelect: (p) =>
                _updateDesign(_design.copyWith(complicationPodStyle: p)),
          ),
      ],
    );
  }
}

class _StageActionPill extends StatelessWidget {
  final IconData icon;
  final String label;
  final bool enabled;
  final VoidCallback onTap;

  const _StageActionPill({
    required this.icon,
    required this.label,
    required this.enabled,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: label,
      button: true,
      enabled: enabled,
      child: GestureDetector(
        onTap: enabled ? onTap : null,
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 5),
          decoration: BoxDecoration(
            color: IosColors.secondarySystemBackground,
            borderRadius: BorderRadius.circular(12),
          ),
          child: Icon(
            icon,
            size: 15,
            color: enabled
                ? IosColors.systemOrange
                : const Color(0x44FFFFFF),
          ),
        ),
      ),
    );
  }
}

class _StatusBadge extends StatelessWidget {
  final IconData icon;
  final String label;
  final Color color;

  const _StatusBadge({
    required this.icon,
    required this.label,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 3),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.16),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: color.withValues(alpha: 0.4), width: 0.8),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 12, color: color),
          const SizedBox(width: 5),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                color: color,
                fontSize: 11,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _EngineChip extends StatelessWidget {
  final String label;
  final IconData icon;
  final bool selected;
  final VoidCallback onTap;

  const _EngineChip({
    required this.label,
    required this.icon,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
        decoration: BoxDecoration(
          color: selected
              ? IosColors.systemOrange
              : IosColors.secondarySystemBackground,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              icon,
              size: 13,
              color: selected ? const Color(0xFF000000) : IosColors.label,
            ),
            const SizedBox(width: 5),
            Flexible(
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: selected ? const Color(0xFF000000) : IosColors.label,
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

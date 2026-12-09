import 'dart:async';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../../controllers/native_face_controller.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../models/native_face_collection.dart';
import '../../../providers/watch_provider.dart';
import '../../../services/native_face_gallery.dart';
import '../../../services/watch_face_files.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/apple_watch_case_frame.dart';
import '../../../widgets/ios_nav_bar.dart';
import '../native_face_presentation.dart';
import 'custom_face_stage_preview.dart';
import 'custom_face_studio_panels.dart';
import 'studio_export_workflows.dart';
import 'studio_media_workflows.dart';
import 'studio_stage_chrome.dart';

enum _BusyOp { photo, sticker, autoTheme, motion, remix, export, install }

/// Pro Custom Watch Face Studio producing watchOS 26.2-verified `.watchface`
/// packages with interactive 3D Photo Depth Brush, PNG Stickers, Live Motion
/// `.mov` video, multi-slide cycling albums, full watchOS pigment/numeral
/// catalogs, 40-step Undo/Redo, Auto-Theme, Remix, and Live Kaleidoscope.
class CustomFaceStudioScreen extends StatefulWidget {
  final CustomFaceDesign? initialDesign;
  final WatchFaceFiles? files;

  const CustomFaceStudioScreen({super.key, this.initialDesign, this.files});

  @override
  State<CustomFaceStudioScreen> createState() => _CustomFaceStudioScreenState();
}

class _CustomFaceStudioScreenState extends State<CustomFaceStudioScreen> {
  late final CustomFaceHistory _history;
  final StudioMediaCache _media = StudioMediaCache();
  final StudioStageDragController _drag = StudioStageDragController();
  final Set<_BusyOp> _busy = {};

  List<CustomFaceDesign> _savedDrafts = const [];
  int _tab = 0; // 0: Presets, 1: Backdrop, 2: Dial & 3D, 3: Clock/Motion, 4: Widgets
  String? _selectedLayerId;
  double _crownAngleRad = 0.35;
  bool _brushMode = false;
  bool _brushErasing = false;
  double _brushRadius = 0.075;
  bool _showSnapX = false;
  bool _showSnapY = false;
  String? _statusMessage;
  bool _statusIsError = false;
  int _layerNonce = 0;

  CustomFaceDesign get _design => _history.current;
  WatchFaceFiles get _files => widget.files ?? WatchFaceFiles();
  bool _isBusy(_BusyOp op) => _busy.contains(op);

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

  @override
  void dispose() {
    _media.dispose();
    super.dispose();
  }

  void _mutate(VoidCallback fn) {
    if (!mounted) return;
    setState(fn);
  }

  Future<void> _runOp(
    _BusyOp op,
    Future<void> Function() task, {
    bool showError = true,
    bool clearStatus = false,
    _BusyOp? blockedBy,
  }) async {
    if (_isBusy(op) || (blockedBy != null && _isBusy(blockedBy))) return;
    _mutate(() {
      _busy.add(op);
      if (clearStatus) _clearStatus();
    });
    try {
      await task();
    } catch (error) {
      if (!showError) rethrow;
      if (!mounted) return;
      await showFaceFileError(context, error);
    } finally {
      if (mounted) _mutate(() => _busy.remove(op));
    }
  }

  Future<void> _bootstrap() async {
    try {
      await NativeFaceGallery.load();
    } on Exception {
      // Studio remains functional even if gallery catalog failed to load.
    }
    final drafts = await StudioExportWorkflows.loadDrafts();
    if (!mounted) return;
    _mutate(() => _savedDrafts = drafts);
    await _syncMedia();
  }

  bool _hasLayerId(CustomFaceDesign design, String? id) =>
      id != null &&
      (design.stickerLayers.any((s) => s.id == id) ||
          design.emblemLayers.any((e) => e.id == id) ||
          design.textLayers.any((t) => t.id == id));

  Future<void> _syncMedia() => _media.syncForDesign(
    _design,
    isMounted: () => mounted,
    onUpdated: ({bool clearedPhoto = false}) => _mutate(() {
      if (clearedPhoto) _brushMode = false;
    }),
  );

  // --- Centralized design, history & status helpers ---

  bool _isBrushAllowed(CustomFaceDesign design) =>
      design.engine == CustomFaceEngine.photosStudio &&
      design.backgroundKind == CustomBackgroundKind.photo &&
      _media.userPhoto != null;

  void _clearStatus() {
    _statusMessage = null;
    _statusIsError = false;
  }

  void _updateDesign(
    CustomFaceDesign next, {
    bool recordUndo = true,
    String? selectLayerId,
    bool resetSelection = false,
  }) => _mutate(() {
    recordUndo ? _history.record(next) : _history.replaceCurrent(next);
    if (resetSelection) {
      _selectedLayerId = null;
      _brushMode = false;
    } else if (selectLayerId != null) {
      _selectedLayerId = selectLayerId;
      _brushMode = false;
    } else if (!_hasLayerId(next, _selectedLayerId)) {
      _selectedLayerId = null;
    }
    if (!_isBrushAllowed(next)) _brushMode = false;
    _clearStatus();
  });

  void _loadDesign(CustomFaceDesign next, {bool syncMedia = true}) {
    _updateDesign(next, resetSelection: true);
    if (syncMedia) unawaited(_syncMedia());
  }

  void _applyHistoryStep(CustomFaceDesign? step) {
    if (step == null) return;
    _mutate(() {
      if (!_hasLayerId(step, _selectedLayerId)) _selectedLayerId = null;
      if (step.engine != CustomFaceEngine.photosStudio ||
          step.backgroundKind != CustomBackgroundKind.photo) {
        _brushMode = false;
      }
      _statusMessage = null;
    });
    unawaited(_syncMedia());
  }

  void _setStatus(String message, {bool isError = false}) => _mutate(() {
    _statusMessage = message;
    _statusIsError = isError;
  });

  // --- Media, Brush, Drag & Layer actions ---

  Future<void> _pickPhoto() => _runOp(_BusyOp.photo, () async {
    final next = await StudioMediaWorkflows.pickPhotoIntoCache(
      files: _files,
      cache: _media,
      design: _design,
      isMounted: () => mounted,
    );
    if (!mounted || next == null) return;
    _updateDesign(next, resetSelection: true);
  });

  Future<void> _autoThemeFromPhoto() {
    final photo = _media.userPhoto;
    if (photo == null) return Future.value();
    return _runOp(_BusyOp.autoTheme, showError: false, () async {
      final themed = await StudioMediaWorkflows.extractAutoTheme(photo, _design);
      if (!mounted) return;
      _updateDesign(themed);
    });
  }

  Future<void> _pickSticker() {
    if (_design.stickerLayers.length >= 4) return Future.value();
    return _runOp(_BusyOp.sticker, () async {
      final res = await StudioMediaWorkflows.pickStickerIntoCache(
        files: _files,
        cache: _media,
        design: _design,
        layerNonce: ++_layerNonce,
        isMounted: () => mounted,
      );
      if (!mounted || res == null) return;
      _updateDesign(res.design, selectLayerId: res.layerId);
    });
  }

  Future<void> _importMotionVideo() => _runOp(_BusyOp.motion, () async {
    final next = await StudioMediaWorkflows.importMotionIntoCache(
      files: _files,
      cache: _media,
      design: _design,
      isMounted: () => mounted,
    );
    if (!mounted || next == null) return;
    _updateDesign(next);
    _setStatus(Strings.of(context).customFaceMotionActive);
  });

  Future<void> _generateProceduralMotion() => _runOp(_BusyOp.motion, () async {
    final clip = await StudioMediaWorkflows.generateProceduralMotion(
      _design,
      userPhoto: _media.userPhoto,
      stickerImages: _media.stickerImages,
    );
    if (!mounted) return;
    _updateDesign(_design.copyWith(motionClip: clip));
    _setStatus(Strings.of(context).customFaceMotionActive);
  });

  void _handleDragStart() {
    if (_drag.beginDrag(
      _design,
      selectedLayerId: _selectedLayerId,
      userPhoto: _media.userPhoto,
    )) {
      _history.beginTransaction();
    }
  }

  void _handleStageDrag(Offset delta) {
    final update = _drag.updateDrag(
      _design,
      delta,
      selectedLayerId: _selectedLayerId,
      userPhoto: _media.userPhoto,
      crownAngleRad: _crownAngleRad,
    );
    if (update == null) return;
    _mutate(() {
      if (update.design != null) {
        _showSnapX = update.snapX;
        _showSnapY = update.snapY;
        _history.updateTransaction(update.design!);
        _clearStatus();
      }
      if (update.crownAngleRad != null) _crownAngleRad = update.crownAngleRad!;
    });
  }

  void _handleDragEnd() {
    _drag.reset();
    _mutate(() {
      _history.endTransaction();
      _showSnapX = false;
      _showSnapY = false;
    });
  }

  void _addLayer(
    ({CustomFaceDesign design, String layerId})? Function(
      CustomFaceDesign, {
      required int layerNonce,
    })
    create,
  ) {
    final res = create(_design, layerNonce: ++_layerNonce);
    if (res != null) _updateDesign(res.design, selectLayerId: res.layerId);
  }

  // --- Export, install, remix, draft & complication workflows ---

  Future<void> _remixWatchFace() => _runOp(_BusyOp.remix, () async {
    final remixed = await StudioExportWorkflows.importRemixWatchFace(
      files: _files,
      isMounted: () => mounted,
    );
    if (remixed == null || !mounted) return;
    _updateDesign(remixed, resetSelection: true);
    await _syncMedia();
    if (!mounted) return;
    _setStatus(Strings.of(context).customFaceRemixImport);
  });

  Future<void> _saveDraft() async {
    final savedText = Strings.of(context).customFaceDraftSaved;
    final drafts = await StudioExportWorkflows.saveDraft(_design);
    if (!mounted) return;
    _mutate(() => _savedDrafts = drafts);
    _setStatus(savedText);
  }

  Future<void> _deleteDraft(String id) async {
    final drafts = await StudioExportWorkflows.deleteDraft(id);
    if (!mounted) return;
    _mutate(() => _savedDrafts = drafts);
  }

  Future<void> _renameDesign() async {
    final result = await StudioExportWorkflows.showRenameDesignDialog(
      context,
      initialName: _design.name,
    );
    if (!mounted || result == null) return;
    _updateDesign(_design.copyWith(name: result));
  }

  Future<void> _exportWatchFace() {
    final exportedText = Strings.of(context).customFaceExported;
    return _runOp(_BusyOp.export, blockedBy: _BusyOp.install, () async {
      final saved = await StudioExportWorkflows.exportWatchFace(
        design: _design,
        files: _files,
        userPhoto: _media.userPhoto,
        stickerImages: _media.stickerImages,
        isMounted: () => mounted,
      );
      if (!mounted) return;
      if (saved) _setStatus(exportedText);
    });
  }

  Future<void> _installOnWatch(NativeFaceController controller) {
    if (!controller.canMutate) return Future.value();
    final rejectedText = Strings.of(context).nativeFaceRejected;
    return _runOp(
      _BusyOp.install,
      blockedBy: _BusyOp.export,
      clearStatus: true,
      () async {
        final outcome = await StudioExportWorkflows.installOnWatch(
          controller: controller,
          design: _design,
          userPhoto: _media.userPhoto,
          stickerImages: _media.stickerImages,
          fallbackRejectedMessage: rejectedText,
          isMounted: () => mounted,
        );
        if (!mounted || outcome == null) return;
        _mutate(() {
          if (outcome.updatedDrafts != null) {
            _savedDrafts = outcome.updatedDrafts!;
          }
          _statusMessage = outcome.message;
          _statusIsError = outcome.isError;
        });
      },
    );
  }

  Future<void> _pickComplication(
    String slot,
    NativeFaceCollection collection,
  ) async {
    final updated = await StudioExportWorkflows.pickComplication(
      context,
      design: _design,
      slot: slot,
      collection: collection,
    );
    if (!mounted || updated == null) return;
    _updateDesign(updated);
  }

  // --- Layout ---

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final controller = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    final finish = AppleWatchFinish.maybeOf(context);
    final presets = CustomFacePresets.all(locale: s.localeName);
    final isKaleido = _design.engine == CustomFaceEngine.kaleidoscopeStudio;
    final submitting = _isBusy(_BusyOp.install);
    final exporting = _isBusy(_BusyOp.export);

    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: _design.name,
        trailing: StudioNavBarActions(
          exporting: exporting,
          submitting: submitting,
          onRename: _renameDesign,
          onSaveDraft: _saveDraft,
          onExport: _exportWatchFace,
        ),
      ),
      child: SafeArea(
        child: ListenableBuilder(
          listenable: controller,
          builder: (context, _) {
            final canInstall =
                controller.canMutate && !submitting && !exporting;
            return Column(
              children: [
                Expanded(
                  child: ListView(
                    padding: const EdgeInsets.only(bottom: 16),
                    children: [
                      StudioStageSection(
                        design: _design,
                        canUndo: _history.canUndo,
                        canRedo: _history.canRedo,
                        brushMode: _brushMode,
                        onUndo: () => _applyHistoryStep(_history.undo()),
                        onRedo: () => _applyHistoryStep(_history.redo()),
                        onExitBrushMode: () =>
                            _mutate(() => _brushMode = false),
                        onSelectEngine: (engine) =>
                            _updateDesign(_design.copyWith(engine: engine)),
                        onSelectSlide: (i) {
                          final n = StudioMediaWorkflows.selectSlide(_design, i);
                          if (n != null) _loadDesign(n);
                        },
                        onAddSlide: () {
                          final n = StudioMediaWorkflows.addSlide(_design);
                          if (n != null) _loadDesign(n, syncMedia: false);
                        },
                        onDeleteActiveSlide: () {
                          if (_design.extraSlides.isNotEmpty) {
                            _loadDesign(_design.deleteActiveSlide());
                          }
                        },
                        previewBuilder: (w) => _buildStagePreview(w, finish),
                      ),
                      StudioTabBar(
                        activeTab: _tab,
                        isKaleido: isKaleido,
                        onSelectTab: (tab) => _mutate(() => _tab = tab),
                      ),
                      _buildActivePanel(presets, controller.collection),
                    ],
                  ),
                ),
                StudioBottomInstallBar(
                  statusMessage: _statusMessage,
                  statusIsError: _statusIsError,
                  canMutate: controller.canMutate,
                  canInstall: canInstall,
                  submitting: submitting,
                  onInstall: () => _installOnWatch(controller),
                ),
              ],
            );
          },
        ),
      ),
    );
  }

  Widget _buildStagePreview(double width, AppleWatchFinish finish) =>
      CustomFaceStagePreview(
        design: _design,
        screenWidth: width,
        finish: finish,
        userPhoto: _media.userPhoto,
        stickerImages: _media.stickerImages,
        kaleidoscopeAngleRad: _crownAngleRad,
        selectedLayerId: _selectedLayerId,
        brushMode: _brushMode,
        showSnapX: _showSnapX,
        showSnapY: _showSnapY,
        onDragStart: _handleDragStart,
        onDragCanvas: _handleStageDrag,
        onDragEnd: _handleDragEnd,
        onBrushStart: (pt) => _updateDesign(
          StudioMediaWorkflows.startBrushStroke(
            _design,
            pt,
            radius: _brushRadius,
            erase: _brushErasing,
          ),
        ),
        onBrushUpdate: (pt) {
          final next = StudioMediaWorkflows.appendBrushPoint(_design, pt);
          if (next != null) _updateDesign(next, recordUndo: false);
        },
      );

  void _onContinuousChange(CustomFaceDesign next) => _mutate(() {
    _history.updateTransaction(next);
    _clearStatus();
  });

  Widget _buildActivePanel(
    List<CustomFaceDesign> presets,
    NativeFaceCollection collection,
  ) => switch (_tab) {
    0 => StudioPresetsPanel(
      current: _design,
      presets: presets,
      savedDrafts: _savedDrafts,
      importingRemix: _isBusy(_BusyOp.remix),
      onSurpriseMe: () => _loadDesign(
        CustomFacePresets.randomize(
          id: 'custom-${DateTime.now().millisecondsSinceEpoch}',
          locale: Strings.of(context).localeName,
        ),
      ),
      onRemixImport: _remixWatchFace,
      onApplyPreset: (preset) => _loadDesign(
        preset.copyWith(id: 'custom-${DateTime.now().millisecondsSinceEpoch}'),
      ),
      onOpenDraft: _loadDesign,
      onDeleteDraft: _deleteDraft,
    ),
    1 => StudioBackdropPanel(
      design: _design,
      userPhoto: _media.userPhoto,
      pickingPhoto: _isBusy(_BusyOp.photo),
      autoTheming: _isBusy(_BusyOp.autoTheme),
      encodingMotion: _isBusy(_BusyOp.motion),
      brushMode: _brushMode,
      brushErasing: _brushErasing,
      brushRadius: _brushRadius,
      onPickPhoto: _pickPhoto,
      onAutoTheme: _autoThemeFromPhoto,
      onSetBrushMode: (v) => _mutate(() {
        _brushMode = v;
        if (v) _selectedLayerId = null;
      }),
      onSetBrushErasing: (v) => _mutate(() => _brushErasing = v),
      onSetBrushRadius: (v) => _mutate(() => _brushRadius = v),
      onUndoBrushStroke: () {
        final next = StudioMediaWorkflows.undoBrushStroke(_design);
        if (next != null) _updateDesign(next);
      },
      onClearBrushStrokes: () =>
          _updateDesign(_design.copyWith(depthBrushStrokes: const [])),
      onImportMotionVideo: _importMotionVideo,
      onGenerateProceduralMotion: _generateProceduralMotion,
      onRemoveMotionClip: () =>
          _updateDesign(_design.copyWith(clearMotionClip: true)),
      onChange: _updateDesign,
      onContinuousStart: _history.beginTransaction,
      onContinuousChange: _onContinuousChange,
      onContinuousEnd: () => _mutate(() => _history.endTransaction()),
    ),
    2 => StudioLayersPanel(
      design: _design,
      selectedLayerId: _selectedLayerId,
      pickingSticker: _isBusy(_BusyOp.sticker),
      onSelectLayer: (id) => _mutate(() {
        _selectedLayerId = id;
        if (id != null) _brushMode = false;
      }),
      onChange: _updateDesign,
      onContinuousStart: _history.beginTransaction,
      onContinuousChange: _onContinuousChange,
      onContinuousEnd: () => _mutate(() => _history.endTransaction()),
      onAddSticker: _pickSticker,
      onAddEmblem: () => _addLayer(StudioMediaWorkflows.appendEmblem),
      onAddText: () => _addLayer(StudioMediaWorkflows.appendText),
    ),
    3 => StudioClockOrMotionPanel(
      design: _design,
      crownAngleRad: _crownAngleRad,
      onCrownAngleChanged: (v) => _mutate(() => _crownAngleRad = v),
      onChange: _updateDesign,
    ),
    _ => StudioComplicationsPanel(
      design: _design,
      collection: collection,
      onPickSlot: (slot) => _pickComplication(slot, collection),
      onChange: _updateDesign,
    ),
  };
}

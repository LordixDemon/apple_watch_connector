import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_autosave_controller.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_face_transient_preview.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_edit_metadata.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_monogram.dart';
import '../../services/native_face_options.dart';
import 'native_face_editor_helpers.dart';
import 'native_face_editor_sections.dart';
import 'native_face_presentation.dart';
import 'native_monogram_editor_screen.dart';
import 'widgets/native_face_dialogs.dart';
import 'widgets/native_face_raw_editor_screen.dart';

/// Edits the actual NTK dictionary; opaque descriptors and intents survive every save.
class NativeFaceEditorScreen extends StatefulWidget {
  final NativeWatchFace face;
  final String pair, epoch;

  const NativeFaceEditorScreen({
    super.key,
    required this.face,
    required this.pair,
    required this.epoch,
  });

  @override
  State<NativeFaceEditorScreen> createState() => _NativeFaceEditorScreenState();
}

class _NativeFaceEditorScreenState extends State<NativeFaceEditorScreen> {
  final _preview = NativeFaceTransientPreview();
  late final _draft = NativeFaceEditorDraftState(
    config: widget.face.configuration,
    original: widget.face.configurationJson,
  );
  late final _resolvers = NativeFaceEditorResolvers(widget.face);
  final _editMetadata = NativeFaceEditMetadata();
  bool _advanced = false;
  bool _leaving = false;
  NativeFaceController? _listenedController;
  NativeFaceAutosaveController? _listenedAutosave;
  Listenable? _editorListenable;

  NativeFaceAutosaveController get _autosave =>
      context.read<WatchProvider>().nativeFaceAutosave;

  Listenable _ensureListenable(
    NativeFaceController controller,
    NativeFaceAutosaveController autosave,
  ) {
    if (!identical(controller, _listenedController) ||
        !identical(autosave, _listenedAutosave) ||
        _editorListenable == null) {
      _listenedController = controller;
      _listenedAutosave = autosave;
      _editorListenable = Listenable.merge([controller, autosave]);
    }
    return _editorListenable!;
  }

  @override
  void initState() {
    super.initState();
    if (!NativeFaceGallery.isLoaded) {
      unawaited(_loadProfiles());
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final watch = context.read<WatchProvider>();
    _ensureListenable(watch.nativeFaces, watch.nativeFaceAutosave);
  }

  @override
  void dispose() {
    _preview.dispose();
    super.dispose();
  }

  Future<void> _loadProfiles() async {
    try {
      await NativeFaceGallery.load();
      if (mounted) setState(() {});
    } on Exception {
      // The observed configuration and known bundle schema remain editable.
    }
  }

  bool _canEditMonogram(WatchProvider watch) {
    final baseline = watch.monogramMirror;
    return baseline != null &&
        baseline.pair == widget.pair &&
        baseline.epoch == widget.epoch &&
        baseline.canWrite(DateTime.now().millisecondsSinceEpoch);
  }

  bool _canEdit(NativeFaceController controller) =>
      _samePair(controller) &&
      _autosave.canEdit(widget.pair, widget.epoch, widget.face.id);

  bool _samePair(NativeFaceController controller) =>
      controller.collection.pair == widget.pair &&
      controller.collection.epoch == widget.epoch &&
      controller.collection.face(widget.face.id) != null;

  void _commit(void Function() mutate) {
    setState(() {
      mutate();
      _draft.dirty = true;
      _stage();
    });
  }

  void _stage() {
    final prepared = _draft.prepareStage(_editMetadata);
    if (prepared == null) return;
    final autosave = _autosave;
    unawaited(() async {
      final saved = await autosave.stage(
        widget.pair,
        widget.epoch,
        widget.face.id,
        prepared.expected,
        prepared.desired,
      );
      if (!mounted || _draft.staged != prepared.desired) return;
      if (!saved &&
          autosave.edit(widget.pair, widget.face.id)?.desired !=
              prepared.desired) {
        setState(() {
          _draft.staged = prepared.expected;
          _draft.localUnstaged = true;
        });
      }
    }());
  }

  Future<void> _retry() async {
    if (_draft.localUnstaged) {
      setState(_stage);
      return;
    }
    await _autosave.retry(widget.pair, widget.epoch, widget.face.id);
  }

  Future<void> _editMonogram() async {
    final watch = context.read<WatchProvider>();
    final baseline = watch.monogramMirror;
    if (baseline == null ||
        baseline.pair != widget.pair ||
        baseline.epoch != widget.epoch ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch)) {
      return;
    }
    final navigator = Navigator.of(context);
    await navigator.push(
      CupertinoPageRoute<void>(
        fullscreenDialog: true,
        builder: (_) => NativeMonogramEditorScreen(
          initialText: watch.monogramSync.text ?? '',
          canSubmit: () =>
              mounted &&
              watch.monogramMirror != null &&
              baseline.sameBaseline(watch.monogramMirror!) &&
              baseline.canWrite(DateTime.now().millisecondsSinceEpoch),
          submit: (text) => watch.setNativeMonogram(text, baseline),
        ),
      ),
    );
    if (!mounted) return;
  }

  Future<void> _editParameters(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller, {
    bool editVariants = false,
  }) async {
    if (!_resolvers.slotAvailable(slot, _draft.config)) return;
    final value = section[slot];
    if (value is! Map<String, dynamic>) return;
    final before = jsonEncode(value);
    final revision = _draft.draftRevision;
    final edited = await openNativeFaceComplicationSettingsForSlot(
      context: context,
      resolvers: _resolvers,
      section: section,
      slot: slot,
      controller: controller,
      editVariants: editVariants,
    );
    if (!mounted) return;
    if (edited == null ||
        !_canEdit(controller) ||
        !_resolvers.slotAvailable(slot, _draft.config) ||
        revision != _draft.draftRevision ||
        !_samePair(controller) ||
        jsonEncode(section[slot]) != before ||
        jsonEncode(edited) == before) {
      return;
    }
    _commit(() => section[slot] = edited);
  }

  Future<void> _leave() async {
    if (_leaving || !_draft.dirty) return;
    if (!_draft.localUnstaged &&
        _autosave.edit(widget.pair, widget.face.id) != null) {
      await showFaceFileError(
        context,
        FormatException(Strings.current.nativeFaceSaveFailed),
      );
      return;
    }
    _leaving = true;
    try {
      final discard = await showDiscardFaceDraftDialog(context);
      if (!mounted || discard != true) return;
      setState(() {
        _draft.dirty = false;
        _draft.localUnstaged = false;
      });
      await WidgetsBinding.instance.endOfFrame;
      if (!mounted) return;
      final navigator = Navigator.of(context);
      await navigator.maybePop();
    } finally {
      _leaving = false;
    }
  }

  void _selectField(
    Map<String, dynamic> values,
    String field,
    String selected,
    NativeFaceController controller,
  ) {
    if (!mounted ||
        selected == values[field] ||
        !_canEdit(controller) ||
        !_samePair(controller)) {
      return;
    }
    final profile = NativeFaceOptions.profile(widget.face);
    if (profile?.options[field]?.contains(selected) != true) return;
    _commit(() => profile!.selectOption(_draft.config!, field, selected));
  }

  void _selectPigment(
    String field,
    String selected,
    NativeFaceController controller,
  ) {
    _preview.clear();
    if (!mounted ||
        !_canEdit(controller) ||
        !_samePair(controller) ||
        !_draft.canApplyPigment(widget.face, field, selected)) {
      return;
    }
    _commit(() => _draft.applyPigment(widget.face, field, selected));
  }

  Future<void> _choose(
    Map<String, dynamic> values,
    String field,
    NativeFaceController controller,
  ) async {
    final revision = _draft.draftRevision;
    final selected = await pickNativeFaceFieldValue(
      context: context,
      face: widget.face,
      config: _draft.config,
      values: values,
      field: field,
      controller: controller,
    );
    if (!mounted) return;
    if (selected != null &&
        selected != values[field] &&
        _canEdit(controller) &&
        revision == _draft.draftRevision &&
        _samePair(controller)) {
      _commit(
        () => _draft.applyChosenField(widget.face, values, field, selected),
      );
    }
  }

  Future<void> _chooseControl(NativeFaceControl control) async {
    final configuration = _draft.config;
    if (configuration == null || control.group(configuration) == null) return;
    final revision = _draft.draftRevision;
    final selected = await pickNativeFaceControlValue(
      context: context,
      control: control,
      config: configuration,
    );
    if (!mounted || selected == null) return;
    final controller = context.read<WatchProvider>().nativeFaces;
    if (!_canEdit(controller) || revision != _draft.draftRevision) return;
    setState(() {
      if (control.select(configuration, selected)) {
        _draft.dirty = true;
        _stage();
      }
    });
  }

  Future<void> _copy(NativeFaceController controller) async {
    final duplicated = await controller.duplicate(widget.face.id);
    if (!mounted || !duplicated) return;
    final collection = controller.collection;
    final face = collection.face(collection.selected ?? '');
    if (face == null || face.id == widget.face.id) return;
    Navigator.of(context).pushReplacement(
      CupertinoPageRoute(
        builder: (_) => NativeFaceEditorScreen(
          face: face,
          pair: collection.pair!,
          epoch: collection.epoch!,
        ),
      ),
    );
  }

  Future<void> _edit(Map<String, dynamic> section, String key) async {
    final revision = _draft.draftRevision;
    final result = await showEditFaceFieldDialog(
      context,
      fieldKey: key,
      currentValue: section[key],
    );
    if (!mounted) return;
    if (result.accepted &&
        revision == _draft.draftRevision &&
        _canEdit(context.read<WatchProvider>().nativeFaces)) {
      _commit(() => section[key] = result.value);
    }
  }

  Future<void> _complication(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller,
  ) async {
    if (!_resolvers.slotAvailable(slot, _draft.config) ||
        _resolvers.isFixedBuiltInSlot(section, slot, controller)) {
      return;
    }
    final revision = _draft.draftRevision;
    final selected = await pickNativeFaceComplicationValue(
      context: context,
      face: widget.face,
      section: section,
      slot: slot,
      controller: controller,
      resolvers: _resolvers,
    );
    if (!mounted) return;
    if (selected != null &&
        _canEdit(controller) &&
        _resolvers.slotAvailable(slot, _draft.config) &&
        revision == _draft.draftRevision &&
        _samePair(controller) &&
        _draft.complicationValueChanged(section, slot, selected)) {
      _commit(() => _draft.applyComplicationSelection(section, slot, selected));
    }
  }

  Future<void> _delete(NativeFaceController controller) async {
    final accepted = await showDeleteFaceDialog(context);
    if (!mounted || accepted != true || !_samePair(controller)) return;
    final removed = await controller.remove(widget.face.id);
    if (!mounted || !removed) return;
    Navigator.pop(context);
  }

  Future<void> _export() async {
    try {
      final controller = context.read<WatchProvider>().nativeFaces;
      final saved = await exportNativeWatchFace(
        controller: controller,
        faceId: widget.face.id,
        samePair: _samePair(controller),
      );
      if (!mounted) return;
      if (saved) await showFaceSavedDialog(context);
    } catch (error) {
      if (!mounted) return;
      await showFaceFileError(context, error);
    }
  }

  Future<void> _editRaw() async {
    final baseConfig = _draft.config ?? widget.face.cachedConfiguration;
    if (baseConfig == null) return;
    final revision = _draft.draftRevision;
    final updated = await showNativeFaceRawEditor(
      context,
      baseConfig: baseConfig,
    );
    if (!mounted) return;
    if (updated != null &&
        revision == _draft.draftRevision &&
        _canEdit(context.read<WatchProvider>().nativeFaces)) {
      _commit(() => _draft.config = updated);
    }
  }

  void _onMonogramChanged(
    NativeFaceMonogram monogram,
    bool value,
    NativeFaceController controller,
  ) {
    if (!_canEdit(controller)) return;
    setState(() {
      if (monogram.select(_draft.config!, value)) {
        _draft.dirty = true;
        _stage();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final controller = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    final autosave = context
        .select<WatchProvider, NativeFaceAutosaveController>(
          (provider) => provider.nativeFaceAutosave,
        );
    return ListenableBuilder(
      listenable: _ensureListenable(controller, autosave),
      builder: (context, _) => _buildEditor(context, controller),
    );
  }

  Widget _buildEditor(BuildContext context, NativeFaceController controller) {
    final current = controller.collection.face(widget.face.id);
    final edit = _autosave.edit(widget.pair, widget.face.id);
    _draft.syncFromAutosave(current, edit);
    final enabled = _canEdit(controller);
    _preview.bind(_draft.config, (
      controller.collection.pair,
      controller.collection.epoch,
      widget.face.id,
    ), enabled: enabled && _samePair(controller));
    final actionable = enabled && controller.canMutate && !_draft.dirty;
    final saveState = edit?.state;
    final retry =
        _draft.localUnstaged ||
        saveState != null &&
            saveState != NativeFaceSaveState.pending &&
            saveState != NativeFaceSaveState.sending;
    final status = resolveNativeFaceEditorStatus(
      localUnstaged: _draft.localUnstaged,
      edit: edit,
      canLeave: _autosave.canLeave(widget.pair, widget.face.id),
      controller: controller,
    );
    if (NativeFaceOptions.slotNames(widget.face).isNotEmpty) {
      _draft.config?.putIfAbsent('complications', () => <String, dynamic>{});
    }
    final profile = NativeFaceOptions.profile(widget.face);
    final photoProfile = resolveNativeFacePhotoProfile(
      widget.face,
      _draft.config,
    );
    final template = NativeFaceOptions.profile(current ?? widget.face);

    return NativeFaceEditorScaffold(
      canPop:
          !_draft.dirty ||
          !_draft.localUnstaged &&
              _autosave.canLeave(widget.pair, widget.face.id),
      onBlockedPop: () => unawaited(_leave()),
      current: current,
      face: widget.face,
      template: template,
      saveState: saveState,
      retry: retry,
      canRetry: _samePair(controller) && controller.canMutate,
      onRetry: _retry,
      preview: _preview,
      pair: widget.pair,
      epoch: widget.epoch,
      complicationCatalog: controller.collection.cachedComplicationCatalog,
      body: NativeFaceEditorBody(
        face: widget.face,
        current: current,
        profile: profile,
        resolvers: _resolvers,
        config: _draft.config,
        controller: controller,
        preview: _preview,
        pair: widget.pair,
        epoch: widget.epoch,
        enabled: enabled,
        actionable: actionable,
        dirty: _draft.dirty,
        advanced: _advanced,
        retry: retry,
        status: status,
        showPhotos: photoProfile?.requiresPhotos == true,
        canEdit: () => _canEdit(controller),
        samePair: () => _samePair(controller),
        canEditMonogram: _canEditMonogram,
        onSelectPigment: (field, token) =>
            _selectPigment(field, token, controller),
        onSelectOption: (values, field, token) =>
            _selectField(values, field, token, controller),
        onChoosePicker: (values, field) => _choose(values, field, controller),
        onChooseControl: _chooseControl,
        onChooseComplication: (section, slot) =>
            _complication(section, slot, controller),
        onEditComplicationSettings:
            (section, slot, {bool editVariants = false}) => _editParameters(
              section,
              slot,
              controller,
              editVariants: editVariants,
            ),
        onEditMonogram: _editMonogram,
        onMonogramChanged: (monogram, value) =>
            _onMonogramChanged(monogram, value, controller),
        onToggleAdvanced: () => setState(() => _advanced = !_advanced),
        onCopy: () => _copy(controller),
        onEditField: _edit,
        onEditRaw: _editRaw,
        onRetry: _retry,
        onOpenPhotos: () => openNativeFacePhotosScreen(
          context: context,
          photoProfile: photoProfile,
          face: current,
          pair: widget.pair,
          epoch: widget.epoch,
        ),
        onExport: _export,
        onDelete: () => _delete(controller),
      ),
    );
  }
}

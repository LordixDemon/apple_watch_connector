import 'dart:async';
import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_autosave_controller.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_face_transient_preview.dart';
import '../../controllers/native_monogram_sync_controller.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_complication_choices.dart';
import '../../services/native_complication_presentation.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_edit_metadata.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_options.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../services/native_watch_face_archive.dart';
import '../../services/watch_face_files.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'native_complication_picker.dart';
import 'native_face_monogram_section.dart';
import 'native_face_photos_screen.dart';
import 'native_face_presentation.dart';
import 'native_face_preview.dart';
import 'native_monogram_editor_screen.dart';
import 'widgets/native_face_complications_section.dart';
import 'widgets/native_face_customization_section.dart';
import 'widgets/native_face_dialogs.dart';
import 'widgets/native_face_editor_sections.dart';
import 'widgets/native_face_pickers.dart';
import 'widgets/native_face_preview_header.dart';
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
  late Map<String, dynamic>? _config = widget.face.configuration;
  late String? _original = widget.face.configurationJson;
  bool _dirty = false;
  bool _localUnstaged = false;
  String? _staged;
  int _draftRevision = 0;
  bool _advanced = false;
  bool _leaving = false;
  final _parameters = NativeIntentParameterIndex();
  final _variants = NativeIntentVariantIndex();
  final _editMetadata = NativeFaceEditMetadata();
  Map<String, dynamic>? _presentationCatalog;
  NativeComplicationPresentation? _presentation;

  NativeFaceAutosaveController get _autosave =>
      context.read<WatchProvider>().nativeFaceAutosave;

  String? _monogramStatus(MonogramSyncState state) => switch (state) {
    MonogramSyncState.idle => null,
    MonogramSyncState.awaitingDelivery =>
      Strings.current.nativeMonogramAwaiting,
    MonogramSyncState.delivered => Strings.current.nativeMonogramDelivered,
    MonogramSyncState.uncertain => Strings.current.nativeMonogramUncertain,
    MonogramSyncState.confirmed => Strings.current.nativeMonogramConfirmed,
    MonogramSyncState.storageError => Strings.current.nativeMonogramSaveError,
  };

  Future<void> _editMonogram() async {
    final watch = context.read<WatchProvider>();
    final baseline = watch.monogramMirror;
    if (baseline == null ||
        baseline.pair != widget.pair ||
        baseline.epoch != widget.epoch ||
        !baseline.canWrite(DateTime.now().millisecondsSinceEpoch)) {
      return;
    }
    await Navigator.of(context).push(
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

  String _draftJson() {
    final value = Map<String, dynamic>.from(_config!);
    if (value['complications'] is Map &&
        (value['complications'] as Map).isEmpty) {
      value.remove('complications');
    }
    return jsonEncode(value);
  }

  void _stage() {
    if (_config == null || _original == null) return;
    _draftRevision++;
    final expected = _staged ?? _original!;
    final normalized = Map<String, dynamic>.from(_config!);
    if (normalized['complications'] is Map &&
        (normalized['complications'] as Map).isEmpty) {
      normalized.remove('complications');
    }
    if (!NativeFaceController.structurallyEqual(
      jsonDecode(expected),
      normalized,
    )) {
      try {
        _editMetadata.markEdited(_config!);
      } on FormatException {
        _localUnstaged = true;
        return;
      }
    }
    final desired = _draftJson();
    _staged = desired;
    _localUnstaged = false;
    final autosave = _autosave;
    unawaited(() async {
      final saved = await autosave.stage(
        widget.pair,
        widget.epoch,
        widget.face.id,
        expected,
        desired,
      );
      if (!mounted || _staged != desired) return;
      if (!saved &&
          autosave.edit(widget.pair, widget.face.id)?.desired != desired) {
        setState(() {
          _staged = expected;
          _localUnstaged = true;
        });
      }
    }());
  }

  Future<void> _retry() async {
    if (_localUnstaged) {
      setState(_stage);
      return;
    }
    await _autosave.retry(widget.pair, widget.epoch, widget.face.id);
  }

  NativeIntentVariants? _variantsFor(
    String slot,
    Object? value,
    NativeFaceController controller,
  ) => _variants.bind(
    source: controller.collection,
    slot: slot,
    current: value,
    choices: () => NativeComplicationChoices.forFaceSlot(
      widget.face,
      slot,
      controller.collection,
      template: value,
    ),
  );

  NativeIntentParameters? _parametersFor(Object? value) =>
      value is Map && value['descriptor'] is Map
      ? _parameters.read(value['descriptor']['intent'])
      : null;

  String _slotTitle(String slot) =>
      NativeFaceOptions.slotTitle(slot, face: widget.face);

  bool _slotAvailable(String slot) => NativeFaceOptions.slotAvailable(
    slot,
    _config?['customization'],
    face: widget.face,
  );

  Future<void> _editParameters(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller, {
    bool editVariants = false,
  }) async {
    if (!_slotAvailable(slot)) return;
    final value = section[slot];
    final parameters = editVariants ? null : _parametersFor(value);
    final variants = editVariants ? _variantsFor(slot, value, controller) : null;
    if (value is! Map<String, dynamic> ||
        parameters == null && variants == null) {
      return;
    }
    final before = jsonEncode(value);
    final revision = _draftRevision;
    final edited = await openNativeComplicationSettings(
      context,
      slotTitle: _slotTitle(slot),
      value: value,
      parameters: parameters,
      variants: variants,
    );
    if (!mounted) return;
    if (edited == null ||
        !_canEdit(controller) ||
        !_slotAvailable(slot) ||
        revision != _draftRevision ||
        !_samePair(controller) ||
        jsonEncode(section[slot]) != before ||
        jsonEncode(edited) == before) {
      return;
    }
    setState(() {
      section[slot] = edited;
      _dirty = true;
      _stage();
    });
  }

  @override
  void initState() {
    super.initState();
    unawaited(_loadProfiles());
  }

  Future<void> _loadProfiles() async {
    try {
      await NativeFaceGallery.load();
      if (mounted) setState(() {});
    } on Exception {
      // The observed configuration and known bundle schema remain editable.
    }
  }

  Future<void> _leave() async {
    if (_leaving || !_dirty) return;
    if (!_localUnstaged &&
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
      if (discard != true || !mounted) return;
      setState(() {
        _dirty = false;
        _localUnstaged = false;
      });
      await WidgetsBinding.instance.endOfFrame;
      if (mounted) await Navigator.of(context).maybePop();
    } finally {
      _leaving = false;
    }
  }

  @override
  void dispose() {
    _preview.dispose();
    super.dispose();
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
    setState(() {
      profile!.selectOption(_config!, field, selected);
      _dirty = true;
      _stage();
    });
  }

  void _selectPigment(
    String field,
    String selected,
    NativeFaceController controller,
  ) {
    _preview.clear();
    final profile = NativeFaceOptions.profile(widget.face);
    if (!mounted ||
        !_canEdit(controller) ||
        !_samePair(controller) ||
        profile?.pigmentSection(field)?.accepts(selected) != true ||
        NativeFaceControl.read(_config!, ['customization', field]) ==
            selected) {
      return;
    }
    setState(() {
      profile!.selectPigment(_config!, field, selected);
      _dirty = true;
      _stage();
    });
  }

  Future<void> _choose(
    Map<String, dynamic> values,
    String field,
    NativeFaceController controller,
  ) async {
    final revision = _draftRevision;
    final choices = NativeFaceOptions.choices(
      widget.face,
      field,
      controller.collection,
    );
    final currentVal = values[field]?.toString() ?? '';
    final selected = choices.length > 16
        ? await pushNativeFaceValuePicker(
            context,
            title: NativeFaceOptions.fieldTitle(field, face: widget.face),
            selected: currentVal,
            values: choices,
            label: (value) =>
                NativeFaceOptions.valueTitle(field, value, face: widget.face),
            preview: switch (NativeFaceOptions.profile(widget.face)) {
              final template? => (value) =>
                  NativeFacePreview.option(template, _config, field, value),
              _ => null,
            },
          )
        : await showNativeFaceActionSheet(
            context,
            title: NativeFaceOptions.fieldTitle(field, face: widget.face),
            selected: currentVal,
            values: choices,
            markSelected: true,
            label: (value) =>
                NativeFaceOptions.valueTitle(field, value, face: widget.face),
          );
    if (selected != null &&
        selected != values[field] &&
        mounted &&
        _canEdit(controller) &&
        revision == _draftRevision &&
        _samePair(controller)) {
      setState(() {
        final profile = NativeFaceOptions.profile(widget.face);
        if (profile?.options[field]?.contains(selected) == true) {
          profile!.selectOption(_config!, field, selected);
        } else {
          values[field] = selected;
        }
        _dirty = true;
        _stage();
      });
    }
  }

  Future<void> _chooseControl(NativeFaceControl control) async {
    final configuration = _config;
    if (configuration == null) return;
    final group = control.group(configuration);
    if (group == null) return;
    final revision = _draftRevision;
    final selected = await pushNativeFaceValuePicker(
      context,
      title: control.title(Strings.current.localeName),
      selected: control.value(configuration) ?? '',
      values: List.unmodifiable(group.labels.keys),
      label: (value) => group.title(value, Strings.current.localeName),
    );
    if (!mounted || selected == null) return;
    final controller = context.read<WatchProvider>().nativeFaces;
    if (!_canEdit(controller) || revision != _draftRevision) return;
    setState(() {
      if (control.select(configuration, selected)) {
        _dirty = true;
        _stage();
      }
    });
  }

  Future<void> _copy(NativeFaceController controller) async {
    if (!await controller.duplicate(widget.face.id) || !mounted) return;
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
    final revision = _draftRevision;
    final result = await showEditFaceFieldDialog(
      context,
      fieldKey: key,
      currentValue: section[key],
    );
    if (result.accepted &&
        mounted &&
        revision == _draftRevision &&
        _canEdit(context.read<WatchProvider>().nativeFaces)) {
      setState(() {
        section[key] = result.value;
        _dirty = true;
        _stage();
      });
    }
  }

  bool _isFixedBuiltInSlot(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller,
  ) {
    if (!NativeFaceOptions.isInternalOnlySlot(slot, face: widget.face)) {
      return false;
    }
    final template =
        section[slot] ??
        (widget.face.configuration?['complications'] as Map?)?[slot];
    return NativeComplicationChoices.pickerItemsForFaceSlot(
      widget.face,
      slot,
      controller.collection,
      template: template,
      titleForObserved: (value) => _complicationTitle(
        value,
        controller.collection.complicationCatalog,
        slot: slot,
      ),
      locale: Strings.current.localeName,
    ).isEmpty;
  }

  Future<void> _complication(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller,
  ) async {
    if (!_slotAvailable(slot) || _isFixedBuiltInSlot(section, slot, controller)) {
      return;
    }
    final revision = _draftRevision;
    final catalog = controller.collection.complicationCatalog;
    final locale = Strings.of(context).localeName;
    final template =
        section[slot] ??
        (widget.face.configuration?['complications'] as Map?)?[slot];
    final items = NativeComplicationChoices.pickerItemsForFaceSlot(
      widget.face,
      slot,
      controller.collection,
      template: template,
      titleForObserved: (value) =>
          _complicationTitle(value, catalog, slot: slot),
      locale: locale,
    );
    final selected = await pushNativeComplicationPicker(
      context,
      title: _slotTitle(slot),
      items: items,
      currentValue: section[slot],
      presentation: _names(catalog),
    );
    if (selected != null &&
        mounted &&
        _canEdit(controller) &&
        _slotAvailable(slot) &&
        revision == _draftRevision &&
        _samePair(controller)) {
      final current = section.containsKey(slot)
          ? jsonEncode(section[slot])
          : '';
      if (selected == current) return;
      setState(() {
        if (selected.isEmpty) {
          section.remove(slot);
        } else {
          section[slot] = jsonDecode(selected);
        }
        _dirty = true;
        _stage();
      });
    }
  }

  String _complicationTitle(
    Object? value,
    Map<String, dynamic> catalog, {
    String? slot,
  }) => _names(catalog).title(value, faceId: widget.face.id, slot: slot);

  NativeComplicationPresentation _names(Map<String, dynamic> catalog) {
    if (!identical(catalog, _presentationCatalog)) {
      _presentationCatalog = catalog;
      _presentation = NativeComplicationPresentation(catalog);
    }
    return _presentation!;
  }

  Future<void> _delete(NativeFaceController controller) async {
    final accepted = await showDeleteFaceDialog(context);
    if (accepted == true &&
        mounted &&
        _samePair(controller) &&
        await controller.remove(widget.face.id) &&
        mounted) {
      Navigator.pop(context);
    }
  }

  Future<void> _export() async {
    try {
      final controller = context.read<WatchProvider>().nativeFaces;
      final archive = _samePair(controller)
          ? await controller.export(widget.face.id)
          : null;
      if (archive == null) {
        throw FormatException(
          Strings.current.nativeFaceResourceExportUnavailable,
        );
      }
      final saved = await WatchFaceFiles().save(
        archive,
        '${widget.face.id}.watchface',
      );
      if (saved && mounted) {
        await showFaceSavedDialog(context);
      }
    } catch (error) {
      if (mounted) await showFaceFileError(context, error);
    }
  }

  Future<void> _editRaw() async {
    final baseConfig = _config ?? widget.face.configuration;
    if (baseConfig == null) return;
    final revision = _draftRevision;
    final updated = await showNativeFaceRawEditor(
      context,
      baseConfig: baseConfig,
    );
    if (updated != null &&
        mounted &&
        revision == _draftRevision &&
        _canEdit(context.read<WatchProvider>().nativeFaces)) {
      setState(() {
        _config = updated;
        _dirty = true;
        _stage();
      });
    }
  }

  void _syncDraftFromAutosave(
    NativeWatchFace? current,
    NativeFaceEdit? edit,
  ) {
    if (edit != null && !_localUnstaged) {
      // Status publications share the immutable draft string. Decode only when
      // the draft changed, not on every queue/receipt notification.
      if (_config == null || _staged != edit.desired) {
        _config = jsonDecode(edit.desired) as Map<String, dynamic>;
        _draftRevision++;
      }
      _original = edit.original;
      _staged = edit.desired;
      _dirty = true;
    } else if (edit == null && !_localUnstaged && _staged != null) {
      _dirty = false;
      _staged = null;
    }
    if (!_dirty &&
        current?.configurationJson != null &&
        current!.configurationJson != _original) {
      _config = current.configuration;
      _original = current.configurationJson;
      _draftRevision++;
    }
  }

  String _resolveStatus(
    NativeFaceController controller,
    NativeFaceEdit? edit,
  ) {
    final saveState = edit?.state;
    if (_localUnstaged) return Strings.current.nativeFaceDraft;
    if (edit != null &&
        !_autosave.canLeave(widget.pair, widget.face.id) &&
        saveState != NativeFaceSaveState.storageFailure) {
      return Strings.current.nativeFaceSaving;
    }
    return switch (saveState) {
      NativeFaceSaveState.pending => Strings.current.nativeFaceEditPending,
      NativeFaceSaveState.sending => Strings.current.nativeFaceWaiting,
      NativeFaceSaveState.storageFailure =>
        Strings.current.nativeFaceSaveFailed,
      NativeFaceSaveState.uncertain => Strings.current.nativeFaceEditUncertain,
      NativeFaceSaveState.conflict => Strings.current.nativeFaceConflict,
      NativeFaceSaveState.failed => Strings.current.nativeFaceRejected,
      null => nativeFaceStatus(
        controller.result,
        refresh: controller.lastOperationWasRefresh,
      ),
    };
  }

  List<NativeComplicationSlotItem> _buildComplicationItems(
    Map<String, dynamic> complications,
    Set<String> slots,
    Set<String> unavailable,
    Map<String, dynamic> catalog,
    NativeFaceController controller,
    bool enabled,
  ) {
    return [
      for (final slot in slots)
        () {
          final fixedBuiltIn = _isFixedBuiltInSlot(
            complications,
            slot,
            controller,
          );
          final available = !unavailable.contains(slot);
          final parameters = _parametersFor(complications[slot]);
          final variants = _variantsFor(slot, complications[slot], controller);
          return NativeComplicationSlotItem(
            title: _slotTitle(slot),
            fixedBuiltIn: fixedBuiltIn,
            available: available,
            trailingText: complications.containsKey(slot)
                ? _complicationTitle(complications[slot], catalog, slot: slot)
                : (fixedBuiltIn
                      ? Strings.current.nativeFaceBuiltInSlot
                      : Strings.current.nativeFaceNoComplication),
            onTapSlot: enabled && available && !fixedBuiltIn
                ? () => _complication(complications, slot, controller)
                : null,
            parameters: parameters,
            parametersEnabled: available,
            onTapParameters: enabled && available
                ? () => _editParameters(complications, slot, controller)
                : null,
            variants: variants,
            variantsEnabled: enabled && available,
            onTapVariants: enabled && available
                ? () => _editParameters(
                    complications,
                    slot,
                    controller,
                    editVariants: true,
                  )
                : null,
          );
        }(),
    ];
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
      listenable: Listenable.merge([controller, autosave]),
      builder: (context, _) => _buildEditor(context, controller),
    );
  }

  Widget _buildEditor(BuildContext context, NativeFaceController controller) {
    final current = controller.collection.face(widget.face.id);
    final edit = _autosave.edit(widget.pair, widget.face.id);
    _syncDraftFromAutosave(current, edit);
    final enabled = _canEdit(controller);
    _preview.bind(_config, (
      controller.collection.pair,
      controller.collection.epoch,
      widget.face.id,
    ), enabled: enabled && _samePair(controller));
    final actionable = enabled && controller.canMutate && !_dirty;
    final saveState = edit?.state;
    final retry =
        _localUnstaged ||
        saveState != null &&
            saveState != NativeFaceSaveState.pending &&
            saveState != NativeFaceSaveState.sending;
    final status = _resolveStatus(controller, edit);
    if (NativeFaceOptions.slotNames(widget.face).isNotEmpty) {
      _config?.putIfAbsent('complications', () => <String, dynamic>{});
    }
    final customization = _config?['customization'];
    final complications = _config?['complications'];
    final catalog = controller.collection.complicationCatalog;
    final originalComplications = widget.face.configuration?['complications'];
    final profile = NativeFaceOptions.profile(widget.face);
    final layout = profile?.complicationLayout;
    final unavailable = layout?.unavailable(customization) ?? const <String>{};
    final slots = <String>{
      ...NativeFaceOptions.slotNames(widget.face),
      if (originalComplications is Map<String, dynamic>)
        ...originalComplications.keys,
      if (complications is Map<String, dynamic>) ...complications.keys,
    }..removeAll(layout?.excluded ?? const <String>{});
    final index = controller.collection.ordered.indexOf(widget.face.id);
    Future<bool> move(int offset) {
      final order = [...controller.collection.ordered];
      final target = index + offset;
      if (index < 0 ||
          index >= order.length ||
          target < 0 ||
          target >= order.length) {
        return Future.value(false);
      }
      final id = order.removeAt(index);
      order.insert(target, id);
      return controller.reorder(order);
    }

    final photoProfile = NativeFaceGallery.profile(
      widget.face.bundle.isEmpty
          ? NativeWatchFaceArchive.familyIdentity(_config ?? {})
          : 'bundle:${widget.face.bundle}',
    );
    final hasPhotosAction =
        photoProfile != null && photoProfile.requiresPhotos;

    final template = NativeFaceOptions.profile(current ?? widget.face);
    final compactViewport = MediaQuery.sizeOf(context).height < 640;
    final stickyPreviewWidth = compactViewport ? 92.0 : 120.0;
    final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(context);

    final page = CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(
        title: nativeFaceTitle(current ?? widget.face),
        trailing: saveState == NativeFaceSaveState.sending
            ? const CupertinoActivityIndicator()
            : retry
            ? CupertinoButton(
                padding: EdgeInsets.zero,
                minimumSize: const Size(44, 44),
                onPressed: _samePair(controller) && controller.canMutate
                    ? _retry
                    : null,
                child: Text(Strings.of(context).nativeFaceRetry),
              )
            : null,
      ),
      child: Column(
        children: [
          SizedBox(height: MediaQuery.paddingOf(context).top + 54),
          if (template != null) ...[
            ListenableBuilder(
              listenable: context.read<WatchProvider>().monogramSync,
              builder: (context, _) {
                final watch = context.read<WatchProvider>();
                final owned =
                    watch.monogramMirror?.pair == widget.pair &&
                    watch.monogramMirror?.epoch == widget.epoch;
                return NativeFacePreviewHeader(
                  template: template,
                  preview: _preview,
                  previewWidth: stickyPreviewWidth,
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 10),
                  showDescription: false,
                  monogramText: owned ? watch.monogramSync.text : null,
                  complicationCatalog: catalog,
                );
              },
            ),
            Container(height: 0.5, color: IosColors.separator),
          ],
          Expanded(
            child: ListView(
              padding: EdgeInsets.only(top: 6, bottom: bottomClearance),
              children: [
                if (_config == null)
              Padding(
                padding: const EdgeInsets.all(16),
                child: Text(Strings.current.nativeFaceConfigurationUnavailable),
              ),
            if (customization is Map<String, dynamic>) ...[
              for (final field in profile?.editableFields ?? customization.keys)
                if (NativeFaceOptions.choices(
                      widget.face,
                      field,
                      controller.collection,
                    ).length >
                    1)
                  () {
                    final selectedValue = customization[field]?.toString() ?? '';
                    final rawPigment = profile?.pigmentSection(field);
                    final pigmentSection =
                        rawPigment != null && rawPigment.accepts(selectedValue)
                        ? rawPigment
                        : null;
                    return NativeFaceFieldSection(
                      field: field,
                      title: NativeFaceOptions.fieldTitle(
                        field,
                        face: widget.face,
                      ),
                      selectedToken: selectedValue,
                      selectedLabel: NativeFaceOptions.valueTitle(
                        field,
                        customization[field],
                        face: widget.face,
                      ),
                      valueLabel: (token) => NativeFaceOptions.valueTitle(
                        field,
                        token,
                        face: widget.face,
                      ),
                      pigmentSection: pigmentSection,
                      editSection: profile?.editSection(field),
                      pigmentFavorites: context
                          .read<WatchProvider>()
                          .pigmentFavorites,
                      canCommitPigment: () => _canEdit(controller),
                      onSelectPigment: enabled
                          ? (token) => _selectPigment(field, token, controller)
                          : null,
                      onPreviewPigment: pigmentSection == null
                          ? null
                          : (token) {
                              if (_canEdit(controller) &&
                                  _samePair(controller) &&
                                  pigmentSection.accepts(token)) {
                                _preview.show(field, token);
                              }
                            },
                      onSelectOption: enabled
                          ? (token) => _selectField(
                              customization,
                              field,
                              token,
                              controller,
                            )
                          : null,
                      onChoosePicker: enabled
                          ? () => _choose(customization, field, controller)
                          : null,
                    );
                  }(),
              if (profile != null)
                () {
                  final visibleControls = [
                    for (final control in profile.controls)
                      if (control.group(_config!)?.labels.length != null &&
                          control.group(_config!)!.labels.length > 1)
                        control,
                  ];
                  if (visibleControls.isEmpty) return const SizedBox.shrink();
                  return IosListSection(
                    header: Strings.of(context).nativeFaceCustomization,
                    footer: _dirty
                        ? status
                        : Strings.of(context).nativeFaceEditHint,
                    children: [
                      for (final control in visibleControls)
                        IosListTile(
                          title: control.title(Strings.of(context).localeName),
                          trailingText: control
                              .group(_config!)!
                              .title(
                                control.value(_config!) ?? '',
                                Strings.of(context).localeName,
                              ),
                          onTap: enabled ? () => _chooseControl(control) : null,
                        ),
                    ],
                  );
                }(),
            ],
            if (complications is Map<String, dynamic>)
              NativeFaceComplicationsSection(
                footer: _names(catalog).catalogNotice(
                  controller.collection.complicationCatalogComplete,
                  controller.collection.faces.map((face) => face.configuration),
                ),
                items: _buildComplicationItems(
                  complications,
                  slots,
                  unavailable,
                  catalog,
                  controller,
                  enabled,
                ),
              ),
            if (_config != null && layout?.monogram != null)
              ListenableBuilder(
                listenable: context.read<WatchProvider>().monogramSync,
                builder: (context, _) {
                  final monogram = layout!.monogram!;
                  final config = _config!;
                  final watch = context.read<WatchProvider>();
                  final owned =
                      watch.monogramMirror?.pair == widget.pair &&
                      watch.monogramMirror?.epoch == widget.epoch;
                  return NativeFaceMonogramSection(
                    monogram: monogram,
                    configuration: config,
                    text: owned ? watch.monogramSync.text : null,
                    status: owned
                        ? _monogramStatus(watch.monogramSync.state)
                        : Strings.current.nativeMonogramUnavailable,
                    hasTextEditor: true,
                    onEdit: _canEditMonogram(watch) ? _editMonogram : null,
                    onChanged: enabled
                        ? (value) {
                            if (!_canEdit(controller)) return;
                            setState(() {
                              if (monogram.select(config, value)) {
                                _dirty = true;
                                _stage();
                              }
                            });
                          }
                        : null,
                  );
                },
              ),
            IosListSection(
              footer: status,
              children: [_buildSetActiveTile(controller)],
            ),
            if (_config != null)
              NativeFaceEditorAdvancedSection(
                expanded: _advanced,
                onToggleExpanded: () => setState(() => _advanced = !_advanced),
                enabled: enabled,
                actionable: actionable,
                canCopy: current?.canCopyConfiguration == true,
                onCopy: () => _copy(controller),
                canMoveEarlier: index > 0,
                onMoveEarlier: () => move(-1),
                canMoveLater:
                    index >= 0 &&
                    index < controller.collection.ordered.length - 1,
                onMoveLater: () => move(1),
                customization: customization is Map<String, dynamic>
                    ? customization
                    : null,
                onEditField: (key) =>
                    _edit(customization as Map<String, dynamic>, key),
                onEditRaw: _editRaw,
                showRetry: retry,
                canRetry: _samePair(controller) && controller.canMutate,
                busy: controller.busy,
                onRetry: _retry,
              ),
            NativeFaceEditorActionsSection(
              showPhotos: hasPhotosAction,
              archiveActionable:
                  actionable && current?.archiveAvailable == true,
              onOpenPhotos: () {
                final profile = photoProfile;
                final face = current;
                if (profile == null || face == null) return;
                Navigator.of(context).push(
                  CupertinoPageRoute(
                    builder: (_) => NativeFacePhotosScreen(
                      template: profile,
                      face: face,
                      pair: widget.pair,
                      epoch: widget.epoch,
                    ),
                  ),
                );
              },
              onExport: _export,
              canDelete:
                  actionable && controller.collection.ordered.length > 1,
              onDelete: () => _delete(controller),
            ),
              ],
            ),
          ),
        ],
      ),
    );
    return PopScope(
      canPop:
          !_dirty ||
          !_localUnstaged && _autosave.canLeave(widget.pair, widget.face.id),
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) unawaited(_leave());
      },
      child: page,
    );
  }

  Widget _buildSetActiveTile(NativeFaceController controller) {
    final isSelected = controller.activeSelectedId == widget.face.id;
    final canSetActive =
        _samePair(controller) && controller.canSelect && !isSelected;
    return IosListTile(
      title: Strings.current.nativeFaceSetActive,
      showChevron: false,
      isAccentAction: canSetActive,
      enabled: canSetActive,
      trailingText: isSelected ? Strings.current.selectedOnWatch : null,
      onTap: canSetActive ? () => controller.select(widget.face.id) : null,
    );
  }
}

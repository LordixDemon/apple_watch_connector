import 'dart:convert';
import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_face_transient_preview.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_complication_choices.dart';
import '../../services/native_complication_presentation.dart';
import '../../services/native_complication_visuals.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_edit_metadata.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_monogram.dart';
import '../../services/native_face_options.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'native_complication_picker.dart';
import 'native_face_creation_sections.dart';
import 'native_face_editor_screen.dart';
import 'native_face_presentation.dart';
import 'native_face_preview.dart';
import 'widgets/native_face_pickers.dart';

/// A native configuration draft, never a locally invented installed Watch face.
class NativeFaceCreationScreen extends StatefulWidget {
  final NativeFaceTemplate template;
  final String? pair, epoch;
  final bool returnAfterAdd;

  const NativeFaceCreationScreen({
    super.key,
    required this.template,
    this.pair,
    this.epoch,
    this.returnAfterAdd = false,
  });

  @override
  State<NativeFaceCreationScreen> createState() =>
      _NativeFaceCreationScreenState();
}

class _NativeFaceCreationScreenState extends State<NativeFaceCreationScreen> {
  final _preview = NativeFaceTransientPreview();
  final _parameters = NativeIntentParameterIndex();
  final _variants = NativeIntentVariantIndex();
  bool _variantsGalleryLoaded = false;
  final _editMetadata = NativeFaceEditMetadata();
  late final Map<String, dynamic> _configuration = jsonDecode(
    widget.template.configurationJson,
  );
  late String? _pair = widget.pair, _epoch = widget.epoch;
  bool _adding = false, _unresolved = false;
  bool _resultIsRefresh = false;
  NativeFaceResult _result = NativeFaceResult.idle;
  NativeFaceCollection? _fixedSlotCollection;
  bool _fixedSlotVisualsLoaded = false;
  final Map<String, ({Object? template, bool fixed})> _fixedSlotCache = {};
  NativeFaceCollection? _noticeCollection;
  String? _noticeLocale;
  String? _cachedNotice;

  @override
  void dispose() {
    _preview.dispose();
    super.dispose();
  }

  NativeIntentVariants? _variantsFor(
    String slot,
    Object? value,
    NativeFaceController controller,
  ) {
    if (!_sameTarget(controller)) return null;
    final galleryLoaded = NativeFaceGallery.isLoaded;
    if (galleryLoaded != _variantsGalleryLoaded) {
      _variants.clear();
      _variantsGalleryLoaded = galleryLoaded;
    }
    return _variants.bind(
      source: controller.collection,
      slot: slot,
      current: value,
      choices: () => NativeComplicationChoices.forTemplateSlot(
        widget.template,
        slot,
        controller.collection,
        template: value,
        copyValues: false,
      ),
    );
  }

  NativeIntentParameters? _parametersFor(Object? value) =>
      value is Map && value['descriptor'] is Map
      ? _parameters.read(value['descriptor']['intent'])
      : null;

  String _slotTitle(String slot) =>
      NativeFaceOptions.slotTitle(slot, template: widget.template);

  bool _slotAvailable(String slot) => NativeFaceOptions.slotAvailable(
    slot,
    _configuration['customization'],
    template: widget.template,
  );

  Future<void> _editParameters(
    String slot,
    NativeFaceController controller, {
    bool editVariants = false,
  }) async {
    if (!_slotAvailable(slot)) return;
    final section = _configuration['complications'];
    final value = section is Map ? section[slot] : null;
    final parameters = editVariants ? null : _parametersFor(value);
    final variants = editVariants
        ? _variantsFor(slot, value, controller)
        : null;
    if (value is! Map<String, dynamic> ||
        parameters == null && variants == null) {
      return;
    }
    final before = jsonEncode(value);
    final pair = controller.collection.pair,
        epoch = controller.collection.epoch;
    final edited = await openNativeComplicationSettings(
      context,
      slotTitle: _slotTitle(slot),
      value: value,
      parameters: parameters,
      variants: variants,
    );
    if (!mounted) return;
    if (edited == null ||
        _adding ||
        !_slotAvailable(slot) ||
        !_sameTarget(controller) ||
        pair != controller.collection.pair ||
        epoch != controller.collection.epoch ||
        jsonEncode(section[slot]) != before ||
        jsonEncode(edited) == before) {
      return;
    }
    setState(() {
      section[slot] = edited;
      _editMetadata.markEdited(_configuration);
    });
  }

  bool _sameTarget(NativeFaceController controller) =>
      _pair != null &&
      _epoch != null &&
      controller.collection.pair == _pair &&
      controller.collection.epoch == _epoch;

  Future<String?> _pick(
    String title,
    List<String> values,
    String? selected,
    String Function(String) label, {
    Widget? Function(String)? preview,
  }) => pushNativeFaceValuePicker(
    context,
    title: title,
    selected: selected ?? '',
    values: values,
    label: label,
    preview: preview,
  );

  String _fieldTitle(String field) =>
      widget.template.fieldTitle(field, Strings.current.localeName) ??
      NativeFaceOptions.fieldTitle(field);

  String _valueTitle(String field, String value) =>
      widget.template.valueTitle(field, value, Strings.current.localeName) ??
      NativeFaceOptions.valueTitle(field, value);

  Future<void> _chooseField(String field) async {
    final value = NativeFaceControl.read(_configuration, [
      'customization',
      field,
    ]);
    final selected = await _pick(
      _fieldTitle(field),
      widget.template.options[field]!,
      value?.toString(),
      (token) => _valueTitle(field, token),
      preview: (token) => NativeFacePreview.option(
        widget.template,
        _configuration,
        field,
        token,
      ),
    );
    if (!mounted || _adding || selected == null) return;
    _selectField(field, selected);
  }

  void _selectField(String field, String selected) {
    if (!mounted ||
        _adding ||
        widget.template.options[field]?.contains(selected) != true ||
        NativeFaceControl.read(_configuration, ['customization', field]) ==
            selected) {
      return;
    }
    setState(() {
      widget.template.selectOption(_configuration, field, selected);
      _editMetadata.markEdited(_configuration);
    });
  }

  void _selectPigment(String field, String selected) {
    _preview.clear();
    if (!mounted ||
        _adding ||
        widget.template.pigmentSection(field)?.accepts(selected) != true ||
        NativeFaceControl.read(_configuration, ['customization', field]) ==
            selected) {
      return;
    }
    setState(() {
      widget.template.selectPigment(_configuration, field, selected);
      _editMetadata.markEdited(_configuration);
    });
  }

  Future<void> _chooseControl(NativeFaceControl control) async {
    final group = control.group(_configuration);
    if (group == null) return;
    final selected = await _pick(
      control.title(Strings.current.localeName),
      List.unmodifiable(group.labels.keys),
      control.value(_configuration),
      (token) => group.title(token, Strings.current.localeName),
    );
    if (!mounted || _adding || selected == null) return;
    setState(() {
      if (control.select(_configuration, selected)) {
        _editMetadata.markEdited(_configuration);
      }
    });
  }

  String _complicationTitle(Object? value, Map<String, dynamic> catalog) =>
      _names(catalog).title(value);

  NativeComplicationPresentation _names(Map<String, dynamic> catalog) =>
      NativeComplicationPresentation.forCatalog(catalog);

  String? _catalogNotice(NativeFaceCollection collection) {
    final locale = Strings.current.localeName;
    if (identical(collection, _noticeCollection) && locale == _noticeLocale) {
      return _cachedNotice;
    }
    _noticeCollection = collection;
    _noticeLocale = locale;
    _cachedNotice = _names(collection.cachedComplicationCatalog).catalogNotice(
      collection.complicationCatalogComplete,
      collection.faces.map((f) => f.cachedConfiguration),
    );
    return _cachedNotice;
  }

  bool _isFixedBuiltInSlot(String slot, NativeFaceController controller) {
    if (!NativeFaceOptions.isInternalOnlySlot(
      slot,
      template: widget.template,
    )) {
      return false;
    }
    final collection = _sameTarget(controller)
        ? controller.collection
        : const NativeFaceCollection();
    final visualsLoaded = NativeComplicationVisuals.isLoaded;
    if (!identical(collection, _fixedSlotCollection) ||
        visualsLoaded != _fixedSlotVisualsLoaded) {
      _fixedSlotCollection = collection;
      _fixedSlotVisualsLoaded = visualsLoaded;
      _fixedSlotCache.clear();
    }
    final current = (_configuration['complications'] as Map?)?[slot];
    final cached = _fixedSlotCache[slot];
    if (cached != null && identical(cached.template, current)) {
      return cached.fixed;
    }
    final fixed = !NativeComplicationChoices.hasAnyChoiceForTemplateSlot(
      widget.template,
      slot,
      collection,
      template: current,
    );
    _fixedSlotCache[slot] = (template: current, fixed: fixed);
    return fixed;
  }

  Future<void> _chooseComplication(
    String slot,
    NativeFaceController controller,
  ) async {
    if (!_slotAvailable(slot) || _isFixedBuiltInSlot(slot, controller)) return;
    final current = (_configuration['complications'] as Map?)?[slot];
    final locale = Strings.of(context).localeName;
    final catalog = _sameTarget(controller)
        ? controller.collection.cachedComplicationCatalog
        : const <String, dynamic>{};
    final items = NativeComplicationChoices.pickerItemsForTemplateSlot(
      widget.template,
      slot,
      _sameTarget(controller)
          ? controller.collection
          : const NativeFaceCollection(),
      template: current,
      locale: locale,
    );
    final pair = controller.collection.pair,
        epoch = controller.collection.epoch;
    final selected = await pushNativeComplicationPicker(
      context,
      title: _slotTitle(slot),
      items: items,
      currentValue: current,
      presentation: _names(catalog),
    );
    if (!mounted) return;
    if (_adding ||
        !_slotAvailable(slot) ||
        selected == null ||
        pair != controller.collection.pair ||
        epoch != controller.collection.epoch) {
      return;
    }
    if (selected == (current == null ? '' : jsonEncode(current))) return;
    setState(() {
      final section =
          _configuration.putIfAbsent('complications', () => <String, dynamic>{})
              as Map<String, dynamic>;
      if (selected.isEmpty) {
        section.remove(slot);
        if (section.isEmpty) _configuration.remove('complications');
      } else {
        section[slot] = jsonDecode(selected);
      }
      _editMetadata.markEdited(_configuration);
    });
  }

  Future<void> _add(NativeFaceController controller) async {
    if (_adding ||
        _unresolved ||
        !controller.canMutate ||
        !_sameTarget(controller)) {
      return;
    }
    try {
      final package = widget.template.package(
        configuration: NativeFaceEditMetadata.forGalleryAddition(
          _configuration,
        ),
      );
      setState(() {
        _adding = true;
        _result = NativeFaceResult.waiting;
        _resultIsRefresh = false;
      });
      final applied = await controller.import(package);
      if (!mounted) return;
      setState(() {
        _adding = false;
        _result = controller.result;
        // A stale-baseline read can fail before ADD was submitted. Its UNKNOWN
        // result cannot imply an uncertain mutation or lock a recoverable draft.
        _resultIsRefresh = !applied && controller.lastOperationWasRefresh;
        _unresolved =
            !_resultIsRefresh &&
            (_result == NativeFaceResult.unknown ||
                _result == NativeFaceResult.connectionChanged);
      });
      if (!applied || !_sameTarget(controller)) return;
      if (widget.returnAfterAdd) {
        Navigator.of(context).pop(true);
        return;
      }
      final collection = controller.collection;
      final face = collection.face(collection.selected ?? '');
      if (face == null) return;
      final navigator = Navigator.of(context);
      await navigator.pushReplacement(
        CupertinoPageRoute(
          builder: (_) => NativeFaceEditorScreen(
            face: face,
            pair: collection.pair!,
            epoch: collection.epoch!,
          ),
        ),
      );
      if (!mounted) return;
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _adding = false;
        _result = NativeFaceResult.rejected;
      });
      await showFaceFileError(context, error);
    }
  }

  void _onMonogramChanged(NativeFaceMonogram monogram, bool value) {
    if (_adding) return;
    setState(() {
      if (monogram.select(_configuration, value)) {
        _editMetadata.markEdited(_configuration);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final controller = context.select<WatchProvider, NativeFaceController>(
      (provider) => provider.nativeFaces,
    );
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        // A draft opened offline binds once, when the first usable Watch appears.
        // An already-bound draft never follows a different Watch or reconnection.
        if (_pair == null &&
            _epoch == null &&
            controller.collection.connected &&
            controller.collection.pair != null &&
            controller.collection.epoch != null) {
          _pair = controller.collection.pair;
          _epoch = controller.collection.epoch;
        }
        final canAdd =
            controller.canMutate &&
            _sameTarget(controller) &&
            !_adding &&
            !_unresolved;
        final catalog = controller.collection.cachedComplicationCatalog;
        _preview.bind(_configuration, (
          controller.collection.pair,
          controller.collection.epoch,
        ), enabled: !_adding);
        final slots = NativeFaceOptions.templateSlots(widget.template);
        final unavailable =
            widget.template.complicationLayout?.unavailable(
              _configuration['customization'],
            ) ??
            const <String>{};
        final status = nativeFaceStatus(
          _resultIsRefresh ? controller.result : _result,
          refresh: _resultIsRefresh,
        );
        final locale = Strings.of(context).localeName;
        final faceTitle = widget.template.title(locale);
        final description = widget.template.description(locale);
        final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(
          context,
        );
        return CupertinoPageScaffold(
          backgroundColor: IosColors.systemBackground,
          navigationBar: iosNavigationBar(title: faceTitle),
          child: Column(
            children: [
              SizedBox(height: MediaQuery.paddingOf(context).top + 54),
              NativeFaceCreationHeader(
                template: widget.template,
                preview: _preview,
                faceTitle: faceTitle,
                canAdd: canAdd,
                adding: _adding,
                status: status,
                catalog: catalog,
                onAdd: () => _add(controller),
              ),
              Expanded(
                child: NativeFaceCreationBody(
                  template: widget.template,
                  configuration: _configuration,
                  preview: _preview,
                  description: description,
                  adding: _adding,
                  unresolved: _unresolved,
                  sameTarget: _sameTarget(controller),
                  bottomClearance: bottomClearance,
                  slots: slots,
                  complicationsFooter: _catalogNotice(controller.collection),
                  complicationItemsBuilder: () =>
                      buildNativeCreationComplicationItems(
                        template: widget.template,
                        configuration: _configuration,
                        slots: slots,
                        unavailable: unavailable,
                        catalog: catalog,
                        controller: controller,
                        adding: _adding,
                        isFixedBuiltInSlot: _isFixedBuiltInSlot,
                        complicationTitle: _complicationTitle,
                        parametersFor: _parametersFor,
                        variantsFor: _variantsFor,
                        onChooseComplication: (slot) =>
                            _chooseComplication(slot, controller),
                        onEditParameters: (slot, {bool editVariants = false}) =>
                            _editParameters(
                              slot,
                              controller,
                              editVariants: editVariants,
                            ),
                      ),
                  fieldTitle: _fieldTitle,
                  valueTitle: _valueTitle,
                  onSelectPigment: _selectPigment,
                  onSelectField: _selectField,
                  onChooseField: _chooseField,
                  onChooseControl: _chooseControl,
                  onMonogramChanged: _onMonogramChanged,
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}

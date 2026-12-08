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
import '../../services/native_face_controls.dart';
import '../../services/native_face_edit_metadata.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_options.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import '../../widgets/watch_face_border_frame.dart';
import 'native_complication_picker.dart';
import 'native_face_editor_screen.dart';
import 'native_face_monogram_section.dart';
import 'native_face_presentation.dart';
import 'native_face_preview.dart';
import 'widgets/native_face_complications_section.dart';
import 'widgets/native_face_customization_section.dart';
import 'widgets/native_face_pickers.dart';

/// A native configuration draft, never a locally invented installed Watch face.
class NativeFaceCreationScreen extends StatefulWidget {
  final NativeFaceTemplate template;
  final String? pair, epoch;

  const NativeFaceCreationScreen({
    super.key,
    required this.template,
    this.pair,
    this.epoch,
  });

  @override
  State<NativeFaceCreationScreen> createState() =>
      _NativeFaceCreationScreenState();
}

class _NativeFaceCreationScreenState extends State<NativeFaceCreationScreen> {
  final _preview = NativeFaceTransientPreview();
  final _parameters = NativeIntentParameterIndex();
  final _variants = NativeIntentVariantIndex();
  final _editMetadata = NativeFaceEditMetadata();
  late final Map<String, dynamic> _configuration = jsonDecode(
    widget.template.configurationJson,
  );
  late String? _pair = widget.pair, _epoch = widget.epoch;
  bool _adding = false, _unresolved = false;
  bool _resultIsRefresh = false;
  NativeFaceResult _result = NativeFaceResult.idle;
  Map<String, dynamic>? _presentationCatalog;
  NativeComplicationPresentation? _presentation;

  @override
  void dispose() {
    _preview.dispose();
    super.dispose();
  }

  NativeIntentVariants? _variantsFor(
    String slot,
    Object? value,
    NativeFaceController controller,
  ) => _sameTarget(controller)
      ? _variants.bind(
          source: controller.collection,
          slot: slot,
          current: value,
          choices: () => NativeComplicationChoices.forTemplateSlot(
            widget.template,
            slot,
            controller.collection,
            template: value,
          ),
        )
      : null;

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
    final variants = editVariants ? _variantsFor(slot, value, controller) : null;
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

  NativeComplicationPresentation _names(Map<String, dynamic> catalog) {
    if (!identical(catalog, _presentationCatalog)) {
      _presentationCatalog = catalog;
      _presentation = NativeComplicationPresentation(catalog);
    }
    return _presentation!;
  }

  bool _isFixedBuiltInSlot(String slot, NativeFaceController controller) {
    if (!NativeFaceOptions.isInternalOnlySlot(
      slot,
      template: widget.template,
    )) {
      return false;
    }
    final current = (_configuration['complications'] as Map?)?[slot];
    final items = NativeComplicationChoices.pickerItemsForTemplateSlot(
      widget.template,
      slot,
      _sameTarget(controller)
          ? controller.collection
          : const NativeFaceCollection(),
      template: current,
      locale: Strings.current.localeName,
    );
    return items.isEmpty;
  }

  Future<void> _chooseComplication(
    String slot,
    NativeFaceController controller,
  ) async {
    if (!_slotAvailable(slot) || _isFixedBuiltInSlot(slot, controller)) return;
    final current = (_configuration['complications'] as Map?)?[slot];
    final locale = Strings.of(context).localeName;
    final catalog = _sameTarget(controller)
        ? controller.collection.complicationCatalog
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
    if (!mounted ||
        _adding ||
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
      final collection = controller.collection;
      final face = collection.face(collection.selected ?? '');
      if (face == null) return;
      await Navigator.of(context).pushReplacement(
        CupertinoPageRoute(
          builder: (_) => NativeFaceEditorScreen(
            face: face,
            pair: collection.pair!,
            epoch: collection.epoch!,
          ),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _adding = false;
        _result = NativeFaceResult.rejected;
      });
      await showFaceFileError(context, error);
    }
  }

  List<NativeComplicationSlotItem> _buildComplicationItems(
    List<String> slots,
    Set<String> unavailable,
    Map<String, dynamic> catalog,
    NativeFaceController controller,
  ) {
    final compMap = _configuration['complications'] as Map?;
    return [
      for (final slot in slots)
        () {
          final fixedBuiltIn = _isFixedBuiltInSlot(slot, controller);
          final currentValue = compMap?[slot];
          final available = !unavailable.contains(slot);
          final parameters = _parametersFor(currentValue);
          final variants = _variantsFor(slot, currentValue, controller);
          return NativeComplicationSlotItem(
            title: _slotTitle(slot),
            fixedBuiltIn: fixedBuiltIn,
            available: available,
            trailingText: fixedBuiltIn && currentValue == null
                ? Strings.current.nativeFaceBuiltInSlot
                : _complicationTitle(currentValue, catalog),
            onTapSlot: _adding || !available || fixedBuiltIn
                ? null
                : () => _chooseComplication(slot, controller),
            parameters: parameters,
            parametersEnabled: !_adding && available,
            onTapParameters: !_adding && available
                ? () => _editParameters(slot, controller)
                : null,
            variants: variants,
            variantsEnabled: !_adding && available,
            onTapVariants: !_adding && available
                ? () => _editParameters(slot, controller, editVariants: true)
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
        final catalog = controller.collection.complicationCatalog;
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
        final faceTitle = widget.template.title(Strings.of(context).localeName);
        final description = widget.template.description(
          Strings.of(context).localeName,
        );
        final bottomClearance = LiquidGlassChromeScope.bottomClearanceOf(
          context,
        );
        const detailOuterWidth = 126.0;
        final detailScreenWidth = WatchFaceBorderFrame.innerWidthFor(
          detailOuterWidth,
        );
        return CupertinoPageScaffold(
          backgroundColor: IosColors.systemBackground,
          navigationBar: iosNavigationBar(title: faceTitle),
          child: Column(
            children: [
              SizedBox(height: MediaQuery.paddingOf(context).top + 54),
              // Sticky iOS 26.2 Gallery Detail header (`42_modular_face_detail_top.png`)
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 6, 20, 14),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.center,
                  children: [
                    ListenableBuilder(
                      listenable: _preview,
                      builder: (context, _) => WatchFaceBorderFrame(
                        outerWidth: detailOuterWidth,
                        child: NativeFacePreview(
                          template: widget.template,
                          configuration: _preview.configuration,
                          width: detailScreenWidth,
                          clipRounded: false,
                          monogramText: context
                              .read<WatchProvider>()
                              .monogramSync
                              .text,
                          complicationCatalog: catalog,
                        ),
                      ),
                    ),
                    const SizedBox(width: 18),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(
                            faceTitle,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: IosColors.label,
                              fontSize: 22,
                              fontWeight: FontWeight.w700,
                              letterSpacing: -0.45,
                            ),
                          ),
                          const SizedBox(height: 10),
                          CupertinoButton(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 16,
                              vertical: 8,
                            ),
                            minimumSize: const Size(0, 34),
                            borderRadius: BorderRadius.circular(18),
                            color: canAdd
                                ? IosColors.systemOrange
                                : IosColors.tertiarySystemBackground,
                            disabledColor: IosColors.tertiarySystemBackground,
                            onPressed: canAdd ? () => _add(controller) : null,
                            child: _adding
                                ? const CupertinoActivityIndicator(radius: 9)
                                : Text(
                                    Strings.current.nativeFaceAddToWatch,
                                    style: TextStyle(
                                      color: canAdd
                                          ? CupertinoColors.black
                                          : IosColors.secondaryLabel,
                                      fontSize: 13.5,
                                      fontWeight: FontWeight.w700,
                                      letterSpacing: 0.1,
                                    ),
                                  ),
                          ),
                          if (status.isNotEmpty) ...[
                            const SizedBox(height: 6),
                            Text(
                              status,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                color: IosColors.secondaryLabel,
                                fontSize: 12,
                              ),
                            ),
                          ],
                        ],
                      ),
                    ),
                  ],
                ),
              ),
              Container(height: 0.5, color: IosColors.separator),
              Expanded(
                child: ListView(
                  padding: EdgeInsets.only(top: 6, bottom: bottomClearance),
                  children: [
                    if (description != null && description.isNotEmpty)
                      Padding(
                        padding: const EdgeInsets.fromLTRB(24, 8, 24, 8),
                        child: Text(
                          description,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 14,
                            height: 1.38,
                          ),
                        ),
                      ),
                    for (final field in widget.template.editableFields)
                        () {
                          final pigmentSection = widget.template.pigmentSection(
                            field,
                          );
                          final selectedToken =
                              NativeFaceControl.read(
                                _configuration,
                                ['customization', field],
                              )?.toString() ??
                              '';
                          return NativeFaceFieldSection(
                            field: field,
                            title: _fieldTitle(field),
                            selectedToken: selectedToken,
                            selectedLabel: _valueTitle(field, selectedToken),
                            valueLabel: (token) => _valueTitle(field, token),
                            pigmentSection: pigmentSection,
                            editSection: widget.template.editSection(field),
                            pigmentFavorites: context
                                .read<WatchProvider>()
                                .pigmentFavorites,
                            canCommitPigment: () =>
                                !_adding &&
                                !_unresolved &&
                                _sameTarget(controller),
                            onSelectPigment: _adding
                                ? null
                                : (token) => _selectPigment(field, token),
                            onPreviewPigment: pigmentSection == null
                                ? null
                                : (token) {
                                    if (!_adding &&
                                        pigmentSection.accepts(token)) {
                                      _preview.show(field, token);
                                    }
                                  },
                            onSelectOption: _adding
                                ? null
                                : (token) => _selectField(field, token),
                            onChoosePicker: _adding
                                ? null
                                : () => _chooseField(field),
                          );
                        }(),
                      if (widget.template.controls.isNotEmpty)
                        () {
                          final visibleControls = [
                            for (final control in widget.template.controls)
                              if (control.group(_configuration) != null)
                                control,
                          ];
                          if (visibleControls.isEmpty) {
                            return const SizedBox.shrink();
                          }
                          return IosListSection(
                            children: [
                              for (final control in visibleControls)
                                IosListTile(
                                  title: control.title(
                                    Strings.of(context).localeName,
                                  ),
                                  trailingText: control
                                      .group(_configuration)!
                                      .title(
                                        control.value(_configuration) ?? '',
                                        Strings.of(context).localeName,
                                      ),
                                  onTap: _adding
                                      ? null
                                      : () => _chooseControl(control),
                                ),
                            ],
                          );
                        }(),
                      if (slots.isNotEmpty)
                        NativeFaceComplicationsSection(
                          footer: _names(catalog).catalogNotice(
                            controller.collection.complicationCatalogComplete,
                            controller.collection.faces.map(
                              (face) => face.configuration,
                            ),
                          ),
                          items: _buildComplicationItems(
                            slots,
                            unavailable,
                            catalog,
                            controller,
                          ),
                        ),
                      if (widget.template.complicationLayout?.monogram
                          case final monogram?)
                        NativeFaceMonogramSection(
                          monogram: monogram,
                          configuration: _configuration,
                          onChanged: _adding
                              ? null
                              : (value) {
                                  if (_adding) return;
                                  setState(() {
                                    if (monogram.select(
                                      _configuration,
                                      value,
                                    )) {
                                      _editMetadata.markEdited(_configuration);
                                    }
                                  });
                                },
                        ),
                  ],
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}

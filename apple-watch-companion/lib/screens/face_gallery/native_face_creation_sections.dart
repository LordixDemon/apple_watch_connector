import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_face_transient_preview.dart';
import '../../l10n/strings.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_monogram.dart';
import '../../services/native_face_options.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/watch_face_border_frame.dart';
import 'native_face_monogram_section.dart';
import 'native_face_preview.dart';
import 'widgets/native_face_complications_section.dart';
import 'widgets/native_face_customization_section.dart';

/// Sticky iOS 26.2 Gallery Detail header with bordered preview, title, and Add button.
class NativeFaceCreationHeader extends StatelessWidget {
  final NativeFaceTemplate template;
  final NativeFaceTransientPreview preview;
  final String faceTitle;
  final bool canAdd;
  final bool adding;
  final String status;
  final Map<String, dynamic> catalog;
  final VoidCallback onAdd;

  const NativeFaceCreationHeader({
    super.key,
    required this.template,
    required this.preview,
    required this.faceTitle,
    required this.canAdd,
    required this.adding,
    required this.status,
    required this.catalog,
    required this.onAdd,
  });

  @override
  Widget build(BuildContext context) {
    const detailOuterWidth = 126.0;
    final detailScreenWidth = WatchFaceBorderFrame.innerWidthFor(
      detailOuterWidth,
    );
    return RepaintBoundary(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 6, 20, 14),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                ListenableBuilder(
                  listenable: preview,
                  builder: (context, _) => WatchFaceBorderFrame(
                    outerWidth: detailOuterWidth,
                    child: NativeFacePreview(
                      template: template,
                      configuration: preview.configuration,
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
                        onPressed: canAdd ? onAdd : null,
                        child: adding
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
        ],
      ),
    );
  }
}

/// Scrollable configuration form body for creating a watch face from a gallery template.
class NativeFaceCreationBody extends StatelessWidget {
  final NativeFaceTemplate template;
  final Map<String, dynamic> configuration;
  final NativeFaceTransientPreview preview;
  final String? description;
  final bool adding;
  final bool unresolved;
  final bool sameTarget;
  final double bottomClearance;
  final List<String> slots;
  final String? complicationsFooter;
  final List<NativeComplicationSlotItem>? complicationItems;
  final List<NativeComplicationSlotItem> Function()? complicationItemsBuilder;
  final String Function(String field) fieldTitle;
  final String Function(String field, String value) valueTitle;
  final void Function(String field, String token) onSelectPigment;
  final void Function(String field, String token) onSelectField;
  final ValueChanged<String> onChooseField;
  final ValueChanged<NativeFaceControl> onChooseControl;
  final void Function(NativeFaceMonogram monogram, bool value)
  onMonogramChanged;

  const NativeFaceCreationBody({
    super.key,
    required this.template,
    required this.configuration,
    required this.preview,
    required this.description,
    required this.adding,
    required this.unresolved,
    required this.sameTarget,
    required this.bottomClearance,
    required this.slots,
    required this.complicationsFooter,
    this.complicationItems,
    this.complicationItemsBuilder,
    required this.fieldTitle,
    required this.valueTitle,
    required this.onSelectPigment,
    required this.onSelectField,
    required this.onChooseField,
    required this.onChooseControl,
    required this.onMonogramChanged,
  });

  @override
  Widget build(BuildContext context) {
    final favorites = context.read<WatchProvider>().pigmentFavorites;
    final editableFields = template.editableFields.toList(growable: false);
    final monogram = template.complicationLayout?.monogram;

    final sectionBuilders = <WidgetBuilder>[
      if (template.controls.isNotEmpty)
        (_) => _NativeFaceCreationControlsSection(
          controls: template.controls,
          configuration: configuration,
          adding: adding,
          onChooseControl: onChooseControl,
        ),
      if (slots.isNotEmpty)
        (_) => NativeFaceComplicationsSection(
          footer: complicationsFooter,
          items:
              complicationItemsBuilder?.call() ??
              complicationItems ??
              const <NativeComplicationSlotItem>[],
        ),
      if (monogram != null)
        (_) => NativeFaceMonogramSection(
          monogram: monogram,
          configuration: configuration,
          onChanged: adding
              ? null
              : (value) => onMonogramChanged(monogram, value),
        ),
    ];

    return RepaintBoundary(
      child: CustomScrollView(
        cacheExtent: 160,
        slivers: [
          const SliverToBoxAdapter(child: SizedBox(height: 6)),
          if (description != null && description!.isNotEmpty)
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(24, 8, 24, 8),
                child: Text(
                  description!,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 14,
                    height: 1.38,
                  ),
                ),
              ),
            ),
          if (editableFields.isNotEmpty)
            SliverList.builder(
              itemCount: editableFields.length,
              itemBuilder: (_, index) {
                final field = editableFields[index];
                final pigmentSection = template.pigmentSection(field);
                final selectedToken =
                    NativeFaceControl.read(configuration, [
                      'customization',
                      field,
                    ])?.toString() ??
                    '';
                return NativeFaceFieldSection(
                  field: field,
                  title: fieldTitle(field),
                  selectedToken: selectedToken,
                  selectedLabel: valueTitle(field, selectedToken),
                  valueLabel: (token) => valueTitle(field, token),
                  pigmentSection: pigmentSection,
                  editSection: template.editSection(field),
                  pigmentFavorites: favorites,
                  canCommitPigment: () => !adding && !unresolved && sameTarget,
                  onSelectPigment: adding
                      ? null
                      : (token) => onSelectPigment(field, token),
                  onPreviewPigment: pigmentSection == null
                      ? null
                      : (token) {
                          if (!adding && pigmentSection.accepts(token)) {
                            preview.show(field, token);
                          }
                        },
                  onSelectOption: adding
                      ? null
                      : (token) => onSelectField(field, token),
                  onChoosePicker: adding ? null : () => onChooseField(field),
                );
              },
            ),
          if (sectionBuilders.isNotEmpty)
            SliverList.builder(
              itemCount: sectionBuilders.length,
              itemBuilder: (context, index) => sectionBuilders[index](context),
            ),
          SliverToBoxAdapter(child: SizedBox(height: bottomClearance)),
        ],
      ),
    );
  }
}

class _NativeFaceCreationControlsSection extends StatelessWidget {
  final List<NativeFaceControl> controls;
  final Map<String, dynamic> configuration;
  final bool adding;
  final ValueChanged<NativeFaceControl> onChooseControl;

  const _NativeFaceCreationControlsSection({
    required this.controls,
    required this.configuration,
    required this.adding,
    required this.onChooseControl,
  });

  @override
  Widget build(BuildContext context) {
    final visibleControls = [
      for (final control in controls)
        if (control.group(configuration) != null) control,
    ];
    if (visibleControls.isEmpty) return const SizedBox.shrink();
    final locale = Strings.of(context).localeName;
    return IosListSection(
      children: [
        for (final control in visibleControls)
          IosListTile(
            title: control.title(locale),
            trailingText: control
                .group(configuration)!
                .title(control.value(configuration) ?? '', locale),
            onTap: adding ? null : () => onChooseControl(control),
          ),
      ],
    );
  }
}

List<NativeComplicationSlotItem> buildNativeCreationComplicationItems({
  required NativeFaceTemplate template,
  required Map<String, dynamic> configuration,
  required List<String> slots,
  required Set<String> unavailable,
  required Map<String, dynamic> catalog,
  required NativeFaceController controller,
  required bool adding,
  required bool Function(String slot, NativeFaceController controller)
  isFixedBuiltInSlot,
  required String Function(Object? value, Map<String, dynamic> catalog)
  complicationTitle,
  required NativeIntentParameters? Function(Object? value) parametersFor,
  required NativeIntentVariants? Function(
    String slot,
    Object? value,
    NativeFaceController controller,
  )
  variantsFor,
  required void Function(String slot) onChooseComplication,
  required void Function(String slot, {bool editVariants}) onEditParameters,
}) {
  final compMap = configuration['complications'] as Map?;
  return [
    for (final slot in slots)
      () {
        final fixedBuiltIn = isFixedBuiltInSlot(slot, controller);
        final currentValue = compMap?[slot];
        final available = !unavailable.contains(slot);
        return NativeComplicationSlotItem(
          title: NativeFaceOptions.slotTitle(slot, template: template),
          fixedBuiltIn: fixedBuiltIn,
          available: available,
          trailingText: fixedBuiltIn && currentValue == null
              ? Strings.current.nativeFaceBuiltInSlot
              : complicationTitle(currentValue, catalog),
          onTapSlot: adding || !available || fixedBuiltIn
              ? null
              : () => onChooseComplication(slot),
          parameters: parametersFor(currentValue),
          parametersEnabled: !adding && available,
          onTapParameters: !adding && available
              ? () => onEditParameters(slot)
              : null,
          variants: variantsFor(slot, currentValue, controller),
          variantsEnabled: !adding && available,
          onTapVariants: !adding && available
              ? () => onEditParameters(slot, editVariants: true)
              : null,
        );
      }(),
  ];
}

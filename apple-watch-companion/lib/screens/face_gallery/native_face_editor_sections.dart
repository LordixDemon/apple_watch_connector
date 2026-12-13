import 'package:flutter/cupertino.dart';
import 'package:provider/provider.dart';
import '../../controllers/native_face_autosave_controller.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_face_transient_preview.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../providers/watch_provider.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_monogram.dart';
import '../../services/native_face_options.dart';
import '../../services/native_pigment_favorites.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';
import '../../widgets/liquid_glass/liquid_glass_tab_bar.dart';
import 'native_face_editor_helpers.dart';
import 'native_face_monogram_section.dart';
import 'native_face_presentation.dart';
import 'widgets/native_face_complications_section.dart';
import 'widgets/native_face_customization_section.dart';
import 'widgets/native_face_editor_sections.dart';
import 'widgets/native_face_preview_header.dart';

class NativeFaceEditorScaffold extends StatelessWidget {
  final bool canPop;
  final VoidCallback onBlockedPop;
  final NativeWatchFace? current;
  final NativeWatchFace face;
  final NativeFaceTemplate? template;
  final NativeFaceSaveState? saveState;
  final bool retry;
  final bool canRetry;
  final VoidCallback onRetry;
  final NativeFaceTransientPreview preview;
  final String pair;
  final String epoch;
  final Map<String, dynamic> complicationCatalog;
  final Widget body;

  const NativeFaceEditorScaffold({
    super.key,
    required this.canPop,
    required this.onBlockedPop,
    required this.current,
    required this.face,
    required this.template,
    required this.saveState,
    required this.retry,
    required this.canRetry,
    required this.onRetry,
    required this.preview,
    required this.pair,
    required this.epoch,
    required this.complicationCatalog,
    required this.body,
  });

  @override
  Widget build(BuildContext context) {
    final stickyPreviewWidth = MediaQuery.sizeOf(context).height < 640
        ? 92.0
        : 120.0;
    return PopScope(
      canPop: canPop,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) onBlockedPop();
      },
      child: CupertinoPageScaffold(
        backgroundColor: IosColors.systemBackground,
        navigationBar: iosNavigationBar(
          title: nativeFaceTitle(current ?? face),
          trailing: saveState == NativeFaceSaveState.sending
              ? const CupertinoActivityIndicator()
              : retry
              ? CupertinoButton(
                  padding: EdgeInsets.zero,
                  minimumSize: const Size(44, 44),
                  onPressed: canRetry ? onRetry : null,
                  child: Text(Strings.of(context).nativeFaceRetry),
                )
              : null,
        ),
        child: Column(
          children: [
            SizedBox(height: MediaQuery.paddingOf(context).top + 54),
            if (template != null)
              NativeFaceEditorStickyHeader(
                template: template!,
                preview: preview,
                pair: pair,
                epoch: epoch,
                previewWidth: stickyPreviewWidth,
                complicationCatalog: complicationCatalog,
              ),
            Expanded(child: body),
          ],
        ),
      ),
    );
  }
}

class NativeFaceEditorStickyHeader extends StatelessWidget {
  final NativeFaceTemplate template;
  final NativeFaceTransientPreview preview;
  final String pair;
  final String epoch;
  final double previewWidth;
  final Map<String, dynamic> complicationCatalog;

  const NativeFaceEditorStickyHeader({
    super.key,
    required this.template,
    required this.preview,
    required this.pair,
    required this.epoch,
    required this.previewWidth,
    required this.complicationCatalog,
  });

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          ListenableBuilder(
            listenable: context.read<WatchProvider>().monogramSync,
            builder: (context, _) {
              final watch = context.read<WatchProvider>();
              final owned =
                  watch.monogramMirror?.pair == pair &&
                  watch.monogramMirror?.epoch == epoch;
              return NativeFacePreviewHeader(
                template: template,
                preview: preview,
                previewWidth: previewWidth,
                padding: const EdgeInsets.fromLTRB(16, 4, 16, 10),
                showDescription: false,
                monogramText: owned ? watch.monogramSync.text : null,
                complicationCatalog: complicationCatalog,
              );
            },
          ),
          Container(height: 0.5, color: IosColors.separator),
        ],
      ),
    );
  }
}

class NativeFaceEditorBody extends StatelessWidget {
  final NativeWatchFace face;
  final NativeWatchFace? current;
  final NativeFaceTemplate? profile;
  final NativeFaceEditorResolvers resolvers;
  final Map<String, dynamic>? config;
  final NativeFaceController controller;
  final NativeFaceTransientPreview preview;
  final String pair;
  final String epoch;
  final bool enabled;
  final bool actionable;
  final bool dirty;
  final bool advanced;
  final bool retry;
  final String status;
  final bool showPhotos;
  final bool Function() canEdit;
  final bool Function() samePair;
  final bool Function(WatchProvider watch) canEditMonogram;
  final void Function(String field, String token) onSelectPigment;
  final void Function(Map<String, dynamic> values, String field, String token)
  onSelectOption;
  final void Function(Map<String, dynamic> values, String field) onChoosePicker;
  final ValueChanged<NativeFaceControl> onChooseControl;
  final void Function(Map<String, dynamic> section, String slot)
  onChooseComplication;
  final void Function(
    Map<String, dynamic> section,
    String slot, {
    bool editVariants,
  })
  onEditComplicationSettings;
  final VoidCallback onEditMonogram;
  final void Function(NativeFaceMonogram monogram, bool value)
  onMonogramChanged;
  final VoidCallback onToggleAdvanced;
  final VoidCallback onCopy;
  final void Function(Map<String, dynamic> section, String key) onEditField;
  final VoidCallback onEditRaw;
  final VoidCallback onRetry;
  final VoidCallback onOpenPhotos;
  final VoidCallback onExport;
  final VoidCallback onDelete;

  const NativeFaceEditorBody({
    super.key,
    required this.face,
    required this.current,
    required this.profile,
    required this.resolvers,
    required this.config,
    required this.controller,
    required this.preview,
    required this.pair,
    required this.epoch,
    required this.enabled,
    required this.actionable,
    required this.dirty,
    required this.advanced,
    required this.retry,
    required this.status,
    required this.showPhotos,
    required this.canEdit,
    required this.samePair,
    required this.canEditMonogram,
    required this.onSelectPigment,
    required this.onSelectOption,
    required this.onChoosePicker,
    required this.onChooseControl,
    required this.onChooseComplication,
    required this.onEditComplicationSettings,
    required this.onEditMonogram,
    required this.onMonogramChanged,
    required this.onToggleAdvanced,
    required this.onCopy,
    required this.onEditField,
    required this.onEditRaw,
    required this.onRetry,
    required this.onOpenPhotos,
    required this.onExport,
    required this.onDelete,
  });

  @override
  Widget build(BuildContext context) {
    final customization = config?['customization'];
    final complications = config?['complications'];
    final catalog = controller.collection.cachedComplicationCatalog;
    final layout = profile?.complicationLayout;
    final unavailable = layout?.unavailable(customization) ?? const <String>{};
    final slots = resolveNativeFaceEditorSlots(
      face: face,
      config: config,
      excluded: layout?.excluded ?? const <String>{},
    );
    final faceIndex = controller.collection.ordered.indexOf(face.id);
    final favorites = context.read<WatchProvider>().pigmentFavorites;
    final bottomInset = LiquidGlassChromeScope.bottomClearanceOf(context);

    final editableFields = customization is Map<String, dynamic>
        ? [
            for (final field in profile?.editableFields ?? customization.keys)
              if (NativeFaceOptions.choices(
                    face,
                    field,
                    controller.collection,
                  ).length >
                  1)
                field,
          ]
        : const <String>[];

    final sectionBuilders = <WidgetBuilder>[
      if (customization is Map<String, dynamic> && profile != null)
        (_) => NativeFaceEditorControlsSection(
          profile: profile!,
          config: config!,
          enabled: enabled,
          dirty: dirty,
          status: status,
          onChooseControl: onChooseControl,
        ),
      if (complications is Map<String, dynamic>)
        (_) => NativeFaceComplicationsSection(
          footer: resolvers.catalogNotice(controller.collection),
          items: buildNativeEditorComplicationItems(
            resolvers: resolvers,
            complications: complications,
            slots: slots,
            unavailable: unavailable,
            catalog: catalog,
            controller: controller,
            enabled: enabled,
            onTapSlot: onChooseComplication,
            onTapSettings: onEditComplicationSettings,
          ),
        ),
      if (config != null && layout?.monogram != null)
        (_) => NativeFaceEditorMonogramBlock(
          monogram: layout!.monogram!,
          config: config!,
          pair: pair,
          epoch: epoch,
          enabled: enabled,
          canEditMonogram: canEditMonogram,
          onEditMonogram: onEditMonogram,
          onChanged: (value) => onMonogramChanged(layout.monogram!, value),
        ),
      (_) => NativeFaceEditorSetActiveSection(
        controller: controller,
        faceId: face.id,
        samePair: samePair(),
        status: status,
      ),
      if (config != null)
        (_) => NativeFaceEditorAdvancedSection(
          expanded: advanced,
          onToggleExpanded: onToggleAdvanced,
          enabled: enabled,
          actionable: actionable,
          canCopy: current?.canCopyConfiguration == true,
          onCopy: onCopy,
          canMoveEarlier: faceIndex > 0,
          onMoveEarlier: () =>
              reorderNativeFaceByOffset(controller, faceIndex, -1),
          canMoveLater:
              faceIndex >= 0 &&
              faceIndex < controller.collection.ordered.length - 1,
          onMoveLater: () =>
              reorderNativeFaceByOffset(controller, faceIndex, 1),
          customization: customization is Map<String, dynamic>
              ? customization
              : null,
          onEditField: (key) =>
              onEditField(customization as Map<String, dynamic>, key),
          onEditRaw: onEditRaw,
          showRetry: retry,
          canRetry: samePair() && controller.canMutate,
          busy: controller.busy,
          onRetry: onRetry,
        ),
      (_) => NativeFaceEditorActionsSection(
        showPhotos: showPhotos,
        archiveActionable: actionable && current?.archiveAvailable == true,
        onOpenPhotos: onOpenPhotos,
        onExport: onExport,
        canDelete: actionable && controller.collection.ordered.length > 1,
        onDelete: onDelete,
      ),
    ];

    return RepaintBoundary(
      child: CustomScrollView(
        cacheExtent: 160,
        slivers: [
          const SliverToBoxAdapter(child: SizedBox(height: 6)),
          if (config == null)
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Text(Strings.current.nativeFaceConfigurationUnavailable),
              ),
            ),
          if (customization is Map<String, dynamic> &&
              editableFields.isNotEmpty)
            SliverList.builder(
              itemCount: editableFields.length,
              itemBuilder: (_, index) => _buildFieldSection(
                field: editableFields[index],
                customization: customization,
                favorites: favorites,
              ),
            ),
          if (sectionBuilders.isNotEmpty)
            SliverList.builder(
              itemCount: sectionBuilders.length,
              itemBuilder: (context, index) => sectionBuilders[index](context),
            ),
          SliverToBoxAdapter(child: SizedBox(height: bottomInset)),
        ],
      ),
    );
  }

  Widget _buildFieldSection({
    required String field,
    required Map<String, dynamic> customization,
    required NativePigmentFavorites? favorites,
  }) {
    final selectedValue = customization[field]?.toString() ?? '';
    final rawPigment = profile?.pigmentSection(field);
    final pigmentSection =
        rawPigment != null && rawPigment.accepts(selectedValue)
        ? rawPigment
        : null;
    return NativeFaceFieldSection(
      field: field,
      title: NativeFaceOptions.fieldTitle(field, face: face),
      selectedToken: selectedValue,
      selectedLabel: NativeFaceOptions.valueTitle(
        field,
        customization[field],
        face: face,
      ),
      valueLabel: (token) =>
          NativeFaceOptions.valueTitle(field, token, face: face),
      pigmentSection: pigmentSection,
      editSection: profile?.editSection(field),
      pigmentFavorites: favorites,
      canCommitPigment: canEdit,
      onSelectPigment: enabled
          ? (token) => onSelectPigment(field, token)
          : null,
      onPreviewPigment: pigmentSection == null
          ? null
          : (token) {
              if (canEdit() && samePair() && pigmentSection.accepts(token)) {
                preview.show(field, token);
              }
            },
      onSelectOption: enabled
          ? (token) => onSelectOption(customization, field, token)
          : null,
      onChoosePicker: enabled
          ? () => onChoosePicker(customization, field)
          : null,
    );
  }
}

class NativeFaceEditorControlsSection extends StatelessWidget {
  final NativeFaceTemplate profile;
  final Map<String, dynamic> config;
  final bool enabled;
  final bool dirty;
  final String status;
  final ValueChanged<NativeFaceControl> onChooseControl;

  const NativeFaceEditorControlsSection({
    super.key,
    required this.profile,
    required this.config,
    required this.enabled,
    required this.dirty,
    required this.status,
    required this.onChooseControl,
  });

  @override
  Widget build(BuildContext context) {
    final visibleControls = [
      for (final control in profile.controls)
        if (control.group(config)?.labels.length != null &&
            control.group(config)!.labels.length > 1)
          control,
    ];
    if (visibleControls.isEmpty) return const SizedBox.shrink();
    final strings = Strings.of(context);
    return IosListSection(
      header: strings.nativeFaceCustomization,
      footer: dirty ? status : strings.nativeFaceEditHint,
      children: [
        for (final control in visibleControls)
          IosListTile(
            title: control.title(strings.localeName),
            trailingText: control
                .group(config)!
                .title(control.value(config) ?? '', strings.localeName),
            onTap: enabled ? () => onChooseControl(control) : null,
          ),
      ],
    );
  }
}

class NativeFaceEditorMonogramBlock extends StatelessWidget {
  final NativeFaceMonogram monogram;
  final Map<String, dynamic> config;
  final String pair;
  final String epoch;
  final bool enabled;
  final bool Function(WatchProvider watch) canEditMonogram;
  final VoidCallback onEditMonogram;
  final ValueChanged<bool> onChanged;

  const NativeFaceEditorMonogramBlock({
    super.key,
    required this.monogram,
    required this.config,
    required this.pair,
    required this.epoch,
    required this.enabled,
    required this.canEditMonogram,
    required this.onEditMonogram,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: context.read<WatchProvider>().monogramSync,
      builder: (context, _) {
        final watch = context.read<WatchProvider>();
        final owned =
            watch.monogramMirror?.pair == pair &&
            watch.monogramMirror?.epoch == epoch;
        return NativeFaceMonogramSection(
          monogram: monogram,
          configuration: config,
          text: owned ? watch.monogramSync.text : null,
          status: owned
              ? nativeMonogramStatusText(watch.monogramSync.state)
              : Strings.current.nativeMonogramUnavailable,
          hasTextEditor: true,
          onEdit: canEditMonogram(watch) ? onEditMonogram : null,
          onChanged: enabled ? onChanged : null,
        );
      },
    );
  }
}

class NativeFaceEditorSetActiveSection extends StatelessWidget {
  final NativeFaceController controller;
  final String faceId;
  final bool samePair;
  final String status;

  const NativeFaceEditorSetActiveSection({
    super.key,
    required this.controller,
    required this.faceId,
    required this.samePair,
    required this.status,
  });

  @override
  Widget build(BuildContext context) {
    final isSelected = controller.activeSelectedId == faceId;
    final canSetActive = samePair && controller.canSelect && !isSelected;
    return IosListSection(
      footer: status,
      children: [
        IosListTile(
          title: Strings.current.nativeFaceSetActive,
          showChevron: false,
          isAccentAction: canSetActive,
          enabled: canSetActive,
          trailingText: isSelected ? Strings.current.selectedOnWatch : null,
          onTap: canSetActive ? () => controller.select(faceId) : null,
        ),
      ],
    );
  }
}

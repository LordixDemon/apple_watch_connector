import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../controllers/native_face_autosave_controller.dart';
import '../../controllers/native_face_controller.dart';
import '../../controllers/native_monogram_sync_controller.dart';
import '../../l10n/strings.dart';
import '../../models/native_face_collection.dart';
import '../../services/native_complication_choices.dart';
import '../../services/native_complication_presentation.dart';
import '../../services/native_complication_visuals.dart';
import '../../services/native_face_controls.dart';
import '../../services/native_face_edit_metadata.dart';
import '../../services/native_face_gallery.dart';
import '../../services/native_face_options.dart';
import '../../services/native_intent_parameters.dart';
import '../../services/native_intent_variants.dart';
import '../../services/native_watch_face_archive.dart';
import '../../services/watch_face_files.dart';
import 'native_complication_picker.dart';
import 'native_face_photos_screen.dart';
import 'native_face_presentation.dart';
import 'native_face_preview.dart';
import 'widgets/native_face_complications_section.dart';
import 'widgets/native_face_pickers.dart';

/// Holds mutable local draft and autosave synchronization state for an edited face.
class NativeFaceEditorDraftState {
  Map<String, dynamic>? config;
  String? original;
  bool dirty = false;
  bool localUnstaged = false;
  String? staged;
  int draftRevision = 0;

  NativeFaceEditorDraftState({required this.config, required this.original});

  ({String expected, String desired})? prepareStage(
    NativeFaceEditMetadata editMetadata,
  ) {
    if (config == null || original == null) return null;
    draftRevision++;
    final expected = staged ?? original!;
    final normalized = normalizeNativeFaceDraftConfig(config!);
    if (!NativeFaceController.structurallyEqual(
      jsonDecode(expected),
      normalized,
    )) {
      try {
        editMetadata.markEdited(config!);
      } on FormatException {
        localUnstaged = true;
        return null;
      }
    }
    final desired = encodeNativeFaceDraftJson(config!);
    staged = desired;
    localUnstaged = false;
    return (expected: expected, desired: desired);
  }

  void syncFromAutosave(NativeWatchFace? current, NativeFaceEdit? edit) {
    if (edit != null && !localUnstaged) {
      // Status publications share the immutable draft string. Decode only when
      // the draft changed, not on every queue/receipt notification.
      if (config == null || staged != edit.desired) {
        config = jsonDecode(edit.desired) as Map<String, dynamic>;
        draftRevision++;
      }
      original = edit.original;
      staged = edit.desired;
      dirty = true;
    } else if (edit == null && !localUnstaged && staged != null) {
      dirty = false;
      staged = null;
    }
    if (!dirty &&
        current?.configurationJson != null &&
        current!.configurationJson != original) {
      config = current.configuration;
      original = current.configurationJson;
      draftRevision++;
    }
  }

  bool applyChosenField(
    NativeWatchFace face,
    Map<String, dynamic> values,
    String field,
    String selected,
  ) {
    final profile = NativeFaceOptions.profile(face);
    if (profile?.options[field]?.contains(selected) == true) {
      profile!.selectOption(config!, field, selected);
    } else {
      values[field] = selected;
    }
    dirty = true;
    return true;
  }

  bool canApplyPigment(NativeWatchFace face, String field, String selected) {
    final profile = NativeFaceOptions.profile(face);
    return profile?.pigmentSection(field)?.accepts(selected) == true &&
        NativeFaceControl.read(config!, ['customization', field]) != selected;
  }

  void applyPigment(NativeWatchFace face, String field, String selected) {
    NativeFaceOptions.profile(face)!.selectPigment(config!, field, selected);
    dirty = true;
  }

  bool complicationValueChanged(
    Map<String, dynamic> section,
    String slot,
    String selected,
  ) {
    final current = section.containsKey(slot) ? jsonEncode(section[slot]) : '';
    return selected != current;
  }

  void applyComplicationSelection(
    Map<String, dynamic> section,
    String slot,
    String selected,
  ) {
    if (selected.isEmpty) {
      section.remove(slot);
    } else {
      section[slot] = jsonDecode(selected);
    }
    dirty = true;
  }
}

/// Caches complication parameter, variant, and presentation lookups for a face editor.
class NativeFaceEditorResolvers {
  final NativeWatchFace face;
  final _parameters = NativeIntentParameterIndex();
  final _variants = NativeIntentVariantIndex();
  bool _variantsGalleryLoaded = false;
  NativeFaceCollection? _fixedSlotCollection;
  bool _fixedSlotVisualsLoaded = false;
  bool _fixedSlotGalleryLoaded = false;
  final Map<String, ({Object? template, bool fixed})> _fixedSlotCache = {};
  NativeFaceCollection? _noticeCollection;
  String? _noticeLocale;
  String? _cachedNotice;

  NativeFaceEditorResolvers(this.face);

  NativeIntentVariants? variantsFor(
    String slot,
    Object? value,
    NativeFaceController controller,
  ) {
    final galleryLoaded = NativeFaceGallery.isLoaded;
    if (galleryLoaded != _variantsGalleryLoaded) {
      _variants.clear();
      _variantsGalleryLoaded = galleryLoaded;
    }
    return _variants.bind(
      source: controller.collection,
      slot: slot,
      current: value,
      choices: () => NativeComplicationChoices.forFaceSlot(
        face,
        slot,
        controller.collection,
        template: value,
        copyValues: false,
      ),
    );
  }

  NativeIntentParameters? parametersFor(Object? value) =>
      value is Map && value['descriptor'] is Map
      ? _parameters.read(value['descriptor']['intent'])
      : null;

  String slotTitle(String slot) =>
      NativeFaceOptions.slotTitle(slot, face: face);

  bool slotAvailable(String slot, Map<String, dynamic>? config) =>
      NativeFaceOptions.slotAvailable(
        slot,
        config?['customization'],
        face: face,
      );

  NativeComplicationPresentation names(Map<String, dynamic> catalog) =>
      NativeComplicationPresentation.forCatalog(catalog);

  String? catalogNotice(NativeFaceCollection collection) {
    final locale = Strings.current.localeName;
    if (identical(collection, _noticeCollection) && locale == _noticeLocale) {
      return _cachedNotice;
    }
    _noticeCollection = collection;
    _noticeLocale = locale;
    _cachedNotice = names(collection.cachedComplicationCatalog).catalogNotice(
      collection.complicationCatalogComplete,
      collection.faces.map((f) => f.cachedConfiguration),
    );
    return _cachedNotice;
  }

  String complicationTitle(
    Object? value,
    Map<String, dynamic> catalog, {
    String? slot,
  }) => names(catalog).title(value, faceId: face.id, slot: slot);

  bool isFixedBuiltInSlot(
    Map<String, dynamic> section,
    String slot,
    NativeFaceController controller,
  ) {
    if (!NativeFaceOptions.isInternalOnlySlot(slot, face: face)) {
      return false;
    }
    final collection = controller.collection;
    final visualsLoaded = NativeComplicationVisuals.isLoaded;
    final galleryLoaded = NativeFaceGallery.isLoaded;
    if (!identical(collection, _fixedSlotCollection) ||
        visualsLoaded != _fixedSlotVisualsLoaded ||
        galleryLoaded != _fixedSlotGalleryLoaded) {
      _fixedSlotCollection = collection;
      _fixedSlotVisualsLoaded = visualsLoaded;
      _fixedSlotGalleryLoaded = galleryLoaded;
      _fixedSlotCache.clear();
    }
    final template =
        section[slot] ??
        (face.cachedConfiguration?['complications'] as Map?)?[slot];
    final cached = _fixedSlotCache[slot];
    if (cached != null && identical(cached.template, template)) {
      return cached.fixed;
    }
    final fixed = !NativeComplicationChoices.hasAnyChoiceForFaceSlot(
      face,
      slot,
      collection,
      template: template,
    );
    _fixedSlotCache[slot] = (template: template, fixed: fixed);
    return fixed;
  }
}

String? nativeMonogramStatusText(MonogramSyncState state) => switch (state) {
  MonogramSyncState.idle => null,
  MonogramSyncState.awaitingDelivery => Strings.current.nativeMonogramAwaiting,
  MonogramSyncState.delivered => Strings.current.nativeMonogramDelivered,
  MonogramSyncState.uncertain => Strings.current.nativeMonogramUncertain,
  MonogramSyncState.confirmed => Strings.current.nativeMonogramConfirmed,
  MonogramSyncState.storageError => Strings.current.nativeMonogramSaveError,
};

Map<String, dynamic> normalizeNativeFaceDraftConfig(
  Map<String, dynamic> config,
) {
  final value = Map<String, dynamic>.from(config);
  if (value['complications'] is Map &&
      (value['complications'] as Map).isEmpty) {
    value.remove('complications');
  }
  return value;
}

String encodeNativeFaceDraftJson(Map<String, dynamic> config) =>
    jsonEncode(normalizeNativeFaceDraftConfig(config));

String resolveNativeFaceEditorStatus({
  required bool localUnstaged,
  required NativeFaceEdit? edit,
  required bool canLeave,
  required NativeFaceController controller,
}) {
  final saveState = edit?.state;
  if (localUnstaged) return Strings.current.nativeFaceDraft;
  if (edit != null &&
      !canLeave &&
      saveState != NativeFaceSaveState.storageFailure) {
    return Strings.current.nativeFaceSaving;
  }
  return switch (saveState) {
    NativeFaceSaveState.pending => Strings.current.nativeFaceEditPending,
    NativeFaceSaveState.sending => Strings.current.nativeFaceWaiting,
    NativeFaceSaveState.storageFailure => Strings.current.nativeFaceSaveFailed,
    NativeFaceSaveState.uncertain => Strings.current.nativeFaceEditUncertain,
    NativeFaceSaveState.conflict => Strings.current.nativeFaceConflict,
    NativeFaceSaveState.failed => Strings.current.nativeFaceRejected,
    null => nativeFaceStatus(
      controller.result,
      refresh: controller.lastOperationWasRefresh,
    ),
  };
}

Set<String> resolveNativeFaceEditorSlots({
  required NativeWatchFace face,
  required Map<String, dynamic>? config,
  required Set<String> excluded,
}) {
  final originalComplications = face.cachedConfiguration?['complications'];
  final complications = config?['complications'];
  return <String>{
    ...NativeFaceOptions.slotNames(face),
    if (originalComplications is Map<String, dynamic>)
      ...originalComplications.keys,
    if (complications is Map<String, dynamic>) ...complications.keys,
  }..removeAll(excluded);
}

NativeFaceTemplate? resolveNativeFacePhotoProfile(
  NativeWatchFace face,
  Map<String, dynamic>? config,
) => NativeFaceGallery.profile(
  face.bundle.isEmpty
      ? NativeWatchFaceArchive.familyIdentity(config ?? {})
      : 'bundle:${face.bundle}',
);

Future<bool> reorderNativeFaceByOffset(
  NativeFaceController controller,
  int index,
  int offset,
) {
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

Future<String?> pickNativeFaceFieldValue({
  required BuildContext context,
  required NativeWatchFace face,
  required Map<String, dynamic>? config,
  required Map<String, dynamic> values,
  required String field,
  required NativeFaceController controller,
}) {
  final choices = NativeFaceOptions.choices(face, field, controller.collection);
  final currentVal = values[field]?.toString() ?? '';
  final title = NativeFaceOptions.fieldTitle(field, face: face);
  String label(String value) =>
      NativeFaceOptions.valueTitle(field, value, face: face);
  if (choices.length > 16) {
    return pushNativeFaceValuePicker(
      context,
      title: title,
      selected: currentVal,
      values: choices,
      label: label,
      preview: switch (NativeFaceOptions.profile(face)) {
        final template? => (value) => NativeFacePreview.option(
          template,
          config,
          field,
          value,
        ),
        _ => null,
      },
    );
  }
  return showNativeFaceActionSheet(
    context,
    title: title,
    selected: currentVal,
    values: choices,
    markSelected: true,
    label: label,
  );
}

Future<String?> pickNativeFaceComplicationValue({
  required BuildContext context,
  required NativeWatchFace face,
  required Map<String, dynamic> section,
  required String slot,
  required NativeFaceController controller,
  required NativeFaceEditorResolvers resolvers,
}) {
  final catalog = controller.collection.cachedComplicationCatalog;
  final locale = Strings.of(context).localeName;
  final template =
      section[slot] ??
      (face.cachedConfiguration?['complications'] as Map?)?[slot];
  final items = NativeComplicationChoices.pickerItemsForFaceSlot(
    face,
    slot,
    controller.collection,
    template: template,
    titleForObserved: (value) =>
        resolvers.complicationTitle(value, catalog, slot: slot),
    locale: locale,
  );
  return pushNativeComplicationPicker(
    context,
    title: resolvers.slotTitle(slot),
    items: items,
    currentValue: section[slot],
    presentation: resolvers.names(catalog),
  );
}

Future<bool> exportNativeWatchFace({
  required NativeFaceController controller,
  required String faceId,
  required bool samePair,
}) async {
  final archive = samePair ? await controller.export(faceId) : null;
  if (archive == null) {
    throw FormatException(Strings.current.nativeFaceResourceExportUnavailable);
  }
  return WatchFaceFiles().save(archive, '$faceId.watchface');
}

Future<String?> pickNativeFaceControlValue({
  required BuildContext context,
  required NativeFaceControl control,
  required Map<String, dynamic> config,
}) {
  final group = control.group(config);
  if (group == null) return Future.value(null);
  return pushNativeFaceValuePicker(
    context,
    title: control.title(Strings.current.localeName),
    selected: control.value(config) ?? '',
    values: List.unmodifiable(group.labels.keys),
    label: (value) => group.title(value, Strings.current.localeName),
  );
}

Future<Map<String, dynamic>?> openNativeFaceComplicationSettingsForSlot({
  required BuildContext context,
  required NativeFaceEditorResolvers resolvers,
  required Map<String, dynamic> section,
  required String slot,
  required NativeFaceController controller,
  required bool editVariants,
}) {
  final value = section[slot];
  final parameters = editVariants ? null : resolvers.parametersFor(value);
  final variants = editVariants
      ? resolvers.variantsFor(slot, value, controller)
      : null;
  if (value is! Map<String, dynamic> ||
      parameters == null && variants == null) {
    return Future.value(null);
  }
  return openNativeComplicationSettings(
    context,
    slotTitle: resolvers.slotTitle(slot),
    value: value,
    parameters: parameters,
    variants: variants,
  );
}

void openNativeFacePhotosScreen({
  required BuildContext context,
  required NativeFaceTemplate? photoProfile,
  required NativeWatchFace? face,
  required String pair,
  required String epoch,
}) {
  if (photoProfile == null || face == null) return;
  Navigator.of(context).push(
    CupertinoPageRoute(
      builder: (_) => NativeFacePhotosScreen(
        template: photoProfile,
        face: face,
        pair: pair,
        epoch: epoch,
      ),
    ),
  );
}

List<NativeComplicationSlotItem> buildNativeEditorComplicationItems({
  required NativeFaceEditorResolvers resolvers,
  required Map<String, dynamic> complications,
  required Set<String> slots,
  required Set<String> unavailable,
  required Map<String, dynamic> catalog,
  required NativeFaceController controller,
  required bool enabled,
  required void Function(Map<String, dynamic> section, String slot) onTapSlot,
  required void Function(
    Map<String, dynamic> section,
    String slot, {
    bool editVariants,
  })
  onTapSettings,
}) {
  return [
    for (final slot in slots)
      () {
        final fixedBuiltIn = resolvers.isFixedBuiltInSlot(
          complications,
          slot,
          controller,
        );
        final available = !unavailable.contains(slot);
        return NativeComplicationSlotItem(
          title: resolvers.slotTitle(slot),
          fixedBuiltIn: fixedBuiltIn,
          available: available,
          trailingText: complications.containsKey(slot)
              ? resolvers.complicationTitle(
                  complications[slot],
                  catalog,
                  slot: slot,
                )
              : (fixedBuiltIn
                    ? Strings.current.nativeFaceBuiltInSlot
                    : Strings.current.nativeFaceNoComplication),
          onTapSlot: enabled && available && !fixedBuiltIn
              ? () => onTapSlot(complications, slot)
              : null,
          parameters: resolvers.parametersFor(complications[slot]),
          parametersEnabled: available,
          onTapParameters: enabled && available
              ? () => onTapSettings(complications, slot)
              : null,
          variants: resolvers.variantsFor(
            slot,
            complications[slot],
            controller,
          ),
          variantsEnabled: enabled && available,
          onTapVariants: enabled && available
              ? () => onTapSettings(complications, slot, editVariants: true)
              : null,
        );
      }(),
  ];
}

import 'dart:convert';
import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../../controllers/native_face_controller.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../models/native_face_collection.dart';
import '../../../services/custom_face_packager.dart';
import '../../../services/custom_face_studio_storage.dart';
import '../../../services/native_complication_choices.dart';
import '../../../services/native_complication_presentation.dart';
import '../../../services/native_complication_visuals.dart';
import '../../../services/native_face_gallery.dart';
import '../../../services/watch_face_files.dart';
import '../native_complication_picker.dart';
import '../native_face_presentation.dart';
import 'studio_complications_panel.dart';

/// Outcome of packaging and installing a custom watch face on Apple Watch.
final class StudioInstallOutcome {
  final List<CustomFaceDesign>? updatedDrafts;
  final String message;
  final bool isError;

  const StudioInstallOutcome({
    this.updatedDrafts,
    required this.message,
    required this.isError,
  });
}

/// Packaging, Apple Watch installation, `.watchface` file export, Remix import,
/// draft persistence, rename dialog, and complication picker workflows.
abstract final class StudioExportWorkflows {
  static String safeWatchFaceFilename(String designName) {
    final safeName = designName
        .toLowerCase()
        .replaceAll(RegExp(r'[^a-z0-9а-яё_-]+'), '_')
        .replaceAll(RegExp(r'_+'), '_')
        .replaceAll(RegExp(r'^_|_$'), '');
    return '${safeName.isEmpty ? 'custom_face' : safeName}.watchface';
  }

  static Future<bool> exportWatchFace({
    required CustomFaceDesign design,
    required WatchFaceFiles files,
    ui.Image? userPhoto,
    required Map<String, ui.Image> stickerImages,
    required bool Function() isMounted,
  }) async {
    final bytes = await CustomFacePackager.package(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    if (!isMounted()) return false;
    return files.save(bytes, safeWatchFaceFilename(design.name));
  }

  static Future<StudioInstallOutcome?> installOnWatch({
    required NativeFaceController controller,
    required CustomFaceDesign design,
    ui.Image? userPhoto,
    required Map<String, ui.Image> stickerImages,
    required String fallbackRejectedMessage,
    required bool Function() isMounted,
  }) async {
    final bytes = await CustomFacePackager.package(
      design,
      userPhoto: userPhoto,
      stickerImages: stickerImages,
    );
    if (!isMounted()) return null;
    final ok = await controller.import(bytes);
    if (!isMounted()) return null;
    if (ok) {
      final drafts = await CustomFaceStudioStorage.save(design);
      if (!isMounted()) return null;
      return StudioInstallOutcome(
        updatedDrafts: drafts,
        message: nativeFaceStatus(controller.result, refresh: false),
        isError: false,
      );
    }
    final msg = nativeFaceStatus(controller.result, refresh: false);
    return StudioInstallOutcome(
      message: msg.isEmpty ? fallbackRejectedMessage : msg,
      isError: true,
    );
  }

  static Future<CustomFaceDesign?> importRemixWatchFace({
    required WatchFaceFiles files,
    required bool Function() isMounted,
  }) async {
    final zipBytes = await files.open();
    if (zipBytes == null || !isMounted()) return null;
    return CustomFacePackager.importForRemix(zipBytes);
  }

  static Future<List<CustomFaceDesign>> loadDrafts() =>
      CustomFaceStudioStorage.loadAll();

  static Future<List<CustomFaceDesign>> saveDraft(CustomFaceDesign design) =>
      CustomFaceStudioStorage.save(design);

  static Future<List<CustomFaceDesign>> deleteDraft(String id) =>
      CustomFaceStudioStorage.delete(id);

  static Future<String?> showRenameDesignDialog(
    BuildContext context, {
    required String initialName,
  }) async {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final ctrl = TextEditingController(text: initialName);
    try {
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
      if (result == null || result.isEmpty) return null;
      return result;
    } finally {
      ctrl.dispose();
    }
  }

  static Future<CustomFaceDesign?> pickComplication(
    BuildContext context, {
    required CustomFaceDesign design,
    required String slot,
    required NativeFaceCollection collection,
  }) async {
    final s = Strings.of(context);
    final isKaleido = design.engine == CustomFaceEngine.kaleidoscopeStudio;
    final profile = isKaleido
        ? (NativeFaceGallery.profile('type:kaleidoscope') ??
              NativeFaceGallery.profile('type:kaleidoscope rich'))
        : NativeFaceGallery.profile('bundle:com.apple.NTKParmesanFaceBundle');
    final currentMap = isKaleido
        ? design.kaleidoscopeComplications
        : design.photosComplications;
    final currentValue = currentMap[slot];
    final presentation = NativeComplicationPresentation.forCatalog(
      collection.cachedComplicationCatalog,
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
      title: studioComplicationSlotLabel(slot, s.localeName),
      items: items,
      currentValue: currentValue,
      presentation: presentation,
    );
    if (picked == null) return null;

    final nextMap = Map<String, Map<String, dynamic>>.from(currentMap);
    if (picked.isEmpty) {
      nextMap.remove(slot);
    } else {
      final decoded = jsonDecode(picked);
      if (decoded is Map) {
        nextMap[slot] = Map<String, dynamic>.from(decoded);
      }
    }
    return isKaleido
        ? design.copyWith(kaleidoscopeComplications: nextMap)
        : design.copyWith(photosComplications: nextMap);
  }

  static List<NativeComplicationPickerItem> _fallbackBuiltinPickerItems(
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
}

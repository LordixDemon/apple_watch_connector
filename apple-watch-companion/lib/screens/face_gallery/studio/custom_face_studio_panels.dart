import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/custom_face_packager.dart';
import '../../../services/custom_face_video_service.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import 'custom_face_stage_preview.dart';
import 'studio_color_picker_sheet.dart';
import 'studio_pigment_picker_sheet.dart';

/// Palette of curated Apple Watch studio colors for backdrops, bezels & layers.
const List<Color> kStudioPaletteColors = [
  Color(0xFF000000),
  Color(0xFF07111E),
  Color(0xFF152944),
  Color(0xFF1D2028),
  Color(0xFF2B1354),
  Color(0xFF211C13),
  Color(0xFFFFFFFF),
  Color(0xFFE5C17B),
  Color(0xFFFF6B1A),
  Color(0xFFFF3B47),
  Color(0xFFFF2E97),
  Color(0xFFFFDC3C),
  Color(0xFF00F0FF),
  Color(0xFF30D158),
  Color(0xFF4F8DFF),
  Color(0xFFAC7DFF),
];

/// Reusable horizontal color swatch strip with full 16.7M HSV + HEX wheel button.
class StudioColorStrip extends StatelessWidget {
  final String label;
  final int? selectedColorValue;
  final ValueChanged<int> onSelect;
  final VoidCallback? onClear;

  const StudioColorStrip({
    super.key,
    required this.label,
    required this.selectedColorValue,
    required this.onSelect,
    this.onClear,
  });

  @override
  Widget build(BuildContext context) {
    final hasCustom =
        selectedColorValue != null &&
        !kStudioPaletteColors.any((c) => c.toARGB32() == selectedColorValue);

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  label,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              if (onClear != null && selectedColorValue != null)
                GestureDetector(
                  onTap: onClear,
                  child: const Text(
                    '×',
                    style: TextStyle(
                      color: IosColors.systemOrange,
                      fontSize: 15,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
            ],
          ),
          const SizedBox(height: 8),
          SizedBox(
            height: 34,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: kStudioPaletteColors.length + 1,
              separatorBuilder: (_, _) => const SizedBox(width: 8),
              itemBuilder: (ctx, index) {
                if (index == 0) {
                  return GestureDetector(
                    onTap: () async {
                      final picked = await showStudioColorPickerSheet(
                        ctx,
                        title: label,
                        initialColorValue: selectedColorValue ?? 0xFFFF6B1A,
                      );
                      if (picked != null) onSelect(picked);
                    },
                    child: Container(
                      width: 30,
                      height: 30,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        gradient: const SweepGradient(
                          colors: [
                            Color(0xFFFF3B30),
                            Color(0xFFFFCC00),
                            Color(0xFF30D158),
                            Color(0xFF00F0FF),
                            Color(0xFF0A84FF),
                            Color(0xFFBF5AF2),
                            Color(0xFFFF3B30),
                          ],
                        ),
                        border: Border.all(
                          color: hasCustom
                              ? IosColors.systemOrange
                              : const Color(0x88FFFFFF),
                          width: hasCustom ? 2.5 : 1.2,
                        ),
                      ),
                      child: Center(
                        child: Container(
                          width: 14,
                          height: 14,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            color: hasCustom
                                ? Color(selectedColorValue!)
                                : const Color(0xCC111116),
                          ),
                          child: hasCustom
                              ? null
                              : const Icon(
                                  CupertinoIcons.eyedropper,
                                  size: 9,
                                  color: Color(0xFFFFFFFF),
                                ),
                        ),
                      ),
                    ),
                  );
                }
                final color = kStudioPaletteColors[index - 1];
                final argb = color.toARGB32();
                final active = argb == selectedColorValue;
                return GestureDetector(
                  onTap: () => onSelect(argb),
                  child: Container(
                    width: 30,
                    height: 30,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      color: color,
                      border: Border.all(
                        color: active
                            ? IosColors.systemOrange
                            : const Color(0x55FFFFFF),
                        width: active ? 2.5 : 1.0,
                      ),
                    ),
                    child: active
                        ? Icon(
                            CupertinoIcons.checkmark_alt,
                            size: 16,
                            color: color.computeLuminance() > 0.5
                                ? const Color(0xFF000000)
                                : const Color(0xFFFFFFFF),
                          )
                        : null,
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

/// Reusable labeled slider row inside a dark Studio card.
class StudioSliderRow extends StatelessWidget {
  final String label;
  final double value;
  final double min;
  final double max;
  final String? valueLabel;
  final ValueChanged<double> onChanged;
  final ValueChanged<double>? onChangeStart;
  final ValueChanged<double>? onChangeEnd;

  const StudioSliderRow({
    super.key,
    required this.label,
    required this.value,
    required this.min,
    required this.max,
    this.valueLabel,
    required this.onChanged,
    this.onChangeStart,
    this.onChangeEnd,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 6, 16, 4),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  label,
                  style: const TextStyle(color: IosColors.label, fontSize: 14),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
              if (valueLabel != null) ...[
                const SizedBox(width: 8),
                Text(
                  valueLabel!,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
              ],
            ],
          ),
          SizedBox(
            width: double.infinity,
            child: CupertinoSlider(
              value: value.clamp(min, max),
              min: min,
              max: max,
              activeColor: IosColors.systemOrange,
              onChangeStart: onChangeStart,
              onChanged: onChanged,
              onChangeEnd: onChangeEnd,
            ),
          ),
        ],
      ),
    );
  }
}

/// Reusable horizontal pill selector.
class StudioPillStrip<T> extends StatelessWidget {
  final String? title;
  final List<({T value, String label, IconData? icon})> items;
  final T selected;
  final ValueChanged<T> onSelect;

  const StudioPillStrip({
    super.key,
    this.title,
    required this.items,
    required this.selected,
    required this.onSelect,
  });

  @override
  Widget build(BuildContext context) {
    final textScale = MediaQuery.textScalerOf(context).scale(1.0);
    final pillHeight = (36.0 * textScale).clamp(36.0, 64.0);
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 6),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (title != null) ...[
            Text(
              title!,
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
                fontWeight: FontWeight.w600,
              ),
            ),
            const SizedBox(height: 8),
          ],
          SizedBox(
            height: pillHeight,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: items.length,
              separatorBuilder: (_, _) => const SizedBox(width: 8),
              itemBuilder: (_, idx) {
                final item = items[idx];
                final active = item.value == selected;
                return GestureDetector(
                  onTap: () => onSelect(item.value),
                  child: Container(
                    alignment: Alignment.center,
                    padding: const EdgeInsets.symmetric(
                      horizontal: 12,
                      vertical: 5,
                    ),
                    decoration: BoxDecoration(
                      color: active
                          ? IosColors.systemOrange
                          : IosColors.tertiarySystemBackground,
                      borderRadius: BorderRadius.circular(18),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (item.icon != null) ...[
                          Icon(
                            item.icon,
                            size: 14,
                            color: active
                                ? const Color(0xFF000000)
                                : IosColors.label,
                          ),
                          const SizedBox(width: 5),
                        ],
                        Text(
                          item.label,
                          style: TextStyle(
                            color: active
                                ? const Color(0xFF000000)
                                : IosColors.label,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ],
                    ),
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

/// Tab 0: Curated Pro Presets (12) + Surprise Me + Remix `.watchface` + Saved Drafts.
class StudioPresetsPanel extends StatelessWidget {
  final CustomFaceDesign current;
  final List<CustomFaceDesign> presets;
  final List<CustomFaceDesign> savedDrafts;
  final bool importingRemix;
  final VoidCallback onSurpriseMe;
  final VoidCallback onRemixImport;
  final ValueChanged<CustomFaceDesign> onApplyPreset;
  final ValueChanged<CustomFaceDesign> onOpenDraft;
  final ValueChanged<String> onDeleteDraft;

  const StudioPresetsPanel({
    super.key,
    required this.current,
    required this.presets,
    required this.savedDrafts,
    required this.importingRemix,
    required this.onSurpriseMe,
    required this.onRemixImport,
    required this.onApplyPreset,
    required this.onOpenDraft,
    required this.onDeleteDraft,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
          child: Row(
            children: [
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 10,
                  ),
                  onPressed: onSurpriseMe,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      const Icon(
                        CupertinoIcons.shuffle,
                        size: 15,
                        color: IosColors.systemOrange,
                      ),
                      const SizedBox(width: 6),
                      Flexible(
                        child: Text(
                          s.customFaceSurpriseMe,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 10,
                  ),
                  onPressed: importingRemix ? null : onRemixImport,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      if (importingRemix)
                        const CupertinoActivityIndicator(radius: 8)
                      else
                        const Icon(
                          CupertinoIcons.tray_arrow_down,
                          size: 15,
                          color: IosColors.systemOrange,
                        ),
                      const SizedBox(width: 6),
                      Flexible(
                        child: Text(
                          s.customFaceRemixImport,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 6, 16, 8),
          child: Text(
            s.customFaceTabPresets,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 12,
              fontWeight: FontWeight.w600,
            ),
          ),
        ),
        SizedBox(
          height: (84.0 + 36.0 * MediaQuery.textScalerOf(context).scale(1.0))
              .clamp(120.0, 180.0),
          child: ListView.separated(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 16),
            itemCount: presets.length,
            separatorBuilder: (_, _) => const SizedBox(width: 12),
            itemBuilder: (_, idx) {
              final preset = presets[idx];
              final isCurrent = preset.id == current.id;
              return GestureDetector(
                onTap: () => onApplyPreset(preset),
                child: SizedBox(
                  width: 78,
                  child: Column(
                    children: [
                      CustomFaceMiniPreview(
                        design: preset,
                        width: 60,
                        selected: isCurrent,
                      ),
                      const SizedBox(height: 6),
                      Text(
                        preset.name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        textAlign: TextAlign.center,
                        style: TextStyle(
                          color: isCurrent
                              ? IosColors.systemOrange
                              : IosColors.label,
                          fontSize: 11,
                          fontWeight: FontWeight.w500,
                        ),
                      ),
                    ],
                  ),
                ),
              );
            },
          ),
        ),
        if (savedDrafts.isNotEmpty) ...[
          IosListSection(
            header: s.customFaceSavedDrafts,
            children: [
              for (final draft in savedDrafts)
                IosListTile(
                  title: draft.name,
                  subtitle: _draftSubtitle(draft, s),
                  leading: CustomFaceMiniPreview(
                    design: draft,
                    width: 34,
                    selected: draft.id == current.id,
                  ),
                  trailing: CupertinoButton(
                    padding: EdgeInsets.zero,
                    minimumSize: const Size(32, 32),
                    onPressed: () => onDeleteDraft(draft.id),
                    child: const Icon(
                      CupertinoIcons.trash,
                      size: 18,
                      color: IosColors.systemRed,
                    ),
                  ),
                  onTap: () => onOpenDraft(draft),
                ),
            ],
          ),
        ],
      ],
    );
  }

  String _draftSubtitle(CustomFaceDesign draft, AppLocalizations s) {
    if (draft.engine == CustomFaceEngine.kaleidoscopeStudio) {
      return s.customFaceEngineKaleidoscope;
    }
    final tags = <String>[s.customFaceEnginePhotos3d];
    if (draft.hasForegroundDepthLayer) tags.add('3D');
    if (draft.hasMotionVideo) tags.add('Live');
    if (draft.totalSlideCount > 1) tags.add('${draft.totalSlideCount}×');
    return tags.join(' · ');
  }
}

/// Tab 1: Backdrop (User Photo + Auto-Theme + 3D Depth Brush + Live Motion Video
/// + 18 Studio Canvases + 3-Color Gradients + Blur/Grain/Saturation + AOD).
class StudioBackdropPanel extends StatelessWidget {
  final CustomFaceDesign design;
  final ui.Image? userPhoto;
  final bool pickingPhoto;
  final bool autoTheming;
  final bool encodingMotion;
  final bool brushMode;
  final bool brushErasing;
  final double brushRadius;
  final VoidCallback onPickPhoto;
  final VoidCallback onAutoTheme;
  final ValueChanged<bool> onSetBrushMode;
  final ValueChanged<bool> onSetBrushErasing;
  final ValueChanged<double> onSetBrushRadius;
  final VoidCallback onUndoBrushStroke;
  final VoidCallback onClearBrushStrokes;
  final VoidCallback onImportMotionVideo;
  final VoidCallback onGenerateProceduralMotion;
  final VoidCallback onRemoveMotionClip;
  final ValueChanged<CustomFaceDesign> onChange;
  final VoidCallback? onContinuousStart;
  final ValueChanged<CustomFaceDesign>? onContinuousChange;
  final VoidCallback? onContinuousEnd;

  const StudioBackdropPanel({
    super.key,
    required this.design,
    required this.userPhoto,
    required this.pickingPhoto,
    required this.autoTheming,
    required this.encodingMotion,
    required this.brushMode,
    required this.brushErasing,
    required this.brushRadius,
    required this.onPickPhoto,
    required this.onAutoTheme,
    required this.onSetBrushMode,
    required this.onSetBrushErasing,
    required this.onSetBrushRadius,
    required this.onUndoBrushStroke,
    required this.onClearBrushStrokes,
    required this.onImportMotionVideo,
    required this.onGenerateProceduralMotion,
    required this.onRemoveMotionClip,
    required this.onChange,
    this.onContinuousStart,
    this.onContinuousChange,
    this.onContinuousEnd,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final isPhotos = design.engine == CustomFaceEngine.photosStudio;
    final hasPhoto =
        design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null;

    final kinds = [
      (
        value: CustomBackgroundKind.topographic,
        label: ru ? 'Топография' : 'Topographic',
        icon: CupertinoIcons.map,
      ),
      (
        value: CustomBackgroundKind.guilloche,
        label: ru ? 'Гильоше' : 'Guilloché',
        icon: CupertinoIcons.sun_max,
      ),
      (
        value: CustomBackgroundKind.meteorite,
        label: ru ? 'Метеорит' : 'Meteorite',
        icon: CupertinoIcons.hexagon,
      ),
      (
        value: CustomBackgroundKind.damascus,
        label: ru ? 'Дамаск' : 'Damascus',
        icon: CupertinoIcons.waveform_path,
      ),
      (
        value: CustomBackgroundKind.clousDeParis,
        label: ru ? 'Пирамидки' : 'Clous de Paris',
        icon: CupertinoIcons.square_grid_4x3_fill,
      ),
      (
        value: CustomBackgroundKind.aurora,
        label: ru ? 'Сияние' : 'Aurora',
        icon: CupertinoIcons.wind,
      ),
      (
        value: CustomBackgroundKind.carbonFiber,
        label: ru ? 'Карбон' : 'Carbon',
        icon: CupertinoIcons.square_grid_3x2,
      ),
      (
        value: CustomBackgroundKind.brushedTitanium,
        label: ru ? 'Титан' : 'Titanium',
        icon: CupertinoIcons.layers_alt,
      ),
      (
        value: CustomBackgroundKind.cyberGrid,
        label: ru ? 'Кибер-сетка' : 'Cyber Grid',
        icon: CupertinoIcons.sparkles,
      ),
      (
        value: CustomBackgroundKind.circuitPcb,
        label: ru ? 'Микросхема' : 'Circuit PCB',
        icon: CupertinoIcons.rectangle_on_rectangle,
      ),
      (
        value: CustomBackgroundKind.matrix,
        label: ru ? 'Матрица' : 'Matrix',
        icon: CupertinoIcons.chevron_left_slash_chevron_right,
      ),
      (
        value: CustomBackgroundKind.nebula,
        label: ru ? 'Космос' : 'Nebula',
        icon: CupertinoIcons.moon_stars,
      ),
      (
        value: CustomBackgroundKind.liquidGlass,
        label: ru ? 'Стекло' : 'Liquid Glass',
        icon: CupertinoIcons.drop,
      ),
      (
        value: CustomBackgroundKind.marble,
        label: ru ? 'Мрамор' : 'Marble',
        icon: CupertinoIcons.cloud,
      ),
      (
        value: CustomBackgroundKind.radialGradient,
        label: ru ? 'Радиальный' : 'Radial',
        icon: CupertinoIcons.circle_fill,
      ),
      (
        value: CustomBackgroundKind.linearGradient,
        label: ru ? 'Градиент' : 'Gradient',
        icon: CupertinoIcons.slider_horizontal_3,
      ),
      (
        value: CustomBackgroundKind.solid,
        label: 'OLED',
        icon: CupertinoIcons.square_fill,
      ),
      (
        value: CustomBackgroundKind.photo,
        label: ru ? 'Моё фото' : 'Photo',
        icon: CupertinoIcons.photo,
      ),
    ];

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        // Photo + Auto-Theme Row
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 4),
          child: Row(
            children: [
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 10,
                    horizontal: 12,
                  ),
                  onPressed: pickingPhoto ? null : onPickPhoto,
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      if (pickingPhoto)
                        const CupertinoActivityIndicator(radius: 8)
                      else
                        const Icon(
                          CupertinoIcons.photo_on_rectangle,
                          size: 17,
                          color: IosColors.systemOrange,
                        ),
                      const SizedBox(width: 6),
                      Flexible(
                        child: Text(
                          s.customFacePickPhoto,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.label,
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              if (userPhoto != null) ...[
                const SizedBox(width: 8),
                Expanded(
                  child: CupertinoButton(
                    color: IosColors.secondarySystemBackground,
                    padding: const EdgeInsets.symmetric(
                      vertical: 10,
                      horizontal: 10,
                    ),
                    onPressed: autoTheming ? null : onAutoTheme,
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        if (autoTheming)
                          const CupertinoActivityIndicator(radius: 8)
                        else
                          const Icon(
                            CupertinoIcons.wand_stars,
                            size: 16,
                            color: IosColors.systemOrange,
                          ),
                        const SizedBox(width: 6),
                        Flexible(
                          child: Text(
                            s.customFaceAutoTheme,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              color: IosColors.systemOrange,
                              fontSize: 13,
                              fontWeight: FontWeight.w600,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ],
          ),
        ),

        // 3D Photo Depth Brush Card (active when user has a Photo on Photos Studio!)
        if (hasPhoto && isPhotos)
          Container(
            margin: const EdgeInsets.fromLTRB(16, 8, 16, 4),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(14),
              border: Border.all(
                color: brushMode
                    ? IosColors.systemOrange
                    : const Color(0x33FFFFFF),
                width: brushMode ? 1.4 : 0.6,
              ),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(
                      CupertinoIcons.paintbrush_fill,
                      size: 16,
                      color: IosColors.systemOrange,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        s.customFaceDepthBrush,
                        style: const TextStyle(
                          color: IosColors.label,
                          fontSize: 14,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    CupertinoSwitch(
                      value: brushMode,
                      activeTrackColor: IosColors.systemOrange,
                      onChanged: onSetBrushMode,
                    ),
                  ],
                ),
                const SizedBox(height: 4),
                Text(
                  s.customFaceBrushHint,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 12,
                  ),
                ),
                if (brushMode || design.depthBrushStrokes.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 6,
                    children: [
                      _TogglePill(
                        label: ru ? 'Кисть 3D' : '3D Brush',
                        active: brushMode && !brushErasing,
                        onTap: () {
                          onSetBrushMode(true);
                          onSetBrushErasing(false);
                        },
                      ),
                      _TogglePill(
                        label: s.customFaceBrushErase,
                        active: brushMode && brushErasing,
                        onTap: () {
                          onSetBrushMode(true);
                          onSetBrushErasing(true);
                        },
                      ),
                      if (design.depthBrushStrokes.isNotEmpty)
                        _TogglePill(
                          label: s.customFaceUndo,
                          active: false,
                          onTap: onUndoBrushStroke,
                        ),
                      if (design.depthBrushStrokes.isNotEmpty)
                        _TogglePill(
                          label: s.customFaceBrushClear,
                          active: false,
                          onTap: onClearBrushStrokes,
                        ),
                    ],
                  ),
                  if (brushMode)
                    StudioSliderRow(
                      label: ru ? 'Размер кисти' : 'Brush Size',
                      value: brushRadius,
                      min: 0.025,
                      max: 0.16,
                      valueLabel: '${(brushRadius * 100).round()}%',
                      onChanged: onSetBrushRadius,
                    ),
                ],
              ],
            ),
          ),

        // Live Motion Animation on Wrist Raise Card (watchOS 26.2 videoInfo!)
        if (isPhotos)
          Container(
            margin: const EdgeInsets.fromLTRB(16, 8, 16, 4),
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(14),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(
                      CupertinoIcons.play_circle_fill,
                      size: 16,
                      color: IosColors.systemOrange,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        s.customFaceMotionLive,
                        style: const TextStyle(
                          color: IosColors.label,
                          fontSize: 14,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    if (design.hasMotionVideo)
                      CupertinoButton(
                        padding: EdgeInsets.zero,
                        minimumSize: const Size(28, 28),
                        onPressed: onRemoveMotionClip,
                        child: const Icon(
                          CupertinoIcons.xmark_circle_fill,
                          size: 18,
                          color: IosColors.systemRed,
                        ),
                      ),
                  ],
                ),
                if (design.hasMotionVideo)
                  Padding(
                    padding: const EdgeInsets.only(top: 4, bottom: 8),
                    child: Text(
                      '${s.customFaceMotionActive} · '
                      '${design.motionClip!.durationSec.toStringAsFixed(1)}s · '
                      '${design.motionClip!.width}×${design.motionClip!.height}',
                      style: const TextStyle(
                        color: IosColors.systemGreen,
                        fontSize: 12,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  )
                else
                  const SizedBox(height: 8),
                Row(
                  children: [
                    Expanded(
                      child: CupertinoButton(
                        color: IosColors.tertiarySystemBackground,
                        padding: const EdgeInsets.symmetric(
                          vertical: 8,
                          horizontal: 8,
                        ),
                        onPressed: encodingMotion ? null : onImportMotionVideo,
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            if (encodingMotion)
                              const CupertinoActivityIndicator(radius: 8)
                            else
                              const Icon(
                                CupertinoIcons.film,
                                size: 15,
                                color: IosColors.systemOrange,
                              ),
                            const SizedBox(width: 5),
                            Flexible(
                              child: Text(
                                s.customFaceMotionImportVideo,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  color: IosColors.label,
                                  fontSize: 12,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                    if (CustomFaceVideoService.supportsHardwareEncoding) ...[
                      const SizedBox(width: 8),
                      Expanded(
                        child: CupertinoButton(
                          color: IosColors.tertiarySystemBackground,
                          padding: const EdgeInsets.symmetric(
                            vertical: 8,
                            horizontal: 8,
                          ),
                          onPressed: encodingMotion
                              ? null
                              : onGenerateProceduralMotion,
                          child: Row(
                            mainAxisAlignment: MainAxisAlignment.center,
                            children: [
                              const Icon(
                                CupertinoIcons.sparkles,
                                size: 15,
                                color: IosColors.systemOrange,
                              ),
                              const SizedBox(width: 5),
                              Flexible(
                                child: Text(
                                  s.customFaceMotionGenerate,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(
                                    color: IosColors.systemOrange,
                                    fontSize: 12,
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ],
            ),
          ),

        StudioPillStrip<CustomBackgroundKind>(
          title: ru ? 'Стиль фона (18)' : 'Canvas Style (18)',
          items: kinds,
          selected: design.backgroundKind,
          onSelect: (k) => onChange(design.copyWith(backgroundKind: k)),
        ),

        if (hasPhoto) ...[
          StudioSliderRow(
            label: ru ? 'Масштаб фото' : 'Photo Zoom',
            value: design.photoZoom,
            min: 1.0,
            max: 4.0,
            valueLabel: '${design.photoZoom.toStringAsFixed(1)}×',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) =>
                (onContinuousChange ?? onChange)(design.copyWith(photoZoom: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
        ] else ...[
          StudioColorStrip(
            label: ru ? 'Основной цвет' : 'Primary Color',
            selectedColorValue: design.primaryColorValue,
            onSelect: (c) => onChange(design.copyWith(primaryColorValue: c)),
          ),
          if (design.backgroundKind != CustomBackgroundKind.solid)
            StudioColorStrip(
              label: ru ? 'Второй цвет' : 'Secondary Color',
              selectedColorValue: design.secondaryColorValue,
              onSelect: (c) =>
                  onChange(design.copyWith(secondaryColorValue: c)),
            ),
          if (design.backgroundKind == CustomBackgroundKind.linearGradient ||
              design.backgroundKind == CustomBackgroundKind.radialGradient ||
              design.backgroundKind == CustomBackgroundKind.aurora ||
              design.backgroundKind == CustomBackgroundKind.liquidGlass)
            StudioColorStrip(
              label: ru ? 'Третий цвет (опц.)' : '3rd Stop Color (Opt.)',
              selectedColorValue: design.tertiaryColorValue,
              onSelect: (c) => onChange(design.copyWith(tertiaryColorValue: c)),
              onClear: () =>
                  onChange(design.copyWith(clearTertiaryColor: true)),
            ),
          if (design.backgroundKind != CustomBackgroundKind.solid &&
              design.backgroundKind != CustomBackgroundKind.linearGradient &&
              design.backgroundKind != CustomBackgroundKind.radialGradient)
            StudioColorStrip(
              label: ru ? 'Акцент' : 'Accent Glow',
              selectedColorValue: design.accentColorValue,
              onSelect: (c) => onChange(design.copyWith(accentColorValue: c)),
            ),
          if (design.backgroundKind == CustomBackgroundKind.linearGradient)
            StudioSliderRow(
              label: ru ? 'Угол градиента' : 'Gradient Angle',
              value: design.gradientAngleDeg,
              min: 0,
              max: 359,
              valueLabel: '${design.gradientAngleDeg.round()}°',
              onChangeStart: (_) => onContinuousStart?.call(),
              onChanged: (v) => (onContinuousChange ?? onChange)(
                design.copyWith(gradientAngleDeg: v),
              ),
              onChangeEnd: (_) => onContinuousEnd?.call(),
            ),
        ],

        // Grading, Post-FX & Always-On Display Brightness
        StudioSliderRow(
          label: ru ? 'Яркость' : 'Brightness',
          value: design.brightness,
          min: -0.35,
          max: 0.35,
          valueLabel: '${(design.brightness * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(brightness: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Контраст' : 'Contrast',
          value: design.contrast,
          min: 0.65,
          max: 1.45,
          valueLabel: '${(design.contrast * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(contrast: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Насыщенность' : 'Saturation',
          value: design.saturation,
          min: 0.0,
          max: 1.75,
          valueLabel: '${(design.saturation * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(saturation: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Размытие (Боке)' : 'Background Blur',
          value: design.blurAmount,
          min: 0.0,
          max: 10.0,
          valueLabel: design.blurAmount <= 0.1
              ? (ru ? 'Выкл' : 'Off')
              : design.blurAmount.toStringAsFixed(1),
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(blurAmount: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Плёночное зерно' : 'Film Grain',
          value: design.filmGrain,
          min: 0.0,
          max: 0.45,
          valueLabel: '${(design.filmGrain * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(filmGrain: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Виньетка' : 'Vignette',
          value: design.vignette,
          min: 0.0,
          max: 0.85,
          valueLabel: '${(design.vignette * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) =>
              (onContinuousChange ?? onChange)(design.copyWith(vignette: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        if (isPhotos) ...[
          StudioSliderRow(
            label: ru ? 'Затемнение под часами' : 'Clock Contrast Scrim',
            value: design.timeScrim,
            min: 0.0,
            max: 0.75,
            valueLabel: '${(design.timeScrim * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) =>
                (onContinuousChange ?? onChange)(design.copyWith(timeScrim: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: s.customFaceAotBrightness,
            value: design.aotBrightness,
            min: 0.0,
            max: 1.0,
            valueLabel: '${(design.aotBrightness * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => (onContinuousChange ?? onChange)(
              design.copyWith(aotBrightness: v),
            ),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
        ],
      ],
    );
  }
}

/// Tab 2: 13 Watch Bezels, Complication Frame Pods, PNG Stickers, 24 Emblems,
/// Curved/Outlined Text, and Full Layer Stack (Z-order, Visibility, Duplicate)!
class StudioLayersPanel extends StatelessWidget {
  final CustomFaceDesign design;
  final String? selectedLayerId;
  final bool pickingSticker;
  final ValueChanged<String?> onSelectLayer;
  final ValueChanged<CustomFaceDesign> onChange;
  final VoidCallback? onContinuousStart;
  final ValueChanged<CustomFaceDesign>? onContinuousChange;
  final VoidCallback? onContinuousEnd;
  final VoidCallback onAddSticker;
  final VoidCallback onAddEmblem;
  final VoidCallback onAddText;

  const StudioLayersPanel({
    super.key,
    required this.design,
    required this.selectedLayerId,
    required this.pickingSticker,
    required this.onSelectLayer,
    required this.onChange,
    this.onContinuousStart,
    this.onContinuousChange,
    this.onContinuousEnd,
    required this.onAddSticker,
    required this.onAddEmblem,
    required this.onAddText,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final isPhotos = design.engine == CustomFaceEngine.photosStudio;

    final bezels = [
      (value: CustomBezelKind.none, label: ru ? 'Нет' : 'None', icon: null),
      (
        value: CustomBezelKind.compassBezel,
        label: ru ? 'Компас' : 'Compass',
        icon: CupertinoIcons.compass,
      ),
      (
        value: CustomBezelKind.analogTicks,
        label: ru ? 'Шкала' : 'Dial Ticks',
        icon: CupertinoIcons.clock,
      ),
      (
        value: CustomBezelKind.romanDial,
        label: ru ? 'Римские' : 'Roman',
        icon: CupertinoIcons.textformat_abc,
      ),
      (
        value: CustomBezelKind.californiaDial,
        label: ru ? 'Калифорния' : 'California',
        icon: CupertinoIcons.time,
      ),
      (
        value: CustomBezelKind.racingArabic,
        label: ru ? 'Гонки' : 'Racing',
        icon: CupertinoIcons.speedometer,
      ),
      (
        value: CustomBezelKind.tachymeter,
        label: ru ? 'Тахиметр' : 'Tachymeter',
        icon: CupertinoIcons.gauge,
      ),
      (
        value: CustomBezelKind.diverBezel,
        label: ru ? 'Дайвер' : 'Diver',
        icon: CupertinoIcons.triangle_fill,
      ),
      (
        value: CustomBezelKind.aviationHud,
        label: ru ? 'Авиация' : 'Aviation',
        icon: CupertinoIcons.airplane,
      ),
      (
        value: CustomBezelKind.worldCities,
        label: ru ? 'Города мира' : 'World Cities',
        icon: CupertinoIcons.globe,
      ),
      (
        value: CustomBezelKind.luxuryRim,
        label: ru ? 'Люкс' : 'Luxury Rim',
        icon: CupertinoIcons.rectangle,
      ),
      (
        value: CustomBezelKind.hudBrackets,
        label: 'HUD',
        icon: CupertinoIcons.viewfinder,
      ),
      (
        value: CustomBezelKind.neonFrame,
        label: ru ? 'Неон' : 'Neon Edge',
        icon: CupertinoIcons.sparkles,
      ),
    ];

    final pods = [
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
    ];

    CustomStickerLayer? selectedSticker;
    for (final st in design.stickerLayers) {
      if (st.id == selectedLayerId) selectedSticker = st;
    }
    CustomEmblemLayer? selectedEmblem;
    for (final e in design.emblemLayers) {
      if (e.id == selectedLayerId) selectedEmblem = e;
    }
    CustomTextLayer? selectedText;
    for (final t in design.textLayers) {
      if (t.id == selectedLayerId) selectedText = t;
    }

    final hasAnyLayer =
        design.stickerLayers.isNotEmpty ||
        design.emblemLayers.isNotEmpty ||
        design.textLayers.isNotEmpty;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        StudioPillStrip<CustomBezelKind>(
          title: ru ? 'Безель и рамка (13)' : 'Dial Bezel & Frame (13)',
          items: bezels,
          selected: design.bezelKind,
          onSelect: (k) => onChange(design.copyWith(bezelKind: k)),
        ),
        if (design.bezelKind != CustomBezelKind.none) ...[
          StudioColorStrip(
            label: ru ? 'Цвет безеля' : 'Bezel Color',
            selectedColorValue: design.bezelColorValue,
            onSelect: (c) => onChange(design.copyWith(bezelColorValue: c)),
          ),
          StudioSliderRow(
            label: ru ? 'Прозрачность безеля' : 'Bezel Opacity',
            value: design.bezelOpacity,
            min: 0.2,
            max: 1.0,
            valueLabel: '${(design.bezelOpacity * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => (onContinuousChange ?? onChange)(
              design.copyWith(bezelOpacity: v),
            ),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          if (isPhotos)
            _DepthSwitchRow(
              label: s.customFaceDepthOverClock,
              value: design.bezelInFrontOfClock,
              onChanged: (v) =>
                  onChange(design.copyWith(bezelInFrontOfClock: v)),
            ),
        ],

        // Complication Frame Pods aligned directly to WatchOS 26.2 Photos slots
        if (isPhotos) ...[
          StudioPillStrip<CustomComplicationPodStyle>(
            title: s.customFaceComplicationPods,
            items: pods,
            selected: design.complicationPodStyle,
            onSelect: (p) =>
                onChange(design.copyWith(complicationPodStyle: p)),
          ),
          if (design.complicationPodStyle != CustomComplicationPodStyle.none)
            StudioColorStrip(
              label: ru ? 'Цвет рамок виджетов' : 'Pod Accent Color',
              selectedColorValue: design.complicationPodColorValue,
              onSelect: (c) =>
                  onChange(design.copyWith(complicationPodColorValue: c)),
            ),
        ],

        // Quick Add Buttons for PNG Sticker, Emblems & Text
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
          child: Row(
            children: [
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 6,
                  ),
                  onPressed:
                      (!pickingSticker && design.stickerLayers.length < 4)
                          ? onAddSticker
                          : null,
                  child: pickingSticker
                      ? const CupertinoActivityIndicator(radius: 8)
                      : Text(
                          '+ ${s.customFaceAddSticker}',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            color: IosColors.systemOrange,
                            fontSize: 12,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 6,
                  ),
                  onPressed: design.emblemLayers.length < 8
                      ? onAddEmblem
                      : null,
                  child: Text(
                    '+ ${s.customFaceAddEmblem}',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      color: IosColors.systemOrange,
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: CupertinoButton(
                  color: IosColors.secondarySystemBackground,
                  padding: const EdgeInsets.symmetric(
                    vertical: 9,
                    horizontal: 6,
                  ),
                  onPressed: design.textLayers.length < 6 ? onAddText : null,
                  child: Text(
                    '+ ${s.customFaceAddText}',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      color: IosColors.systemOrange,
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),

        // Layer Stack Card (Z-order Up/Down, Eye visibility, Duplicate, Delete)
        if (hasAnyLayer)
          Container(
            margin: const EdgeInsets.fromLTRB(16, 4, 16, 6),
            padding: const EdgeInsets.symmetric(vertical: 6),
            decoration: BoxDecoration(
              color: IosColors.secondarySystemBackground,
              borderRadius: BorderRadius.circular(14),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(14, 4, 14, 4),
                  child: Text(
                    s.customFaceLayerStack,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 11,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ),
                for (var i = 0; i < design.stickerLayers.length; i++)
                  _LayerStackRow(
                    icon: CupertinoIcons.photo_fill,
                    title: design.stickerLayers[i].label,
                    is3d: isPhotos && design.stickerLayers[i].inFrontOfClock,
                    visible: design.stickerLayers[i].visible,
                    selected: design.stickerLayers[i].id == selectedLayerId,
                    canMoveUp: i > 0,
                    canMoveDown: i < design.stickerLayers.length - 1,
                    onTap: () => onSelectLayer(
                      design.stickerLayers[i].id == selectedLayerId
                          ? null
                          : design.stickerLayers[i].id,
                    ),
                    onToggleVisible: () {
                      final next = [...design.stickerLayers];
                      next[i] = next[i].copyWith(visible: !next[i].visible);
                      onChange(design.copyWith(stickerLayers: next));
                    },
                    onMoveUp: () => onChange(
                      design.copyWith(
                        stickerLayers: _swap(design.stickerLayers, i, i - 1),
                      ),
                    ),
                    onMoveDown: () => onChange(
                      design.copyWith(
                        stickerLayers: _swap(design.stickerLayers, i, i + 1),
                      ),
                    ),
                    onDuplicate: design.stickerLayers.length < 4
                        ? () {
                            final src = design.stickerLayers[i];
                            final copy = src.copyWith(
                              id: 'stk-${DateTime.now().microsecondsSinceEpoch}',
                              x: (src.x + 0.05).clamp(0.08, 0.92),
                              y: (src.y + 0.05).clamp(0.08, 0.92),
                            );
                            onChange(
                              design.copyWith(
                                stickerLayers: [...design.stickerLayers, copy],
                              ),
                            );
                            onSelectLayer(copy.id);
                          }
                        : null,
                  ),
                for (var i = 0; i < design.emblemLayers.length; i++)
                  _LayerStackRow(
                    icon: CupertinoIcons.star_fill,
                    title: _emblemLabel(design.emblemLayers[i].shape, ru),
                    is3d: isPhotos && design.emblemLayers[i].inFrontOfClock,
                    visible: design.emblemLayers[i].visible,
                    selected: design.emblemLayers[i].id == selectedLayerId,
                    canMoveUp: i > 0,
                    canMoveDown: i < design.emblemLayers.length - 1,
                    onTap: () => onSelectLayer(
                      design.emblemLayers[i].id == selectedLayerId
                          ? null
                          : design.emblemLayers[i].id,
                    ),
                    onToggleVisible: () {
                      final next = [...design.emblemLayers];
                      next[i] = next[i].copyWith(visible: !next[i].visible);
                      onChange(design.copyWith(emblemLayers: next));
                    },
                    onMoveUp: () => onChange(
                      design.copyWith(
                        emblemLayers: _swap(design.emblemLayers, i, i - 1),
                      ),
                    ),
                    onMoveDown: () => onChange(
                      design.copyWith(
                        emblemLayers: _swap(design.emblemLayers, i, i + 1),
                      ),
                    ),
                    onDuplicate: design.emblemLayers.length < 8
                        ? () {
                            final src = design.emblemLayers[i];
                            final copy = src.copyWith(
                              id: 'emb-${DateTime.now().microsecondsSinceEpoch}',
                              x: (src.x + 0.05).clamp(0.08, 0.92),
                              y: (src.y + 0.05).clamp(0.08, 0.92),
                            );
                            onChange(
                              design.copyWith(
                                emblemLayers: [...design.emblemLayers, copy],
                              ),
                            );
                            onSelectLayer(copy.id);
                          }
                        : null,
                  ),
                for (var i = 0; i < design.textLayers.length; i++)
                  _LayerStackRow(
                    icon: CupertinoIcons.textformat,
                    title:
                        '“${design.textLayers[i].text.isEmpty ? 'Text' : design.textLayers[i].text}”',
                    is3d: isPhotos && design.textLayers[i].inFrontOfClock,
                    visible: design.textLayers[i].visible,
                    selected: design.textLayers[i].id == selectedLayerId,
                    canMoveUp: i > 0,
                    canMoveDown: i < design.textLayers.length - 1,
                    onTap: () => onSelectLayer(
                      design.textLayers[i].id == selectedLayerId
                          ? null
                          : design.textLayers[i].id,
                    ),
                    onToggleVisible: () {
                      final next = [...design.textLayers];
                      next[i] = next[i].copyWith(visible: !next[i].visible);
                      onChange(design.copyWith(textLayers: next));
                    },
                    onMoveUp: () => onChange(
                      design.copyWith(
                        textLayers: _swap(design.textLayers, i, i - 1),
                      ),
                    ),
                    onMoveDown: () => onChange(
                      design.copyWith(
                        textLayers: _swap(design.textLayers, i, i + 1),
                      ),
                    ),
                    onDuplicate: design.textLayers.length < 6
                        ? () {
                            final src = design.textLayers[i];
                            final copy = src.copyWith(
                              id: 'txt-${DateTime.now().microsecondsSinceEpoch}',
                              y: (src.y + 0.08).clamp(0.08, 0.92),
                            );
                            onChange(
                              design.copyWith(
                                textLayers: [...design.textLayers, copy],
                              ),
                            );
                            onSelectLayer(copy.id);
                          }
                        : null,
                  ),
              ],
            ),
          ),

        if (selectedSticker != null)
          _StickerEditorCard(
            sticker: selectedSticker,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (updated) {
              final next = [
                for (final st in design.stickerLayers)
                  if (st.id == updated.id) updated else st,
              ];
              onChange(design.copyWith(stickerLayers: next));
            },
            onContinuousUpdate: (updated) {
              final next = [
                for (final st in design.stickerLayers)
                  if (st.id == updated.id) updated else st,
              ];
              (onContinuousChange ?? onChange)(
                design.copyWith(stickerLayers: next),
              );
            },
            onDelete: () {
              final next = design.stickerLayers
                  .where((st) => st.id != selectedSticker!.id)
                  .toList();
              onSelectLayer(null);
              onChange(design.copyWith(stickerLayers: next));
            },
          ),

        if (selectedEmblem != null)
          _EmblemEditorCard(
            emblem: selectedEmblem,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (updated) {
              final next = [
                for (final e in design.emblemLayers)
                  if (e.id == updated.id) updated else e,
              ];
              onChange(design.copyWith(emblemLayers: next));
            },
            onContinuousUpdate: (updated) {
              final next = [
                for (final e in design.emblemLayers)
                  if (e.id == updated.id) updated else e,
              ];
              (onContinuousChange ?? onChange)(
                design.copyWith(emblemLayers: next),
              );
            },
            onDelete: () {
              final next = design.emblemLayers
                  .where((e) => e.id != selectedEmblem!.id)
                  .toList();
              onSelectLayer(null);
              onChange(design.copyWith(emblemLayers: next));
            },
          ),

        if (selectedText != null)
          _TextEditorCard(
            layer: selectedText,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (updated) {
              final next = [
                for (final t in design.textLayers)
                  if (t.id == updated.id) updated else t,
              ];
              onChange(design.copyWith(textLayers: next));
            },
            onContinuousUpdate: (updated) {
              final next = [
                for (final t in design.textLayers)
                  if (t.id == updated.id) updated else t,
              ];
              (onContinuousChange ?? onChange)(
                design.copyWith(textLayers: next),
              );
            },
            onDelete: () {
              final next = design.textLayers
                  .where((t) => t.id != selectedText!.id)
                  .toList();
              onSelectLayer(null);
              onChange(design.copyWith(textLayers: next));
            },
          ),
      ],
    );
  }

  static List<T> _swap<T>(List<T> list, int a, int b) {
    final next = [...list];
    final tmp = next[a];
    next[a] = next[b];
    next[b] = tmp;
    return next;
  }

  static String _emblemLabel(CustomEmblemShape shape, bool ru) =>
      switch (shape) {
        CustomEmblemShape.mountainPeak => ru ? 'Горы' : 'Peak',
        CustomEmblemShape.mountainRange => ru ? 'Хребет' : 'Range',
        CustomEmblemShape.compassRose => ru ? 'Компас' : 'Compass',
        CustomEmblemShape.crown => ru ? 'Корона' : 'Crown',
        CustomEmblemShape.lightning => ru ? 'Молния' : 'Bolt',
        CustomEmblemShape.star => ru ? 'Звезда' : 'Star',
        CustomEmblemShape.diamond => ru ? 'Кристалл' : 'Diamond',
        CustomEmblemShape.crescent => ru ? 'Луна' : 'Moon',
        CustomEmblemShape.shield => ru ? 'Щит' : 'Shield',
        CustomEmblemShape.wave => ru ? 'Волна' : 'Wave',
        CustomEmblemShape.ringOrbit => ru ? 'Орбита' : 'Orbit',
        CustomEmblemShape.flame => ru ? 'Пламя' : 'Flame',
        CustomEmblemShape.heart => ru ? 'Сердце' : 'Heart',
        CustomEmblemShape.anchor => ru ? 'Якорь' : 'Anchor',
        CustomEmblemShape.airplane => ru ? 'Самолёт' : 'Plane',
        CustomEmblemShape.steeringWheel => ru ? 'Руль' : 'Wheel',
        CustomEmblemShape.sunburst => ru ? 'Солнце' : 'Sun',
        CustomEmblemShape.hexagon => ru ? 'Гексагон' : 'Hex',
        CustomEmblemShape.infinity => ru ? 'Бесконечность' : 'Infinity',
        CustomEmblemShape.musicNote => ru ? 'Музыка' : 'Music',
        CustomEmblemShape.paw => ru ? 'Лапа' : 'Paw',
        CustomEmblemShape.rocket => ru ? 'Ракета' : 'Rocket',
        CustomEmblemShape.leaf => ru ? 'Лист' : 'Leaf',
        CustomEmblemShape.skull => ru ? 'Череп' : 'Skull',
      };
}

class _LayerStackRow extends StatelessWidget {
  final IconData icon;
  final String title;
  final bool is3d;
  final bool visible;
  final bool selected;
  final bool canMoveUp;
  final bool canMoveDown;
  final VoidCallback onTap;
  final VoidCallback onToggleVisible;
  final VoidCallback onMoveUp;
  final VoidCallback onMoveDown;
  final VoidCallback? onDuplicate;

  const _LayerStackRow({
    required this.icon,
    required this.title,
    required this.is3d,
    required this.visible,
    required this.selected,
    required this.canMoveUp,
    required this.canMoveDown,
    required this.onTap,
    required this.onToggleVisible,
    required this.onMoveUp,
    required this.onMoveDown,
    this.onDuplicate,
  });

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        margin: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
        decoration: BoxDecoration(
          color: selected
              ? const Color(0x33FF9F0A)
              : IosColors.tertiarySystemBackground,
          borderRadius: BorderRadius.circular(10),
          border: Border.all(
            color: selected
                ? IosColors.systemOrange
                : const Color(0x00000000),
          ),
        ),
        child: Row(
          children: [
            Icon(
              icon,
              size: 14,
              color: visible
                  ? (selected ? IosColors.systemOrange : IosColors.label)
                  : IosColors.secondaryLabel,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                is3d ? '$title · 3D' : title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  color: visible ? IosColors.label : IosColors.secondaryLabel,
                  fontSize: 13,
                  fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                ),
              ),
            ),
            CupertinoButton(
              padding: const EdgeInsets.symmetric(horizontal: 4),
              minimumSize: const Size(26, 26),
              onPressed: onToggleVisible,
              child: Icon(
                visible ? CupertinoIcons.eye : CupertinoIcons.eye_slash,
                size: 15,
                color: visible
                    ? IosColors.label
                    : IosColors.secondaryLabel,
              ),
            ),
            if (canMoveUp)
              CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 3),
                minimumSize: const Size(24, 24),
                onPressed: onMoveUp,
                child: const Icon(
                  CupertinoIcons.chevron_up,
                  size: 14,
                  color: IosColors.secondaryLabel,
                ),
              ),
            if (canMoveDown)
              CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 3),
                minimumSize: const Size(24, 24),
                onPressed: onMoveDown,
                child: const Icon(
                  CupertinoIcons.chevron_down,
                  size: 14,
                  color: IosColors.secondaryLabel,
                ),
              ),
            if (onDuplicate != null)
              CupertinoButton(
                padding: const EdgeInsets.symmetric(horizontal: 3),
                minimumSize: const Size(24, 24),
                onPressed: onDuplicate,
                child: const Icon(
                  CupertinoIcons.plus_square_on_square,
                  size: 14,
                  color: IosColors.systemOrange,
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _DepthSwitchRow extends StatelessWidget {
  final String label;
  final bool value;
  final ValueChanged<bool> onChanged;

  const _DepthSwitchRow({
    required this.label,
    required this.value,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 6, 16, 6),
      child: Row(
        children: [
          const Icon(
            CupertinoIcons.layers_fill,
            size: 16,
            color: IosColors.systemOrange,
          ),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              label,
              style: const TextStyle(
                color: IosColors.label,
                fontSize: 14,
                fontWeight: FontWeight.w600,
              ),
            ),
          ),
          CupertinoSwitch(
            value: value,
            activeTrackColor: IosColors.systemOrange,
            onChanged: onChanged,
          ),
        ],
      ),
    );
  }
}

class _StickerEditorCard extends StatelessWidget {
  final CustomStickerLayer sticker;
  final bool isPhotos;
  final bool ru;
  final String depthLabel;
  final String dragHint;
  final ValueChanged<CustomStickerLayer> onUpdate;
  final ValueChanged<CustomStickerLayer> onContinuousUpdate;
  final VoidCallback? onContinuousStart;
  final VoidCallback? onContinuousEnd;
  final VoidCallback onDelete;

  const _StickerEditorCard({
    required this.sticker,
    required this.isPhotos,
    required this.ru,
    required this.depthLabel,
    required this.dragHint,
    required this.onUpdate,
    required this.onContinuousUpdate,
    this.onContinuousStart,
    this.onContinuousEnd,
    required this.onDelete,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      padding: const EdgeInsets.symmetric(vertical: 10),
      decoration: BoxDecoration(
        color: IosColors.secondarySystemBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    dragHint,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                    ),
                  ),
                ),
                CupertinoButton(
                  padding: EdgeInsets.zero,
                  minimumSize: const Size(28, 28),
                  onPressed: onDelete,
                  child: const Icon(
                    CupertinoIcons.trash,
                    size: 18,
                    color: IosColors.systemRed,
                  ),
                ),
              ],
            ),
          ),
          if (isPhotos)
            _DepthSwitchRow(
              label: depthLabel,
              value: sticker.inFrontOfClock,
              onChanged: (v) => onUpdate(sticker.copyWith(inFrontOfClock: v)),
            ),
          if (!sticker.fullCanvas) ...[
            StudioSliderRow(
              label: ru ? 'Размер' : 'Size',
              value: sticker.size,
              min: 0.12,
              max: 0.95,
              valueLabel: '${(sticker.size * 100).round()}%',
              onChangeStart: (_) => onContinuousStart?.call(),
              onChanged: (v) => onContinuousUpdate(sticker.copyWith(size: v)),
              onChangeEnd: (_) => onContinuousEnd?.call(),
            ),
            StudioSliderRow(
              label: ru ? 'Поворот' : 'Rotation',
              value: sticker.rotationDeg,
              min: -180,
              max: 180,
              valueLabel: '${sticker.rotationDeg.round()}°',
              onChangeStart: (_) => onContinuousStart?.call(),
              onChanged: (v) =>
                  onContinuousUpdate(sticker.copyWith(rotationDeg: v)),
              onChangeEnd: (_) => onContinuousEnd?.call(),
            ),
          ],
          StudioSliderRow(
            label: ru ? 'Прозрачность' : 'Opacity',
            value: sticker.opacity,
            min: 0.2,
            max: 1.0,
            valueLabel: '${(sticker.opacity * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => onContinuousUpdate(sticker.copyWith(opacity: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          if (!sticker.fullCanvas)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      ru ? 'Тень' : 'Drop Shadow',
                      style: const TextStyle(
                        color: IosColors.label,
                        fontSize: 14,
                      ),
                    ),
                  ),
                  CupertinoSwitch(
                    value: sticker.dropShadow,
                    activeTrackColor: IosColors.systemOrange,
                    onChanged: (v) =>
                        onUpdate(sticker.copyWith(dropShadow: v)),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

class _EmblemEditorCard extends StatelessWidget {
  final CustomEmblemLayer emblem;
  final bool isPhotos;
  final bool ru;
  final String depthLabel;
  final String dragHint;
  final ValueChanged<CustomEmblemLayer> onUpdate;
  final ValueChanged<CustomEmblemLayer> onContinuousUpdate;
  final VoidCallback? onContinuousStart;
  final VoidCallback? onContinuousEnd;
  final VoidCallback onDelete;

  const _EmblemEditorCard({
    required this.emblem,
    required this.isPhotos,
    required this.ru,
    required this.depthLabel,
    required this.dragHint,
    required this.onUpdate,
    required this.onContinuousUpdate,
    this.onContinuousStart,
    this.onContinuousEnd,
    required this.onDelete,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      padding: const EdgeInsets.symmetric(vertical: 10),
      decoration: BoxDecoration(
        color: IosColors.secondarySystemBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    dragHint,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                    ),
                  ),
                ),
                CupertinoButton(
                  padding: EdgeInsets.zero,
                  minimumSize: const Size(28, 28),
                  onPressed: onDelete,
                  child: const Icon(
                    CupertinoIcons.trash,
                    size: 18,
                    color: IosColors.systemRed,
                  ),
                ),
              ],
            ),
          ),
          StudioPillStrip<CustomEmblemShape>(
            items: [
              for (final shape in CustomEmblemShape.values)
                (
                  value: shape,
                  label: StudioLayersPanel._emblemLabel(shape, ru),
                  icon: null,
                ),
            ],
            selected: emblem.shape,
            onSelect: (s) => onUpdate(emblem.copyWith(shape: s)),
          ),
          if (isPhotos)
            _DepthSwitchRow(
              label: depthLabel,
              value: emblem.inFrontOfClock,
              onChanged: (v) => onUpdate(emblem.copyWith(inFrontOfClock: v)),
            ),
          StudioSliderRow(
            label: ru ? 'Размер' : 'Size',
            value: emblem.size,
            min: 0.12,
            max: 0.92,
            valueLabel: '${(emblem.size * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => onContinuousUpdate(emblem.copyWith(size: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: ru ? 'Поворот' : 'Rotation',
            value: emblem.rotationDeg,
            min: -180,
            max: 180,
            valueLabel: '${emblem.rotationDeg.round()}°',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) =>
                onContinuousUpdate(emblem.copyWith(rotationDeg: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: ru ? 'Прозрачность' : 'Opacity',
            value: emblem.opacity,
            min: 0.2,
            max: 1.0,
            valueLabel: '${(emblem.opacity * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => onContinuousUpdate(emblem.copyWith(opacity: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          StudioColorStrip(
            label: ru ? 'Цвет эмблемы' : 'Emblem Color',
            selectedColorValue: emblem.colorValue,
            onSelect: (c) => onUpdate(emblem.copyWith(colorValue: c)),
          ),
          StudioColorStrip(
            label: ru ? 'Второй тон' : 'Highlight Color',
            selectedColorValue: emblem.secondaryColorValue,
            onSelect: (c) => onUpdate(emblem.copyWith(secondaryColorValue: c)),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    ru ? 'Свечение' : 'Glow',
                    style: const TextStyle(color: IosColors.label, fontSize: 14),
                  ),
                ),
                CupertinoSwitch(
                  value: emblem.glow,
                  activeTrackColor: IosColors.systemOrange,
                  onChanged: (v) => onUpdate(emblem.copyWith(glow: v)),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _TextEditorCard extends StatefulWidget {
  final CustomTextLayer layer;
  final bool isPhotos;
  final bool ru;
  final String depthLabel;
  final String dragHint;
  final ValueChanged<CustomTextLayer> onUpdate;
  final ValueChanged<CustomTextLayer> onContinuousUpdate;
  final VoidCallback? onContinuousStart;
  final VoidCallback? onContinuousEnd;
  final VoidCallback onDelete;

  const _TextEditorCard({
    required this.layer,
    required this.isPhotos,
    required this.ru,
    required this.depthLabel,
    required this.dragHint,
    required this.onUpdate,
    required this.onContinuousUpdate,
    this.onContinuousStart,
    this.onContinuousEnd,
    required this.onDelete,
  });

  @override
  State<_TextEditorCard> createState() => _TextEditorCardState();
}

class _TextEditorCardState extends State<_TextEditorCard> {
  late final TextEditingController _ctrl;

  @override
  void initState() {
    super.initState();
    _ctrl = TextEditingController(text: widget.layer.text);
  }

  @override
  void didUpdateWidget(covariant _TextEditorCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.layer.id != widget.layer.id ||
        _ctrl.text != widget.layer.text) {
      final text = widget.layer.text;
      _ctrl.value = TextEditingValue(
        text: text,
        selection: TextSelection.collapsed(offset: text.length),
      );
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l = widget.layer;
    final ru = widget.ru;
    return Container(
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      padding: const EdgeInsets.symmetric(vertical: 10),
      decoration: BoxDecoration(
        color: IosColors.secondarySystemBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    widget.dragHint,
                    style: const TextStyle(
                      color: IosColors.secondaryLabel,
                      fontSize: 12,
                    ),
                  ),
                ),
                CupertinoButton(
                  padding: EdgeInsets.zero,
                  minimumSize: const Size(28, 28),
                  onPressed: widget.onDelete,
                  child: const Icon(
                    CupertinoIcons.trash,
                    size: 18,
                    color: IosColors.systemRed,
                  ),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(14, 6, 14, 6),
            child: CupertinoTextField(
              controller: _ctrl,
              maxLength: 36,
              placeholder: ru ? 'Текст на циферблате' : 'Face text',
              style: const TextStyle(color: IosColors.label, fontSize: 15),
              decoration: BoxDecoration(
                color: IosColors.tertiarySystemBackground,
                borderRadius: BorderRadius.circular(10),
              ),
              onChanged: (v) => widget.onUpdate(l.copyWith(text: v)),
            ),
          ),
          if (widget.isPhotos)
            _DepthSwitchRow(
              label: widget.depthLabel,
              value: l.inFrontOfClock,
              onChanged: (v) => widget.onUpdate(l.copyWith(inFrontOfClock: v)),
            ),
          StudioPillStrip<CustomTextArcMode>(
            title: ru ? 'Форма текста' : 'Text Curve',
            items: [
              (
                value: CustomTextArcMode.none,
                label: ru ? 'Прямой' : 'Straight',
                icon: null,
              ),
              (
                value: CustomTextArcMode.topArc,
                label: ru ? 'Верхняя дуга' : 'Top Arc',
                icon: null,
              ),
              (
                value: CustomTextArcMode.bottomArc,
                label: ru ? 'Нижняя дуга' : 'Bottom Arc',
                icon: null,
              ),
            ],
            selected: l.arcMode,
            onSelect: (m) => widget.onUpdate(l.copyWith(arcMode: m)),
          ),
          if (l.arcMode != CustomTextArcMode.none)
            StudioSliderRow(
              label: ru ? 'Радиус дуги' : 'Arc Radius',
              value: l.arcRadius,
              min: 0.30,
              max: 0.56,
              valueLabel: '${(l.arcRadius * 100).round()}%',
              onChangeStart: (_) => widget.onContinuousStart?.call(),
              onChanged: (v) =>
                  widget.onContinuousUpdate(l.copyWith(arcRadius: v)),
              onChangeEnd: (_) => widget.onContinuousEnd?.call(),
            ),
          StudioPillStrip<CustomTextFontStyle>(
            title: ru ? 'Стиль шрифта' : 'Font Style',
            items: [
              (value: CustomTextFontStyle.sans, label: 'Sans', icon: null),
              (value: CustomTextFontStyle.serif, label: 'Serif', icon: null),
              (value: CustomTextFontStyle.mono, label: 'Mono', icon: null),
              (
                value: CustomTextFontStyle.condensed,
                label: ru ? 'Узкий' : 'Condensed',
                icon: null,
              ),
            ],
            selected: l.fontStyle,
            onSelect: (f) => widget.onUpdate(l.copyWith(fontStyle: f)),
          ),
          StudioSliderRow(
            label: ru ? 'Размер шрифта' : 'Font Size',
            value: l.fontSize,
            min: 8,
            max: 34,
            valueLabel: '${l.fontSize.round()} pt',
            onChangeStart: (_) => widget.onContinuousStart?.call(),
            onChanged: (v) =>
                widget.onContinuousUpdate(l.copyWith(fontSize: v)),
            onChangeEnd: (_) => widget.onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: ru ? 'Межбуквенный интервал' : 'Letter Spacing',
            value: l.letterSpacing,
            min: 0.0,
            max: 6.0,
            valueLabel: l.letterSpacing.toStringAsFixed(1),
            onChangeStart: (_) => widget.onContinuousStart?.call(),
            onChanged: (v) =>
                widget.onContinuousUpdate(l.copyWith(letterSpacing: v)),
            onChangeEnd: (_) => widget.onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: l.arcMode == CustomTextArcMode.none
                ? (ru ? 'Поворот' : 'Rotation')
                : (ru ? 'Угол дуги' : 'Arc Angle'),
            value: l.rotationDeg,
            min: -180,
            max: 180,
            valueLabel: '${l.rotationDeg.round()}°',
            onChangeStart: (_) => widget.onContinuousStart?.call(),
            onChanged: (v) =>
                widget.onContinuousUpdate(l.copyWith(rotationDeg: v)),
            onChangeEnd: (_) => widget.onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: ru ? 'Обводка текста' : 'Outline Stroke',
            value: l.strokeWidth,
            min: 0.0,
            max: 3.0,
            valueLabel: l.strokeWidth <= 0.1
                ? (ru ? 'Нет' : 'Off')
                : '${l.strokeWidth.toStringAsFixed(1)} px',
            onChangeStart: (_) => widget.onContinuousStart?.call(),
            onChanged: (v) =>
                widget.onContinuousUpdate(l.copyWith(strokeWidth: v)),
            onChangeEnd: (_) => widget.onContinuousEnd?.call(),
          ),
          StudioColorStrip(
            label: ru ? 'Цвет текста' : 'Text Color',
            selectedColorValue: l.colorValue,
            onSelect: (c) => widget.onUpdate(l.copyWith(colorValue: c)),
          ),
          StudioColorStrip(
            label: ru ? 'Градиент текста (опц.)' : 'Text Gradient End (Opt.)',
            selectedColorValue: l.gradientEndColorValue,
            onSelect: (c) =>
                widget.onUpdate(l.copyWith(gradientEndColorValue: c)),
            onClear: () =>
                widget.onUpdate(l.copyWith(clearGradientEndColor: true)),
          ),
          if (l.strokeWidth > 0.1)
            StudioColorStrip(
              label: ru ? 'Цвет обводки' : 'Stroke Color',
              selectedColorValue: l.strokeColorValue,
              onSelect: (c) =>
                  widget.onUpdate(l.copyWith(strokeColorValue: c)),
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
            child: Wrap(
              spacing: 10,
              runSpacing: 6,
              children: [
                _TogglePill(
                  label: ru ? 'Плашка' : 'Badge Pill',
                  active: l.pillBackground,
                  onTap: () => widget.onUpdate(
                    l.copyWith(pillBackground: !l.pillBackground),
                  ),
                ),
                _TogglePill(
                  label: ru ? 'Свечение' : 'Glow',
                  active: l.glow,
                  onTap: () => widget.onUpdate(l.copyWith(glow: !l.glow)),
                ),
                _TogglePill(
                  label: 'CAPS',
                  active: l.uppercase,
                  onTap: () =>
                      widget.onUpdate(l.copyWith(uppercase: !l.uppercase)),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _TogglePill extends StatelessWidget {
  final String label;
  final bool active;
  final VoidCallback onTap;

  const _TogglePill({
    required this.label,
    required this.active,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          color: active
              ? IosColors.systemOrange
              : IosColors.tertiarySystemBackground,
          borderRadius: BorderRadius.circular(14),
        ),
        child: Text(
          label,
          style: TextStyle(
            color: active ? const Color(0xFF000000) : IosColors.label,
            fontSize: 12,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

/// Tab 3: WatchOS Native Clock & Style (Photos Studio: 186 Time Colors,
/// 184 Style Colors, 6 Tritone Palettes, 15 Numeral Scripts) OR Kaleidoscope Motion.
class StudioClockOrMotionPanel extends StatelessWidget {
  final CustomFaceDesign design;
  final double crownAngleRad;
  final ValueChanged<double> onCrownAngleChanged;
  final ValueChanged<CustomFaceDesign> onChange;

  const StudioClockOrMotionPanel({
    super.key,
    required this.design,
    required this.crownAngleRad,
    required this.onCrownAngleChanged,
    required this.onChange,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');

    if (design.engine == CustomFaceEngine.kaleidoscopeStudio) {
      final styles = [
        (value: 'radial', label: ru ? 'Радиальный' : 'Radial', icon: null),
        (
          value: 'fullscreen facet',
          label: ru ? 'Грани I' : 'Facet I',
          icon: null,
        ),
        (value: 'faceted', label: ru ? 'Грани II' : 'Facet II', icon: null),
        (value: 'limit', label: ru ? 'Розетка' : 'Rosette', icon: null),
      ];
      return Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          StudioPillStrip<String>(
            title: ru ? 'Геометрия калейдоскопа' : 'Kaleidoscope Style',
            items: styles,
            selected: design.kaleidoscopeStyle,
            onSelect: (v) => onChange(design.copyWith(kaleidoscopeStyle: v)),
          ),
          StudioSliderRow(
            label: s.customFaceCrownPreview,
            value: crownAngleRad,
            min: 0.0,
            max: 6.283185,
            valueLabel: '${(crownAngleRad * 180 / 3.14159).round()}°',
            onChanged: onCrownAngleChanged,
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 6, 16, 10),
            child: Text(
              ru
                  ? 'На Apple Watch этот циферблат вращается в 60 FPS от Digital Crown и меняется в течение дня.'
                  : 'On Apple Watch this face animates at 60 FPS with the Digital Crown and evolves throughout the day.',
              style: const TextStyle(
                color: IosColors.secondaryLabel,
                fontSize: 12,
              ),
            ),
          ),
        ],
      );
    }

    final typefaces = [
      (value: 'modern', label: ru ? 'Современный' : 'Modern', icon: null),
      (value: 'classic', label: ru ? 'Классический' : 'Classic', icon: null),
      (value: 'rounded', label: ru ? 'Закруглённый' : 'Rounded', icon: null),
    ];
    final scales = [
      (value: 0, label: 'S', icon: null),
      (value: 1, label: 'M', icon: null),
      (value: 2, label: 'L', icon: null),
      (value: 3, label: 'XL 3D', icon: null),
    ];
    final alignments = design.timeScale == 3
        ? [
            (value: 0, label: ru ? 'Слева' : 'Left', icon: null),
            (value: 1, label: ru ? 'Справа' : 'Right', icon: null),
          ]
        : [
            (value: 0, label: ru ? 'Сверху' : 'Top', icon: null),
            (value: 1, label: ru ? 'Снизу' : 'Bottom', icon: null),
          ];
    final styles = [
      (value: 'natural', label: ru ? 'Натуральный' : 'Natural', icon: null),
      (value: 'bw', label: ru ? 'Ч/Б' : 'B&W', icon: null),
      (value: 'monotone', label: ru ? 'Монотон' : 'Monotone', icon: null),
      (value: 'duotone', label: ru ? 'Дуотон' : 'Duotone', icon: null),
      (value: 'tritone', label: ru ? 'Тритон' : 'Tritone', icon: null),
      (
        value: 'colorBackdrop',
        label: ru ? 'Цветной фон' : 'Color Backdrop',
        icon: null,
      ),
      (
        value: 'colorBackdropMono',
        label: ru ? 'Моно фон' : 'Backdrop Mono',
        icon: null,
      ),
    ];

    final allTimeColors = WatchOsStudioCatalog.timeColors(s.localeName);
    final styleColors = WatchOsStudioCatalog.styleColors(
      design.photoStyle,
      s.localeName,
    );
    final numeralsList = WatchOsStudioCatalog.numerals(s.localeName);
    final activeStyleToken = CustomFacePackager.resolveStyleColor(
      design.photoStyle,
      design.styleColorToken,
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        StudioPillStrip<String>(
          title: ru ? 'Шрифт watchOS' : 'watchOS Typeface',
          items: typefaces,
          selected: design.typeface,
          onSelect: (v) => onChange(design.copyWith(typeface: v)),
        ),
        StudioPillStrip<int>(
          title: ru ? 'Размер времени' : 'Time Size',
          items: scales,
          selected: design.timeScale,
          onSelect: (v) => onChange(design.copyWith(timeScale: v)),
        ),
        StudioPillStrip<int>(
          title: ru ? 'Расположение' : 'Time Position',
          items: alignments,
          selected: design.timeAlignment,
          onSelect: (v) => onChange(design.copyWith(timeAlignment: v)),
        ),

        // Curated quick watchOS 26.2 Time Colors + Full 186-Color Picker!
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                ru ? 'Цвет цифр (watchOS)' : 'Clock Pigment (watchOS)',
                style: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 12,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 8),
              SizedBox(
                height: 36,
                child: ListView.separated(
                  scrollDirection: Axis.horizontal,
                  itemCount: StudioTimeColorOption.curated.length,
                  separatorBuilder: (_, _) => const SizedBox(width: 8),
                  itemBuilder: (_, idx) {
                    final opt = StudioTimeColorOption.curated[idx];
                    final active = opt.token == design.timeColorToken;
                    return GestureDetector(
                      onTap: () =>
                          onChange(design.copyWith(timeColorToken: opt.token)),
                      child: Container(
                        width: 32,
                        height: 32,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          color: opt.previewColor,
                          border: Border.all(
                            color: active
                                ? IosColors.systemOrange
                                : const Color(0x66FFFFFF),
                            width: active ? 2.5 : 1.0,
                          ),
                        ),
                        child: active
                            ? Icon(
                                CupertinoIcons.checkmark_alt,
                                size: 16,
                                color: opt.previewColor.computeLuminance() > 0.5
                                    ? const Color(0xFF000000)
                                    : const Color(0xFFFFFFFF),
                              )
                            : (opt.isGlass
                                  ? const Icon(
                                      CupertinoIcons.drop,
                                      size: 14,
                                      color: Color(0xFF203050),
                                    )
                                  : null),
                      ),
                    );
                  },
                ),
              ),
            ],
          ),
        ),

        StudioPillStrip<String>(
          title: ru ? 'Фильтр watchOS' : 'watchOS Color Filter',
          items: styles,
          selected: design.photoStyle,
          onSelect: (v) {
            final nextStyleColor = CustomFacePackager.resolveStyleColor(
              v,
              design.styleColorToken,
            );
            onChange(
              design.copyWith(
                photoStyle: v,
                styleColorToken: nextStyleColor == 'plain.plain'
                    ? null
                    : nextStyleColor,
                clearStyleColorToken: nextStyleColor == 'plain.plain',
              ),
            );
          },
        ),

        // Native WatchOS 26.2 Full Catalog Selectors (186 Time Colors, Style Colors, 15 Numerals)
        IosListSection(
          children: [
            IosListTile(
              title: s.customFaceAllWatchColors,
              trailingText: WatchOsStudioCatalog.labelForToken(
                allTimeColors,
                design.timeColorToken,
              ),
              onTap: () async {
                final picked = await showWatchOsOptionPickerSheet(
                  context,
                  title: s.customFaceAllWatchColors,
                  options: allTimeColors,
                  selectedToken: design.timeColorToken,
                );
                if (picked != null) {
                  onChange(design.copyWith(timeColorToken: picked));
                }
              },
            ),
            if (styleColors.isNotEmpty)
              IosListTile(
                title: s.customFaceStyleColor,
                trailingText: WatchOsStudioCatalog.labelForToken(
                  styleColors,
                  activeStyleToken,
                ),
                onTap: () async {
                  final picked = await showWatchOsOptionPickerSheet(
                    context,
                    title: s.customFaceStyleColor,
                    options: styleColors,
                    selectedToken: activeStyleToken,
                  );
                  if (picked != null) {
                    onChange(design.copyWith(styleColorToken: picked));
                  }
                },
              ),
            IosListTile(
              title: s.customFaceNumerals,
              trailingText: WatchOsStudioCatalog.labelForToken(
                numeralsList,
                design.numerals,
              ),
              onTap: () async {
                final picked = await showWatchOsOptionPickerSheet(
                  context,
                  title: s.customFaceNumerals,
                  options: numeralsList,
                  selectedToken: design.numerals,
                );
                if (picked != null) {
                  onChange(design.copyWith(numerals: picked));
                }
              },
            ),
          ],
        ),
      ],
    );
  }
}

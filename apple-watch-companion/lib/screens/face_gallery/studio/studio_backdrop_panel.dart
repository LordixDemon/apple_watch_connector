import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import 'studio_backdrop_sections.dart';
import 'studio_shared_controls.dart';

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

  static List<({CustomBackgroundKind value, String label, IconData? icon})>
  _backgroundKinds(bool ru) => [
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

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final isPhotos = design.engine == CustomFaceEngine.photosStudio;
    final hasPhoto =
        design.backgroundKind == CustomBackgroundKind.photo &&
        userPhoto != null;
    final continuousUpdate = onContinuousChange ?? onChange;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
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

        if (hasPhoto && isPhotos)
          StudioDepthBrushCard(
            design: design,
            ru: ru,
            brushMode: brushMode,
            brushErasing: brushErasing,
            brushRadius: brushRadius,
            onSetBrushMode: onSetBrushMode,
            onSetBrushErasing: onSetBrushErasing,
            onSetBrushRadius: onSetBrushRadius,
            onUndoBrushStroke: onUndoBrushStroke,
            onClearBrushStrokes: onClearBrushStrokes,
          ),

        if (isPhotos)
          StudioLiveMotionCard(
            design: design,
            encodingMotion: encodingMotion,
            onImportMotionVideo: onImportMotionVideo,
            onGenerateProceduralMotion: onGenerateProceduralMotion,
            onRemoveMotionClip: onRemoveMotionClip,
          ),

        StudioPillStrip<CustomBackgroundKind>(
          title: ru ? 'Стиль фона (18)' : 'Canvas Style (18)',
          items: _backgroundKinds(ru),
          selected: design.backgroundKind,
          onSelect: (k) => onChange(design.copyWith(backgroundKind: k)),
        ),

        if (hasPhoto)
          StudioSliderRow(
            label: ru ? 'Масштаб фото' : 'Photo Zoom',
            value: design.photoZoom,
            min: 1.0,
            max: 4.0,
            valueLabel: '${design.photoZoom.toStringAsFixed(1)}×',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => continuousUpdate(design.copyWith(photoZoom: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          )
        else ...[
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
              onChanged: (v) =>
                  continuousUpdate(design.copyWith(gradientAngleDeg: v)),
              onChangeEnd: (_) => onContinuousEnd?.call(),
            ),
        ],

        StudioBackdropGradingSection(
          design: design,
          ru: ru,
          isPhotos: isPhotos,
          onChange: onChange,
          onContinuousStart: onContinuousStart,
          onContinuousChange: onContinuousChange,
          onContinuousEnd: onContinuousEnd,
        ),
      ],
    );
  }
}

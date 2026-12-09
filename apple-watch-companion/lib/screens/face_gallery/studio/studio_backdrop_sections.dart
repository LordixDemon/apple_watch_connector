import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/custom_face_video_service.dart';
import '../../../theme/ios_colors.dart';
import 'studio_shared_controls.dart';

/// Interactive 3D Photo Depth Brush card shown when editing a Photos Studio photo.
class StudioDepthBrushCard extends StatelessWidget {
  final CustomFaceDesign design;
  final bool ru;
  final bool brushMode;
  final bool brushErasing;
  final double brushRadius;
  final ValueChanged<bool> onSetBrushMode;
  final ValueChanged<bool> onSetBrushErasing;
  final ValueChanged<double> onSetBrushRadius;
  final VoidCallback onUndoBrushStroke;
  final VoidCallback onClearBrushStrokes;

  const StudioDepthBrushCard({
    super.key,
    required this.design,
    required this.ru,
    required this.brushMode,
    required this.brushErasing,
    required this.brushRadius,
    required this.onSetBrushMode,
    required this.onSetBrushErasing,
    required this.onSetBrushRadius,
    required this.onUndoBrushStroke,
    required this.onClearBrushStrokes,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Container(
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 4),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: IosColors.secondarySystemBackground,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(
          color: brushMode ? IosColors.systemOrange : const Color(0x33FFFFFF),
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
                StudioTogglePill(
                  label: ru ? 'Кисть 3D' : '3D Brush',
                  active: brushMode && !brushErasing,
                  onTap: () {
                    onSetBrushMode(true);
                    onSetBrushErasing(false);
                  },
                ),
                StudioTogglePill(
                  label: s.customFaceBrushErase,
                  active: brushMode && brushErasing,
                  onTap: () {
                    onSetBrushMode(true);
                    onSetBrushErasing(true);
                  },
                ),
                if (design.depthBrushStrokes.isNotEmpty)
                  StudioTogglePill(
                    label: s.customFaceUndo,
                    active: false,
                    onTap: onUndoBrushStroke,
                  ),
                if (design.depthBrushStrokes.isNotEmpty)
                  StudioTogglePill(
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
    );
  }
}

/// Live Motion Animation on Wrist Raise card (watchOS 26.2 `videoInfo`).
class StudioLiveMotionCard extends StatelessWidget {
  final CustomFaceDesign design;
  final bool encodingMotion;
  final VoidCallback onImportMotionVideo;
  final VoidCallback onGenerateProceduralMotion;
  final VoidCallback onRemoveMotionClip;

  const StudioLiveMotionCard({
    super.key,
    required this.design,
    required this.encodingMotion,
    required this.onImportMotionVideo,
    required this.onGenerateProceduralMotion,
    required this.onRemoveMotionClip,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Container(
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
    );
  }
}

/// Backdrop color grading, post-FX, clock contrast scrim & AOD brightness sliders.
class StudioBackdropGradingSection extends StatelessWidget {
  final CustomFaceDesign design;
  final bool ru;
  final bool isPhotos;
  final ValueChanged<CustomFaceDesign> onChange;
  final VoidCallback? onContinuousStart;
  final ValueChanged<CustomFaceDesign>? onContinuousChange;
  final VoidCallback? onContinuousEnd;

  const StudioBackdropGradingSection({
    super.key,
    required this.design,
    required this.ru,
    required this.isPhotos,
    required this.onChange,
    this.onContinuousStart,
    this.onContinuousChange,
    this.onContinuousEnd,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final update = onContinuousChange ?? onChange;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        StudioSliderRow(
          label: ru ? 'Яркость' : 'Brightness',
          value: design.brightness,
          min: -0.35,
          max: 0.35,
          valueLabel: '${(design.brightness * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) => update(design.copyWith(brightness: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Контраст' : 'Contrast',
          value: design.contrast,
          min: 0.65,
          max: 1.45,
          valueLabel: '${(design.contrast * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) => update(design.copyWith(contrast: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Насыщенность' : 'Saturation',
          value: design.saturation,
          min: 0.0,
          max: 1.75,
          valueLabel: '${(design.saturation * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) => update(design.copyWith(saturation: v)),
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
          onChanged: (v) => update(design.copyWith(blurAmount: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Плёночное зерно' : 'Film Grain',
          value: design.filmGrain,
          min: 0.0,
          max: 0.45,
          valueLabel: '${(design.filmGrain * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) => update(design.copyWith(filmGrain: v)),
          onChangeEnd: (_) => onContinuousEnd?.call(),
        ),
        StudioSliderRow(
          label: ru ? 'Виньетка' : 'Vignette',
          value: design.vignette,
          min: 0.0,
          max: 0.85,
          valueLabel: '${(design.vignette * 100).round()}%',
          onChangeStart: (_) => onContinuousStart?.call(),
          onChanged: (v) => update(design.copyWith(vignette: v)),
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
            onChanged: (v) => update(design.copyWith(timeScrim: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          StudioSliderRow(
            label: s.customFaceAotBrightness,
            value: design.aotBrightness,
            min: 0.0,
            max: 1.0,
            valueLabel: '${(design.aotBrightness * 100).round()}%',
            onChangeStart: (_) => onContinuousStart?.call(),
            onChanged: (v) => update(design.copyWith(aotBrightness: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
        ],
      ],
    );
  }
}

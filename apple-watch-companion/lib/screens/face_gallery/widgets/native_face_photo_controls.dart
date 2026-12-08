import 'dart:ui' as ui;
import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_face_photos.dart';
import '../../../services/native_photo_crop.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import '../../../widgets/native_photo_crop_view.dart';
import '../native_face_value_picker.dart';

/// Interactive photo crop frame, zoom/aspect sliders, and Keep Crop button.
class NativeFacePhotoCropPanel extends StatelessWidget {
  final ui.Image source;
  final ValueNotifier<NativePhotoCrop> crop;
  final bool enabled;
  final bool canKeepCrop;
  final VoidCallback onKeepCrop;

  const NativeFacePhotoCropPanel({
    super.key,
    required this.source,
    required this.crop,
    required this.enabled,
    required this.canKeepCrop,
    required this.onKeepCrop,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Container(
      margin: const EdgeInsets.only(top: 16),
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        children: [
          Center(
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 250),
              child: ClipRRect(
                borderRadius: BorderRadius.circular(16),
                child: NativePhotoCropView(
                  source: source,
                  controller: crop,
                  enabled: enabled,
                ),
              ),
            ),
          ),
          const SizedBox(height: 12),
          Text(
            s.nativePhotoCropHint,
            textAlign: TextAlign.center,
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 13,
            ),
          ),
          const SizedBox(height: 12),
          ValueListenableBuilder<NativePhotoCrop>(
            valueListenable: crop,
            builder: (_, value, _) => Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  s.nativePhotoZoom,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
                Semantics(
                  label: s.nativePhotoZoom,
                  child: CupertinoSlider(
                    value: value.zoom,
                    min: 1,
                    max: 4,
                    activeColor: IosColors.systemOrange,
                    onChanged: enabled
                        ? (v) => crop.value = value.copyWith(zoom: v)
                        : null,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  s.nativePhotoAspect,
                  style: const TextStyle(
                    color: IosColors.secondaryLabel,
                    fontSize: 13,
                  ),
                ),
                Semantics(
                  label: s.nativePhotoAspect,
                  child: CupertinoSlider(
                    value: value.aspect,
                    min: .65,
                    max: 1,
                    activeColor: IosColors.systemOrange,
                    onChanged: enabled
                        ? (v) => crop.value = value.copyWith(aspect: v)
                        : null,
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 6),
          CupertinoButton(
            onPressed: canKeepCrop ? onKeepCrop : null,
            child: Text(s.nativePhotoKeepCrop),
          ),
        ],
      ),
    );
  }
}

/// Horizontal thumbnail strip of cropped watch photos with reorder & delete controls.
class NativeFacePhotoStrip extends StatelessWidget {
  final List<NativeFacePhoto> photos;
  final bool canMutateItems;
  final ValueChanged<int> onEditPhoto;
  final void Function(int index, int offset) onMovePhoto;
  final ValueChanged<int> onRemovePhoto;

  const NativeFacePhotoStrip({
    super.key,
    required this.photos,
    required this.canMutateItems,
    required this.onEditPhoto,
    required this.onMovePhoto,
    required this.onRemovePhoto,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return Container(
      padding: const EdgeInsets.fromLTRB(14, 12, 14, 10),
      decoration: BoxDecoration(
        color: IosColors.secondaryGroupedBackground,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(
            s.nativePhotoSelected(photos.length),
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 13,
              fontWeight: FontWeight.w500,
            ),
          ),
          const SizedBox(height: 10),
          SizedBox(
            height: 114,
            child: ListView.builder(
              scrollDirection: Axis.horizontal,
              itemCount: photos.length,
              itemBuilder: (_, i) => Padding(
                padding: const EdgeInsets.only(right: 12),
                child: Column(
                  children: [
                    GestureDetector(
                      onTap: canMutateItems ? () => onEditPhoto(i) : null,
                      child: ClipRRect(
                        borderRadius: BorderRadius.circular(10),
                        child: Image.memory(
                          photos[i].jpeg,
                          width: 60,
                          height: 72,
                          fit: BoxFit.cover,
                          cacheWidth: 180,
                        ),
                      ),
                    ),
                    Row(
                      children: [
                        for (final offset in const [-1, 1])
                          CupertinoButton(
                            sizeStyle: CupertinoButtonSize.small,
                            padding: EdgeInsets.zero,
                            onPressed:
                                canMutateItems &&
                                    i + offset >= 0 &&
                                    i + offset < photos.length
                                ? () => onMovePhoto(i, offset)
                                : null,
                            child: Semantics(
                              label: offset < 0
                                  ? s.nativeFaceMoveEarlier
                                  : s.nativeFaceMoveLater,
                              child: Icon(
                                offset < 0
                                    ? CupertinoIcons.chevron_left
                                    : CupertinoIcons.chevron_right,
                                size: 16,
                              ),
                            ),
                          ),
                        CupertinoButton(
                          sizeStyle: CupertinoButtonSize.small,
                          padding: EdgeInsets.zero,
                          onPressed: canMutateItems
                              ? () => onRemovePhoto(i)
                              : null,
                          child: Semantics(
                            label: s.nativePhotoRemove,
                            child: Icon(
                              CupertinoIcons.delete,
                              size: 16,
                              color: canMutateItems
                                  ? IosColors.systemRed
                                  : IosColors.systemGray2,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Time alignment and size controls for Photos watch faces.
class NativeFacePhotoTimeLayoutControls extends StatelessWidget {
  final int alignment;
  final int scale;
  final bool enabled;
  final ValueChanged<int> onAlignmentChanged;
  final ValueChanged<int> onScaleChanged;

  const NativeFacePhotoTimeLayoutControls({
    super.key,
    required this.alignment,
    required this.scale,
    required this.enabled,
    required this.onAlignmentChanged,
    required this.onScaleChanged,
  });

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final scaleLabels = [
      s.nativePhotoSmall,
      s.nativePhotoMedium,
      s.nativePhotoLarge,
      s.nativePhotoXLarge,
    ];
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(32, 18, 32, 8),
          child: Text(
            s.nativePhotoTimeAlignment.toUpperCase(),
            style: const TextStyle(
              color: IosColors.secondaryLabel,
              fontSize: 13,
              letterSpacing: -0.08,
            ),
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: CupertinoSlidingSegmentedControl<int>(
            backgroundColor: IosColors.secondarySystemBackground,
            thumbColor: IosColors.tertiarySystemBackground,
            groupValue: alignment.clamp(0, 1),
            children: {
              0: Text(s.nativePhotoLeading),
              1: Text(s.nativePhotoTrailing),
            },
            onValueChanged: (v) {
              if (enabled && v != null && v != alignment) {
                onAlignmentChanged(v);
              }
            },
          ),
        ),
        IosListSection(
          header: s.nativePhotoTimeSize,
          children: [
            IosListTile(
              enabled: enabled,
              title: scaleLabels[scale.clamp(0, scaleLabels.length - 1)],
              onTap: enabled
                  ? () async {
                      final safeScale = scale.clamp(0, scaleLabels.length - 1);
                      final chosen = await Navigator.of(context).push<String>(
                        CupertinoPageRoute(
                          builder: (_) => NativeFaceValuePicker(
                            title: s.nativePhotoTimeSize,
                            selected: '$safeScale',
                            values: const ['0', '1', '2', '3'],
                            label: (key) => scaleLabels[int.parse(key)],
                          ),
                        ),
                      );
                      if (!context.mounted || chosen == null) return;
                      final parsed = int.parse(chosen);
                      if (parsed != scale) onScaleChanged(parsed);
                    }
                  : null,
            ),
          ],
        ),
      ],
    );
  }
}

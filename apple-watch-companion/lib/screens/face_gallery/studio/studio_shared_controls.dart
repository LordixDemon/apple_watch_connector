import 'package:flutter/cupertino.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import 'studio_color_picker_sheet.dart';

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

/// Shared complication pod style pill items for Layers and Complications tabs.
List<({CustomComplicationPodStyle value, String label, IconData? icon})>
studioComplicationPodItems(bool ru) => [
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
                      if (!ctx.mounted) return;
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

/// Compact toggle pill used for brush actions and text layer flags.
class StudioTogglePill extends StatelessWidget {
  final String label;
  final bool active;
  final VoidCallback onTap;

  const StudioTogglePill({
    super.key,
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

/// Reusable switch row for toggling 3D foreground depth placement over clock.
class StudioDepthSwitchRow extends StatelessWidget {
  final String label;
  final bool value;
  final ValueChanged<bool> onChanged;

  const StudioDepthSwitchRow({
    super.key,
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

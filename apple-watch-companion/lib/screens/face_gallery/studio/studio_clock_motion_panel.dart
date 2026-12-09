import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../services/custom_face_packager.dart';
import '../../../theme/ios_colors.dart';
import '../../../widgets/ios_list_section.dart';
import '../../../widgets/ios_list_tile.dart';
import 'studio_pigment_picker_sheet.dart';
import 'studio_shared_controls.dart';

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

        // Curated quick watchOS 26.2 Time Colors + Full 186-Color Picker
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
                if (!context.mounted) return;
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
                  if (!context.mounted) return;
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
                if (!context.mounted) return;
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

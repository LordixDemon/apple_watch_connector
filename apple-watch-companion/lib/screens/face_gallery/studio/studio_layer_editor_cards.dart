import 'package:flutter/cupertino.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import 'studio_shared_controls.dart';

/// Localized label for a procedural vector emblem shape.
String studioEmblemShapeLabel(CustomEmblemShape shape, bool ru) =>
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

class _EditorCardShell extends StatelessWidget {
  final String dragHint;
  final VoidCallback onDelete;
  final List<Widget> children;

  const _EditorCardShell({
    required this.dragHint,
    required this.onDelete,
    required this.children,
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
          ...children,
        ],
      ),
    );
  }
}

/// Property editor card for a selected PNG sticker layer.
class StudioStickerEditorCard extends StatelessWidget {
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

  const StudioStickerEditorCard({
    super.key,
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
    return _EditorCardShell(
      dragHint: dragHint,
      onDelete: onDelete,
      children: [
        if (isPhotos)
          StudioDepthSwitchRow(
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
                  onChanged: (v) => onUpdate(sticker.copyWith(dropShadow: v)),
                ),
              ],
            ),
          ),
      ],
    );
  }
}

/// Property editor card for a selected procedural vector emblem layer.
class StudioEmblemEditorCard extends StatelessWidget {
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

  const StudioEmblemEditorCard({
    super.key,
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
    return _EditorCardShell(
      dragHint: dragHint,
      onDelete: onDelete,
      children: [
        StudioPillStrip<CustomEmblemShape>(
          items: [
            for (final shape in CustomEmblemShape.values)
              (
                value: shape,
                label: studioEmblemShapeLabel(shape, ru),
                icon: null,
              ),
          ],
          selected: emblem.shape,
          onSelect: (s) => onUpdate(emblem.copyWith(shape: s)),
        ),
        if (isPhotos)
          StudioDepthSwitchRow(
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
    );
  }
}

/// Property editor card for a selected straight or curved text layer.
class StudioTextEditorCard extends StatefulWidget {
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

  const StudioTextEditorCard({
    super.key,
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
  State<StudioTextEditorCard> createState() => _StudioTextEditorCardState();
}

class _StudioTextEditorCardState extends State<StudioTextEditorCard> {
  late final TextEditingController _ctrl;

  @override
  void initState() {
    super.initState();
    _ctrl = TextEditingController(text: widget.layer.text);
  }

  @override
  void didUpdateWidget(covariant StudioTextEditorCard oldWidget) {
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
    return _EditorCardShell(
      dragHint: widget.dragHint,
      onDelete: widget.onDelete,
      children: [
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
          StudioDepthSwitchRow(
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
          onChanged: (v) => widget.onContinuousUpdate(l.copyWith(fontSize: v)),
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
            onSelect: (c) => widget.onUpdate(l.copyWith(strokeColorValue: c)),
          ),
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
          child: Wrap(
            spacing: 10,
            runSpacing: 6,
            children: [
              StudioTogglePill(
                label: ru ? 'Плашка' : 'Badge Pill',
                active: l.pillBackground,
                onTap: () => widget.onUpdate(
                  l.copyWith(pillBackground: !l.pillBackground),
                ),
              ),
              StudioTogglePill(
                label: ru ? 'Свечение' : 'Glow',
                active: l.glow,
                onTap: () => widget.onUpdate(l.copyWith(glow: !l.glow)),
              ),
              StudioTogglePill(
                label: 'CAPS',
                active: l.uppercase,
                onTap: () =>
                    widget.onUpdate(l.copyWith(uppercase: !l.uppercase)),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

import 'package:flutter/cupertino.dart';
import '../../../l10n/strings.dart';
import '../../../models/custom_face_design.dart';
import '../../../theme/ios_colors.dart';
import 'studio_layer_editor_cards.dart';
import 'studio_shared_controls.dart';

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

  static List<({CustomBezelKind value, String label, IconData? icon})>
  _bezelItems(bool ru) => [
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

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final ru = s.localeName.toLowerCase().startsWith('ru');
    final isPhotos = design.engine == CustomFaceEngine.photosStudio;
    final continuousUpdate = onContinuousChange ?? onChange;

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
          items: _bezelItems(ru),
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
            onChanged: (v) =>
                continuousUpdate(design.copyWith(bezelOpacity: v)),
            onChangeEnd: (_) => onContinuousEnd?.call(),
          ),
          if (isPhotos)
            StudioDepthSwitchRow(
              label: s.customFaceDepthOverClock,
              value: design.bezelInFrontOfClock,
              onChanged: (v) =>
                  onChange(design.copyWith(bezelInFrontOfClock: v)),
            ),
        ],

        if (isPhotos) ...[
          StudioPillStrip<CustomComplicationPodStyle>(
            title: s.customFaceComplicationPods,
            items: studioComplicationPodItems(ru),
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

        _buildQuickAddRow(s),

        if (hasAnyLayer) _buildLayerStackCard(s, isPhotos, ru),

        if (selectedSticker != null)
          StudioStickerEditorCard(
            sticker: selectedSticker,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (u) => onChange(
              design.copyWith(
                stickerLayers: _replaceById(
                  design.stickerLayers,
                  u,
                  (st) => st.id,
                ),
              ),
            ),
            onContinuousUpdate: (u) => continuousUpdate(
              design.copyWith(
                stickerLayers: _replaceById(
                  design.stickerLayers,
                  u,
                  (st) => st.id,
                ),
              ),
            ),
            onDelete: () {
              final next = design.stickerLayers
                  .where((st) => st.id != selectedSticker!.id)
                  .toList();
              onSelectLayer(null);
              onChange(design.copyWith(stickerLayers: next));
            },
          ),

        if (selectedEmblem != null)
          StudioEmblemEditorCard(
            emblem: selectedEmblem,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (u) => onChange(
              design.copyWith(
                emblemLayers: _replaceById(
                  design.emblemLayers,
                  u,
                  (e) => e.id,
                ),
              ),
            ),
            onContinuousUpdate: (u) => continuousUpdate(
              design.copyWith(
                emblemLayers: _replaceById(
                  design.emblemLayers,
                  u,
                  (e) => e.id,
                ),
              ),
            ),
            onDelete: () {
              final next = design.emblemLayers
                  .where((e) => e.id != selectedEmblem!.id)
                  .toList();
              onSelectLayer(null);
              onChange(design.copyWith(emblemLayers: next));
            },
          ),

        if (selectedText != null)
          StudioTextEditorCard(
            layer: selectedText,
            isPhotos: isPhotos,
            ru: ru,
            depthLabel: s.customFaceDepthOverClock,
            dragHint: s.customFaceDragHint,
            onContinuousStart: onContinuousStart,
            onContinuousEnd: onContinuousEnd,
            onUpdate: (u) => onChange(
              design.copyWith(
                textLayers: _replaceById(design.textLayers, u, (t) => t.id),
              ),
            ),
            onContinuousUpdate: (u) => continuousUpdate(
              design.copyWith(
                textLayers: _replaceById(design.textLayers, u, (t) => t.id),
              ),
            ),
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

  Widget _buildQuickAddRow(AppLocalizations s) {
    Widget addButton({
      required VoidCallback? onPressed,
      required Widget child,
    }) {
      return Expanded(
        child: CupertinoButton(
          color: IosColors.secondarySystemBackground,
          padding: const EdgeInsets.symmetric(vertical: 9, horizontal: 6),
          onPressed: onPressed,
          child: child,
        ),
      );
    }

    Text labelText(String text) => Text(
      text,
      maxLines: 1,
      overflow: TextOverflow.ellipsis,
      style: const TextStyle(
        color: IosColors.systemOrange,
        fontSize: 12,
        fontWeight: FontWeight.w600,
      ),
    );

    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
      child: Row(
        children: [
          addButton(
            onPressed: (!pickingSticker && design.stickerLayers.length < 4)
                ? onAddSticker
                : null,
            child: pickingSticker
                ? const CupertinoActivityIndicator(radius: 8)
                : labelText('+ ${s.customFaceAddSticker}'),
          ),
          const SizedBox(width: 8),
          addButton(
            onPressed: design.emblemLayers.length < 8 ? onAddEmblem : null,
            child: labelText('+ ${s.customFaceAddEmblem}'),
          ),
          const SizedBox(width: 8),
          addButton(
            onPressed: design.textLayers.length < 6 ? onAddText : null,
            child: labelText('+ ${s.customFaceAddText}'),
          ),
        ],
      ),
    );
  }

  Widget _buildLayerStackCard(AppLocalizations s, bool isPhotos, bool ru) {
    return Container(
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
          ..._buildLayerRows<CustomStickerLayer>(
            layers: design.stickerLayers,
            icon: CupertinoIcons.photo_fill,
            isPhotos: isPhotos,
            maxCount: 4,
            idOf: (st) => st.id,
            titleOf: (st) => st.label,
            inFrontOfClockOf: (st) => st.inFrontOfClock,
            visibleOf: (st) => st.visible,
            toggleVisible: (st) => st.copyWith(visible: !st.visible),
            duplicateOf: (st) => st.copyWith(
              id: 'stk-${DateTime.now().microsecondsSinceEpoch}',
              x: (st.x + 0.05).clamp(0.08, 0.92),
              y: (st.y + 0.05).clamp(0.08, 0.92),
            ),
            applyList: (next) => onChange(design.copyWith(stickerLayers: next)),
          ),
          ..._buildLayerRows<CustomEmblemLayer>(
            layers: design.emblemLayers,
            icon: CupertinoIcons.star_fill,
            isPhotos: isPhotos,
            maxCount: 8,
            idOf: (e) => e.id,
            titleOf: (e) => studioEmblemShapeLabel(e.shape, ru),
            inFrontOfClockOf: (e) => e.inFrontOfClock,
            visibleOf: (e) => e.visible,
            toggleVisible: (e) => e.copyWith(visible: !e.visible),
            duplicateOf: (e) => e.copyWith(
              id: 'emb-${DateTime.now().microsecondsSinceEpoch}',
              x: (e.x + 0.05).clamp(0.08, 0.92),
              y: (e.y + 0.05).clamp(0.08, 0.92),
            ),
            applyList: (next) => onChange(design.copyWith(emblemLayers: next)),
          ),
          ..._buildLayerRows<CustomTextLayer>(
            layers: design.textLayers,
            icon: CupertinoIcons.textformat,
            isPhotos: isPhotos,
            maxCount: 6,
            idOf: (t) => t.id,
            titleOf: (t) => '“${t.text.isEmpty ? 'Text' : t.text}”',
            inFrontOfClockOf: (t) => t.inFrontOfClock,
            visibleOf: (t) => t.visible,
            toggleVisible: (t) => t.copyWith(visible: !t.visible),
            duplicateOf: (t) => t.copyWith(
              id: 'txt-${DateTime.now().microsecondsSinceEpoch}',
              y: (t.y + 0.08).clamp(0.08, 0.92),
            ),
            applyList: (next) => onChange(design.copyWith(textLayers: next)),
          ),
        ],
      ),
    );
  }

  List<Widget> _buildLayerRows<T>({
    required List<T> layers,
    required IconData icon,
    required bool isPhotos,
    required int maxCount,
    required String Function(T) idOf,
    required String Function(T) titleOf,
    required bool Function(T) inFrontOfClockOf,
    required bool Function(T) visibleOf,
    required T Function(T) toggleVisible,
    required T Function(T) duplicateOf,
    required ValueChanged<List<T>> applyList,
  }) {
    return [
      for (var i = 0; i < layers.length; i++)
        _LayerStackRow(
          icon: icon,
          title: titleOf(layers[i]),
          is3d: isPhotos && inFrontOfClockOf(layers[i]),
          visible: visibleOf(layers[i]),
          selected: idOf(layers[i]) == selectedLayerId,
          canMoveUp: i > 0,
          canMoveDown: i < layers.length - 1,
          onTap: () => _toggleSelection(idOf(layers[i])),
          onToggleVisible: () {
            final next = [...layers];
            next[i] = toggleVisible(next[i]);
            applyList(next);
          },
          onMoveUp: () => applyList(_swap(layers, i, i - 1)),
          onMoveDown: () => applyList(_swap(layers, i, i + 1)),
          onDuplicate: layers.length < maxCount
              ? () {
                  final copy = duplicateOf(layers[i]);
                  applyList([...layers, copy]);
                  onSelectLayer(idOf(copy));
                }
              : null,
        ),
    ];
  }

  void _toggleSelection(String id) {
    onSelectLayer(id == selectedLayerId ? null : id);
  }

  static List<T> _replaceById<T>(
    List<T> list,
    T updated,
    String Function(T) idOf,
  ) {
    final targetId = idOf(updated);
    return [for (final item in list) if (idOf(item) == targetId) updated else item];
  }

  static List<T> _swap<T>(List<T> list, int a, int b) {
    final next = [...list];
    final tmp = next[a];
    next[a] = next[b];
    next[b] = tmp;
    return next;
  }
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
                color: visible ? IosColors.label : IosColors.secondaryLabel,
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

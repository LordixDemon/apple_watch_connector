import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import 'package:flutter/foundation.dart';
import '../../services/native_face_edit_section.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';

typedef _OptionRowHeightKey = ({
  String labelsKey,
  int widthPx,
  TextStyle style,
  TextScaler scaler,
  Locale? locale,
  bool boldText,
  TextDirection direction,
});

/// Inline native options; selection updates the draft without a picker route.
class NativeFaceOptionSection extends StatefulWidget {
  final NativeFaceEditSection section;
  final String title, selected;
  final String Function(String) label;
  final ValueChanged<String>? onSelected;
  const NativeFaceOptionSection({
    super.key,
    required this.section,
    required this.title,
    required this.selected,
    required this.label,
    this.onSelected,
  });

  static const int _maxHeightCacheEntries = 128;
  static final Map<_OptionRowHeightKey, double> _heightCache = {};

  @visibleForTesting
  static int debugTextPainterLayoutCount = 0;

  @visibleForTesting
  static void clearHeightCacheForTest() {
    _heightCache.clear();
    debugTextPainterLayoutCount = 0;
  }

  static double? _readCachedHeight(_OptionRowHeightKey key) {
    final hit = _heightCache.remove(key);
    if (hit != null) {
      _heightCache[key] = hit;
    }
    return hit;
  }

  static void _writeCachedHeight(_OptionRowHeightKey key, double height) {
    _heightCache.remove(key);
    if (_heightCache.length >= _maxHeightCacheEntries) {
      _heightCache.remove(_heightCache.keys.first);
    }
    _heightCache[key] = height;
  }

  @override
  State<NativeFaceOptionSection> createState() =>
      _NativeFaceOptionSectionState();
}

class _NativeFaceOptionSectionState extends State<NativeFaceOptionSection> {
  ScrollController? _scroll;
  String? _visibleSelection;
  NativeFaceEditSection? _visibleSection;
  double? _itemWidth;
  int _revealTicket = 0;
  bool _didReveal = false;
  ({
    int widthPx,
    TextStyle style,
    TextScaler scaler,
    TextDirection direction,
    Locale? locale,
    bool boldText,
  })?
  _measurementKey;
  List<String> _measuredLabels = const [];
  double _measuredHeight = 48;
  @override
  void dispose() {
    _scroll?.dispose();
    super.dispose();
  }

  TextStyle _textStyle() {
    final style = DefaultTextStyle.of(
      context,
    ).style.merge(const TextStyle(fontSize: 13));
    return MediaQuery.boldTextOf(context)
        ? style.copyWith(fontWeight: FontWeight.bold)
        : style;
  }

  Widget _option(String token, {double? width}) {
    final selected = token == widget.selected;
    final label = widget.label(token);
    return Semantics(
      button: true,
      selected: selected,
      enabled: widget.onSelected != null,
      label: '${widget.title}: $label',
      excludeSemantics: true,
      child: CupertinoButton(
        padding: EdgeInsets.zero,
        onPressed: widget.onSelected == null
            ? null
            : () => widget.onSelected!(token),
        child: Container(
          width: width,
          margin: const EdgeInsets.all(4),
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 12),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: selected
                ? IosColors.editorSelectionGreen
                : IosColors.elevatedBackground,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(
              color: selected
                  ? IosColors.editorSelectionGreen
                  : IosColors.cardSpecularBorder,
              width: selected ? 1.5 : 0.8,
            ),
          ),
          child: Text(
            label.toUpperCase(),
            textAlign: TextAlign.center,
            style: _textStyle().copyWith(
              fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
              color: widget.onSelected == null
                  ? IosColors.secondaryLabel
                  : selected
                  ? CupertinoColors.black
                  : IosColors.label,
            ),
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final values = widget.section.values;
    if (widget.section.vertical) {
      return IosListSection(
        header: widget.title,
        children: [
          for (final value in values) _option(value, width: double.infinity),
        ],
      );
    }
    return IosListSection(
      header: widget.title,
      children: [
        LayoutBuilder(
          builder: (context, constraints) {
            final scaler = MediaQuery.textScalerOf(context);
            final boldText = MediaQuery.boldTextOf(context);
            final direction = Directionality.of(context);
            final locale = Localizations.maybeLocaleOf(context);
            final width = math.min(
              constraints.maxWidth,
              math.min(160.0, math.max(88.0, constraints.maxWidth / 3)) *
                  math.max(1.0, scaler.scale(13) / 13),
            );
            final widthPx = width.round();
            final labels = [
              for (final value in values) widget.label(value).toUpperCase(),
            ];
            final style = _textStyle();
            final key = (
              widthPx: widthPx,
              style: style,
              scaler: scaler,
              direction: direction,
              locale: locale,
              boldText: boldText,
            );
            // Changing selection does not change text geometry. Check instance
            // cache first, then bounded static LRU cache across repeat opens.
            if (_measurementKey != key ||
                !listEquals(_measuredLabels, labels)) {
              final cacheKey = (
                labelsKey: labels.join('\u0000'),
                widthPx: widthPx,
                style: style,
                scaler: scaler,
                locale: locale,
                boldText: boldText,
                direction: direction,
              );
              var height = NativeFaceOptionSection._readCachedHeight(cacheKey);
              if (height == null) {
                var measured = 48.0;
                for (final label in labels) {
                  final painter = TextPainter(
                    text: TextSpan(text: label, style: style),
                    textDirection: direction,
                    textScaler: scaler,
                    locale: locale,
                  )..layout(maxWidth: math.max(0, width - 32));
                  NativeFaceOptionSection.debugTextPainterLayoutCount++;
                  measured = math.max(measured, painter.height + 36);
                  painter.dispose();
                }
                height = measured;
                NativeFaceOptionSection._writeCachedHeight(cacheKey, height);
              }
              _measurementKey = key;
              _measuredLabels = labels;
              _measuredHeight = height;
            }
            if (_scroll == null && constraints.maxWidth.isFinite) {
              final index = values.indexOf(widget.selected);
              var initialOffset = 0.0;
              if (index >= 0) {
                final maxExtent = math.max(
                  0.0,
                  values.length * width - constraints.maxWidth,
                );
                final start = index * width;
                final end = start + width;
                initialOffset = ((start + end - constraints.maxWidth) / 2)
                    .clamp(0.0, maxExtent);
              }
              _scroll = ScrollController(initialScrollOffset: initialOffset);
              _visibleSelection = widget.selected;
              _visibleSection = widget.section;
              _itemWidth = width;
              _didReveal = index >= 0;
            } else {
              _scroll ??= ScrollController();
              if (_visibleSelection != widget.selected ||
                  _itemWidth != width ||
                  !identical(_visibleSection, widget.section)) {
                _visibleSelection = widget.selected;
                _visibleSection = widget.section;
                _itemWidth = width;
                final ticket = ++_revealTicket;
                final section = widget.section, selected = widget.selected;
                WidgetsBinding.instance.addPostFrameCallback((_) {
                  final scroll = _scroll;
                  if (!mounted ||
                      scroll == null ||
                      !scroll.hasClients ||
                      ticket != _revealTicket ||
                      !identical(widget.section, section) ||
                      widget.selected != selected ||
                      widget.section.vertical) {
                    return;
                  }
                  final index = section.values.indexOf(selected);
                  if (index < 0) return;
                  final position = scroll.position;
                  final start = index * width, end = start + width;
                  // Original UICollectionView centers initial/offscreen choices
                  // and preserves the position of even partially visible ones.
                  final offset =
                      !_didReveal ||
                          end <= position.pixels ||
                          start >= position.pixels + position.viewportDimension
                      ? (start + end - position.viewportDimension) / 2
                      : position.pixels;
                  _didReveal = true;
                  scroll.jumpTo(
                    offset.clamp(
                      position.minScrollExtent,
                      position.maxScrollExtent,
                    ),
                  );
                });
              }
            }
            return SizedBox(
              height: _measuredHeight,
              child: ListView.builder(
                controller: _scroll,
                scrollDirection: Axis.horizontal,
                itemExtent: width,
                itemCount: values.length,
                itemBuilder: (_, index) => _option(values[index], width: width),
              ),
            );
          },
        ),
      ],
    );
  }
}

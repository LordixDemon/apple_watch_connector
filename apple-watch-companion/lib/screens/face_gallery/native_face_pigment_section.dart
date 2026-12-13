import 'dart:math' as math;
import 'package:flutter/cupertino.dart';
import '../../controllers/native_pigment_sync_controller.dart';
import '../../l10n/strings.dart';
import '../../services/native_face_pigment.dart';
import '../../services/native_pigment_favorites.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import 'native_face_pigment_header.dart';
import 'widgets/native_face_pigment_picker.dart';
import 'widgets/native_face_pigment_widgets.dart';

export 'widgets/native_face_pigment_picker.dart';
export 'widgets/native_face_pigment_widgets.dart';

double _swatchDiameter(
  BuildContext context,
  NativeFacePigmentSection section,
) => section.layout.diameter(View.of(context).display.size.shortestSide);

/// Native colors, not full-face bitmaps or hand-written color approximations.
/// The shade control owns transient drag state, avoiding rebuilding the editor.
class NativeFacePigmentSectionView extends StatefulWidget {
  final NativeFacePigmentSection section;
  final String title, selected;
  final String Function(String) label;
  final ValueChanged<String>? onSelected;
  final ValueChanged<String>? onPreviewSelected;
  final NativePigmentFavorites? favorites;
  final bool Function()? canCommit;

  const NativeFacePigmentSectionView({
    super.key,
    required this.section,
    required this.title,
    required this.selected,
    required this.label,
    this.onSelected,
    this.onPreviewSelected,
    this.favorites,
    this.canCommit,
  });

  @override
  State<NativeFacePigmentSectionView> createState() =>
      _NativeFacePigmentSectionViewState();
}

class _NativeFacePigmentSectionViewState
    extends State<NativeFacePigmentSectionView> {
  ScrollController? _scroll;
  String? _revealed;
  List<String> _visible = const [];
  bool _hasInitialReveal = false;
  bool _retrying = false;
  double? _itemExtent;
  double? _separatorExtent;
  int? _separatorIndex;

  NativeFacePigmentSection? _cachedSection;
  NativePigmentFavorites? _cachedFavorites;
  String? _cachedSelectedOption;
  bool _cacheDirty = true;
  List<String> _cachedOptions = const [];
  int _cachedEditableCount = 0;
  bool _cachedAddable = false;
  int _cachedSelectedIndex = -1;

  @override
  void initState() {
    super.initState();
    widget.favorites?.addListener(_onFavoritesChanged);
  }

  @override
  void didUpdateWidget(covariant NativeFacePigmentSectionView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.favorites, widget.favorites)) {
      oldWidget.favorites?.removeListener(_onFavoritesChanged);
      widget.favorites?.addListener(_onFavoritesChanged);
      _cacheDirty = true;
    }
    if (!identical(oldWidget.section, widget.section)) {
      _cacheDirty = true;
    }
  }

  void _onFavoritesChanged() {
    _cacheDirty = true;
    if (mounted) setState(() {});
  }

  void _ensureCachedOptions(String? selectedOption) {
    if (!_cacheDirty &&
        identical(_cachedSection, widget.section) &&
        identical(_cachedFavorites, widget.favorites) &&
        _cachedSelectedOption == selectedOption) {
      return;
    }
    _cachedSection = widget.section;
    _cachedFavorites = widget.favorites;
    _cachedSelectedOption = selectedOption;
    _cacheDirty = false;

    final visible =
        widget.favorites?.visibleOptions(
          widget.section,
          selected: widget.selected,
        ) ??
        widget.section.options.keys.toList(growable: false);
    // The scoped palette already partitions once by native slider support.
    final options = widget.favorites != null
        ? visible
        : [
            ...visible.where(widget.section.editable.contains),
            ...visible.where((t) => !widget.section.editable.contains(t)),
          ];
    final addable =
        widget.favorites != null &&
        widget.section.choices.values.any((c) => c.addable);
    var editableCount = 0;
    for (final token in options) {
      if (widget.section.editable.contains(token)) {
        editableCount++;
      } else {
        break;
      }
    }
    _cachedOptions = options;
    _cachedEditableCount = editableCount;
    _cachedAddable = addable;
    _cachedSelectedIndex = selectedOption == null
        ? -1
        : options.indexOf(selectedOption);
  }

  Future<void> _retryColors() async {
    final favorites = widget.favorites;
    if (_retrying ||
        favorites == null ||
        !favorites.canRetry ||
        widget.onSelected == null ||
        widget.canCommit?.call() == false) {
      return;
    }
    setState(() => _retrying = true);
    try {
      await favorites.retrySync();
    } catch (_) {
      // The storage failure is retained by the scoped synchronization owner.
    } finally {
      if (mounted) setState(() => _retrying = false);
    }
  }

  Future<void> _openColors() async {
    final favorites = widget.favorites, section = widget.section;
    if (favorites == null || widget.onSelected == null) return;
    final pair = favorites.pair;
    bool active() =>
        mounted &&
        widget.favorites == favorites &&
        favorites.canEdit &&
        favorites.pair == pair &&
        widget.section == section &&
        widget.onSelected != null &&
        widget.canCommit?.call() != false;
    // Native presents above its parent controller, covering the tab bar.
    final navigator = Navigator.of(context, rootNavigator: true);
    final changed = await navigator.push<bool>(
      CupertinoPageRoute(
        fullscreenDialog: true,
        builder: (_) => NativeFacePigmentPicker(
          section: section,
          favorites: favorites,
          label: widget.label,
          canCommit: active,
        ),
      ),
    );
    if (!mounted) return;
    if (changed != true || !active()) return;
    final visible = favorites.visibleOptions(section);
    // Native selectLastColor falls back to defaultOption when the palette is empty.
    final token = visible.isNotEmpty ? visible.last : section.defaultToken;
    if (token != null) widget.onSelected!(token);
  }

  @override
  void dispose() {
    widget.favorites?.removeListener(_onFavoritesChanged);
    _scroll?.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => _build(context);

  void _scheduleRevealIfNeeded({
    required String? selected,
    required List<String> options,
    required double itemExtent,
    required double separatorExtent,
    required int? separatorIndex,
    required double contentInset,
    required double cellWidth,
    required bool separated,
    required int editableCount,
  }) {
    if (_revealed == selected &&
        _sameOptions(options, _visible) &&
        _itemExtent == itemExtent &&
        _separatorExtent == separatorExtent &&
        _separatorIndex == separatorIndex) {
      return;
    }
    final initialLayout = !_hasInitialReveal;
    _revealed = selected;
    _visible = options;
    _itemExtent = itemExtent;
    _separatorExtent = separatorExtent;
    _separatorIndex = separatorIndex;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final scroll = _scroll;
      if (!mounted ||
          scroll == null ||
          !scroll.hasClients ||
          _revealed != selected ||
          _itemExtent != itemExtent ||
          _separatorExtent != separatorExtent ||
          _separatorIndex != separatorIndex ||
          !_sameOptions(options, _visible)) {
        return;
      }
      final index = options.indexOf(
        widget.section.optionFor(widget.selected) ?? '',
      );
      if (index < 0) return;
      final position = scroll.position;
      final start =
          contentInset +
          index * itemExtent +
          (separated && index >= editableCount ? separatorExtent : 0);
      final end = start + cellWidth;
      // UICollectionView preserves visible items (including partial ones).
      // Initial layout or an offscreen selection uses centeredHorizontally.
      final offset =
          initialLayout ||
              end <= position.pixels ||
              start >= position.pixels + position.viewportDimension
          ? (start + end - position.viewportDimension) / 2
          : position.pixels;
      _hasInitialReveal = true;
      scroll.jumpTo(
        offset.clamp(position.minScrollExtent, position.maxScrollExtent),
      );
    });
  }

  Widget _build(BuildContext context) {
    final diameter = _swatchDiameter(context, widget.section);
    final layout = widget.section.layout;
    final strip = layout.strip;
    final row = layout.row;
    final expanded =
        View.of(context).display.size.shortestSide >
        layout.expandedAbovePhysicalPixels;
    final cellWidth = strip?.cellWidth(diameter, expanded) ?? diameter + 22;
    final spacing = strip?.cellSpacing(expanded) ?? 0.0;
    final itemExtent = cellWidth + spacing;
    final contentInset = row == null
        ? 0.0
        : row.horizontalInset(expanded) - strip!.outlinePadding(expanded) / 2;
    final selected = widget.section.optionFor(widget.selected);
    _ensureCachedOptions(selected);
    final options = _cachedOptions;
    final addable = _cachedAddable;
    final editableCount = _cachedEditableCount;
    final selectedIndex = _cachedSelectedIndex;
    final separated =
        strip != null &&
        editableCount > 0 &&
        (editableCount < options.length || addable);
    final separatorIndex = separated ? editableCount : null;
    final dividerWidth = separated ? strip.dividerCellWidth(expanded) : 0.0;
    final separatorExtent = separated ? dividerWidth + spacing : 0.0;
    final count = options.length + (separated ? 1 : 0) + (addable ? 1 : 0);

    final pigment = widget.section.pigmentFor(widget.selected);
    final syncMessage = switch (widget.favorites?.syncState) {
      PigmentSyncState.pending => Strings.current.nativeFaceColorsPending,
      PigmentSyncState.awaitingDelivery =>
        Strings.current.nativeFaceColorsAwaiting,
      PigmentSyncState.delivered => Strings.current.nativeFaceColorsSent,
      PigmentSyncState.deliveryUncertain =>
        Strings.current.nativeFaceColorsDeliveryUncertain,
      PigmentSyncState.uncertain => Strings.current.nativeFaceColorsUncertain,
      PigmentSyncState.storageError =>
        Strings.current.nativeFaceColorsSaveError,
      _ => null,
    };
    return IosListSection(
      margin: row == null
          ? CompanionSpacing.sectionMargin
          : EdgeInsets.symmetric(
              horizontal: row.sectionHorizontalInset,
              vertical: CompanionSpacing.sectionGap / 2,
            ),
      header: row == null ? widget.title : null,
      headerWidget: row == null
          ? null
          : NativeFacePigmentHeader(
              layout: row,
              title: widget.title,
              subtitle: widget.label(widget.selected),
              expanded: expanded,
            ),
      footer: syncMessage,
      children: [
        if (widget.favorites?.canRetry == true &&
            (widget.favorites!.syncState == PigmentSyncState.uncertain ||
                widget.favorites!.syncState == PigmentSyncState.storageError ||
                widget.favorites!.syncState == PigmentSyncState.pending))
          CupertinoButton(
            onPressed:
                _retrying ||
                    widget.onSelected == null ||
                    widget.canCommit?.call() == false
                ? null
                : _retryColors,
            child: _retrying
                ? const CupertinoActivityIndicator()
                : Text(Strings.current.nativeFaceColorsRetry),
          ),
        Padding(
          padding: row == null
              ? const EdgeInsets.only(top: 8, bottom: 8)
              : EdgeInsets.zero,
          child: Column(
            children: [
              SizedBox(
                height: row?.height(diameter) ?? cellWidth,
                child: LayoutBuilder(
                  builder: (context, constraints) {
                    if (_scroll == null && constraints.maxWidth.isFinite) {
                      final viewportWidth = constraints.maxWidth;
                      final totalItemWidth =
                          (options.length + (addable ? 1 : 0)) * cellWidth +
                          dividerWidth;
                      final totalSpacingWidth = count > 1
                          ? (count - 1) * spacing
                          : 0.0;
                      final totalContentWidth =
                          contentInset * 2 + totalItemWidth + totalSpacingWidth;
                      final maxExtent = math.max(
                        0.0,
                        totalContentWidth - viewportWidth,
                      );
                      var initialOffset = 0.0;
                      if (selectedIndex >= 0) {
                        final start =
                            contentInset +
                            selectedIndex * itemExtent +
                            (separated && selectedIndex >= editableCount
                                ? separatorExtent
                                : 0.0);
                        final end = start + cellWidth;
                        initialOffset = ((start + end - viewportWidth) / 2)
                            .clamp(0.0, maxExtent);
                      }
                      _scroll = ScrollController(
                        initialScrollOffset: initialOffset,
                      );
                      _revealed = selected;
                      _visible = options;
                      _itemExtent = itemExtent;
                      _separatorExtent = separatorExtent;
                      _separatorIndex = separatorIndex;
                      _hasInitialReveal = selectedIndex >= 0;
                    } else {
                      _scroll ??= ScrollController();
                      _scheduleRevealIfNeeded(
                        selected: selected,
                        options: options,
                        itemExtent: itemExtent,
                        separatorExtent: separatorExtent,
                        separatorIndex: separatorIndex,
                        contentInset: contentInset,
                        cellWidth: cellWidth,
                        separated: separated,
                        editableCount: editableCount,
                      );
                    }
                    return ListView.separated(
                      controller: _scroll,
                      scrollDirection: Axis.horizontal,
                      cacheExtent: 120,
                      padding: EdgeInsets.symmetric(horizontal: contentInset),
                      itemCount: count,
                      separatorBuilder: (_, _) => SizedBox(width: spacing),
                      itemBuilder: (_, index) => _buildStripItem(
                        index: index,
                        count: count,
                        options: options,
                        selected: selected,
                        separated: separated,
                        editableCount: editableCount,
                        addable: addable,
                        cellWidth: cellWidth,
                        diameter: diameter,
                        expanded: expanded,
                      ),
                    );
                  },
                ),
              ),
              if (row == null)
                Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 12,
                    vertical: 4,
                  ),
                  child: Text(
                    widget.label(widget.selected).toUpperCase(),
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                      fontSize: 13,
                      color: IosColors.label,
                    ),
                  ),
                ),
            ],
          ),
        ),
        if (pigment != null && pigment.supportsShade)
          NativePigmentShadeSlider(
            key: ValueKey(pigment.base),
            pigment: pigment,
            selected: widget.selected,
            onSelected: widget.onSelected,
            onPreviewSelected: widget.onPreviewSelected,
            diameter: diameter,
          ),
      ],
    );
  }

  Widget _buildStripItem({
    required int index,
    required int count,
    required List<String> options,
    required String? selected,
    required bool separated,
    required int editableCount,
    required bool addable,
    required double cellWidth,
    required double diameter,
    required bool expanded,
  }) {
    final strip = widget.section.layout.strip;
    if (separated && index == editableCount) {
      return ExcludeSemantics(
        child: SizedBox(
          width: strip!.dividerCellWidth(expanded),
          child: Center(
            child: Image(
              image: ExactAssetImage(strip.dividerImage),
              width: strip.dividerWidth,
              height: strip.dividerHeight,
              filterQuality: FilterQuality.medium,
            ),
          ),
        ),
      );
    }
    if (addable && index == count - 1) {
      final canAddColors =
          widget.onSelected != null &&
          widget.favorites!.canEdit &&
          widget.canCommit?.call() != false;
      return SizedBox(
        width: cellWidth,
        child: Semantics(
          label: Strings.current.nativeFaceAddColors,
          button: true,
          enabled: canAddColors,
          excludeSemantics: true,
          child: CupertinoButton(
            padding: EdgeInsets.zero,
            minimumSize: Size.zero,
            onPressed: canAddColors ? _openColors : null,
            child: Opacity(
              opacity: canAddColors ? 1.0 : 0.35,
              child: strip == null
                  ? const Icon(
                      CupertinoIcons.add_circled,
                      size: 42,
                      color: IosColors.systemOrange,
                    )
                  : Image(
                      image: ExactAssetImage(strip.plusImage),
                      width: strip.plusWidth,
                      height: strip.plusHeight,
                      filterQuality: FilterQuality.medium,
                    ),
            ),
          ),
        ),
      );
    }
    final token = options[index - (separated && index > editableCount ? 1 : 0)];
    return SizedBox(
      width: cellWidth,
      child: Semantics(
        label: '${widget.title}: ${widget.label(token)}',
        selected: token == selected,
        enabled: widget.onSelected != null,
        button: true,
        excludeSemantics: true,
        child: CupertinoButton(
          padding: EdgeInsets.zero,
          minimumSize: Size.zero,
          onPressed: widget.onSelected == null
              ? null
              : () => widget.onSelected!(token),
          child: DecoratedBox(
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              border: Border.all(
                color: token == selected
                    ? IosColors.systemOrange
                    : CupertinoColors.transparent,
                width: strip?.outlineWidth(expanded) ?? 2,
              ),
            ),
            child: Padding(
              padding: EdgeInsets.all(
                strip == null ? 3 : strip.outlinePadding(expanded) / 2,
              ),
              child: NativeFacePigmentSwatch(
                pigment: widget.section.options[token]!,
                percent: token == selected
                    ? widget.section.options[token]!.percentFor(widget.selected)
                    : null,
                diameter: diameter,
              ),
            ),
          ),
        ),
      ),
    );
  }

  static bool _sameOptions(List<String> a, List<String> b) =>
      a.length == b.length &&
      Iterable<int>.generate(a.length).every((i) => a[i] == b[i]);
}

import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../services/native_complication_choices.dart';
import '../../services/native_complication_presentation.dart';
import '../../theme/companion_spacing.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_section.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';

/// Opens the authentic iOS Watch.app grouped complication picker and returns
/// the encoded JSON string of the chosen complication, `''` for Off, or `null`
/// if cancelled.
Future<String?> pushNativeComplicationPicker(
  BuildContext context, {
  required String title,
  required List<NativeComplicationPickerItem> items,
  required Object? currentValue,
  required NativeComplicationPresentation presentation,
}) => Navigator.of(context).push<String>(
  CupertinoPageRoute(
    builder: (_) => NativeComplicationPicker(
      title: title,
      items: items,
      currentValue: currentValue,
      presentation: presentation,
    ),
  ),
);

final class _IndexedComplicationItem {
  final NativeComplicationPickerItem item;
  final String titleLower;
  final bool selected;

  const _IndexedComplicationItem({
    required this.item,
    required this.titleLower,
    required this.selected,
  });
}

final class _ComplicationSectionGroup {
  final String section;
  final String sectionLower;
  final List<_IndexedComplicationItem> items;

  const _ComplicationSectionGroup({
    required this.section,
    required this.sectionLower,
    required this.items,
  });
}

sealed class _PickerRow {
  const _PickerRow();
}

final class _PickerOffRow extends _PickerRow {
  const _PickerOffRow();
}

final class _PickerHeaderRow extends _PickerRow {
  final String title;
  const _PickerHeaderRow(this.title);
}

final class _PickerItemRow extends _PickerRow {
  final _IndexedComplicationItem entry;
  final bool isFirst;
  final bool isLast;

  const _PickerItemRow({
    required this.entry,
    required this.isFirst,
    required this.isLast,
  });
}

/// Grouped, searchable iOS Watch.app-style complication picker with App section
/// headers and genuine watchOS 26.2 complication artwork thumbnails.
class NativeComplicationPicker extends StatefulWidget {
  final String title;
  final List<NativeComplicationPickerItem> items;
  final Object? currentValue;
  final NativeComplicationPresentation presentation;

  const NativeComplicationPicker({
    super.key,
    required this.title,
    required this.items,
    required this.currentValue,
    required this.presentation,
  });

  @override
  State<NativeComplicationPicker> createState() =>
      _NativeComplicationPickerState();
}

class _NativeComplicationPickerState extends State<NativeComplicationPicker> {
  String _query = '';
  bool _isOff = true;
  String _offLabel = '';
  String _offLabelLower = '';
  List<_ComplicationSectionGroup> _allGroups = const [];
  List<_PickerRow> _rows = const [];

  @override
  void initState() {
    super.initState();
    _rebuildSourceIndex();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final offLabel = Strings.of(context).nativeFaceNoComplication;
    if (offLabel != _offLabel) {
      _offLabel = offLabel;
      _offLabelLower = offLabel.toLowerCase();
      _rebuildVisibleRows();
    }
  }

  @override
  void didUpdateWidget(covariant NativeComplicationPicker oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.items, widget.items) ||
        oldWidget.currentValue != widget.currentValue ||
        !identical(oldWidget.presentation, widget.presentation)) {
      _rebuildSourceIndex();
      _rebuildVisibleRows();
    }
  }

  void _rebuildSourceIndex() {
    final cur = widget.currentValue;
    _isOff = cur == null || (cur is Map && cur.isEmpty);
    final hasCurrent = !_isOff && cur is Map;

    final grouped = <String, List<_IndexedComplicationItem>>{};
    for (final item in widget.items) {
      final selected =
          hasCurrent && widget.presentation.sameConfiguration(item.value, cur);
      (grouped[item.section] ??= []).add(
        _IndexedComplicationItem(
          item: item,
          titleLower: item.title.toLowerCase(),
          selected: selected,
        ),
      );
    }

    final sectionNames = grouped.keys.toList()
      ..sort((a, b) => a.toLowerCase().compareTo(b.toLowerCase()));

    _allGroups = [
      for (final section in sectionNames)
        _ComplicationSectionGroup(
          section: section,
          sectionLower: section.toLowerCase(),
          items: grouped[section]!,
        ),
    ];
  }

  void _rebuildVisibleRows() {
    final rows = <_PickerRow>[];
    final showOff = _query.isEmpty || _offLabelLower.contains(_query);
    if (showOff) {
      rows.add(const _PickerOffRow());
    }

    for (final group in _allGroups) {
      final List<_IndexedComplicationItem> matching;
      if (_query.isEmpty || group.sectionLower.contains(_query)) {
        matching = group.items;
      } else {
        matching = [
          for (final entry in group.items)
            if (entry.titleLower.contains(_query)) entry,
        ];
      }
      if (matching.isEmpty) continue;
      rows.add(_PickerHeaderRow(group.section));
      for (var i = 0; i < matching.length; i++) {
        rows.add(
          _PickerItemRow(
            entry: matching[i],
            isFirst: i == 0,
            isLast: i == matching.length - 1,
          ),
        );
      }
    }

    _rows = rows;
  }

  Widget _buildRow(BuildContext context, _PickerRow row) {
    switch (row) {
      case _PickerOffRow():
        return IosGroupedCardRow(
          isFirst: true,
          isLast: true,
          dividerInsetForLeading: true,
          topMargin: CompanionSpacing.sectionGap / 2,
          bottomMargin: CompanionSpacing.sectionGap / 2,
          child: IosListTile(
            title: _offLabel,
            showChevron: false,
            leading: const _OffThumbnail(),
            trailing: _isOff
                ? const Icon(
                    CupertinoIcons.check_mark,
                    color: IosColors.systemOrange,
                    size: 18,
                  )
                : null,
            onTap: () => Navigator.pop(context, ''),
          ),
        );
      case _PickerHeaderRow(:final title):
        return IosListSectionHeader(text: title);
      case _PickerItemRow(:final entry, :final isFirst, :final isLast):
        final item = entry.item;
        return IosGroupedCardRow(
          isFirst: isFirst,
          isLast: isLast,
          dividerInsetForLeading: true,
          bottomMargin: isLast ? CompanionSpacing.sectionGap / 2 : 0,
          child: IosListTile(
            title: item.title,
            showChevron: false,
            leading: _ComplicationThumbnail(
              asset: item.artworkAsset,
              label: item.title,
            ),
            trailing: entry.selected
                ? const Icon(
                    CupertinoIcons.check_mark,
                    color: IosColors.systemOrange,
                    size: 18,
                  )
                : null,
            onTap: () => Navigator.pop(context, jsonEncode(item.value)),
          ),
        );
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    return CupertinoPageScaffold(
      backgroundColor: IosColors.systemBackground,
      navigationBar: iosNavigationBar(title: widget.title),
      child: SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
              child: CupertinoSearchTextField(
                placeholder: s.nativeFaceSearch,
                backgroundColor: IosColors.secondarySystemBackground,
                style: const TextStyle(color: IosColors.label, fontSize: 16),
                placeholderStyle: const TextStyle(
                  color: IosColors.secondaryLabel,
                  fontSize: 16,
                ),
                itemColor: IosColors.secondaryLabel,
                borderRadius: BorderRadius.circular(10),
                onChanged: (value) {
                  final next = value.trim().toLowerCase();
                  if (next == _query) return;
                  setState(() {
                    _query = next;
                    _rebuildVisibleRows();
                  });
                },
              ),
            ),
            Expanded(
              child: _rows.isEmpty
                  ? Center(
                      child: Padding(
                        padding: const EdgeInsets.all(24),
                        child: Text(
                          s.noMatchingItems,
                          style: const TextStyle(
                            color: IosColors.secondaryLabel,
                            fontSize: 15,
                          ),
                          textAlign: TextAlign.center,
                        ),
                      ),
                    )
                  : ListView.builder(
                      padding: const EdgeInsets.only(bottom: 24),
                      itemCount: _rows.length,
                      itemBuilder: (context, index) =>
                          _buildRow(context, _rows[index]),
                    ),
            ),
          ],
        ),
      ),
    );
  }
}

class _OffThumbnail extends StatelessWidget {
  const _OffThumbnail();

  @override
  Widget build(BuildContext context) {
    return Container(
      width: 30,
      height: 30,
      decoration: BoxDecoration(
        color: IosColors.secondarySystemBackground,
        shape: BoxShape.circle,
        border: Border.all(color: IosColors.separator, width: 0.5),
      ),
      child: const Icon(
        CupertinoIcons.nosign,
        size: 15,
        color: IosColors.secondaryLabel,
      ),
    );
  }
}

class _ComplicationThumbnail extends StatelessWidget {
  final String? asset;
  final String label;

  const _ComplicationThumbnail({required this.asset, required this.label});

  @override
  Widget build(BuildContext context) {
    final path = asset;
    if (path != null) {
      return Container(
        width: 30,
        height: 30,
        padding: const EdgeInsets.all(2),
        decoration: BoxDecoration(
          color: CupertinoColors.black,
          shape: BoxShape.circle,
          border: Border.all(color: const Color(0x33FFFFFF), width: 0.5),
        ),
        child: ClipOval(
          child: Image(
            image: ResizeImage(ExactAssetImage(path), width: 84),
            fit: BoxFit.contain,
            filterQuality: FilterQuality.medium,
            errorBuilder: (_, _, _) => _fallbackInitials(),
          ),
        ),
      );
    }
    return _fallbackInitials();
  }

  Widget _fallbackInitials() {
    final trimmed = label.trim();
    final abbr = trimmed.isEmpty
        ? '•'
        : trimmed.length <= 2
        ? trimmed.toUpperCase()
        : trimmed.substring(0, 2).toUpperCase();
    return Container(
      width: 30,
      height: 30,
      decoration: BoxDecoration(
        color: IosColors.tertiarySystemBackground,
        shape: BoxShape.circle,
        border: Border.all(color: const Color(0x33FFFFFF), width: 0.5),
      ),
      child: Center(
        child: Text(
          abbr,
          style: const TextStyle(
            color: IosColors.label,
            fontSize: 11,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
    );
  }
}

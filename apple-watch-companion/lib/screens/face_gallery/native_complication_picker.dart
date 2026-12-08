import 'dart:convert';
import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../services/native_complication_choices.dart';
import '../../services/native_complication_presentation.dart';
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

  bool _isSelected(Map<String, dynamic> value) {
    final cur = widget.currentValue;
    if (cur is! Map || cur.isEmpty) return false;
    return widget.presentation.sameConfiguration(value, cur);
  }

  @override
  Widget build(BuildContext context) {
    final s = Strings.of(context);
    final isOff =
        widget.currentValue == null ||
        (widget.currentValue is Map && (widget.currentValue as Map).isEmpty);
    final offLabel = s.nativeFaceNoComplication;
    final showOff =
        _query.isEmpty || offLabel.toLowerCase().contains(_query);

    final grouped = <String, List<NativeComplicationPickerItem>>{};
    for (final item in widget.items) {
      if (_query.isNotEmpty &&
          !item.title.toLowerCase().contains(_query) &&
          !item.section.toLowerCase().contains(_query)) {
        continue;
      }
      (grouped[item.section] ??= []).add(item);
    }

    final sectionNames = grouped.keys.toList()
      ..sort((a, b) => a.toLowerCase().compareTo(b.toLowerCase()));

    final hasResults = showOff || sectionNames.isNotEmpty;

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
                  setState(() => _query = next);
                },
              ),
            ),
            Expanded(
              child: !hasResults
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
                  : ListView(
                      padding: const EdgeInsets.only(bottom: 24),
                      children: [
                        if (showOff)
                          IosListSection(
                            children: [
                              IosListTile(
                                title: offLabel,
                                showChevron: false,
                                leading: const _OffThumbnail(),
                                trailing: isOff
                                    ? const Icon(
                                        CupertinoIcons.check_mark,
                                        color: IosColors.systemOrange,
                                        size: 18,
                                      )
                                    : null,
                                onTap: () => Navigator.pop(context, ''),
                              ),
                            ],
                          ),
                        for (final section in sectionNames)
                          IosListSection(
                            header: section,
                            children: [
                              for (final item in grouped[section]!)
                                IosListTile(
                                  title: item.title,
                                  showChevron: false,
                                  leading: _ComplicationThumbnail(
                                    asset: item.artworkAsset,
                                    label: item.title,
                                  ),
                                  trailing: _isSelected(item.value)
                                      ? const Icon(
                                          CupertinoIcons.check_mark,
                                          color: IosColors.systemOrange,
                                          size: 18,
                                        )
                                      : null,
                                  onTap: () => Navigator.pop(
                                    context,
                                    jsonEncode(item.value),
                                  ),
                                ),
                            ],
                          ),
                      ],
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
        color: const Color(0xFF1C1C1E),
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
        color: const Color(0xFF2C2C2E),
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

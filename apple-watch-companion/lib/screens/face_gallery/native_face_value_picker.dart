import 'package:flutter/cupertino.dart';
import '../../l10n/strings.dart';
import '../../theme/ios_colors.dart';
import '../../widgets/ios_list_tile.dart';
import '../../widgets/ios_nav_bar.dart';

/// Large firmware palettes stay searchable and build only the visible rows.
class NativeFaceValuePicker extends StatefulWidget {
  final String title, selected;
  final List<String> values;
  final String Function(String) label;
  final Widget? Function(String)? preview;
  const NativeFaceValuePicker({
    super.key,
    required this.title,
    required this.selected,
    required this.values,
    required this.label,
    this.preview,
  });
  @override
  State<NativeFaceValuePicker> createState() => _NativeFaceValuePickerState();
}

class _NativeFaceValuePickerState extends State<NativeFaceValuePicker> {
  String _query = '';
  bool _indexed = false;
  Locale? _locale;
  List<({String value, String label, String search})> _rows = const [];
  List<({String value, String label, String search})> _visible = const [];
  final Map<String, Widget?> _previews = {};
  final Map<String, Widget> _tiles = {};

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final locale = Localizations.maybeLocaleOf(context);
    if (!_indexed || _locale != locale) {
      _indexed = true;
      _locale = locale;
      _indexLabels();
    }
  }

  @override
  void didUpdateWidget(NativeFaceValuePicker oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(widget.values, oldWidget.values) ||
        !identical(widget.label, oldWidget.label)) {
      _indexLabels();
    }
    if (!identical(widget.preview, oldWidget.preview) ||
        !identical(widget.values, oldWidget.values)) {
      _previews.clear();
      _tiles.clear();
    }
    if (widget.selected != oldWidget.selected) _tiles.clear();
  }

  void _indexLabels() {
    _tiles.clear();
    _rows = [for (final value in widget.values) _row(value)];
    _filter();
  }

  Widget _tile(({String value, String label, String search}) row) =>
      _tiles.putIfAbsent(
        row.value,
        () => IosListTile(
          title: row.label,
          showChevron: false,
          leading: widget.preview == null
              ? null
              : _previews.putIfAbsent(
                  row.value,
                  () => widget.preview!(row.value),
                ),
          trailing: row.value == widget.selected
              ? const Icon(
                  CupertinoIcons.check_mark,
                  color: IosColors.systemOrange,
                  size: 18,
                )
              : null,
          onTap: () => Navigator.pop(context, row.value),
        ),
      );

  ({String value, String label, String search}) _row(String value) {
    final label = widget.label(value);
    return (value: value, label: label, search: label.toLowerCase());
  }

  void _filter() {
    _visible = _query.isEmpty
        ? _rows
        : _rows.where((row) => row.search.contains(_query)).toList();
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
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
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
                  final query = value.trim().toLowerCase();
                  if (query == _query) return;
                  setState(() {
                    _query = query;
                    _filter();
                  });
                },
              ),
            ),
            Expanded(
              child: _visible.isEmpty && _query.isNotEmpty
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
                      padding: const EdgeInsets.fromLTRB(16, 2, 16, 20),
                      itemCount: _visible.length,
                      itemBuilder: (_, index) {
                        final isFirst = index == 0;
                        final isLast = index == _visible.length - 1;
                        return ClipRRect(
                          borderRadius: BorderRadius.vertical(
                            top: isFirst
                                ? const Radius.circular(12)
                                : Radius.zero,
                            bottom: isLast
                                ? const Radius.circular(12)
                                : Radius.zero,
                          ),
                          child: Container(
                            decoration: BoxDecoration(
                              color: IosColors.secondaryGroupedBackground,
                              border: isLast
                                  ? null
                                  : const Border(
                                      bottom: BorderSide(
                                        color: IosColors.separator,
                                        width: 0.5,
                                      ),
                                    ),
                            ),
                            child: _tile(_visible[index]),
                          ),
                        );
                      },
                    ),
            ),
          ],
        ),
      ),
    );
  }
}

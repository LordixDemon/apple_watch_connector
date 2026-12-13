import 'package:flutter/cupertino.dart';
import '../../../controllers/native_pigment_sync_controller.dart';
import '../../../l10n/strings.dart';
import '../../../services/native_face_pigment.dart';
import '../../../services/native_pigment_favorites.dart';
import '../../../theme/ios_colors.dart';
import 'native_face_pigment_widgets.dart';

/// Original Add Colors uses vertically grouped, independently scrolling rows,
/// not a grid of face previews. Choices are staged until Done.
class NativeFacePigmentPicker extends StatefulWidget {
  final NativeFacePigmentSection section;
  final NativePigmentFavorites favorites;
  final String Function(String) label;
  final bool Function() canCommit;

  const NativeFacePigmentPicker({
    super.key,
    required this.section,
    required this.favorites,
    required this.label,
    required this.canCommit,
  });

  @override
  State<NativeFacePigmentPicker> createState() =>
      _NativeFacePigmentPickerState();
}

class _NativeFacePigmentPickerState extends State<NativeFacePigmentPicker> {
  final Map<String, bool> _initial = {}, _selected = {};
  final List<List<String>> _groups = [];
  bool _saving = false;
  String? _error;
  String? _pair;

  bool get _canCommit =>
      widget.canCommit() &&
      widget.favorites.canEdit &&
      widget.favorites.pair == _pair;

  @override
  void initState() {
    super.initState();
    _pair = widget.favorites.pair;
    String? collection;
    for (final entry in widget.section.choices.entries) {
      final choice = entry.value;
      if (!choice.addable) continue;
      _initial[choice.name] = widget.favorites.isVisible(choice);
      if (collection != choice.collection) {
        collection = choice.collection;
        _groups.add([]);
      }
      _groups.last.add(entry.key);
    }
    _selected.addAll(_initial);
  }

  Future<void> _done() async {
    if (_saving || !_canCommit) return;
    final changes = {
      for (final entry in _selected.entries)
        if (_initial[entry.key] != entry.value) entry.key: entry.value,
    };
    if (changes.isEmpty) {
      Navigator.pop(context, false);
      return;
    }
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      final changed = await widget.favorites.update(
        changes,
        canCommit: () => _canCommit,
      );
      if (!mounted) return;
      if (_canCommit) {
        Navigator.pop(context, changed);
      } else {
        setState(() => _saving = false);
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _saving = false;
          _error =
              widget.favorites.syncState == PigmentSyncState.awaitingDelivery
              ? Strings.current.nativeFaceColorsAwaiting
              : Strings.current.nativeFaceColorsSaveError;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final layout = widget.section.layout;
    final metrics = layout.picker;
    final diameter = metrics.diameter;
    final inset = layout.pickerHorizontalInset(
      View.of(context).display.size.shortestSide,
    );
    return PopScope(
      canPop: !_saving,
      child: CupertinoPageScaffold(
        backgroundColor: IosColors.systemBackground,
        navigationBar: CupertinoNavigationBar(
          backgroundColor: IosColors.barBackground,
          border: const Border(
            bottom: BorderSide(color: IosColors.hairlineBorder, width: 0.5),
          ),
          middle: Text(
            Strings.of(context).nativeFaceAddColors,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
          leading: CupertinoButton(
            padding: EdgeInsets.zero,
            minimumSize: const Size(44, 44),
            onPressed: _saving ? null : () => Navigator.pop(context, false),
            child: Text(Strings.of(context).cancel),
          ),
          trailing: CupertinoButton(
            padding: EdgeInsets.zero,
            minimumSize: const Size(44, 44),
            onPressed: _saving || !_canCommit ? null : _done,
            child: _saving
                ? const CupertinoActivityIndicator()
                : Text(
                    Strings.of(context).nativeFaceColorsDone,
                    style: const TextStyle(fontWeight: FontWeight.w600),
                  ),
          ),
        ),
        child: SafeArea(
          child: CustomScrollView(
            slivers: [
              if (_error != null)
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.all(16),
                    child: Text(
                      _error!,
                      style: const TextStyle(color: IosColors.systemRed),
                    ),
                  ),
                ),
              SliverList.builder(
                itemCount: _groups.length,
                itemBuilder: (context, index) => _buildGroupRow(
                  context,
                  index: index,
                  tokens: _groups[index],
                  diameter: diameter,
                  inset: inset,
                ),
              ),
              SliverToBoxAdapter(
                child: SizedBox(height: metrics.sectionSpacing),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildGroupRow(
    BuildContext context, {
    required int index,
    required List<String> tokens,
    required double diameter,
    required double inset,
  }) {
    final metrics = widget.section.layout.picker;
    final choice = widget.section.choices[tokens.first]!;
    final checkArtwork = widget.section.checkArtwork;
    return Padding(
      padding: EdgeInsets.only(
        top: index == 0 ? metrics.topInset : metrics.sectionSpacing,
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: EdgeInsets.symmetric(horizontal: inset),
            child: Text(
              choice.title(Localizations.localeOf(context).languageCode),
              textScaler: MediaQuery.textScalerOf(context).clamp(
                maxScaleFactor:
                    metrics.headerMaxFontSize / metrics.headerFontSize,
              ),
              style: TextStyle(
                fontSize: metrics.headerFontSize,
                color: IosColors.label,
              ),
            ),
          ),
          SizedBox(height: metrics.headerGap),
          RepaintBoundary(
            child: SizedBox(
              height: diameter,
              child: ListView.separated(
                key: PageStorageKey('pigment-group-$index'),
                scrollDirection: Axis.horizontal,
                cacheExtent: 120,
                padding: EdgeInsets.symmetric(horizontal: inset),
                separatorBuilder: (_, _) =>
                    SizedBox(width: metrics.itemSpacing),
                itemCount: tokens.length,
                itemBuilder: (_, offset) {
                  final token = tokens[offset];
                  final color = widget.section.choices[token]!;
                  final selected = _selected[color.name]!;
                  final enabled = !_saving && _canCommit;
                  return Semantics(
                    label: widget.label(token),
                    checked: selected,
                    enabled: enabled,
                    button: true,
                    excludeSemantics: true,
                    child: CupertinoButton(
                      padding: EdgeInsets.zero,
                      minimumSize: Size.zero,
                      onPressed: enabled
                          ? () => setState(
                              () => _selected[color.name] = !selected,
                            )
                          : null,
                      child: SizedBox.square(
                        dimension: diameter,
                        child: Stack(
                          clipBehavior: Clip.none,
                          children: [
                            NativeFacePigmentSwatch(
                              pigment: widget.section.options[token]!,
                              diameter: diameter,
                            ),
                            if (selected && checkArtwork != null)
                              Positioned(
                                left: (diameter - checkArtwork.width) / 2,
                                top: (diameter - checkArtwork.height) / 2,
                                width: checkArtwork.width,
                                height: checkArtwork.height,
                                child: NativeFacePigmentCheck(
                                  artwork: checkArtwork,
                                  primary: widget.section.options[token]!.color,
                                ),
                              ),
                          ],
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
          ),
        ],
      ),
    );
  }
}
